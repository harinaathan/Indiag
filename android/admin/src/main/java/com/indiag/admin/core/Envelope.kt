package com.indiag.admin.core

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Reads the encrypted files the sensor phones upload (envelope version 1, see docs/05-relay-protocol.md):
 *
 *     "IND1" | wrapped key length (2 bytes) | wrapped key | nonce (12 bytes) | ciphertext | tag (16 bytes)
 */
object Envelope {
    val MAGIC = "IND1".toByteArray(Charsets.US_ASCII)
    const val NONCE_BYTES = 12
    const val TAG_BITS = 128
    val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

    class Invalid(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** [unwrap] turns the RSA-wrapped key into the 32 AES key bytes; it holds the private key. */
    fun open(sealed: ByteArray, unwrap: (ByteArray) -> ByteArray): ByteArray {
        try {
            val buffer = ByteBuffer.wrap(sealed)
            if (sealed.size < MAGIC.size + 2) throw Invalid("too short to be an envelope")
            val magic = ByteArray(MAGIC.size).also(buffer::get)
            if (!magic.contentEquals(MAGIC)) throw Invalid("not an Indiag envelope")
            val wrappedLength = buffer.short.toInt() and 0xFFFF
            if (sealed.size < buffer.position() + wrappedLength + NONCE_BYTES + TAG_BITS / 8) throw Invalid("truncated envelope")
            val wrapped = ByteArray(wrappedLength).also(buffer::get)
            val nonce = ByteArray(NONCE_BYTES).also(buffer::get)
            val headerLength = buffer.position()
            val key = unwrap(wrapped)
            if (key.size != 32) throw Invalid("unexpected key size")
            return Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(sealed, 0, headerLength) // magic, length, wrapped key and nonce are authenticated
                doFinal(sealed, headerLength, sealed.size - headerLength)
            }
        } catch (e: Invalid) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw Invalid("cannot decrypt: ${e.javaClass.simpleName}", e)
        } catch (e: RuntimeException) {
            throw Invalid("cannot decrypt: ${e.javaClass.simpleName}", e)
        }
    }
}
