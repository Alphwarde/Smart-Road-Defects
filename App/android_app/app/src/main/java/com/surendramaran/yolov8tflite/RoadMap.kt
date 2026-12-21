package com.surendramaran.yolov8tflite

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.text.SpannableStringBuilder
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.text.color
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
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
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The map: streets coloured by road health, potholes, routes, their ends, and the driver.
 * Anything shown before the map has loaded appears once it has.
 */
class RoadMap(
    private val view: MapView,
    lifecycle: Lifecycle,
    private val onTap: (GeoPoint) -> Unit = {},
    private val onAreaShown: (GeoArea) -> Unit
) : DefaultLifecycleObserver {

    private val context: Context = view.context
    private var map: MapLibreMap? = null
    private var style: Style? = null

    private var streets: List<RoadSection> = emptyList()
    private var potholes: List<Pothole> = emptyList()
    private var routes: List<RoadRoute> = emptyList()
    private var selected = 0
    private var ends: List<GeoPoint> = emptyList()
    private var location: Location? = null
    private var driving = false
    private var following = true

    init {
        // The map draws with its own engine, which has to be told about each step of the screen's
        // life. Observing also delivers the steps that have already happened.
        view.onCreate(null)
        view.getMapAsync(::setUp)
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) = view.onStart()
    override fun onResume(owner: LifecycleOwner) = view.onResume()
    override fun onPause(owner: LifecycleOwner) = view.onPause()
    override fun onStop(owner: LifecycleOwner) = view.onStop()

    override fun onDestroy(owner: LifecycleOwner) {
        map = null
        style = null
        view.onDestroy()
    }

    fun showStreets(streets: List<RoadSection>) {
        this.streets = streets
        style?.draw(STREETS, streets)
    }

    fun showPotholes(potholes: List<Pothole>) {
        this.potholes = potholes
        drawPotholes()
    }

    fun showRoutes(routes: List<RoadRoute>, selected: Int, ends: List<GeoPoint>) {
        if (routes == this.routes && selected == this.selected && ends == this.ends) return
        val isNew = this.routes != routes
        this.routes = routes
        this.selected = selected
        this.ends = ends
        drawRoutes()
        if (isNew && routes.isNotEmpty() && !driving) frame()
    }

    fun onLocation(location: Location) {
        val isFirst = this.location == null
        this.location = location
        val component = map?.locationComponent ?: return
        if (!component.isLocationComponentActivated) return
        component.forceLocationUpdate(location)
        if (isFirst && following) follow()
    }

    /** Keeps the map on the driver: from above when looking around, tilted ahead when [driving]. */
    fun follow(driving: Boolean = this.driving) {
        this.driving = driving
        following = true
        val component = map?.locationComponent ?: return
        if (!component.isLocationComponentActivated) return
        component.renderMode = if (driving) RenderMode.GPS else RenderMode.NORMAL
        if (driving) {
            component.setCameraMode(CameraMode.TRACKING_GPS, CAMERA_MILLIS, 17.0, null, 45.0, null)
        } else {
            component.setCameraMode(CameraMode.TRACKING, CAMERA_MILLIS, 15.0, 0.0, 0.0, null)
        }
    }

    /** Shows the driver, once the app may know where they are. */
    @SuppressLint("MissingPermission") // Covered by the check.
    fun showMyLocation() {
        val component = map?.locationComponent ?: return
        val style = style ?: return
        if (component.isLocationComponentActivated || !LocationTracker.isPermitted(context)) return
        component.activateLocationComponent(
            LocationComponentActivationOptions.builder(context, style)
                .useDefaultLocationEngine(false)
                .locationComponentOptions(
                    LocationComponentOptions.builder(context)
                        .foregroundDrawable(R.drawable.location_dot)
                        .gpsDrawable(R.drawable.location_arrow)
                        .accuracyColor(colorOf(R.color.brand_orange))
                        .build()
                )
                .build()
        )
        component.isLocationComponentEnabled = true
        location?.let {
            component.forceLocationUpdate(it)
            if (following) follow()
        }
    }

    private fun setUp(map: MapLibreMap) {
        this.map = map
        map.uiSettings.isCompassEnabled = false
        map.setStyle(MAP_STYLE) { style ->
            this.style = style
            addLayers(style)
            style.draw(STREETS, streets)
            drawPotholes()
            drawRoutes()
            if (routes.isNotEmpty() && !driving) frame()
            showMyLocation()
        }
        map.addOnCameraIdleListener {
            val visible = map.projection.visibleRegion.latLngBounds
            if (map.cameraPosition.zoom >= STREETS_FROM_ZOOM) {
                onAreaShown(
                    GeoArea(
                        visible.latitudeSouth, visible.longitudeWest,
                        visible.latitudeNorth, visible.longitudeEast
                    )
                )
            }
        }
        map.addOnMapClickListener {
            onTap(GeoPoint(it.latitude, it.longitude))
            false
        }
    }

    private fun addLayers(style: Style) {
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
        style.addSource(GeoJsonSource(POTHOLES))
        style.addLayer(
            CircleLayer(POTHOLES, POTHOLES).withProperties(
                circleRadius(7f), circleColor(get(COLOR)),
                circleStrokeColor(colorOf(android.R.color.white)), circleStrokeWidth(2f)
            ).apply { minZoom = POTHOLES_FROM_ZOOM }
        )
        style.addSource(GeoJsonSource(ENDS))
        style.addLayer(
            CircleLayer(ENDS, ENDS).withProperties(
                circleRadius(9f), circleColor(colorOf(R.color.text)),
                circleStrokeColor(colorOf(android.R.color.white)), circleStrokeWidth(3f)
            )
        )
    }

    private fun drawPotholes() {
        style?.setFeatures(POTHOLES, potholes.map {
            Feature.fromGeometry(it.point.toPoint()).colored(it.severity.color)
        })
    }

    private fun drawRoutes() {
        val style = style ?: return
        style.draw(ROUTE, routes.getOrNull(selected)?.sections.orEmpty())
        val others = routes.filterIndexed { index, _ -> index != selected }
        style.setFeatures(OTHER_ROUTES, others.map { line(it.line, R.color.route_other) })
        style.setFeatures(ENDS, ends.map { Feature.fromGeometry(it.toPoint()) })
    }

    private fun frame() {
        following = false
        val bounds = LatLngBounds.Builder()
        for (route in routes) {
            for (point in route.line) bounds.include(LatLng(point.latitude, point.longitude))
        }
        val edge = (40 * context.resources.displayMetrics.density).roundToInt()
        map?.locationComponent?.let {
            if (it.isLocationComponentActivated) it.cameraMode = CameraMode.NONE
        }
        // Posted, so that the layout has made room for the list of routes.
        view.post {
            map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), edge))
        }
    }

    private fun Style.draw(source: String, sections: List<RoadSection>) =
        setFeatures(source, sections.map { line(it.line, it.health.color) })

    private fun Style.setFeatures(source: String, features: List<Feature>) {
        getSourceAs<GeoJsonSource>(source)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun line(points: List<GeoPoint>, @ColorRes color: Int) =
        Feature.fromGeometry(LineString.fromLngLats(points.map { it.toPoint() })).colored(color)

    private fun Feature.colored(@ColorRes color: Int) = apply {
        addStringProperty(COLOR, "#%06X".format(Locale.ROOT, colorOf(color) and 0xFFFFFF))
    }

    private fun GeoPoint.toPoint() = Point.fromLngLat(longitude, latitude)

    private fun colorOf(@ColorRes color: Int) = ContextCompat.getColor(context, color)

    private companion object {
        // Its roads are grey, so the only coloured ones are ours.
        const val MAP_STYLE = "https://tiles.openfreemap.org/styles/positron"
        const val STREETS_FROM_ZOOM = 12.0
        const val POTHOLES_FROM_ZOOM = 14f
        const val CAMERA_MILLIS = 750L

        // Names of the things drawn on the map.
        const val STREETS = "streets"
        const val POTHOLES = "potholes"
        const val OTHER_ROUTES = "other-routes"
        const val ROUTE = "route"
        const val ENDS = "ends"
        const val COLOR = "color"
    }
}

/** What the colours of the streets and of the potholes mean. */
fun Context.roadLegend() = SpannableStringBuilder().apply {
    fun add(symbol: String, @ColorRes color: Int, @StringRes label: Int) {
        color(ContextCompat.getColor(this@roadLegend, color)) { append("$symbol ") }
        append(getString(label)).append("    ")
    }
    for (health in RoadHealth.entries) add("▬", health.color, health.label)
    append("\n")
    for (severity in Severity.entries.reversed()) add("●", severity.color, severity.label)
}

fun Context.describeTime(seconds: Int): String {
    val minutes = (seconds / 60.0).roundToInt().coerceAtLeast(1)
    return if (minutes < 60) getString(R.string.minutes, minutes.toString())
    else getString(R.string.hours_minutes, "${minutes / 60}", "${minutes % 60}")
}

fun Context.describeLength(meters: Int): String =
    if (meters < 1000) getString(R.string.meters, "${(meters / 10.0).roundToInt() * 10}")
    else getString(R.string.kilometers, "%.1f".format(Locale.ROOT, meters / 1000.0))
