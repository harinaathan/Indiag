package com.indiag.admin.core

import java.security.KeyFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EnvelopeTest {
    private val pair = newKeys()

    @Test fun opensAFileSealedByTheReferenceImplementation() {
        val vector = JSONObject(javaClass.getResource("/envelope-v1.json")!!.readText())
        val key = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(vector.getString("private_key_pkcs8"))))
        val unwrap = { wrapped: ByteArray ->
            Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, key, Envelope.OAEP); doFinal(wrapped) }
        }
        val plain = Base64.getDecoder().decode(vector.getString("plaintext"))
        assertArrayEquals(plain, Envelope.open(Base64.getDecoder().decode(vector.getString("sealed")), unwrap))
    }

    @Test fun roundTripsLargeAndEmptyContent() {
        val big = ByteArray(500_000).also(java.util.Random(7)::nextBytes)
        assertArrayEquals(big, Envelope.open(seal(big, pair.public), unwrapWith(pair)))
        assertArrayEquals(ByteArray(0), Envelope.open(seal(ByteArray(0), pair.public), unwrapWith(pair)))
    }

    @Test fun rejectsAnythingThatIsNotAnEnvelopeOrHasBeenAltered() {
        val sealed = seal(ByteArray(1000) { it.toByte() }, pair.public)
        val unwrap = unwrapWith(pair)
        assertThrows(Envelope.Invalid::class.java) { Envelope.open(ByteArray(0), unwrap) }
        assertThrows(Envelope.Invalid::class.java) { Envelope.open("plain text, not sealed".toByteArray(), unwrap) }
        assertThrows(Envelope.Invalid::class.java) { Envelope.open(sealed.copyOf(sealed.size - 1), unwrap) }
        // magic, length, wrapped key, nonce, ciphertext and tag: a change anywhere is caught
        for (index in listOf(1, 5, 20, 6 + 256 + 4, sealed.size / 2, sealed.size - 1)) {
            val tampered = sealed.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows("byte $index", Envelope.Invalid::class.java) { Envelope.open(tampered, unwrap) }
        }
    }

    @Test fun anotherKeyCannotOpenIt() {
        assertThrows(Envelope.Invalid::class.java) { Envelope.open(seal(ByteArray(10), pair.public), unwrapWith(newKeys())) }
    }

    @Test fun refusesAKeyOfTheWrongSize() {
        assertThrows(Envelope.Invalid::class.java) { Envelope.open(seal(ByteArray(10), pair.public)) { ByteArray(16) } }
    }
}
