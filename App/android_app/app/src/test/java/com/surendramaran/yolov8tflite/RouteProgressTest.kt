package com.surendramaran.yolov8tflite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProgressTest {

    /** A point [north] and [east] metres from where the route starts. */
    private fun at(north: Int, east: Int = 0) = GeoPoint(north / 111_195.0, east / 111_195.0)

    private fun route(vararg points: GeoPoint, meters: Int, potholes: List<Int> = emptyList()) = RoadRoute(
        seconds = 100, meters = meters, potholes = potholes.size, health = RoadHealth.GOOD, suggested = true,
        // Two sections, which share a point.
        sections = listOf(points.take(2), points.drop(1)).map { RoadSection(RoadHealth.GOOD, it) },
        steps = listOf(RouteStep(0, "Go"), RouteStep(500, "Turn"), RouteStep(meters, "Arrive")),
        potholeMeters = potholes
    )

    private val straight = route(at(0), at(500), at(1000), meters = 1000, potholes = listOf(300, 600))

    @Test
    fun followsTheRoute() {
        val progress = RouteProgress(straight)
        val start = progress.update(at(0))
        assertEquals(listOf(1000, 500, 100), listOf(start.remaining, start.toInstruction, start.secondsLeft).map { Math.round(it / 10.0).toInt() * 10 })
        assertEquals("Turn", start.instruction)
        assertNull(start.toPothole)

        assertEquals(100.0, progress.update(at(200, 10)).toPothole!!.toDouble(), 2.0)
        assertNull(progress.update(at(310)).toPothole)
        assertEquals("Arrive", progress.update(at(600)).instruction)
        assertFalse(progress.update(at(900)).arrived)
        assertTrue(progress.update(at(985)).arrived)
    }

    @Test
    fun needsSeveralStrayFixesToBeOffRoute() {
        val progress = RouteProgress(straight)
        repeat(3) { assertFalse(progress.update(at(100, 80)).offRoute) }
        assertFalse(progress.update(at(100)).offRoute)
        repeat(3) { progress.update(at(100, 80)) }
        assertTrue(progress.update(at(100, 80)).offRoute)
    }

    @Test
    fun keepsItsPlaceWhenTheRouteDoublesBack() {
        val thereAndBack = route(at(0), at(1000), at(0, 5), meters = 2000)
        val progress = RouteProgress(thereAndBack)
        assertEquals(1900.0, progress.update(at(100, 5)).remaining.toDouble(), 5.0)
        for (north in listOf(400, 800, 990, 800, 400)) progress.update(at(north, 3))
        assertEquals(100.0, progress.update(at(100)).remaining.toDouble(), 5.0)
    }
}
