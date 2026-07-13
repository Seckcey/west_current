package com.pentaircontrol.pool.savedpools

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * AES-256-GCM vault cipher using the Android Keystore.
 *
 * Alias: [KEY_ALIAS]
 * Uses normal Android Keystore placement (StrongBox not blindly attempted).
 * Key material never leaves the Keystore; never hard-coded.
 * Keystore operations must not run on the main thread (callers use Dispatchers.IO).
 */
class AndroidKeystoreVaultCipher(
    private val keyAlias: String = KEY_ALIAS
) : VaultCipher {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = getOrCreateKey()
        return try {
            AesGcmVaultEnvelope.encrypt(key, plaintext)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw mapCryptoFailure(e, encrypting = true)
        }
    }

    override fun decrypt(envelope: ByteArray): ByteArray {
        val key = try {
            getExistingKey()
        } catch (e: UnrecoverableKeyException) {
            throw VaultException(VaultHealth.KEY_INVALIDATED, "Keystore key invalidated", e)
        } catch (e: ProviderException) {
            throw VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Keystore temporarily unavailable", e)
        } catch (e: Exception) {
            throw VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key missing", e)
        } ?: throw VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key missing")
        return try {
            AesGcmVaultEnvelope.decrypt(key, envelope)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw mapCryptoFailure(e, encrypting = false)
        }
    }

    /**
     * Delete the Keystore alias. Does not swallow errors.
     * Verifies the alias is absent after deletion.
     */
    fun deleteKey(): KeyDeleteResult {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            if (!ks.containsAlias(keyAlias)) {
                return KeyDeleteResult.AlreadyAbsent
            }
            ks.deleteEntry(keyAlias)
            // Verify absence
            ks.load(null)
            if (ks.containsAlias(keyAlias)) {
                KeyDeleteResult.Failed(
                    VaultHealth.IO_FAILURE,
                    "Keystore alias still present after delete"
                )
            } else {
                KeyDeleteResult.Deleted
            }
        } catch (e: Exception) {
            KeyDeleteResult.Failed(
                VaultHealth.IO_FAILURE,
                "Keystore key deletion failed"
            )
        }
    }

    fun keyExists(): Boolean {
        return try {
            getExistingKey() != null
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Diagnostic security level from [KeyInfo] when available.
     * Never claims StrongBox unless verified via KeyInfo.
     */
    fun securityLevelLabel(): String {
        return try {
            val key = getExistingKey() ?: return "missing"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
                val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                        when (info.securityLevel) {
                            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
                            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
                            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "Software"
                            else -> "AndroidKeyStore"
                        }
                    }
                    info.isInsideSecureHardware -> "TEE"
                    else -> "Software"
                }
            } else {
                "AndroidKeyStore"
            }
        } catch (_: Exception) {
            "unavailable"
        }
    }

    private fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }
        // Normal Android Keystore placement — sufficient for this threat model.
        // Do not blindly try StrongBox and catch every exception.
        return generateKey()
    }

    private fun generateKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .build()
        keyGenerator.init(spec)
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

    private fun mapCryptoFailure(e: Exception, encrypting: Boolean): VaultException {
        val msg = e.message.orEmpty()
        return when {
            e is UnrecoverableKeyException ||
                msg.contains("Key permanently invalidated", ignoreCase = true) ||
                msg.contains("KeyUserNotAuthenticated", ignoreCase = true) ->
                VaultException(VaultHealth.KEY_INVALIDATED, "Keystore key invalidated", e)
            e is ProviderException ||
                msg.contains("KeyStore is not available", ignoreCase = true) ->
                VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Keystore unavailable", e)
            !encrypting && (
                msg.contains("MAC", ignoreCase = true) ||
                    msg.contains("tag", ignoreCase = true) ||
                    msg.contains("AEADBadTag", ignoreCase = true)
                ) ->
                VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed", e)
            else ->
                VaultException(
                    if (encrypting) VaultHealth.IO_FAILURE else VaultHealth.AUTH_TAG_FAILURE,
                    if (encrypting) "Vault encryption failed" else "Vault authentication failed",
                    e
                )
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "westcurrent.saved_pools.aes.v1"
    }
}
