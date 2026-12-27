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

    private const val SEALED = ".sealed-"

    /**
     * What to upload for each file of a chunk. With a sealer these are encrypted copies, made once
     * and reused on a retry: the server refuses a different file under the same name, and a fresh
     * encryption would differ even though the recording is the same. They are kept per key: if the
     * phone is paired with another key, copies sealed for the old one are discarded and made again.
     */
    private fun toSend(chunk: File, sealer: Sealer?): List<Pair<String, File>> {
        val files = chunk.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }
        if (sealer == null) return files.map { it.name to it }
        val name = SEALED + sealer.id
        chunk.listFiles { f -> f.isDirectory && f.name.startsWith(SEALED) && f.name != name }
            ?.forEach { it.deleteRecursively() }
        val dir = File(chunk, name).apply { mkdirs() }
        return files.map { plain ->
            val sealed = File(dir, plain.name)
            if (!sealed.exists()) {
                val partial = File(dir, "${plain.name}.tmp")
                sealer.seal(plain, partial)
                if (!partial.renameTo(sealed)) throw IOException("could not store sealed ${plain.name}")
            }
            plain.name to sealed
        }
    }

    /**
     * Sends finished chunks, oldest first, and deletes each only after the server
     * returns matching checksums. Stops at the first failure. Returns how many were sent.
     */
    fun drain(root: File, server: Server, sealer: Sealer? = null, keepGoing: () -> Boolean = { true }): Int {
        var sent = 0
        for (chunk in ChunkQueue.finished(root)) {
            if (!keepGoing()) break
            val path = "${chunk.parentFile?.name}/${chunk.name}"
            val files = toSend(chunk, sealer)
            val sums = files.associate { (name, file) -> name to sha256(file) }
            files.forEach { (name, file) -> server.putFile("$path/$name", file, sums.getValue(name)) }
            if (server.complete(path, sums) != sums) throw IOException("checksum mismatch for $path")
            chunk.deleteRecursively()
            chunk.parentFile?.let { if (it.list().isNullOrEmpty()) it.delete() }
            sent++
        }
        return sent
    }
}
