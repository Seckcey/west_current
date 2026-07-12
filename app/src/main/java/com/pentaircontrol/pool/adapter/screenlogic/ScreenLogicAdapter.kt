package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.protocol.Discovery
import com.pentaircontrol.pool.protocol.RemoteLogin
import com.pentaircontrol.pool.protocol.ScreenLogicClient
import com.pentaircontrol.pool.protocol.ScreenLogicException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Wraps existing ScreenLogic protocol client behind the vendor-neutral adapter boundary.
 * All protocol integers and packet codes stay inside this adapter + protocol package.
 *
 * Accepts only [ScreenLogicLocalTarget] and [ScreenLogicRemoteTarget].
 * Password is passed into [ScreenLogicClient] only and is not retained on this adapter.
 * Temperature unit is [TemperatureUnit.UNKNOWN] until the session confirms a unit.
 */
class ScreenLogicAdapter : PoolSystemAdapter {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val displayName: String = "Pentair ScreenLogic"

    private val mutex = Mutex()
    private var client: ScreenLogicClient? = null
    private var activePath: ConnectionPath = ConnectionPath.UNKNOWN
    private var activeLabel: String = ""
    private var activeAddress: String = ""
    private var activePort: Int = 0
    /** Session-confirmed unit; not inferred from protocol. */
    private var sessionTemperatureUnit: TemperatureUnit = TemperatureUnit.UNKNOWN

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    override val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _snapshot = MutableStateFlow<SiteSnapshot?>(null)
    override val snapshot: StateFlow<SiteSnapshot?> = _snapshot.asStateFlow()

    override val capabilities: Set<Capability> = setOf(
        Capability.CIRCUIT_TOGGLE,
        Capability.HEAT_SETPOINT,
        Capability.HEAT_MODE,
        Capability.LIGHT_COMMAND,
        Capability.LOCAL_DISCOVERY,
        Capability.REMOTE_ACCESS
    )

    /**
     * Apply session temperature unit for the remainder of this adapter instance.
     * [TemperatureUnit.UNKNOWN] clears confirmation (e.g. after "forget saved scale").
     */
    fun confirmTemperatureUnit(unit: TemperatureUnit) {
        sessionTemperatureUnit = unit
        _snapshot.value = _snapshot.value?.withConfirmedUnit(unit)
    }

    override suspend fun discoverGateways(): List<DiscoveredGateway> {
        return Discovery.search().map { ScreenLogicMapper.gatewayInfoToDiscovered(it) }
    }

