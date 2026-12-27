package com.indiag.admin.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Discrete Fourier transform of any length, as numpy's does. Lengths made of small primes (the
 * recordings' block sizes are) use a mixed-radix split; a large prime factor falls back to Bluestein.
 */
object Fft {
    private const val NAIVE_UP_TO = 61

    /** The first n/2+1 bins of the transform of a real signal: (real parts, imaginary parts). */
    fun rfft(signal: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val (re, im) = forward(signal, DoubleArray(signal.size))
        val bins = signal.size / 2 + 1
        return re.copyOf(bins) to im.copyOf(bins)
    }

    /** Forward transform, sign convention exp(-2*pi*i*j*k/n). */
    fun forward(re: DoubleArray, im: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = re.size
        require(im.size == n)
        val outRe = DoubleArray(n)
        val outIm = DoubleArray(n)
        if (n > 0) transform(re, im, 0, 1, n, outRe, outIm, 0, Table(n))
        return outRe to outIm
    }

    private class Table(val n: Int) {
        val cos = DoubleArray(n) { cos(2 * PI * it / n) }
        val sin = DoubleArray(n) { sin(2 * PI * it / n) }
    }

    private fun smallestFactor(n: Int): Int {
        if (n % 2 == 0) return 2
        var p = 3
        while (p.toLong() * p <= n) {
            if (n % p == 0) return p
            p += 2
        }
        return n
    }

    private fun transform(
        inRe: DoubleArray, inIm: DoubleArray, offset: Int, stride: Int, n: Int,
        outRe: DoubleArray, outIm: DoubleArray, outOffset: Int, table: Table,
    ) {
        if (n == 1) {
            outRe[outOffset] = inRe[offset]
            outIm[outOffset] = inIm[offset]
            return
        }
        val p = smallestFactor(n)
        val step = table.n / n // W_n^j is W_N^(j * step)
        if (p == n) {
            if (n <= NAIVE_UP_TO) {
                for (k in 0 until n) {
                    var sr = 0.0
                    var si = 0.0
                    for (j in 0 until n) {
                        val t = ((j.toLong() * k) % n).toInt() * step
                        val c = table.cos[t]
                        val s = table.sin[t]
                        val a = inRe[offset + j * stride]
                        val b = inIm[offset + j * stride]
                        sr += a * c + b * s
                        si += b * c - a * s
                    }
                    outRe[outOffset + k] = sr
                    outIm[outOffset + k] = si
                }
            } else {
                val gatheredRe = DoubleArray(n) { inRe[offset + it * stride] }
                val gatheredIm = DoubleArray(n) { inIm[offset + it * stride] }
                val (re, im) = bluestein(gatheredRe, gatheredIm)
                re.copyInto(outRe, outOffset)
                im.copyInto(outIm, outOffset)
            }
            return
        }
        val m = n / p
        for (r in 0 until p) {
            transform(inRe, inIm, offset + r * stride, stride * p, m, outRe, outIm, outOffset + r * m, table)
        }
        val tr = DoubleArray(p)
        val ti = DoubleArray(p)
        val pStep = table.n / p
        for (k in 0 until m) {
            for (r in 0 until p) {
                val at = outOffset + r * m + k
                val t = ((r.toLong() * k) % n).toInt() * step
                val c = table.cos[t]
                val s = table.sin[t]
                tr[r] = outRe[at] * c + outIm[at] * s
                ti[r] = outIm[at] * c - outRe[at] * s
            }
            for (q in 0 until p) {
                var sr = 0.0
                var si = 0.0
                for (r in 0 until p) {
                    val t = ((r * q) % p) * pStep
                    val c = table.cos[t]
                    val s = table.sin[t]
                    sr += tr[r] * c + ti[r] * s
                    si += ti[r] * c - tr[r] * s
                }
                outRe[outOffset + q * m + k] = sr
                outIm[outOffset + q * m + k] = si
            }
        }
    }

    /** A transform of any length as a convolution, done with power-of-two transforms. */
    private fun bluestein(re: DoubleArray, im: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = re.size
        var m = 1
        while (m < 2 * n - 1) m *= 2
        val wr = DoubleArray(n)
        val wi = DoubleArray(n)
        for (k in 0 until n) {
            // k*k mod 2n keeps the angle small, so large n loses no precision.
            val angle = PI * ((k.toLong() * k) % (2L * n)) / n
            wr[k] = cos(angle)
            wi[k] = -sin(angle)
        }
        val aRe = DoubleArray(m)
        val aIm = DoubleArray(m)
        for (k in 0 until n) {
            aRe[k] = re[k] * wr[k] - im[k] * wi[k]
            aIm[k] = re[k] * wi[k] + im[k] * wr[k]
        }
        val bRe = DoubleArray(m)
        val bIm = DoubleArray(m)
        bRe[0] = wr[0]
        bIm[0] = -wi[0]
        for (k in 1 until n) {
            bRe[k] = wr[k]; bIm[k] = -wi[k]
            bRe[m - k] = wr[k]; bIm[m - k] = -wi[k]
        }
        val (fa, fb) = forward(aRe, aIm) to forward(bRe, bIm)
        val prodRe = DoubleArray(m)
        val prodIm = DoubleArray(m)
        for (k in 0 until m) {
            prodRe[k] = fa.first[k] * fb.first[k] - fa.second[k] * fb.second[k]
            prodIm[k] = fa.first[k] * fb.second[k] + fa.second[k] * fb.first[k]
        }
        // The inverse transform is the forward one of the conjugate, scaled.
        val (cr, ci) = forward(prodRe, DoubleArray(m) { -prodIm[it] })
        val outRe = DoubleArray(n)
        val outIm = DoubleArray(n)
        for (k in 0 until n) {
            val rr = cr[k] / m
            val ri = -ci[k] / m
            outRe[k] = rr * wr[k] - ri * wi[k]
            outIm[k] = rr * wi[k] + ri * wr[k]
        }
        return outRe to outIm
    }
}
