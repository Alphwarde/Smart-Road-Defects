package com.surendramaran.yolov8tflite

import android.content.Intent
import android.location.Location
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.text.color
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.surendramaran.yolov8tflite.databinding.FragmentMapBinding
import com.surendramaran.yolov8tflite.databinding.ItemPlaceBinding
import org.maplibre.android.MapLibre

/** Streets coloured by road health, the potholes on them, and routes between two places with the healthiest suggested. */
class MapFragment : Fragment() {

    private val viewModel: MapViewModel by activityViewModels()
    private var binding: FragmentMapBinding? = null
    private var map: RoadMap? = null
    private lateinit var locationTracker: LocationTracker

    /** The field being filled in, by searching or, when [pickingOnMap], by tapping the map. */
    private var active: EditText? = null
    private var pickingOnMap = false

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (LocationTracker.isPermitted(requireContext())) {
                locationTracker.start()
                map?.showMyLocation()
            } else {
                Toast.makeText(requireContext(), R.string.location_permission_denied, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        locationTracker = LocationTracker(requireContext(), ::onLocation)
        if (!LocationTracker.isPermitted(requireContext())) {
            permissionRequest.launch(LocationTracker.PERMISSIONS)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        MapLibre.getInstance(requireContext()) // Must come before the layout's MapView.
        return FragmentMapBinding.inflate(inflater, container, false).also { binding = it }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = binding!!
        val map = RoadMap(binding.map, viewLifecycleOwner.lifecycle, ::onMapTap, viewModel::showStreets)
        this.map = map
        binding.legend.text = requireContext().roadLegend()
        binding.myLocation.setOnClickListener { map.follow() }
        setUpField(binding.from)
        setUpField(binding.to)
        binding.setOnMap.setOnClickListener {
            pickingOnMap = true
            showSuggestions()
            hideKeyboard()
            Toast.makeText(requireContext(), R.string.tap_map, Toast.LENGTH_SHORT).show()
        }
        binding.places.setOnItemClickListener { list, _, position, _ ->
            choose((list.getItemAtPosition(position) as Choice).place)
        }
        binding.start.setOnClickListener {
            val state = viewModel.state.value!!
            PlannedTrip.set(state.to ?: return@setOnClickListener, state.routes[state.selected])
            startActivity(Intent(requireContext(), DriveActivity::class.java))
        }
        viewModel.streets.observe(viewLifecycleOwner, map::showStreets)
        viewModel.potholes.observe(viewLifecycleOwner, map::showPotholes)
        viewModel.state.observe(viewLifecycleOwner, ::render)
    }

    override fun onStart() {
        super.onStart()
        locationTracker.start()
        viewModel.loadPotholes()
    }

    override fun onStop() {
        locationTracker.stop()
        super.onStop()
    }

    override fun onDestroyView() {
        active = null
        map = null
        binding = null
        super.onDestroyView()
    }

    private fun onLocation(location: Location) {
        viewModel.here = GeoPoint(location.latitude, location.longitude)
        map?.onLocation(location)
    }

    private fun setUpField(field: EditText) {
        // The text of a field comes from the route, not from what was typed before.
        field.isSaveEnabled = false
        field.setOnFocusChangeListener { _, focused -> if (focused) edit(field) }
        field.setOnClickListener { if (active !== field || pickingOnMap) edit(field) }
        field.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                viewModel.search(field.text.toString())
            }
            true
        }
    }

    private fun edit(field: EditText) {
        active = field
        pickingOnMap = false
        field.post(field::selectAll)
        viewModel.endSearch()
        showSuggestions()
    }

    private fun onMapTap(point: GeoPoint) {
        if (pickingOnMap) choose(Place(getString(R.string.dropped_pin), "", point)) else stopEditing()
    }

    private fun choose(place: Place?) {
        val isStart = active === binding?.from
        stopEditing()
        viewModel.choose(isStart, place)
    }

    private fun stopEditing() {
        hideKeyboard()
        active?.clearFocus()
        active = null
        pickingOnMap = false
        viewModel.endSearch()
        render(viewModel.state.value!!)
    }

    private fun render(state: MapState) {
        if (!home.checkSession()) return
        val binding = binding ?: return
        // What is being typed stays until something is chosen.
        if (active !== binding.from) {
            val myLocation = if (state.to == null) "" else getString(R.string.my_location)
            binding.from.setText(state.from?.name ?: myLocation)
        }
        if (active !== binding.to) binding.to.setText(state.to?.name)
        binding.progress.isVisible = state.busy
        binding.message.isVisible = state.problem != null
        binding.message.text = state.problem?.let { it.text ?: getString(it.textRes) }
        showSuggestions()

        binding.routePanel.isVisible = state.routes.isNotEmpty()
        // Directions follow the driver, so a route can only be started where the driver is.
        binding.start.isVisible = state.from == null
        if (state.routes.isNotEmpty()) showChoices(state)
        map?.showRoutes(state.routes, state.selected, listOfNotNull(state.from?.point, state.to?.point))
    }

    private fun showSuggestions() {
        val binding = binding ?: return
        val field = active
        binding.suggestions.isVisible = field != null && !pickingOnMap
        if (field == null) return
        val found = viewModel.state.value!!.places
        val recent = RecentPlaces.all()
        binding.recent.isVisible = found == null && recent.isNotEmpty()
        val places = (found ?: recent).map(::Choice)
        val here = listOf(Choice(null))
        binding.places.adapter =
            PlaceAdapter(if (field === binding.from && found == null) places + here else places)
    }

    private fun showChoices(state: MapState) = with(binding!!.routes) {
        setOnCheckedChangeListener(null)
        removeAllViews()
        state.routes.forEachIndexed { index, route ->
            addView(RadioButton(context).apply {
                id = index
                text = describe(route, hasChoice = state.routes.size > 1)
                setPadding(paddingLeft, 12, 0, 12)
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        check(state.selected)
        setOnCheckedChangeListener { _, index -> viewModel.select(index) }
    }

    private fun describe(route: RoadRoute, hasChoice: Boolean) = SpannableStringBuilder().apply {
        val context = requireContext()
        val time = context.describeTime(route.seconds)
        append(getString(R.string.route_summary, time, context.describeLength(route.meters)))
        if (route.suggested && hasChoice) append("  ·  ").append(getString(R.string.route_healthiest))
        append("\n")
        color(ContextCompat.getColor(context, route.health.color)) { append("● ") }
        append(resources.getQuantityString(R.plurals.pothole_count, route.potholes, route.potholes))
    }

    private fun hideKeyboard() {
        ContextCompat.getSystemService(requireContext(), InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(requireView().windowToken, 0)
    }

    /** A row in the list. Without a [place] it stands for the driver's own position. */
    private class Choice(val place: Place?)

    private inner class PlaceAdapter(choices: List<Choice>) :
        ArrayAdapter<Choice>(requireContext(), R.layout.item_place, choices) {

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView?.let(ItemPlaceBinding::bind)
                ?: ItemPlaceBinding.inflate(layoutInflater, parent, false)
            val place = getItem(position)!!.place
            row.name.text = place?.name ?: getString(R.string.my_location)
            row.address.text = place?.address
            row.address.isVisible = !place?.address.isNullOrEmpty()
            return row.root
        }
    }
}
