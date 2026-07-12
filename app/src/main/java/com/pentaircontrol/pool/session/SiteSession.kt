package com.pentaircontrol.pool.session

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Application session: owns active adapter, last-known snapshot, connection presentation,
 * and command orchestration. UI talks only to this type + domain models.
 *
 * ## Bounded reconnection (Phase 1.2)
 * After [failuresBeforeReconnect] consecutive refresh failures, the session:
 * 1. Marks [ConnectionStatus.Reconnecting] (commands rejected by SafetyPolicy)
 * 2. Disconnects and disposes the failed adapter
 * 3. Creates a fresh adapter via the in-memory factory
 * 4. Calls [PoolSystemAdapter.connect] with the in-memory target
 * 5. Installs the new adapter only after a successful connect + status snapshot
 * 6. Resumes polling; preserves last-known [site] throughout
 *
 * Default: 3 reconnect attempts with injectable backoff. Passwords stay in memory only.
 */
class SiteSession(
    private val scope: CoroutineScope,
    private val settings: AppPreferencesStore,
    private val screenLogicFactory: () -> PoolSystemAdapter = { ScreenLogicAdapter() },
    private val simulatorFactory: () -> SimulatorAdapter = { SimulatorAdapter() },
    private val orchestrator: CommandOrchestrator = CommandOrchestrator(),
    private val pollIntervalMs: Long = 5_000L,
    private val failuresBeforeReconnect: Int = 2,
    private val maxReconnectAttempts: Int = 3,
    private val reconnectBackoffMs: (attemptIndex: Int) -> Long = { i -> 50L * (i + 1) }
) {
    private val mutex = Mutex()
    private var adapter: PoolSystemAdapter? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private val reconnectInFlight = AtomicBoolean(false)
    private var lastLivePath: ConnectionPath = ConnectionPath.UNKNOWN

    /** In-memory only — never persisted. */
    private var activeTarget: AdapterConnectionTarget? = null
    private var activeFactory: (() -> PoolSystemAdapter)? = null
    private var consecutiveRefreshFailures: Int = 0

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

    data class PendingHeatConfirmation(
        val bodyId: BodyId,
        val temperature: Temperature,
        val reason: String
    )

    init {
        // Drop any stale system-code preference data from earlier builds.
        settings.clearSensitiveConnectionKeys()
    }

    suspend fun discoverLocal() {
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
        connect(
            ScreenLogicLocalTarget(gateway, password),
            screenLogicFactory
        )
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

    /**
     * Remote ScreenLogic connect. System code and password are **not** written to preferences.
     */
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

    /** Test hook: single adapter instance (reconnect will call factory that returns same only if so provided). */
    suspend fun connectWithAdapter(target: AdapterConnectionTarget, newAdapter: PoolSystemAdapter) {
        connect(target) { newAdapter }
    }

    private suspend fun connect(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        mutex.withLock {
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
            consecutiveRefreshFailures = 0
            activeTarget = target
            activeFactory = factory
            _connection.value = ConnectionStatus.Connecting
            val newAdapter = factory()
            try {
                newAdapter.connect(target)
                // Require a status snapshot before claiming live.
                val snap = newAdapter.snapshot.value ?: newAdapter.refresh()
                adapter = newAdapter
                _site.value = snap
                lastLivePath = target.path
                _connection.value = newAdapter.connection.value
                startPollingLocked()
            } catch (e: Exception) {
                adapter = null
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
     * Confirm temperature unit for the current session (in-memory).
     * Required when adapter reports [TemperatureUnit.UNKNOWN] (ScreenLogic default).
     */
    fun confirmSessionTemperatureUnit(unit: TemperatureUnit) {
        if (unit == TemperatureUnit.UNKNOWN) return
        val a = adapter
        if (a is ScreenLogicAdapter) {
            a.confirmTemperatureUnit(unit)
        }
        _site.value = _site.value?.withConfirmedUnit(unit)
    }

    suspend fun disconnect() {
        mutex.withLock {
            cancelReconnectLocked()
            stopPollingLocked()
            try {
                adapter?.disconnect()
            } catch (_: Exception) {
            }
            adapter = null
            activeTarget = null
            activeFactory = null
            consecutiveRefreshFailures = 0
            orchestrator.clear()
            _connection.value = ConnectionStatus.Disconnected
        }
    }

    suspend fun refreshNow() {
        val a = adapter ?: return
        try {
            val snap = a.refresh()
            _site.value = snap
            consecutiveRefreshFailures = 0
            _connection.value = a.connection.value
        } catch (e: Exception) {
            handleRefreshFailure(e.message ?: "Refresh failed")
        }
    }

    suspend fun toggleCircuit(circuitId: CircuitId, currentlyOn: Boolean): CommandOrchestrator.SubmitResult {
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

    private fun activeCapabilities(): SystemCapabilities {
        return _site.value?.capabilities
            ?: SystemCapabilities()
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
        if (a != null && _connection.value.isLiveConnected) {
            try {
                _site.value = a.snapshot.value ?: a.refresh()
                _connection.value = a.connection.value
            } catch (_: Exception) {
            }
        }
        return result
    }

    private fun startPollingLocked() {
        stopPollingLocked()
        pollJob = scope.launch {
            while (isActive) {
                delay(pollIntervalMs)
                if (reconnectInFlight.get()) continue
                val status = _connection.value
                if (status.isLiveConnected || status is ConnectionStatus.StaleOrDegraded) {
                    try {
                        val a = adapter ?: continue
                        val snap = a.refresh()
                        _site.value = snap
                        consecutiveRefreshFailures = 0
                        _connection.value = a.connection.value
                    } catch (e: Exception) {
                        handleRefreshFailure(e.message ?: "Lost equipment connection")
                    }
                }
            }
        }
    }

    private fun handleRefreshFailure(reason: String) {
        consecutiveRefreshFailures++
        // Preserve last-known site always.
        _connection.value = ConnectionStatus.StaleOrDegraded(
            lastPath = lastLivePath,
            reason = reason,
            lastSuccessAtMs = _site.value?.asOfMs
        )
        _lastError.value = reason
        if (consecutiveRefreshFailures >= failuresBeforeReconnect) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (!reconnectInFlight.compareAndSet(false, true)) {
            // Already reconnecting — do not start overlapping jobs.
            return
        }
        reconnectJob = scope.launch {
            try {
                performBoundedReconnect()
            } finally {
                reconnectInFlight.set(false)
            }
        }
    }

    private suspend fun performBoundedReconnect() {
        val target = activeTarget
        val factory = activeFactory
        if (target == null || factory == null) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "Cannot reconnect: no in-memory connection target."
            )
            return
        }

        _connection.value = ConnectionStatus.Reconnecting
        // Commands rejected while Reconnecting via SafetyPolicy.

        val failed = adapter
        try {
            failed?.disconnect()
        } catch (_: Exception) {
        }
        // Do not clear _site — last known remains visible.
        mutex.withLock {
            adapter = null
        }

        var lastError: String? = null
        for (attempt in 0 until maxReconnectAttempts) {
            if (attempt > 0) {
                delay(reconnectBackoffMs(attempt))
            }
            _connection.value = ConnectionStatus.Reconnecting
            val fresh = factory()
            try {
                fresh.connect(target)
                val snap = fresh.snapshot.value ?: fresh.refresh()
                mutex.withLock {
                    adapter = fresh
                    _site.value = snap
                    consecutiveRefreshFailures = 0
                    lastLivePath = target.path
                    _connection.value = fresh.connection.value
                    if (pollJob?.isActive != true) {
                        startPollingLocked()
                    }
                }
                return
            } catch (e: Exception) {
                lastError = e.message
                try {
                    fresh.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        // Exhausted — keep last-known site, show failure.
        _connection.value = ConnectionStatus.ConnectionFailed(
            "Reconnection failed after $maxReconnectAttempts attempts" +
                (lastError?.let { ": $it" } ?: ".")
        )
        // Preserve site; restore stale presentation of last path if we still have data.
        if (_site.value != null) {
            // Prefer ConnectionFailed for clear failure, but site remains in StateFlow.
            _lastError.value = lastError
        }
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

    /** Test inspection: whether a reconnect job is currently running. */
    fun isReconnectInFlight(): Boolean = reconnectInFlight.get()

    /** Test inspection: in-memory target (never persisted). */
    fun activeConnectionTarget(): AdapterConnectionTarget? = activeTarget
}
