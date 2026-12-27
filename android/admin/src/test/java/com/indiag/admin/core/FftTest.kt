package com.indiag.admin.core

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class FftTest {
    private fun naive(x: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = x.size
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        for (k in 0 until n) for (j in 0 until n) {
            val angle = -2 * PI * ((j.toLong() * k) % n) / n
            re[k] += x[j] * cos(angle)
            im[k] += x[j] * sin(angle)
        }
        return re to im
    }

    private fun check(n: Int) {
        val random = Random(n.toLong())
        val x = DoubleArray(n) { random.nextDouble() * 2 - 1 }
        val (expectedRe, expectedIm) = naive(x)
        val (re, im) = Fft.forward(x, DoubleArray(n))
        for (k in 0 until n) {
            assertEquals("re[$k] of $n", expectedRe[k], re[k], 1e-8)
            assertEquals("im[$k] of $n", expectedIm[k], im[k], 1e-8)
        }
    }

    @Test fun matchesTheDefinitionForPowersOfTwo() = listOf(1, 2, 4, 16, 256).forEach(::check)

    @Test fun matchesTheDefinitionForMixedSizes() = listOf(3, 5, 6, 12, 30, 100, 360, 800, 1000).forEach(::check)

    @Test fun matchesTheDefinitionForLargePrimeFactors() = listOf(67, 97, 2 * 101, 3 * 127, 211).forEach(::check)

    @Test fun realTransformKeepsTheFirstHalfPlusOne() {
        for (n in listOf(8, 9, 800)) {
            val (re, im) = Fft.rfft(DoubleArray(n) { it.toDouble() })
            assertEquals(n / 2 + 1, re.size)
            assertEquals(n / 2 + 1, im.size)
        }
    }

    @Test fun aSineLandsInItsBin() {
        val n = 1000
        val (re, im) = Fft.rfft(DoubleArray(n) { sin(2 * PI * 50 * it / n) })
        val power = DoubleArray(re.size) { re[it] * re[it] + im[it] * im[it] }
        assertEquals(50, power.indices.maxByOrNull { power[it] })
        assertEquals(n / 2.0, kotlin.math.sqrt(power[50]), 1e-6)
        assertEquals(0.0, abs(power[49]), 1e-12)
    }

    @Test fun handlesTheLargestRecordingBlockInReasonableTime() {
        val n = 192_000 // four seconds of 48 kHz audio
        val started = System.nanoTime()
        Fft.rfft(DoubleArray(n) { sin(2 * PI * 120 * it / 48_000) })
        val seconds = (System.nanoTime() - started) / 1e9
        assert(seconds < 5) { "took $seconds s" }
    }
}
