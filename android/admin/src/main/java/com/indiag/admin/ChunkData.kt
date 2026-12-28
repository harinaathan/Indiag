package com.indiag.admin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.indiag.admin.core.AppLog
import com.indiag.admin.core.Analysis
import com.indiag.admin.core.Motion
import com.indiag.admin.core.Orientation
import com.indiag.admin.core.Sonify
import com.indiag.admin.core.Timeline
import com.indiag.admin.core.WavSamples
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Everything the player needs about one chunk, read once: sound, motion frames, track and vibration. */
class ChunkData(
    val chunk: Timeline.Chunk, origin: Pair<Double, Double>?,
    /** How the phone sits in the car over the rolling minute; this chunk's own estimate if null. */
    references: Orientation.Track? = null,
) {
    val rate: Int
    val plain: ShortArray
    val seconds: Double
    val frames: List<Motion.Frame>
    val fixes: List<Motion.Fix>
    val appEvents: List<AppLog.Event> = AppLog.events(chunk.dir)
    val appLabels: Map<String, String> = AppLog.labels(chunk.dir)
    private val shots: List<AppLog.Shot> = AppLog.shots(chunk.dir)
    private var shotCache: Pair<AppLog.Shot, Bitmap?>? = null

    /** Dominant vibration axis with its mean removed, at its own rate, with times from the chunk start. */
    val vibTimes: DoubleArray
    val vibAxes: Array<DoubleArray>
    val vibRate: Double

    /** Vibration shifted up into hearing at [Sonify.OUT_RATE], covering the whole chunk. */
    private val shifted: DoubleArray by lazy { shiftedVibration() }

    init {
        var t0 = System.nanoTime()
        fun lap(what: String) { val n = System.nanoTime(); android.util.Log.i("IndiagLatency", "  $what ${(n - t0) / 1_000_000} ms"); t0 = n }
        val wav = File(chunk.dir, "audio.wav")
        val samples = if (wav.isFile) WavSamples.open(listOf(wav)) else null
        rate = samples?.sampleRate ?: 48_000
        val raw = samples?.read(0, samples.length) ?: DoubleArray(0)
        plain = ShortArray(raw.size) { (raw[it] * 32767).roundToInt().coerceIn(-32768, 32767).toShort() }

        lap("audio read")
        val accel = Analysis.readCsv(File(chunk.dir, "accel.csv"))
        val gyro = Analysis.readCsv(File(chunk.dir, "gyro.csv"))
        val location = Analysis.readCsv(File(chunk.dir, "location.csv"))
        lap("csv read")
        val zero = chunk.startElapsedNs ?: accel.firstOrNull()?.get("elapsed_ns")?.toLongOrNull() ?: 0L
        fun rel(row: Map<String, String>) = ((row["elapsed_ns"]?.toLongOrNull() ?: 0L) - zero) / 1e9
        fun axes(rows: List<Map<String, String>>) = Array(3) { a -> DoubleArray(rows.size) { rows[it]["xyz"[a].toString()]?.toDoubleOrNull() ?: 0.0 } }
        vibTimes = DoubleArray(accel.size) { rel(accel[it]) }
        vibAxes = axes(accel)
        vibRate = if (vibTimes.size > 1) (vibTimes.size - 1) / (vibTimes.last() - vibTimes.first()).coerceAtLeast(1e-6) else 0.0
        seconds = maxOf(samples?.let { it.length.toDouble() / it.sampleRate } ?: 0.0,
            vibTimes.lastOrNull() ?: 0.0, chunk.durationMs / 1000.0)
        fixes = location.mapNotNull { r ->
            val lat = r["lat"]?.toDoubleOrNull(); val lon = r["lon"]?.toDoubleOrNull()
            if (lat == null || lon == null) null
            else Motion.Fix(rel(r), lat, lon, r["speed_mps"]?.toDoubleOrNull() ?: 0.0, r["bearing_deg"]?.toDoubleOrNull() ?: 0.0)
        }
        lap("arrays")
        frames = Motion.frames(vibTimes, vibAxes, DoubleArray(gyro.size) { rel(gyro[it]) }, axes(gyro), fixes, seconds, origin, references, zero / 1e9)
        lap("motion frames")
    }

    /** Where the first fix is, for placing later chunks on the same map. */
    val firstFix get() = fixes.firstOrNull()?.let { it.lat to it.lon }

    private fun shiftedVibration(): DoubleArray {
        val out = DoubleArray((seconds * Sonify.OUT_RATE).toInt() + 1)
        if (vibTimes.size < 16) return out
        val axis = vibAxes.indices.maxByOrNull { a -> val m = vibAxes[a].average(); vibAxes[a].sumOf { (it - m) * (it - m) } } ?: return out
        val one = Analysis.segments(vibTimes, Array(3) { vibAxes[axis] })
        for (piece in one.pieces) {
            val shifted = Sonify.shift(piece.data[0], one.rate, SHIFT_HZ)
            val at = (piece.grid[0].coerceAtLeast(0.0) * Sonify.OUT_RATE).toInt()
            for (i in shifted.indices) if (at + i < out.size) out[at + i] = shifted[i]
        }
        return out
    }

    /** The audio to play: plain, plain with shifted vibration mixed in, or vibration alone. */
    fun pcm(mode: Mode, gain: Double): ShortArray {
        if (mode == Mode.PLAIN) return plain
        val length = if (mode == Mode.VIBRATION) (seconds * rate).toInt() else plain.size
        val vib = Sonify.toRate(shifted, rate)
        val base = DoubleArray(length) { if (mode == Mode.MIXED && it < plain.size) plain[it] / 32768.0 else 0.0 }
        val mixed = Sonify.mix(base, vib, gain * 0.3)
        return ShortArray(length) { (mixed[it] * 32767).roundToInt().toShort() }
    }

    /** Vibration power spectrum of the window around [time]: bin width in Hz and the power of each bin. */
    fun spectrum(time: Double, window: Double = 2.0): Pair<Double, DoubleArray> {
        if (vibRate <= 0) return 0.0 to DoubleArray(0)
        val from = vibTimes.indexOfFirst { it >= time - window / 2 }.takeIf { it >= 0 } ?: return 0.0 to DoubleArray(0)
        val to = vibTimes.indexOfLast { it <= time + window / 2 }
        val size = to - from + 1
        if (size < 32) return 0.0 to DoubleArray(0)
        val power = DoubleArray(size / 2 + 1)
        val hann = Analysis.hanning(size)
        for (a in 0 until 3) {
            val mean = (from..to).sumOf { vibAxes[a][it] } / size
            val (re, im) = com.indiag.admin.core.Fft.rfft(DoubleArray(size) { (vibAxes[a][from + it] - mean) * hann[it] })
            for (k in power.indices) power[k] += re[k] * re[k] + im[k] * im[k]
        }
        for (k in power.indices) power[k] = Math.sqrt(power[k]) * 2 / size
        return vibRate / size to power
    }

    /** The app the log says was in front at [utcMs], by name. */
    fun appNameAt(utcMs: Long): String? = AppLog.at(appEvents, utcMs)?.let { AppLog.name(it.pkg, appLabels) }

    /** The last snapshot at or before [utcMs], decoded, with when it was taken and what the log said then. */
    class Snapshot(val bitmap: Bitmap, val utcMs: Long, val loggedApp: String)

    fun snapshotAt(utcMs: Long): Snapshot? {
        val shot = AppLog.shotAt(shots, utcMs) ?: return null
        val cached = shotCache?.takeIf { it.first === shot }
        val bitmap = if (cached != null) cached.second else
            AppLog.jpeg(chunk.dir, shot)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }.also { shotCache = shot to it }
        return bitmap?.let { Snapshot(it, shot.utcMs, AppLog.name(shot.pkg, appLabels)) }
    }

    fun frameAt(time: Double) = frames.getOrNull((time * Motion.RATE).toInt().coerceIn(0, (frames.size - 1).coerceAtLeast(0)))

    enum class Mode(val label: String) { PLAIN("Audio"), MIXED("Audio + vibration"), VIBRATION("Vibration only") }

    companion object {
        /** Every vibration frequency is moved up by this much: a 20 Hz shake plays at 270 Hz. */
        const val SHIFT_HZ = 250.0
    }
}
