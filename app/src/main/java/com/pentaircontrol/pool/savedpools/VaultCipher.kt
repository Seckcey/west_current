package com.pentaircontrol.pool.savedpools

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts/decrypts the saved-pools vault payload.
 * Implementations must use AES-GCM with a random IV per write and never reuse IVs.
 */
interface VaultCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(envelope: ByteArray): ByteArray
}

/**
 * Versioned AES-GCM envelope:
 *
 * ```
 * magic[4] = "WCAE"
 * version u8 = 1
 * ivLen u8
 * iv[ivLen]
 * ciphertext+tag[...]
 * ```
 *
 * AAD: [AAD_STRING] UTF-8 bytes.
 */
object AesGcmVaultEnvelope {
    const val MAGIC = "WCAE"
    const val VERSION: Int = 1
    const val IV_LENGTH: Int = 12
    const val TAG_BITS: Int = 128
    const val AAD_STRING: String = "WestCurrentSavedPools:v1"
    private const val MAX_ENVELOPE = 600_000

    fun encrypt(key: SecretKey, plaintext: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        val iv = ByteArray(IV_LENGTH)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(AAD_STRING.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        val out = ByteBuffer.allocate(4 + 1 + 1 + iv.size + ciphertext.size)
        out.put(MAGIC.toByteArray(Charsets.US_ASCII))
        out.put(VERSION.toByte())
        out.put(iv.size.toByte())
        out.put(iv)
        out.put(ciphertext)
        return out.array()
    }

    fun decrypt(key: SecretKey, envelope: ByteArray): ByteArray {
        if (envelope.size > MAX_ENVELOPE) {
            throw VaultException(VaultHealth.CORRUPT, "Envelope too large")
        }
        if (envelope.size < 4 + 1 + 1 + IV_LENGTH + 16) {
            throw VaultException(VaultHealth.CORRUPT, "Envelope truncated")
        }
        val buf = ByteBuffer.wrap(envelope)
        val magicBytes = ByteArray(4)
        buf.get(magicBytes)
        if (String(magicBytes, Charsets.US_ASCII) != MAGIC) {
            throw VaultException(VaultHealth.CORRUPT, "Bad envelope magic")
        }
        val version = buf.get().toInt() and 0xFF
        if (version != VERSION) {
            throw VaultException(VaultHealth.UNSUPPORTED_SCHEMA, "Unsupported envelope version")
        }
        val ivLen = buf.get().toInt() and 0xFF
        if (ivLen != IV_LENGTH || buf.remaining() < ivLen + 16) {
            throw VaultException(VaultHealth.CORRUPT, "Invalid IV length")
        }
        val iv = ByteArray(ivLen)
        buf.get(iv)
        val ciphertext = ByteArray(buf.remaining())
        buf.get(ciphertext)
        val cipher = try {
            Cipher.getInstance("AES/GCM/NoPadding")
        } catch (e: Exception) {
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Cipher unavailable", e)
        }
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        } catch (e: Exception) {
            // Cipher.init failures are not authentication-tag failures and are not
            // automatically KEY_INVALIDATED — let the Android Keystore layer classify.
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Cipher init failed", e)
        }
        return try {
            cipher.updateAAD(AAD_STRING.toByteArray(Charsets.UTF_8))
            cipher.doFinal(ciphertext)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed", e)
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("MAC", ignoreCase = true) ||
                msg.contains("tag", ignoreCase = true) ||
                msg.contains("AEAD", ignoreCase = true)
            ) {
                throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed", e)
            }
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Vault decrypt failed", e)
        }
    }
}

/** Test/production cipher backed by an injected [SecretKey] (never hard-coded material). */
class SecretKeyVaultCipher(
    private val key: SecretKey,
    private val random: SecureRandom = SecureRandom()
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        AesGcmVaultEnvelope.encrypt(key, plaintext, random)

    override fun decrypt(envelope: ByteArray): ByteArray =
        AesGcmVaultEnvelope.decrypt(key, envelope)
}
