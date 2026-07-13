package com.pentaircontrol.pool.savedpools

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts/decrypts the saved-pools vault payload.
 * Implementations must use AES-GCM with a random IV per write and never reuse IVs.
 *
 * **Android Keystore:** encryption must let the platform generate the IV
 * (`cipher.init(ENCRYPT_MODE, key)` then `cipher.iv`). Caller-provided IVs are
 * rejected when randomized encryption is required.
 *
 * **JVM / test keys:** may generate the IV via [SecureRandom] and pass it to
 * [Cipher.init] — ordinary software AES keys allow this.
 */
interface VaultCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(envelope: ByteArray): ByteArray
}

/**
 * Versioned AES-GCM envelope (platform-neutral packer/parser only).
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
 *
 * Does **not** force a single IV strategy: callers supply the IV used for packing
 * (Keystore-generated or software-random).
 */
object AesGcmVaultEnvelope {
    const val MAGIC = "WCAE"
    const val VERSION: Int = 1
    const val IV_LENGTH: Int = 12
    const val TAG_BITS: Int = 128
    const val AAD_STRING: String = "WestCurrentSavedPools:v1"
    private const val MAX_ENVELOPE = 600_000

    data class Parsed(
        val iv: ByteArray,
        val ciphertext: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Parsed) return false
            return iv.contentEquals(other.iv) && ciphertext.contentEquals(other.ciphertext)
        }

        override fun hashCode(): Int = 31 * iv.contentHashCode() + ciphertext.contentHashCode()

        override fun toString(): String =
            "Parsed(ivLen=${iv.size}, ciphertextLen=${ciphertext.size})"
    }

    fun pack(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == IV_LENGTH) { "IV must be $IV_LENGTH bytes" }
        val out = ByteBuffer.allocate(4 + 1 + 1 + iv.size + ciphertext.size)
        out.put(MAGIC.toByteArray(Charsets.US_ASCII))
        out.put(VERSION.toByte())
        out.put(iv.size.toByte())
        out.put(iv)
        out.put(ciphertext)
        return out.array()
    }

    fun parse(envelope: ByteArray): Parsed {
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
        return Parsed(iv = iv, ciphertext = ciphertext)
    }

    /**
     * JVM / software-key encryption: generates IV via [random] and supplies it to Cipher.
     * **Not** for Android Keystore keys with randomized encryption required.
     */
    fun encryptWithCallerIv(
        key: SecretKey,
        plaintext: ByteArray,
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        val iv = ByteArray(IV_LENGTH)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(AAD_STRING.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        return pack(iv, ciphertext)
    }

    /**
     * @deprecated Use [encryptWithCallerIv] for JVM keys or Keystore-generated IV path.
     * Kept as a named alias so existing unit tests keep compiling until updated.
     */
    fun encrypt(key: SecretKey, plaintext: ByteArray, random: SecureRandom = SecureRandom()): ByteArray =
        encryptWithCallerIv(key, plaintext, random)

    fun decrypt(key: SecretKey, envelope: ByteArray): ByteArray {
        val parsed = parse(envelope)
        val cipher = try {
            Cipher.getInstance("AES/GCM/NoPadding")
        } catch (e: Exception) {
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Cipher unavailable", e)
        }
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, parsed.iv))
        } catch (e: Exception) {
            // Cipher.init failures are not authentication-tag failures.
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Cipher init failed", e)
        }
        return try {
            cipher.updateAAD(AAD_STRING.toByteArray(Charsets.UTF_8))
            cipher.doFinal(parsed.ciphertext)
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

    /** Extract IV bytes from a packed envelope (for tests). */
    fun ivFromEnvelope(envelope: ByteArray): ByteArray = parse(envelope).iv
}

/**
 * Test/production cipher backed by an injected software [SecretKey]
 * (never hard-coded material). Uses caller IV from [random] — suitable for JVM tests only.
 */
class SecretKeyVaultCipher(
    private val key: SecretKey,
    private val random: SecureRandom = SecureRandom()
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        AesGcmVaultEnvelope.encryptWithCallerIv(key, plaintext, random)

    override fun decrypt(envelope: ByteArray): ByteArray =
        AesGcmVaultEnvelope.decrypt(key, envelope)
}
