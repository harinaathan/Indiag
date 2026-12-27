package com.indiag.sensor

import java.io.File

/** Chunks are directories under root/<session>/<sequence>; unfinished ones end in ".part". */
object ChunkQueue {
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    fun size(dir: File): Long = dir.walk().filter { it.isFile }.sumOf { it.length() }

    /** Finished chunks, oldest first. */
    fun finished(root: File): List<File> = chunks(root).filter { !it.name.endsWith(".part") }

    private fun chunks(root: File): List<File> = root.listFiles().orEmpty()
        .sortedBy { it.name }
        .flatMap { it.listFiles().orEmpty().sortedBy { chunk -> chunk.name } }
        .filter { it.isDirectory }

    /**
     * Finishes chunks left open by a killed process, so they are uploaded and counted.
     * Call only while nothing is being written. Returns the recovered chunks.
     */
    fun recover(root: File): List<String> = chunks(root).filter { it.name.endsWith(".part") }.mapNotNull {
        val audio = File(it, "audio.wav")
        if (audio.length() >= Wav.HEADER_BYTES) Wav.finish(audio) else audio.delete()
        val target = File(it.parentFile, it.name.removeSuffix(".part"))
        if (it.renameTo(target)) "${target.parentFile?.name}/${target.name}" else null
    }

    /** Deletes the oldest finished chunks until the queue fits. Returns what was dropped. */
    fun prune(root: File, limit: Long = MAX_BYTES): List<String> {
        val cap = limit.coerceAtMost(MAX_BYTES)
        val chunks = finished(root)
        var total = size(root)
        val dropped = mutableListOf<String>()
        for (chunk in chunks) {
            if (total <= cap) break
            val bytes = size(chunk)
            if (chunk.deleteRecursively()) {
                total -= bytes
                dropped += "${chunk.parentFile?.name}/${chunk.name}"
            }
        }
        return dropped
    }
}
