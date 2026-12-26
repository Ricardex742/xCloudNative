package com.xcloud.tclnative.webrtc

import android.content.Context
import kotlin.math.abs

internal data class GyroReading(val x: Float, val y: Float, val z: Float) {
    val finite get() = x.isFinite() && y.isFinite() && z.isFinite()
    operator fun plus(other: GyroReading) = GyroReading(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: GyroReading) = GyroReading(x - other.x, y - other.y, z - other.z)
    operator fun div(count: Int) = GyroReading(x / count, y / count, z / count)
    fun within(limit: Float) = finite && abs(x) <= limit && abs(y) <= limit && abs(z) <= limit

    companion object { val ZERO = GyroReading(0f, 0f, 0f) }
}

internal class GyroCalibration {
    private var first: GyroReading? = null
    private var startedNs = 0L
    private var samples = 0
    private var sum = GyroReading.ZERO

    fun add(reading: GyroReading, timeNs: Long): GyroReading? {
        val reference = first
        if (!reading.within(.18f) || reference != null && !(reading - reference).within(.065f)) {
            first = null
            samples = 0
            sum = GyroReading.ZERO
            return null
        }
        if (reference == null) {
            first = reading
            startedNs = timeNs
        }
        samples++
        sum += reading
        return if (samples >= 24 && timeNs - startedNs >= 500_000_000L) sum / samples else null
    }
}

/** Keep calibration local and separate for each Android sensor and input-device descriptor. */
internal class GyroCalibrationStore(context: Context) {
    private val prefs = context.getSharedPreferences("gyro_calibration", Context.MODE_PRIVATE)

    fun read(key: String): GyroReading = GyroReading(prefs.getFloat("$key/x", 0f), prefs.getFloat("$key/y", 0f),
        prefs.getFloat("$key/z", 0f)).takeIf { it.within(.18f) } ?: GyroReading.ZERO

    fun readTilt(key: String, rotation: Int): FloatArray? {
        val prefix = "tilt/$key/$rotation"
        val xyz = floatArrayOf(prefs.getFloat("$prefix/x",0f),prefs.getFloat("$prefix/y",0f),prefs.getFloat("$prefix/z",0f))
        val magnitudeSquared = xyz[0]*xyz[0] + xyz[1]*xyz[1] + xyz[2]*xyz[2]
        return xyz.takeIf { magnitudeSquared in .99f..1.01f }
    }

    fun writeTilt(key: String, rotation: Int, unit: FloatArray) {
        val prefix = "tilt/$key/$rotation"
        prefs.edit().putFloat("$prefix/x",unit[0]).putFloat("$prefix/y",unit[1])
            .putFloat("$prefix/z",unit[2]).apply()
    }

    fun write(key: String, reading: GyroReading) {
        prefs.edit().putFloat("$key/x", reading.x).putFloat("$key/y", reading.y).putFloat("$key/z", reading.z).apply()
    }
}
