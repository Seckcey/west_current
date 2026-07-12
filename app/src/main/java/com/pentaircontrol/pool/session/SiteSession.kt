package com.pentaircontrol.pool.session

import androidx.annotation.VisibleForTesting
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CommandOrchestrator
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.settings.AppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Application session: owns active adapter, last-known snapshot, connection presentation,
 * and command orchestration.
 *
 * ## Lifecycle (Phase 1.3)
 * Construct with a scope owned by the caller (typically [androidx.lifecycle.viewModelScope]).
 * Call [close] when that owner is cleared — idempotent, cancels poll/reconnect, disconnects
 * the adapter, clears in-memory credentials/target/unit, and rejects further activity.
 *
 * ## Bounded reconnection
 * After [ReconnectPolicy.failuresBeforeReconnect] consecutive refresh failures:
 * 1. Mark [ConnectionStatus.Reconnecting]
 * 2. Disconnect failed adapter
 * 3. Create fresh adapter + [PoolSystemAdapter.connect]
 * 4. Install only after success + status snapshot; reapply session temperature unit
 * 5. Resume polling; preserve last-known site
 *
 * Production timing: [ReconnectPolicy.PRODUCTION]. Tests inject [ReconnectPolicy.FAST_TEST].
 * After exhaustion: [ConnectionFailed] with last-known data; user may call [retryConnection]
 * while the in-memory target remains (not an infinite background loop).
 */
