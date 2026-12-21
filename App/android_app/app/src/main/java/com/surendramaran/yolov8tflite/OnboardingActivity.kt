package com.surendramaran.yolov8tflite

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.annotation.ArrayRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import com.surendramaran.yolov8tflite.databinding.ActivityOnboardingBinding

/** What has been chosen so far, kept while the screen turns. */
class OnboardingViewModel : ViewModel() {
    var make: String? = null
    var model: String? = null
    var year: Int? = null
    var passengers = 0
    var distance: String? = null
    var city: String? = null
    var vehicle: Vehicle? = null
}

/** Asks a new driver about their car and their driving, in two steps. */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnboardingBinding
    private val chosen: OnboardingViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val car = CarPicker(binding.make, binding.model, chosen.make, chosen.model, chosen.year) { make, model, year ->
            chosen.make = make
            chosen.model = model
            chosen.year = year
        }
        binding.passengers.setUp(chosen.passengers) { chosen.passengers = it }
        binding.distance.setUpChoice(R.array.distances, Profile.DISTANCES, chosen.distance) { chosen.distance = it }
        binding.city.setUpChoice(R.array.cities, Profile.CITIES, chosen.city) { chosen.city = it }

        binding.next.setOnClickListener {
            chosen.vehicle = car.vehicle
            if (chosen.vehicle == null) show(Problem(null, R.string.choose_vehicle_first)) else showStep()
        }
        binding.complete.setOnClickListener { complete() }
        onBackPressedDispatcher.addCallback(this) {
            if (chosen.vehicle == null) finish() else {
                chosen.vehicle = null
                showStep()
            }
        }
        showStep()
    }

    private fun showStep() {
        binding.stepVehicle.isVisible = chosen.vehicle == null
        binding.stepExtra.isVisible = chosen.vehicle != null
    }

    private fun complete() {
        if (chosen.distance == null || chosen.city == null) {
            show(Problem(null, R.string.choose_both_first))
            return
        }
        binding.complete.isEnabled = false
        val profile = Profile(
            vehicles = listOfNotNull(chosen.vehicle),
            passengers = chosen.passengers,
            dailyDistance = chosen.distance,
            city = chosen.city
        )
        Profiles.save(profile) { problem ->
            binding.complete.isEnabled = true
            if (problem != null) show(problem)
            // Home also leads to the sign-in page when the session has ended.
            if (problem == null || !Session.isSignedIn) {
                startActivity(Intent(this, HomeActivity::class.java))
                finish()
            }
        }
    }
}

/** A closed list whose [values] are stored and whose [names] are shown. */
fun TextView.setUpChoice(@ArrayRes names: Int, values: List<String>, start: String?, onPick: (String) -> Unit) {
    val shown = resources.getStringArray(names).toList()
    var picked = values.indexOf(start)
    if (picked >= 0) text = shown[picked]
    setOnClickListener {
        showMenu(shown, picked) {
            picked = it
            text = shown[it]
            onPick(values[it])
        }
    }
}
