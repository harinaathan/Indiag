package com.indiag.sensor

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UploaderTest {
    @get:Rule val folder = TemporaryFolder()

    private class FakeServer(private val corrupt: Boolean = false) : Server {
        val completed = mutableListOf<String>()
        /** What was sent: path to the checksum and the bytes. */
        val sent = mutableMapOf<String, Pair<String, ByteArray>>()
        var failCompletes = 0
        override fun putFile(path: String, file: File, sha256: String) {
            val bytes = file.readBytes()
            val before = sent[path]
            // The real server refuses a different file under the same name.
            if (before != null && before.first != sha256) throw IOException("409 for $path")
            sent[path] = sha256 to bytes
        }
        override fun complete(path: String, files: Map<String, String>): Map<String, String> {
            if (failCompletes > 0) { failCompletes--; throw IOException("offline") }
            completed += path
            return if (corrupt) files.mapValues { "0" } else files
        }
    }

    private val key = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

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

    @Test fun sendsOnlyEncryptedBytesWhenSealing() {
        val dir = chunk("100/000000")
        val plain = File(dir, "audio.wav").readBytes()
        val server = FakeServer()
        assertEquals(1, Uploader.drain(folder.root, server, RsaSealer(key.public)))
        val (sum, bytes) = server.sent.getValue("100/000000/audio.wav")
        assertFalse(bytes.contentEquals(plain))
        assertEquals(Uploader.sha256(folder.newFile().apply { writeBytes(bytes) }), sum)
        assertEquals("IND1", String(bytes, 0, 4))
        assertFalse(File(folder.root, "100").exists())
    }

    @Test fun aRetryUploadsTheSameEncryptedBytes() {
        chunk("100/000000")
        val server = FakeServer().apply { failCompletes = 1 }
        val sealer = RsaSealer(key.public)
        assertThrows(IOException::class.java) { Uploader.drain(folder.root, server, sealer) }
        val first = server.sent.getValue("100/000000/audio.wav")
        // Without reuse the second attempt would encrypt afresh and the server would answer 409.
        assertEquals(1, Uploader.drain(folder.root, server, sealer))
        assertEquals(first.first, server.sent.getValue("100/000000/audio.wav").first)
    }

    @Test fun sealedCopiesAreNotUploadedAsRecordings() {
        val dir = chunk("100/000000")
        File(dir, ".sealed-abc").mkdirs()
        File(dir, ".sealed-abc/audio.wav").writeBytes(ByteArray(3))
        val server = FakeServer()
        Uploader.drain(folder.root, server, RsaSealer(key.public))
        assertEquals(setOf("100/000000/audio.wav"), server.sent.keys)
    }

    @Test fun aNewKeyMeansTheChunkIsSealedAgainForIt() {
        val dir = chunk("100/000000")
        val plain = File(dir, "audio.wav").readBytes()
        val server = FakeServer().apply { failCompletes = 1 }
        val old = RsaSealer(key.public)
        assertThrows(IOException::class.java) { Uploader.drain(folder.root, server, old) }
        val sealedForOld = server.sent.getValue("100/000000/audio.wav").second

        // Paired again with another administrator key before the retry.
        val other = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val fresh = FakeServer()
        assertEquals(1, Uploader.drain(folder.root, fresh, RsaSealer(other.public)))
        val sealedForNew = fresh.sent.getValue("100/000000/audio.wav").second
        assertFalse(sealedForNew.contentEquals(sealedForOld))
        assertFalse(sealedForNew.contentEquals(plain))
        assertNotEquals(old.id, RsaSealer(other.public).id)
    }
}
