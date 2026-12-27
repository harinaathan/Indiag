package com.indiag.admin.core

import java.io.File
import kotlin.math.abs
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The Kotlin analysis must reproduce what analysis/analyse.py makes of the same recorded session. */
class AnalysisTest {
    @get:Rule val folder = TemporaryFolder()

    private val root = File(javaClass.getResource("/analysis/expected.json")!!.toURI()).parentFile
    private val expected = JSONObject(File(root, "expected.json").readText())
    private val session by lazy { Analysis.load(materialise()) }

    /** .wav files are kept out of the repository, so the audio is stored raw and the WAV files are made here. */
    private fun materialise(): File {
        val target = File(folder.root, "session")
        File(root, "session").copyRecursively(target)
        for (raw in target.walk().filter { it.name.startsWith("audio-") && it.extension == "raw" }.toList()) {
            val rate = raw.nameWithoutExtension.removePrefix("audio-").toInt()
            val pcm = raw.readBytes()
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
                put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(pcm.size)
            }.array()
            File(raw.parentFile, "audio.wav").writeBytes(header + pcm)
            raw.delete()
        }
        return target
    }

    private fun near(label: String, want: Double, got: Double) =
        assertTrue("$label: want $want, got $got", abs(want - got) <= 1e-6 * max(1.0, abs(want)))

    private fun peaks(label: String, want: JSONArray, got: List<Analysis.Peak>) {
        assertEquals("$label count", want.length(), got.size)
        for (i in got.indices) {
            val row = want.getJSONArray(i)
            near("$label[$i] Hz", row.getDouble(0), got[i].freq)
            near("$label[$i] level", row.getDouble(1), got[i].amplitude)
            near("$label[$i] ratio", row.getDouble(2), got[i].ratio)
        }
    }

    private fun compare(want: JSONObject, got: Analysis.Result) {
        near("rate", want.getDouble("accel_rate"), got.accelRate)
        near("resolution", want.getDouble("resolution"), got.resolution)
        near("idle seconds", want.getDouble("idle_seconds"), got.idleSeconds)
        near("start", want.getDouble("start"), got.start)
        assertEquals(want.getBoolean("location_known"), got.locationKnown)
        assertEquals(want.getBoolean("rpm_estimated"), got.rpmEstimated)
        if (want.isNull("rpm")) assertNull(got.rpm) else near("rpm", want.getDouble("rpm"), got.rpm!!)

        val gaps = want.getJSONArray("gaps")
        assertEquals(gaps.length(), got.gaps.size)
        for (i in got.gaps.indices) {
            near("gap at", gaps.getJSONArray(i).getDouble(0), got.gaps[i].at)
            near("gap length", gaps.getJSONArray(i).getDouble(1), got.gaps[i].length)
        }
        for (axis in "xyz") peaks("vibration $axis", want.getJSONObject("vibration").getJSONArray(axis.toString()), got.vibration.getValue(axis))
        peaks("audio", want.getJSONArray("audio"), got.audio)

        val jolts = want.getJSONArray("jolts")
        assertEquals("jolt count", jolts.length(), got.jolts.size)
        for (i in got.jolts.indices) {
            near("jolt time", jolts.getJSONArray(i).getDouble(0), got.jolts[i].time)
            near("jolt size", jolts.getJSONArray(i).getDouble(1), got.jolts[i].strength)
            assertEquals(jolts.getJSONArray(i).getString(2), got.jolts[i].axis.toString())
        }
    }

    @Test fun matchesPythonWhenTheIdleSpeedIsEstimated() =
        compare(expected.getJSONObject("estimated"), Analysis.analyse(session, cylinders = 4))

    @Test fun matchesPythonWhenTheIdleSpeedIsGiven() =
        compare(expected.getJSONObject("given"), Analysis.analyse(session, cylinders = 4, rpm = 750.0))

    @Test fun findsWhatWasPutIntoTheSyntheticSession() {
        val result = Analysis.analyse(session, cylinders = 4)
        assertEquals(25.0, result.vibration.getValue('x').first().freq, 0.1)
        assertEquals(750.0, result.rpm!!, 2.0)
        assertEquals(1, result.gaps.size)
        assertEquals(listOf(100.0, 200.0), result.audio.map { Math.round(it.freq / 10) * 10.0 }.sorted())
        // Two of the four jolts happen while the car is moving, so only two are reported.
        assertEquals(2, result.jolts.size)
    }

    @Test fun engineOrdersMatchPythonIncludingOverwrittenEntries() {
        val cases = expected.getJSONArray("candidates")
        assertTrue(cases.length() > 10)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val got = Analysis.candidates(case.getDouble("freq"), case.getDouble("rpm"), case.getInt("cylinders"), case.getDouble("resolution"))
            val want = case.getJSONArray("found")
            val label = "case $i ${case.getInt("cylinders")} cylinders ${case.getDouble("freq")} Hz"
            assertEquals(label, want.length(), got.size)
            for (j in got.indices) {
                near(label, want.getJSONArray(j).getDouble(0), got[j].first)
                assertEquals(label, want.getJSONArray(j).getString(1), got[j].second)
            }
        }
    }

    @Test fun reportNamesTheMatchedOrderAndIsMarkedAsEstimated() {
        val text = Analysis.report(Analysis.analyse(session, cylinders = 4))
        assertTrue(text.contains("estimated from the vibration itself"))
        assertTrue(text.contains("firing frequency") || text.contains("twice crankshaft speed"))
        assertTrue(text.contains("## Jolts while stationary: 2"))
    }

    @Test fun anEmptySessionGivesAnEmptyResult() {
        val folder = File.createTempFile("indiag", "").apply { delete(); mkdirs() }
        try {
            val result = Analysis.analyse(Analysis.load(folder), cylinders = 4)
            assertEquals(0.0, result.accelRate, 0.0)
            assertTrue(result.jolts.isEmpty() && result.audio.isEmpty())
            assertNull(result.rpm)
            assertTrue(Analysis.report(result).contains("# Indiag session report"))
        } finally {
            folder.deleteRecursively()
        }
    }
}
