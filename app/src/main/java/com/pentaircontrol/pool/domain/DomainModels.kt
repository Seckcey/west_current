package com.pentaircontrol.pool.domain

/**
 * Vendor-neutral domain model for WestCurrent.
 *
 * Rules (Phase 1.1 + 1.2):
 * - No ScreenLogic / Pentair / Jandy packet numbers
 * - Identifiers are opaque stable strings
 * - Bodies are a collection (pool-only, spa-only, multi-body OK)
 * - Light programs are adapter-declared and bound to light targets
 * - Connection targets are adapter-owned (see [AdapterConnectionTarget])
 * - Temperatures always carry an explicit unit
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

/**
 * Opaque stable lighting target / group identifier.
 * Commands coordinate by this id, not by the selected program.
 */
@JvmInline
value class LightTargetId(val value: String) {
    override fun toString(): String = value
}

/** Explicit temperature scale. Never infer from locale or value magnitude. */
enum class TemperatureUnit {
    FAHRENHEIT,
    CELSIUS,
    UNKNOWN
}

/**
 * Temperature with mandatory unit. Never display a bare ° without F/C.
 */
data class Temperature(
    val value: Int,
    val unit: TemperatureUnit
) {
    /** Explicit display: "86°F", "30°C", or "86°?" when unknown. */
    fun format(): String = when (unit) {
        TemperatureUnit.FAHRENHEIT -> "${value}°F"
        TemperatureUnit.CELSIUS -> "${value}°C"
        TemperatureUnit.UNKNOWN -> "${value}°?"
    }

    fun isKnown(): Boolean = unit != TemperatureUnit.UNKNOWN

    companion object {
        fun fahrenheit(value: Int) = Temperature(value, TemperatureUnit.FAHRENHEIT)
        fun celsius(value: Int) = Temperature(value, TemperatureUnit.CELSIUS)
        fun unknown(value: Int) = Temperature(value, TemperatureUnit.UNKNOWN)
    }
}

/** Centralized conversion helpers (tested). Not applied silently by SafetyPolicy. */
object TemperatureConversion {
    fun fahrenheitToCelsius(f: Int): Int = ((f - 32) * 5) / 9
    fun celsiusToFahrenheit(c: Int): Int = (c * 9) / 5 + 32

