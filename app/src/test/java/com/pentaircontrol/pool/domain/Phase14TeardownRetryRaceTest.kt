package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.session.AdapterCleanupScheduler
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

/**
 * Phase 1.4: non-blocking close and generation-guarded reconnect/retry races.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Phase14TeardownRetryRaceTest {

    private fun fastPolicy(maxAttempts: Int = 3) = ReconnectPolicy(
        failuresBeforeReconnect = 1,
        maxAttempts = maxAttempts,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    // ——— Non-blocking close ———

    @Test
    fun close_returnsWithoutWaitingForSuspendedDisconnect() = runBlocking {
        val disconnectStarted = CompletableDeferred<Unit>()
        val allowDisconnect = CompletableDeferred<Unit>()
        val factory = {
            HangingAdapter(
                onDisconnect = {
                    disconnectStarted.complete(Unit)
                    allowDisconnect.await()
                }
            )
        }
        val cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default, timeoutMs = 10_000)
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(),
            cleanup = cleanup,
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget("hang"), factory)
        assertTrue(session.connection.value.isLiveConnected)

        val closeMs = measureTimeMillis {
            session.close()
        }
        // Must not block waiting for hanging disconnect (would take forever without allow).
        assertTrue("close took ${closeMs}ms", closeMs < 500)
        assertTrue(session.isClosed())
        assertNull(session.activeConnectionTargetForTest())
        assertNull(session.sessionConfirmedTemperatureUnit())
        assertFalse(session.isPollingActive())
        assertFalse(session.isReconnectInFlight())
        assertEquals(ConnectionStatus.Disconnected, session.connection.value)

        // Cleanup eventually runs
        assertTrue(disconnectStarted.await().let { true })
        allowDisconnect.complete(Unit)
        withTimeout(5_000) { cleanup.awaitIdle() }
        assertTrue(session.cleanupCompletedCount() >= 1)
    }

    @Test
    fun close_returnsWhileConnectInProgress_preventsInstall() = runBlocking {
        val connectGate = CompletableDeferred<Unit>()
        val connectEntered = CompletableDeferred<Unit>()
        val factory = {
            HangingAdapter(
                onConnect = {
                    connectEntered.complete(Unit)
                    connectGate.await()
                }
            )
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        val connectJob = async {
            session.connectWithFactory(SimulatorConnectionTarget("slow"), factory)
        }
        connectEntered.await()
        val closeMs = measureTimeMillis { session.close() }
        assertTrue(closeMs < 500)
        connectGate.complete(Unit)
        connectJob.await()
        assertTrue(session.isClosed())
        assertNull(session.adapterForTest())
        assertFalse(session.connection.value.isLiveConnected)
        assertFalse(session.isPollingActive())
        // Multiple close safe
        session.close()
        session.close()
    }

    @Test
    fun productionLifecycle_hasNoRunBlockingInSiteSessionClose() {
        val candidates = listOf(
            java.io.File("app/src/main/java/com/pentaircontrol/pool/session/SiteSession.kt"),
            java.io.File("src/main/java/com/pentaircontrol/pool/session/SiteSession.kt"),
            java.io.File(
                System.getProperty("user.dir"),
                "app/src/main/java/com/pentaircontrol/pool/session/SiteSession.kt"
            )
        )
        val source = candidates.firstOrNull { it.exists() }
        assertTrue(
            "SiteSession.kt not found from ${System.getProperty("user.dir")}",
            source != null
        )
        val codeLines = source!!.readLines().filter { line ->
            val t = line.trim()
            !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*")
        }
        assertFalse(
            "SiteSession production code must not call runBlocking",
            codeLines.any { it.contains("runBlocking") }
        )
        assertFalse(codeLines.any { it.contains("GlobalScope") })
    }

    // ——— Retry vs disconnect ———

    @Test
    fun retryThenDisconnect_staleConnectDoesNotInstall() = runBlocking {
        // phase: live → fail (exhaust auto-reconnect) → hang (explicit retry)
        val phase = AtomicInteger(0)
        val connectGate = CompletableDeferred<Unit>()
        val retryEntered = CompletableDeferred<Unit>()
        val factory = {
            when (phase.get()) {
                0 -> InstantAdapter()
                1 -> InstantAdapter(failConnect = true)
                else -> HangingAdapter(
                    onConnect = {
                        retryEntered.complete(Unit)
                        connectGate.await()
                    }
                )
            }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(maxAttempts = 2),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget("A"), factory)
        phase.set(1)
        (session.adapterForTest() as InstantAdapter).armFailRefresh()
        session.refreshNow()
        var spins = 0
        while (
            (session.isReconnectInFlight() ||
                session.connection.value !is ConnectionStatus.ConnectionFailed) &&
            spins < 200
        ) {
            delay(5)
            spins++
        }
        assertTrue(
            "state=${session.connection.value}",
            session.connection.value is ConnectionStatus.ConnectionFailed
        )
        assertTrue(session.canRetryConnection.value)

        phase.set(2)
        val retryJob = async { session.retryConnection() }
        withTimeout(3_000) { retryEntered.await() }
        session.disconnect()
        assertEquals(ConnectionStatus.Disconnected, session.connection.value)
        assertNull(session.activeConnectionTargetForTest())
        assertFalse(session.isReconnectInFlight())
        connectGate.complete(Unit)
        assertFalse(retryJob.await())
        assertEquals(ConnectionStatus.Disconnected, session.connection.value)
        assertNull(session.adapterForTest())
        assertFalse(session.isPollingActive())
        assertNull(session.activeConnectionTargetForTest())
        session.awaitCleanupIdle()
        session.close()
    }

    // ——— Retry A vs connect B ———

    @Test
    fun retryA_thenConnectB_staleADoesNotOverwrite() = runBlocking {
        // phase: 0 live A, 1 fail reconnect, 2 hang retry A, B uses separate factory
        val phase = AtomicInteger(0)
        val hangGate = CompletableDeferred<Unit>()
        val hangEntered = CompletableDeferred<Unit>()
        val targetA = SimulatorConnectionTarget("TargetA")
        val targetB = SimulatorConnectionTarget("TargetB")
        val factoryA = {
            when (phase.get()) {
                0 -> InstantAdapter(label = "A-live")
                1 -> InstantAdapter(label = "A-fail", failConnect = true)
                else -> HangingAdapter(
                    label = "A-stale",
                    onConnect = {
                        hangEntered.complete(Unit)
                        hangGate.await()
                    }
                )
            }
        }
        val factoryB = { InstantAdapter(label = "B-live") }

        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(maxAttempts = 2),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(targetA, factoryA)
        phase.set(1)
        (session.adapterForTest() as InstantAdapter).armFailRefresh()
        session.refreshNow()
        var spins = 0
        while (
            (session.isReconnectInFlight() ||
                session.connection.value !is ConnectionStatus.ConnectionFailed) &&
            spins < 200
        ) {
            delay(5)
            spins++
        }
        assertTrue(session.canRetryConnection.value)

        phase.set(2)
        val retryJob = async { session.retryConnection() }
        withTimeout(3_000) { hangEntered.await() }

        // Connect B while A retry is mid-connect
        session.connectWithFactory(targetB, factoryB)
        assertTrue(session.connection.value.isLiveConnected)
        assertEquals(targetB, session.activeConnectionTargetForTest())
        val bAdapter = session.adapterForTest() as InstantAdapter
        assertEquals("B-live", bAdapter.label)

        hangGate.complete(Unit)
        retryJob.await()

        // B still active
        assertTrue(session.connection.value.isLiveConnected)
        assertEquals(targetB, session.activeConnectionTargetForTest())
        assertEquals("B-live", (session.adapterForTest() as InstantAdapter).label)
        assertTrue(session.isPollingActive())
        session.close()
    }

    // ——— Auto reconnect vs disconnect ———

    @Test
    fun automaticReconnect_thenDisconnect_preventsInstall() = runBlocking {
        val first = AtomicBoolean(true)
        val hangGate = CompletableDeferred<Unit>()
        val hangEntered = CompletableDeferred<Unit>()
        val factory = {
            if (first.getAndSet(false)) {
                InstantAdapter()
            } else {
                HangingAdapter(
                    onConnect = {
                        hangEntered.complete(Unit)
                        hangGate.await()
                    }
                )
            }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(maxAttempts = 3),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget("auto"), factory)
        (session.adapterForTest() as InstantAdapter).armFailRefresh()
        session.refreshNow()
        hangEntered.await()
        session.disconnect()
        hangGate.complete(Unit)
        delay(50)
        assertEquals(ConnectionStatus.Disconnected, session.connection.value)
        assertNull(session.adapterForTest())
        assertFalse(session.isPollingActive())
        assertFalse(session.isReconnectInFlight())
        assertNull(session.activeConnectionTargetForTest())
        session.close()
    }

    // ——— Close during retry ———

    @Test
    fun close_duringRetry_remainsClosed_noInstall() = runBlocking {
        val phase = AtomicInteger(0)
        val hangGate = CompletableDeferred<Unit>()
        val hangEntered = CompletableDeferred<Unit>()
        val factory = {
            when (phase.get()) {
                0 -> InstantAdapter()
                1 -> InstantAdapter(failConnect = true)
                else -> HangingAdapter(
                    onConnect = {
                        hangEntered.complete(Unit)
                        hangGate.await()
                    }
                )
            }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(maxAttempts = 2),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget("c"), factory)
        phase.set(1)
        (session.adapterForTest() as InstantAdapter).armFailRefresh()
        session.refreshNow()
        var spins = 0
        while (
            (session.isReconnectInFlight() ||
                session.connection.value !is ConnectionStatus.ConnectionFailed) &&
            spins < 200
        ) {
            delay(5)
            spins++
        }
        phase.set(2)
        val retryJob = async { session.retryConnection() }
        withTimeout(3_000) { hangEntered.await() }
        session.close()
        hangGate.complete(Unit)
        retryJob.await()
        assertTrue(session.isClosed())
        assertNull(session.adapterForTest())
        assertFalse(session.isPollingActive())
        assertEquals(ConnectionStatus.Disconnected, session.connection.value)
    }

    // ——— Unit preservation still works on valid reconnect ———

    @Test
    fun validReconnect_sameTarget_preservesConfirmedUnit() = runBlocking {
        val adapters = mutableListOf<InstantAdapter>()
        val factory = {
            InstantAdapter(reportUnknownUnit = true).also { adapters.add(it) }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fastPolicy(maxAttempts = 2),
            cleanup = AdapterCleanupScheduler(dispatcher = Dispatchers.Default),
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget("u"), factory)
        session.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(TemperatureUnit.FAHRENHEIT, session.site.value!!.temperatureUnit)
        adapters.first().armFailRefresh()
        session.refreshNow()
        var spins = 0
        while (session.isReconnectInFlight() && spins < 100) {
            delay(5)
            spins++
        }
        assertTrue(session.connection.value.isLiveConnected)
        assertEquals(TemperatureUnit.FAHRENHEIT, session.sessionConfirmedTemperatureUnit())
        assertEquals(TemperatureUnit.FAHRENHEIT, session.site.value!!.temperatureUnit)
        session.close()
    }

    // ——— Helpers ———

    private class InstantAdapter(
        val label: String = "instant",
        private val reportUnknownUnit: Boolean = false,
        private val failConnect: Boolean = false
    ) : PoolSystemAdapter {
        override val adapterId = "test.instant"
        override val displayName = label
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)
        private var failRefresh = false
        private var connected = false
        var disconnectCount = 0

        fun armFailRefresh() {
            failRefresh = true
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            if (failConnect) {
                _c.value = ConnectionStatus.ConnectionFailed("fail connect")
                throw IllegalStateException("fail connect")
            }
            connected = true
            val unit = if (reportUnknownUnit) TemperatureUnit.UNKNOWN else TemperatureUnit.FAHRENHEIT
            _s.value = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("t:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                temperatureUnit = unit,
                airTemp = Temperature(70, unit),
                source = ConnectionPath.SIMULATOR,
                capabilities = SystemCapabilities(
                    commandKinds = setOf(DomainCommandKind.SET_CIRCUIT)
                )
            )
            _c.value = ConnectionStatus.Simulator(label)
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
                throw IllegalStateException("refresh fail")
            }
            val snap = _s.value!!.copy(asOfMs = System.currentTimeMillis())
            _s.value = snap
            _c.value = ConnectionStatus.Simulator(label)
            return snap
        }

        override suspend fun sendCommand(command: DomainCommand) {}
    }

    private class HangingAdapter(
        val label: String = "hang",
        private val onConnect: (suspend () -> Unit)? = null,
        private val onDisconnect: (suspend () -> Unit)? = null
    ) : PoolSystemAdapter {
        override val adapterId = "test.hang"
        override val displayName = label
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = emptySet()

        override suspend fun connect(target: AdapterConnectionTarget) {
            onConnect?.invoke()
            _s.value = SiteSnapshot(
                bodies = listOf(
                    BodyState(BodyId("h:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature.fahrenheit(80))
                ),
                temperatureUnit = TemperatureUnit.FAHRENHEIT,
                source = ConnectionPath.SIMULATOR
            )
            _c.value = ConnectionStatus.Simulator(label)
        }

        override suspend fun disconnect() {
            onDisconnect?.invoke()
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot = _s.value!!
        override suspend fun sendCommand(command: DomainCommand) {}
    }
}
