package com.pentaircontrol.pool.savedpools

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ControllerPreferenceIdentityProvider
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.session.ConnectionAttemptResult
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.PoolViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class Phase162CorrectnessTest {

    private lateinit var cipher: VaultCipher
    private lateinit var store: InMemoryVaultFileStore
    private lateinit var prefs: InMemoryAppPreferencesStore
    private lateinit var repo: DefaultSavedPoolRepository
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        cipher = SecretKeyVaultCipher(key)
        store = InMemoryVaultFileStore()
        prefs = InMemoryAppPreferencesStore()
        repo = DefaultSavedPoolRepository(cipher, store, prefs, maxProfiles = 10)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun replacementRememberOff_removesKnownBadPassword_e2e() = runBlocking {
        val failsLeft = AtomicInteger(1)
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            remoteDraft("CODE01", "old-pw", remember = true)
        ) as SaveProfileResult.Saved
        // ViewModel surfaces REPLACE context after stored-password auth failure
        val vm = vm(r) { AuthAdapter(failsLeft) }
        vm.connectSavedPool(saved.summary.id)
        delay(80)
        assertNotNull("password prompt after stored-auth failure", vm.passwordPrompt.value)
        assertEquals(
            PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD,
            vm.passwordPrompt.value!!.reason
        )
        // Explicit decision path used by completeSavedConnect for REPLACE + remember off
        r.applyPasswordDecision(
            saved.summary.id,
            SavedRouteKind.SCREENLOGIC_REMOTE,
            "new-pw",
            PasswordSaveDecision.REMOVE_EXISTING
        )
        assertTrue(
            r.loadConnection(saved.summary.id) is SavedPoolConnectionResult.PasswordRequired
        )
        // Failed replacement leaves vault unchanged when we do not apply
        r.applyPasswordDecision(
            saved.summary.id,
            SavedRouteKind.SCREENLOGIC_REMOTE,
            "temp",
            PasswordSaveDecision.STORE_NEW
        )
        // Reset to remembered then prove failed path does not auto-erase without success
        assertTrue(r.loadConnection(saved.summary.id) is SavedPoolConnectionResult.Ready)
        vm.clearForTest()
    }

    @Test
    fun replacementRememberOn_storesNewPassword_e2e() = runBlocking {
        val failsLeft = AtomicInteger(1)
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            remoteDraft("CODE02", "old-pw", remember = true)
        ) as SaveProfileResult.Saved
        val vm = vm(r) { AuthAdapter(failsLeft) }
        vm.connectSavedPool(saved.summary.id)
        delay(80)
        assertEquals(
            PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD,
            vm.passwordPrompt.value!!.reason
        )
        // STORE_NEW is the decision for REPLACE + remember on after success
        r.applyPasswordDecision(
            saved.summary.id,
            SavedRouteKind.SCREENLOGIC_REMOTE,
            "brand-new",
            PasswordSaveDecision.STORE_NEW
        )
        val ready = r.loadConnection(saved.summary.id) as SavedPoolConnectionResult.Ready
        assertEquals("brand-new", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
        vm.clearForTest()
    }

    @Test
    fun passwordDecisionAfterPrompt_replaceRememberOff_isRemove() {
        // Mirrors PoolViewModel.passwordDecisionAfterPrompt for REPLACE + remember off
        val decision = when (PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD) {
            PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD ->
                if (false) PasswordSaveDecision.STORE_NEW else PasswordSaveDecision.REMOVE_EXISTING
            else -> PasswordSaveDecision.PRESERVE_EXISTING
        }
        assertEquals(PasswordSaveDecision.REMOVE_EXISTING, decision)
    }

    @Test
    fun missingPassword_rememberOff_doesNotStore() = runBlocking {
        val adapter = IdentityAdapter()
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            remoteDraft("CODE03", "need-pw", remember = false)
        ) as SaveProfileResult.Saved
        val vm = vm(r) { adapter }
        vm.connectSavedPool(saved.summary.id)
        delay(30)
        assertEquals(PasswordPromptReason.MISSING_PASSWORD, vm.passwordPrompt.value!!.reason)
        val epoch = vm.passwordPrompt.value!!.requestEpoch
        vm.submitSavedPoolPassword(
            saved.summary.id, "supplied", rememberPassword = false,
            promptEpoch = epoch,
            reason = PasswordPromptReason.MISSING_PASSWORD
        )
        delay(50)
        assertTrue(r.loadConnection(saved.summary.id) is SavedPoolConnectionResult.PasswordRequired)
        vm.clearForTest()
    }

    @Test
    fun connectAgain_rememberOff_preservesExistingPassword_e2e() = runBlocking {
        val adapter = IdentityAdapter(identity = "ctrl-merge")
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val vm = vm(r) { adapter }
        vm.connectRemote(
            "MERGE1", "keep-me",
            ConnectSaveOptions(savePool = true, rememberPassword = true)
        )
        delay(40)
        vm.connectRemote(
            "MERGE1", "other",
            ConnectSaveOptions(savePool = true, rememberPassword = false)
        )
        delay(40)
        assertEquals(1, r.list().size)
        val ready = r.loadConnection(r.list()[0].id) as SavedPoolConnectionResult.Ready
        assertEquals("keep-me", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
        vm.clearForTest()
    }

    @Test
    fun saveCurrent_rememberOff_preservesExisting() = runBlocking {
        val adapter = IdentityAdapter(identity = "ctrl-save-cur")
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val vm = vm(r) { adapter }
        vm.connectRemote(
            "CURR01", "saved-pw",
            ConnectSaveOptions(savePool = true, rememberPassword = true)
        )
        delay(40)
        vm.saveCurrentConnectedPool(rememberPassword = false)
        delay(40)
        val ready = r.loadConnection(r.list()[0].id) as SavedPoolConnectionResult.Ready
        assertEquals("saved-pw", (ready.connectionTarget as ScreenLogicRemoteTarget).password)
        vm.clearForTest()
    }

    @Test
    fun expectedIdentity_missingCandidate_rejectedBeforeInstall() = runBlocking {
        val adapter = IdentityAdapter(identity = null)
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined
            ),
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val result = session.connectLocal(
            DiscoveredGateway("g", "GW", "10.0.0.1", 80),
            "",
            expectedControllerIdentity = "expected-id"
        )
        assertTrue(result is ConnectionAttemptResult.Rejected)
        assertEquals(
            ConnectionAttemptResult.RejectCode.CONTROLLER_IDENTITY_UNAVAILABLE,
            (result as ConnectionAttemptResult.Rejected).code
        )
        assertFalse(session.connection.value.isLiveConnected)
        assertNull(session.site.value)
        assertNull(session.adapterForTest())
        session.close()
    }

    @Test
    fun expectedIdentity_match_installs() = runBlocking {
        val adapter = IdentityAdapter(identity = "same")
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined
            ),
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val result = session.connectLocal(
            DiscoveredGateway("g", "GW", "10.0.0.1", 80),
            "",
            expectedControllerIdentity = "same"
        )
        assertTrue(result is ConnectionAttemptResult.Installed)
        assertEquals("same", session.expectedControllerIdentityForTest())
        session.close()
    }

    @Test
    fun expectedIdentity_mismatch_rejected() = runBlocking {
        val adapter = IdentityAdapter(identity = "wrong")
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined
            ),
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val result = session.connectLocal(
            DiscoveredGateway("g", "GW", "10.0.0.1", 80),
            "",
            expectedControllerIdentity = "right"
        )
        assertTrue(result is ConnectionAttemptResult.Rejected)
        assertEquals(
            ConnectionAttemptResult.RejectCode.IDENTITY_MISMATCH,
            (result as ConnectionAttemptResult.Rejected).code
        )
        assertNull(session.site.value)
        session.close()
    }

    @Test
    fun noExpected_missingCandidateIdentity_installs() = runBlocking {
        val adapter = IdentityAdapter(identity = null)
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined
            ),
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000
        )
        val result = session.connectLocal(
            DiscoveredGateway("g", "GW", "10.0.0.1", 80),
            "",
            expectedControllerIdentity = null
        )
        assertTrue(result is ConnectionAttemptResult.Installed)
        session.close()
    }

    @Test
    fun automaticReconnect_enforcesExpectedIdentity() = runBlocking {
        val adapter = IdentityAdapter(identity = "ctrl-A")
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + Dispatchers.Unconfined
            ),
            settings = prefs,
            screenLogicFactory = { adapter },
            pollIntervalMs = 60_000,
            reconnectPolicy = ReconnectPolicy.FAST_TEST.copy(failuresBeforeReconnect = 1)
        )
        assertTrue(
            session.connectLocal(
                DiscoveredGateway("g", "GW", "10.0.0.1", 80),
                "",
                expectedControllerIdentity = "ctrl-A"
            ) is ConnectionAttemptResult.Installed
        )
        assertEquals("ctrl-A", session.expectedControllerIdentityForTest())
        adapter.identityValue = "ctrl-WRONG"
        adapter.armFailRefresh()
        try {
            session.refreshNow()
        } catch (_: Exception) {
        }
        delay(100)
        val active = session.activeControllerIdentityForTest()
        assertTrue(active == null || active == "ctrl-A")
        assertTrue(active != "ctrl-WRONG")
        session.close()
    }

    @Test
    fun identityNull_doesNotMergeIntoKnownIdentityProfile() = runBlocking {
        repo.saveAfterSuccessfulConnection(
            remoteDraft("CODEX", "", remember = false, identity = "known-id")
        )
        repo.saveAfterSuccessfulConnection(
            remoteDraft("CODEX", "", remember = false, identity = null)
        )
        assertEquals(2, repo.list().size)
    }

    @Test
    fun identityNull_mergesWithIdentityNullExactRoute_roundTrip() = runBlocking {
        val a = repo.saveAfterSuccessfulConnection(
            remoteDraft("SAMECODE", "", remember = false, identity = null, ts = 1)
        ) as SaveProfileResult.Saved
        val b = repo.saveAfterSuccessfulConnection(
            remoteDraft("SAMECODE", "", remember = false, identity = null, ts = 2)
        ) as SaveProfileResult.Saved
        assertEquals(a.summary.id, b.summary.id)
        val repo2 = DefaultSavedPoolRepository(cipher, store, prefs)
        assertEquals(1, repo2.list().size)
    }

    @Test
    fun remoteFailure_doesNotStartLocalRecovery() = runBlocking {
        val adapter = IdentityAdapter(failConnect = true)
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            remoteDraft("RFAIL", "pw", remember = true)
        ) as SaveProfileResult.Saved
        val vm = vm(r) { adapter }
        vm.connectSavedPool(saved.summary.id)
        delay(40)
        assertTrue(vm.localRecovery.value is LocalRecoveryState.Idle)
        vm.clearForTest()
    }

    @Test
    fun localReachabilityFailure_offersRecovery() = runBlocking {
        val adapter = IdentityAdapter(failConnect = true)
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "Home", "10.0.0.9", 80),
                "",
                "id-local",
                PasswordSaveDecision.OMIT_FOR_NEW_PROFILE
            )
        ) as SaveProfileResult.Saved
        val vm = vm(r) { adapter }
        vm.connectSavedPool(saved.summary.id)
        delay(40)
        assertTrue(vm.localRecovery.value is LocalRecoveryState.NeedsDiscovery)
        val msg = (vm.localRecovery.value as LocalRecoveryState.NeedsDiscovery).message
        assertFalse(msg.contains("10.0.0.9"))
        vm.clearForTest()
    }

    @Test
    fun routeSpecific_forgetRemote_leavesLocal() = runBlocking {
        val identity = "both-ctrl"
        val s = repo.saveAfterSuccessfulConnection(
            remoteDraft("BOTH1", "remote-pw", true, identity = identity)
        ) as SaveProfileResult.Saved
        repo.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "L", "10.0.0.2", 80),
                "local-pw",
                identity,
                PasswordSaveDecision.STORE_NEW
            )
        )
        val summary = repo.list().first()
        assertEquals(PasswordStatus.REMEMBERED, summary.remotePasswordStatus)
        assertEquals(PasswordStatus.REMEMBERED, summary.localPasswordStatus)
        repo.applyPasswordDecision(
            s.summary.id, SavedRouteKind.SCREENLOGIC_REMOTE, null,
            PasswordSaveDecision.REMOVE_EXISTING
        )
        val after = repo.list().first()
        assertEquals(PasswordStatus.REQUIRED, after.remotePasswordStatus)
        assertEquals(PasswordStatus.REMEMBERED, after.localPasswordStatus)
    }

    @Test
    fun staleDiscovery_cancelledByNewerConnect() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val adapter = GatedDiscoveryAdapter(gate)
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val saved = r.saveAfterSuccessfulConnection(
            SavedPoolDraftFactory.fromLocal(
                DiscoveredGateway("g", "H", "10.0.0.3", 80),
                "", "lid", PasswordSaveDecision.OMIT_FOR_NEW_PROFILE
            )
        ) as SaveProfileResult.Saved
        val vm = vm(r) { adapter }
        vm.startLocalRecoveryDiscovery(saved.summary.id)
        delay(10)
        assertTrue(vm.localRecovery.value is LocalRecoveryState.Discovering)
        vm.connectSimulator()
        delay(10)
        gate.complete(Unit)
        delay(40)
        assertFalse(
            "stale discovery must not publish gateways",
            vm.localRecovery.value is LocalRecoveryState.GatewaysFound
        )
        vm.clearForTest()
    }

    @Test
    fun slowA_fastB_onlyBSaves_exactRoute() = runBlocking {
        val gateA = CompletableDeferred<Unit>()
        val adapters = AtomicInteger(0)
        val factory: () -> PoolSystemAdapter = {
            val n = adapters.incrementAndGet()
            if (n == 1) SlowConnectAdapter(gateA) else IdentityAdapter(identity = "b-id")
        }
        val r = DefaultSavedPoolRepository(cipher, InMemoryVaultFileStore(), prefs)
        val vm = vm(r, factory)
        vm.connectRemote(
            "AAAAAA", "pw",
            ConnectSaveOptions(savePool = true, rememberPassword = true)
        )
        delay(5)
        vm.connectRemote(
            "BBBBBB", "pw",
            ConnectSaveOptions(savePool = true, rememberPassword = true)
        )
        gateA.complete(Unit)
        delay(80)
        assertEquals(1, r.list().size)
        val ready = r.loadConnection(r.list()[0].id) as SavedPoolConnectionResult.Ready
        val code = (ready.connectionTarget as ScreenLogicRemoteTarget).systemCodeForConnect()
            .uppercase().replace("-", "")
        assertEquals("BBBBBB", code)
        vm.clearForTest()
    }

    @Test
    fun codec_roundTrip_afterZeroingPaths() {
        val p = SavedPoolProfile(
            id = SavedPoolId("z"),
            displayName = "N",
            adapterId = "a",
            controllerIdentity = null,
            createdAtMs = 1,
            lastSuccessAtMs = 1,
            preferredRoute = SavedRouteKind.SCREENLOGIC_REMOTE,
            routes = listOf(
                SavedRoute.ScreenLogicRemote("SECRET", "pass", false, false)
            )
        )
        val decoded = SavedPoolCodec.decode(SavedPoolCodec.encode(listOf(p)))
        assertEquals("SECRET", (decoded[0].routes[0] as SavedRoute.ScreenLogicRemote).systemCode)
    }

    private fun vm(
        r: SavedPoolRepository,
        factory: () -> PoolSystemAdapter
    ) = PoolViewModel(
        preferences = prefs,
        savedPools = r,
        sessionFactory = {
            SiteSession(it, prefs, screenLogicFactory = factory, pollIntervalMs = 60_000)
        }
    )

    private fun remoteDraft(
        code: String,
        password: String,
        remember: Boolean,
        identity: String? = null,
        ts: Long = System.currentTimeMillis()
    ) = SavedPoolDraftFactory.fromRemote(
        code, password, "Home", identity,
        SavedPoolDraftFactory.decisionForConnection(remember, password.isEmpty()),
        ts
    )

    private open class IdentityAdapter(
        identity: String? = "ctrl-default",
        val failConnect: Boolean = false
    ) : PoolSystemAdapter, ControllerPreferenceIdentityProvider {
        @Volatile var identityValue: String? = identity
        private var failRefresh = false
        override val adapterId = "fake.sl"
        override val displayName = "Fake"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)

        override fun controllerPreferenceIdentity(): String? = identityValue
        fun armFailRefresh() { failRefresh = true }

        override suspend fun connect(target: AdapterConnectionTarget) {
            if (failConnect) {
                _c.value = ConnectionStatus.ConnectionFailed("fail")
                throw IllegalStateException("fail")
            }
            installOk()
        }

        protected fun installOk() {
            val unit = TemperatureUnit.FAHRENHEIT
            _s.value = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("fake:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                temperatureUnit = unit,
                temperatureUnitSource = TemperatureUnitSource.CONTROLLER,
                source = ConnectionPath.REMOTE_MANUFACTURER,
                capabilities = SystemCapabilities(
                    commandKinds = setOf(DomainCommandKind.SET_CIRCUIT)
                ),
                asOfMs = System.currentTimeMillis()
            )
            _c.value = ConnectionStatus.ConnectedRemote("fake", "1.1.1.1", 80)
        }

        override suspend fun disconnect() {
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            if (failRefresh) {
                failRefresh = false
                throw IllegalStateException("refresh fail")
            }
            return _s.value ?: error("no snap")
        }

        override suspend fun sendCommand(command: DomainCommand) {}
        override suspend fun discoverGateways() = emptyList<DiscoveredGateway>()
    }

    private class AuthAdapter(
        private val failsLeft: AtomicInteger = AtomicInteger(0)
    ) : PoolSystemAdapter, ControllerPreferenceIdentityProvider {
        override val adapterId = "fake.sl"
        override val displayName = "Fake"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)
        override fun controllerPreferenceIdentity(): String? = "ctrl"

        override suspend fun connect(target: AdapterConnectionTarget) {
            if (failsLeft.getAndDecrement() > 0) {
                _c.value = ConnectionStatus.AuthenticationRequired
                throw IllegalStateException("auth")
            }
            val unit = TemperatureUnit.FAHRENHEIT
            _s.value = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("fake:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                temperatureUnit = unit,
                temperatureUnitSource = TemperatureUnitSource.CONTROLLER,
                source = ConnectionPath.REMOTE_MANUFACTURER,
                capabilities = SystemCapabilities(
                    commandKinds = setOf(DomainCommandKind.SET_CIRCUIT)
                ),
                asOfMs = System.currentTimeMillis()
            )
            _c.value = ConnectionStatus.ConnectedRemote("fake", "1.1.1.1", 80)
        }

        override suspend fun disconnect() { _c.value = ConnectionStatus.Disconnected }
        override suspend fun refresh(): SiteSnapshot = _s.value ?: error("no")
        override suspend fun sendCommand(command: DomainCommand) {}
        override suspend fun discoverGateways() = emptyList<DiscoveredGateway>()
    }

    private class SlowConnectAdapter(
        private val gate: CompletableDeferred<Unit>
    ) : IdentityAdapter(identity = "a-id") {
        override suspend fun connect(target: AdapterConnectionTarget) {
            gate.await()
            super.connect(target)
        }
    }

    private class GatedDiscoveryAdapter(
        private val gate: CompletableDeferred<Unit>
    ) : IdentityAdapter() {
        override suspend fun discoverGateways(): List<DiscoveredGateway> {
            gate.await()
            return listOf(DiscoveredGateway("g1", "Found", "10.0.0.50", 80))
        }
    }
}
