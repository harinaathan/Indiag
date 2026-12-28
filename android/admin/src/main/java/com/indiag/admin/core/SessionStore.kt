package com.indiag.admin.core

import java.io.File
import java.util.UUID
import org.json.JSONObject

/** Collected recordings on this phone: root/<device>/<session>/<chunk>/<files>. */
class SessionStore(val root: File) {
    data class Session(val device: String, val session: String, val dir: File)

    private val incoming = File(root, ".incoming")

    fun chunkDir(id: ChunkId) = File(root, "${id.device}/${id.session}/${id.chunk}")

    /** The relay's hashes for a chunk already stored, or null. */
    fun hashes(id: ChunkId): Map<String, String>? {
        val file = File(chunkDir(id), HASHES)
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        return json.keys().asSequence().associateWith { json.getString(it) }
    }

    /** Stores a whole chunk or nothing: files are written aside and moved into place in one step. */
    fun commit(id: ChunkId, files: Map<String, ByteArray>, hashes: Map<String, String>) {
        val target = chunkDir(id)
        val staging = File(incoming, UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            files.forEach { (name, bytes) -> File(staging, name).writeBytes(bytes) }
            File(staging, HASHES).writeText(JSONObject(hashes).toString())
            target.parentFile!!.mkdirs()
            if (!staging.renameTo(target)) throw java.io.IOException("could not store $id")
        } finally {
            staging.deleteRecursively()
        }
    }

    /** One line per collected chunk: when the relay sealed it and when it was stored here (epoch ms). */
    fun recordLatency(id: ChunkId, sealedAt: Long?, storedAt: Long) {
        runCatching { File(root, LATENCY).apply { parentFile?.mkdirs() }.appendText("${id.device},${id.session},${id.chunk},${sealedAt ?: ""},$storedAt\n") }
    }

    fun sessions(): List<Session> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
        .sortedBy { it.name }
        .flatMap { device ->
            device.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
                .map { Session(device.name, it.name, it) }
        }

    fun delete(session: Session) {
        session.dir.deleteRecursively()
        session.dir.parentFile?.let { if (it.list().isNullOrEmpty()) it.delete() }
    }

    fun bytes(session: Session) = session.dir.walk().filter { it.isFile }.sumOf { it.length() }

    companion object {
        const val HASHES = ".relay-hashes.json"
        const val LATENCY = ".latency.csv"
    }
}
