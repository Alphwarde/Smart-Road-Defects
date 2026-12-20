package com.surendramaran.yolov8tflite

import android.annotation.SuppressLint
import android.location.Location
import android.os.Bundle
import android.widget.Button
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MarkerOptions

/** Shows reported potholes and warns when the driver gets close to one. */
class MapActivity : AppCompatActivity() {

    private lateinit var locationTracker: LocationTracker
    private var map: GoogleMap? = null
    private var potholes = emptyList<Pothole>()
    private var warnedAbout: Pothole? = null

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (LocationTracker.isPermitted(this)) {
                locationTracker.start()
                showMyLocation()
            } else {
                Toast.makeText(this, R.string.location_permission_denied, Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map)
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }

        locationTracker = LocationTracker(this, ::warnIfClose)
        if (!LocationTracker.isPermitted(this)) permissionRequest.launch(LocationTracker.PERMISSIONS)

        val mapFragment = supportFragmentManager.findFragmentById(R.id.map) as SupportMapFragment
        mapFragment.getMapAsync {
            map = it
            showMyLocation()
            showPotholes()
        }
        PotholeApi.fetchPotholes { result ->
            if (isDestroyed) return@fetchPotholes
            if (result == null) {
                Toast.makeText(this, R.string.potholes_unavailable, Toast.LENGTH_LONG).show()
            } else {
                potholes = result
                showPotholes()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        locationTracker.start()
    }

    override fun onStop() {
        super.onStop()
        locationTracker.stop()
    }

    /** The map and the potholes load separately; whichever comes last adds the markers. */
    private fun showPotholes() {
        val map = map ?: return
        val first = potholes.firstOrNull() ?: return
        for (pothole in potholes) {
            val title = getString(
                R.string.pothole_title,
                pothole.severity,
                pothole.maxAccel.toFloat().toString(),
                pothole.maxGyro.toFloat().toString()
            )
            map.addMarker(MarkerOptions().position(pothole.position).title(title))
        }
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(first.position, 10f))
    }

    @SuppressLint("MissingPermission") // Covered by the check.
    private fun showMyLocation() {
        if (LocationTracker.isPermitted(this)) map?.isMyLocationEnabled = true
    }

    /** Warns once on the way in, rather than on every location update. */
    private fun warnIfClose(location: Location) {
        val closest = potholes
            .map { it to location.metersTo(it) }
            .filter { (_, meters) -> meters < WARNING_DISTANCE_METERS }
            .minByOrNull { (_, meters) -> meters }
            ?.first
        if (closest != null && closest != warnedAbout) {
            val warning = getString(R.string.pothole_nearby, closest.severity)
            Toast.makeText(this, warning, Toast.LENGTH_LONG).show()
        }
        warnedAbout = closest
    }

    private val Pothole.position get() = LatLng(latitude, longitude)

    private fun Location.metersTo(pothole: Pothole): Float {
        val result = FloatArray(1)
        Location.distanceBetween(latitude, longitude, pothole.latitude, pothole.longitude, result)
        return result[0]
    }

    private companion object {
        const val WARNING_DISTANCE_METERS = 20
    }
}
