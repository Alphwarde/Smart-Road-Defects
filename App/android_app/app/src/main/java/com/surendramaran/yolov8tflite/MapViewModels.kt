package com.surendramaran.yolov8tflite

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.Executors

private const val TAG = "MapViewModels"

/** Background requests for a screen with a map, and the coloured streets and potholes on it. */
abstract class RoadViewModel : ViewModel() {

    private val requests = Executors.newSingleThreadExecutor()
    private val streetRequests = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())
    private val mutableStreets = MutableLiveData<List<RoadSection>>(emptyList())
    private val mutablePotholes = MutableLiveData<List<Pothole>>(emptyList())
    private val mutablePotholesFailed = MutableLiveData(false)
    val streets: LiveData<List<RoadSection>> = mutableStreets
    val potholes: LiveData<List<Pothole>> = mutablePotholes
    val potholesFailed: LiveData<Boolean> = mutablePotholesFailed

    private var loadedArea: GeoArea? = null
    private var streetsBusy = false
    private var latestRequest = 0

    /** Loads a wider area than is visible, so small moves need no request. */
    fun showStreets(visible: GeoArea) {
        if (streetsBusy || loadedArea?.contains(visible) == true) return
        streetsBusy = true
        val area = visible.widened()
        streetRequests.execute {
            val result = runCatching { RoadApi.streets(area) }
            mainThread.post {
                streetsBusy = false
                result.onSuccess {
                    loadedArea = area
                    mutableStreets.value = it
                }.onFailure { Log.e(TAG, "Could not load streets", it) }
            }
        }
    }

    fun loadPotholes() {
        PotholeApi.fetchPotholes {
            mutablePotholesFailed.value = it == null
            if (it != null) mutablePotholes.value = it
        }
    }

    /** Runs [work] in the background. Its result is dropped if another request was made since. */
    protected fun <T> request(work: () -> T, onFailure: (Problem) -> Unit, onDone: (T) -> Unit) {
        val request = ++latestRequest
        requests.execute {
            val result = runCatching(work)
            mainThread.post {
                if (request == latestRequest) result.onSuccess(onDone).onFailure { onFailure(problem(it)) }
            }
        }
    }

    protected fun dropRequest() {
        latestRequest++
    }

    private fun problem(error: Throwable): Problem {
        Log.e(TAG, "Request failed", error)
        val refusal = error as? ServerException
        if (refusal?.status == HttpURLConnection.HTTP_UNAUTHORIZED) Session.end()
        return Problem(refusal?.message, R.string.server_unreachable)
    }

    override fun onCleared() {
        requests.shutdown()
        streetRequests.shutdown()
    }
}

data class MapState(
    /** Null means the driver's own position. */
    val from: Place? = null,
    val to: Place? = null,
    /** Search results, or null when not searching. */
    val places: List<Place>? = null,
    val routes: List<RoadRoute> = emptyList(),
    val selected: Int = 0,
    val busy: Boolean = false,
    val problem: Problem? = null
)

/** The Map tab: finds two places and compares the routes between them. */
class MapViewModel : RoadViewModel() {

    private val mutableState = MutableLiveData(MapState())
    val state: LiveData<MapState> = mutableState
    private val current get() = mutableState.value!!
    var here: GeoPoint? = null

    fun search(query: String) {
        if (query.isBlank()) return
        val near = here
        mutableState.value = current.copy(busy = true, problem = null)
        request({ RoadApi.places(query, near) }, ::fail) { places ->
            mutableState.value = current.copy(
                busy = false,
                places = places,
                problem = Problem(null, R.string.no_places).takeIf { places.isEmpty() }
            )
        }
    }

    fun endSearch() {
        if (current.places == null) return
        mutableState.value = current.copy(places = null, problem = null)
    }

    /** Sets where the route starts or ends. Null is the driver's own position. */
    fun choose(isStart: Boolean, place: Place?) {
        if (place != null) RecentPlaces.add(place)
        dropRequest()
        val from = if (isStart) place else current.from
        val to = if (isStart) current.to else place
        mutableState.value = MapState(from, to)
        findRoutes()
    }

    fun select(index: Int) {
        mutableState.value = current.copy(selected = index)
    }

    private fun findRoutes() {
        val end = current.to?.point ?: return
        val start = current.from?.point ?: here
        if (start == null) {
            fail(Problem(null, R.string.waiting_for_location))
            return
        }
        mutableState.value = current.copy(busy = true)
        request({ RoadApi.routes(start, end) }, ::fail) { routes ->
            mutableState.value = current.copy(
                busy = false,
                routes = routes,
                selected = routes.indexOfFirst { it.suggested }.coerceAtLeast(0)
            )
        }
    }

