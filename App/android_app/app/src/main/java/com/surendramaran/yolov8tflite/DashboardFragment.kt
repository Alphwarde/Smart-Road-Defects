package com.surendramaran.yolov8tflite

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.surendramaran.yolov8tflite.databinding.FragmentDashboardBinding

/** The driver's totals, the car in use, and the button that starts detection. */
class DashboardFragment : Fragment(R.layout.fragment_dashboard) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDashboardBinding.bind(view)
        binding.connect.setOnClickListener {
            startActivity(Intent(requireContext(), DriveActivity::class.java))
        }
        Profiles.current.observe(viewLifecycleOwner) { profile ->
            binding.avoided.text = profile?.avoided?.toString() ?: UNKNOWN
            binding.detected.text = profile?.detected?.toString() ?: UNKNOWN
            binding.saved.text = profile?.let { getString(R.string.money, it.moneySaved.toString()) } ?: UNKNOWN

            binding.vehicle.text = profile?.vehicle?.toString() ?: getString(R.string.add_new_vehicle)
            binding.vehicle.setOnClickListener {
                when {
                    profile == null -> Unit
                    profile.vehicles.isEmpty() -> home.open(VehicleFormFragment())
                    else -> it.showMenu(profile.vehicles.map(Vehicle::toString), profile.current) { index ->
                        Profiles.save(profile.copy(current = index), ::showProblem)
                    }
                }
            }
        }
    }

    private companion object {
        const val UNKNOWN = "–"
    }
}

/** Tells the driver what went wrong, if the page is still open. */
fun Fragment.showProblem(problem: Problem?) {
    if (problem == null || !isAdded) return
    if (home.checkSession()) requireContext().show(problem)
}
