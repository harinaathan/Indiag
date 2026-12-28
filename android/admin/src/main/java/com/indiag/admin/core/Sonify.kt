package com.indiag.admin.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Makes vibration audible while keeping it in step with the sound. Every component is moved up by
 * the same number of hertz, so a 20 Hz shake with a 250 Hz shift is a 270 Hz tone and timing, gaps
 * and the spacing between harmonics are unchanged. (Playing the signal faster instead would
 * change the timing against the audio and the map.)
 */
object Sonify {
    const val OUT_RATE = 4000

    /**
     * [signal] sampled at [rate] Hz becomes [OUT_RATE] Hz audio whose every frequency is [shiftHz] higher.
     * The mean is dropped; amplitude is kept.
     */
    fun shift(signal: DoubleArray, rate: Double, shiftHz: Double): DoubleArray {
        val n = signal.size
        if (n < 16) return DoubleArray(0)
        val out = (n * OUT_RATE / rate).roundToInt()
        val (re, im) = Fft.forward(signal, DoubleArray(n))
        // Keep the positive frequencies only, move them up by whole bins, and transform back at the
        // higher rate: the real part of the result is the single-sideband shifted signal.
        val bins = (shiftHz * n / rate).roundToInt()
        val yRe = DoubleArray(out)
        val yIm = DoubleArray(out)
        for (k in 1 until (n + 1) / 2) {
            val to = k + bins
            if (to < out / 2) {
                // Conjugate in, conjugate out: an inverse transform from the forward one.
                yRe[to] = 2 * re[k]
                yIm[to] = -2 * im[k]
            }
        }
        val (zRe, _) = Fft.forward(yRe, yIm)
        val gain = 1.0 / n
        return DoubleArray(out) { zRe[it] * gain }
    }

    /** Linear resample of 4 kHz audio up to [rate], with a short fade at both ends against clicks. */
    fun toRate(audio: DoubleArray, rate: Int, fade: Double = 0.01): DoubleArray {
        if (audio.isEmpty()) return audio
        val ratio = OUT_RATE.toDouble() / rate
        val out = DoubleArray((audio.size / ratio).toInt())
        val edge = (fade * rate).toInt().coerceAtLeast(1)
        for (i in out.indices) {
            val x = i * ratio
            val a = x.toInt()
            val b = min(a + 1, audio.size - 1)
            var v = audio[a] + (audio[b] - audio[a]) * (x - a)
            val d = min(i, out.size - 1 - i)
            if (d < edge) v *= 0.5 - 0.5 * cos(PI * d / edge)
            out[i] = v
        }
        return out
    }

    /** [plain] with [vibration] mixed in at [gain], both at the same rate; clipped to the valid range. */
    fun mix(plain: DoubleArray, vibration: DoubleArray, gain: Double): DoubleArray =
        DoubleArray(plain.size) {
            (plain[it] + (if (it < vibration.size) vibration[it] * gain else 0.0)).coerceIn(-1.0, 1.0)
        }
}
