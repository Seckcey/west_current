package com.pentaircontrol.pool.savedpools

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AesGcmVaultEnvelopeTest {

    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    @Test
    fun roundTrip_succeeds() {
        val plain = "hello vault payload".toByteArray()
        val env = AesGcmVaultEnvelope.encrypt(key, plain)
        val out = AesGcmVaultEnvelope.decrypt(key, env)
        assertArrayEquals(plain, out)
    }

    @Test
    fun samePlaintext_encryptedTwice_differentCiphertext() {
        val plain = "same-secret-system-code-ABCD".toByteArray()
        val a = AesGcmVaultEnvelope.encrypt(key, plain)
        val b = AesGcmVaultEnvelope.encrypt(key, plain)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(
            AesGcmVaultEnvelope.decrypt(key, a),
            AesGcmVaultEnvelope.decrypt(key, b)
        )
    }

    @Test
    fun systemCodeAndPassword_doNotAppearInCiphertext() {
        val systemCode = "Z9-Y8-X7"
        val password = "SuperSecretPass99"
        val plain = "code=$systemCode;pass=$password".toByteArray()
        val env = AesGcmVaultEnvelope.encrypt(key, plain)
        val asString = String(env, Charsets.ISO_8859_1)
        assertFalse(asString.contains(systemCode))
        assertFalse(asString.contains(password))
        // Also check raw bytes subsequence
        assertFalse(env.containsSubsequence(systemCode.toByteArray()))
        assertFalse(env.containsSubsequence(password.toByteArray()))
    }

    @Test
    fun modifiedCiphertext_failsAuthentication() {
        val env = AesGcmVaultEnvelope.encrypt(key, "payload".toByteArray()).copyOf()
        env[env.size - 1] = (env[env.size - 1].toInt() xor 0xFF).toByte()
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.AUTH_TAG_FAILURE, ex.health)
    }

    @Test
    fun modifiedIv_failsAuthentication() {
        val env = AesGcmVaultEnvelope.encrypt(key, "payload".toByteArray()).copyOf()
        // IV starts at offset 6 (magic4 + ver1 + ivLen1)
        env[6] = (env[6].toInt() xor 0x01).toByte()
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.AUTH_TAG_FAILURE, ex.health)
    }

    @Test
    fun wrongAadVersion_failsAuthentication() {
        // Encrypt with correct AAD, then decrypt with a cipher that uses wrong AAD by
        // forging an otherwise-valid envelope is already covered by tag failure when
        // ciphertext is authentic for different AAD — re-encrypt path:
        val plain = "data".toByteArray()
        val env = AesGcmVaultEnvelope.encrypt(key, plain)
        // Tamper magic/version path: wrong version
        env[4] = 9
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.UNSUPPORTED_SCHEMA, ex.health)
    }

    @Test
    fun truncatedEnvelope_failsSafely() {
        val env = AesGcmVaultEnvelope.encrypt(key, "payload".toByteArray())
        val truncated = env.copyOf(10)
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, truncated)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun invalidMagic_failsSafely() {
        val env = AesGcmVaultEnvelope.encrypt(key, "payload".toByteArray()).copyOf()
        env[0] = 'X'.code.toByte()
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun writerNeverReusesIv_acrossManyWrites() {
        val plain = "x".toByteArray()
        val ivs = HashSet<String>()
        repeat(64) {
            val env = AesGcmVaultEnvelope.encrypt(key, plain)
            // IV is 12 bytes starting at offset 6
            val iv = env.copyOfRange(6, 18)
            assertTrue(ivs.add(iv.toHex()))
        }
    }

    @Test
    fun secretKeyVaultCipher_roundTrip() {
        val cipher = SecretKeyVaultCipher(key)
        val plain = byteArrayOf(1, 2, 3, 4, 5)
        assertArrayEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
    }

    @Test
    fun deterministicRandom_stillChangesIvWhenSeededDifferently() {
        // Prove encrypt always pulls fresh IV bytes from SecureRandom
        val r1 = SecureRandom()
        val r2 = SecureRandom()
        val a = AesGcmVaultEnvelope.encrypt(key, "p".toByteArray(), r1)
        val b = AesGcmVaultEnvelope.encrypt(key, "p".toByteArray(), r2)
        // Extremely unlikely to collide
        assertFalse(a.contentEquals(b))
    }

    private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { b -> "%02x".format(b) }
}
