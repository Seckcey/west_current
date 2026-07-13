package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.crypto.KeyGenerator

class SavedPoolSecurityAndBackupTest {

    @Test
    fun ordinaryPreferences_containNoSecrets_afterSave() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val prefs = InMemoryAppPreferencesStore()
        val repo = DefaultSavedPoolRepository(
            SecretKeyVaultCipher(key), InMemoryVaultFileStore(), prefs
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "SYS-CODE-99", "password-value", "Pool", null,
                PasswordSaveDecision.STORE_NEW
            )
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "GW", "192.168.44.55", 8080),
                "local-pass", null, PasswordSaveDecision.STORE_NEW
            )
        )
        val joined = prefs.snapshot().entries.joinToString { "${it.key}=${it.value}" }
        assertFalse(joined.contains("SYS-CODE-99"))
        assertFalse(joined.contains("password-value"))
        assertFalse(joined.contains("192.168.44.55"))
        assertFalse(joined.contains("local-pass"))
    }

    @Test
    fun uiSummaries_containNoSecrets() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val repo = DefaultSavedPoolRepository(SecretKeyVaultCipher(key), InMemoryVaultFileStore())
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "SECRETCODE", "hunter2", "Friendly Name", null,
                PasswordSaveDecision.STORE_NEW
            )
        ) as SaveProfileResult.Saved
        assertFalse(s.summary.toString().contains("SECRETCODE"))
        assertFalse(s.summary.toString().contains("hunter2"))
    }

    @Test
    fun secureFile_isUnderNoBackupFilesDir_pattern() {
        val noBackup = File(System.getProperty("java.io.tmpdir"), "wc-no-backup-test")
        noBackup.mkdirs()
        val store = SimulatedAtomicVaultFileStore(noBackup)
        store.writeAtomic(byteArrayOf(1, 2, 3, 4, 5))
        assertTrue(store.exists())
        assertTrue(store.baseFile().name.contains("saved_pools_v1.enc"))
        store.delete()
        noBackup.deleteRecursively()
    }

    @Test
    fun backupRulesXml_excludesVaultFile() {
        val backup = File("src/main/res/xml/backup_rules.xml").readText()
        assertTrue(backup.contains("saved_pools_v1.enc"))
        assertTrue(backup.contains("<exclude"))
        val extraction = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(extraction.contains("saved_pools_v1.enc"))
        assertTrue(extraction.contains("cloud-backup"))
        assertTrue(extraction.contains("device-transfer"))
    }

    @Test
    fun manifest_wiresBackupRules() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }

    @Test
    fun noEncryptedSharedPreferences_orMasterKey_inSource() {
        val root = File("src/main/java")
        val hits = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> f.readText().lineSequence().map { line -> f.name to line } }
            .filter { (_, line) ->
                line.contains("EncryptedSharedPreferences") ||
                    line.contains("MasterKey") ||
                    line.contains("androidx.security.crypto")
            }
            .toList()
        assertTrue("Deprecated encrypted prefs must not be used: $hits", hits.isEmpty())
    }

    @Test
    fun keystoreAlias_isVersioned() {
        assertTrue(AndroidKeystoreVaultCipher.KEY_ALIAS.contains("v1"))
    }

    @Test
    fun reset_removesOnlyVault() = runBlocking {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString("westcurrent.appearance", "dark")
        var keyDeleted = false
        val store = InMemoryVaultFileStore()
        val repo = DefaultSavedPoolRepository(
            SecretKeyVaultCipher(key), store, prefs,
            onKeyReset = {
                keyDeleted = true
                KeyDeleteResult.Deleted
            }
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "C", "p", "N", null, PasswordSaveDecision.STORE_NEW
            )
        )
        assertTrue(repo.resetVault() is VaultResetResult.Success)
        assertTrue(keyDeleted)
        assertFalse(store.exists())
        assertEquals("dark", prefs.getString("westcurrent.appearance"))
    }

    @Test
    fun draftAndProfile_toString_redacted() {
        val draft = SavedPoolDraftFactory.fromRemote(
            "CODECODE", "passpass", "Name", null, PasswordSaveDecision.STORE_NEW
        )
        assertFalse(draft.toString().contains("CODECODE"))
        assertFalse(draft.toString().contains("passpass"))
    }

    private fun assertEquals(expected: String?, actual: String?) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
