package com.surendramaran.yolov8tflite

import android.annotation.SuppressLint
import android.location.Location
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.ColorRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat.getColor
import androidx.core.content.ContextCompat.getSystemService
import androidx.core.text.color
import androidx.core.view.isVisible
import com.surendramaran.yolov8tflite.databinding.ActivityNavigationBinding
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.roundToInt

/** A map coloured by road health, with routes to a destination and directions along the way. */
class NavigationActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNavigationBinding
    private lateinit var locationTracker: LocationTracker
    private val viewModel: NavigationViewModel by viewModels()
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var drawnRoutes: List<RoadRoute>? = null
    private var drawnSelection = 0
    private var wasDriving = false
    private var foundLocation = false

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (LocationTracker.isPermitted(this)) {
                locationTracker.start()
                showMyLocation()
            } else {
                Toast.makeText(this, R.string.location_permission_denied, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this) // Must come before the layout's MapView.
        binding = ActivityNavigationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        locationTracker = LocationTracker(this, ::onLocation)
        if (!LocationTracker.isPermitted(this)) permissionRequest.launch(LocationTracker.PERMISSIONS)

        binding.map.onCreate(savedInstanceState)
        binding.map.getMapAsync(::setUpMap)
        binding.legend.text = legend()
        binding.search.setOnEditorActionListener { view, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                viewModel.search(view.text.toString())
            }
            true
        }
        binding.places.setOnItemClickListener { list, _, position, _ ->
            viewModel.goTo(list.getItemAtPosition(position) as Place)
        }
        binding.drive.setOnClickListener {
            if (viewModel.state.value?.progress == null) viewModel.startDriving() else viewModel.back()
        }
        binding.myLocation.setOnClickListener { followMe() }
        onBackPressedDispatcher.addCallback(this) { if (!viewModel.back()) finish() }
    }

    private fun setUpMap(map: MapLibreMap) {
        this.map = map
        map.uiSettings.isCompassEnabled = false
        map.setStyle(MAP_STYLE) { style ->
            this.style = style
            // Roads go under the names, so streets stay readable.
            val names = style.layers.firstOrNull { it is SymbolLayer }?.id
            for ((id, width) in listOf(STREETS to 5f, OTHER_ROUTES to 5f, ROUTE to 8f)) {
                style.addSource(GeoJsonSource(id))
                val layer = LineLayer(id, id).withProperties(
                    lineColor(get(COLOR)), lineWidth(width),
                    lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)
                )
                if (names != null) style.addLayerBelow(layer, names) else style.addLayer(layer)
            }
            style.addSource(GeoJsonSource(DESTINATION))
            style.addLayer(
                CircleLayer(DESTINATION, DESTINATION).withProperties(
                    circleRadius(9f), circleColor(getColor(this, R.color.black)),
                    circleStrokeColor(getColor(this, android.R.color.white)), circleStrokeWidth(3f)
                )
            )
            showMyLocation()
            viewModel.streets.observe(this) { style.draw(STREETS, it) }
            viewModel.state.observe(this, ::render)
        }
        map.addOnCameraIdleListener {
            val visible = map.projection.visibleRegion.latLngBounds
            if (map.cameraPosition.zoom >= STREETS_FROM_ZOOM) {
                viewModel.showStreets(
                    GeoArea(
                        visible.latitudeSouth, visible.longitudeWest,
                        visible.latitudeNorth, visible.longitudeEast
                    )
                )
            }
        }
        map.addOnMapLongClickListener { point ->
            if (viewModel.state.value?.progress == null) {
                val place = GeoPoint(point.latitude, point.longitude)
                viewModel.goTo(Place(getString(R.string.dropped_pin), "", place))
            }
            true
        }
    }

    private fun render(state: NavigationState) {
        if (!Session.isSignedIn) return finish() // The menu asks for the password again.
        val driving = state.progress != null
        val choosing = !driving && state.routes.isNotEmpty()
        with(binding) {
            searchCard.isVisible = !driving
            places.isVisible = state.places.isNotEmpty()
            if (state.places.isNotEmpty()) places.adapter = PlaceAdapter(state.places)
            progress.isVisible = state.busy
            error.text = state.error ?: state.errorRes?.let(::getString)
            error.isVisible = !error.text.isNullOrEmpty()
            destination.text = state.destination?.name
            destination.isVisible = !driving && state.destination != null
            routes.isVisible = choosing
            drive.isVisible = driving || choosing
            drive.setText(if (driving) R.string.end else R.string.start)
            legend.isVisible = !driving
        }
        if (choosing) showChoices(state)
        showProgress(state)
        drawRoutes(state)

        if (driving != wasDriving) {
            val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (driving) window.addFlags(flag) else window.clearFlags(flag)
            if (driving) followMe()
        }
        wasDriving = driving
    }

    private fun showChoices(state: NavigationState) = with(binding.routes) {
        setOnCheckedChangeListener(null)
        removeAllViews()
        state.routes.forEachIndexed { index, route ->
            addView(RadioButton(context).apply {
                id = index
                text = describe(route)
                setPadding(paddingLeft, 12, 0, 12)
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        check(state.selected)
        setOnCheckedChangeListener { _, index -> viewModel.select(index) }
    }

    private fun describe(route: RoadRoute) = SpannableStringBuilder().apply {
        append(getString(R.string.route_summary, time(route.seconds), length(route.meters)))
        // Only worth saying when there is something to choose between.
        if (route.suggested && viewModel.state.value!!.routes.size > 1) {
            append("  ·  ").append(getString(R.string.route_healthiest))
        }
        append("\n")
        color(getColor(this@NavigationActivity, route.health.color)) { append("● ") }
        append(resources.getQuantityString(R.plurals.pothole_count, route.potholes, route.potholes))
    }

    private fun showProgress(state: NavigationState) = with(binding) {
        val now = state.progress
        instructionCard.isVisible = now != null
        remaining.isVisible = now != null
        potholeWarning.isVisible = now?.toPothole != null && !now.arrived
        if (now == null) return@with
        remaining.text = getString(R.string.route_summary, time(now.secondsLeft), length(now.remaining))
        stepDistance.isVisible = !now.arrived && !now.offRoute
        stepDistance.text = getString(R.string.step_in, length(now.toInstruction))
        instruction.text = when {
            now.arrived -> getString(R.string.arrived)
            now.offRoute -> getString(R.string.rerouting)
            else -> now.instruction
        }
        now.toPothole?.let { potholeWarning.text = getString(R.string.pothole_ahead, length(it)) }
    }

    private fun drawRoutes(state: NavigationState) {
        val style = style ?: return
        if (drawnRoutes === state.routes && drawnSelection == state.selected) return
        style.draw(ROUTE, state.route?.sections.orEmpty())
        val others = state.routes.filterIndexed { index, _ -> index != state.selected }
        style.setLines(OTHER_ROUTES, others.map { line(it.line, R.color.route_other) })
        val end = state.destination?.point
        style.getSourceAs<GeoJsonSource>(DESTINATION)?.setGeoJson(
            FeatureCollection.fromFeatures(
                listOfNotNull(end?.let { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) })
            )
        )
        if (drawnRoutes !== state.routes && state.progress == null && state.routes.isNotEmpty()) {
            frame(state.routes)
        }
        drawnRoutes = state.routes
        drawnSelection = state.selected
    }

    private fun onLocation(location: Location) {
        viewModel.onLocation(GeoPoint(location.latitude, location.longitude))
        val component = map?.locationComponent ?: return
        if (!component.isLocationComponentActivated) return
        component.forceLocationUpdate(location)
        if (!foundLocation) {
            foundLocation = true
            if (viewModel.state.value?.routes.isNullOrEmpty()) followMe()
        }
    }

    /** Keeps the map on the driver: from above when looking around, tilted ahead when driving. */
    private fun followMe() {
        val component = map?.locationComponent ?: return
        if (!component.isLocationComponentActivated) return
        val driving = viewModel.state.value?.progress != null
        component.renderMode = if (driving) RenderMode.GPS else RenderMode.NORMAL
        if (driving) {
            component.setCameraMode(CameraMode.TRACKING_GPS, CAMERA_MILLIS, 17.0, null, 45.0, null)
        } else {
            component.setCameraMode(CameraMode.TRACKING, CAMERA_MILLIS, 15.0, 0.0, 0.0, null)
        }
    }

    @SuppressLint("MissingPermission") // Covered by the check.
    private fun showMyLocation() {
        val component = map?.locationComponent ?: return
        val style = style ?: return
        if (component.isLocationComponentActivated || !LocationTracker.isPermitted(this)) return
        component.activateLocationComponent(
            LocationComponentActivationOptions.builder(this, style).useDefaultLocationEngine(false).build()
        )
        component.isLocationComponentEnabled = true
        locationTracker.latest?.let(::onLocation)
    }

    private fun frame(routes: List<RoadRoute>) {
        val bounds = LatLngBounds.Builder()
        for (route in routes) for (point in route.line) bounds.include(LatLng(point.latitude, point.longitude))
        val edge = (48 * resources.displayMetrics.density).roundToInt()
        val top = edge + binding.searchCard.height
        map?.locationComponent?.let { if (it.isLocationComponentActivated) it.cameraMode = CameraMode.NONE }
        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), edge, top, edge, edge))
    }

    private fun Style.draw(source: String, sections: List<RoadSection>) =
        setLines(source, sections.map { line(it.line, it.health.color) })

    private fun Style.setLines(source: String, lines: List<Feature>) {
        getSourceAs<GeoJsonSource>(source)?.setGeoJson(FeatureCollection.fromFeatures(lines))
    }

    private fun line(points: List<GeoPoint>, @ColorRes color: Int): Feature {
        val feature = Feature.fromGeometry(
            LineString.fromLngLats(points.map { Point.fromLngLat(it.longitude, it.latitude) })
        )
        feature.addStringProperty(COLOR, "#%06X".format(getColor(this, color) and 0xFFFFFF))
        return feature
    }

    private fun legend() = SpannableStringBuilder().apply {
        for (health in RoadHealth.entries) {
            if (isNotEmpty()) append("    ")
            color(getColor(this@NavigationActivity, health.color)) { append("● ") }
            append(getString(health.label))
        }
    }

    private fun time(seconds: Int): String {
        val minutes = (seconds / 60.0).roundToInt().coerceAtLeast(1)
        return if (minutes < 60) getString(R.string.minutes, minutes)
        else getString(R.string.hours_minutes, minutes / 60, minutes % 60)
    }

    private fun length(meters: Int) =
        if (meters < 1000) getString(R.string.meters, (meters / 10.0).roundToInt() * 10)
        else getString(R.string.kilometers, meters / 1000.0)

    private fun hideKeyboard() {
        getSystemService(this, InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(binding.search.windowToken, 0)
        binding.search.clearFocus()
    }

    // The map draws with its own engine, which has to be told about each of these.

    override fun onStart() {
        super.onStart()
        binding.map.onStart()
        locationTracker.start()
    }

    override fun onResume() {
        super.onResume()
        binding.map.onResume()
    }

    override fun onPause() {
        binding.map.onPause()
        super.onPause()
    }

    override fun onStop() {
        locationTracker.stop()
        binding.map.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.map.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        binding.map.onLowMemory()
    }

    override fun onDestroy() {
        map = null
        style = null
        binding.map.onDestroy()
        super.onDestroy()
    }

    private inner class PlaceAdapter(places: List<Place>) :
        ArrayAdapter<Place>(this, android.R.layout.simple_list_item_2, android.R.id.text1, places) {

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            super.getView(position, convertView, parent).apply {
                val place = getItem(position)!!
                findViewById<TextView>(android.R.id.text1).text = place.name
                findViewById<TextView>(android.R.id.text2).text = place.address
            }
    }

    private companion object {
        // Its roads are grey, so the only coloured ones are ours.
        const val MAP_STYLE = "https://tiles.openfreemap.org/styles/positron"
        const val STREETS_FROM_ZOOM = 12.0
        const val CAMERA_MILLIS = 750L

        // Names of the things drawn on the map.
        const val STREETS = "streets"
        const val OTHER_ROUTES = "other-routes"
        const val ROUTE = "route"
        const val DESTINATION = "destination"
        const val COLOR = "color"
    }
}
