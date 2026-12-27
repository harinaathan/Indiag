package com.indiag.sensor

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit mono PCM WAV headers. */
object Wav {
    const val HEADER_BYTES = 44

    fun header(dataBytes: Int, sampleRate: Int): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
            put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(dataBytes)
        }.array()

    /** Writes the true length into a header whose writer never closed it. */
    fun finish(file: File) = RandomAccessFile(file, "rw").use {
        it.seek(24)
        val sampleRate = Integer.reverseBytes(it.readInt())
        it.seek(0)
        it.write(header((it.length() - HEADER_BYTES).toInt(), sampleRate))
    }
}
