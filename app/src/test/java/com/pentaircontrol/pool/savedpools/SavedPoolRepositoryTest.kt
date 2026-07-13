package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.settings.ControllerTempUnitStore
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.domain.TemperatureUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import javax.crypto.KeyGenerator

class SavedPoolRepositoryTest {

    private lateinit var cipher: VaultCipher
    private lateinit var store: InMemoryVaultFileStore
    private lateinit var prefs: InMemoryAppPreferencesStore
    private lateinit var repo: DefaultSavedPoolRepository

    @Before
    fun setUp() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        cipher = SecretKeyVaultCipher(key)
        store = InMemoryVaultFileStore()
        prefs = InMemoryAppPreferencesStore()
        repo = DefaultSavedPoolRepository(cipher, store, prefs, maxProfiles = 5)
    }

    @Test
    fun onlySuccessfulOptedIn_saves() = runBlocking {
        val draft = SavedPoolDraftFactory.fromRemote(
            systemCode = "AB-CD-EF",
            password = "pw",
            displayName = "Home",
            controllerIdentity = null,
            savePassword = false
        )
        repo.saveAfterSuccessfulConnection(draft)
        assertEquals(1, repo.list().size)
    }

    @Test
    fun saveOff_neverSaves_viaFactoryNotCalled() = runBlocking {
        // Repository only called when save opted in; empty vault
        assertTrue(repo.list().isEmpty())
        assertEquals(VaultHealth.EMPTY, repo.health())
    }

    @Test
    fun passwordOmittedByDefault() = runBlocking {
        val draft = SavedPoolDraftFactory.fromRemote(
            systemCode = "AB-CD-EF",
            password = "secret-pw",
            displayName = "Home",
            controllerIdentity = null,
            savePassword = false
        )
        val summary = repo.saveAfterSuccessfulConnection(draft)
        assertTrue(summary.passwordRequired)
        assertFalse(summary.readyToConnect)
        val loaded = repo.loadConnection(summary.id)
        assertTrue(loaded is SavedPoolConnectionResult.PasswordRequired)
    }

    @Test
    fun rememberPassword_savesAfterSuccess() = runBlocking {
        val draft = SavedPoolDraftFactory.fromRemote(
            systemCode = "AB-CD-EF",
            password = "secret-pw",
            displayName = "Home",
            controllerIdentity = null,
            savePassword = true
        )
        val summary = repo.saveAfterSuccessfulConnection(draft)
        assertFalse(summary.passwordRequired)
        assertTrue(summary.readyToConnect)
        val loaded = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        val target = loaded.connectionTarget as ScreenLogicRemoteTarget
        assertEquals("secret-pw", target.password)
        // Ready target must not leak via toString
        assertFalse(loaded.toString().contains("secret-pw"))
        assertFalse(loaded.toString().contains("AB-CD-EF"))
    }

    @Test
    fun blankPassword_succeeds_recordsNoPasswordRequired() = runBlocking {
        val draft = SavedPoolDraftFactory.fromRemote(
            systemCode = "AB-CD-EF",
            password = "",
            displayName = "Home",
            controllerIdentity = null,
            savePassword = false
        )
        val summary = repo.saveAfterSuccessfulConnection(draft)
        assertFalse(summary.passwordRequired)
        assertTrue(summary.readyToConnect)
        val loaded = repo.loadConnection(summary.id)
        assertTrue(loaded is SavedPoolConnectionResult.Ready)
    }

    @Test
    fun rename_preservesEncryptedRoute() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "CODE01", "pw", "Old", null, savePassword = true
            )
        )
        repo.rename(summary.id, "New Name")
        val list = repo.list()
        assertEquals("New Name", list[0].displayName)
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        assertEquals("pw", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
    }

    @Test
    fun remove_deletesOnlyOneProfile() = runBlocking {
        val a = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("A1", "", "A", null, false)
        )
        val b = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("B2", "", "B", null, false)
        )
        repo.delete(a.id)
        val remaining = repo.list()
        assertEquals(1, remaining.size)
        assertEquals(b.id, remaining[0].id)
    }

    @Test
    fun sameControllerIdentity_mergesLocalAndRemote() = runBlocking {
        val identity = "pentair.screenlogic:controller:42"
        val remote = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("CODE", "pw", "Home", identity, true)
        )
        val local = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                gateway = DiscoveredGateway("g", "GW", "10.0.0.1", 80),
                password = "",
                controllerIdentity = identity,
                savePassword = false,
                displayName = "Home LAN"
            )
        )
        assertEquals(remote.id, local.id)
        assertEquals(1, repo.list().size)
        val summary = repo.list()[0]
        assertTrue(summary.hasLocalRoute)
        assertTrue(summary.hasRemoteRoute)
    }

    @Test
    fun differentControllerIdentities_doNotMerge() = runBlocking {
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C1", "", "One", "id-1", false)
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C2", "", "Two", "id-2", false)
        )
        assertEquals(2, repo.list().size)
    }

    @Test
    fun missingIdentity_remainsSeparate() = runBlocking {
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C1", "", "One", null, false)
        )
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C2", "", "Two", null, false)
        )
        assertEquals(2, repo.list().size)
    }

    @Test
    fun lastSuccess_ordering_deterministic() = runBlocking {
        val older = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C1", "", "Old", null, false, timestampMs = 100)
        )
        val newer = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C2", "", "New", null, false, timestampMs = 200)
        )
        val list = repo.list()
        assertEquals(newer.id, list[0].id)
        assertEquals(older.id, list[1].id)
    }

    @Test
    fun maxProfileCount_dropsOldest() = runBlocking {
        repeat(6) { i ->
            repo.saveAfterSuccessfulConnection(
                SavedPoolDraftFactory.fromRemote(
                    "C$i", "", "P$i", "id-$i", false, timestampMs = i.toLong()
                )
            )
        }
        val list = repo.list()
        assertEquals(5, list.size)
        assertFalse(list.any { it.displayName == "P0" })
    }

    @Test
    fun concurrentSaves_doNotCorruptVault() = runBlocking {
        val jobs = (0 until 10).map { i ->
            async {
                repo.saveAfterSuccessfulConnection(
                    SavedPoolDraftFactory.fromRemote(
                        "CODE$i", "", "P$i", "ctrl-$i", false, timestampMs = i.toLong()
                    )
                )
            }
        }
        jobs.awaitAll()
        // maxProfiles=5 so at most 5 remain, vault still readable
        val list = repo.list()
        assertTrue(list.size in 1..5)
        assertEquals(VaultHealth.AVAILABLE, repo.health())
    }

    @Test
    fun failedDecrypt_doesNotOverwriteVault() = runBlocking {
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("KEEP", "pw", "Keep", null, true)
        )
        val goodEnvelope = store.read()!!
        // Install a broken cipher that always fails decrypt
        val broken = object : VaultCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = cipher.encrypt(plaintext)
            override fun decrypt(envelope: ByteArray): ByteArray {
                throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "auth")
            }
        }
        val brokenRepo = DefaultSavedPoolRepository(broken, store, prefs)
        try {
            brokenRepo.list()
            fail("expected vault exception")
        } catch (e: VaultException) {
            assertEquals(VaultHealth.AUTH_TAG_FAILURE, e.health)
        }
        // Prior vault bytes untouched
        assertArrayEquals(goodEnvelope, store.read()!!)
    }

    @Test
    fun delete_clearsControllerTempUnitWhenIdentityKnown() = runBlocking {
        val identity = "pentair.screenlogic:controller:99"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C", "", "X", identity, false)
        )
        assertNotNull(ControllerTempUnitStore.load(prefs, identity))
        repo.delete(summary.id)
        assertNull(ControllerTempUnitStore.load(prefs, identity))
    }

    @Test
    fun resetVault_clearsProfilesAndKeyCallback() = runBlocking {
        var keyReset = false
        val r = DefaultSavedPoolRepository(cipher, store, prefs, onKeyReset = { keyReset = true })
        r.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C", "", "X", null, false)
        )
        r.resetVault()
        assertTrue(keyReset)
        assertTrue(r.list().isEmpty())
        assertFalse(store.exists())
    }

    @Test
    fun updatePasswordAfterSuccess() = runBlocking {
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("C", "old", "X", null, savePassword = false)
        )
        assertTrue(s.passwordRequired)
        repo.updatePasswordAfterSuccess(
            s.id, SavedRouteKind.SCREENLOGIC_REMOTE, "new-pw", rememberPassword = true
        )
        val ready = repo.loadConnection(s.id) as SavedPoolConnectionResult.Ready
        assertEquals("new-pw", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
    }

    @Test
    fun localRoute_loadConnection_buildsTarget() = runBlocking {
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "Label", "192.168.1.20", 80),
                password = "",
                controllerIdentity = null,
                savePassword = false
            )
        )
        val ready = repo.loadConnection(s.id) as SavedPoolConnectionResult.Ready
        val local = ready.connectionTarget as ScreenLogicLocalTarget
        assertEquals("192.168.1.20", local.gateway.address)
        assertEquals(80, local.gateway.port)
    }

    @Test
    fun summary_containsNoSecrets() = runBlocking {
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "TOP-SECRET", "hunter2", "My Pool", null, true
            )
        )
        val text = s.toString()
        assertFalse(text.contains("TOP-SECRET"))
        assertFalse(text.contains("hunter2"))
        assertTrue(text.contains("My Pool"))
    }

    @Test
    fun ordinaryPreferences_containNoSecretsAfterSave() = runBlocking {
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "SYS-CODE", "the-password", "Pool", null, true
            )
        )
        val snap = prefs.snapshot()
        assertTrue(snap.isEmpty() || snap.values.none {
            it.contains("SYS-CODE") || it.contains("the-password")
        })
        // Vault is not in preferences
        assertNull(prefs.getString("saved_pools"))
        assertNull(prefs.getString("westcurrent.last_system_code"))
    }

    @Test
    fun updateLocalAddress_identityMismatch_refuses() = runBlocking {
        val s = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "L", "10.0.0.1", 80),
                "",
                controllerIdentity = "ctrl-A",
                savePassword = false
            )
        )
        repo.updateLocalAddress(s.id, "10.0.0.2", 80, "Other", controllerIdentity = "ctrl-B")
        val ready = repo.loadConnection(s.id) as SavedPoolConnectionResult.Ready
        val local = ready.connectionTarget as ScreenLogicLocalTarget
        // Address must remain original
        assertEquals("10.0.0.1", local.gateway.address)
    }

    @Test
    fun vaultException_toString_hasNoSecrets() {
        val ex = VaultException(VaultHealth.AUTH_TAG_FAILURE, "Vault authentication failed")
        assertFalse(ex.toString().contains("password"))
        assertTrue(ex.toString().contains("AUTH_TAG_FAILURE"))
    }

    private fun assertArrayEquals(a: ByteArray, b: ByteArray) {
        assertEquals(a.size, b.size)
        for (i in a.indices) assertEquals(a[i], b[i])
    }
}