    fun convert(temp: Temperature, to: TemperatureUnit): Temperature? {
        if (temp.unit == TemperatureUnit.UNKNOWN || to == TemperatureUnit.UNKNOWN) return null
        if (temp.unit == to) return temp
        return when {
            temp.unit == TemperatureUnit.FAHRENHEIT && to == TemperatureUnit.CELSIUS ->
                Temperature.celsius(fahrenheitToCelsius(temp.value))
            temp.unit == TemperatureUnit.CELSIUS && to == TemperatureUnit.FAHRENHEIT ->
                Temperature.fahrenheit(celsiusToFahrenheit(temp.value))
            else -> null
        }
    }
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
 * Bound to a [LightTargetId] so coordination is by target, not program.
 */
data class LightProgram(
    val id: LightProgramId,
    val displayName: String,
    val category: LightActionCategory,
    val adapterId: String,
    val targetId: LightTargetId
)

/**
 * Controllable lighting target or group. Programs available for this target are listed
 * via [programIds]; adapters may expose one or many targets.
 */
data class LightTarget(
    val id: LightTargetId,
    val displayName: String,
    val adapterId: String,
    val programIds: Set<LightProgramId>
)

enum class BodyKind { POOL, SPA, OTHER }

enum class ConnectionPath {
    LOCAL_LAN,
    REMOTE_MANUFACTURER,
    SIMULATOR,
    CACHED,
    UNKNOWN
}

/**
 * Vendor-neutral connection target boundary.
 * Concrete types live with their adapters (ScreenLogic local/remote, Simulator, future Jandy).
 * Shared domain must not grow vendor-specific sealed login variants.
 */
interface AdapterConnectionTarget {
    val adapterId: String
    val path: ConnectionPath
    val displayLabel: String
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
    val temperature: Temperature? = null,
    val heatMode: HeatMode? = null,
    val lightProgramId: LightProgramId? = null,
    val lightTargetId: LightTargetId? = null,
    val elevatedHeatConfirmed: Boolean = false,
    val issuedAtMs: Long = System.currentTimeMillis()
) {
    /** Key used for target-scoped command coordination. */
    fun targetKey(): String = when (kind) {
        DomainCommandKind.SET_CIRCUIT -> "circuit:${circuitId?.value}"
        DomainCommandKind.SET_HEAT_SETPOINT,
        DomainCommandKind.SET_HEAT_MODE -> "body:${bodyId?.value}"
        // Coordinate by lighting target/group — not program id (Party vs Romance are same target).
        DomainCommandKind.SEND_LIGHT_PROGRAM ->
            "light-target:${lightTargetId?.value ?: "unspecified"}"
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
    val currentTemp: Temperature? = null,
    val heatSetPoint: Temperature? = null,
    val coolSetPoint: Temperature? = null,
    val heatMode: HeatMode? = null,
    val heatActive: Boolean = false,
    val supportsHeat: Boolean = true
)

/**
 * Vendor-neutral semantic role of a circuit, derived by the owning adapter from
 * controller-reported metadata. Never parsed from names or protocol IDs in
 * domain/UI code.
 */
enum class CircuitRole {
    POOL,
    SECOND_POOL,
    SPA,
    SECOND_SPA,
    CLEANER,
    LIGHT,
    VALVE,
    SPILLWAY,
    FEATURE,
    GENERIC,
    OTHER
}

/**
 * Where a circuit may be presented. Decided conservatively by the adapter:
 * - [HIDDEN] only when the controller explicitly marks it don't-show/invalid.
 *   (Same-ID duplicate records never reach the domain at all — the adapter
 *   collapses them to the first record and notes the collapse in diagnostics.)
 * - [EQUIPMENT_ONLY] for secondary variants (and technically-suffixed duplicate
 *   labels) that shouldn't be everyday quick controls but remain real,
 *   addressable hardware.
 * - [PRIMARY] otherwise. Distinct circuit IDs are never merged.
 */
enum class CircuitVisibility {
    PRIMARY,
    EQUIPMENT_ONLY,
    HIDDEN
}

data class CircuitState(
    val id: CircuitId,
    val displayName: String,
    val isOn: Boolean,
    val isControllable: Boolean = true,
    val hasDelay: Boolean = false,
    /** Semantic role from controller metadata; GENERIC when unreported. */
    val role: CircuitRole = CircuitRole.GENERIC,
    /** Conservative presentation decision; PRIMARY when unreported. */
    val visibility: CircuitVisibility = CircuitVisibility.PRIMARY,
    /** Raw controller-configured name before disambiguation, when known. */
    val configuredName: String? = null,
    /**
     * Adapter-composed technical description (protocol ID, interface group,
     * device ID, …) for the Diagnostics screen only. Never credentials.
     */
    val technicalDetail: String? = null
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
    val lightPrograms: Set<LightProgramId> = emptySet(),
    val lightTargets: Set<LightTargetId> = emptySet()
) {
    fun supports(kind: DomainCommandKind): Boolean = kind in commandKinds
}

/**
 * Where [SiteSnapshot.temperatureUnit] came from.
 * Controller-reported values are authoritative over saved/manual fallbacks.
 */
enum class TemperatureUnitSource {
    /** Equipment configuration reported the scale (e.g. ScreenLogic CTRLCONFIG isCelsius). */
    CONTROLLER,
    /** Simulator / adapter-declared profile unit. */
    ADAPTER,
    /** Per-controller remembered preference or this-session confirmation. */
    SAVED_OR_SESSION,
    /** No known unit — heat setpoints blocked until confirmation or controller report. */
    UNKNOWN
}

/**
 * Reported equipment snapshot. Bodies are a list — pool-only and spa-only are valid.
 */
data class SiteSnapshot(
    val bodies: List<BodyState> = emptyList(),
    val circuits: List<CircuitState> = emptyList(),
    val lightPrograms: List<LightProgram> = emptyList(),
    val lightTargets: List<LightTarget> = emptyList(),
    val airTemp: Temperature? = null,
    val freezeMode: Boolean = false,
    val chemistry: ChemistrySnapshot = ChemistrySnapshot(),
    val controllerVersion: String? = null,
    val asOfMs: Long = System.currentTimeMillis(),
    val source: ConnectionPath = ConnectionPath.UNKNOWN,
    val capabilities: SystemCapabilities = SystemCapabilities(),
    /**
     * System temperature unit for this snapshot.
     * UNKNOWN means heat setpoint submission must wait for confirmation or controller report.
     */
    val temperatureUnit: TemperatureUnit = TemperatureUnit.UNKNOWN,
    /** Provenance for [temperatureUnit] — drives Settings UX and override rules. */
    val temperatureUnitSource: TemperatureUnitSource = TemperatureUnitSource.UNKNOWN
) {
    val activeCircuitCount: Int get() = circuits.count { it.isOn }

    fun body(id: BodyId): BodyState? = bodies.find { it.id == id }
    fun circuit(id: CircuitId): CircuitState? = circuits.find { it.id == id }
    fun lightProgram(id: LightProgramId): LightProgram? = lightPrograms.find { it.id == id }
    fun lightTarget(id: LightTargetId): LightTarget? = lightTargets.find { it.id == id }

    fun primaryPool(): BodyState? = bodies.find { it.kind == BodyKind.POOL }
    fun primarySpa(): BodyState? = bodies.find { it.kind == BodyKind.SPA }

    /**
     * Re-label all temperatures with an explicit unit (raw numeric values unchanged).
     * [TemperatureUnit.UNKNOWN] is allowed when forgetting a saved scale for this session.
     */
    fun withConfirmedUnit(
        unit: TemperatureUnit,
        unitSource: TemperatureUnitSource = when (unit) {
            TemperatureUnit.UNKNOWN -> TemperatureUnitSource.UNKNOWN
            else -> TemperatureUnitSource.SAVED_OR_SESSION
        }
    ): SiteSnapshot {
        fun Temperature?.relabel(): Temperature? = this?.copy(unit = unit)
        return copy(
            temperatureUnit = unit,
            temperatureUnitSource = unitSource,
            airTemp = airTemp.relabel(),
            bodies = bodies.map { b ->
                b.copy(
                    currentTemp = b.currentTemp.relabel(),
                    heatSetPoint = b.heatSetPoint.relabel(),
                    coolSetPoint = b.coolSetPoint.relabel()
                )
            }
        )
    }
}

data class DiscoveredGateway(
    val id: String,
    val displayName: String,
    val address: String,
    val port: Int,
    val path: ConnectionPath = ConnectionPath.LOCAL_LAN
)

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
