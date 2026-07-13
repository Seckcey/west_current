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
        val r = repo.saveAfterSuccessfulConnection(draft("AB-CD-EF", "pw", false))
        assertTrue(r is SaveProfileResult.Saved)
        assertEquals(1, repo.list().size)
    }

    @Test
    fun passwordOmittedByDefault() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(draft("AB-CD-EF", "secret-pw", false))
            as SaveProfileResult.Saved
        assertTrue(r.summary.passwordRequired)
        assertFalse(r.summary.readyToConnect)
        assertTrue(repo.loadConnection(r.summary.id) is SavedPoolConnectionResult.PasswordRequired)
    }

    @Test
    fun rememberPassword_savesAfterSuccess() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(draft("AB-CD-EF", "secret-pw", true))
            as SaveProfileResult.Saved
        assertFalse(r.summary.passwordRequired)
        val loaded = repo.loadConnection(r.summary.id) as SavedPoolConnectionResult.Ready
        assertEquals("secret-pw", (loaded.connectionTarget as ScreenLogicRemoteTarget).password)
        assertFalse(loaded.toString().contains("secret-pw"))
    }

    @Test
    fun blankPassword_succeeds_recordsNoPasswordRequired() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(draft("AB-CD-EF", "", false))
            as SaveProfileResult.Saved
        assertFalse(r.summary.passwordRequired)
        assertTrue(repo.loadConnection(r.summary.id) is SavedPoolConnectionResult.Ready)
    }

    @Test
    fun rename_preservesEncryptedRoute() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(draft("CODE01", "pw", true))
            as SaveProfileResult.Saved
        repo.rename(r.summary.id, "New Name")
        assertEquals("New Name", repo.list()[0].displayName)
        val ready = repo.loadConnection(r.summary.id) as SavedPoolConnectionResult.Ready
        assertEquals("pw", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
    }

    @Test
    fun remove_deletesOnlyOneProfile() = runBlocking {
        val a = repo.saveAfterSuccessfulConnection(draft("A1", "", false, name = "A"))
            as SaveProfileResult.Saved
        val b = repo.saveAfterSuccessfulConnection(draft("B2", "", false, name = "B"))
            as SaveProfileResult.Saved
        repo.delete(a.summary.id)
        assertEquals(1, repo.list().size)
        assertEquals(b.summary.id, repo.list()[0].id)
    }

    @Test
    fun sameControllerIdentity_mergesLocalAndRemote() = runBlocking {
        val identity = "pentair.screenlogic:controller:42"
        val remote = repo.saveAfterSuccessfulConnection(
            draft("CODE", "pw", true, identity = identity)
        ) as SaveProfileResult.Saved
        val local = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "GW", "10.0.0.1", 80),
                "",
                identity,
                PasswordSaveDecision.OMIT_FOR_NEW_PROFILE,
                displayName = "Home LAN"
            )
        ) as SaveProfileResult.Saved
        assertEquals(remote.summary.id, local.summary.id)
        assertEquals(1, repo.list().size)
        assertTrue(repo.list()[0].hasLocalRoute)
        assertTrue(repo.list()[0].hasRemoteRoute)
    }

    @Test
    fun differentControllerIdentities_doNotMerge() = runBlocking {
        repo.saveAfterSuccessfulConnection(draft("C1", "", false, identity = "id-1"))
        repo.saveAfterSuccessfulConnection(draft("C2", "", false, identity = "id-2"))
        assertEquals(2, repo.list().size)
    }

    @Test
    fun missingIdentity_remainsSeparate_unlessExactRoute() = runBlocking {
        repo.saveAfterSuccessfulConnection(draft("C1", "", false))
        repo.saveAfterSuccessfulConnection(draft("C2", "", false))
        assertEquals(2, repo.list().size)
    }

    @Test
    fun lastSuccess_ordering_deterministic() = runBlocking {
        val older = repo.saveAfterSuccessfulConnection(
            draft("C1", "", false, name = "Old", ts = 100)
        ) as SaveProfileResult.Saved
        val newer = repo.saveAfterSuccessfulConnection(
            draft("C2", "", false, name = "New", ts = 200)
        ) as SaveProfileResult.Saved
        val list = repo.list()
        assertEquals(newer.summary.id, list[0].id)
        assertEquals(older.summary.id, list[1].id)
    }

    @Test
    fun maxProfileCount_rejectsNew() = runBlocking {
        repeat(5) { i ->
            repo.saveAfterSuccessfulConnection(
                draft("C$i", "", false, name = "P$i", identity = "id-$i", ts = i.toLong())
            )
        }
        val r = repo.saveAfterSuccessfulConnection(
            draft("CX", "", false, name = "Extra", identity = "id-x", ts = 99)
        )
        assertTrue(r is SaveProfileResult.ProfileLimitReached)
        assertEquals(5, repo.list().size)
    }

    @Test
    fun concurrentSaves_doNotCorruptVault() = runBlocking {
        val jobs = (0 until 10).map { i ->
            async {
                repo.saveAfterSuccessfulConnection(
                    draft("CODE$i", "", false, name = "P$i", identity = "ctrl-$i", ts = i.toLong())
                )
            }
        }
        jobs.awaitAll()
        val list = repo.list()
        assertTrue(list.size in 1..5)
        assertEquals(VaultHealth.AVAILABLE, repo.health())
    }

    @Test
    fun failedDecrypt_doesNotOverwriteVault() = runBlocking {
        repo.saveAfterSuccessfulConnection(draft("KEEP", "pw", true))
        val goodEnvelope = store.read()!!
        val broken = object : VaultCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray = cipher.encrypt(plaintext)
            override fun decrypt(envelope: ByteArray): ByteArray {
                throw VaultException(VaultHealth.AUTH_TAG_FAILURE, "auth")
            }
        }
        val brokenRepo = DefaultSavedPoolRepository(broken, store, prefs)
        try {
            brokenRepo.list()
            fail("expected")
        } catch (e: VaultException) {
            assertEquals(VaultHealth.AUTH_TAG_FAILURE, e.health)
        }
        assertTrue(goodEnvelope.contentEquals(store.read()!!))
    }

    @Test
    fun delete_clearsControllerTempUnitWhenIdentityKnownAndUnshared() = runBlocking {
        val identity = "pentair.screenlogic:controller:99"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)
        val r = repo.saveAfterSuccessfulConnection(
            draft("C", "", false, identity = identity)
        ) as SaveProfileResult.Saved
        assertNotNull(ControllerTempUnitStore.load(prefs, identity))
        repo.delete(r.summary.id)
        assertNull(ControllerTempUnitStore.load(prefs, identity))
    }

    @Test
    fun resetVault_clearsProfilesAndKeyCallback() = runBlocking {
        var keyReset = false
        val r = DefaultSavedPoolRepository(
            cipher, store, prefs,
            onKeyReset = {
                keyReset = true
                KeyDeleteResult.Deleted
            }
        )
        r.saveAfterSuccessfulConnection(draft("C", "", false))
        assertTrue(r.resetVault() is VaultResetResult.Success)
        assertTrue(keyReset)
        assertTrue(r.list().isEmpty())
        assertFalse(store.exists())
    }

    @Test
    fun localRoute_loadConnection_buildsTarget() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "Label", "192.168.1.20", 80),
                "",
                null,
                PasswordSaveDecision.OMIT_FOR_NEW_PROFILE
            )
        ) as SaveProfileResult.Saved
        val ready = repo.loadConnection(r.summary.id) as SavedPoolConnectionResult.Ready
        val local = ready.connectionTarget as ScreenLogicLocalTarget
        assertEquals("192.168.1.20", local.gateway.address)
    }

    @Test
    fun summary_containsNoSecrets() = runBlocking {
        val r = repo.saveAfterSuccessfulConnection(
            draft("TOP-SECRET", "hunter2", true, name = "My Pool")
        ) as SaveProfileResult.Saved
        assertFalse(r.summary.toString().contains("TOP-SECRET"))
        assertFalse(r.summary.toString().contains("hunter2"))
    }

    @Test
    fun ordinaryPreferences_containNoSecretsAfterSave() = runBlocking {
        repo.saveAfterSuccessfulConnection(draft("SYS-CODE", "the-password", true))
        val snap = prefs.snapshot()
        assertTrue(snap.isEmpty() || snap.values.none {
            it.contains("SYS-CODE") || it.contains("the-password")
        })
    }

    private fun draft(
        code: String,
        password: String,
        remember: Boolean,
        name: String = "Home",
        identity: String? = null,
        ts: Long = System.currentTimeMillis()
    ) = SavedPoolDraftFactory.fromRemote(
        code, password, name, identity,
        SavedPoolDraftFactory.decisionForNewProfile(remember, password.isEmpty()),
        ts
    )
}
