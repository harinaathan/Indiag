package com.indiag.admin.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

data class ChunkId(val device: String, val session: String, val chunk: String) {
    override fun toString() = "$device/$session/$chunk"
}

/** [sealedAt] is when the last file arrived on the relay (epoch ms), if the relay says. */
data class PendingChunk(val id: ChunkId, val files: Map<String, String>, val sealedAt: Long? = null)
data class PendingPage(val chunks: List<PendingChunk>, val cursor: String?)
class Download(val bytes: ByteArray, val sha256: String)

/** The relay refused or failed a request. Network trouble is an [IOException] instead. */
class RelayException(val status: Int) : IOException("relay answered $status")

/** What the collector needs from the relay. */
interface RelayApi {
    fun pending(cursor: String?): PendingPage

    /** The stored bytes of one file, or null if the relay does not hold it. */
    fun download(id: ChunkId, name: String): Download?

    /** Removes a chunk. Repeating it is harmless. */
    fun delete(id: ChunkId)

    /** Registered sensor phones and the account each was paired to (null if unknown). */
    fun devices(): List<Pair<String, String?>> = emptyList()
}

/** The relay over HTTPS, as an administrator client ([adminId] set) or with the root token. */
class HttpRelay(
    baseUrl: String,
    private val adminId: String?,
    private val token: String,
) : RelayApi {
    private val base = baseUrl.trimEnd('/')

    override fun pending(cursor: String?): PendingPage {
        val suffix = if (cursor != null) "?cursor=" + java.net.URLEncoder.encode(cursor, "UTF-8") else ""
        val json = JSONObject(String(request("GET", "/v1/admin/pending$suffix").bytes))
        val chunks = json.getJSONArray("chunks")
        return PendingPage(
            (0 until chunks.length()).map { i ->
                val c = chunks.getJSONObject(i)
                val files = c.getJSONObject("files")
                PendingChunk(
                    ChunkId(c.getString("device"), c.getString("session"), c.getString("chunk")),
                    files.keys().asSequence().associateWith { files.getString(it) },
                    if (c.has("sealed_at") && !c.isNull("sealed_at")) c.getLong("sealed_at") else null,
                )
            },
            if (json.isNull("cursor")) null else json.getString("cursor"),
        )
    }

    override fun devices(): List<Pair<String, String?>> {
        val list = JSONObject(String(request("GET", "/v1/admin/devices").bytes)).getJSONArray("devices")
        return (0 until list.length()).map { i ->
            val d = list.getJSONObject(i)
            d.getString("id") to (if (d.isNull("account")) null else d.getString("account"))
        }
    }

    override fun download(id: ChunkId, name: String): Download? = try {
        request("GET", "/v1/admin/chunks/${id.device}/${id.session}/${id.chunk}/$name")
    } catch (e: RelayException) {
        if (e.status == 404) null else throw e
    }

    override fun delete(id: ChunkId) {
        request("DELETE", "/v1/admin/chunks/${id.device}/${id.session}/${id.chunk}")
    }

    private fun request(method: String, path: String): Download {
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            adminId?.let { connection.setRequestProperty("X-Admin-Id", it) }
            val status = connection.responseCode
            if (status != 200) throw RelayException(status)
            val out = ByteArrayOutputStream()
            connection.inputStream.use { it.copyTo(out) }
            return Download(out.toByteArray(), connection.getHeaderField("X-SHA256").orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}
