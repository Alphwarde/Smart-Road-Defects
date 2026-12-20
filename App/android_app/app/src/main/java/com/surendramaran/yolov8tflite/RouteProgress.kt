package com.surendramaran.yolov8tflite

import kotlin.math.cos
import kotlin.math.hypot

/** Where the driver is on a route. Distances are in metres. */
data class Progress(
    val remaining: Int,
    val secondsLeft: Int,
    val instruction: String,
    val toInstruction: Int,
    /** Distance to the next pothole, or null when none is close. */
    val toPothole: Int?,
    val offRoute: Boolean,
    val arrived: Boolean
)

/** Follows one drive along [route]. */
class RouteProgress(private val route: RoadRoute) {

    private val line = route.line
    private val along = DoubleArray(line.size).also {
        for (index in 1 until line.size) it[index] = it[index - 1] + distance(line[index - 1], line[index])
    }
    private var position = 0.0
    private var strayFixes = 0

    fun update(point: GeoPoint): Progress {
        // Looking close by first keeps the place when a route crosses or doubles back on itself.
        var (away, meters) = nearest(point, position - LOOK_BEHIND, position + LOOK_AHEAD)
        if (away > STRAY_METERS) {
            val anywhere = nearest(point, 0.0, along.last())
            away = anywhere.first
            meters = anywhere.second
        }
        // One bad fix is not enough to call the driver lost.
        if (away > STRAY_METERS) strayFixes++ else {
            strayFixes = 0
            position = meters
        }

        val remaining = along.last() - position
        val next = route.steps.firstOrNull { it.meters > position } ?: route.steps.last()
        val share = if (along.last() > 0) remaining / along.last() else 0.0
        return Progress(
            remaining = remaining.toInt(),
            secondsLeft = (route.seconds * share).toInt(),
            instruction = next.instruction,
            toInstruction = (next.meters - position).toInt().coerceAtLeast(0),
            toPothole = route.potholeMeters.firstOrNull { it >= position }
                ?.let { (it - position).toInt() }
                ?.takeIf { it <= WARNING_METERS },
            offRoute = strayFixes >= STRAY_FIXES,
            arrived = strayFixes == 0 && remaining <= ARRIVED_METERS
        )
    }

    /** Distance from the route, and how far along it that is, within part of the route. */
    private fun nearest(point: GeoPoint, from: Double, to: Double): Pair<Double, Double> {
        var best = Double.MAX_VALUE to position
        for (index in 1 until line.size) {
            if (along[index] < from || along[index - 1] > to) continue
            val (ax, ay) = offset(point, line[index - 1])
            val (bx, by) = offset(point, line[index])
            val dx = bx - ax
            val dy = by - ay
            val squared = dx * dx + dy * dy
            val share = if (squared > 0) (-(ax * dx + ay * dy) / squared).coerceIn(0.0, 1.0) else 0.0
            val away = hypot(ax + share * dx, ay + share * dy)
            if (away < best.first) {
                best = away to along[index - 1] + share * (along[index] - along[index - 1])
            }
        }
        return best
    }

    private companion object {
        const val LOOK_BEHIND = 50.0
        const val LOOK_AHEAD = 500.0
        const val STRAY_METERS = 50.0
        const val STRAY_FIXES = 4
        const val WARNING_METERS = 150
        const val ARRIVED_METERS = 30.0
        const val DEGREE_METERS = 111_195.0

        fun distance(a: GeoPoint, b: GeoPoint) = offset(a, b).let { (x, y) -> hypot(x, y) }

        /** Metres east and north. Accurate enough over the short distances used here. */
        fun offset(origin: GeoPoint, point: GeoPoint) = Pair(
            (point.longitude - origin.longitude) * DEGREE_METERS * cos(Math.toRadians(origin.latitude)),
            (point.latitude - origin.latitude) * DEGREE_METERS
        )
    }
}
