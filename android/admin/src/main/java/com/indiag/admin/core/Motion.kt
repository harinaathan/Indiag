package com.indiag.admin.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * What the vehicle was doing during one chunk, 25 times a second, for drawing on a map.
 *
 * Roll and pitch come from the direction of gravity in the accelerometer, relative to the
 * chunk's own average, so a phone that is not mounted level still reads 0 at rest and the numbers
 * are changes of attitude. Steady cornering and braking also tilt the gravity estimate, so they
 * show up as lean: this is a body-lean display, not a calibrated attitude. Yaw rate is the gyroscope's
 * rotation about gravity. Position and heading come from the location fixes, and the bumps are
 * the accelerometer minus its own slow average. The phone's mounting direction is not known, so
 * forward/side/up accelerations are in the phone's axes unless the mount is aligned with the car.
 */
object Motion {
    const val RATE = 25.0

    class Frame(
        val time: Double,
        val rollDeg: Double,
        val pitchDeg: Double,
        val yawRateDps: Double,
        /** Bumps in the phone's x, y, z, m/s². */
        val bump: DoubleArray,
        val east: Double?,
        val north: Double?,
        val headingDeg: Double?,
        val speedMps: Double?,
    )

    class Fix(val time: Double, val lat: Double, val lon: Double, val speed: Double, val bearing: Double)

    /** [times] in seconds from the chunk start, [accel] and [gyro] as x, y, z rows. */
    fun frames(
        times: DoubleArray, accel: Array<DoubleArray>,
        gyroTimes: DoubleArray, gyro: Array<DoubleArray>,
        fixes: List<Fix>, seconds: Double, origin: Pair<Double, Double>? = null,
    ): List<Frame> {
        if (times.size < 2) return emptyList()
        val count = (seconds * RATE).toInt()
        val grid = DoubleArray(count) { it / RATE }
        val a = Array(3) { Analysis.interp(grid, times, accel[it]) }
        val slow = Array(3) { smooth(a[it], (RATE * 1.0).toInt()) }
        val mean = DoubleArray(3) { slow[it].average() }
        val rest = tilt(mean[0], mean[1], mean[2])
        val g = if (gyroTimes.size >= 2) Array(3) { Analysis.interp(grid, gyroTimes, gyro[it]) } else null
        val fixTimes = fixes.map { it.time }.toDoubleArray()
        fun along(f: (Fix) -> Double) = if (fixes.size >= 2) Analysis.interp(grid, fixTimes, DoubleArray(fixes.size) { f(fixes[it]) }) else null
        val lat = along { it.lat }
        val lon = along { it.lon }
        val speed = along { it.speed }
        val bearing = unwrapped(fixes)?.let { Analysis.interp(grid, fixTimes, it) }
        val (lat0, lon0) = origin ?: fixes.firstOrNull()?.let { it.lat to it.lon } ?: (0.0 to 0.0)
        return grid.indices.map { i ->
            val (roll, pitch) = tilt(slow[0][i], slow[1][i], slow[2][i])
            // Rotation about the (smoothed) gravity direction.
            val yaw = g?.let {
                val gx = slow[0][i]; val gy = slow[1][i]; val gz = slow[2][i]
                val norm = hypot(hypot(gx, gy), gz).coerceAtLeast(1e-9)
                (it[0][i] * gx + it[1][i] * gy + it[2][i] * gz) / norm * 180 / PI
            } ?: 0.0
            Frame(grid[i], roll - rest.first, pitch - rest.second, yaw,
                DoubleArray(3) { a[it][i] - slow[it][i] },
                if (lon != null) (lon[i] - lon0) * 111_320.0 * cos(lat0 * PI / 180) else null,
                if (lat != null) (lat[i] - lat0) * 110_540.0 else null,
                bearing?.get(i)?.let { ((it % 360) + 360) % 360 },
                speed?.get(i))
        }
    }

    /** (roll, pitch) in degrees from a gravity reading in the phone's axes. */
    fun tilt(x: Double, y: Double, z: Double) =
        atan2(y, z) * 180 / PI to atan2(-x, hypot(y, z)) * 180 / PI

    /** Moving average over [width] samples, same length. */
    fun smooth(v: DoubleArray, width: Int): DoubleArray {
        val w = width.coerceAtLeast(1)
        val out = DoubleArray(v.size)
        var sum = 0.0
        for (i in v.indices) {
            sum += v[i]
            if (i >= w) sum -= v[i - w]
            out[i] = sum / minOf(i + 1, w)
        }
        return out
    }

    /** Bearings without the jump at 360 -> 0, so they can be interpolated. */
    private fun unwrapped(fixes: List<Fix>): DoubleArray? {
        if (fixes.size < 2) return null
        val out = DoubleArray(fixes.size)
        out[0] = fixes[0].bearing
        for (i in 1 until fixes.size) {
            var d = fixes[i].bearing - fixes[i - 1].bearing
            while (d > 180) d -= 360
            while (d < -180) d += 360
            out[i] = out[i - 1] + d
        }
        return out
    }

}
