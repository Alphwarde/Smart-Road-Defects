package com.surendramaran.yolov8tflite

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** How bad a pothole is, and how many metres before it the driver is warned, at least. */
enum class Severity(
    val warnAt: Int,
    @StringRes val label: Int,
    @ColorRes val color: Int,
    @ColorRes val background: Int,
    @DrawableRes val icon: Int
) {
    SEVERE(100, R.string.severe, R.color.severe, R.color.severe_light, R.drawable.ic_danger),
    MODERATE(50, R.string.moderate, R.color.moderate, R.color.moderate_light, R.drawable.ic_warning),
    MINOR(30, R.string.minor, R.color.minor, R.color.minor_light, R.drawable.ic_warning);

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: MINOR
    }
}

/** A classified pothole, as reported by the server. */
data class Pothole(val point: GeoPoint, val severity: Severity)

/** [isNew] is true the first time this pothole is the next one. */
class PotholeAhead(val pothole: Pothole, val meters: Int, val isNew: Boolean)

private const val SAME_METERS = 15.0

/** The same pothole is often reported several times, a few metres apart. Keeps the worst report. */
fun List<Pothole>.merged(): List<Pothole> {
    // Only neighbouring squares of a grid are compared, as there can be many thousands.
    val grid = HashMap<Pair<Int, Int>, MutableList<Pothole>>()
    return sortedBy { it.severity }.filter { pothole ->
        val (latitude, longitude) = pothole.point
        val row = floor(latitude / GRID_DEGREES).toInt()
        val column = floor(longitude * cos(Math.toRadians(latitude)) / GRID_DEGREES).toInt()
        val isKnown = (row - 1..row + 1).any { y ->
            (column - 1..column + 1).any { x ->
                grid[y to x].orEmpty().any { distance(it.point, pothole.point) <= SAME_METERS }
            }
        }
        if (!isKnown) grid.getOrPut(row to column) { mutableListOf() } += pothole
        !isKnown
    }
}

/** About 30 metres, so that everything within [SAME_METERS] is in a neighbouring square. */
private const val GRID_DEGREES = 0.0003

/** Finds the next reported pothole in the direction of travel, and counts the ones gone past. */
class PotholeWarnings {

    var potholes: List<Pothole> = emptyList()
    private val warned = mutableSetOf<Pothole>()
    private val announced = mutableSetOf<Pothole>()
    private val passed = mutableListOf<GeoPoint>()
    private var anchor: GeoPoint? = null
    private var moving: Pair<Double, Double>? = null

    /** Potholes passed since this was last asked, each after a warning. */
    fun takePassed(): Int = newlyPassed.also { newlyPassed = 0 }
    private var newlyPassed = 0

    /** [speed] is in metres per second and [bearing] in degrees, when the phone knows them. */
    fun update(point: GeoPoint, speed: Float = 0f, bearing: Float? = null): PotholeAhead? {
        // The direction comes from real movement, because a phone in a car mount points anywhere.
        val from = anchor
        if (from == null) anchor = point else {
            val (east, north) = offset(from, point)
            val moved = hypot(east, north)
            if (moved >= HEADING_METERS) {
                moving = east / moved to north / moved
                anchor = point
            }
        }
        val (east, north) = heading(moving ?: return null, speed, bearing)
        val warnAt = (speed * WARN_SECONDS).coerceAtMost(FARTHEST_METERS)
        passed.removeAll { distance(point, it) > FORGET_METERS }

        var next: Pothole? = null
        var nextMeters = Double.MAX_VALUE
        for (pothole in potholes) {
            if (abs(pothole.point.latitude - point.latitude) > NEARBY_DEGREES) continue
            val (x, y) = offset(point, pothole.point)
            val ahead = x * east + y * north
            val aside = abs(x * north - y * east)
            // Far away, a small error in the direction is already wider than the road. A warning
            // already given gets more room, so it doesn't come and go.
            val width = ROAD_METERS + maxOf(ahead, 0.0) * DIRECTION_ERROR
            if (aside > if (pothole in warned) 2 * width else width) {
                if (hypot(x, y) > FORGET_METERS) forget(pothole)
                continue
            }
            if (ahead < 0) {
                if (forget(pothole) && !isPassed(pothole)) {
                    passed += pothole.point
                    newlyPassed++
                }
            } else if (isNear(pothole, ahead, warnAt) && !isPassed(pothole)) {
                warned += pothole
                if (ahead < nextMeters) {
                    next = pothole
                    nextMeters = ahead
                }
            }
        }
        return next?.let { PotholeAhead(it, nextMeters.toInt(), isNew = announced.add(it)) }
    }

    /** The measured direction is more exact while driving, but some phones report a wrong one. */
    private fun heading(moving: Pair<Double, Double>, speed: Float, bearing: Float?): Pair<Double, Double> {
        if (bearing == null || speed < STEADY_SPEED) return moving
        val angle = Math.toRadians(bearing.toDouble())
        val measured = sin(angle) to cos(angle)
        val agreement = measured.first * moving.first + measured.second * moving.second
        return if (agreement >= AGREEMENT) measured else moving
    }

    /** Once warned, the driver stays warned when slowing down, so the warning doesn't flicker. */
    private fun isNear(pothole: Pothole, ahead: Double, warnAt: Double) =
        ahead <= maxOf(pothole.severity.warnAt.toDouble(), warnAt) || pothole in warned

    /** Returns whether the driver had been warned about it. */
    private fun forget(pothole: Pothole): Boolean {
        announced.remove(pothole)
        return warned.remove(pothole)
    }

    /** Stops a pothole from counting again when the position jumps back a little. */
    private fun isPassed(pothole: Pothole) = passed.any { distance(it, pothole.point) <= SAME_METERS }

    private companion object {
        const val HEADING_METERS = 20.0
        const val ROAD_METERS = 15.0
        const val DIRECTION_ERROR = 0.05
        /** The cosine of 45 degrees. */
        const val AGREEMENT = 0.707
        const val STEADY_SPEED = 3f
        const val WARN_SECONDS = 10.0
        const val FARTHEST_METERS = 350.0
        const val FORGET_METERS = 400.0
        const val NEARBY_DEGREES = 0.005
    }
}
