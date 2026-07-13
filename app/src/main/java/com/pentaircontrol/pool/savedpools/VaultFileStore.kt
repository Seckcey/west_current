package com.pentaircontrol.pool.savedpools

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Encrypted vault blob store.
 *
 * Production Android uses [AndroidAtomicVaultFileStore] backed by [android.util.AtomicFile].
 * JVM unit tests use [InMemoryVaultFileStore] or [SimulatedAtomicVaultFileStore]
 * (AtomicFile protocol without Android framework).
 */
interface VaultFileStore {
    /**
     * Read encrypted envelope, or null if no vault exists (EMPTY).
     * Zero-length existing vault is CORRUPT, not EMPTY.
     * Oversized files are rejected before full allocation.
     */
    fun read(): ByteArray?

    fun writeAtomic(envelope: ByteArray)

    /**
     * Delete vault base/new files. Must throw [VaultException] on failure
     * rather than silently reporting success.
     */
    fun delete()

    fun exists(): Boolean
}

/** In-memory store for unit tests. */
class InMemoryVaultFileStore : VaultFileStore {
    @Volatile
    private var bytes: ByteArray? = null

    override fun read(): ByteArray? {
        val b = bytes ?: return null
        if (b.isEmpty()) {
            throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
        }
        if (b.size > MAX_ENVELOPE_BYTES) {
            throw VaultException(VaultHealth.CORRUPT, "Vault exceeds size limit")
        }
        return b.copyOf()
    }

    override fun writeAtomic(envelope: ByteArray) {
        if (envelope.size > MAX_ENVELOPE_BYTES) {
            throw VaultException(VaultHealth.CORRUPT, "Envelope exceeds size limit")
        }
        bytes = envelope.copyOf()
    }

    override fun delete() {
        bytes = null
    }

    override fun exists(): Boolean = bytes != null

    /** Test seam: corrupt in place without going through writeAtomic. */
    fun corruptInPlace(data: ByteArray) {
        bytes = data.copyOf()
    }

    companion object {
        const val MAX_ENVELOPE_BYTES: Int = 600_000
    }
}

/**
 * Pure-Kotlin simulation of Android [android.util.AtomicFile] for JVM tests.
 *
 * Protocol:
 * - Base file holds committed content
 * - Write opens `name.new`, writes fully, then renames to base (commit)
 * - failWrite deletes the `.new` file and leaves base intact
 * - openRead prefers base; recovers if only `.new` exists from interrupted prior write
 */
class SimulatedAtomicVaultFileStore(
    private val directory: File,
    private val fileName: String = VAULT_FILE_NAME,
    private val fault: FaultInjection = FaultInjection()
) : VaultFileStore {

    private val base = File(directory, fileName)
    private val neu = File(directory, "$fileName.new")

    class FaultInjection {
        @Volatile var failBeforeCommit: Boolean = false
        @Volatile var failWhileWriting: Boolean = false
        @Volatile var failDelete: Boolean = false
        @Volatile var cancelBeforeCommit: Boolean = false
        val writeAttempts = AtomicInteger(0)
        val commits = AtomicInteger(0)
    }

    override fun exists(): Boolean = base.exists() || neu.exists()

    override fun read(): ByteArray? {
        // AtomicFile-style: if base missing but .new exists, treat carefully.
        if (!base.exists() && !neu.exists()) return null
        val source = when {
            base.exists() -> base
            neu.exists() -> neu // interrupted prior write: AtomicFile openRead may use leftover
            else -> return null
        }
        val size = source.length()
        if (size == 0L && source.exists()) {
            throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
        }
        if (size > InMemoryVaultFileStore.MAX_ENVELOPE_BYTES) {
            throw VaultException(VaultHealth.CORRUPT, "Vault exceeds size limit")
        }
        return try {
            FileInputStream(source).use { it.readBytes() }.also { bytes ->
                if (bytes.isEmpty()) {
                    throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
                }
            }
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to read vault", e)
        }
    }

    override fun writeAtomic(envelope: ByteArray) {
        if (envelope.size > InMemoryVaultFileStore.MAX_ENVELOPE_BYTES) {
            throw VaultException(VaultHealth.CORRUPT, "Envelope exceeds size limit")
        }
        fault.writeAttempts.incrementAndGet()
        try {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Cannot create vault directory")
            }
            if (fault.failBeforeCommit) {
                // Simulate crash before any durable write of .new
                throw IOException("injected failure before commit")
            }
            FileOutputStream(neu).use { fos ->
                if (fault.failWhileWriting) {
                    fos.write(envelope, 0, minOf(4, envelope.size))
                    throw IOException("injected failure while writing")
                }
                fos.write(envelope)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
                }
            }
            if (fault.cancelBeforeCommit) {
                // Leave .new in place; do not rename — mimics cancelled finishWrite
                throw IOException("injected cancel before commit")
            }
            // Commit: replace base with .new (AtomicFile.finishWrite)
            if (base.exists() && !base.delete()) {
                throw IOException("Cannot replace base vault")
            }
            if (!neu.renameTo(base)) {
                // copy fallback only for .new → base on Windows; never writeBytes over live base first
                FileOutputStream(base).use { it.write(neu.readBytes()) }
                neu.delete()
            }
            fault.commits.incrementAndGet()
        } catch (e: VaultException) {
            failWriteCleanup()
            throw e
        } catch (e: Exception) {
            failWriteCleanup()
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to write vault", e)
        }
    }

    private fun failWriteCleanup() {
        try {
            if (neu.exists()) neu.delete()
        } catch (_: Exception) {
        }
    }

    override fun delete() {
        try {
            if (fault.failDelete) {
                throw IOException("injected delete failure")
            }
            val baseDeleted = !base.exists() || base.delete()
            val newDeleted = !neu.exists() || neu.delete()
            if (!baseDeleted || !newDeleted) {
                throw VaultException(VaultHealth.IO_FAILURE, "Failed to delete vault files")
            }
            if (base.exists() || neu.exists()) {
                throw VaultException(VaultHealth.IO_FAILURE, "Vault files still present after delete")
            }
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to delete vault", e)
        }
    }

    fun baseFile(): File = base
    fun newFile(): File = neu

    companion object {
        const val VAULT_FILE_NAME = "saved_pools_v1.enc"
    }
}

