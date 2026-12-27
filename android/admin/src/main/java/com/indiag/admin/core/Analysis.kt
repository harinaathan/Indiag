package com.indiag.admin.core

import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * First-pass analysis of one recorded session: spectra, idle jolts and candidate sources.
 * A port of analysis/analyse.py, kept equivalent by tests against its output. Candidates, not a
 * diagnosis. Amplitudes are not calibrated: compare only recordings made with the same phone in the same mount.
 */
object Analysis {
    const val STATIONARY_MPS = 0.5
    val IDLE_RPM_RANGE = 600.0 to 1100.0
    const val AXES = "xyz"

    class Session(
        val audio: DoubleArray,
        val audioRate: Int,
        val seconds: DoubleArray,
        /** Acceleration by axis (x, y, z), each as long as [seconds]. */
        val axes: Array<DoubleArray>,
        /** Pairs of (seconds, metres per second). */
        val speeds: List<Pair<Double, Double>>,
    )

    class Piece(val grid: DoubleArray, val data: Array<DoubleArray>) {
        val size get() = grid.size
        fun slice(from: Int, to: Int) = Piece(grid.copyOfRange(from, to), Array(3) { data[it].copyOfRange(from, to) })
    }

    data class Peak(val freq: Double, val amplitude: Double, val ratio: Double)
    data class Jolt(val time: Double, val strength: Double, val axis: Char)
    data class Gap(val at: Double, val length: Double)
    class Spectrum(val freqs: DoubleArray, val amplitude: DoubleArray)
    class Segments(val rate: Double, val pieces: List<Piece>, val gaps: List<Gap>)

    data class Result(
        val accelRate: Double,
        val resolution: Double,
        val gaps: List<Gap>,
        val idleSeconds: Double,
        val locationKnown: Boolean,
        val vibration: Map<Char, List<Peak>>,
        val audio: List<Peak>,
        val jolts: List<Jolt>,
        val rpm: Double?,
        val rpmEstimated: Boolean,
        val cylinders: Int?,
        val start: Double,
    )

    // ---- numpy equivalents -------------------------------------------------------------------

    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val sorted = values.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** numpy's default (linear) percentile. */
    fun percentile(values: DoubleArray, percent: Double): Double {
        val sorted = values.sortedArray()
        val position = (sorted.size - 1) * percent / 100
        val lower = floor(position).toInt()
        val upper = min(lower + 1, sorted.size - 1)
        return sorted[lower] + (sorted[upper] - sorted[lower]) * (position - lower)
    }

    fun hanning(size: Int): DoubleArray =
        if (size == 1) doubleArrayOf(1.0) else DoubleArray(size) { 0.5 - 0.5 * cos(2 * PI * it / (size - 1)) }

    /** numpy.interp: values outside the range take the end values. */
    fun interp(x: DoubleArray, xp: DoubleArray, fp: DoubleArray): DoubleArray {
        val out = DoubleArray(x.size)
        var j = 0
        for (i in x.indices) {
            val v = x[i]
            out[i] = when {
                v <= xp[0] -> fp[0]
                v >= xp.last() -> fp.last()
                else -> {
                    while (j + 1 < xp.size - 1 && xp[j + 1] <= v) j++
                    while (j > 0 && xp[j] > v) j--
                    if (xp[j + 1] == xp[j]) fp[j] else (fp[j + 1] - fp[j]) / (xp[j + 1] - xp[j]) * (v - xp[j]) + fp[j]
                }
            }
        }
        return out
    }

    // ---- loading -------------------------------------------------------------------------------

    /** Rows of a CSV with every field present: a killed app can leave a half-written last row. */
    fun readCsv(file: File): List<Map<String, String>> {
        if (!file.exists() || file.length() == 0L) return emptyList()
        val lines = file.readLines().filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val header = lines.first().split(",")
        return lines.drop(1).map { it.split(",") }
            .filter { it.size >= header.size && it.take(header.size).none(String::isEmpty) }
            .map { header.zip(it).toMap() }
    }

    /** 16-bit mono PCM from a WAV file, and its sample rate. */
    fun readWav(bytes: ByteArray): Pair<DoubleArray, Int> {
        require(bytes.size >= 44 && String(bytes, 0, 4) == "RIFF") { "not a WAV file" }
        fun int(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)
        var rate = 48_000
        var at = 12
        while (at + 8 <= bytes.size) {
            val name = String(bytes, at, 4)
            val length = int(at + 4)
            if (name == "fmt ") rate = int(at + 12)
            if (name == "data") {
                val available = min(length.toLong() and 0xFFFFFFFFL, (bytes.size - at - 8).toLong()).toInt()
                val samples = available / 2
                return DoubleArray(samples) {
                    val i = at + 8 + 2 * it
                    ((bytes[i].toInt() and 0xFF) or (bytes[i + 1].toInt() shl 8)).toShort() / 32768.0
                } to rate
            }
            at += 8 + length + (length and 1)
        }
        return DoubleArray(0) to rate
    }

