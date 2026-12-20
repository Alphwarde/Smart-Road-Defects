package com.surendramaran.yolov8tflite

import android.app.Application
import android.content.Context
import android.content.SharedPreferences

class PotholeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Session.load(this)
    }
}

/** The signed-in account's token. Its file is left out of backups (see res/xml). */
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
    }

    /** With [remember] off, the session ends when the app is closed. */
    fun start(newToken: String, remember: Boolean) {
        token = newToken
        preferences.edit().putString(TOKEN, newToken.takeIf { remember }).apply()
    }

    fun end() {
        token = null
        preferences.edit().remove(TOKEN).apply()
    }
}
