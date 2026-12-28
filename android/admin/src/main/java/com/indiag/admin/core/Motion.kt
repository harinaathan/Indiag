package com.indiag.admin.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * What the vehicle was doing during one chunk, 25 times a second, for drawing on a map.
 *
 * Everything is in the car's own axes (forward, right, up), found by [Orientation] over a rolling
 * minute: the commonest resting orientation of the phone in that minute is "flat", so roll and pitch are
 * the lean away from it. Roll is positive with the right side down, pitch positive with the nose up, yaw
 * rate positive when turning right. Steady cornering and braking also tilt the measured gravity,
 * so they show up as lean: this is a body-lean display, not a calibrated attitude. Bumps are the
 * accelerometer minus its own one-second average. Position and heading come from the location fixes.
 */
object Motion {
    const val RATE = 25.0

    class Frame(
        val time: Double,
        val rollDeg: Double,
        val pitchDeg: Double,
        val yawRateDps: Double,
        /** Bumps along the car's forward, right and up, m/s². */
        val bump: DoubleArray,
        /** How settled the phone's orientation was in the minute around this frame, 0..1. */
        val steadiness: Double,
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
        references: Orientation.Track? = null,
        /** The sensors' elapsed seconds at the start of the chunk, to look the references up by. */
        clock: Double = 0.0,
    ): List<Frame> {
        if (times.size < 2) return emptyList()
        val count = (seconds * RATE).toInt()
        val grid = DoubleArray(count) { it / RATE }
        val a = Array(3) { Analysis.interp(grid, times, accel[it]) }
        val slow = Array(3) { smooth(a[it], (RATE * 1.0).toInt()) }
        // Without a track (no neighbours, no GPS needed), this chunk's own commonest orientation stands in.
        val own = if (references != null) null else Orientation.Blocker().let { b ->
            for (i in times.indices) b.add(times[i], accel[0][i], accel[1][i], accel[2][i])
            b.flush()
            Orientation.estimate(b.blocks, emptyList())
        } ?: Orientation.Reference(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 1.0, 0.0), false, 0)
        val g = if (gyroTimes.size >= 2) Array(3) { Analysis.interp(grid, gyroTimes, gyro[it]) } else null
        val fixTimes = fixes.map { it.time }.toDoubleArray()
        fun along(f: (Fix) -> Double) = if (fixes.size >= 2) Analysis.interp(grid, fixTimes, DoubleArray(fixes.size) { f(fixes[it]) }) else null
        val lat = along { it.lat }
        val lon = along { it.lon }
        val speed = along { it.speed }
        val bearing = unwrapped(fixes)?.let { Analysis.interp(grid, fixTimes, it) }
        val (lat0, lon0) = origin ?: fixes.firstOrNull()?.let { it.lat to it.lon } ?: (0.0 to 0.0)
        return grid.indices.map { i ->
            val ref = references?.at(clock + grid[i]) ?: own!!
            val lean = ref.toVehicle(slow[0][i], slow[1][i], slow[2][i])
            // Which way the true vertical leans in the car: rolled right-down puts it toward the left.
            val roll = atan2(-lean[1], lean[2]) * 180 / PI
            val pitch = atan2(lean[0], hypot(lean[1], lean[2])) * 180 / PI
            // Turning right is a clockwise turn seen from above, which is negative about "up".
            val yaw = g?.let { -(it[0][i] * ref.up[0] + it[1][i] * ref.up[1] + it[2][i] * ref.up[2]) * 180 / PI } ?: 0.0
            Frame(grid[i], roll, pitch, yaw,
                ref.toVehicle(a[0][i] - slow[0][i], a[1][i] - slow[1][i], a[2][i] - slow[2][i]), ref.share,
                if (lon != null) (lon[i] - lon0) * 111_320.0 * cos(lat0 * PI / 180) else null,
                if (lat != null) (lat[i] - lat0) * 110_540.0 else null,
                bearing?.get(i)?.let { ((it % 360) + 360) % 360 },
                speed?.get(i))
        }
    }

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
