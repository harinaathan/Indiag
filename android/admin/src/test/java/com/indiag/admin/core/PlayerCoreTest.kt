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

    /** A phone mounted off level: [up] is where gravity points in the phone's axes. */
    private fun rotate(vehicle: DoubleArray, up: DoubleArray, forward: DoubleArray): DoubleArray {
        val right = Orientation.cross(forward, up)
        return DoubleArray(3) { forward[it] * vehicle[0] + right[it] * vehicle[1] + up[it] * vehicle[2] }
    }

    private val tiltedUp = Orientation.unit(doubleArrayOf(0.2, 0.9, 0.4))
    private val tiltedForward = Orientation.unit(doubleArrayOf(0.0, 0.4, -0.9).let {
        val d = Orientation.dot(it, tiltedUp); doubleArrayOf(it[0] - d * tiltedUp[0], it[1] - d * tiltedUp[1], it[2] - d * tiltedUp[2]) })

    @Test fun theCommonestOrientationIsTheFlatNormal() {
        val random = java.util.Random(1)
        val blocks = (0 until 3000).map { i ->
            // 70 % of the time at the usual mount; the rest leaning up to 12 degrees, and some spikes.
            val lean = if (i % 10 < 7) 0.0 else Math.toRadians(random.nextDouble() * 12)
            val v = doubleArrayOf(0.0, Math.sin(lean) * Orientation.G, Math.cos(lean) * Orientation.G)
            val p = rotate(v, tiltedUp, tiltedForward)
            Orientation.Block(i * 0.2, p[0], p[1], p[2])
        } + Orientation.Block(1.0, 50.0, 0.0, 0.0)
        val up = Orientation.up(blocks)!!
        assertTrue("off by ${Orientation.angle(up, tiltedUp)}", Orientation.angle(up, tiltedUp) < 1.0)
    }

    @Test fun forwardIsFoundFromSpeedingUpAndBraking() {
        val blocks = ArrayList<Orientation.Block>()
        val fixes = ArrayList<Pair<Double, Double>>()
        var speed = 10.0
        for (i in 0 until 4000) {
            val t = i * 0.2
            // Mostly cruising; a burst of speeding up and braking, and of cornering, now and then.
            val a = if ((i / 150) % 4 == 0) 2.0 * Math.sin(t * 0.8) else 0.0
            speed += a * 0.2
            val side = if ((i / 90) % 5 == 0) 1.5 * Math.sin(t * 1.9) else 0.0
            val p = rotate(doubleArrayOf(a, side, Orientation.G), tiltedUp, tiltedForward)
            blocks += Orientation.Block(t, p[0], p[1], p[2])
            if (i % 5 == 0) fixes += t to speed
        }
        val ref = Orientation.estimate(blocks, fixes)!!
        assertTrue(ref.forwardFromGps)
        assertTrue("forward off by ${Orientation.angle(ref.forward, tiltedForward)}", Orientation.angle(ref.forward, tiltedForward) < 5.0)
        // With no GPS the guess is still horizontal, and says it is a guess.
        val guess = Orientation.estimate(blocks, emptyList())!!
        assertTrue(!guess.forwardFromGps && abs(Orientation.dot(guess.forward, guess.up)) < 1e-9)
    }

    @Test fun theReferenceFollowsARemountedPhoneWithinAboutAMinute() {
        val upB = Orientation.unit(doubleArrayOf(-0.5, 0.2, 0.84))
        val fB = Orientation.unit(doubleArrayOf(0.1, 1.0, 0.0).let { val d = Orientation.dot(it, upB); doubleArrayOf(it[0] - d * upB[0], it[1] - d * upB[1], it[2] - d * upB[2]) })
        // 3 minutes: mount A for 90 s, then the phone is moved to mount B.
        val blocks = (0 until 900).map { i ->
            val p = if (i < 450) rotate(doubleArrayOf(0.0, 0.0, Orientation.G), tiltedUp, tiltedForward)
            else rotate(doubleArrayOf(0.0, 0.0, Orientation.G), upB, fB)
            Orientation.Block(i * 0.2, p[0], p[1], p[2])
        }
        val track = Orientation.rolling(blocks, emptyList(), 0.0, 179.8)!!
        assertTrue(Orientation.angle(track.at(20.0).up, tiltedUp) < 1.0)
        assertTrue(Orientation.angle(track.at(160.0).up, upB) < 1.0)
        // Around the move (a window half in each mount) it is one or the other, never something in between.
        val mid = track.at(90.0)
        assertTrue(Orientation.angle(mid.up, tiltedUp) < 1.0 || Orientation.angle(mid.up, upB) < 1.0)
        // Lean read against the right reference on each side: both read level.
        val times = DoubleArray(18000) { it / 100.0 }
        val rows = Array(3) { DoubleArray(18000) }
        for (i in times.indices) {
            val p = if (i < 9000) rotate(doubleArrayOf(0.0, 0.0, Orientation.G), tiltedUp, tiltedForward) else rotate(doubleArrayOf(0.0, 0.0, Orientation.G), upB, fB)
            for (k in 0..2) rows[k][i] = p[k]
        }
        val frames = Motion.frames(times, rows, DoubleArray(0), arrayOf(), emptyList(), 180.0, references = track)
        assertEquals(0.0, frames[25 * 20].rollDeg, 0.5); assertEquals(0.0, frames[25 * 20].pitchDeg, 0.5)
        assertEquals(0.0, frames[25 * 160].rollDeg, 0.5); assertEquals(0.0, frames[25 * 160].pitchDeg, 0.5)
    }

    @Test fun aPhoneBeingHandledReadsAsUnsettled() {
        val random = java.util.Random(7)
        val blocks = (0 until 300).map { i ->
            val v = Orientation.unit(doubleArrayOf(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()))
            Orientation.Block(i * 0.2, v[0] * Orientation.G, v[1] * Orientation.G, v[2] * Orientation.G)
        }
        assertTrue(Orientation.rolling(blocks, emptyList(), 30.0, 30.0)!!.at(30.0).share < 0.3)
    }

    @Test fun motionReadsLeanInTheCarsAxesWhateverTheMount() {
        val rate = 100.0
        val n = 9000
        val times = DoubleArray(n) { it / rate }
        val ref = Orientation.Reference(tiltedUp, tiltedForward, true, 1)
        // Mostly level for the car; from 60 s on it leans 5 degrees right-side-down, then 4 degrees nose-up.
        val rows = Array(3) { DoubleArray(n) }
        for (i in 0 until n) {
            val roll = Math.toRadians(if (i in 6000 until 7500) 5.0 else 0.0)
            val pitch = Math.toRadians(if (i >= 7500) 4.0 else 0.0)
            // Up in the car's axes when rolled right-down by `roll` and nosed up by `pitch`.
            val v = doubleArrayOf(Math.sin(pitch), -Math.sin(roll) * Math.cos(pitch), Math.cos(roll) * Math.cos(pitch))
            val p = rotate(doubleArrayOf(v[0] * Orientation.G, v[1] * Orientation.G, v[2] * Orientation.G + (if (i == 2000) 3.0 else 0.0)), tiltedUp, tiltedForward)
            for (k in 0..2) rows[k][i] = p[k]
        }
        val frames = Motion.frames(times, rows, DoubleArray(0), arrayOf(), emptyList(), 90.0, references = Orientation.Track(doubleArrayOf(0.0), listOf(ref)))
        assertEquals(2250, frames.size)
        assertEquals(0.0, frames[100].rollDeg, 0.2)
        assertEquals(0.0, frames[100].pitchDeg, 0.2)
        assertEquals(5.0, frames[1650].rollDeg, 0.3)                // 66 s
        assertEquals(4.0, frames[2200].pitchDeg, 0.3)
        assertTrue("bump ${frames.maxOf { it.bump[2] }}", frames.maxOf { it.bump[2] } > 1.5)   // up in the car's axes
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
