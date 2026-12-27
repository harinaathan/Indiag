package com.indiag.sensor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChunkQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private fun chunk(path: String, bytes: Int) {
        val dir = File(folder.root, path).apply { mkdirs() }
        File(dir, "audio.wav").writeBytes(ByteArray(bytes))
    }

    @Test fun dropsOldestFinishedChunksFirst() {
        chunk("100/000000", 10)
        chunk("100/000001", 10)
        chunk("200/000000", 10)
        assertEquals(listOf("100/000000", "100/000001"), ChunkQueue.prune(folder.root, 15))
        assertTrue(File(folder.root, "200/000000").exists())
    }

    @Test fun neverDropsTheChunkBeingWritten() {
        chunk("100/000000.part", 100)
        assertEquals(emptyList<String>(), ChunkQueue.prune(folder.root, 1))
    }

    @Test fun keepsEverythingUnderTheLimit() {
        chunk("100/000000", 10)
        assertEquals(emptyList<String>(), ChunkQueue.prune(folder.root, 100))
    }
}
