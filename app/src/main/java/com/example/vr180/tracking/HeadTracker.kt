package com.example.vr180.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface
import com.example.vr180.render.M3
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Head tracking.
 *
 *   Uses GAME_ROTATION_VECTOR: the system sensor fusion already estimates the gyro bias; pitch/roll are locked to gravity.
 *   The magnetometer is deliberately not used (phone interior interference is strong and makes it jump). The cost is that yaw drifts slowly.
 * - Drift compensation: linearly cancel the drift rate measured by stationary detection.
 * - Recenter: set the current facing as straight ahead and reset the drift timer. fullRecenter also resets pitch and roll (see recenteredHead).
 * - Latency prediction: extrapolate the direction forward by predictionMs using angular velocity, to reduce the picture-drag feel while turning.
 *
 * Output coordinate system (GL world): x = east, y = up, z = south; eyes look toward -z.
 */
class HeadTracker(context: Context, private val displayRotation: Int) : SensorEventListener {

    @Volatile var predictionMs = 25f
    @Volatile var yawDriftDegPerSec = 0f
    @Volatile var fullRecenter = false

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    val available get() = sensor != null

    private val lock = Any()
    private val q = floatArrayOf(0f, 0f, 0f, 1f)   // x, y, z, w (world ← device)
    private val omega = FloatArray(3)             // angular velocity in device coordinates, rad/s (smoothed)
    private var lastTs = 0L
    private var hasSample = false

    private var yaw0 = 0f
    private var ref = M3.identity()               // full orientation at the moment of recentering (used by full recenter)
    private var tRef = 0L
    @Volatile private var recenterPending = true

    // Time spent stopped (app in background) does not drift, so it is left out of the drift timer.
    // Same clock as headMatrix's nowNanos. Written on the main thread, read on the GL thread.
    @Volatile private var pausedNanos = 0L
    private var pausedAtRef = 0L                  // pausedNanos at the last recenter (GL thread)
    private var stoppedAt = 0L                    // 0 = running (main thread)

    fun start() {
        if (stoppedAt != 0L) {
            pausedNanos += SystemClock.elapsedRealtimeNanos() - stoppedAt
            stoppedAt = 0L
        }
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    fun stop() {
        sm.unregisterListener(this)
        stoppedAt = SystemClock.elapsedRealtimeNanos()
    }

    fun recenter() { recenterPending = true }

    override fun onSensorChanged(e: SensorEvent) {
        val w0 = if (e.values.size >= 4) e.values[3] else {
            val s = 1f - e.values[0] * e.values[0] - e.values[1] * e.values[1] - e.values[2] * e.values[2]
            if (s > 0f) sqrt(s) else 0f
        }
        val cur = floatArrayOf(e.values[0], e.values[1], e.values[2], w0)
        synchronized(lock) {
            if (hasSample) {
                val dt = (e.timestamp - lastTs) * 1e-9f
                if (dt in 1e-4f..0.1f) {
                    // dq = conj(q_prev) * q_cur  →  rotation delta in device coordinates
                    val d = qMul(floatArrayOf(-q[0], -q[1], -q[2], q[3]), cur)
                    if (d[3] < 0f) for (i in 0..3) d[i] = -d[i]
                    val angle = 2f * acos(d[3].coerceIn(-1f, 1f))
                    val sn = sqrt(1f - d[3] * d[3])
                    for (i in 0..2) {
                        val wNew = if (sn > 1e-6f) d[i] / sn * angle / dt else 0f
                        omega[i] = omega[i] * 0.6f + wNew * 0.4f
                    }
                }
            }
            System.arraycopy(cur, 0, q, 0, 4)
            lastTs = e.timestamp
            hasSample = true
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /**
     * Get the world ← screen rotation matrix (row-major), with prediction, recentering, and drift compensation applied.
     * Called on the GL thread every frame.
     */
    fun headMatrix(nowNanos: Long): FloatArray {
        val qp: FloatArray
        synchronized(lock) {
            if (!hasSample) return M3.identity()
            val ahead = ((nowNanos - lastTs) * 1e-9f).coerceIn(0f, 0.05f) + predictionMs / 1000f
            qp = qMul(q, expMap(omega, ahead))
        }
        val r = quatToMatrix(qp)
        val remapped = FloatArray(9)
        when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped)
            else -> System.arraycopy(r, 0, remapped, 0, 9)
        }
        // Android world (east, north, up) → GL world (east, up, south)
        val m = remapped
        val g = floatArrayOf(
            m[0], m[1], m[2],
            m[6], m[7], m[8],
            -m[3], -m[4], -m[5],
        )
        if (recenterPending) {
            // Straight ahead = G * (0,0,-1)
            yaw0 = atan2(-g[2], g[8])
            ref = g
            tRef = nowNanos
            pausedAtRef = pausedNanos
            recenterPending = false
        }
        val elapsed = driftElapsedNanos(nowNanos, tRef, pausedNanos - pausedAtRef)
        val drift = Math.toRadians(yawDriftDegPerSec.toDouble()).toFloat() * elapsed * 1e-9f
        return recenteredHead(g, ref, yaw0, drift, fullRecenter)
    }

    private fun qMul(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    )

    private fun expMap(w: FloatArray, dt: Float): FloatArray {
        val mag = sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2])
        val angle = mag * dt
        if (angle < 1e-6f) return floatArrayOf(0f, 0f, 0f, 1f)
        val s = sin(angle / 2f) / mag
        return floatArrayOf(w[0] * s, w[1] * s, w[2] * s, cos(angle / 2f))
    }

    private fun quatToMatrix(q: FloatArray): FloatArray {
        val (x, y, z, w) = q
        return floatArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
            2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
            2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
        )
    }

}

/** Time the drift has accumulated since the last recenter: wall time minus the time the sensors were stopped. */
internal fun driftElapsedNanos(nowNanos: Long, tRef: Long, pausedSinceRef: Long): Long =
    (nowNanos - tRef - pausedSinceRef).coerceAtLeast(0L)
