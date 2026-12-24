package com.example.vr180.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/** Line fitted to heading over time. maxDeviationDeg: the farthest sample from the line. */
internal class DriftFit(val degPerSec: Double, val maxDeviationDeg: Double) {
    /** Drift is a steady ramp; a nudge is a step, which no line fits. A limit on the total turn could not tell a 1° nudge from 4°/min of drift. */
    val steady get() = maxDeviationDeg <= MAX_DEVIATION_DEG

    private companion object {
        /** A nudge of about 0.6° or more exceeds this; drift that settles during the check stays below. Computed, not measured on phones. */
        const val MAX_DEVIATION_DEG = 0.3
    }
}

/** Least-squares line through [headings] (radians) over [times] (seconds); null when there are not enough samples. */
internal fun fitDrift(times: List<Double>, headings: List<Double>): DriftFit? {
    if (times.size < 50) return null
    val mt = times.average(); val mh = headings.average()
    var num = 0.0; var den = 0.0
    for (i in times.indices) {
        num += (times[i] - mt) * (headings[i] - mh)
        den += (times[i] - mt) * (times[i] - mt)
    }
    if (den == 0.0) return null
    val slope = num / den
    val worst = times.indices.maxOf { abs(headings[it] - mh - slope * (times[it] - mt)) }
    return DriftFit(Math.toDegrees(slope), Math.toDegrees(worst))
}

/**
 * Stationary detection: with the phone lying flat and still, measure the horizontal drift rate from GAME_ROTATION_VECTOR.
 * [moved] reports a change of tilt during the window; a turn while lying flat shows up in [DriftFit.steady].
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

    /** Null when there are not enough samples. */
    internal fun fit(): DriftFit? = synchronized(this) { fitDrift(times, headings) }
}
