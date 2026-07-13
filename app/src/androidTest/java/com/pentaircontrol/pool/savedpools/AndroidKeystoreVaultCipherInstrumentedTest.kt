package com.pentaircontrol.pool.savedpools

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android Keystore suite for saved-pools vault cipher.
 * Run on emulator/device (Frankie or CI with Android runtime).
 *
 * Covers: alias create, encrypt/decrypt round trip, deletion, missing alias,
 * tampered ciphertext → AUTH_TAG_FAILURE.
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
    fun create_encrypt_decrypt_roundTrip() {
        val plain = "round-trip-payload".toByteArray()
        val env = cipher.encrypt(plain)
        val out = cipher.decrypt(env)
        assertArrayEquals(plain, out)
        assertTrue(cipher.keyExists())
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
            // minimal fake envelope — decrypt fails at key lookup first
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
}
