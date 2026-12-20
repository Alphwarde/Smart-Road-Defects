package com.surendramaran.yolov8tflite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionTest {

    /** Each candidate is (cx, cy, w, h, score per label...). */
    private fun parse(labels: List<String>, vararg candidates: FloatArray): List<BoundingBox> {
        val channels = 4 + labels.size
        val output = FloatArray(channels * candidates.size)
        for ((index, candidate) in candidates.withIndex()) {
            for (channel in 0 until channels) {
                output[channel * candidates.size + index] = candidate[channel]
            }
        }
        return YoloOutputParser(labels, channels, candidates.size).parse(output)
    }

    @Test
    fun readsBoxAndMostLikelyLabel() {
        val box = parse(
            listOf("Pothole", "Crack"), floatArrayOf(0.5f, 0.5f, 0.2f, 0.4f, 0.4f, 0.9f)
        ).single()
        assertEquals("Crack", box.label)
        assertEquals(0.9f, box.confidence, 0f)
        assertEquals(0.4f, box.x1, 1e-6f)
        assertEquals(0.3f, box.y1, 1e-6f)
        assertEquals(0.6f, box.x2, 1e-6f)
        assertEquals(0.7f, box.y2, 1e-6f)
    }

    @Test
    fun dropsUnlikelyAndOutOfFrameBoxes() {
        val boxes = parse(
            listOf("Pothole"),
            floatArrayOf(0.5f, 0.5f, 0.2f, 0.2f, 0.25f),
            floatArrayOf(0.05f, 0.5f, 0.2f, 0.2f, 0.9f)
        )
        assertEquals(emptyList<BoundingBox>(), boxes)
    }

    @Test
    fun keepsBestOfOverlappingBoxes() {
        val boxes = parse(
            listOf("Pothole"),
            floatArrayOf(0.30f, 0.3f, 0.2f, 0.2f, 0.6f),
            floatArrayOf(0.31f, 0.3f, 0.2f, 0.2f, 0.8f),
            floatArrayOf(0.80f, 0.8f, 0.2f, 0.2f, 0.5f)
        )
        assertEquals(listOf(0.8f, 0.5f), boxes.map { it.confidence })
    }

    @Test
    fun throttlePausesAfterBurst() {
        val throttle = DetectionThrottle(burst = 3, pauseMillis = 1_000)
        repeat(3) { assertTrue(throttle.tryAccept(it.toLong())) }
        assertFalse(throttle.tryAccept(10))
        assertFalse(throttle.tryAccept(1_009))
        assertTrue(throttle.tryAccept(1_010))
    }
}
