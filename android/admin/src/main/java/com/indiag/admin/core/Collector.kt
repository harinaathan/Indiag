package com.indiag.admin.core

import java.io.IOException
import java.security.MessageDigest

/**
 * Brings chunks from the relay to this phone: download, check, decrypt, store, and only then delete
 * from the relay. A problem with one chunk is reported and leaves it on the relay; the others go on.
 * Being unable to reach the relay stops the run, and the next run picks up where it left off.
 */
class Collector(
    private val relay: RelayApi,
    private val store: SessionStore,
    private val unwrap: (ByteArray) -> ByteArray,
) {
    class Outcome(
        val collected: Int,
        val alreadyHeld: Int,
        val problems: List<String>,
        /** Sessions that gained chunks in this run. */
        val changed: Set<Pair<String, String>>,
    )

    fun run(): Outcome {
        var collected = 0
        var held = 0
        val problems = ArrayList<String>()
        val changed = LinkedHashSet<Pair<String, String>>()
        var cursor: String? = null
        do {
            val page = relay.pending(cursor)
            for (chunk in page.chunks) {
                try {
                    when (collectOne(chunk)) {
                        Result.COLLECTED -> {
                            collected++; changed += chunk.id.device to chunk.id.session
                            store.recordLatency(chunk.id, chunk.sealedAt, System.currentTimeMillis())
                        }
                        Result.HELD -> held++
                    }
                } catch (e: Problem) {
                    problems += "${chunk.id}: ${e.message}"
                }
            }
            cursor = page.cursor
        } while (cursor != null)
        return Outcome(collected, held, problems, changed)
    }

    private enum class Result { COLLECTED, HELD }

    private class Problem(message: String) : Exception(message)

    private fun collectOne(chunk: PendingChunk): Result {
        val id = chunk.id
        // The relay is not trusted with paths: anything that is not a plain name is refused untouched.
        if (!DEVICE.matches(id.device) || !SESSION.matches(id.session) || !CHUNK.matches(id.chunk) ||
            chunk.files.isEmpty() || chunk.files.keys.any { !FILE.matches(it) } ||
            chunk.files.values.any { !SHA256.matches(it) }
        ) throw Problem("unexpected names in the listing")

        val held = store.hashes(id)
        if (held != null) {
            if (held != chunk.files) throw Problem("already collected with different content; left on the relay")
            relay.delete(id) // an earlier run stored it but did not finish deleting
            return Result.HELD
        }

        val plain = LinkedHashMap<String, ByteArray>()
        for ((name, listed) in chunk.files) {
            val download = relay.download(id, name) ?: throw Problem("$name is not on the relay")
            val actual = sha256(download.bytes)
            if (actual != listed || (download.sha256.isNotEmpty() && download.sha256 != actual)) {
                throw Problem("$name does not match its checksum")
            }
            plain[name] = try {
                Envelope.open(download.bytes, unwrap)
            } catch (e: Envelope.Invalid) {
                throw Problem("$name cannot be decrypted (${e.message})")
            }
        }
        try {
            store.commit(id, plain, chunk.files)
        } catch (e: IOException) {
            throw Problem("could not be stored: ${e.message}")
        }
        relay.delete(id)
        return Result.COLLECTED
    }

    companion object {
        private val DEVICE = Regex("[A-Za-z0-9_-]{1,64}")
        private val SESSION = Regex("\\d{1,20}")
        private val CHUNK = Regex("\\d{6,10}")
        private val FILE = Regex("[a-z_]{1,32}\\.(?:wav|csv|json|bin)")
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
