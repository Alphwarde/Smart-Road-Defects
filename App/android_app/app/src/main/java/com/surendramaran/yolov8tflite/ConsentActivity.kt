package com.surendramaran.yolov8tflite

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.TextUtils
import androidx.appcompat.app.AppCompatActivity
import com.surendramaran.yolov8tflite.databinding.ActivityConsentBinding

/** Whether this phone's user has agreed to the terms and the privacy notice. */
object Consent {
    /** Raise this when the texts change in a way people should agree to again. */
    private const val VERSION = 1
    private const val AGREED = "agreed"

    private fun preferences(context: Context) =
        context.getSharedPreferences("consent", Context.MODE_PRIVATE)

    fun isGiven(context: Context) = preferences(context).getInt(AGREED, 0) >= VERSION

    fun give(context: Context) = preferences(context).edit().putInt(AGREED, VERSION).apply()
}

/** The first page: what the app collects and why. Nothing is sent before the user agrees. */
class ConsentActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityConsentBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.terms.text = getText(R.string.terms_text)
        binding.privacy.text = privacyNotice()
        binding.agree.setOnClickListener {
            Consent.give(this)
            startActivity(Intent(this, HomeActivity::class.java))
            finish()
        }
        binding.decline.setOnClickListener { finish() }
    }
}

/** The privacy notice, with the address to write to when the build has one. */
fun Context.privacyNotice(): CharSequence {
    val text = SpannableStringBuilder(getText(R.string.privacy_text))
    if (BuildConfig.CONTACT_EMAIL.isEmpty()) return text
    return text.append("\n\n")
        .append(TextUtils.expandTemplate(getText(R.string.privacy_contact), BuildConfig.CONTACT_EMAIL))
}
