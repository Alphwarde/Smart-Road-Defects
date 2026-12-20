package com.surendramaran.yolov8tflite

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject

/** How many separate potholes a stretch of road has for its length, as judged by the server. */
enum class RoadHealth(@ColorRes val color: Int, @StringRes val label: Int) {
    GOOD(R.color.road_good, R.string.road_good),
    FAIR(R.color.road_fair, R.string.road_fair),
    POOR(R.color.road_poor, R.string.road_poor);

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: GOOD
    }
}

data class GeoPoint(val latitude: Double, val longitude: Double)

data class Place(val name: String, val address: String, val point: GeoPoint)

data class GeoArea(val south: Double, val west: Double, val north: Double, val east: Double) {
    operator fun contains(other: GeoArea) =
        other.south >= south && other.north <= north && other.west >= west && other.east <= east

    /** The same area with half its size added on every side. */
    fun widened(): GeoArea {
        val height = (north - south) / 2
        val width = (east - west) / 2
        return GeoArea(south - height, west - width, north + height, east + width)
    }
}

class RoadSection(val health: RoadHealth, val line: List<GeoPoint>)

/** An instruction, [meters] from the start of the route. */
class RouteStep(val meters: Int, val instruction: String)

class RoadRoute(
    val seconds: Int,
    val meters: Int,
    val potholes: Int,
    val health: RoadHealth,
    val suggested: Boolean,
    val sections: List<RoadSection>,
    val steps: List<RouteStep>,
    /** How far from the start each pothole is, nearest first. */
    val potholeMeters: List<Int>
) {
    /** Sections share their end points, so all but the first drop theirs. */
    val line: List<GeoPoint> =
        sections.flatMapIndexed { index, section -> if (index == 0) section.line else section.line.drop(1) }
}

/** Blocking requests for the navigation screen. Call from a background thread. */
object RoadApi {

    fun places(query: String, near: GeoPoint?): List<Place> {
        val body = JSONObject().put("query", query)
        if (near != null) body.put("near", near.toJson())
        return post("/places", body).getJSONArray("places").objects { place ->
            Place(
                place.getString("name"),
                place.getString("address"),
                GeoPoint(place.getDouble("latitude"), place.getDouble("longitude"))
            )
        }
    }

    fun routes(from: GeoPoint, to: GeoPoint): List<RoadRoute> {
        val body = JSONObject().put("from", from.toJson()).put("to", to.toJson())
        return post("/routes", body).getJSONArray("routes").objects { route ->
            val potholes = route.getJSONArray("pothole_meters")
            RoadRoute(
                seconds = route.getInt("seconds"),
                meters = route.getInt("meters"),
                potholes = route.getInt("potholes"),
                health = RoadHealth.of(route.getString("health")),
                suggested = route.getBoolean("suggested"),
                sections = route.getJSONArray("sections").objects(::section),
                steps = route.getJSONArray("steps").objects {
                    RouteStep(it.getInt("meters"), it.getString("instruction"))
                },
                potholeMeters = List(potholes.length(), potholes::getInt)
            )
        }
    }

    fun streets(area: GeoArea): List<RoadSection> {
        val body = JSONObject()
            .put("south", area.south).put("west", area.west)
            .put("north", area.north).put("east", area.east)
        return post("/streets", body).getJSONArray("streets").objects(::section)
    }

    private fun post(path: String, body: JSONObject) = ServerConnection.post(path, body, Session.token)

    private fun section(json: JSONObject): RoadSection {
        val line = json.getJSONArray("line")
        return RoadSection(
            RoadHealth.of(json.getString("health")),
            List(line.length()) { index ->
                val point = line.getJSONArray(index)
                GeoPoint(point.getDouble(0), point.getDouble(1))
            }
        )
    }

    private fun GeoPoint.toJson() = JSONArray().put(latitude).put(longitude)

    private fun <T> JSONArray.objects(read: (JSONObject) -> T) =
        List(length()) { read(getJSONObject(it)) }
}
