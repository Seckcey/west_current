package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.PoolViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import javax.crypto.KeyGenerator

/**
 * Connection behavior for saved-pool reconnect through SiteSession + ViewModel.
 * Proves no second connection engine and no equipment commands on reconnect.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedPoolConnectionBehaviorTest {

    private lateinit var cipher: VaultCipher
    private lateinit var store: InMemoryVaultFileStore
    private lateinit var repo: DefaultSavedPoolRepository
    private lateinit var prefs: InMemoryAppPreferencesStore
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        cipher = SecretKeyVaultCipher(key)
        store = InMemoryVaultFileStore()
        prefs = InMemoryAppPreferencesStore()
        repo = DefaultSavedPoolRepository(cipher, store, prefs)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun oneTapReconnect_usesExistingSiteSession() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "AB-CD-EF", "pw", "Home", null, savePassword = true
            )
        )
        val adapter = RecordingAdapter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        session.connectWithFactory(ready.connectionTarget) { adapter }
        assertTrue(session.connection.value.isLiveConnected)
        assertEquals(1, adapter.connectCount)
        assertEquals(0, adapter.commandCount)
        session.close()
    }

    @Test
    fun missingPassword_producesPasswordRequired() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "AB-CD-EF", "pw", "Home", null, savePassword = false
            )
        )
        val result = repo.loadConnection(summary.id)
        assertTrue(result is SavedPoolConnectionResult.PasswordRequired)
        val pr = result as SavedPoolConnectionResult.PasswordRequired
        assertEquals("Home", pr.displayName)
        assertFalse(pr.toString().contains("AB-CD-EF"))
        assertFalse(pr.toString().contains("pw"))
    }

    @Test
    fun passwordPrompt_doesNotExposeSystemCode() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "TOPSECRET", "pw", "Home", null, savePassword = false
            )
        )
        val result = repo.loadConnection(summary.id) as SavedPoolConnectionResult.PasswordRequired
        val prompt = SavedPoolPasswordPrompt(result.profileId, result.displayName, result.routeKind)
        assertFalse(prompt.toString().contains("TOPSECRET"))
        assertFalse(prompt.toString().contains("pw"))
    }

    @Test
    fun failedReconnect_preservesProfile() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "AB-CD-EF", "pw", "Home", null, savePassword = true, timestampMs = 500
            )
        )
        val lastBefore = repo.list()[0].lastSuccessAtMs
        val adapter = RecordingAdapter(failConnect = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        session.connectWithFactory(ready.connectionTarget) { adapter }
        assertFalse(session.connection.value.isLiveConnected)
        val still = repo.list()
        assertEquals(1, still.size)
        assertEquals(lastBefore, still[0].lastSuccessAtMs)
        session.close()
    }

    @Test
    fun successfulReconnect_updatesLastUsedTime() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote(
                "AB-CD-EF", "", "Home", null, false, timestampMs = 100
            )
        )
        val adapter = RecordingAdapter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        session.connectWithFactory(ready.connectionTarget) { adapter }
        assertTrue(session.connection.value.isLiveConnected)
        repo.recordSuccessfulConnection(summary.id, 9999L)
        assertEquals(9999L, repo.list()[0].lastSuccessAtMs)
        session.close()
    }

    @Test
    fun noEquipmentCommand_duringSavedPoolReconnect() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("AB", "pw", "H", null, true)
        )
        val adapter = RecordingAdapter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        session.connectWithFactory(ready.connectionTarget) { adapter }
        assertEquals(0, adapter.commandCount)
        session.close()
    }

    @Test
    fun disconnect_clearsActiveAdapter() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("AB", "pw", "H", null, true)
        )
        val adapter = RecordingAdapter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val ready = repo.loadConnection(summary.id) as SavedPoolConnectionResult.Ready
        session.connectWithFactory(ready.connectionTarget) { adapter }
        assertTrue(session.connection.value.isLiveConnected)
        session.disconnect()
        assertNull(session.adapterForTest())
        session.close()
    }

    @Test
    fun viewModel_saveOff_doesNotWriteVault() = runBlocking {
        val adapter = RecordingAdapter()
        val vm = PoolViewModel(
            preferences = prefs,
            savedPools = repo,
            sessionFactory = {
                SiteSession(
                    scope = it,
                    settings = prefs,
                    screenLogicFactory = { adapter },
                    pollIntervalMs = 60_000
                )
            }
        )
        delay(20)
        vm.connectRemote("AB-CD-EF", "pw", ConnectSaveOptions(savePool = false))
        delay(50)
        assertTrue(repo.list().isEmpty())
        vm.clearForTest()
    }

    @Test
    fun viewModel_saveOn_writesVaultAfterSuccess() = runBlocking {
        val adapter = RecordingAdapter()
        val vm = PoolViewModel(
            preferences = prefs,
            savedPools = repo,
            sessionFactory = {
                SiteSession(
                    scope = it,
                    settings = prefs,
                    screenLogicFactory = { adapter },
                    pollIntervalMs = 60_000
                )
            }
        )
        delay(20)
        vm.connectRemote(
            "AB-CD-EF",
            "pw",
            ConnectSaveOptions(savePool = true, rememberPassword = false)
        )
        delay(80)
        assertEquals(1, repo.list().size)
        assertTrue(repo.list()[0].passwordRequired)
        assertTrue(prefs.snapshot().values.none {
            it.contains("AB-CD-EF") || it.contains("pw")
        })
        vm.clearForTest()
    }

    @Test
    fun viewModel_passwordRequired_setsPromptWithoutSecrets() = runBlocking {
        val summary = repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromRemote("SECRETCODE", "pw", "Home", null, false)
        )
        val adapter = RecordingAdapter()
        val vm = PoolViewModel(
            preferences = prefs,
            savedPools = repo,
            sessionFactory = {
                SiteSession(
                    scope = it,
                    settings = prefs,
                    screenLogicFactory = { adapter },
                    pollIntervalMs = 60_000
                )
            }
        )
        delay(20)
        vm.connectSavedPool(summary.id)
        delay(50)
        val prompt = vm.passwordPrompt.value
        assertNotNull(prompt)
        assertEquals("Home", prompt!!.displayName)
        assertFalse(prompt.toString().contains("SECRETCODE"))
        assertFalse(vm.connection.value.isLiveConnected)
        vm.clearForTest()
    }

    private class RecordingAdapter(
        val failConnect: Boolean = false,
        val slowConnectMs: Long = 0L
    ) : PoolSystemAdapter {
        override val adapterId = "fake.sl"
        override val displayName = "Fake"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)
        var connectCount = 0
        var commandCount = 0

        override suspend fun connect(target: AdapterConnectionTarget) {
            connectCount++
            if (slowConnectMs > 0) delay(slowConnectMs)
            if (failConnect) {
                _c.value = ConnectionStatus.ConnectionFailed("fail")
                throw IllegalStateException("fail")
            }
            val unit = TemperatureUnit.FAHRENHEIT
            val snap = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("fake:pool"),
                        BodyKind.POOL,
                        "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                airTemp = Temperature(70, unit),
                temperatureUnit = unit,
                temperatureUnitSource = TemperatureUnitSource.CONTROLLER,
                source = ConnectionPath.REMOTE_MANUFACTURER,
                capabilities = SystemCapabilities(
                    commandKinds = setOf(DomainCommandKind.SET_CIRCUIT)
                ),
                asOfMs = System.currentTimeMillis()
            )
            _s.value = snap
            _c.value = ConnectionStatus.ConnectedRemote("fake", "1.1.1.1", 80)
        }

        override suspend fun disconnect() {
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            return _s.value ?: error("no snap")
        }

        override suspend fun sendCommand(command: DomainCommand) {
            commandCount++
        }

        override suspend fun discoverGateways() = emptyList<com.pentaircontrol.pool.domain.DiscoveredGateway>()
    }
}
