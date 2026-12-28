package com.indiag.admin.core

import java.io.File
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * How the phone sits in the car, found from the recording itself, over a rolling minute.
 *
 * "Up" is the gravity direction the phone measured most often in the 60 s around a moment (the mode
 * of a histogram of directions), so the usual resting orientation is the flat normal and braking,
 * bends and bumps are departures from it. A phone that is taken off its mount, or knocked, only
 * disturbs the reference for about a minute. "Forward" is the horizontal direction in which the phone is
 * pushed when the GPS speed rises and pulled back when it falls; when a minute has too little of that,
 * the last good forward is kept (turned to the new up), and with none yet it is guessed from how the
 * phone is held. Together they turn any phone-axes vector into the car's forward/right/up.
 */
object Orientation {
    const val G = 9.80665

    class Reference(
        val up: DoubleArray, val forward: DoubleArray, val forwardFromGps: Boolean, val blocks: Int,
        /** Share of the steady readings in the window that agree with [up], 0..1; low when the phone is being handled. */
        val share: Double = 1.0,
    ) {
        val right: DoubleArray = cross(forward, up)

        /** [v] in the phone's axes as (forward, right, up) of the car. */
        fun toVehicle(x: Double, y: Double, z: Double) = doubleArrayOf(
            forward[0] * x + forward[1] * y + forward[2] * z,
            right[0] * x + right[1] * y + right[2] * z,
            up[0] * x + up[1] * y + up[2] * z)

    }

    /** One short average of the accelerometer: seconds and x, y, z. */
    class Block(val time: Double, val x: Double, val y: Double, val z: Double)

    fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    fun unit(a: DoubleArray): DoubleArray { val n = sqrt(dot(a, a)).coerceAtLeast(1e-12); return doubleArrayOf(a[0] / n, a[1] / n, a[2] / n) }

    /** Degrees between two unit vectors. */
    fun angle(a: DoubleArray, b: DoubleArray) = Math.toDegrees(acos(dot(a, b).coerceIn(-1.0, 1.0)))

    /**
     * The commonest gravity direction among the blocks that look like a car at near-steady speed
     * (the vector is about 1 g long), or null if there are too few.
     */
    fun up(blocks: List<Block>): DoubleArray? = upWithShare(blocks)?.first