    /** All chunks of a session folder, in order. */
    fun load(folder: File): Session {
        val audio = ArrayList<DoubleArray>()
        var rate = 48_000
        val accel = ArrayList<Map<String, String>>()
        val location = ArrayList<Map<String, String>>()
        for (chunk in folder.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }) {
            val wav = File(chunk, "audio.wav")
            if (wav.exists()) {
                val (samples, sampleRate) = readWav(wav.readBytes())
                rate = sampleRate
                audio += samples
            }
            accel += readCsv(File(chunk, "accel.csv"))
            location += readCsv(File(chunk, "location.csv"))
        }
        val usable = accel.filter { row -> listOf("elapsed_ns", "x", "y", "z").all { row[it]?.toDoubleOrNull() != null } }
        val joined = DoubleArray(audio.sumOf { it.size })
        var at = 0
        for (part in audio) { part.copyInto(joined, at); at += part.size }
        return Session(
            joined, rate,
            DoubleArray(usable.size) { usable[it].getValue("elapsed_ns").toDouble() / 1e9 },
            Array(3) { axis -> DoubleArray(usable.size) { usable[it].getValue(AXES[axis].toString()).toDouble() } },
            location.mapNotNull { row ->
                val time = row["elapsed_ns"]?.toDoubleOrNull()
                val speed = row["speed_mps"]?.toDoubleOrNull()
                if (time != null && speed != null) time / 1e9 to speed else null
            },
        )
    }

    // ---- analysis ------------------------------------------------------------------------------

    /** Split at gaps and resample each piece to a uniform rate. */
    fun segments(seconds: DoubleArray, axes: Array<DoubleArray>, maxGap: Double = 0.5): Segments {
        if (seconds.size < 2) return Segments(0.0, emptyList(), emptyList())
        val order = seconds.indices.sortedBy { seconds[it] }
        val t = DoubleArray(seconds.size) { seconds[order[it]] }
        val data = Array(3) { axis -> DoubleArray(t.size) { axes[axis][order[it]] } }
        val steps = DoubleArray(t.size - 1) { t[it + 1] - t[it] }
        val rate = 1 / median(steps.filter { it > 0 }.toDoubleArray())
        val breaks = steps.indices.filter { steps[it] > maxGap }
        val gaps = breaks.map { Gap(t[it], steps[it]) }
        val pieces = ArrayList<Piece>()
        val firsts = listOf(0) + breaks.map { it + 1 }
        val lasts = breaks.map { it + 1 } + t.size
        for ((first, last) in firsts.zip(lasts)) {
            if (last - first < 2) continue
            val step = 1 / rate
            val count = ceil((t[last - 1] - t[first]) / step).toInt()
            if (count <= 0) continue
            val grid = DoubleArray(count) { t[first] + it * step }
            val xp = t.copyOfRange(first, last)
            pieces += Piece(grid, Array(3) { interp(grid, xp, data[it].copyOfRange(first, last)) })
        }
        return Segments(rate, pieces, gaps)
    }

    /** Welch average of Hann windows over 1-D pieces: frequencies and RMS amplitude. */
    fun spectrum(pieces: List<DoubleArray>, rate: Double, seconds: Double = 8.0): Spectrum {
        val longest = pieces.maxOfOrNull { it.size } ?: 0
        val size = min((rate * seconds).toInt(), longest)
        if (size < 16) return Spectrum(DoubleArray(0), DoubleArray(0))
        val window = hanning(size)
        val total = DoubleArray(size / 2 + 1)
        var count = 0
        for (piece in pieces) {
            var start = 0
            while (start <= piece.size - size) {
                var mean = 0.0
                for (i in 0 until size) mean += piece[start + i]
                mean /= size
                val block = DoubleArray(size) { (piece[start + it] - mean) * window[it] }
                val (re, im) = Fft.rfft(block)
                for (k in total.indices) total[k] += re[k] * re[k] + im[k] * im[k]
                count++
                start += size / 2
            }
        }
        val scale = sqrt(2.0) / window.sum()
        val amplitude = DoubleArray(total.size) { sqrt(total[it] / count) * scale }
        val unit = 1.0 / (size * (1.0 / rate))
        return Spectrum(DoubleArray(total.size) { it * unit }, amplitude)
    }

    /** Strongest local maxima that stand well above the median level. */
    fun peaks(spectrum: Spectrum, count: Int = 8, prominence: Double = 6.0, lowest: Double = 2.0): List<Peak> {
        val (freqs, amplitude) = spectrum.freqs to spectrum.amplitude
        if (freqs.size < 3) return emptyList()
        val floor = median(amplitude) + 1e-12
        val found = ArrayList<Peak>()
        for (i in 1 until amplitude.size - 1) {
            val left = amplitude[i - 1]
            val mid = amplitude[i]
            val right = amplitude[i + 1]
            if (freqs[i] >= lowest && mid > left && mid >= right && mid > prominence * floor) {
                val curve = left - 2 * mid + right
                val shift = if (curve != 0.0) 0.5 * (left - right) / curve else 0.0
                found += Peak(freqs[i] + shift * (freqs[1] - freqs[0]), mid, mid / floor)
            }
        }
        return found.sortedBy { -it.amplitude }.take(count)
    }

    /** Short events that stand out from the steady vibration. */
    fun jolts(pieces: List<Piece>, rate: Double, minimum: Double = 0.5, factor: Double = 8.0): List<Jolt> {
        val events = ArrayList<Jolt>()
        val width = max(rate.toInt(), 3)
        for (piece in pieces) {
            val n = piece.size
            if (n < width * 2) continue
            val pad = width / 2
            val moving = Array(3) { axis ->
                val padded = DoubleArray(n + 2 * pad) { piece.data[axis][(it - pad).coerceIn(0, n - 1)] }
                val prefix = DoubleArray(padded.size + 1)
                for (i in padded.indices) prefix[i + 1] = prefix[i] + padded[i]
                val shift = (width - 1) / 2
                DoubleArray(n) { i ->
                    // numpy 'same' convolution with a box of ones/width, zero outside the padded signal
                    val centre = i + pad
                    val high = min(centre + shift, padded.size - 1)
                    val low = max(centre + shift - (width - 1), 0)
                    abs(piece.data[axis][i] - (prefix[high + 1] - prefix[low]) / width)
                }
            }
            val size = DoubleArray(n) { i -> max(moving[0][i], max(moving[1][i], moving[2][i])) }
            val middle = median(size)
            val limit = max(
                minimum,
                max(middle + factor * median(DoubleArray(n) { abs(size[it] - middle) }), 2.5 * percentile(size, 95.0)),
            )
            for (i in 0 until n) {
                if (size[i] <= limit) continue
                val axis = (0 until 3).maxByOrNull { moving[it][i] }!!
                val event = Jolt(piece.grid[i], size[i], AXES[axis])
                if (events.isNotEmpty() && event.time - events.last().time < 0.5) {
                    if (event.strength > events.last().strength) events[events.size - 1] = event
                } else {
                    events += event
                }
            }
        }
        return events
    }

    /** RPM whose firing frequency is the strongest peak in the idle range, or null. */
    fun estimateIdleRpm(found: List<Peak>, cylinders: Int): Double? {
        val firing = cylinders / 2.0
        val low = firing * IDLE_RPM_RANGE.first / 60
        val high = firing * IDLE_RPM_RANGE.second / 60
        val inside = found.filter { it.freq in low..high }
        return inside.maxByOrNull { it.amplitude }?.let { it.freq / firing * 60 }
    }

    /** Engine orders that explain a frequency, with what shares that order. */
    fun candidates(freq: Double, rpm: Double, cylinders: Int, resolution: Double): List<Pair<Double, String>> {
        val crank = rpm / 60
        val firing = cylinders / 2.0
        // Later entries replace earlier ones with the same order, as in the Python dictionary.
        val known = LinkedHashMap<Double, String>()
        known[0.5] = "camshaft speed: uneven combustion between cylinders, injector or valve fault"
        known[1.0] = "crankshaft speed: crank, flywheel, clutch or pulley imbalance"
        known[firing] = "firing frequency: normal combustion; high levels point to mounts or exhaust contact"
        known[2.0] = "twice crankshaft speed: accessory drive or secondary engine forces"
        known[2 * firing] = "second firing harmonic: combustion, mounts or exhaust"
        if (cylinders == 3) known[1.0] = known.getValue(1.0) + "; three-cylinder engines also rock at this order by design"
        val tolerance = max(resolution, 0.02 * freq)
        return known.entries.sortedBy { it.key }
            .filter { abs(freq - it.key * crank) <= tolerance }
            .map { it.key to it.value }
    }

    private fun movingMask(times: DoubleArray, speeds: List<Pair<Double, Double>>): BooleanArray? {
        if (speeds.isEmpty()) return null
        val sorted = speeds.sortedWith(compareBy({ it.first }, { it.second }))
        val at = DoubleArray(sorted.size) { sorted[it].first }
        val speed = DoubleArray(sorted.size) { sorted[it].second }
        val along = interp(times, at, speed)
        return BooleanArray(times.size) { along[it] > STATIONARY_MPS }
    }

    fun analyse(session: Session, cylinders: Int? = null, rpm: Double? = null): Result {
        val seg = segments(session.seconds, session.axes)
        val idle = ArrayList<Piece>()
        for (piece in seg.pieces) {
            val moving = movingMask(piece.grid, session.speeds)
            if (moving == null) {
                idle += piece
                continue
            }
            // Runs where the phone is stationary: [from, to) between changes of the mask.
            var from = -1
            for (i in 0..piece.size) {
                val still = i < piece.size && !moving[i]
                if (still && from < 0) from = i
                if (!still && from >= 0) {
                    if (i - from > 1) idle += piece.slice(from, i)
                    from = -1
                }
            }
        }
        val vibration = LinkedHashMap<Char, List<Peak>>()
        var resolution = 0.0
        for ((i, axis) in AXES.withIndex()) {
            val s = spectrum(idle.map { it.data[i] }, seg.rate)
            vibration[axis] = peaks(s)
            if (s.freqs.size > 1) resolution = s.freqs[1]
        }
        var speed = rpm
        var estimated = false
        if (rpm == null && cylinders != null && cylinders > 0) {
            speed = estimateIdleRpm(vibration.values.flatten(), cylinders)
            estimated = speed != null
        }
        val sound = spectrum(listOf(session.audio), session.audioRate.toDouble(), seconds = 4.0)
        return Result(
            accelRate = seg.rate,
            resolution = resolution,
            gaps = seg.gaps,
            idleSeconds = if (seg.rate != 0.0) idle.sumOf { it.size } / seg.rate else 0.0,
            locationKnown = session.speeds.isNotEmpty(),
            vibration = vibration,
            audio = peaks(sound, lowest = 15.0),
            jolts = if (seg.rate != 0.0) jolts(idle, seg.rate) else emptyList(),
            rpm = speed,
            rpmEstimated = estimated,
            cylinders = cylinders,
            start = session.seconds.minOrNull() ?: 0.0,
        )
    }

    private fun f(format: String, vararg args: Any?) = String.format(Locale.ROOT, format, *args)

    fun report(result: Result): String {
        val lines = ArrayList<String>()
        lines += listOf(
            "# Indiag session report", "",
            "Candidates, not a diagnosis. Amplitudes are uncalibrated.", "",
            f("- Accelerometer rate: %.0f Hz (sees up to %.0f Hz)", result.accelRate, result.accelRate / 2),
            f("- Stationary data: %.0f s", result.idleSeconds) +
                if (result.locationKnown) "" else " (no location: all data treated as stationary)",
            "- Gaps in motion data: ${result.gaps.size}",
        )
        result.rpm?.let {
            val source = if (result.rpmEstimated) "estimated from the vibration itself" else "given"
            lines += f("- Idle speed: %.0f rpm (%s)", it, source)
        }
        lines += listOf("", "## Vibration peaks while stationary", "",
            "| Axis | Hz | RMS m/s² | Above floor | Candidates |", "|---|---|---|---|---|")
        for ((axis, found) in result.vibration) {
            for (peak in found) {
                val explained = if (result.rpm != null && result.cylinders != null) {
                    candidates(peak.freq, result.rpm, result.cylinders, result.resolution)
                } else emptyList()
                val text = explained.joinToString("; ") { (order, text) -> "order ${trim(order)}, $text" }.ifEmpty { "unmatched" }
                lines += f("| %s | %.2f | %.3f | %.0f× | %s |", axis, peak.freq, peak.amplitude, peak.ratio, text)
            }
        }
        if (result.rpmEstimated) {
            lines += listOf("", "The idle speed was taken from these peaks, so the firing-frequency match is " +
                "assumed, not confirmed. Enter the idle speed from the tachometer or OBD-II.")
        }
        lines += listOf("", "## Sound peaks (whole session)", "", "| Hz | Level | Above floor |", "|---|---|---|")
        lines += result.audio.map { f("| %.1f | %.5f | %.0f× |", it.freq, it.amplitude, it.ratio) }
        lines += listOf("", "## Jolts while stationary: ${result.jolts.size}", "",
            "| Seconds into session | m/s² | Strongest axis |", "|---|---|---|")
        lines += result.jolts.take(50).map { f("| %.1f | %.2f | %s |", it.time - result.start, it.strength, it.axis) }
        return lines.joinToString("\n") + "\n"
    }

    /** Python's {:g} for the engine orders used here (0.5, 1, 1.5, 2, 3...). */
    private fun trim(order: Double) = if (order == floor(order)) order.toLong().toString() else order.toString()
}
