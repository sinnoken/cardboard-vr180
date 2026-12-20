package com.example.vr180.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Stationary detection: with the phone lying flat and still, measure the horizontal drift rate from GAME_ROTATION_VECTOR.
 * Fit the slope of azimuth vs. time by least squares; if the phone was moved during the window (tilt changed too much), the result is marked invalid.
 */
class DriftMeter(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val times = ArrayList<Double>()
    private val headings = ArrayList<Double>()
    private var lastHeading = Double.NaN
    private var unwrap = 0.0
    private var t0 = 0L
    private var tiltRef = Double.NaN
    var moved = false
        private set

    val sampleCount get() = synchronized(this) { times.size }

    fun start() {
        synchronized(this) {
            times.clear(); headings.clear()
            lastHeading = Double.NaN; unwrap = 0.0; t0 = 0L; tiltRef = Double.NaN; moved = false
        }
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val r = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, e.values)
        // Direction of the device Y axis in world coordinates; when lying flat the Y axis is horizontal, which gives the azimuth
        val h = atan2(r[1].toDouble(), r[4].toDouble())
        val tilt = r[8].toDouble()   // cosine of the angle between the screen normal and "up"
        synchronized(this) {
            if (t0 == 0L) t0 = e.timestamp
            if (tiltRef.isNaN()) tiltRef = tilt
            if (abs(tilt - tiltRef) > 0.02) moved = true
            if (!lastHeading.isNaN()) {
                var d = h - lastHeading
                if (d > PI) d -= 2 * PI
                if (d < -PI) d += 2 * PI
                unwrap += d
            }
            lastHeading = h
            times += (e.timestamp - t0) * 1e-9
            headings += unwrap
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Returns the drift rate (degrees/second); null when there are not enough samples. */
    fun driftDegPerSec(): Double? = synchronized(this) {
        val n = times.size
        if (n < 50) return null
        val mt = times.average(); val mh = headings.average()
        var num = 0.0; var den = 0.0
        for (i in 0 until n) {
            num += (times[i] - mt) * (headings[i] - mh)
            den += (times[i] - mt) * (times[i] - mt)
        }
        if (den == 0.0) null else Math.toDegrees(num / den)
    }
}
