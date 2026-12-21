package com.surendramaran.yolov8tflite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PotholeWarningsTest {

    private fun at(north: Int, east: Int = 0) = GeoPoint(north / 111_195.0, east / 111_195.0)

    private fun warnings(vararg potholes: Pothole) = PotholeWarnings().apply { this.potholes = potholes.toList() }

    @Test
    fun warnsEarlierAboutWorsePotholes() {
        for ((severity, meters) in listOf(Severity.SEVERE to 100, Severity.MODERATE to 50, Severity.MINOR to 30)) {
            val warnings = warnings(Pothole(at(500), severity))
            val first = (0..500 step 2).firstNotNullOf { warnings.update(at(it)) }
            assertEquals(meters.toDouble(), first.meters.toDouble(), 2.0)
        }
    }

    @Test
    fun warnsTenSecondsAheadWhenDrivingFast() {
        for ((speed, meters) in listOf(5 to 50, 20 to 200, 30 to 300, 60 to 350)) {
            val warnings = warnings(Pothole(at(800), Severity.MINOR))
            val first = (0..800 step 2).firstNotNullOf { warnings.update(at(it), speed.toFloat(), 0f) }
            assertEquals(meters.toDouble(), first.meters.toDouble(), 2.0)
        }
    }

    @Test
    fun announcesEachPotholeOnceDespiteAnUnsteadyDirection() {
        val warnings = warnings(Pothole(at(600), Severity.SEVERE))
        val announced = (0..700 step 20).count { north ->
            val bearing = if (north % 40 == 0) 6f else -6f
            warnings.update(at(north), 20f, bearing)?.isNew == true
        }
        assertEquals(1, announced)
        assertEquals(1, warnings.takePassed())
    }

    @Test
    fun ignoresAMeasuredDirectionThatDisagreesWithTheMovement() {
        val warnings = warnings(Pothole(at(800), Severity.MINOR))
        val first = (0..800 step 2).firstNotNullOf { warnings.update(at(it), 20f, 50f) }
        assertEquals(200.0, first.meters.toDouble(), 2.0)
    }

    @Test
    fun keepsWarningWhenSlowingDown() {
        val warnings = warnings(Pothole(at(800), Severity.MINOR))
        for (north in 0..600 step 20) warnings.update(at(north), 20f)
        for (north in 620..780 step 20) {
            assertEquals(800.0 - north, warnings.update(at(north), 3f)!!.meters.toDouble(), 1.0)
        }
    }

    @Test
    fun mergesReportsOfTheSamePotholeIntoTheWorst() {
        val reports = listOf(
            Pothole(at(0), Severity.MINOR), Pothole(at(8, 8), Severity.SEVERE),
            Pothole(at(12, 4), Severity.MODERATE), Pothole(at(60), Severity.MINOR)
        )
        assertEquals(listOf(reports[1], reports[3]), reports.merged())
    }

    @Test
    fun countsAPotholeOnceHoweverOftenItWasReported() {
        val warnings = warnings(
            Pothole(at(200), Severity.SEVERE), Pothole(at(206, 3), Severity.MINOR),
            Pothole(at(400), Severity.MINOR)
        )
        for (north in 0..600 step 10) warnings.update(at(north))
        assertEquals(2, warnings.takePassed())
        assertEquals(0, warnings.takePassed())
    }

    @Test
    fun ignoresOtherRoadsAndWhatIsBehind() {
        val warnings = warnings(Pothole(at(300, 40), Severity.SEVERE), Pothole(at(0), Severity.SEVERE))
        for (north in 10..600 step 10) assertNull(warnings.update(at(north)))
        assertEquals(0, warnings.takePassed())
    }

    @Test
    fun warnsAgainOnTheWayBack() {
        val warnings = warnings(Pothole(at(200), Severity.MODERATE))
        val trip = (0..700 step 10) + (700 downTo 0 step 10)
        for (north in trip) warnings.update(at(north))
        assertEquals(2, warnings.takePassed())
    }
}
