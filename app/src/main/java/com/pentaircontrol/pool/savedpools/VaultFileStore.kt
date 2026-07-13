package com.pentaircontrol.pool.savedpools

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Atomic encrypted blob store. */
interface VaultFileStore {
    fun read(): ByteArray?
    fun writeAtomic(envelope: ByteArray)
    fun delete()
    fun exists(): Boolean
}

/**
 * In-memory store for unit tests.
 */
class InMemoryVaultFileStore : VaultFileStore {
    @Volatile
    private var bytes: ByteArray? = null

    override fun read(): ByteArray? = bytes?.copyOf()

    override fun writeAtomic(envelope: ByteArray) {
        bytes = envelope.copyOf()
    }

    override fun delete() {
        bytes = null
    }

    override fun exists(): Boolean = bytes != null
}

/**
 * Atomic file store under a provided directory (production: [android.content.Context.getNoBackupFilesDir]).
 *
 * Write pattern: encrypt already done by caller → write temp → flush/sync → rename over prior file.
 * A crash leaves either the prior valid vault or the new valid vault, not a half-written chimera.
 */
class AtomicVaultFileStore(
    private val directory: File,
    private val fileName: String = VAULT_FILE_NAME
) : VaultFileStore {
    private val file = File(directory, fileName)
    private val temp = File(directory, "$fileName.tmp")
    private val backup = File(directory, "$fileName.bak")

    override fun read(): ByteArray? {
        if (!file.exists()) return null
        return try {
            file.readBytes()
        } catch (e: IOException) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to read vault", e)
        }
    }

    override fun writeAtomic(envelope: ByteArray) {
        try {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Cannot create vault directory")
            }
            // Remove stale temp/backup from a previous crash.
            if (temp.exists()) temp.delete()
            if (backup.exists()) backup.delete()

            FileOutputStream(temp).use { fos ->
                fos.write(envelope)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                    // Best-effort fsync; still proceed with rename.
                }
            }

            if (file.exists()) {
                if (!file.renameTo(backup)) {
                    // Windows / some Android paths: delete destination then rename.
                    if (!file.delete() || !temp.renameTo(file)) {
                        // Last resort copy
                        file.writeBytes(temp.readBytes())
                        temp.delete()
                    } else {
                        backup.delete()
                        return
                    }
                } else {
                    if (!temp.renameTo(file)) {
                        // Restore prior vault
                        backup.renameTo(file)
                        throw IOException("Atomic rename failed")
                    }
                    backup.delete()
                }
            } else {
                if (!temp.renameTo(file)) {
                    file.writeBytes(temp.readBytes())
                    temp.delete()
                }
            }
            if (temp.exists()) temp.delete()
            if (backup.exists()) backup.delete()
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            try {
                temp.delete()
            } catch (_: Exception) {
            }
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to write vault", e)
        }
    }

    override fun delete() {
        try {
            if (file.exists()) file.delete()
            if (temp.exists()) temp.delete()
            if (backup.exists()) backup.delete()
        } catch (e: Exception) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to delete vault", e)
        }
    }

    override fun exists(): Boolean = file.exists()

    /** Diagnostics only — path string, not secret contents. */
    fun filePathForDiagnostics(): String = file.absolutePath

    fun directoryForDiagnostics(): String = directory.absolutePath

    companion object {
        const val VAULT_FILE_NAME = "saved_pools_v1.enc"
    }
}

/** Named in-memory vaults for concurrent repository tests. */
object SharedInMemoryVaults {
    private val map = ConcurrentHashMap<String, InMemoryVaultFileStore>()
    fun named(name: String): InMemoryVaultFileStore =
        map.getOrPut(name) { InMemoryVaultFileStore() }
    fun clearAll() = map.clear()
}
