package com.surendramaran.yolov8tflite

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.surendramaran.yolov8tflite.databinding.ActivityMainBinding
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** Watches the road and reports every pothole with its photo, position and motion readings. */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var locationTracker: LocationTracker
    private lateinit var motionRecorder: MotionRecorder

    private val throttle = DetectionThrottle()
    private val imageCapture = ImageCapture.Builder().build()

    // The detector is created, used and closed on this thread only.
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var detector: Detector? = null

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            locationTracker.start()
            if (hasCameraPermission()) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        locationTracker = LocationTracker(this)
        motionRecorder = MotionRecorder(getSystemService(SENSOR_SERVICE) as SensorManager)

        binding.btnOpenMap.setOnClickListener {
            startActivity(Intent(this, MapActivity::class.java))
        }

        if (hasCameraPermission() && LocationTracker.isPermitted(this)) {
            startCamera()
        } else {
            permissionRequest.launch(LocationTracker.PERMISSIONS + Manifest.permission.CAMERA)
        }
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

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.execute {
            detector?.close()
            detector = null
        }
        cameraExecutor.shutdown()
    }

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
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, imageCapture
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the camera", e)
        }
    }

    private fun analyze(image: ImageProxy) {
        val rotation = image.imageInfo.rotationDegrees
        val frame = image.use { it.toBitmap() }
        val detector = detector ?: Detector(applicationContext).also { detector = it }

        val startedAt = SystemClock.uptimeMillis()
        val boxes = detector.detect(frame, rotation)
        val inferenceTime = SystemClock.uptimeMillis() - startedAt
        frame.recycle()

        runOnUiThread { showResult(boxes, inferenceTime) }
    }

    private fun showResult(boxes: List<BoundingBox>, inferenceTime: Long) {
        // A last frame can arrive just after the activity stops.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return

        binding.inferenceTime.text = getString(R.string.inference_time, inferenceTime)
        binding.overlay.setBoxes(boxes)
        if (boxes.isNotEmpty() && throttle.tryAccept(SystemClock.uptimeMillis())) reportPothole()
    }

    private fun reportPothole() {
        val id = UUID.randomUUID().toString()
        val detectedAt = locationTracker.latest

        takePhoto(id)
        motionRecorder.record(MOTION_WINDOW_MILLIS) { motion ->
            val location = detectedAt ?: locationTracker.latest
            if (location != null) {
                PotholeApi.uploadDetection(id, location, motion)
            } else {
                Log.w(TAG, "No location for detection $id, so it was not reported")
            }
        }
    }

    private fun takePhoto(id: String) {
        val photo = File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$id.jpg")
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(photo).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(
                        applicationContext, R.string.pothole_detected, Toast.LENGTH_SHORT
                    ).show()
                    PotholeApi.uploadPhoto(id, photo)
                }

                override fun onError(e: ImageCaptureException) {
                    Log.e(TAG, "Photo capture failed", e)
                    photo.delete()
                }
            }
        )
    }

    private companion object {
        const val TAG = "MainActivity"
        const val MOTION_WINDOW_MILLIS = 5_000L
    }
}
