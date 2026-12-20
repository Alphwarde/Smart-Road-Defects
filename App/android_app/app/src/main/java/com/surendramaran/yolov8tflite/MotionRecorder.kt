package com.surendramaran.yolov8tflite

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/** Motion readings, each an (x, y, z) array. */
class MotionSamples {
    val accelerometer = mutableListOf<FloatArray>()
    val gyroscope = mutableListOf<FloatArray>()
}

/**
 * Records motion after each detection. Recordings may overlap, and each gets every reading taken
 * during its own window. The sensors are only on while something is recording. Main thread only.
 */
class MotionRecorder(private val sensorManager: SensorManager) : SensorEventListener {

    private class Recording(val onComplete: (MotionSamples) -> Unit) {
        val samples = MotionSamples()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val active = mutableListOf<Recording>()

    fun record(durationMillis: Long, onComplete: (MotionSamples) -> Unit) {
        if (active.isEmpty()) {
            for (type in intArrayOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
                sensorManager.getDefaultSensor(type)?.let {
                    sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
                }
            }
        }
        val recording = Recording(onComplete)
        active.add(recording)
        handler.postDelayed({ finish(recording) }, durationMillis)
    }

    /** Ends every recording now, handing over what was collected so far. */
    fun finishAll() {
        handler.removeCallbacksAndMessages(null)
        active.toList().forEach(::finish)
    }

    private fun finish(recording: Recording) {
        active.remove(recording)
        if (active.isEmpty()) sensorManager.unregisterListener(this)
        recording.onComplete(recording.samples)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val reading = event.values.copyOf(3)
        for (recording in active) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> recording.samples.accelerometer.add(reading)
                Sensor.TYPE_GYROSCOPE -> recording.samples.gyroscope.add(reading)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
