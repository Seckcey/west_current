package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.session.ReconnectInstrumentation
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.PoolViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 1.3: lifecycle ownership, production reconnect policy (with fast test inject),
 * unit preservation, credential redaction, and deterministic reconnect assertions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Phase13LifecycleReliabilityTest {

    private fun fastPolicy(
        failuresBefore: Int = 2,
        maxAttempts: Int = 3
    ) = ReconnectPolicy(
        failuresBeforeReconnect = failuresBefore,
        maxAttempts = maxAttempts,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    private fun session(
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        prefs: InMemoryAppPreferencesStore = InMemoryAppPreferencesStore(),
        factory: (() -> PoolSystemAdapter)? = null,
        policy: ReconnectPolicy = fastPolicy(),
        instrumentation: ReconnectInstrumentation = ReconnectInstrumentation(),
        pollMs: Long = 60_000L
    ): SiteSession {
        return SiteSession(
            scope = scope,
            settings = prefs,
            screenLogicFactory = factory ?: { FakeSlAdapter() },
            simulatorFactory = { SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0)) },
            reconnectPolicy = policy,
            instrumentation = instrumentation,
            pollIntervalMs = pollMs
        )
    }

    // ——— Lifecycle ———

    @Test
    fun close_cancelsPolling_disconnectsAdapter_clearsTarget() = runBlocking {
        val adapters = mutableListOf<FakeSlAdapter>()
        val factory = {
            FakeSlAdapter().also { adapters.add(it) }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val s = session(scope = scope, factory = factory, pollMs = 5)
        s.connectWithFactory(SimulatorConnectionTarget(), factory)
        assertTrue(s.isPollingActive())
        assertNotNull(s.activeConnectionTargetForTest())
        val first = adapters.first()
        s.close()
        assertTrue(s.isClosed())
        assertFalse(s.isPollingActive())
        assertFalse(s.isReconnectInFlight())
        assertNull(s.activeConnectionTargetForTest())
        s.awaitCleanupIdle()
        assertTrue(first.disconnectCount >= 1)
        assertEquals(ConnectionStatus.Disconnected, s.connection.value)
        // repeated close safe
        s.close()
        scope.cancel()
    }

    @Test
    fun close_duringReconnect_preventsInstall() = runBlocking {
        val hangConnect = AtomicBoolean(true)
        val installBlocked = AtomicBoolean(false)
        val adapters = mutableListOf<FakeSlAdapter>()
        val factory = {
            FakeSlAdapter(
                connectBlock = {
                    // First connect succeeds; later connects hang until close
                    if (adapters.size > 1) {
                        while (hangConnect.get()) {
                            delay(5)
                        }
                        throw IllegalStateException("aborted")
                    }
                }
            ).also { adapters.add(it) }
        }
        val s = session(
            factory = factory,
            policy = fastPolicy(failuresBefore = 1, maxAttempts = 5),
            pollMs = 60_000
        )
        s.connectWithFactory(SimulatorConnectionTarget(), factory)
        adapters.first().armFailRefresh()
        s.refreshNow()
        // Reconnect should start
        var spins = 0
        while (!s.isReconnectInFlight() && spins < 50) {
            delay(2)
            spins++
        }
        s.close()
        hangConnect.set(false)
        delay(30)
        // After close, no live adapter install from stale job
        assertTrue(s.isClosed())
        assertNull(s.activeConnectionTargetForTest())
        assertFalse(s.connection.value.isLiveConnected)
        installBlocked.set(true)
    }

    @Test
    fun closedSession_rejectsConnectAndCommands() = runBlocking {
        val s = session()
        s.close()
        s.connectSimulator()
        assertTrue(s.connection.value is ConnectionStatus.ConnectionFailed)
        assertTrue((s.connection.value as ConnectionStatus.ConnectionFailed).message.contains("closed", ignoreCase = true))
        val r = s.toggleCircuit(CircuitId("x"), false)
        assertNotNull(r.rejectedReason)
        assertTrue(r.rejectedReason!!.contains("closed", ignoreCase = true))
    }

    @Test
    fun viewModelClear_invokesSessionClose() {
        val prefs = InMemoryAppPreferencesStore()
        val vm = PoolViewModel { scope ->
            SiteSession(scope, prefs, reconnectPolicy = fastPolicy(), pollIntervalMs = 60_000)
        }
        val sess = vm.sessionForTest()
        assertFalse(sess.isClosed())
        vm.clearForTest()
        assertTrue(sess.isClosed())
        assertFalse(sess.isPollingActive())
        assertFalse(sess.isReconnectInFlight())
    }

    // ——— Production policy defaults ———

    @Test
    fun productionPolicy_usesMultiSecondBackoff() {
        val p = ReconnectPolicy.PRODUCTION
        assertEquals(2, p.failuresBeforeReconnect)
        assertEquals(4, p.maxAttempts)
        assertEquals(0L, p.delayBeforeAttempt(0))
        assertEquals(2_000L, p.delayBeforeAttempt(1))
        assertEquals(5_000L, p.delayBeforeAttempt(2))
        assertEquals(10_000L, p.delayBeforeAttempt(3))
        assertTrue(p.delayBeforeAttempt(1) >= 1_000L)
        assertTrue(p.maxBackoffMs >= 10_000L)
    }

    // ——— Reconnect deterministic ———

    @Test
    fun noConcurrentReconnectJobs_maxConcurrentIsOne() = runBlocking {
        val instr = ReconnectInstrumentation()
        val adapters = mutableListOf<FakeSlAdapter>()
        val factory = {
            FakeSlAdapter(slowConnectMs = 40).also { adapters.add(it) }
        }
        val s = session(
            factory = factory,
            policy = fastPolicy(failuresBefore = 1, maxAttempts = 4),
            instrumentation = instr,
            pollMs = 60_000
        )
        s.connectWithFactory(SimulatorConnectionTarget(), factory)
        adapters.first().armFailRefresh()
        // Fire multiple failure signals that would each try to schedule reconnect
        s.refreshNow()
        s.refreshNow()
        s.refreshNow()
        var spins = 0
        while (s.isReconnectInFlight() && spins < 100) {
            delay(5)
            spins++
        }
        delay(20)
        assertEquals(1, instr.maxConcurrentReconnect.get())
        assertTrue(instr.reconnectCycleStarts.get() >= 1)
        // Adapter creations: 1 initial + at most maxAttempts for reconnect
        assertTrue(
            "creations=${instr.adapterCreations.get()}",
            instr.adapterCreations.get() <= 1 + 4
        )
        s.close()
    }

    @Test
    fun reconnectAttemptsBounded_exactAttempts_failedState_preservesSnapshot() = runBlocking {
        val instr = ReconnectInstrumentation()
        val adapters = mutableListOf<FakeSlAdapter>()
        val maxAttempts = 3
        val factory = {
            FakeSlAdapter(
                alwaysFailConnect = adapters.isNotEmpty() // first succeeds, rest fail
            ).also { adapters.add(it) }
        }
        val s = session(
            factory = factory,
            policy = fastPolicy(failuresBefore = 1, maxAttempts = maxAttempts),
            instrumentation = instr,
            pollMs = 60_000
        )
        s.connectWithFactory(SimulatorConnectionTarget(), factory)
        val preserved = s.site.value!!.bodies.first().currentTemp
        val first = adapters.first()
        first.armFailRefresh()
        s.refreshNow()
        var spins = 0
        while ((s.isReconnectInFlight() || s.connection.value is ConnectionStatus.Reconnecting) && spins < 200) {
            delay(5)
            spins++
        }
        delay(20)
        assertEquals(ConnectionStatus.ConnectionFailed::class.java, s.connection.value::class.java)
        assertFalse(s.isReconnectInFlight())
        assertEquals(preserved, s.site.value!!.bodies.first().currentTemp)
        assertEquals(maxAttempts, s.lastAutomaticReconnectAttempts())
        assertTrue(first.disconnectCount >= 1)
        // Every unsuccessful fresh adapter was disconnected
        adapters.drop(1).forEach {
            assertTrue("adapter ${it.id} disconnect=${it.disconnectCount}", it.disconnectCount >= 1)
        }
        assertTrue(s.canRetryConnection.value)
        s.close()
    }

    @Test
    fun explicitRetry_afterExhaustion_reusesTarget_singleFlight() = runBlocking {
        val adapters = mutableListOf<FakeSlAdapter>()
        var allowSuccess = false
        val factory = {
            FakeSlAdapter(
                alwaysFailConnect = adapters.isNotEmpty() && !allowSuccess
            ).also { adapters.add(it) }
        }
        val s = session(
            factory = factory,
            policy = fastPolicy(failuresBefore = 1, maxAttempts = 2),
            pollMs = 60_000
        )
        s.connectWithFactory(SimulatorConnectionTarget(), factory)
        adapters.first().armFailRefresh()
        s.refreshNow()
        var spins = 0
        while (s.isReconnectInFlight() && spins < 100) {
            delay(5)
            spins++
        }
        assertTrue(s.connection.value is ConnectionStatus.ConnectionFailed)
        assertTrue(s.canRetryConnection.value)
        assertNotNull(s.activeConnectionTargetForTest())

        allowSuccess = true
        val ok = s.retryConnection()
        assertTrue(ok)
        assertTrue(s.connection.value.isLiveConnected)
        assertFalse(s.canRetryConnection.value)
        s.close()
    }

    // ——— Temperature unit preservation ———

    @Test
    fun confirmedUnit_survivesReconnect_clearsOnDisconnectAndNewTarget() = runBlocking {
        val adapters = mutableListOf<FakeSlAdapter>()
        val factory = {
            FakeSlAdapter(reportUnknownUnit = true).also { adapters.add(it) }
        }
        val prefs = InMemoryAppPreferencesStore()
        val s = session(factory = factory, prefs = prefs, policy = fastPolicy(failuresBefore = 1), pollMs = 60_000)
        s.connectWithFactory(ScreenLogicRemoteTarget("AB-CD-EF", "secret"), factory)
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)

        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnit.FAHRENHEIT, s.sessionConfirmedTemperatureUnit())

        adapters.first().armFailRefresh()
        s.refreshNow()
        var spins = 0
        while (s.isReconnectInFlight() && spins < 100) {
            delay(5)
            spins++
        }
        // Successful reconnect (default fake succeeds) should reapply unit
        if (s.connection.value.isLiveConnected) {
            assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
            assertEquals(TemperatureUnit.FAHRENHEIT, s.sessionConfirmedTemperatureUnit())
        }
        // Not in preferences
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE))
        assertTrue(prefs.snapshot().values.none { it.contains("secret") })

        s.disconnect()
        assertNull(s.sessionConfirmedTemperatureUnit())
        assertNull(s.activeConnectionTargetForTest())

        // New session / new target starts unknown
        s.connectWithFactory(ScreenLogicRemoteTarget("ZZ-ZZ-ZZ", "other"), factory)
        assertNull(s.sessionConfirmedTemperatureUnit())
        // Fake reports unknown until confirm
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value?.temperatureUnit ?: TemperatureUnit.UNKNOWN)
        s.close()
    }

    @Test
    fun confirmCelsius_updatesSnapshot() = runBlocking {
        val factory = { FakeSlAdapter(reportUnknownUnit = true) }
        val s = session(factory = factory)
        s.connectWithFactory(ScreenLogicLocalTarget(
            DiscoveredGateway("1", "GW", "10.0.0.1", 80)
        ), factory)
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)
        assertTrue(s.site.value!!.bodies.first().currentTemp!!.format().endsWith("°C"))
        s.close()
    }

    // ——— Credential redaction ———

    @Test
    fun localAndRemoteTargets_toString_hidesPassword() {
        val local = ScreenLogicLocalTarget(
            DiscoveredGateway("1", "Pool GW", "192.168.1.9", 80),
            password = "super-secret-pass"
        )
        val remote = ScreenLogicRemoteTarget("A1-B2-C3", password = "hunter2")
        assertFalse(local.toString().contains("super-secret-pass"))
        assertFalse(remote.toString().contains("hunter2"))
        assertTrue(local.toString().contains("***"))
        assertTrue(remote.toString().contains("***"))
        assertFalse(local.displayLabel.contains("super-secret"))
        assertFalse(remote.displayLabel.contains("hunter2"))
    }

    @Test
    fun errorMessages_doNotEmbedPassword() = runBlocking {
        val secret = "do-not-leak-password"
        val factory = {
            FakeSlAdapter(alwaysFailConnect = true, failMessage = "login failed")
        }
        val s = session(factory = factory)
        s.connectWithFactory(ScreenLogicRemoteTarget("AB-CD-EF", secret), factory)
        val msg = when (val c = s.connection.value) {
            is ConnectionStatus.ConnectionFailed -> c.message
            else -> s.lastError.value
        }
        assertNotNull(msg)
        assertFalse(msg!!.contains(secret))
        assertFalse(s.toString().contains(secret))
        s.close()
    }

    @Test
    fun realScreenLogicAdapter_rejectsForeignTargetWithoutNetwork() = runBlocking {
        val adapter = ScreenLogicAdapter()
        var threw = false
        try {
            adapter.connect(SimulatorConnectionTarget("x"))
        } catch (e: IllegalArgumentException) {
            threw = true
            assertFalse(e.message!!.contains("password", ignoreCase = true))
        }
        assertTrue(threw)
        assertTrue(
            adapter.connection.value is ConnectionStatus.ConnectionFailed ||
                adapter.connection.value is ConnectionStatus.Disconnected ||
                adapter.connection.value is ConnectionStatus.Connecting
        )
    }

    // ——— Remote persistence via connectRemote ———

    @Test
    fun connectRemote_doesNotPersistSystemCodeOrPassword() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE, "OLD")
        prefs.putString(AppPreferencesStore.STALE_KEY_REMEMBER_SYSTEM_CODE, "1")
        val secret = "remote-password-xyz"
        val factory = { FakeSlAdapter() }
        val s = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = prefs,
            screenLogicFactory = factory,
            reconnectPolicy = fastPolicy(),
            pollIntervalMs = 60_000
        )
        // init clears stale
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE))
        s.connectRemote("AB-CD-EF", secret)
        assertTrue(s.connection.value.isLiveConnected || s.site.value != null)
        val snap = prefs.snapshot()
        assertFalse(snap.values.any { it.contains("AB-CD-EF") || it.contains(secret) })
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE))
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_PASSWORD))
        assertNotNull(s.activeConnectionTargetForTest())
        s.disconnect()
        assertNull(s.activeConnectionTargetForTest())
        s.close()
    }

    // ——— Fake adapter ———

    private class FakeSlAdapter(
        val alwaysFailConnect: Boolean = false,
        val reportUnknownUnit: Boolean = false,
        val failMessage: String = "forced connect failure",
        val slowConnectMs: Long = 0L,
        val connectBlock: (suspend () -> Unit)? = null
    ) : PoolSystemAdapter {
        override val adapterId = "fake.sl"
        override val displayName = "Fake SL"
        val id = nextId.incrementAndGet()
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)
        var disconnectCount = 0
        private var failRefresh = false
        private var connected = false
        private var unit = if (reportUnknownUnit) TemperatureUnit.UNKNOWN else TemperatureUnit.FAHRENHEIT

        fun armFailRefresh() {
            failRefresh = true
        }

        fun confirmTemperatureUnit(u: TemperatureUnit) {
            unit = u
            _s.value = _s.value?.withConfirmedUnit(u)
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            connectBlock?.invoke()
            if (slowConnectMs > 0) delay(slowConnectMs)
            if (alwaysFailConnect) {
                _c.value = ConnectionStatus.ConnectionFailed(failMessage)
                throw IllegalStateException(failMessage)
            }
            connected = true
            unit = if (reportUnknownUnit) TemperatureUnit.UNKNOWN else TemperatureUnit.FAHRENHEIT
            val snap = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("fake:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                airTemp = Temperature(70, unit),
                temperatureUnit = unit,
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
            disconnectCount++
            connected = false
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            if (!connected) throw IllegalStateException("not connected")
            if (failRefresh) {
                failRefresh = false
                _c.value = ConnectionStatus.StaleOrDegraded(
                    ConnectionPath.REMOTE_MANUFACTURER, "fail", _s.value?.asOfMs
                )
                throw IllegalStateException("refresh fail")
            }
            val snap = _s.value!!.copy(asOfMs = System.currentTimeMillis())
            _s.value = snap
            _c.value = ConnectionStatus.ConnectedRemote("fake", "1.1.1.1", 80)
            return snap
        }

        override suspend fun sendCommand(command: DomainCommand) {}

        companion object {
            private val nextId = AtomicInteger(0)
        }
    }
}
