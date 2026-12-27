package com.indiag.sensor

import android.annotation.SuppressLint
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

/**
 * HTTPS to the paired server. With a fingerprint, only that exact certificate is trusted (the laptop's
 * self-signed one). Without one, the relay's certificate is checked normally, name included.
 */
class HttpsServer(
    private val baseUrl: String,
    private val deviceId: String,
    private val token: String,
    fingerprint: String?,
) : Server {
    private val pinned = !fingerprint.isNullOrEmpty()
    private val sockets = if (pinned) {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(PinnedTrust(fingerprint!!.lowercase())), null)
        }.socketFactory
    } else null

    override fun putFile(path: String, file: File, sha256: String) {
        val connection = open("PUT", "/v1/chunks/$path")
        connection.setRequestProperty("X-SHA256", sha256)
        connection.setFixedLengthStreamingMode(file.length())
        connection.doOutput = true
        connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
        read(connection)
    }

    override fun complete(path: String, files: Map<String, String>): Map<String, String> {
        val connection = open("POST", "/v1/chunks/$path/complete")
        val body = JSONObject().put("files", JSONObject(files)).toString().toByteArray()
        connection.setFixedLengthStreamingMode(body.size)
        connection.doOutput = true
        connection.outputStream.use { it.write(body) }
        val stored = JSONObject(read(connection)).getJSONObject("files")
        return stored.keys().asSequence().associateWith { stored.getString(it) }
    }

    fun putEvents(file: File) {
        val connection = open("PUT", "/v1/events")
        val body = file.readBytes()
        connection.setFixedLengthStreamingMode(body.size)
        connection.doOutput = true
        connection.outputStream.use { it.write(body) }
        read(connection)
    }

    private fun open(method: String, path: String): HttpURLConnection {
        // Plain HTTP exists only for debug builds talking to a relay on the development machine.
        val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        if (connection is HttpsURLConnection && sockets != null) {
            connection.sslSocketFactory = sockets
            // The exact certificate is pinned, so the name in it does not matter.
            connection.setHostnameVerifier { _, _ -> true }
        }
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("X-Device-Id", deviceId)
        connection.setRequestProperty("Authorization", "Bearer $token")
        return connection
    }

    private fun read(connection: HttpURLConnection): String {
        val status = connection.responseCode
        if (status != 200) {
            connection.disconnect()
            throw IOException("server answered $status")
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    @SuppressLint("CustomX509TrustManager")
    private class PinnedTrust(private val fingerprint: String) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val actual = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                .joinToString("") { "%02x".format(it) }
            if (actual != fingerprint) throw CertificateException("server certificate is not the paired one")
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("not a server")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
