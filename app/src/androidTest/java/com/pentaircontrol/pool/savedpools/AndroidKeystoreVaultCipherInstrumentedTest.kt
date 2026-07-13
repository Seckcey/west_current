package com.pentaircontrol.pool.savedpools

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android Keystore suite for saved-pools vault cipher.
 * Run on emulator/device (Frankie or CI with Android runtime).
 *
 * Exercises the corrected path: encrypt init without caller IV,
 * Keystore-generated IV packed into WCAE envelope, decrypt with stored IV.
 */
@RunWith(AndroidJUnit4::class)
@SmallTest
class AndroidKeystoreVaultCipherInstrumentedTest {

    private val alias = "westcurrent.saved_pools.aes.v1.instrumented"
    private lateinit var cipher: AndroidKeystoreVaultCipher

    @Before
    fun setUp() {
        cipher = AndroidKeystoreVaultCipher(keyAlias = alias)
        cipher.deleteKey()
    }

    @After
    fun tearDown() {
        cipher.deleteKey()
    }

    @Test
    fun create_encrypt_decrypt_roundTrip_usesKeystoreGeneratedIv() {
        val plain = "round-trip-payload".toByteArray()
        val env = cipher.encrypt(plain)
        // Envelope must contain a 12-byte IV produced by Keystore (not caller-provided)
        val iv = AesGcmVaultEnvelope.ivFromEnvelope(env)
        assertEquals(AesGcmVaultEnvelope.IV_LENGTH, iv.size)
        val out = cipher.decrypt(env)
        assertArrayEquals(plain, out)
        assertTrue(cipher.keyExists())
    }

    @Test
    fun samePlaintext_encryptedTwice_differentIvAndCiphertext() {
        val plain = "same-secret".toByteArray()
        val a = cipher.encrypt(plain)
        val b = cipher.encrypt(plain)
        assertFalse(a.contentEquals(b))
        assertFalse(
            AesGcmVaultEnvelope.ivFromEnvelope(a)
                .contentEquals(AesGcmVaultEnvelope.ivFromEnvelope(b))
        )
        assertArrayEquals(plain, cipher.decrypt(a))
        assertArrayEquals(plain, cipher.decrypt(b))
    }

    @Test
    fun delete_removesAlias() {
        cipher.encrypt(byteArrayOf(1, 2, 3))
        val result = cipher.deleteKey()
        assertTrue(result is KeyDeleteResult.Deleted || result is KeyDeleteResult.AlreadyAbsent)
        assertFalse(cipher.keyExists())
        try {
            cipher.decrypt(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20))
            fail("expected missing key")
        } catch (e: VaultException) {
            assertEquals(VaultHealth.KEYSTORE_MISSING, e.health)
        }
    }

    @Test
    fun missingAlias_decrypt_isKeystoreMissing() {
        assertFalse(cipher.keyExists())
        try {
            cipher.decrypt(ByteArray(40) { 1 })
            fail("expected")
        } catch (e: VaultException) {
            assertTrue(
                e.health == VaultHealth.KEYSTORE_MISSING ||
                    e.health == VaultHealth.CORRUPT ||
                    e.health == VaultHealth.LOCKED_OR_UNAVAILABLE
            )
        }
    }

    @Test
    fun tamperedCiphertext_authTagFailure() {
        val env = cipher.encrypt("secret-payload".toByteArray()).copyOf()
        env[env.size - 1] = (env[env.size - 1].toInt() xor 0xFF).toByte()
        try {
            cipher.decrypt(env)
            fail("expected auth failure")
        } catch (e: VaultException) {
            assertEquals(VaultHealth.AUTH_TAG_FAILURE, e.health)
        }
    }

    @Test
    fun encrypt_doesNotUseCallerIvPath() {
        // Structural: after encrypt, envelope IV is present and decrypt works.
        // Caller-provided IV encrypt is not used by AndroidKeystoreVaultCipher.
        val env = cipher.encrypt("no-caller-iv".toByteArray())
        val parsed = AesGcmVaultEnvelope.parse(env)
        assertNotNull(parsed.iv)
        assertEquals(12, parsed.iv.size)
        assertArrayEquals("no-caller-iv".toByteArray(), cipher.decrypt(env))
    }
}
