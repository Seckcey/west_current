package com.pentaircontrol.pool.savedpools

import android.content.Context
import com.pentaircontrol.pool.settings.AppPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production wiring for the encrypted saved-pools vault.
 *
 * Vault path: [Context.getNoBackupFilesDir] / [SimulatedAtomicVaultFileStore.VAULT_FILE_NAME]
 * Store: [AndroidAtomicVaultFileStore] (platform AtomicFile)
 * Cipher: Android Keystore AES-256-GCM, alias [AndroidKeystoreVaultCipher.KEY_ALIAS]
 */
object SavedPoolRepositoryFactory {

    fun create(
        context: Context,
        preferences: AppPreferencesStore
    ): ProductionSavedPools {
        val appContext = context.applicationContext
        val cipher = AndroidKeystoreVaultCipher()
        val store = AndroidAtomicVaultFileStore(appContext.noBackupFilesDir)
        val repository = DefaultSavedPoolRepository(
            cipher = cipher,
            store = store,
            preferences = preferences,
            onKeyReset = { cipher.deleteKey() }
        )
        return ProductionSavedPools(
            repository = repository,
            cipher = cipher,
            store = store
        )
    }

    suspend fun <T> onIo(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { block() }
}

class ProductionSavedPools(
    val repository: SavedPoolRepository,
    val cipher: AndroidKeystoreVaultCipher,
    val store: AndroidAtomicVaultFileStore
) {
    fun diagnosticsVaultPathHint(): String =
        "noBackupFilesDir/${SimulatedAtomicVaultFileStore.VAULT_FILE_NAME}"

    fun diagnosticsKeyAlias(): String = AndroidKeystoreVaultCipher.KEY_ALIAS

    fun diagnosticsSecurityLevel(): String = cipher.securityLevelLabel()
}
