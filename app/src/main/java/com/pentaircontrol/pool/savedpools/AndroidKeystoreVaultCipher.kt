package com.pentaircontrol.pool.savedpools

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM vault cipher using the Android Keystore.
 *
 * Alias: [KEY_ALIAS]
 * Randomized encryption is **required** — the Keystore generates the encryption IV.
 * Encryption must call `cipher.init(ENCRYPT_MODE, key)` without a caller IV, then
 * read `cipher.iv` and pack it into the WCAE envelope.
 *
 * Key material never leaves the Keystore; never hard-coded.
 * Keystore operations must not run on the main thread (callers use Dispatchers.IO).
 */
class AndroidKeystoreVaultCipher(
    private val keyAlias: String = KEY_ALIAS
) : VaultCipher {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        return try {
            val key = getOrCreateKey()
            encryptWithKeystoreGeneratedIv(key, plaintext)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw mapKeyOrCryptoFailure(e, encrypting = true)
        }
    }

    override fun decrypt(envelope: ByteArray): ByteArray {
        return try {
            val key = getExistingKey()
                ?: throw VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key missing")
            // Decrypt supplies the stored IV from the envelope via GCMParameterSpec.
            AesGcmVaultEnvelope.decrypt(key, envelope)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw mapKeyOrCryptoFailure(e, encrypting = false)
        }
    }

    /**
     * Android Keystore encryption path:
     * 1. Cipher AES/GCM/NoPadding
     * 2. init(ENCRYPT_MODE, key) — **no** caller IV
     * 3. AAD
     * 4. doFinal
     * 5. retrieve cipher.iv, validate length, pack envelope
     *
     * Never falls back to software encryption or plaintext.
     */
    private fun encryptWithKeystoreGeneratedIv(key: SecretKey, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // Critical: do not pass GCMParameterSpec on encrypt — Keystore rejects
        // caller IVs when setRandomizedEncryptionRequired(true).
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(AesGcmVaultEnvelope.AAD_STRING.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv
            ?: throw VaultException(
                VaultHealth.LOCKED_OR_UNAVAILABLE,
                "Keystore did not return an encryption IV"
            )
        if (iv.size != AesGcmVaultEnvelope.IV_LENGTH) {
            throw VaultException(
                VaultHealth.LOCKED_OR_UNAVAILABLE,
                "Keystore IV length unsupported"
            )
        }
        return AesGcmVaultEnvelope.pack(iv, ciphertext)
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
            ks.load(null)
            if (ks.containsAlias(keyAlias)) {
                KeyDeleteResult.Failed(
                    VaultHealth.KEYSTORE_MISSING,
                    "Keystore alias still present after delete"
                )
            } else {
                KeyDeleteResult.Deleted
            }
        } catch (e: UnrecoverableKeyException) {
            KeyDeleteResult.Failed(VaultHealth.KEY_INVALIDATED, "Keystore key invalidated")
        } catch (e: ProviderException) {
            KeyDeleteResult.Failed(
                VaultHealth.LOCKED_OR_UNAVAILABLE,
                "Keystore temporarily unavailable"
            )
        } catch (e: Exception) {
            KeyDeleteResult.Failed(
                VaultHealth.LOCKED_OR_UNAVAILABLE,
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
        // Do not setRandomizedEncryptionRequired(false).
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

    /**
     * Maps key access/creation and crypto failures. Does **not** map every Cipher.init
     * failure to KEY_INVALIDATED — only clear invalidation / unrecoverable cases.
     * Genuine GCM tag failures from doFinal → AUTH_TAG_FAILURE.
     */
    private fun mapKeyOrCryptoFailure(e: Exception, encrypting: Boolean): VaultException {
        if (e is VaultException) return e
        val msg = e.message.orEmpty()
        return when {
            e is UnrecoverableKeyException ||
                msg.contains("Key permanently invalidated", ignoreCase = true) ->
                VaultException(VaultHealth.KEY_INVALIDATED, "Keystore key invalidated", e)
            e is ProviderException ||
                msg.contains("KeyStore is not available", ignoreCase = true) ||
                (msg.contains("not initialized", ignoreCase = true) &&
                    msg.contains("KeyStore", ignoreCase = true)) ->
                VaultException(VaultHealth.LOCKED_OR_UNAVAILABLE, "Keystore unavailable", e)
            !encrypting && (
                e is javax.crypto.AEADBadTagException ||
                    msg.contains("MAC", ignoreCase = true) ||
                    msg.contains("tag mismatch", ignoreCase = true) ||
                    msg.contains("AEADBadTag", ignoreCase = true)
                ) ->
                VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed", e)
            encrypting && (
                e is java.security.InvalidKeyException ||
                    msg.contains("KeyStoreException", ignoreCase = true)
                ) ->
                VaultException(VaultHealth.KEYSTORE_MISSING, "Keystore key generation failed", e)
            else ->
                VaultException(
                    VaultHealth.LOCKED_OR_UNAVAILABLE,
                    if (encrypting) "Vault encryption failed" else "Vault decryption failed",
                    e
                )
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "westcurrent.saved_pools.aes.v1"
    }
}
