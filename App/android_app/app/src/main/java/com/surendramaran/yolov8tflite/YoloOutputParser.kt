package com.surendramaran.yolov8tflite

/**
 * Turns raw YOLOv8 output into boxes.
 *
 * The output is laid out channel by channel: every candidate's cx, then every cy, w and h,
 * followed by one run of scores per label.
 */
class YoloOutputParser(
    private val labels: List<String>,
    private val channels: Int,
    private val candidates: Int
) {

    fun parse(output: FloatArray): List<BoundingBox> {
        val boxes = mutableListOf<BoundingBox>()
        for (candidate in 0 until candidates) {
            var confidence = CONFIDENCE_THRESHOLD
            var label = -1
            for (channel in BOX_CHANNELS until channels) {
                val score = output[channel * candidates + candidate]
                if (score > confidence) {
                    confidence = score
                    label = channel - BOX_CHANNELS
                }
            }
            if (label == -1) continue

            val cx = output[candidate]
            val cy = output[candidates + candidate]
            val halfWidth = output[2 * candidates + candidate] / 2
            val halfHeight = output[3 * candidates + candidate] / 2
            val box = BoundingBox(
                x1 = cx - halfWidth,
                y1 = cy - halfHeight,
                x2 = cx + halfWidth,
                y2 = cy + halfHeight,
                confidence = confidence,
                label = labels[label]
            )
            if (box.x1 >= 0f && box.y1 >= 0f && box.x2 <= 1f && box.y2 <= 1f) boxes.add(box)
        }
        return suppressOverlaps(boxes)
    }

    /** Keeps the most confident box of each overlapping group. */
    private fun suppressOverlaps(boxes: List<BoundingBox>): List<BoundingBox> {
        val kept = mutableListOf<BoundingBox>()
        for (box in boxes.sortedByDescending { it.confidence }) {
            if (kept.none { it.intersectionOverUnion(box) >= IOU_THRESHOLD }) kept.add(box)
        }
        return kept
    }

    private companion object {
        const val BOX_CHANNELS = 4
        const val CONFIDENCE_THRESHOLD = 0.3f
        const val IOU_THRESHOLD = 0.5f
    }
}
