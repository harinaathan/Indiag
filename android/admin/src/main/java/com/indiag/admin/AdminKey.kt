package com.indiag.admin

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.indiag.admin.core.Envelope
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.util.Base64
import javax.crypto.Cipher

/**
 * The administrator's RSA key pair. The private half is made inside the Android Keystore and cannot
 * be read out of it, so recordings can be opened only on this phone. There is no backup:
 * if the phone is lost, the recordings that are still encrypted are lost with it.
 */
object AdminKey {
    private const val ALIAS = "indiag-admin-rsa"
    private const val BITS = 3072

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    fun publicKey(): PublicKey {
        val store = keyStore()
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(BITS)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        // The sensor phones wrap with MGF1 SHA-256, not the SHA-1 Java defaults to.
                        .setMgf1Digests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
            }.generateKeyPair()
        }
        return store.getCertificate(ALIAS).publicKey
    }

    /** The public key as base64 of its X.509 SubjectPublicKeyInfo, as the sensor phones expect it. */
    fun publicKeyBase64(): String = Base64.getEncoder().encodeToString(publicKey().encoded)

    fun pem(): String = "-----BEGIN PUBLIC KEY-----\n" +
        publicKeyBase64().chunked(64).joinToString("\n") + "\n-----END PUBLIC KEY-----\n"

    /** First 16 hex digits of the key's SHA-256, to tell keys apart on screen. */
    fun fingerprint(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(publicKey().encoded).joinToString("") { "%02x".format(it) }.take(16)

    fun unwrap(wrapped: ByteArray): ByteArray {
        publicKey() // makes the key if there is none yet
        val key = keyStore().getKey(ALIAS, null) as PrivateKey
        return Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.DECRYPT_MODE, key, Envelope.OAEP)
            doFinal(wrapped)
        }
    }
}
