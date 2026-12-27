package com.indiag.admin.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** What the sensor phone does, written independently so the admin side is tested against the format. */
fun seal(plain: ByteArray, key: java.security.PublicKey): ByteArray {
    val random = SecureRandom()
    val aes = KeyGenerator.getInstance("AES").apply { init(256, random) }.generateKey()
    val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
        init(Cipher.WRAP_MODE, key, Envelope.OAEP, random)
        wrap(aes)
    }
    val nonce = ByteArray(12).also(random::nextBytes)
    val header = ByteArrayOutputStream().also {
        DataOutputStream(it).apply { write(Envelope.MAGIC); writeShort(wrapped.size); write(wrapped); write(nonce) }
    }.toByteArray()
    val body = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, aes, GCMParameterSpec(128, nonce))
        updateAAD(header)
        doFinal(plain)
    }
    return header + body
}

fun newKeys(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

fun unwrapWith(pair: KeyPair): (ByteArray) -> ByteArray = { wrapped ->
    Cipher.getInstance("RSA/ECB/OAEPPadding").run {
        init(Cipher.DECRYPT_MODE, pair.private, Envelope.OAEP)
        doFinal(wrapped)
    }
}

/** A relay held in memory. Chunks are added sealed; deleting removes them. */
class FakeRelay(private val pageSize: Int = 100) : RelayApi {
    val files = LinkedHashMap<ChunkId, LinkedHashMap<String, ByteArray>>()
    val deleted = mutableListOf<ChunkId>()
    var offlineOnDownload = false
    var offlineOnDelete = false
    /** What the relay claims in the X-SHA256 header, if different from the truth. */
    val claimed = HashMap<Pair<ChunkId, String>, String>()
    var listing: ((PendingChunk) -> PendingChunk)? = null

    fun add(id: ChunkId, name: String, sealed: ByteArray) {
        files.getOrPut(id) { LinkedHashMap() }[name] = sealed
    }

    override fun pending(cursor: String?): PendingPage {
        // Like the relay: sorted by key, and the cursor is the last key listed, so deleting earlier ones is safe.
        val after = files.keys.sortedBy { it.toString() }.filter { cursor == null || it.toString() > cursor }
        val page = after.take(pageSize)
        val chunks = page.map { id ->
            PendingChunk(id, files.getValue(id).mapValues { Collector.sha256(it.value) }).let { listing?.invoke(it) ?: it }
        }
        return PendingPage(chunks, if (after.size > pageSize) page.last().toString() else null)
    }

    override fun download(id: ChunkId, name: String): Download? {
        if (offlineOnDownload) throw IOException("offline")
        val bytes = files[id]?.get(name) ?: return null
        return Download(bytes, claimed[id to name] ?: Collector.sha256(bytes))
    }

    override fun delete(id: ChunkId) {
        if (offlineOnDelete) throw IOException("offline")
        files.remove(id)
        deleted += id
    }
}
