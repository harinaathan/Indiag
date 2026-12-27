package com.indiag.sensor

import java.io.File
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SealerTest {
    @get:Rule val folder = TemporaryFolder()

    private val base64 = Base64.getDecoder()

    /** The reader's side of the format, as the administrator's app will implement it. */
    private fun open(sealed: ByteArray, key: PrivateKey): ByteArray {
        val buffer = ByteBuffer.wrap(sealed)
        val magic = ByteArray(4).also(buffer::get)
        require(magic.contentEquals(RsaSealer.MAGIC)) { "not an Indiag envelope" }
        val wrapped = ByteArray(buffer.short.toInt() and 0xFFFF).also(buffer::get)
        val nonce = ByteArray(RsaSealer.NONCE_BYTES).also(buffer::get)
        val headerLength = buffer.position()
        val aes = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.UNWRAP_MODE, key, RsaSealer.OAEP)
            unwrap(wrapped, "AES", Cipher.SECRET_KEY)
        }
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(RsaSealer.TAG_BITS, nonce))
            updateAAD(sealed, 0, headerLength)
            doFinal(sealed, headerLength, sealed.size - headerLength)
        }
    }

    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun sealFile(content: ByteArray, sealer: Sealer = RsaSealer(pair.public)): ByteArray {
        val plain = folder.newFile().apply { writeBytes(content) }
        val sealed = folder.newFile()
        sealer.seal(plain, sealed)
        return sealed.readBytes()
    }

    @Test fun decryptsAFileSealedByTheReferenceImplementation() {
        val vector = JSONObject(javaClass.getResource("/envelope-v1.json")!!.readText())
        val key = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(base64.decode(vector.getString("private_key_pkcs8"))))
        val plain = base64.decode(vector.getString("plaintext"))
        assertArrayEquals(plain, open(base64.decode(vector.getString("sealed")), key))
    }

    @Test fun theVectorsPublicKeyIsAcceptedForPairing() {
        val vector = JSONObject(javaClass.getResource("/envelope-v1.json")!!.readText())
        assertNotNull(RsaSealer.parse(vector.getString("public_key_x509")))
    }

    @Test fun roundTripsLargeAndEmptyFiles() {
        val big = ByteArray(300_000).also(java.util.Random(1)::nextBytes)
        assertArrayEquals(big, open(sealFile(big), pair.private))
        assertArrayEquals(ByteArray(0), open(sealFile(ByteArray(0)), pair.private))
    }

    @Test fun theSealedFileHoldsNoPlaintext() {
        val plain = "recognisable engine audio".repeat(100).toByteArray()
        val sealed = sealFile(plain)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("recognisable"))
    }

    @Test fun everySealingUsesAFreshKeyAndNonce() {
        val plain = ByteArray(1000)
        assertNotEquals(sealFile(plain).toList(), sealFile(plain).toList())
    }

    @Test fun aChangedByteAnywhereIsDetected() {
        val sealed = sealFile(ByteArray(2000) { it.toByte() })
        // Nonce, then ciphertext, then the tag at the end; the wrapped key is covered too.
        for (index in listOf(10, 6 + 256 + 3, sealed.size / 2, sealed.size - 1)) {
            val tampered = sealed.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(Exception::class.java) { open(tampered, pair.private) }
        }
        assertThrows(AEADBadTagException::class.java) {
            open(sealed.copyOf().also { it[sealed.size - 1] = (it[sealed.size - 1].toInt() xor 1).toByte() }, pair.private)
        }
    }

    @Test fun anotherKeyCannotOpenIt() {
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertThrows(Exception::class.java) { open(sealFile(ByteArray(100)), other.private) }
    }

    @Test fun onlyStrongRsaPublicKeysAreAccepted() {
        val weak = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair().public
        val ec = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair().public
        assertNull(RsaSealer.parse(Base64.getEncoder().encodeToString(weak.encoded)))
        assertNull(RsaSealer.parse(Base64.getEncoder().encodeToString(ec.encoded)))
        assertNull(RsaSealer.parse("not a key"))
        assertNull(RsaSealer.parse(""))
        assertNotNull(RsaSealer.parse(Base64.getEncoder().encodeToString(pair.public.encoded)))
    }

    @Test fun leavesTheOriginalUntouched() {
        val plain = folder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        RsaSealer(pair.public).seal(plain, folder.newFile())
        assertArrayEquals(byteArrayOf(1, 2, 3), plain.readBytes())
        assertFalse(File(plain.path).length() == 0L)
    }
}
