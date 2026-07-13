package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking

/**
 * Security surface tests: ordinary prefs, redaction, vault path, backup XML exclusions.
 */
class SavedPoolSecurityAndBackupTest {

    @Test
    fun ordinaryPreferences_containNoSecrets_afterSave() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val prefs = InMemoryAppPreferencesStore()
        val repo = DefaultSavedPoolRepository(
            SecretKeyVaultCipher(key),
            InMemoryVaultFileStore(),
            prefs
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                systemCode = "SYS-CODE-99",
                password = "password-value",
                displayName = "Pool",
                controllerIdentity = null,
                savePassword = true
            )
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                gateway = DiscoveredGateway("g", "GW", "192.168.44.55", 8080),
                password = "local-pass",
                controllerIdentity = null,
                savePassword = true
            )
        )
        val snap = prefs.snapshot()
        val joined = snap.entries.joinToString { "${it.key}=${it.value}" }
        assertFalse(joined.contains("SYS-CODE-99"))
        assertFalse(joined.contains("password-value"))
        assertFalse(joined.contains("192.168.44.55"))
        assertFalse(joined.contains("local-pass"))
        // No digests of secrets should be stored either as convenience history keys
        assertFalse(snap.keys.any { it.contains("system_code", ignoreCase = true) })
        assertFalse(snap.keys.any { it.contains("password", ignoreCase = true) })
    }

    @Test
    fun uiSummaries_containNoSecrets() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val repo = DefaultSavedPoolRepository(
            SecretKeyVaultCipher(key),
            InMemoryVaultFileStore()
        )
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "SECRETCODE", "hunter2", "Friendly Name", null, true
            )
        )
        assertFalse(s.toString().contains("SECRETCODE"))
        assertFalse(s.toString().contains("hunter2"))
        assertTrue(s.displayName == "Friendly Name")
        assertFalse(s.displayName.contains("SECRET"))
    }

    @Test
    fun secureFile_isUnderNoBackupFilesDir_pattern() {
        val noBackup = File(System.getProperty("java.io.tmpdir"), "wc-no-backup-test")
        noBackup.mkdirs()
        val store = AtomicVaultFileStore(noBackup)
        store.writeAtomic(byteArrayOf(1, 2, 3, 4))
        assertTrue(store.exists())
        assertTrue(store.filePathForDiagnostics().contains("saved_pools_v1.enc"))
        assertTrue(store.directoryForDiagnostics().contains("wc-no-backup-test"))
        store.delete()
        noBackup.deleteRecursively()
    }

    @Test
    fun atomicWrite_replacesPriorContent() {
        val dir = File(System.getProperty("java.io.tmpdir"), "wc-atomic-test-${System.nanoTime()}")
        dir.mkdirs()
        val store = AtomicVaultFileStore(dir)
        store.writeAtomic(byteArrayOf(9, 9, 9))
        store.writeAtomic(byteArrayOf(1, 2, 3))
        val read = store.read()!!
        assertTrue(read.contentEquals(byteArrayOf(1, 2, 3)))
        store.delete()
        dir.deleteRecursively()
    }

    @Test
    fun backupRulesXml_excludesVaultFile() {
        val backup = File("src/main/res/xml/backup_rules.xml").readText()
        assertTrue(backup.contains("saved_pools_v1.enc"))
        assertTrue(backup.contains("<exclude"))
        assertTrue(backup.contains("no_backup") || backup.contains("device_file"))

        val extraction = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(extraction.contains("saved_pools_v1.enc"))
        assertTrue(extraction.contains("cloud-backup"))
        assertTrue(extraction.contains("device-transfer"))
        assertTrue(extraction.contains("<exclude"))
    }

    @Test
    fun manifest_wiresBackupRules() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:allowBackup=\"true\""))
    }

    @Test
    fun noEncryptedSharedPreferences_orMasterKey_inSource() {
        val root = File("src/main/java")
        val hits = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { it.readText().lineSequence().map { line -> it.name to line } }
            .filter { (_, line) ->
                line.contains("EncryptedSharedPreferences") ||
                    line.contains("MasterKey") ||
                    line.contains("androidx.security.crypto")
            }
            .toList()
        assertTrue(
            "Deprecated encrypted prefs must not be used: $hits",
            hits.isEmpty()
        )
    }

    @Test
    fun keystoreAlias_isVersioned() {
        assertTrue(AndroidKeystoreVaultCipher.KEY_ALIAS.contains("v1"))
        assertTrue(AndroidKeystoreVaultCipher.KEY_ALIAS.startsWith("westcurrent.saved_pools"))
    }

    @Test
    fun reset_removesOnlyVault() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString("westcurrent.appearance", "dark")
        var keyDeleted = false
        val store = InMemoryVaultFileStore()
        val repo = DefaultSavedPoolRepository(
            SecretKeyVaultCipher(key),
            store,
            prefs,
            onKeyReset = { keyDeleted = true }
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C", "p", "N", null, true)
        )
        repo.resetVault()
        assertTrue(keyDeleted)
        assertFalse(store.exists())
        assertTrue(repo.list().isEmpty())
        // Unrelated prefs retained
        assertTrue(prefs.getString("westcurrent.appearance") == "dark")
    }

    @Test
    fun draftAndProfile_toString_redacted() {
        val draft = SavedPoolDraftFactory.fromRemote(
            "CODECODE", "passpass", "Name", null, true
        )
        assertFalse(draft.toString().contains("CODECODE"))
        assertFalse(draft.toString().contains("passpass"))
        val profile = SavedPoolProfile(
            id = SavedPoolId("x"),
            displayName = "N",
            adapterId = "a",
            controllerIdentity = "id",
            createdAtMs = 1,
            lastSuccessAtMs = 1,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = mutableListOf(
                SavedRoute.ScreenLogicRemote("CODECODE", "passpass", false, false)
            )
        )
        assertFalse(profile.toString().contains("CODECODE"))
        assertFalse(profile.toString().contains("passpass"))
    }
}
