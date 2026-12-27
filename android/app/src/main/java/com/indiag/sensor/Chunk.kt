package com.indiag.sensor

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One chunk on disk: audio.wav plus one CSV per other stream. Not thread safe. */
class Chunk(sessionDir: File, sequence: Int, private val sampleRate: Int) {
    private val name = "%06d".format(sequence)
    private val part = File(sessionDir, "$name.part").apply { mkdirs() }
    private val audio = RandomAccessFile(File(part, "audio.wav"), "rw").apply { write(Wav.header(0, sampleRate)) }
    private var audioBytes = 0
    private val streams = HashMap<String, java.io.BufferedWriter>()

    fun meta(json: String) = File(part, "meta.json").writeText(json)

    fun audio(buffer: ByteArray, length: Int) {
        audio.write(buffer, 0, length)
        audioBytes += length
    }

    fun row(stream: String, header: String, line: String) {
        val writer = streams.getOrPut(stream) {
            File(part, "$stream.csv").bufferedWriter().apply { appendLine(header) }
        }
        writer.appendLine(line)
    }

    fun close() {
        audio.seek(0)
        audio.write(Wav.header(audioBytes, sampleRate))
        audio.close()
        streams.values.forEach { it.close() }
        part.renameTo(File(part.parentFile, name))
    }
}
