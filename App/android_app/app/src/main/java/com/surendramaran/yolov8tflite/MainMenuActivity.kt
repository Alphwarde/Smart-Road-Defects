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

        binding.menuSpinner.adapter =
            ArrayAdapter.createFromResource(this, R.array.spinner_items, R.layout.spinner_item)
        binding.menuSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                // Position 0 is the "Menu" title. Going back to it lets the same page be reopened.
                val page = WEBSITE_PAGES.getOrNull(position - 1) ?: return
                parent.setSelection(0)
                openWebsite(page)
            }

            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
    }

    private fun openWebsite(page: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.WEBSITE_URL + page)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.website_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        /** Same order as R.array.spinner_items, after its title. */
        val WEBSITE_PAGES = listOf("/", "/contact", "/team")
    }
}
