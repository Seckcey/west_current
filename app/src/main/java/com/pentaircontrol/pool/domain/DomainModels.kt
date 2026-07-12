package com.pentaircontrol.pool.domain

/**
 * Vendor-neutral domain model for WestCurrent.
 *
 * Rules (Phase 1.1):
 * - No ScreenLogic / Pentair / Jandy packet numbers
 * - Identifiers are opaque stable strings
 * - Bodies are a collection (pool-only, spa-only, multi-body OK)
 * - Light programs are adapter-declared, not global protocol enums
 */

/** Opaque stable body identifier (e.g. "screenlogic:body:0"). Do not parse protocol numbers from this. */
@JvmInline
value class BodyId(val value: String) {
    override fun toString(): String = value
}

/** Opaque stable circuit identifier. */
@JvmInline
value class CircuitId(val value: String) {
    override fun toString(): String = value
}

/** Opaque stable light program identifier declared by an adapter. */
@JvmInline
value class LightProgramId(val value: String) {
    override fun toString(): String = value
}

/** Semantic heat modes only — no vendor codes. */
enum class HeatMode(val label: String) {
    OFF("Off"),
    SOLAR("Solar"),
    SOLAR_PREFERRED("Solar Preferred"),
    HEATER("Heater"),
    DONT_CHANGE("Don't Change")
}

/** General light action categories (not vendor program names). */
enum class LightActionCategory {
    ON,
    OFF,
    SYNCHRONIZE,
    SET_PROGRAM,
    HOLD,
    RECALL,
    OTHER
}

/**
 * Adapter-declared light action / program. Protocol values live only in the owning adapter.
 */
data class LightProgram(
    val id: LightProgramId,
    val displayName: String,
    val category: LightActionCategory,
    val adapterId: String
)

enum class BodyKind { POOL, SPA, OTHER }

enum class ConnectionPath {
    LOCAL_LAN,
    REMOTE_MANUFACTURER,
    SIMULATOR,
    CACHED,
    UNKNOWN
}

sealed class ConnectionStatus {
    data object Disconnected : ConnectionStatus()
    data object Connecting : ConnectionStatus()
    data class ConnectedLocal(
        val gatewayLabel: String,
        val address: String,
        val port: Int
    ) : ConnectionStatus()

    data class ConnectedRemote(
        val systemName: String,
        val address: String,
        val port: Int
    ) : ConnectionStatus()

    data class Simulator(val profileName: String) : ConnectionStatus()
    data object Reconnecting : ConnectionStatus()
    data class StaleOrDegraded(
        val lastPath: ConnectionPath,
        val reason: String,
        val lastSuccessAtMs: Long?
    ) : ConnectionStatus()

    data object AuthenticationRequired : ConnectionStatus()
    data class ConnectionFailed(val message: String) : ConnectionStatus()

    val isLiveConnected: Boolean
        get() = this is ConnectedLocal || this is ConnectedRemote || this is Simulator

    val path: ConnectionPath
        get() = when (this) {
            is ConnectedLocal -> ConnectionPath.LOCAL_LAN
            is ConnectedRemote -> ConnectionPath.REMOTE_MANUFACTURER
            is Simulator -> ConnectionPath.SIMULATOR
            is StaleOrDegraded -> lastPath
            else -> ConnectionPath.UNKNOWN
        }

    val displayLabel: String
        get() = when (this) {
            Disconnected -> "Disconnected"
            Connecting -> "Connecting…"
            is ConnectedLocal -> "Local · $gatewayLabel"
            is ConnectedRemote -> "Remote · $systemName"
            is Simulator -> "Simulator · $profileName"
            Reconnecting -> "Reconnecting…"
            is StaleOrDegraded -> "Stale · $reason"
            AuthenticationRequired -> "Authentication required"
            is ConnectionFailed -> "Connection failed"
        }
}

/**
 * Command lifecycle with honest unverified transport outcomes.
 */
enum class CommandLifecycle {
    /** Waiting for evidence of application. */
    Pending,
    /** Reported equipment state confirms the request. */
    Applied,
    /** Transport accepted / session healthy, but controller exposes no proof of result. */
    SentUnverified,
    /** Submission failed. */
    Failed,
    /** Expected confirmation did not arrive. */
    TimedOut
}

enum class ConfirmationEvidence {
    REPORTED_STATE,
    TRANSPORT_ACK,
    REFRESH_ONLY,
    NO_CHANNEL
}

enum class DomainCommandKind {
    SET_CIRCUIT,
    SET_HEAT_SETPOINT,
    SET_HEAT_MODE,
    SEND_LIGHT_PROGRAM
}