    private fun fail(problem: Problem) {
        mutableState.value = current.copy(busy = false, problem = problem)
    }
}

/** The last few places this driver chose. Only kept on this phone, until signing out. */
object RecentPlaces {
    private const val NAME = "recent_places"
    private const val COUNT = 3

    fun all(): List<Place> {
        val saved = JSONArray(Session.read(NAME) ?: return emptyList())
        return List(saved.length()) {
            val place = saved.getJSONObject(it)
            Place(
                place.getString("name"), place.getString("address"),
                GeoPoint(place.getDouble("latitude"), place.getDouble("longitude"))
            )
        }
    }

    fun add(place: Place) {
        val places = (listOf(place) + all().filter { it.point != place.point }).take(COUNT)
        val rows = places.map {
            JSONObject().put("name", it.name).put("address", it.address)
                .put("latitude", it.point.latitude).put("longitude", it.point.longitude)
        }
        Session.write(NAME, JSONArray(rows).toString())
    }
}

class Trip(val destination: Place, val route: RoadRoute, val progress: Progress? = null)

/** The route started on the Map tab, on its way to the connected screen. */
object PlannedTrip {
    private var trip: Trip? = null

    fun set(destination: Place, route: RoadRoute) {
        trip = Trip(destination, route)
    }

    fun take() = trip.also { trip = null }
}

sealed class Alert {
    data class Ahead(val severity: Severity, val meters: Int) : Alert()

    /** [severity] is null until the server has judged it. */
    data class Detected(val severity: Severity?) : Alert()
}

/** The connected screen: warns about potholes ahead and follows the started route, if any. */
class DriveViewModel : RoadViewModel() {

    private val mutableTrip = MutableLiveData<Trip?>(null)
    private val mutableAlert = MutableLiveData<Alert?>(null)
    val trip: LiveData<Trip?> = mutableTrip
    val alert: LiveData<Alert?> = mutableAlert

    /** Called once for each pothole the driver comes up to. */
    var onNewWarning: () -> Unit = {}

    private val timer = Handler(Looper.getMainLooper())
    private val warnings = PotholeWarnings()
    private var follower: RouteProgress? = null
    private var ahead: Alert.Ahead? = null
    private var detected: Alert.Detected? = null
    private var rerouting = false
    private var lastReroute = -REROUTE_PAUSE_MILLIS

    init {
        startPlannedTrip()
        loadPotholes()
    }

    /** Returns false when no route was started on the Map tab. */
    fun startPlannedTrip(): Boolean {
        val planned = PlannedTrip.take() ?: return false
        start(planned.destination, planned.route)
        return true
    }

    fun onLocation(point: GeoPoint, speed: Float, bearing: Float?) {
        warnings.potholes = potholes.value!!
        val next = warnings.update(point, speed, bearing)
        val passed = warnings.takePassed()
        if (passed > 0) Profiles.addAvoided(passed)
        // Steps of 5 metres are easier to read than a number that never rests.
        ahead = next?.let { Alert.Ahead(it.pothole.severity, maxOf(it.meters / 5 * 5, 5)) }
        showAlert()
        if (next?.isNew == true) onNewWarning()

        val progress = follower?.update(point) ?: return
        val trip = mutableTrip.value ?: return
        mutableTrip.value = Trip(trip.destination, trip.route, progress)
        if (progress.arrived) follower = null else if (progress.offRoute) reroute(point, trip.destination)
    }

    fun onDetected(severity: Severity?) {
        detected = Alert.Detected(severity)
        showAlert()
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed({
            detected = null
            showAlert()
        }, if (severity == null) JUDGING_MILLIS else RESULT_MILLIS)
    }

    /** What is ahead matters more than what was just found. */
    private fun showAlert() {
        val alert = ahead ?: detected
        if (alert != mutableAlert.value) mutableAlert.value = alert
    }

    private fun start(destination: Place, route: RoadRoute) {
        follower = RouteProgress(route)
        mutableTrip.value = Trip(destination, route)
    }

    private fun reroute(from: GeoPoint, destination: Place) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting || now - lastReroute < REROUTE_PAUSE_MILLIS) return
        lastReroute = now
        rerouting = true
        request({ RoadApi.routes(from, destination.point) }, { rerouting = false }) { routes ->
            rerouting = false
            (routes.firstOrNull { it.suggested } ?: routes.firstOrNull())?.let { start(destination, it) }
        }
    }

    override fun onCleared() {
        timer.removeCallbacksAndMessages(null)
        super.onCleared()
    }

    private companion object {
        const val REROUTE_PAUSE_MILLIS = 15_000L
        const val JUDGING_MILLIS = 15_000L
        const val RESULT_MILLIS = 5_000L
    }
}
