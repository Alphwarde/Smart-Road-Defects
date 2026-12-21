package com.surendramaran.yolov8tflite

import android.os.Bundle
import android.view.Gravity
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.surendramaran.yolov8tflite.databinding.FragmentVehicleFormBinding
import com.surendramaran.yolov8tflite.databinding.FragmentVehiclesBinding
import com.surendramaran.yolov8tflite.databinding.ItemVehicleBinding

class VehiclesFragment : Fragment(R.layout.fragment_vehicles) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentVehiclesBinding.bind(view)
        Profiles.current.observe(viewLifecycleOwner) { profile ->
            binding.add.isEnabled = profile != null
            binding.vehicles.isVisible = !profile?.vehicles.isNullOrEmpty()
            binding.vehicles.removeAllViews()
            profile?.vehicles?.forEachIndexed { index, vehicle ->
                val row = ItemVehicleBinding.inflate(layoutInflater, binding.vehicles, true)
                row.name.text = vehicle.name
                row.year.text = vehicle.year.toString()
                row.more.setOnClickListener { button ->
                    button.showMenu(listOf(getString(R.string.edit), getString(R.string.delete)), narrow = true) {
                        if (it == 0) home.open(VehicleFormFragment.editing(index))
                        else Profiles.save(profile.withoutVehicle(index), ::showProblem)
                    }
                }
            }
        }
        binding.add.setOnClickListener { home.open(VehicleFormFragment()) }
    }
}

/** Adds a vehicle, or changes the one at [editing]'s index. */
class VehicleFormFragment : Fragment(R.layout.fragment_vehicle_form) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentVehicleFormBinding.bind(view)
        val index = arguments?.getInt(INDEX)
        val old = index?.let { Profiles.current.value?.vehicles?.getOrNull(it) }
        if (old != null) {
            binding.title.setText(R.string.vehicle_info)
            binding.save.setText(R.string.save)
            binding.save.icon = null
            binding.save.gravity = Gravity.CENTER
        }
        val car = CarPicker(binding.make, binding.model, old?.make, old?.model, old?.year)
        binding.back.setOnClickListener { home.goBack() }
        binding.save.setOnClickListener { button ->
            val vehicle = car.vehicle
            val profile = Profiles.current.value
            if (vehicle == null || profile == null) {
                showProblem(Problem(null, R.string.choose_vehicle_first))
                return@setOnClickListener
            }
            button.isEnabled = false
            Profiles.save(profile.withVehicle(vehicle, index.takeIf { old != null })) { problem ->
                button.isEnabled = true
                if (problem != null) showProblem(problem) else if (isResumed) home.goBack()
            }
        }
    }

    companion object {
        private const val INDEX = "index"

        fun editing(index: Int) = VehicleFormFragment().apply { arguments = bundleOf(INDEX to index) }
    }
}
