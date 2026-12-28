package com.indiag.admin.core

import java.io.File
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.floor
import kotlin.math.sqrt
import org.json.JSONObject

/**
 * How the phone sits in the car, found from the recording itself.
 *
 * "Up" is the gravity direction the phone measured most often over a whole session (the mode of a
 * histogram of directions), so the usual resting orientation is the flat normal and braking, bends
 * and bumps are departures from it. "Forward" is the horizontal direction in which the phone is pushed
 * when the GPS speed rises and pulled back when it falls. Where there is not enough GPS to tell,
 * forward is guessed from how the phone is held (upright facing the driver, or lying flat) and the
 * reference says so. Together they turn any phone-axes vector into the car's forward/right/up.
 */
object Orientation {
    const val G = 9.80665

    class Reference(val up: DoubleArray, val forward: DoubleArray, val forwardFromGps: Boolean, val blocks: Int) {
        val right: DoubleArray = cross(forward, up)

        /** [v] in the phone's axes as (forward, right, up) of the car. */
        fun toVehicle(x: Double, y: Double, z: Double) = doubleArrayOf(
            forward[0] * x + forward[1] * y + forward[2] * z,
            right[0] * x + right[1] * y + right[2] * z,
            up[0] * x + up[1] * y + up[2] * z)

        fun toJson() = JSONObject().put("up", up.toList()).put("forward", forward.toList())
            .put("gps", forwardFromGps).put("blocks", blocks)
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
    fun up(blocks: List<Block>): DoubleArray? {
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
        return unit(sum)
    }

    /**
     * Forward as the horizontal acceleration that goes with speeding up and slowing down.
     * [fixes] are (seconds, speed m/s); needs enough clear accelerations to agree with each other.
     */
    fun forward(up: DoubleArray, blocks: List<Block>, fixes: List<Pair<Double, Double>>): DoubleArray? {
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
        return if (used >= 15 && length / used > 0.2) unit(sum) else null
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
        val up = up(blocks) ?: return null
        val gps = forward(up, blocks, fixes)
        return Reference(up, gps ?: guessForward(up), gps != null, blocks.size)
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
     * The reference for every chunk of a session folder, from all of them. Cached in the folder,
     * and made again when the number of chunks changes.
     */
    fun forSession(session: File): Reference? {
        val chunks = session.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }
        val cache = File(session, "orientation.json")
        if (cache.isFile) runCatching {
            val j = JSONObject(cache.readText())
            if (j.getInt("chunks") == chunks.size) {
                val u = j.getJSONArray("up"); val f = j.getJSONArray("forward")
                return Reference(DoubleArray(3) { u.getDouble(it) }, DoubleArray(3) { f.getDouble(it) }, j.getBoolean("gps"), j.getInt("blocks"))
            }
        }
        val blocker = Blocker()
        val speeds = ArrayList<Pair<Double, Double>>()
        for (chunk in chunks) {
            readRows(File(chunk, "accel.csv"), arrayOf("elapsed_ns", "x", "y", "z")) { blocker.add(it[0] / 1e9, it[1], it[2], it[3]) }
            readRows(File(chunk, "location.csv"), arrayOf("elapsed_ns", "speed_mps")) { speeds += it[0] / 1e9 to it[1] }
        }
        blocker.flush()
        val reference = estimate(blocker.blocks, speeds) ?: return null
        runCatching { cache.writeText(reference.toJson().put("chunks", chunks.size).toString()) }
        return reference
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
