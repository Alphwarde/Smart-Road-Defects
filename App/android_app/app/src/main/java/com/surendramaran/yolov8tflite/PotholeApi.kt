package com.surendramaran.yolov8tflite

import android.location.Location
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/** A classified pothole, as reported by the server. */
data class Pothole(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val severity: String,
    val maxAccel: Double,
    val maxGyro: Double
)

/** Pothole reports and the pothole list. Calls return at once; the work happens in the background. */
object PotholeApi {
    private const val TAG = "PotholeApi"

    private val uploads = Executors.newSingleThreadExecutor()
    private val downloads = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())

    fun uploadDetection(id: String, location: Location, motion: MotionSamples) = upload(id) {
        val body = JSONObject()
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("accelerometer", motion.accelerometer.toJson())
            .put("gyroscope", motion.gyroscope.toJson())
        ServerConnection.post("/upload", body, it, mapOf("Detection-ID" to id))
    }

    /** Uploads [photo] and deletes it once the server has it. */
    fun uploadPhoto(id: String, photo: File) = upload(id) {
        ServerConnection.postJpeg("/upload", photo, it, mapOf("Detection-ID" to id))
        photo.delete()
    }

    /** Forgets the session here at once, and on the server after any waiting uploads. */
    fun signOut() {
        val token = Session.token ?: return
        Session.end()
        uploads.execute {
            try {
                ServerConnection.delete("/sessions", token)
            } catch (e: IOException) {
                Log.e(TAG, "Could not end the session on the server", e)
            }
        }
    }

    /** Calls [onResult] on the main thread, with null when the server can't be reached. */
    fun fetchPotholes(onResult: (List<Pothole>?) -> Unit) {
        downloads.execute {
            val potholes = try {
                parsePotholes(ServerConnection.get("/potholes"))
            } catch (e: Exception) {
                Log.e(TAG, "Could not load potholes", e)
                null
            }
            mainThread.post { onResult(potholes) }
        }
    }

    /** Uses the token from the moment of the call, so signing out doesn't break waiting uploads. */
    private fun upload(id: String, send: (token: String?) -> Unit) {
        val token = Session.token
        uploads.execute {
            try {
                send(token)
            } catch (e: Exception) {
                Log.e(TAG, "Upload failed for detection $id", e)
                val expired = e is ServerException && e.status == HttpURLConnection.HTTP_UNAUTHORIZED
                if (expired && token == Session.token) Session.end()
            }
        }
    }

    private fun parsePotholes(response: JSONObject): List<Pothole> {
        val rows = response.getJSONArray("potholes")
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Pothole(
                id = row.getString("detection_id"),
                latitude = row.getDouble("latitude"),
                longitude = row.getDouble("longitude"),
                severity = row.getString("severity"),
                maxAccel = row.getDouble("max_accel"),
                maxGyro = row.getDouble("max_gyro")
            )
        }
    }

    private fun List<FloatArray>.toJson() = JSONArray().also { rows ->
        for (reading in this) {
            rows.put(JSONArray().also { row -> reading.forEach { row.put(it.toDouble()) } })
        }
    }
}