class SiteSession(
    private val scope: CoroutineScope,
    private val settings: AppPreferencesStore,
    private val screenLogicFactory: () -> PoolSystemAdapter = { ScreenLogicAdapter() },
    private val simulatorFactory: () -> SimulatorAdapter = { SimulatorAdapter() },
    private val orchestrator: CommandOrchestrator = CommandOrchestrator(),
    private val pollIntervalMs: Long = 5_000L,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy.PRODUCTION,
    private val instrumentation: ReconnectInstrumentation = ReconnectInstrumentation.NOOP
) {
    private val mutex = Mutex()
    private var adapter: PoolSystemAdapter? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private val reconnectInFlight = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private var lastLivePath: ConnectionPath = ConnectionPath.UNKNOWN

    /** In-memory only — never persisted. Cleared on disconnect/close. */
    private var activeTarget: AdapterConnectionTarget? = null
    private var activeFactory: (() -> PoolSystemAdapter)? = null
    private var consecutiveRefreshFailures: Int = 0

    /**
     * User-confirmed temperature unit for the **current** connection session.
     * Survives reconnect to the same target; cleared on disconnect, close, or new target.
     * Never persisted.
     */
    private var confirmedTemperatureUnit: TemperatureUnit? = null

    /** Attempt counter for the current automatic reconnect cycle (tests). */
    private val lastReconnectAttempts = AtomicInteger(0)

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _site = MutableStateFlow<SiteSnapshot?>(null)
    /** Last known reported site state — preserved across temporary failures and reconnect. */
    val site: StateFlow<SiteSnapshot?> = _site.asStateFlow()

    private val _gateways = MutableStateFlow<List<DiscoveredGateway>>(emptyList())
    val gateways: StateFlow<List<DiscoveredGateway>> = _gateways.asStateFlow()

    val commandReceipts: StateFlow<List<CommandReceipt>> = orchestrator.receipts

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _lastReject = MutableStateFlow<String?>(null)
    val lastReject: StateFlow<String?> = _lastReject.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingHeatConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingHeatConfirmation?> = _pendingConfirmation.asStateFlow()

    /** True when automatic reconnect is exhausted but an in-memory target remains for retry. */
    private val _canRetryConnection = MutableStateFlow(false)
    val canRetryConnection: StateFlow<Boolean> = _canRetryConnection.asStateFlow()

    data class PendingHeatConfirmation(
        val bodyId: BodyId,
        val temperature: Temperature,
        val reason: String
    )

    init {
        settings.clearSensitiveConnectionKeys()
    }

    fun isClosed(): Boolean = closed.get()

    /**
     * Idempotent session teardown. Safe from [androidx.lifecycle.ViewModel.onCleared]
     * after [scope] cancellation: cancels jobs first, then disconnects under [NonCancellable].
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pollJob?.cancel()
        pollJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectInFlight.set(false)
        _canRetryConnection.value = false
        runBlocking {
            withContext(NonCancellable) {
                mutex.withLock {
                    try {
                        adapter?.disconnect()
                    } catch (_: Exception) {
                    }
                    adapter = null
                    clearCredentialsLocked()
                    orchestrator.clear()
                    _connection.value = ConnectionStatus.Disconnected
                    _pendingConfirmation.value = null
                }
            }
        }
    }

    suspend fun discoverLocal() {
        if (closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            return
        }
        _connection.value = ConnectionStatus.Connecting
        _lastError.value = null
        try {
            val sl = screenLogicFactory()
            val found = sl.discoverGateways()
            _gateways.value = found
            if (found.isEmpty()) {
                _connection.value = ConnectionStatus.ConnectionFailed(
                    "No ScreenLogic gateways found on this Wi‑Fi. " +
                        "Use Remote Connect, manual IP, or Simulator."
                )
            } else {
                _connection.value = ConnectionStatus.Disconnected
            }
        } catch (e: Exception) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                e.message ?: "Discovery failed"
            )
        }
    }

    suspend fun connectLocal(gateway: DiscoveredGateway, password: String = "") {
        connect(ScreenLogicLocalTarget(gateway, password), screenLogicFactory)
    }

    suspend fun connectManual(ip: String, port: Int, password: String = "") {
        val gw = DiscoveredGateway(
            id = "$ip:$port",
            displayName = "Manual $ip",
            address = ip.trim(),
            port = port,
            path = ConnectionPath.LOCAL_LAN
        )
        connectLocal(gw, password)
    }

    /** Remote ScreenLogic connect. System code and password are **not** written to preferences. */
    suspend fun connectRemote(systemCode: String, password: String = "") {
        connect(
            ScreenLogicRemoteTarget(systemCode.trim(), password),
            screenLogicFactory
        )
    }

    suspend fun connectSimulator(profileName: String = "Demo EasyTouch") {
        connect(
            SimulatorConnectionTarget(profileName),
            { simulatorFactory() }
        )
    }

    /** Test hook: inject factory so reconnect creates new instances. */
    suspend fun connectWithFactory(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        connect(target, factory)
    }

    suspend fun connectWithAdapter(target: AdapterConnectionTarget, newAdapter: PoolSystemAdapter) {
        connect(target) { newAdapter }
    }

    private suspend fun connect(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        if (closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            _lastError.value = CLOSED_MESSAGE
            return
        }
        mutex.withLock {
            if (closed.get()) return@withLock
            cancelReconnectLocked()
            stopPollingLocked()
            try {
                adapter?.disconnect()
            } catch (_: Exception) {
            }
            adapter = null
            orchestrator.clear()
            _lastError.value = null
            _lastReject.value = null
            _canRetryConnection.value = false
            consecutiveRefreshFailures = 0
            // New target (or re-connect) starts a new session unit context.
            clearConfirmedUnitLocked()
            activeTarget = target
            activeFactory = factory
            _connection.value = ConnectionStatus.Connecting
            instrumentation.onAdapterCreated()
            val newAdapter = factory()
            try {
                instrumentation.onConnectCall()
                newAdapter.connect(target)
                var snap = newAdapter.snapshot.value ?: newAdapter.refresh()
                snap = applyConfirmedUnitIfPresent(newAdapter, snap)
                if (closed.get()) {
                    try {
                        newAdapter.disconnect()
                    } catch (_: Exception) {
                    }
                    return@withLock
                }
                adapter = newAdapter
                _site.value = snap
                lastLivePath = target.path
                _connection.value = newAdapter.connection.value
                startPollingLocked()
            } catch (e: Exception) {
                adapter = null
                // Do not put password-bearing target into error text.
                val status = newAdapter.connection.value
                _connection.value = when (status) {
                    is ConnectionStatus.AuthenticationRequired -> status
                    is ConnectionStatus.ConnectionFailed -> status
                    else -> ConnectionStatus.ConnectionFailed(
                        e.message ?: "Connection failed"
                    )
                }
                _lastError.value = e.message
            }
        }
    }

    /**
     * Confirm temperature unit for the current connection session (in-memory only).
     * Survives automatic/manual reconnect to the **same** target.
     */
    fun confirmSessionTemperatureUnit(unit: TemperatureUnit) {
        if (closed.get()) return
        if (unit == TemperatureUnit.UNKNOWN) return
        confirmedTemperatureUnit = unit
        val a = adapter
        if (a is ScreenLogicAdapter) {
            a.confirmTemperatureUnit(unit)
        }
        _site.value = _site.value?.withConfirmedUnit(unit)
    }

    fun sessionConfirmedTemperatureUnit(): TemperatureUnit? = confirmedTemperatureUnit

    suspend fun disconnect() {
        if (closed.get()) return
        mutex.withLock {
            cancelReconnectLocked()
            stopPollingLocked()
            try {
                adapter?.disconnect()
            } catch (_: Exception) {
            }
            adapter = null
            clearCredentialsLocked()
            consecutiveRefreshFailures = 0
            orchestrator.clear()
            _canRetryConnection.value = false
            _connection.value = ConnectionStatus.Disconnected
        }
    }

    /**
     * User-triggered retry after a bounded reconnect cycle exhausted.
     * Reuses the in-memory target/password while still available. Single-flight.
     * Does not run forever in the background.
     */
    suspend fun retryConnection(): Boolean {
        if (closed.get()) {
            _lastError.value = CLOSED_MESSAGE
            return false
        }
        if (!reconnectInFlight.compareAndSet(false, true)) {
            return false
        }
        return try {
            val target = activeTarget
            val factory = activeFactory
            if (target == null || factory == null) {
                _lastError.value = "No saved connection for retry. Connect again."
                _canRetryConnection.value = false
                return false
            }
            _canRetryConnection.value = false
            _connection.value = ConnectionStatus.Reconnecting
            instrumentation.onReconnectCycleStart()
            try {
                val ok = attemptConnectCycle(
                    target = target,
                    factory = factory,
                    maxAttempts = reconnectPolicy.maxAttempts,
                    recordAttempts = true
                )
                ok
            } finally {
                instrumentation.onReconnectCycleEnd()
            }
        } finally {
            reconnectInFlight.set(false)
        }
    }

    suspend fun refreshNow() {
        if (closed.get()) return
        val a = adapter ?: return
        try {
            val snap = a.refresh()
            _site.value = applyConfirmedUnitIfPresent(a, snap)
            consecutiveRefreshFailures = 0
            _connection.value = a.connection.value
        } catch (e: Exception) {
            handleRefreshFailure(e.message ?: "Refresh failed")
        }
    }

    suspend fun toggleCircuit(circuitId: CircuitId, currentlyOn: Boolean): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_CIRCUIT,
                circuitId = circuitId,
                circuitOn = !currentlyOn
            )
        )
    }

    suspend fun setHeatSetPoint(
        bodyId: BodyId,
        temperature: Temperature,
        elevatedConfirmed: Boolean = false
    ): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        val result = submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_HEAT_SETPOINT,
                bodyId = bodyId,
                temperature = temperature,
                elevatedHeatConfirmed = elevatedConfirmed
            )
        )
        if (result.requiresConfirmation) {
            _pendingConfirmation.value = PendingHeatConfirmation(
                bodyId = bodyId,
                temperature = temperature,
                reason = result.confirmationReason ?: "Confirmation required"
            )
        } else {
            _pendingConfirmation.value = null
        }
        return result
    }

    fun clearPendingConfirmation() {
        _pendingConfirmation.value = null
    }

    suspend fun setHeatMode(bodyId: BodyId, mode: HeatMode): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_HEAT_MODE,
                bodyId = bodyId,
                heatMode = mode
            )
        )
    }

    suspend fun sendLightProgram(
        programId: LightProgramId,
        targetId: LightTargetId? = null
    ): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        val resolvedTarget = targetId
            ?: _site.value?.lightProgram(programId)?.targetId
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = programId,
                lightTargetId = resolvedTarget
            )
        )
    }

    private fun closedReject() = CommandOrchestrator.SubmitResult(
        rejectedReason = CLOSED_MESSAGE
    )

    private fun activeCapabilities(): SystemCapabilities {
        return _site.value?.capabilities ?: SystemCapabilities()
    }

    private suspend fun submit(command: DomainCommand): CommandOrchestrator.SubmitResult {
        val a = adapter
        val result = orchestrator.submit(
            commandInput = command,
            connection = _connection.value,
            adapter = a,
            currentSnapshot = _site.value,
            capabilities = activeCapabilities()
        )
        if (result.rejectedReason != null) {
            _lastReject.value = result.rejectedReason
        }
        if (a != null && _connection.value.isLiveConnected && !closed.get()) {
            try {
                val snap = a.snapshot.value ?: a.refresh()
                _site.value = applyConfirmedUnitIfPresent(a, snap)
                _connection.value = a.connection.value
            } catch (_: Exception) {
            }
        }
        return result
    }

    private fun startPollingLocked() {
        if (closed.get()) return
        stopPollingLocked()
        pollJob = scope.launch {
            while (isActive && !closed.get()) {
                delay(pollIntervalMs)
                if (closed.get() || reconnectInFlight.get()) continue
                val status = _connection.value
                if (status.isLiveConnected || status is ConnectionStatus.StaleOrDegraded) {
                    try {
                        val a = adapter ?: continue
                        val snap = a.refresh()
                        if (closed.get()) break
                        _site.value = applyConfirmedUnitIfPresent(a, snap)
                        consecutiveRefreshFailures = 0
                        _connection.value = a.connection.value
                    } catch (e: Exception) {
                        if (!closed.get()) {
                            handleRefreshFailure(e.message ?: "Lost equipment connection")
                        }
                    }
                }
            }
        }
    }

    private fun handleRefreshFailure(reason: String) {
        if (closed.get()) return
        consecutiveRefreshFailures++
        _connection.value = ConnectionStatus.StaleOrDegraded(
            lastPath = lastLivePath,
            reason = reason,
            lastSuccessAtMs = _site.value?.asOfMs
        )
        _lastError.value = reason
        if (consecutiveRefreshFailures >= reconnectPolicy.failuresBeforeReconnect) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (closed.get()) return
        if (!reconnectInFlight.compareAndSet(false, true)) {
            return
        }
        reconnectJob = scope.launch {
            try {
                if (closed.get()) return@launch
                instrumentation.onReconnectCycleStart()
                try {
                    performBoundedReconnect()
                } finally {
                    instrumentation.onReconnectCycleEnd()
                }
            } finally {
                reconnectInFlight.set(false)
            }
        }
    }

    private suspend fun performBoundedReconnect() {
        if (closed.get()) return
        val target = activeTarget
        val factory = activeFactory
        if (target == null || factory == null) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "Cannot reconnect: no in-memory connection target."
            )
            _canRetryConnection.value = false
            return
        }

        _connection.value = ConnectionStatus.Reconnecting
        _canRetryConnection.value = false

        val failed = adapter
        try {
            failed?.disconnect()
        } catch (_: Exception) {
        }
        mutex.withLock {
            if (adapter === failed) adapter = null
        }

        val ok = attemptConnectCycle(
            target = target,
            factory = factory,
            maxAttempts = reconnectPolicy.maxAttempts,
            recordAttempts = true
        )
        if (!ok && !closed.get()) {
            _canRetryConnection.value = activeTarget != null && activeFactory != null
        }
    }

    /**
     * @return true if a live adapter was installed
     */
    private suspend fun attemptConnectCycle(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter,
        maxAttempts: Int,
        recordAttempts: Boolean
    ): Boolean {
        var lastError: String? = null
        var attempts = 0
        for (attempt in 0 until maxAttempts) {
            if (closed.get()) return false
            val delayMs = reconnectPolicy.delayBeforeAttempt(attempt)
            if (delayMs > 0) delay(delayMs)
            if (closed.get()) return false
            attempts++
            _connection.value = ConnectionStatus.Reconnecting
            instrumentation.onAdapterCreated()
            val fresh = factory()
            try {
                instrumentation.onConnectCall()
                fresh.connect(target)
                var snap = fresh.snapshot.value ?: fresh.refresh()
                snap = applyConfirmedUnitIfPresent(fresh, snap)
                if (closed.get()) {
                    try {
                        fresh.disconnect()
                    } catch (_: Exception) {
                    }
                    return false
                }
                mutex.withLock {
                    if (closed.get()) {
                        try {
                            fresh.disconnect()
                        } catch (_: Exception) {
                        }
                        return false
                    }
                    adapter = fresh
                    _site.value = snap
                    consecutiveRefreshFailures = 0
                    lastLivePath = target.path
                    _connection.value = fresh.connection.value
                    _canRetryConnection.value = false
                    instrumentation.onSuccessfulInstall()
                    if (pollJob?.isActive != true) {
                        startPollingLocked()
                    }
                }
                if (recordAttempts) lastReconnectAttempts.set(attempts)
                return true
            } catch (e: Exception) {
                lastError = e.message
                try {
                    fresh.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        if (recordAttempts) lastReconnectAttempts.set(attempts)
        if (!closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "Reconnection failed after $maxAttempts attempts" +
                    (lastError?.let { ": $it" } ?: ".")
            )
            _lastError.value = lastError
        }
        return false
    }

    private fun applyConfirmedUnitIfPresent(
        adapter: PoolSystemAdapter,
        snap: SiteSnapshot
    ): SiteSnapshot {
        val unit = confirmedTemperatureUnit ?: return snap
        if (adapter is ScreenLogicAdapter) {
            adapter.confirmTemperatureUnit(unit)
        }
        return snap.withConfirmedUnit(unit)
    }

    private fun clearConfirmedUnitLocked() {
        confirmedTemperatureUnit = null
    }

    private fun clearCredentialsLocked() {
        activeTarget = null
        activeFactory = null
        clearConfirmedUnitLocked()
    }

    private fun stopPollingLocked() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun cancelReconnectLocked() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectInFlight.set(false)
    }

    fun isReconnectInFlight(): Boolean = reconnectInFlight.get()

    fun isPollingActive(): Boolean = pollJob?.isActive == true

    @VisibleForTesting
    fun lastAutomaticReconnectAttempts(): Int = lastReconnectAttempts.get()

    /**
     * Test-only inspection of the in-memory target.
     * Production UI must not use this for diagnostics (may hold credentials).
     */
    /** Test-only. Not for production diagnostics (may hold credentials). */
    @VisibleForTesting
    fun activeConnectionTargetForTest(): AdapterConnectionTarget? = activeTarget

    companion object {
        const val CLOSED_MESSAGE = "Session is closed."
    }
}
