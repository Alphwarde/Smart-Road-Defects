package com.surendramaran.yolov8tflite

/** Allows [burst] detections, then ignores everything for [pauseMillis]. */
class DetectionThrottle(
    private val burst: Int = 3,
    private val pauseMillis: Long = 1_000
) {
    private var accepted = 0
    private var pausedUntil = Long.MIN_VALUE

    fun tryAccept(nowMillis: Long): Boolean {
        if (nowMillis < pausedUntil) return false
        if (accepted == burst) {
            accepted = 0
            pausedUntil = nowMillis + pauseMillis
            return false
        }
        accepted++
        return true
    }
}
