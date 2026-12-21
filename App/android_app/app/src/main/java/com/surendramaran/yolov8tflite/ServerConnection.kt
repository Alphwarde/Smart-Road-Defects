package com.surendramaran.yolov8tflite

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** The server answered, but refused. Its message is written for the user. */
class ServerException(val status: Int, message: String) : IOException(message)

/** Blocking requests to Server/server2.py. Call from a background thread. */
object ServerConnection {
    private const val TIMEOUT_MILLIS = 20_000

    fun get(path: String, token: String? = null): JSONObject = request("GET", path, token)

    fun delete(path: String, token: String): JSONObject = request("DELETE", path, token)

    fun put(path: String, body: JSONObject, token: String): JSONObject = send("PUT", path, body, token)

    fun post(
        path: String,
        body: JSONObject,
        token: String? = null,
        headers: Map<String, String> = emptyMap()
    ): JSONObject = send("POST", path, body, token, headers)

    private fun send(
        method: String,
        path: String,
        body: JSONObject,
        token: String?,
        headers: Map<String, String> = emptyMap()
    ): JSONObject {
        val bytes = body.toString().toByteArray()
        return request(
            method, path, token, headers + ("Content-Type" to "application/json"),
            bytes.size.toLong(), bytes.inputStream()
        )
    }

    fun postJpeg(
        path: String,
        photo: File,
        token: String?,
        headers: Map<String, String>
    ): JSONObject = request(
        "POST", path, token, headers + ("Content-Type" to "image/jpeg"),
        photo.length(), photo.inputStream()
    )

    private fun request(
        method: String,
        path: String,
        token: String? = null,
        headers: Map<String, String> = emptyMap(),
        length: Long = 0,
        body: InputStream? = null
    ): JSONObject = body.use {
        val connection = URL(BuildConfig.SERVER_URL + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(length)
                connection.outputStream.use { body.copyTo(it) }
            }

            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw IOException("$method $path returned $status without JSON", e)
            }
            if (status >= 400) throw ServerException(status, json.optString("message"))
            json
        } finally {
            connection.disconnect()
        }
    }
}
