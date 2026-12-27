package com.indiag.admin.core

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CollectorTest {
    @get:Rule val folder = TemporaryFolder()

    private val pair = newKeys()
    private val relay = FakeRelay()
    private val store by lazy { SessionStore(folder.newFolder("store")) }
    private val id = ChunkId("phone1", "1700000000", "000000")
    private val other = ChunkId("phone1", "1700000000", "000001")

    private fun collector() = Collector(relay, store, unwrapWith(pair))

    private fun upload(chunk: ChunkId, vararg files: Pair<String, String>) =
        files.forEach { (name, text) -> relay.add(chunk, name, seal(text.toByteArray(), pair.public)) }

    @Test fun collectsDecryptsStoresAndThenDeletesFromTheRelay() {
        upload(id, "audio.wav" to "RIFFaudio", "accel.csv" to "elapsed_ns,x,y,z\n")
        val outcome = collector().run()
        assertEquals(1, outcome.collected)
        assertTrue(outcome.problems.isEmpty())
        assertEquals(setOf("phone1" to "1700000000"), outcome.changed)
        assertEquals("RIFFaudio", File(store.chunkDir(id), "audio.wav").readText())
        assertEquals("elapsed_ns,x,y,z\n", File(store.chunkDir(id), "accel.csv").readText())
        assertEquals(listOf(id), relay.deleted)
        assertTrue(relay.files.isEmpty())
    }

    @Test fun followsEveryPageOfTheListing() {
        val paged = FakeRelay(pageSize = 2)
        for (i in 0 until 5) paged.add(ChunkId("phone1", "1", "%06d".format(i)), "audio.wav", seal(byteArrayOf(i.toByte()), pair.public))
        val outcome = Collector(paged, store, unwrapWith(pair)).run()
        assertEquals(5, outcome.collected)
        assertTrue(paged.files.isEmpty())
    }

    @Test fun nothingPendingIsFine() = assertEquals(0, collector().run().collected)

    @Test fun aFileThatDoesNotMatchTheListingIsKeptOnTheRelayAndNotStored() {
        upload(id, "audio.wav" to "x")
        relay.claimed[id to "audio.wav"] = "0".repeat(64)
        val outcome = collector().run()
        assertEquals(0, outcome.collected)
        assertEquals(1, outcome.problems.size)
        assertTrue(relay.files.containsKey(id))
        assertNull(store.hashes(id))
        assertFalse(store.chunkDir(id).exists())
    }

    @Test fun aListingThatDisagreesWithTheBytesIsRefused() {
        upload(id, "audio.wav" to "x")
        relay.listing = { PendingChunk(it.id, it.files.mapValues { "f".repeat(64) }) }
        assertEquals(1, collector().run().problems.size)
        assertTrue(relay.files.containsKey(id))
    }

    @Test fun aChunkThatCannotBeDecryptedDoesNotStopTheOthers() {
        upload(id, "audio.wav" to "good")
        relay.add(other, "audio.wav", "not encrypted at all, sha matches though".toByteArray())
        val third = ChunkId("phone1", "1700000000", "000002")
        upload(third, "audio.wav" to "also good")
        val outcome = collector().run()
        assertEquals(2, outcome.collected)
        assertEquals(1, outcome.problems.size)
        assertTrue(outcome.problems.single().startsWith(other.toString()))
        assertEquals(setOf(other), relay.files.keys)
        assertFalse(store.chunkDir(other).exists())
    }

    @Test fun aChunkSealedForAnotherKeyIsLeftAlone() {
        relay.add(id, "audio.wav", seal("secret".toByteArray(), newKeys().public))
        assertEquals(1, collector().run().problems.size)
        assertTrue(relay.files.containsKey(id))
    }

    @Test fun losingTheConnectionStopsTheRunAndStoresNothingPartial() {
        upload(id, "audio.wav" to "a", "accel.csv" to "b")
        relay.offlineOnDownload = true
        assertThrows(IOException::class.java) { collector().run() }
        assertFalse(store.chunkDir(id).exists())
        assertTrue(File(store.root, ".incoming").list().isNullOrEmpty())
        assertTrue(relay.files.containsKey(id))
        relay.offlineOnDownload = false
        assertEquals(1, collector().run().collected)
    }

    @Test fun ifDeletingFailsTheNextRunFinishesWithoutCollectingAgain() {
        upload(id, "audio.wav" to "a")
        relay.offlineOnDelete = true
        assertThrows(IOException::class.java) { collector().run() }
        assertNotNull(store.hashes(id)) // stored before the delete was attempted
        relay.offlineOnDelete = false
        val outcome = collector().run()
        assertEquals(0, outcome.collected)
        assertEquals(1, outcome.alreadyHeld)
        assertTrue(relay.files.isEmpty())
    }

    @Test fun aChunkSentAgainWithDifferentContentIsNotOverwritten() {
        upload(id, "audio.wav" to "first")
        collector().run()
        upload(id, "audio.wav" to "second")
        val outcome = collector().run()
        assertEquals(1, outcome.problems.size)
        assertEquals("first", File(store.chunkDir(id), "audio.wav").readText())
        assertTrue(relay.files.containsKey(id))
    }

    @Test fun namesFromTheRelayAreNeverUsedAsPaths() {
        val evil = ChunkId("..", "1", "000000")
        relay.add(evil, "audio.wav", seal(byteArrayOf(1), pair.public))
        val badName = ChunkId("phone1", "1", "000001")
        relay.add(badName, "../../escape.csv", seal(byteArrayOf(1), pair.public))
        val outcome = collector().run()
        assertEquals(2, outcome.problems.size)
        assertEquals(0, outcome.collected)
        assertEquals(emptyList<SessionStore.Session>(), store.sessions())
        assertFalse(File(store.root.parentFile, "escape.csv").exists())
    }

    @Test fun aFileTheRelayNoLongerHoldsIsReported() {
        upload(id, "audio.wav" to "a")
        relay.listing = { PendingChunk(it.id, it.files + ("gps.csv" to "a".repeat(64))) }
        assertEquals(1, collector().run().problems.size)
        assertNull(store.hashes(id))
    }

    @Test fun collectedSessionsCanBeAnalysedAndRemoved() {
        upload(id, "accel.csv" to "elapsed_ns,x,y,z\n")
        upload(other, "accel.csv" to "elapsed_ns,x,y,z\n")
        collector().run()
        val sessions = store.sessions()
        assertEquals(1, sessions.size)
        assertEquals(listOf("000000", "000001"), sessions.single().dir.listFiles()!!.map { it.name }.sorted())
        assertEquals(0.0, Analysis.analyse(Analysis.load(sessions.single().dir)).accelRate, 0.0)
        assertTrue(store.bytes(sessions.single()) > 0)
        store.delete(sessions.single())
        assertTrue(store.sessions().isEmpty())
    }

    @Test fun storedFilesMatchWhatWasUploaded() {
        val data = ByteArray(5000).also(java.util.Random(3)::nextBytes)
        relay.add(id, "audio.wav", seal(data, pair.public))
        collector().run()
        assertArrayEquals(data, File(store.chunkDir(id), "audio.wav").readBytes())
    }
}
