package com.surendramaran.yolov8tflite

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/** Follows the phone's position while started, dropping inaccurate fixes. */
class LocationTracker(
    private val context: Context,
    private val onUpdate: (Location) -> Unit = {}
) {
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000)
        .setMinUpdateIntervalMillis(500)
        .build()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            if (location.accuracy > MAX_ERROR_METERS) return
            latest = location
            onUpdate(location)
        }
    }

    /** The best known position. Until the first accurate fix, the phone's last known one. */
    var latest: Location? = null
        private set

    /** Whether the phone is being driven just now, as far as its latest position tells. */
    val isMoving: Boolean
        get() {
            val location = latest ?: return false
            val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
            return age < MAX_AGE_NANOS && location.speed >= MIN_MOVING_SPEED
        }

    @SuppressLint("MissingPermission") // Covered by the check below.
    fun start() {
        if (!isPermitted(context)) return
        client.lastLocation.addOnSuccessListener { if (latest == null) latest = it }
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
    }

    fun stop() {
        client.removeLocationUpdates(callback)
    }

    companion object {
        private const val MAX_ERROR_METERS = 20
        private const val MAX_AGE_NANOS = 5_000_000_000L
        private const val MIN_MOVING_SPEED = 2.5f // Metres per second, or 9 km/h.

        val PERMISSIONS = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        fun isPermitted(context: Context) = PERMISSIONS.any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
