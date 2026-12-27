package com.indiag.sensor

import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Encrypts a file so that only the holder of the administrator's private key can read it. */
interface Sealer {
    /** Names the key the files are sealed for, so that sealed copies are never reused for another key. */
    val id: String

    /** Writes the encrypted form of [plain] to [sealed]. */
    fun seal(plain: File, sealed: File)
}

/**
 * Envelope version 1, one per file:
 *
 *     "IND1" | wrapped key length (2 bytes, big endian) | wrapped key | nonce (12 bytes) | ciphertext+tag
 *
 * A fresh AES-256 key per file, wrapped with RSA-OAEP (SHA-256, MGF1 with SHA-256). The bytes before
 * the ciphertext are authenticated as GCM associated data. See docs/05-relay-protocol.md.
 */
class RsaSealer(private val recipient: PublicKey, private val random: SecureRandom = SecureRandom()) : Sealer {
    override val id: String = java.security.MessageDigest.getInstance("SHA-256").digest(recipient.encoded)
        .joinToString("") { "%02x".format(it) }.take(12)

    override fun seal(plain: File, sealed: File) {
        val aes = KeyGenerator.getInstance("AES").apply { init(256, random) }.generateKey()
        val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.WRAP_MODE, recipient, OAEP, random)
            wrap(aes)
        }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = header(wrapped, nonce)
        val gcm = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes.encoded, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(header)
        }
        sealed.outputStream().buffered().use { out ->
            out.write(header)
            CipherOutputStream(NoClose(out), gcm).use { encrypted ->
                plain.inputStream().use { it.copyTo(encrypted, 64 * 1024) }
            }
        }
    }

    companion object {
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
        val MAGIC = "IND1".toByteArray(Charsets.US_ASCII)
        val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

        fun header(wrapped: ByteArray, nonce: ByteArray): ByteArray {
            val bytes = java.io.ByteArrayOutputStream()
            DataOutputStream(bytes).apply {
                write(MAGIC)
                writeShort(wrapped.size)
                write(wrapped)
                write(nonce)
            }
            return bytes.toByteArray()
        }

        /** The administrator's public key as the base64 of its X.509 SubjectPublicKeyInfo, or null if it is not an RSA key. */
        fun parse(base64: String): PublicKey? = try {
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())))
            if ((key as java.security.interfaces.RSAPublicKey).modulus.bitLength() >= 2048) key else null
        } catch (e: Exception) {
            null
        }
    }

    /** CipherOutputStream closes what it wraps; the buffered file stream is closed by the caller. */
    private class NoClose(private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = out.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun flush() = out.flush()
        override fun close() = out.flush()
    }
}
