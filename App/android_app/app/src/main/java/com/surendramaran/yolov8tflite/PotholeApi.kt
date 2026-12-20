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
import java.net.URL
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

/** Talks to Server/server2.py. Calls return at once; the work happens in the background. */
object PotholeApi {
    private const val TAG = "PotholeApi"
    private const val TIMEOUT_MILLIS = 10_000

    private val uploads = Executors.newSingleThreadExecutor()
    private val downloads = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())

    fun uploadDetection(id: String, location: Location, motion: MotionSamples) = upload(id) {
        val body = JSONObject()
            .put("type", "detection")
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("accelerometer", motion.accelerometer.toJson())
            .put("gyroscope", motion.gyroscope.toJson())
            .toString()
            .toByteArray()
        post(id, "application/json", body.size.toLong()) { it.outputStream.write(body) }
    }

    /** Uploads [photo] and deletes it once the server has it. */
    fun uploadPhoto(id: String, photo: File) = upload(id) {
        post(id, "image/jpeg", photo.length()) { connection ->
            photo.inputStream().use { it.copyTo(connection.outputStream) }
        }
        photo.delete()
    }

    /** Calls [onResult] on the main thread, with null when the server can't be reached. */
    fun fetchPotholes(onResult: (List<Pothole>?) -> Unit) {
        downloads.execute {
            val potholes = try {
                val response = request("/potholes") { connection ->
                    connection.inputStream.bufferedReader().use { it.readText() }
                }
                parsePotholes(response)
            } catch (e: Exception) {
                Log.e(TAG, "Could not load potholes", e)
                null
            }
            mainThread.post { onResult(potholes) }
        }
    }

    private fun upload(id: String, send: () -> Unit) {
        uploads.execute {
            try {
                send()
            } catch (e: Exception) {
                Log.e(TAG, "Upload failed for detection $id", e)
            }
        }
    }

    private fun post(
        id: String,
        contentType: String,
        length: Long,
        writeBody: (HttpURLConnection) -> Unit
    ) = request("/upload") { connection ->
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(length)
        connection.setRequestProperty("Content-Type", contentType)
        connection.setRequestProperty("Detection-ID", id)
        writeBody(connection)
    }

    /** Runs [exchange], then fails unless the server answered 200. */
    private fun <T> request(path: String, exchange: (HttpURLConnection) -> T): T {
        val connection = URL(BuildConfig.SERVER_URL + path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            val result = exchange(connection)
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw IOException("$path returned $status")
            return result
        } finally {
            connection.disconnect()
        }
    }

    private fun parsePotholes(response: String): List<Pothole> {
        val rows = JSONObject(response).getJSONArray("potholes")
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
