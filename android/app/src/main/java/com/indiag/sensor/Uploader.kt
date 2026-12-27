package com.indiag.sensor

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The server as the uploader sees it. */
interface Server {
    fun putFile(path: String, file: File, sha256: String)

    /** Asks the server to seal a chunk; returns the checksums it has stored, by file name. */
    fun complete(path: String, files: Map<String, String>): Map<String, String>
}

object Uploader {
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Sends finished chunks, oldest first, and deletes each only after the server
     * returns matching checksums. Stops at the first failure. Returns how many were sent.
     */
    fun drain(root: File, server: Server, keepGoing: () -> Boolean = { true }): Int {
        var sent = 0
        for (chunk in ChunkQueue.finished(root)) {
            if (!keepGoing()) break
            val path = "${chunk.parentFile?.name}/${chunk.name}"
            val files = chunk.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }
            val sums = files.associate { it.name to sha256(it) }
            files.forEach { server.putFile("$path/${it.name}", it, sums.getValue(it.name)) }
            if (server.complete(path, sums) != sums) throw IOException("checksum mismatch for $path")
            chunk.deleteRecursively()
            chunk.parentFile?.let { if (it.list().isNullOrEmpty()) it.delete() }
            sent++
        }
        return sent
    }
}
