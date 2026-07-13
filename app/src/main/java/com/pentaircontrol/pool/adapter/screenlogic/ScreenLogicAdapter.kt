package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ControllerPreferenceIdentityProvider
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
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
 *
 * Temperature unit precedence for snapshots:
 * 1. Controller-reported unit from [ScreenLogicClient.configuredTemperatureUnit]
 * 2. [fallbackTemperatureUnit] (session / saved preference)
 * 3. [TemperatureUnit.UNKNOWN]
 *
 * Saved/manual fallbacks never override a valid controller-reported unit.
 *
 * Preference identity comes only from the controller-reported CTRLCONFIG ID
 * (see [controllerPreferenceIdentity]) — never from system codes, passwords,
 * addresses, ports, or targets.
 */
class ScreenLogicAdapter : PoolSystemAdapter, ControllerPreferenceIdentityProvider {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val displayName: String = "Pentair ScreenLogic"

    private val mutex = Mutex()
    private var client: ScreenLogicClient? = null
    private var activePath: ConnectionPath = ConnectionPath.UNKNOWN
    private var activeLabel: String = ""
    private var activeAddress: String = ""
    private var activePort: Int = 0

    /**
     * Fallback only — used when the controller has not reported a scale.
     * Never overrides [ScreenLogicClient.configuredTemperatureUnit].
     */
    private var fallbackTemperatureUnit: TemperatureUnit = TemperatureUnit.UNKNOWN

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

    /** Controller-reported unit for the active client, if known. */
    fun controllerReportedTemperatureUnit(): TemperatureUnit? =
        client?.configuredTemperatureUnit

    /**
     * Stable per-controller preference identity from the controller-reported
     * CTRLCONFIG ID (unsigned decimal). Identical for local and remote
     * connections to the same controller; unaffected by DHCP address changes or
     * system-code edits. Null until the controller reports its ID — callers must
     * then keep preferences session-only.
     *
     * Sentinel values (0 and 0xFFFFFFFF) are treated as untrustworthy — some
     * firmware reports placeholder IDs, and a shared placeholder would let one
     * controller's saved preference bleed onto another. Those sessions stay
     * session-only.
     */
    override fun controllerPreferenceIdentity(): String? =
        identityFromControllerId(client?.controllerId)

    /**
     * Set fallback unit used only when the controller has not reported a scale.
     * Does not erase a controller-reported unit on the current snapshot.
     */
    fun setFallbackTemperatureUnit(unit: TemperatureUnit) {
        fallbackTemperatureUnit = unit
        val configured = client?.configuredTemperatureUnit
        if (configured != null) {
            // Keep authoritative controller labeling.
            _snapshot.value = _snapshot.value?.withConfirmedUnit(
                configured,
                TemperatureUnitSource.CONTROLLER
            )
            return
        }
        if (unit == TemperatureUnit.UNKNOWN) {
            _snapshot.value = _snapshot.value?.withConfirmedUnit(
                TemperatureUnit.UNKNOWN,
                TemperatureUnitSource.UNKNOWN
            )
        } else {
            _snapshot.value = _snapshot.value?.withConfirmedUnit(
                unit,
                TemperatureUnitSource.SAVED_OR_SESSION
            )
        }
    }

    /** Clears fallback only; controller-reported unit remains if present. */
    fun clearFallbackTemperatureUnit() {
        setFallbackTemperatureUnit(TemperatureUnit.UNKNOWN)
    }

    /** @deprecated Use [setFallbackTemperatureUnit]. Kept for call-site compatibility. */
    fun confirmTemperatureUnit(unit: TemperatureUnit) = setFallbackTemperatureUnit(unit)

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
        // Fallback may already have been set by SiteSession before connect; keep it.
        _connection.value = ConnectionStatus.Connecting
        try {
            when (target) {
                is ScreenLogicLocalTarget -> {
                    val gw = ScreenLogicMapper.discoveredToGatewayInfo(target.gateway, isRemote = false)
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
                _connection.value = ConnectionStatus.ConnectionFailed(
                    e.message ?: "Failed to connect via ScreenLogic"
                )
            }
            throw e
        }
    }

    override suspend fun disconnect() = mutex.withLock {
        disconnectInternal()
        fallbackTemperatureUnit = TemperatureUnit.UNKNOWN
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

    private fun effectiveUnit(c: ScreenLogicClient): Pair<TemperatureUnit, TemperatureUnitSource> {
        val configured = c.configuredTemperatureUnit
        if (configured != null) {
            return configured to TemperatureUnitSource.CONTROLLER
        }
        val fallback = fallbackTemperatureUnit
        if (fallback != TemperatureUnit.UNKNOWN) {
            return fallback to TemperatureUnitSource.SAVED_OR_SESSION
        }
        return TemperatureUnit.UNKNOWN to TemperatureUnitSource.UNKNOWN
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
        val (unit, unitSource) = effectiveUnit(c)
        return ScreenLogicMapper.toDomain(
            status,
            activePath,
            temperatureUnit = unit,
            circuitConfig = c.circuitConfigRecords()
        ).copy(temperatureUnitSource = unitSource)
    }

    private suspend fun disconnectInternal() {
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        client = null
    }

    companion object {
        /**
         * Identity derivation from a controller-reported ID. Sentinel/placeholder
         * IDs (0, 0xFFFFFFFF) yield null so those sessions remain session-only.
         */
        internal fun identityFromControllerId(id: Long?): String? =
            id?.takeIf { it != 0L && it != 0xFFFF_FFFFL }
                ?.let { "pentair.screenlogic:controller:$it" }
    }
}
