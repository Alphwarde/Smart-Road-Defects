package com.surendramaran.yolov8tflite

import android.app.Application
import android.content.Context
import android.content.SharedPreferences

class PotholeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Session.load(this)
        Profiles.reset()
    }
}

/**
 * The signed-in account's token, and what the app remembers for that account. All of it is forgotten
 * when the session ends, and its file is left out of backups (see res/xml).
 */
object Session {
    private const val TOKEN = "token"
    private lateinit var preferences: SharedPreferences

    @Volatile
    var token: String? = null
        private set

    val isSignedIn get() = token != null

    fun load(context: Context) {
        preferences = context.getSharedPreferences("session", Context.MODE_PRIVATE)
        token = preferences.getString(TOKEN, null)
        if (token == null) preferences.edit().clear().apply()
    }

    /** With [remember] off, the session ends when the app is closed. */
    fun start(newToken: String, remember: Boolean) {
        preferences.edit().clear().putString(TOKEN, newToken.takeIf { remember }).apply()
        token = newToken
    }

    fun end() {
        token = null
        preferences.edit().clear().apply()
    }

    fun read(name: String): String? = preferences.getString(name, null)

    fun write(name: String, value: String) {
        if (isSignedIn) preferences.edit().putString(name, value).apply()
    }
}