data class DomainCommand(
    val id: String,
    val kind: DomainCommandKind,
    val circuitId: CircuitId? = null,
    val circuitOn: Boolean? = null,
    val bodyId: BodyId? = null,
    val temperature: Int? = null,
    val heatMode: HeatMode? = null,
    val lightProgramId: LightProgramId? = null,
    val elevatedHeatConfirmed: Boolean = false,
    val issuedAtMs: Long = System.currentTimeMillis()
) {
    /** Key used for target-scoped command coordination. */
    fun targetKey(): String = when (kind) {
        DomainCommandKind.SET_CIRCUIT -> "circuit:${circuitId?.value}"
        DomainCommandKind.SET_HEAT_SETPOINT,
        DomainCommandKind.SET_HEAT_MODE -> "body:${bodyId?.value}"
        DomainCommandKind.SEND_LIGHT_PROGRAM -> "light:${lightProgramId?.value ?: "group"}"
    }
}

data class CommandReceipt(
    val command: DomainCommand,
    val lifecycle: CommandLifecycle,
    val message: String? = null,
    val evidence: ConfirmationEvidence? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class BodyState(
    val id: BodyId,
    val kind: BodyKind,
    val displayName: String,
    val currentTemp: Int? = null,
    val heatSetPoint: Int? = null,
    val coolSetPoint: Int? = null,
    val heatMode: HeatMode? = null,
    val heatActive: Boolean = false,
    val supportsHeat: Boolean = true
)

data class CircuitState(
    val id: CircuitId,
    val displayName: String,
    val isOn: Boolean,
    val isControllable: Boolean = true,
    val hasDelay: Boolean = false
)

data class ChemistrySnapshot(
    val pH: Float? = null,
    val orp: Int? = null,
    val saltPpm: Int? = null
)

/**
 * Active-system capabilities derived by the adapter from configuration / known support.
 * Empty sets mean "none", not "everything".
 */
data class SystemCapabilities(
    val commandKinds: Set<DomainCommandKind> = emptySet(),
    val controllableCircuits: Set<CircuitId> = emptySet(),
    val heatCapableBodies: Set<BodyId> = emptySet(),
    val lightPrograms: Set<LightProgramId> = emptySet()
) {
    fun supports(kind: DomainCommandKind): Boolean = kind in commandKinds
}

/**
 * Reported equipment snapshot. Bodies are a list — pool-only and spa-only are valid.
 */
data class SiteSnapshot(
    val bodies: List<BodyState> = emptyList(),
    val circuits: List<CircuitState> = emptyList(),
    val lightPrograms: List<LightProgram> = emptyList(),
    val airTemp: Int = 0,
    val freezeMode: Boolean = false,
    val chemistry: ChemistrySnapshot = ChemistrySnapshot(),
    val controllerVersion: String? = null,
    val asOfMs: Long = System.currentTimeMillis(),
    val source: ConnectionPath = ConnectionPath.UNKNOWN,
    val capabilities: SystemCapabilities = SystemCapabilities()
) {
    val activeCircuitCount: Int get() = circuits.count { it.isOn }

    fun body(id: BodyId): BodyState? = bodies.find { it.id == id }
    fun circuit(id: CircuitId): CircuitState? = circuits.find { it.id == id }
    fun lightProgram(id: LightProgramId): LightProgram? = lightPrograms.find { it.id == id }

    fun primaryPool(): BodyState? = bodies.find { it.kind == BodyKind.POOL }
    fun primarySpa(): BodyState? = bodies.find { it.kind == BodyKind.SPA }
}

data class DiscoveredGateway(
    val id: String,
    val displayName: String,
    val address: String,
    val port: Int,
    val path: ConnectionPath = ConnectionPath.LOCAL_LAN
)

sealed class ConnectionTarget {
    data class Local(val gateway: DiscoveredGateway, val password: String = "") : ConnectionTarget()
    data class Remote(val systemCode: String, val password: String = "") : ConnectionTarget()
    data class Simulator(val profileName: String = "Demo EasyTouch") : ConnectionTarget()
}

enum class Capability {
    CIRCUIT_TOGGLE,
    HEAT_SETPOINT,
    HEAT_MODE,
    LIGHT_COMMAND,
    LOCAL_DISCOVERY,
    REMOTE_ACCESS
}

/**
 * Result of preflight / submit before or without recording equipment failure.
 */
sealed class CommandPreflight {
    data class Proceed(val receipt: CommandReceipt) : CommandPreflight()
    data class Rejected(val reason: String) : CommandPreflight()
    data class ConfirmationRequired(val reason: String) : CommandPreflight()
}
