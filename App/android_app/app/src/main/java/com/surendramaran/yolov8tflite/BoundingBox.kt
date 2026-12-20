package com.surendramaran.yolov8tflite

/** A detection in the frame. Edges are fractions (0..1) of the frame's width and height. */
data class BoundingBox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val confidence: Float,
    val label: String
) {
    private val area get() = (x2 - x1) * (y2 - y1)

    /** How much two boxes overlap: 0 is not at all, 1 is identical. */
    fun intersectionOverUnion(other: BoundingBox): Float {
        val width = minOf(x2, other.x2) - maxOf(x1, other.x1)
        val height = minOf(y2, other.y2) - maxOf(y1, other.y1)
        if (width <= 0f || height <= 0f) return 0f
        val intersection = width * height
        return intersection / (area + other.area - intersection)
    }
}
