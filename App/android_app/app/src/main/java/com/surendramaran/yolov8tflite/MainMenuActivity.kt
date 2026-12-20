package com.surendramaran.yolov8tflite

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.surendramaran.yolov8tflite.databinding.ActivityMainMenuBinding

class MainMenuActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityMainMenuBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnOpenCamera.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
        }
        binding.btnOpenMap.setOnClickListener {
            startActivity(Intent(this, MapActivity::class.java))
        }
        binding.btnNavigate.setOnClickListener {
            startActivity(Intent(this, NavigationActivity::class.java))
        }

        binding.menuSpinner.adapter =
            ArrayAdapter.createFromResource(this, R.array.spinner_items, R.layout.spinner_item)
        binding.menuSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                // Position 0 is the "Menu" title. Going back to it lets the same item be reused.
                if (position == 0) return
                parent.setSelection(0)
                val page = WEBSITE_PAGES.getOrNull(position - 1)
                if (page != null) openWebsite(page) else signOut()
            }

            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
    }

    /** Also runs on return from another screen, where the server may have ended the session. */
    override fun onStart() {
        super.onStart()
        if (!Session.isSignedIn) openSignIn()
    }

    private fun signOut() {
        PotholeApi.signOut()
        openSignIn()
    }

    private fun openSignIn() {
        startActivity(Intent(this, AccountActivity::class.java))
        finish()
    }

    private fun openWebsite(page: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.WEBSITE_URL + page)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.website_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        /** Same order as R.array.spinner_items, between its title and "Sign out". */
        val WEBSITE_PAGES = listOf("/", "/contact", "/team")
    }
}
