package com.surendramaran.yolov8tflite

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class Vehicle(val make: String, val model: String, val year: Int) {
    val name get() = "$make $model"
    override fun toString() = "$make $model $year"
}

/** The driver's own details and totals. */
data class Profile(
    val email: String = "",
    val vehicles: List<Vehicle> = emptyList(),
    val current: Int = 0,
    val passengers: Int = 0,
    /** One of [DISTANCES]. */
    val dailyDistance: String? = null,
    /** One of [CITIES]. */
    val city: String? = null,
    val avoided: Int = 0,
    val detected: Int = 0
) {
    val vehicle get() = vehicles.getOrNull(current)
    val isComplete get() = city != null

    /** A rough figure, shown as an estimate. */
    val moneySaved get() = (avoided * DINARS_PER_POTHOLE).roundToInt()

    fun withVehicle(vehicle: Vehicle, index: Int?) =
        if (index == null) copy(vehicles = vehicles + vehicle, current = vehicles.size)
        else copy(vehicles = vehicles.mapIndexed { at, old -> if (at == index) vehicle else old })

    fun withoutVehicle(index: Int) = copy(
        vehicles = vehicles.filterIndexed { at, _ -> at != index },
        current = (if (index < current) current - 1 else current).coerceIn(0, maxOf(vehicles.size - 2, 0))
    )

    companion object {
        // What the server stores. The names on screen are in the arrays of strings.xml, in this order.
        val DISTANCES = listOf("0-10", "11-30", "31-60", "61-120", "120+")
        val CITIES = listOf(
            "Amman", "Zarqa", "Irbid", "Aqaba", "Salt", "Madaba",
            "Mafraq", "Jerash", "Ajloun", "Karak", "Tafilah", "Ma'an"
        )

        /** An assumption, not a measurement. Change it here if you have better numbers. */
        const val DINARS_PER_POTHOLE = 0.75
    }
}

/** A failed request. [text] is the server's own message; otherwise [textRes] is the app's. */
class Problem(val text: String?, @StringRes val textRes: Int)

/** The signed-in driver's profile. The last known one is kept, so the app also opens offline. */
object Profiles {
    private const val TAG = "Profiles"
    private const val PROFILE = "profile"
    private const val UNSENT_AVOIDED = "unsent_avoided"

    private val requests = Executors.newSingleThreadExecutor()
    private val mainThread = Handler(Looper.getMainLooper())
    private val mutableCurrent = MutableLiveData<Profile?>()
    val current: LiveData<Profile?> = mutableCurrent

    /** Called when the app starts and when the session changes. */
    fun reset() {
        mutableCurrent.value = Session.read(PROFILE)?.let { parse(JSONObject(it)) }
    }

    fun load(onDone: (Problem?) -> Unit = {}) = run(onDone) { token ->
        sendAvoided(token)
        ServerConnection.get("/profile", token)
    }

    fun save(profile: Profile, onDone: (Problem?) -> Unit) = run(onDone) { token ->
        val vehicles = JSONArray(profile.vehicles.map {
            JSONObject().put("make", it.make).put("model", it.model).put("year", it.year)
        })
        val body = JSONObject()
            .put("vehicles", vehicles)
            .put("current", profile.current)
            .put("passengers", profile.passengers)
            .put("daily_distance", profile.dailyDistance)
            .put("city", profile.city)
        ServerConnection.put("/profile", body, token)
    }

    /** Counts potholes the driver was warned about and then passed. Kept until the server has it. */
    fun addAvoided(count: Int) {
        Session.write(UNSENT_AVOIDED, (unsentAvoided() + count).toString())
        load()
    }

    private fun unsentAvoided() = Session.read(UNSENT_AVOIDED)?.toInt() ?: 0

    private fun sendAvoided(token: String) {
        val count = unsentAvoided()
        if (count == 0) return
        ServerConnection.post("/avoided", JSONObject().put("count", count), token)
        // More may have been added on the main thread in the meantime.
        mainThread.post {
            if (token == Session.token) Session.write(UNSENT_AVOIDED, (unsentAvoided() - count).toString())
        }
    }

    private fun run(onDone: (Problem?) -> Unit, request: (token: String) -> JSONObject) {
        val token = Session.token ?: return
        requests.execute {
            val result = runCatching { request(token) }
            mainThread.post {
                if (token != Session.token) return@post // Signed out since.
                result.onSuccess {
                    Session.write(PROFILE, it.toString())
                    mutableCurrent.value = parse(it)
                    onDone(null)
                }.onFailure { onDone(problem(it)) }
            }
        }
    }

    private fun problem(error: Throwable): Problem {
        Log.e(TAG, "Request failed", error)
        val refusal = error as? ServerException
        if (refusal?.status == HttpURLConnection.HTTP_UNAUTHORIZED) Session.end()
        return Problem(refusal?.message, R.string.server_unreachable)
    }

    private fun parse(json: JSONObject): Profile {
        val vehicles = json.getJSONArray("vehicles")
        return Profile(
            email = json.getString("email"),
            vehicles = List(vehicles.length()) {
                val vehicle = vehicles.getJSONObject(it)
                Vehicle(vehicle.getString("make"), vehicle.getString("model"), vehicle.getInt("year"))
            },
            current = json.getInt("current"),
            passengers = json.getInt("passengers"),
            dailyDistance = json.text("daily_distance"),
            city = json.text("city"),
            avoided = json.getInt("avoided"),
            detected = json.getInt("detected")
        )
    }

    private fun JSONObject.text(name: String) = if (isNull(name)) null else getString(name)
}
