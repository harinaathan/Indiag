package com.indiag.admin.core

import java.io.File
import java.io.RandomAccessFile

/** A long signal read in pieces, so an hour of audio never has to sit in memory. */
interface Samples {
    val length: Int

    /** [count] samples from [start]; the range must lie inside the signal. */
    fun read(start: Int, count: Int): DoubleArray
}

class ArraySamples(private val data: DoubleArray) : Samples {
    override val length get() = data.size
    override fun read(start: Int, count: Int) = data.copyOfRange(start, start + count)
}

/** 16-bit mono PCM from one or more WAV files, joined end to end. */
class WavSamples private constructor(
    private val parts: List<Part>,
    val sampleRate: Int,
) : Samples {
    private class Part(val file: File, val offset: Long, val count: Int)

    override val length = parts.sumOf { it.count }

    override fun read(start: Int, count: Int): DoubleArray {
        require(start >= 0 && start + count <= length) { "outside the signal" }
        val out = DoubleArray(count)
        var done = 0
        var before = 0
        for (part in parts) {
            val from = start + done - before
            if (done < count && from in 0 until part.count) {
                val take = minOf(count - done, part.count - from)
                val bytes = ByteArray(take * 2)
                RandomAccessFile(part.file, "r").use {
                    it.seek(part.offset + from * 2L)
                    it.readFully(bytes)
                }
                for (i in 0 until take) {
                    out[done + i] = ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768.0
                }
                done += take
            }
            before += part.count
        }
        return out
    }

    companion object {
        /** The samples of each file, or none for a file that is not a readable WAV. The rate is the last file's. */
        fun open(files: List<File>): WavSamples {
            var rate = 48_000
            val parts = ArrayList<Part>()
            for (file in files) {
                val found = locate(file) ?: continue
                rate = found.second
                parts += found.first
            }
            return WavSamples(parts, rate)
        }

        private fun locate(file: File): Pair<Part, Int>? = RandomAccessFile(file, "r").use { raf ->
            fun int(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
                ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
            val head = ByteArray(12)
            if (raf.length() < 44 || raf.read(head) != 12 || String(head, 0, 4) != "RIFF") return null
            var rate = 48_000
            var at = 12L
            val chunk = ByteArray(8)
            while (at + 8 <= raf.length()) {
                raf.seek(at)
                raf.readFully(chunk)
                val name = String(chunk, 0, 4)
                val length = int(chunk, 4).toLong() and 0xFFFFFFFFL
                if (name == "fmt ") {
                    val fmt = ByteArray(8)
                    raf.readFully(fmt)
                    rate = int(fmt, 4)
                }
                if (name == "data") {
                    // A header never closed by a killed app can claim more than the file holds.
                    val available = minOf(length, raf.length() - at - 8)
                    return@use Part(file, at + 8, (available / 2).toInt()) to rate
                }
                at += 8 + length + (length and 1)
            }
            null
        }
    }
}