    override suspend fun connect(target: AdapterConnectionTarget) = mutex.withLock {
        if (target.adapterId != adapterId) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "ScreenLogicAdapter rejected foreign target (adapterId=${target.adapterId})."
            )
            throw IllegalArgumentException(
                "ScreenLogicAdapter only accepts ScreenLogic connection targets, got ${target::class.simpleName}"
            )
        }
        disconnectInternal()
        // Do not reset session unit here if SiteSession re-applies after connect;
        // default UNKNOWN until confirmTemperatureUnit is called.
        sessionTemperatureUnit = TemperatureUnit.UNKNOWN
        _connection.value = ConnectionStatus.Connecting
        try {
            when (target) {
                is ScreenLogicLocalTarget -> {
                    val gw = ScreenLogicMapper.discoveredToGatewayInfo(target.gateway, isRemote = false)
                    // Password is not retained on this adapter after client construction.
                    val c = ScreenLogicClient(gw, target.password)
                    c.connect()
                    client = c
                    activePath = ConnectionPath.LOCAL_LAN
                    activeLabel = target.gateway.displayName
                    activeAddress = target.gateway.address
                    activePort = target.gateway.port
                    val snap = pullStatus(c)
                    _snapshot.value = snap
                    _connection.value = ConnectionStatus.ConnectedLocal(
                        gatewayLabel = activeLabel,
                        address = activeAddress,
                        port = activePort
                    )
                }
                is ScreenLogicRemoteTarget -> {
                    val gwInfo = RemoteLogin.resolveGateway(target.systemCodeForConnect())
                    val c = ScreenLogicClient(gwInfo, target.password)
                    try {
                        c.connect()
                    } catch (e: ScreenLogicException) {
                        if (e.message?.contains("Login rejected", ignoreCase = true) == true) {
                            _connection.value = ConnectionStatus.AuthenticationRequired
                            throw e
                        }
                        throw e
                    }
                    client = c
                    activePath = ConnectionPath.REMOTE_MANUFACTURER
                    activeLabel = gwInfo.name
                    activeAddress = gwInfo.address
                    activePort = gwInfo.port
                    val snap = pullStatus(c)
                    _snapshot.value = snap
                    _connection.value = ConnectionStatus.ConnectedRemote(
                        systemName = activeLabel,
                        address = activeAddress,
                        port = activePort
                    )
                }
                else -> {
                    throw IllegalArgumentException(
                        "ScreenLogicAdapter cannot open ${target::class.simpleName}."
                    )
                }
            }
        } catch (e: Exception) {
            client = null
            if (_connection.value !is ConnectionStatus.AuthenticationRequired) {
                // Never include target object (may hold password) in the failure message.
                _connection.value = ConnectionStatus.ConnectionFailed(
                    e.message ?: "Failed to connect via ScreenLogic"
                )
            }
            throw e
        }
    }

    override suspend fun disconnect() = mutex.withLock {
        disconnectInternal()
        sessionTemperatureUnit = TemperatureUnit.UNKNOWN
        _connection.value = ConnectionStatus.Disconnected
    }

    override suspend fun refresh(): SiteSnapshot = mutex.withLock {
        val c = client ?: throw IllegalStateException("Not connected")
        try {
            val snap = pullStatus(c)
            _snapshot.value = snap
            _connection.value = when (activePath) {
                ConnectionPath.LOCAL_LAN -> ConnectionStatus.ConnectedLocal(
                    activeLabel, activeAddress, activePort
                )
                ConnectionPath.REMOTE_MANUFACTURER -> ConnectionStatus.ConnectedRemote(
                    activeLabel, activeAddress, activePort
                )
                else -> _connection.value
            }
            snap
        } catch (e: Exception) {
            _connection.value = ConnectionStatus.StaleOrDegraded(
                lastPath = activePath,
                reason = e.message ?: "Refresh failed",
                lastSuccessAtMs = _snapshot.value?.asOfMs
            )
            throw e
        }
    }

    override suspend fun sendCommand(command: DomainCommand) {
        mutex.withLock {
            val c = client ?: throw IllegalStateException("Not connected")
            when (command.kind) {
                DomainCommandKind.SET_CIRCUIT -> {
                    val wireId = command.circuitId?.let { ScreenLogicIds.protocolCircuitId(it) }
                        ?: error("Invalid circuit id for ScreenLogic")
                    val on = command.circuitOn ?: error("circuitOn required")
                    c.setCircuitState(wireId, on)
                }
                DomainCommandKind.SET_HEAT_SETPOINT -> {
                    val body = command.bodyId?.let { ScreenLogicIds.protocolBodyIndex(it) }
                        ?: error("Invalid body id for ScreenLogic")
                    val temp = command.temperature ?: error("temperature required")
                    c.setHeatSetPoint(body, temp.value)
                }
                DomainCommandKind.SET_HEAT_MODE -> {
                    val body = command.bodyId?.let { ScreenLogicIds.protocolBodyIndex(it) }
                        ?: error("Invalid body id for ScreenLogic")
                    val mode = command.heatMode ?: error("heatMode required")
                    c.setHeatMode(body, ScreenLogicHeatMapper.toProtocol(mode))
                }
                DomainCommandKind.SEND_LIGHT_PROGRAM -> {
                    val code = command.lightProgramId?.let { ScreenLogicLightPrograms.protocolCode(it) }
                        ?: error("Unknown ScreenLogic light program")
                    c.sendLightCommand(code)
                }
            }
            Unit
        }
    }

    private suspend fun pullStatus(c: ScreenLogicClient): SiteSnapshot {
        try {
            c.refreshControllerConfig()
        } catch (_: Exception) {
        }
        var status = c.getPoolStatus()
        val version = try {
            c.getVersion()
        } catch (_: Exception) {
            null
        }
        status = status.copy(version = version)
        return ScreenLogicMapper.toDomain(
            status,
            activePath,
            temperatureUnit = sessionTemperatureUnit
        )
    }

    private suspend fun disconnectInternal() {
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        client = null
    }
}