    /** As [up], with the share of the steady readings that lie within 4 degrees of it. */
    fun upWithShare(blocks: List<Block>): Pair<DoubleArray, Double>? {
        val quiet = blocks.filter { abs(sqrt(it.x * it.x + it.y * it.y + it.z * it.z) - G) < 0.6 }
        if (quiet.size < 5) return null
        val cells = HashMap<Triple<Int, Int, Int>, Int>()
        fun cell(u: DoubleArray) = Triple(floor(u[0] * 40).toInt(), floor(u[1] * 40).toInt(), floor(u[2] * 40).toInt())
        val units = quiet.map { unit(doubleArrayOf(it.x, it.y, it.z)) }
        for (u in units) cells.merge(cell(u), 1, Int::plus)
        // The fullest cell, counting its neighbours so a ridge split across cell edges is not lost.
        val best = cells.keys.maxByOrNull { k ->
            var n = 0
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) n += cells[Triple(k.first + dx, k.second + dy, k.third + dz)] ?: 0
            n
        }!!
        val seed = unit(doubleArrayOf(best.first + 0.5, best.second + 0.5, best.third + 0.5))
        val near = units.filter { angle(it, seed) < 4.0 }
        val sum = DoubleArray(3)
        for (u in near) for (i in 0..2) sum[i] += u[i]
        return unit(sum) to near.size.toDouble() / units.size
    }

    /**
     * Forward as the horizontal acceleration that goes with speeding up and slowing down.
     * [fixes] are (seconds, speed m/s); needs enough clear accelerations to agree with each other.
     */
    fun forward(up: DoubleArray, blocks: List<Block>, fixes: List<Pair<Double, Double>>, minimum: Int = 15): DoubleArray? {
        val sum = DoubleArray(3)
        var used = 0
        var from = 0
        for (i in 0 until fixes.size - 1) {
            val (t0, s0) = fixes[i]; val (t1, s1) = fixes[i + 1]
            val dt = t1 - t0
            val rate = (s1 - s0) / dt
            if (dt < 0.5 || dt > 2.5 || abs(rate) < 0.5) continue
            while (from < blocks.size && blocks[from].time < t0) from++
            var n = 0; val mean = DoubleArray(3)
            var j = from
            while (j < blocks.size && blocks[j].time <= t1) { mean[0] += blocks[j].x; mean[1] += blocks[j].y; mean[2] += blocks[j].z; n++; j++ }
            if (n == 0) continue
            for (k in 0..2) mean[k] /= n
            val along = dot(mean, up)
            for (k in 0..2) sum[k] += (mean[k] - along * up[k]) * rate
            used++
        }
        val length = sqrt(dot(sum, sum))
        // Few samples, or ones that point every which way, would give a direction made of noise.
        return if (used >= minimum && length / used > 0.2) unit(sum) else null
    }

    /** Forward guessed from how the phone is held, for want of GPS. */
    fun guessForward(up: DoubleArray): DoubleArray {
        // Lying flat: the top edge (+y) points ahead. Upright facing the driver: the back (-z) does.
        val base = if (abs(up[2]) > abs(up[1])) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(0.0, 0.0, -1.0)
        val along = dot(base, up)
        val flat = doubleArrayOf(base[0] - along * up[0], base[1] - along * up[1], base[2] - along * up[2])
        return if (sqrt(dot(flat, flat)) > 0.1) unit(flat) else unit(cross(up, doubleArrayOf(1.0, 0.0, 0.0)))
    }

    fun estimate(blocks: List<Block>, fixes: List<Pair<Double, Double>>): Reference? {
        val (up, share) = upWithShare(blocks) ?: return null
        val gps = forward(up, blocks, fixes)
        return Reference(up, gps ?: guessForward(up), gps != null, blocks.size, share)
    }

    /** References at moments through a recording; between them the vectors are interpolated. */
    class Track(val times: DoubleArray, val refs: List<Reference>) {
        fun at(t: Double): Reference {
            if (t <= times.first()) return refs.first()
            if (t >= times.last()) return refs.last()
            var i = times.binarySearch(t).let { if (it >= 0) return refs[it] else -it - 2 }
            val w = (t - times[i]) / (times[i + 1] - times[i])
            val a = refs[i]; val b = refs[i + 1]
            val up = unit(DoubleArray(3) { a.up[it] * (1 - w) + b.up[it] * w })
            val rough = DoubleArray(3) { a.forward[it] * (1 - w) + b.forward[it] * w }
            val d = dot(rough, up)
            val forward = unit(DoubleArray(3) { rough[it] - d * up[it] })
            return Reference(up, forward, if (w < 0.5) a.forwardFromGps else b.forwardFromGps, a.blocks, a.share * (1 - w) + b.share * w)
        }
    }

    /**
     * A reference every [step] seconds from [from] to [to], each from the [window] seconds centred
     * on it. A window with too few steady readings keeps the previous reference.
     */
    fun rolling(
        blocks: List<Block>, fixes: List<Pair<Double, Double>>, from: Double, to: Double,
        window: Double = 60.0, step: Double = 5.0,
    ): Track? {
        val times = ArrayList<Double>(); val refs = ArrayList<Reference>()
        // Seed forward from everything given (the neighbouring chunks too), for windows with no clear acceleration.
        var forward = upWithShare(blocks)?.first?.let { forward(it, blocks, fixes, 8) }
        var fromGps = forward != null
        var up: DoubleArray? = null
        var t = from
        while (t <= to + 1e-9) {
            val inside = blocks.filter { it.time >= t - window / 2 && it.time <= t + window / 2 }
            val found = upWithShare(inside)
            if (found != null) {
                up = found.first
                val gps = forward(up, inside, fixes.filter { it.first >= t - window / 2 && it.first <= t + window / 2 }, 8)
                if (gps != null) { forward = gps; fromGps = true }
                // A kept forward is only usable if it is still clear of the new up.
                val usable = forward?.let { f -> val d = dot(f, up); val h = doubleArrayOf(f[0] - d * up[0], f[1] - d * up[1], f[2] - d * up[2]); if (sqrt(dot(h, h)) > 0.3) unit(h) else null }
                refs += Reference(up, usable ?: guessForward(up).also { fromGps = false }, usable != null && fromGps, inside.size, found.second)
                times += t
            } else if (refs.isNotEmpty()) {
                refs += refs.last(); times += t
            }
            t += step
        }
        return if (refs.isEmpty()) null else Track(times.toDoubleArray(), refs)
    }

    /** Averages of [seconds] of accelerometer rows, so that vibration cancels and gravity remains. */
    class Blocker(private val seconds: Double = 0.2) {
        val blocks = ArrayList<Block>()
        private var index = Long.MIN_VALUE
        private var n = 0; private var t = 0.0; private var x = 0.0; private var y = 0.0; private var z = 0.0
        fun add(time: Double, ax: Double, ay: Double, az: Double) {
            val i = floor(time / seconds).toLong()
            if (i != index) { flush(); index = i }
            n++; t += time; x += ax; y += ay; z += az
        }
        fun flush() {
            if (n > 0) blocks += Block(t / n, x / n, y / n, z / n)
            n = 0; t = 0.0; x = 0.0; y = 0.0; z = 0.0
        }
    }

    /**
     * The track for one chunk, from it and its neighbours (the window reaches 30 s into each). [chunks] are
     * the session's chunk folders in order and [index] the one wanted. Times are the sensors' elapsed seconds.
     */
    fun forChunk(chunks: List<File>, index: Int): Track? {
        val blocker = Blocker()
        val speeds = ArrayList<Pair<Double, Double>>()
        var from = Double.NaN; var to = Double.NaN
        for (i in maxOf(index - 1, 0)..minOf(index + 1, chunks.size - 1)) {
            readRows(File(chunks[i], "accel.csv"), arrayOf("elapsed_ns", "x", "y", "z")) {
                blocker.add(it[0] / 1e9, it[1], it[2], it[3])
                if (i == index) { if (from.isNaN()) from = it[0] / 1e9; to = it[0] / 1e9 }
            }
            readRows(File(chunks[i], "location.csv"), arrayOf("elapsed_ns", "speed_mps")) { speeds += it[0] / 1e9 to it[1] }
        }
        blocker.flush()
        if (from.isNaN()) return null
        return rolling(blocker.blocks, speeds, from, to)
    }

    /** Streams a CSV, handing over the named columns of every complete row. */
    private fun readRows(file: File, columns: Array<String>, each: (DoubleArray) -> Unit) {
        if (!file.isFile) return
        file.bufferedReader().use { reader ->
            val header = reader.readLine()?.split(",") ?: return
            val at = columns.map { header.indexOf(it) }
            if (at.any { it < 0 }) return
            val out = DoubleArray(columns.size)
            while (true) {
                val parts = (reader.readLine() ?: break).split(",")
                if (parts.size < header.size) continue
                var ok = true
                for (i in at.indices) { val v = parts[at[i]].toDoubleOrNull(); if (v == null) { ok = false; break }; out[i] = v }
                if (ok) each(out)
            }
        }
    }
}