/**
 * Production vault store using Android [android.util.AtomicFile].
 *
 * - [android.util.AtomicFile.startWrite] / write complete envelope / [android.util.AtomicFile.finishWrite]
 * - [android.util.AtomicFile.failWrite] on any failure
 * - No [File.writeBytes] fallback over the live vault path
 */
class AndroidAtomicVaultFileStore(
    private val directory: File,
    private val fileName: String = SimulatedAtomicVaultFileStore.VAULT_FILE_NAME
) : VaultFileStore {
    private val atomicFile: android.util.AtomicFile by lazy {
        if (!directory.exists()) directory.mkdirs()
        android.util.AtomicFile(File(directory, fileName))
    }

    /**
     * Safe probe only — must not bypass [read]'s AtomicFile recovery path.
     * Prefer calling [read] and treating null as empty.
     */
    override fun exists(): Boolean {
        return try {
            atomicFile.openRead().use { true }
        } catch (_: java.io.FileNotFoundException) {
            false
        } catch (_: Exception) {
            // Unknown — let read() classify
            true
        }
    }

    /**
     * Read only through [android.util.AtomicFile.openRead] recovery API.
     * Do not trust [android.util.AtomicFile.getBaseFile] size/existence before open.
     */
    override fun read(): ByteArray? {
        return try {
            atomicFile.openRead().use { input ->
                // Prefer channel size when available; else stream-available upper bound.
                val sizeLong = try {
                    input.channel?.size() ?: -1L
                } catch (_: Exception) {
                    -1L
                }
                if (sizeLong == 0L) {
                    throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
                }
                if (sizeLong > InMemoryVaultFileStore.MAX_ENVELOPE_BYTES) {
                    throw VaultException(VaultHealth.CORRUPT, "Vault exceeds size limit")
                }
                if (sizeLong > 0) {
                    val out = ByteArray(sizeLong.toInt())
                    var off = 0
                    while (off < out.size) {
                        val n = input.read(out, off, out.size - off)
                        if (n < 0) break
                        off += n
                    }
                    if (off == 0) {
                        throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
                    }
                    if (off != out.size) {
                        throw VaultException(VaultHealth.CORRUPT, "Unexpected vault truncation")
                    }
                    return@use out
                }
                // Unknown size: read with growth cap
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8_192)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    total += n
                    if (total > InMemoryVaultFileStore.MAX_ENVELOPE_BYTES) {
                        throw VaultException(VaultHealth.CORRUPT, "Vault exceeds size limit")
                    }
                    buf.write(chunk, 0, n)
                }
                val out = buf.toByteArray()
                if (out.isEmpty()) {
                    throw VaultException(VaultHealth.CORRUPT, "Zero-byte vault")
                }
                out
            }
        } catch (e: java.io.FileNotFoundException) {
            null // no committed vault
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to read vault", e)
        }
    }

    override fun writeAtomic(envelope: ByteArray) {
        if (envelope.size > InMemoryVaultFileStore.MAX_ENVELOPE_BYTES) {
            throw VaultException(VaultHealth.CORRUPT, "Envelope exceeds size limit")
        }
        var stream: FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            stream.write(envelope)
            stream.flush()
            atomicFile.finishWrite(stream)
            stream = null
        } catch (e: Exception) {
            if (stream != null) {
                try {
                    atomicFile.failWrite(stream)
                } catch (_: Exception) {
                }
            }
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to write vault", e)
        }
    }

    override fun delete() {
        try {
            atomicFile.delete()
            if (atomicFile.baseFile.exists()) {
                throw VaultException(VaultHealth.IO_FAILURE, "Vault base still present after delete")
            }
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultHealth.IO_FAILURE, "Failed to delete vault", e)
        }
    }

    fun filePathForDiagnostics(): String = atomicFile.baseFile.absolutePath
    fun directoryForDiagnostics(): String = directory.absolutePath
}

/** Named in-memory vaults for concurrent repository tests. */
object SharedInMemoryVaults {
    private val map = ConcurrentHashMap<String, InMemoryVaultFileStore>()
    fun named(name: String): InMemoryVaultFileStore =
        map.getOrPut(name) { InMemoryVaultFileStore() }
    fun clearAll() = map.clear()
}

/** @deprecated Use [AndroidAtomicVaultFileStore] or [SimulatedAtomicVaultFileStore]. */
typealias AtomicVaultFileStore = AndroidAtomicVaultFileStore
