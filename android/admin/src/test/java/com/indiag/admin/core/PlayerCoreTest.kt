package com.indiag.admin.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayerCoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun wav(file: File, seconds: Int, rate: Int = 8000) {
        val pcm = ByteArray(seconds * rate * 2)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(pcm.size)
        }.array()
        file.writeBytes(header + pcm)
    }

    private fun chunk(store: File, session: String, name: String, startMs: Long?, seconds: Int) {
        val dir = File(store, "dev/$session/$name").apply { mkdirs() }
        if (startMs != null) File(dir, "meta.json").writeText("""{"started_utc_ms":$startMs,"started_elapsed_ns":5}""")
        wav(File(dir, "audio.wav"), seconds)
    }

    @Test fun chunksComeInTimeOrderGroupedByDateAndHour() {
        val utc = ZoneId.of("UTC")
        val t = 1_767_000_000_000L - 1_767_000_000_000L % 3_600_000     // an exact hour
        chunk(folder.root, "s2", "000000", t + 86_400_000, 60)           // next day
        chunk(folder.root, "s1", "000001", t + 3_600_000 + 60_000, 30)   // hour + 1, later chunk
        chunk(folder.root, "s1", "000000", t + 3_600_000, 60)
        chunk(folder.root, "s1", "000002", t + 60_000, 10)
        val chunks = Timeline.load(SessionStore(folder.root))
        assertEquals(4, chunks.size)
        assertEquals(listOf(10_000L, 60_000L, 30_000L, 60_000L), chunks.map { it.durationMs })
        val days = Timeline.group(chunks, utc)
        assertEquals(2, days.size)
        assertEquals(listOf(listOf(1), listOf(2)).size, days[0].hours.size)
        assertEquals(2, days[0].hours[1].chunks.size)
        assertTrue(days[0].hours[0].chunks[0].startUtcMs < days[0].hours[1].chunks[0].startUtcMs)
        assertEquals(5L, chunks[0].startElapsedNs)
    }

    @Test fun aChunkWithoutAClockIsPlacedFromItsSessionId() {
        chunk(folder.root, "1767000000000", "000002", null, 5)
        val c = Timeline.load(SessionStore(folder.root)).single()
        assertEquals(1_767_000_000_000L + 2 * Timeline.MAX_CHUNK_MS, c.startUtcMs)
    }

    private fun peak(signal: DoubleArray, rate: Double): Pair<Double, Double> {
        val (re, im) = Fft.rfft(signal)
        var best = 1
        for (k in 1 until re.size) if (re[k] * re[k] + im[k] * im[k] > re[best] * re[best] + im[best] * im[best]) best = k
        val amplitude = 2 * Math.hypot(re[best], im[best]) / signal.size
        return best * rate / signal.size to amplitude
    }

    @Test fun vibrationShiftKeepsAmplitudeAndMovesEveryFrequencyUp() {
        val rate = 500.0
        val v = DoubleArray(5000) { 0.3 * sin(2 * PI * 20 * it / rate) + 0.1 * sin(2 * PI * 47 * it / rate) }
        val shifted = Sonify.shift(v, rate, 250.0)
        assertEquals(40_000, shifted.size)                          // 10 s at 4 kHz
        val (hz, amp) = peak(shifted, Sonify.OUT_RATE.toDouble())
        assertEquals(270.0, hz, 0.2)
        assertEquals(0.3, amp, 0.01)
        val rest = shifted.copyOf().also { for (i in it.indices) it[i] -= 0.3 * sin(2 * PI * 270 * i / 4000.0) }
        assertEquals(297.0, peak(rest, 4000.0).first, 0.2)          // 47 + 250
    }

    @Test fun mixClipsAndPlainAudioIsUntouchedAtZeroGain() {
        val plain = doubleArrayOf(0.5, -0.5, 0.9)
        assertEquals(plain.toList(), Sonify.mix(plain, doubleArrayOf(1.0, 1.0, 1.0), 0.0).toList())
        assertEquals(1.0, Sonify.mix(plain, doubleArrayOf(1.0, 1.0, 1.0), 1.0)[2], 0.0)
    }

    @Test fun motionReadsLeanAndBumpsRelativeToRest() {
        val rate = 100.0
        val n = 6000
        val times = DoubleArray(n) { it / rate }
        // Phone mounted 10 degrees off level, then the car leans a further 5 degrees (roll) after 30 s.
        val tilt = DoubleArray(n) { (if (it < 3000) 10.0 else 15.0) * PI / 180 }
        val ay = DoubleArray(n) { 9.81 * sin(tilt[it]) }
        val az = DoubleArray(n) { 9.81 * Math.cos(tilt[it]) + (if (it == 1500) 3.0 else 0.0) }
        val frames = Motion.frames(times, arrayOf(DoubleArray(n), ay, az), DoubleArray(0), arrayOf(), emptyList(), 60.0)
        assertEquals(1500, frames.size)
        assertTrue("early roll ${frames[100].rollDeg}", abs(frames[100].rollDeg - (-2.5)) < 0.5)   // mean is 12.5
        assertTrue("late roll ${frames[1400].rollDeg}", abs(frames[1400].rollDeg - 2.5) < 0.5)
        assertTrue("bump ${frames[37].bump[2]}", frames.maxOf { abs(it.bump[2]) } > 1.5)
        assertEquals(null, frames[0].headingDeg)
    }

    @Test fun motionFollowsTheLocationFixes() {
        val n = 3000
        val times = DoubleArray(n) { it / 100.0 }
        val level = arrayOf(DoubleArray(n), DoubleArray(n), DoubleArray(n) { 9.81 })
        // Driving east at 10 m/s, bearing 90, wrapping nothing; then bearing crosses north (350 -> 10).
        val fixes = (0..30).map { Motion.Fix(it.toDouble(), 10.0, 20.0 + it * 10 / 111_320.0 / Math.cos(10 * PI / 180), 10.0, 90.0) }
        val f = Motion.frames(times, level, DoubleArray(0), arrayOf(), fixes, 30.0)
        assertEquals(150.0, f[375].east!!, 1.0)                     // 15 s at 10 m/s
        assertEquals(0.0, f[375].north!!, 0.5)
        assertEquals(90.0, f[375].headingDeg!!, 0.01)
        val turn = listOf(Motion.Fix(0.0, 0.0, 0.0, 5.0, 350.0), Motion.Fix(10.0, 0.0, 0.0, 5.0, 10.0))
        val h = Motion.frames(times, level, DoubleArray(0), arrayOf(), turn, 10.0)
        assertEquals(0.0, h[125].headingDeg!!, 0.5)                 // halfway through 350 -> 10 is north, not 180
    }
}
