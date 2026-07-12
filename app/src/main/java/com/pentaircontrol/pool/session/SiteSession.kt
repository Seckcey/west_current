package com.pentaircontrol.pool.session

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CommandOrchestrator
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ConnectionTarget
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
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

/**
 * Application session: owns active adapter, last-known snapshot, connection presentation,
 * and command orchestration. UI talks only to this type + domain models.
 */
class SiteSession(
    private val scope: CoroutineScope,
    private val settings: AppPreferencesStore,
    private val screenLogicFactory: () -> PoolSystemAdapter = { ScreenLogicAdapter() },
    private val simulatorFactory: () -> SimulatorAdapter = { SimulatorAdapter() },
    private val orchestrator: CommandOrchestrator = CommandOrchestrator(),
    private val pollIntervalMs: Long = 5_000L
) {
    private val mutex = Mutex()
    private var adapter: PoolSystemAdapter? = null
    private var pollJob: Job? = null
    private var lastLivePath: ConnectionPath = ConnectionPath.UNKNOWN

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _site = MutableStateFlow<SiteSnapshot?>(null)
    /** Last known reported site state — preserved across temporary failures. */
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
        val temperature: Int,
        val reason: String
    )

    fun lastSavedSystemCode(): String? =
        if (settings.getString(AppPreferencesStore.KEY_REMEMBER_SYSTEM_CODE) == "1") {
            settings.getString(AppPreferencesStore.KEY_LAST_SYSTEM_CODE)
        } else null

    fun rememberSystemCode(code: String, remember: Boolean) {
        if (remember) {
            settings.putString(AppPreferencesStore.KEY_REMEMBER_SYSTEM_CODE, "1")
            settings.putString(AppPreferencesStore.KEY_LAST_SYSTEM_CODE, code.trim())
        } else {
            settings.putString(AppPreferencesStore.KEY_REMEMBER_SYSTEM_CODE, "0")
            settings.remove(AppPreferencesStore.KEY_LAST_SYSTEM_CODE)
        }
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
        connect(ConnectionTarget.Local(gateway, password), screenLogicFactory())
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

    suspend fun connectRemote(systemCode: String, password: String = "", rememberCode: Boolean = false) {
        rememberSystemCode(systemCode, rememberCode)
        connect(ConnectionTarget.Remote(systemCode, password), screenLogicFactory())
    }

    suspend fun connectSimulator(profileName: String = "Demo EasyTouch") {
        connect(ConnectionTarget.Simulator(profileName), simulatorFactory())
    }

    /** Test hook: inject a pre-built adapter after connect semantics. */
    suspend fun connectWithAdapter(target: ConnectionTarget, newAdapter: PoolSystemAdapter) {
        connect(target, newAdapter)
    }

    private suspend fun connect(target: ConnectionTarget, newAdapter: PoolSystemAdapter) {
        mutex.withLock {
            stopPollingLocked()
            try {
                adapter?.disconnect()
            } catch (_: Exception) {
            }
            adapter = null
            orchestrator.clear()
            _lastError.value = null
            _lastReject.value = null
            _connection.value = ConnectionStatus.Connecting
            try {
                newAdapter.connect(target)
                adapter = newAdapter
                val snap = newAdapter.snapshot.value ?: newAdapter.refresh()
                _site.value = snap
                lastLivePath = when (target) {
                    is ConnectionTarget.Local -> ConnectionPath.LOCAL_LAN
                    is ConnectionTarget.Remote -> ConnectionPath.REMOTE_MANUFACTURER
                    is ConnectionTarget.Simulator -> ConnectionPath.SIMULATOR
                }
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

    suspend fun disconnect() {
        mutex.withLock {
            stopPollingLocked()
            try {
                adapter?.disconnect()
            } catch (_: Exception) {
            }
            adapter = null
            orchestrator.clear()
            _connection.value = ConnectionStatus.Disconnected
        }
    }

    suspend fun refreshNow() {
        val a = adapter ?: return
        try {
            val snap = a.refresh()
            _site.value = snap
            _connection.value = a.connection.value
        } catch (e: Exception) {
            _connection.value = ConnectionStatus.StaleOrDegraded(
                lastPath = lastLivePath,
                reason = e.message ?: "Refresh failed",
                lastSuccessAtMs = _site.value?.asOfMs
            )
            _lastError.value = e.message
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
        temperature: Int,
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

    suspend fun sendLightProgram(programId: LightProgramId): CommandOrchestrator.SubmitResult {
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = programId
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
                if (_connection.value.isLiveConnected ||
                    _connection.value is ConnectionStatus.StaleOrDegraded ||
                    _connection.value is ConnectionStatus.Reconnecting
                ) {
                    try {
                        if (_connection.value is ConnectionStatus.StaleOrDegraded) {
                            _connection.value = ConnectionStatus.Reconnecting
                        }
                        val a = adapter ?: continue
                        val snap = a.refresh()
                        _site.value = snap
                        _connection.value = a.connection.value
                    } catch (e: Exception) {
                        _connection.value = ConnectionStatus.StaleOrDegraded(
                            lastPath = lastLivePath,
                            reason = e.message ?: "Lost equipment connection",
                            lastSuccessAtMs = _site.value?.asOfMs
                        )
                    }
                }
            }
        }
    }

    private fun stopPollingLocked() {
        pollJob?.cancel()
        pollJob = null
    }
}
