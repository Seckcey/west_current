package com.pentaircontrol.pool.savedpools

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AesGcmVaultEnvelopeTest {

    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    @Test
    fun roundTrip_succeeds() {
        val plain = "hello vault payload".toByteArray()
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
        val out = AesGcmVaultEnvelope.decrypt(key, env)
        assertArrayEquals(plain, out)
    }

    @Test
    fun samePlaintext_encryptedTwice_differentCiphertext() {
        val plain = "same-secret-system-code-ABCD".toByteArray()
        val a = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
        val b = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
        assertFalse(a.contentEquals(b))
        assertFalse(
            AesGcmVaultEnvelope.ivFromEnvelope(a)
                .contentEquals(AesGcmVaultEnvelope.ivFromEnvelope(b))
        )
        assertArrayEquals(
            AesGcmVaultEnvelope.decrypt(key, a),
            AesGcmVaultEnvelope.decrypt(key, b)
        )
    }

    @Test
    fun pack_storesIvInEnvelope() {
        val iv = ByteArray(12) { i -> (i + 1).toByte() }
        val ciphertext = ByteArray(32) { 7 }
        val env = AesGcmVaultEnvelope.pack(iv, ciphertext)
        val parsed = AesGcmVaultEnvelope.parse(env)
        assertArrayEquals(iv, parsed.iv)
        assertArrayEquals(ciphertext, parsed.ciphertext)
    }

    @Test
    fun parse_rejectsInvalidIvLength() {
        val good = AesGcmVaultEnvelope.encryptWithCallerIv(key, "x".toByteArray())
        good[5] = 8 // wrong ivLen
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.parse(good)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun systemCodeAndPassword_doNotAppearInCiphertext() {
        val systemCode = "Z9-Y8-X7"
        val password = "SuperSecretPass99"
        val plain = "code=$systemCode;pass=$password".toByteArray()
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
        val asString = String(env, Charsets.ISO_8859_1)
        assertFalse(asString.contains(systemCode))
        assertFalse(asString.contains(password))
        assertFalse(env.containsSubsequence(systemCode.toByteArray()))
        assertFalse(env.containsSubsequence(password.toByteArray()))
    }

    @Test
    fun modifiedCiphertext_failsAuthentication() {
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "payload".toByteArray()).copyOf()
        env[env.size - 1] = (env[env.size - 1].toInt() xor 0xFF).toByte()
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.AUTH_TAG_FAILURE, ex.health)
    }

    @Test
    fun modifiedIv_failsAuthentication() {
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "payload".toByteArray()).copyOf()
        env[6] = (env[6].toInt() xor 0x01).toByte()
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.AUTH_TAG_FAILURE, ex.health)
    }

    @Test
    fun wrongAadVersion_failsAuthentication() {
        val plain = "data".toByteArray()
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
        env[4] = 9
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, env)
        }
        assertEquals(VaultHealth.UNSUPPORTED_SCHEMA, ex.health)
    }

    @Test
    fun truncatedEnvelope_failsSafely() {
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "payload".toByteArray())
        val truncated = env.copyOf(10)
        val ex = assertThrows(VaultException::class.java) {
            AesGcmVaultEnvelope.decrypt(key, truncated)
        }
        assertEquals(VaultHealth.CORRUPT, ex.health)
    }

    @Test
    fun invalidMagic_failsSafely() {
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "payload".toByteArray()).copyOf()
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
            val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, plain)
            val iv = AesGcmVaultEnvelope.ivFromEnvelope(env)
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
    fun jvmCallerIvPath_usesInjectedRandom() {
        // Deterministic only when an injected SecureRandom controls the IV stream.
        val fixed = object : SecureRandom() {
            private var n = 0
            override fun nextBytes(bytes: ByteArray) {
                for (i in bytes.indices) {
                    bytes[i] = (n++ and 0xFF).toByte()
                }
            }
        }
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "p".toByteArray(), fixed)
        val iv = AesGcmVaultEnvelope.ivFromEnvelope(env)
        assertEquals(12, iv.size)
        // First 12 sequential bytes from the fixed random
        assertEquals(0.toByte(), iv[0])
        assertEquals(11.toByte(), iv[11])
    }

    @Test
    fun softwareKey_encryptInitWithCallerIv_isAllowed() {
        // Documents JVM behavior: software AES keys accept GCMParameterSpec on encrypt.
        // Android Keystore with randomized encryption required rejects this path.
        val iv = ByteArray(12) { 3 }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(AesGcmVaultEnvelope.AAD_STRING.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(byteArrayOf(1))
        val env = AesGcmVaultEnvelope.pack(iv, ct)
        assertArrayEquals(byteArrayOf(1), AesGcmVaultEnvelope.decrypt(key, env))
    }

    @Test
    fun keystoreStyleEncrypt_noCallerIv_thenPackGeneratedIv() {
        // Mirrors Android Keystore encrypt shape on a software key:
        // init(ENCRYPT_MODE, key) without GCMParameterSpec → cipher.iv → pack.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(AesGcmVaultEnvelope.AAD_STRING.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal("keystore-style".toByteArray())
        val iv = cipher.iv
        assertTrue(iv != null && iv.size == AesGcmVaultEnvelope.IV_LENGTH)
        val env = AesGcmVaultEnvelope.pack(iv!!, ct)
        assertArrayEquals(
            "keystore-style".toByteArray(),
            AesGcmVaultEnvelope.decrypt(key, env)
        )
        // No caller GCMParameterSpec was used on encrypt; IV came from cipher.iv
        assertArrayEquals(iv, AesGcmVaultEnvelope.ivFromEnvelope(env))
    }

    @Test
    fun decrypt_suppliesStoredIvFromEnvelope() {
        val env = AesGcmVaultEnvelope.encryptWithCallerIv(key, "stored-iv".toByteArray())
        val parsed = AesGcmVaultEnvelope.parse(env)
        assertEquals(AesGcmVaultEnvelope.IV_LENGTH, parsed.iv.size)
        // Decrypt path uses parse + GCMParameterSpec(stored iv)
        assertArrayEquals(
            "stored-iv".toByteArray(),
            AesGcmVaultEnvelope.decrypt(key, env)
        )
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
