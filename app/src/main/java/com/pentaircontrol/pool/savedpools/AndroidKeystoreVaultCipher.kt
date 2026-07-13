package com.pentaircontrol.pool.savedpools

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * AES-256-GCM vault cipher using the Android Keystore.
 *
 * Alias: [KEY_ALIAS]
 * Does not require StrongBox or user authentication.
 * Key material never leaves the Keystore; never hard-coded.
 * Keystore operations must not run on the main thread (callers use Dispatchers.IO).
 */
class AndroidKeystoreVaultCipher(
    private val keyAlias: String = KEY_ALIAS
) : VaultCipher {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = getOrCreateKey()
        return AesGcmVaultEnvelope.encrypt(key, plaintext)
    }

    override fun decrypt(envelope: ByteArray): ByteArray {
        val key = try {
            getExistingKey()
        } catch (e: Exception) {
            throw VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key missing", e)
        } ?: throw VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key missing")
        return try {
            AesGcmVaultEnvelope.decrypt(key, envelope)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed", e)
        }
    }

    fun deleteKey() {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            if (ks.containsAlias(keyAlias)) {
                ks.deleteEntry(keyAlias)
            }
        } catch (_: Exception) {
        }
    }

    fun keyExists(): Boolean {
        return try {
            getExistingKey() != null
        } catch (_: Exception) {
            false
        }
    }

    /** Optional diagnostic only — never log key material. */
    fun securityLevelLabel(): String {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            if (ks.containsAlias(keyAlias)) "AndroidKeyStore" else "missing"
        } catch (_: Exception) {
            "unavailable"
        }
    }

    private fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }

        // Prefer StrongBox when available (API 28+); never require it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateKey(strongBox = true)
            } catch (_: Exception) {
                // Fall through to TEE / software Keystore.
            }
        }
        return generateKey(strongBox = false)
    }

    private fun generateKey(strongBox: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val builder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    private fun getExistingKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        if (!ks.containsAlias(keyAlias)) return null
        val entry = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
            ?: return null
        return entry.secretKey
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "westcurrent.saved_pools.aes.v1"
    }
}
