package com.surendramaran.yolov8tflite

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/** [error] is the server's own message; [errorRes] is one of the app's. */
data class NavigationState(
    val places: List<Place> = emptyList(),
    val destination: Place? = null,
    val routes: List<RoadRoute> = emptyList(),
    val selected: Int = 0,
    /** Set while driving. */
    val progress: Progress? = null,
    val busy: Boolean = false,
    val error: String? = null,
    @StringRes val errorRes: Int? = null
) {
    val route get() = routes.getOrNull(selected)
}

/** Finds a destination, compares routes to it, and follows the chosen one. */
class NavigationViewModel : ViewModel() {

    private val requests = Executors.newSingleThreadExecutor()
    private val streetRequests = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())
    private val mutableState = MutableLiveData(NavigationState())
    private val mutableStreets = MutableLiveData<List<RoadSection>>(emptyList())
    val state: LiveData<NavigationState> = mutableState
    val streets: LiveData<List<RoadSection>> = mutableStreets

    private val current get() = mutableState.value!!
    private var follower: RouteProgress? = null
    private var here: GeoPoint? = null
    private var loadedArea: GeoArea? = null
    private var streetsBusy = false
    private var latestRequest = 0
    private var lastReroute = -REROUTE_PAUSE_MILLIS.toLong()

    fun search(query: String) {
        if (query.isBlank()) return
        val near = here
        run(NavigationState(busy = true), { RoadApi.places(query, near) }) { places ->
            mutableState.value = NavigationState(
                places = places,
                errorRes = R.string.no_places.takeIf { places.isEmpty() }
            )
        }
    }

    fun goTo(place: Place) {
        val start = here
        if (start == null) {
            mutableState.value = current.copy(errorRes = R.string.waiting_for_location, error = null)
            return
        }
        val waiting = NavigationState(destination = place, busy = true)
        run(waiting, { RoadApi.routes(start, place.point) }) { showRoutes(place, it) }
    }

    fun select(index: Int) {
        mutableState.value = current.copy(selected = index)
    }

    fun startDriving() {
        val start = here ?: return
        val following = RouteProgress(current.route ?: return)
        follower = following
        mutableState.value = current.copy(progress = following.update(start))
    }

    /** Goes back one step. Returns false when there is nothing to go back from. */
    fun back(): Boolean {
        val state = current
        if (state == NavigationState()) return false
        follower = null
        latestRequest++ // Drops the result of anything still running.
        mutableState.value =
            if (state.progress != null) state.copy(progress = null, busy = false) else NavigationState()
        return true
    }

    fun onLocation(point: GeoPoint) {
        here = point
        val progress = follower?.update(point) ?: return
        mutableState.value = current.copy(progress = progress)
        if (progress.arrived) follower = null else if (progress.offRoute) reroute(point)
    }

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

    private fun reroute(from: GeoPoint) {
        val place = current.destination ?: return
        val now = SystemClock.elapsedRealtime()
        if (current.busy || now - lastReroute < REROUTE_PAUSE_MILLIS) return
        lastReroute = now
        run(current.copy(busy = true), { RoadApi.routes(from, place.point) }) { routes ->
            showRoutes(place, routes)
            startDriving()
        }
    }

    private fun showRoutes(place: Place, routes: List<RoadRoute>) {
        mutableState.value = NavigationState(
            destination = place,
            routes = routes,
            selected = routes.indexOfFirst { it.suggested }.coerceAtLeast(0)
        )
    }

    /**
     * Shows [waiting] while [work] runs in the background, then calls [onDone] with its result,
     * unless the user has moved on by then.
     */
    private fun <T> run(waiting: NavigationState, work: () -> T, onDone: (T) -> Unit) {
        val request = ++latestRequest
        mutableState.value = waiting
        requests.execute {
            val result = runCatching(work)
            mainThread.post {
                if (request != latestRequest) return@post
                result.onSuccess(onDone).onFailure(::showError)
            }
        }
    }

    private fun showError(error: Throwable) {
        Log.e(TAG, "Request failed", error)
        if (error is ServerException && error.status == HttpURLConnection.HTTP_UNAUTHORIZED) Session.end()
        mutableState.value = if (error is ServerException) {
            current.copy(busy = false, error = error.message, errorRes = null)
        } else {
            current.copy(busy = false, error = null, errorRes = R.string.server_unreachable)
        }
    }

    override fun onCleared() {
        requests.shutdown()
        streetRequests.shutdown()
    }

    private companion object {
        const val TAG = "NavigationViewModel"
        const val REROUTE_PAUSE_MILLIS = 15_000
    }
}
