package com.indiag.sensor

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UploaderTest {
    @get:Rule val folder = TemporaryFolder()

    private class FakeServer(private val corrupt: Boolean = false) : Server {
        val completed = mutableListOf<String>()
        override fun putFile(path: String, file: File, sha256: String) = Unit
        override fun complete(path: String, files: Map<String, String>): Map<String, String> {
            completed += path
            return if (corrupt) files.mapValues { "0" } else files
        }
    }

    private fun chunk(path: String): File {
        val dir = File(folder.root, path).apply { mkdirs() }
        File(dir, "audio.wav").writeBytes(Wav.header(0, 48_000) + ByteArray(10))
        return dir
    }

    @Test fun deletesChunksOnlyAfterTheyAreAcknowledged() {
        chunk("100/000000")
        chunk("100/000001")
        val server = FakeServer()
        assertEquals(2, Uploader.drain(folder.root, server))
        assertEquals(listOf("100/000000", "100/000001"), server.completed)
        assertFalse(File(folder.root, "100").exists())
    }

    @Test fun keepsTheChunkWhenChecksumsDiffer() {
        val dir = chunk("100/000000")
        assertThrows(IOException::class.java) { Uploader.drain(folder.root, FakeServer(corrupt = true)) }
        assertTrue(File(dir, "audio.wav").exists())
    }

    @Test fun doesNotSendTheChunkBeingWritten() {
        chunk("100/000000.part")
        assertEquals(0, Uploader.drain(folder.root, FakeServer()))
    }

    @Test fun recoversAChunkLeftOpenByAKill() {
        chunk("100/000000.part")
        assertEquals(listOf("100/000000"), ChunkQueue.recover(folder.root))
        val audio = File(folder.root, "100/000000/audio.wav").readBytes()
        assertEquals(10, audio[40].toInt())
    }
}
