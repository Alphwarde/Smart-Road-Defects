package com.surendramaran.yolov8tflite

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.Icon
import android.hardware.SensorManager
import android.location.Location
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import com.surendramaran.yolov8tflite.databinding.ActivityDriveBinding
import org.maplibre.android.MapLibre
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Connected: watches the road, reports every pothole with its photo, position and motion readings,
 * and warns about the ones others reported. The map lies over the camera, which keeps working.
 */
class DriveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDriveBinding
    private lateinit var locationTracker: LocationTracker
    private lateinit var motionRecorder: MotionRecorder
    private val viewModel: DriveViewModel by viewModels()
    private var map: RoadMap? = null

    private val throttle = DetectionThrottle()
    private var isConnected = false

    private val tone by lazy { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull() }
    private var soundOn = true

    // The detector is created, used and closed on this thread only.
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var detector: Detector? = null

    private val soundSwitch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = switchSound(!soundOn)
    }

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            locationTracker.start()
            if (hasCameraPermission()) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this) // Must come before the layout's MapView.
        binding = ActivityDriveBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        locationTracker = LocationTracker(this, ::onLocation)
        motionRecorder = MotionRecorder(getSystemService(SENSOR_SERVICE) as SensorManager)

        ContextCompat.registerReceiver(
            this, soundSwitch, IntentFilter(SWITCH_SOUND), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        switchSound(Session.read(SOUND) != OFF)
        binding.sound.setOnClickListener { switchSound(!soundOn) }
        binding.viewMap.setOnClickListener { showMap() }
        binding.backToCamera.setOnClickListener { hideMap() }
        binding.myLocation.setOnClickListener { map?.follow() }
        binding.disconnect.setOnClickListener { disconnect() }
        onBackPressedDispatcher.addCallback(this) {
            if (binding.mapPage.isVisible) hideMap() else disconnect()
        }

        Profiles.current.observe(this) { profile ->
            binding.currentCar.isVisible = profile?.vehicle != null
            binding.currentCar.text = getString(R.string.current_car, profile?.vehicle.toString())
        }
        viewModel.onNewWarning = { if (soundOn) tone?.startTone(ToneGenerator.TONE_PROP_BEEP2, 400) }
        viewModel.alert.observe(this, ::showAlert)
        viewModel.trip.observe(this, ::showTrip)
        viewModel.potholesFailed.observe(this) {
            if (it) Toast.makeText(this, R.string.potholes_unavailable, Toast.LENGTH_LONG).show()
        }
        if (viewModel.trip.value != null || savedInstanceState?.getBoolean(MAP_OPEN) == true) showMap()

        if (hasCameraPermission() && LocationTracker.isPermitted(this)) {
            startCamera()
        } else {
            permissionRequest.launch(LocationTracker.PERMISSIONS + Manifest.permission.CAMERA)
        }
    }

    /** Started again from Home or the Map tab while already connected in the small window. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (viewModel.startPlannedTrip()) showMap()
    }

    override fun onStart() {
        super.onStart()
        locationTracker.start()
    }

    override fun onStop() {
        super.onStop()
        motionRecorder.finishAll()
        locationTracker.stop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(MAP_OPEN, binding.mapPage.isVisible)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(soundSwitch)
        viewModel.onNewWarning = {}
        tone?.release()
        cameraExecutor.execute {
            detector?.close()
            detector = null
        }
        cameraExecutor.shutdown()
    }

    private fun disconnect() {
        isConnected = false
        binding.disconnect.setText(R.string.disconnecting)
        binding.disconnect.isEnabled = false
        finish()
    }

    // The small window, for using another app meanwhile

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isConnected || Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !canShrink()) return
        runCatching { enterPictureInPictureMode(smallWindow()) }
            .onFailure { Log.e(TAG, "Could not open the small window", it) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onPictureInPictureModeChanged(isSmall: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isSmall, newConfig)
        val padding = if (isSmall) 0 else (16 * resources.displayMetrics.density).toInt()
        binding.cameraPage.setPadding(padding, padding, padding, padding)
        binding.controls.isVisible = !isSmall
        binding.sound.isVisible = !isSmall
        if (isSmall) hideMap()
        // The window was closed, rather than made large again.
        if (!isSmall && lifecycle.currentState == Lifecycle.State.CREATED) finish()
    }

    private fun canShrink() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    @RequiresApi(Build.VERSION_CODES.O)
    private fun smallWindow(): PictureInPictureParams {
        val intent = PendingIntent.getBroadcast(
            this, 0, Intent(SWITCH_SOUND).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        val label = getString(R.string.sound)
        val sound = RemoteAction(Icon.createWithResource(this, soundIcon()), label, label, intent)
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(7, 6))
            .setActions(listOf(sound))
            .build()
    }

    private fun switchSound(on: Boolean) {
        soundOn = on
        Session.write(SOUND, if (on) "on" else OFF)
        binding.sound.setImageResource(soundIcon())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && canShrink()) {
            setPictureInPictureParams(smallWindow())
        }
    }

    private fun soundIcon() = if (soundOn) R.drawable.ic_sound_on else R.drawable.ic_sound_off

    // The map and the warnings

    private fun showMap() {
        binding.mapPage.isVisible = true
        val map = map ?: RoadMap(binding.map, lifecycle, onAreaShown = viewModel::showStreets).also {
            map = it
            viewModel.streets.observe(this, it::showStreets)
            viewModel.potholes.observe(this, it::showPotholes)
        }
        locationTracker.latest?.let(map::onLocation)
        map.follow(driving = true)
        showTrip(viewModel.trip.value)
    }

    private fun hideMap() {
        binding.mapPage.isInvisible = true
    }

    private fun onLocation(location: Location) {
        if (binding.mapPage.isVisible) map?.onLocation(location)
        viewModel.onLocation(
            GeoPoint(location.latitude, location.longitude),
            location.speed,
            if (location.hasBearing()) location.bearing else null
        )
    }

    private fun showAlert(alert: Alert?) {
        binding.cameraAlert.show(alert)
        binding.mapAlert.show(alert)
        // Keeps its place, so the camera picture doesn't jump.
        binding.cameraAlert.isInvisible = alert == null
        binding.mapAlert.isVisible = alert != null
    }

    private fun showTrip(trip: Trip?) = with(binding) {
        this@DriveActivity.map?.showRoutes(listOfNotNull(trip?.route), 0, listOfNotNull(trip?.destination?.point))
        val now = trip?.progress
        directions.isVisible = now != null
        if (now == null) return@with
        stepDistance.isVisible = !now.arrived && !now.offRoute
        stepDistance.text = getString(R.string.step_in, describeLength(now.toInstruction))
        instruction.text = when {
            now.arrived -> getString(R.string.arrived)
            now.offRoute -> getString(R.string.rerouting)
            else -> now.instruction
        }
        remaining.isVisible = !now.arrived
        remaining.text = getString(
            R.string.route_summary, describeTime(now.secondsLeft), describeLength(now.remaining)
        )
    }

    // The camera

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    /** CameraX pauses and resumes the camera with the activity, so this runs once. */
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (!isDestroyed) bindCamera(providerFuture.get())
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera(cameraProvider: ProcessCameraProvider) {
        val resolution = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val preview = Preview.Builder()
            .setResolutionSelector(resolution)
            .build()
        preview.setSurfaceProvider(binding.viewFinder.surfaceProvider)

        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(cameraExecutor, ::analyze)

        try {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the camera", e)
        }
    }

    private fun analyze(image: ImageProxy) {
        val rotation = image.imageInfo.rotationDegrees
        val aspect = image.width.toFloat() / image.height
        val frame = image.use { it.toBitmap() }
        val detector = detector ?: Detector(applicationContext).also { detector = it }
        val boxes = detector.detect(frame, rotation)

        runOnUiThread {
            val report = showResult(boxes, if (rotation % 180 == 0) aspect else 1 / aspect)
            if (report == null) frame.recycle() else savePhoto(report, frame, rotation, boxes)
        }
    }

    /** Returns the new report's id if these boxes were reported. */
    private fun showResult(boxes: List<BoundingBox>, aspect: Float): String? {
        // A last frame can arrive just after the activity stops.
        if (isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return null

        if (!isConnected) {
            isConnected = true
            binding.disconnect.setText(R.string.disconnect)
        }
        binding.overlay.setBoxes(boxes, aspect)
        // Standing still, the same pothole would be reported again and again, and the bump never felt.
        if (boxes.isEmpty() || !locationTracker.isMoving || !throttle.tryAccept(SystemClock.uptimeMillis())) {
            return null
        }
        return reportPothole()
    }

    private fun reportPothole(): String? {
        val id = UUID.randomUUID().toString()
        val location = locationTracker.latest ?: return null

        viewModel.onDetected(null)
        motionRecorder.record(MOTION_WINDOW_MILLIS) { motion ->
            PotholeApi.uploadDetection(id, location, motion, viewModel::onDetected)
        }
        return id
    }

    /**
     * Sends the frame the pothole was found in, because the server checks that very spot. A photo
     * taken now would show the road further on.
     */
    private fun savePhoto(id: String, frame: Bitmap, rotation: Int, boxes: List<BoundingBox>) {
        val photo = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$id.jpg")
        cameraExecutor.execute {
            try {
                val turn = Matrix().apply { setRotate(rotation.toFloat()) }
                val upright = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, turn, true)
                photo.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, it) }
                PotholeApi.uploadPhoto(id, photo, boxes.maxBy { it.confidence })
            } catch (e: IOException) {
                Log.e(TAG, "Could not save the photo", e)
                photo.delete()
            }
        }
    }

    private companion object {
        const val TAG = "DriveActivity"
        const val MOTION_WINDOW_MILLIS = 5_000L
        const val PHOTO_QUALITY = 92
        const val MAP_OPEN = "map_open"
        const val SOUND = "sound"
        const val OFF = "off"
        const val SWITCH_SOUND = "com.surendramaran.yolov8tflite.SWITCH_SOUND"
    }
}
