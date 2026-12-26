package com.xcloud.tclnative.webrtc

import android.hardware.Sensor
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** Differentiate the Android rotation basis in device space, never wrapped Euler angles.
 * With only gravity the heading is unobservable. Use a spring-centred tilt stick instead.
 * All timestamps come from the same SensorManager. No frame queue or integration of drift. */
internal class VirtualGyro(private val type: Int, private val magnetic: Boolean) {
    private val basis = FloatArray(9)
    private val previous = FloatArray(9)
    private val field = FloatArray(3)
    private val gravity = FloatArray(3)
    private var fieldTime = 0L
    private var lastTime = 0L
    private var gravityTime = 0L
    private var neutral: FloatArray? = null
    private val right = FloatArray(3)
    private val up = FloatArray(3)
    private var orientation = -1
    val tilt = !magnetic && (type == Sensor.TYPE_ACCELEROMETER || type == Sensor.TYPE_GRAVITY)

    // The calibration screen and game use separate listeners. Rebuild the same
    // tangent plane in the game without carrying a stale input sample across.
    fun restoreCenter(unit: FloatArray, rotation: Int) {
        if (!tilt) return
        for (i in 0..2) gravity[i] = unit[i]*9.81f
        inclination(rotation)
    }

    fun center() = neutral?.copyOf()

    fun reset() {
        neutral = null
        orientation = -1
        lastTime = 0
        gravityTime = 0
        fieldTime = 0
    }

    private fun norm(v: FloatArray) = sqrt(v[0]*v[0] + v[1]*v[1] + v[2]*v[2])

    fun compass(v: FloatArray, ns: Long) {
        if (ns <= fieldTime || v.size < 3) return
        // Reject implausible magnetic fields, including near the rumble motors.
        if (norm(v) !in 18f..85f) {
            fieldTime = 0
            lastTime = 0
            return
        }
        v.copyInto(field, endIndex = 3)
        fieldTime = ns
    }

    fun read(v: FloatArray, ns: Long, rotation: Int): GyroReading? {
        if (ns <= 0 || ns <= lastTime || v.size < 3) return null
        if (tilt || magnetic) {
            if (ns <= gravityTime || norm(v) !in 8.3f..11.3f) return null
            val gap = ns - gravityTime
            val a = if (gravityTime == 0L || gap > GAP || type == Sensor.TYPE_GRAVITY) 1f
                else gap.toFloat() / (gap + 36_000_000f)
            for (i in 0..2) gravity[i] += a * (v[i] - gravity[i])
            gravityTime = ns
            if (tilt) return inclination(rotation)
            if (fieldTime == 0L || abs(ns - fieldTime) > 200_000_000L ||
                !SensorManager.getRotationMatrix(basis, null, gravity, field)) return null
        } else {
            var length = 0f
            for (i in 0 until minOf(v.size, 4)) length += v[i]*v[i]
            if (length !in 0f..1.03f || v.size >= 4 && length < .97f) return null
            SensorManager.getRotationMatrixFromVector(basis, v)
        }
        return velocity(ns)
    }

    private fun velocity(ns: Long): GyroReading? {
        val dt = ns - lastTime
        if (lastTime == 0L || dt > GAP) {
            basis.copyInto(previous)
            lastTime = ns
            return null
        }
        // Magnetic headings arrive more slowly. Differencing the same compass
        // sample on successive acceleration events produces alternating spikes.
        if (magnetic && fieldTime <= lastTime || dt < 4_000_000L) return null
        var x = 0f
        var y = 0f
        var z = 0f
        var trace = 0f
        // Half the sum of cross products of the three rows gives axis * sin(delta).
        for (i in 0..6 step 3) {
            x += basis[i+1]*previous[i+2] - basis[i+2]*previous[i+1]
            y += basis[i+2]*previous[i] - basis[i]*previous[i+2]
            z += basis[i]*previous[i+1] - basis[i+1]*previous[i]
            trace += basis[i]*previous[i] + basis[i+1]*previous[i+1] + basis[i+2]*previous[i+2]
        }
        basis.copyInto(previous)
        lastTime = ns
        val rate = 500_000_000f / dt
        val value = GyroReading(x*rate,y*rate,z*rate)
        // A discontinuity from a compass correction must never turn into a snap turn.
        if (trace < 2.65f || !value.within(if (magnetic || type == Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) 5f else 12f))
            return GyroReading.ZERO
        return value
    }

    private fun inclination(rotation: Int): GyroReading? {
        val length = norm(gravity)
        if (length < 6f) return null
        if (neutral == null || rotation != orientation) {
            val ref = FloatArray(3) { gravity[it] / length }
            val index = if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) 1 else 0
            val sign = if (rotation == Surface.ROTATION_180 || rotation == Surface.ROTATION_270) -1f else 1f
            // Project the screen's horizontal axis onto the plane perpendicular to gravity.
            for (i in 0..2) right[i] = sign * ((if (i == index) 1f else 0f) - ref[index]*ref[i])
            val size = norm(right)
            if (size < .2f) return null
            for (i in 0..2) right[i] /= size
            up[0] = ref[1]*right[2] - ref[2]*right[1]
            up[1] = ref[2]*right[0] - ref[0]*right[2]
            up[2] = ref[0]*right[1] - ref[1]*right[0]
            neutral = ref
            orientation = rotation
            return GyroReading.ZERO
        }
        fun project(axis: FloatArray): Float {
            val amount = (gravity[0]*axis[0] + gravity[1]*axis[1] + gravity[2]*axis[2]) / length
            val outside = (abs(amount) - .038f).coerceAtLeast(0f)
            return (if (amount < 0) -outside else outside) * 2.65f
        }
        val x = project(right)
        val y = project(up)
        return if (x == 0f && y == 0f) GyroReading.ZERO else GyroReading(-x,y,0f)
    }

    companion object { private const val GAP = 180_000_000L }
}

/** A response curve for real stick input only. It cannot detect physical motion. */
internal object StickPrecision {
    fun apply(base: GamepadState, xSensitivity: Int, ySensitivity: Int, invertX: Boolean, invertY: Boolean): GamepadState {
        val r = hypot(base.rightX, base.rightY)
        if (!r.isFinite()) return base.copy(rightX=0f,rightY=0f)
        if (r == 0f) return base
        // Continuous, monotonic response with unchanged full travel. No averaging or retained input.
        val remaining = 1f - r.coerceAtMost(1f)
        fun curve(axis: Float, sensitivity: Int, invert: Boolean): Float {
            val k = (sensitivity.coerceIn(25,300) / 200f).coerceIn(.15f,1.5f)
            val gain = 1f - (1f-k)*remaining*remaining
            return ((if (invert) -axis else axis)*gain).coerceIn(-1f,1f)
        }
        return base.copy(rightX=curve(base.rightX,xSensitivity,invertX),rightY=curve(base.rightY,ySensitivity,invertY))
    }
}
