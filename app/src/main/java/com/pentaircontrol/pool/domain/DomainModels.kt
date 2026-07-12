package com.pentaircontrol.pool.domain

/**
 * Vendor-neutral domain model for WestCurrent.
 * Must not contain Pentair/ScreenLogic packet codes or protocol types.
 */

enum class HeatMode(val code: Int, val label: String) {
    OFF(0, "Off"),
    SOLAR(1, "Solar"),
    SOLAR_PREFERRED(2, "Solar Preferred"),
    HEATER(3, "Heater"),
    DONT_CHANGE(4, "Don't Change");

    companion object {
        fun fromCode(code: Int): HeatMode =
            entries.firstOrNull { it.code == code } ?: OFF
    }
}

enum class LightCommand(val code: Int, val label: String) {
    ALL_OFF(0, "All Off"),
    ALL_ON(1, "All On"),
    COLOR_SET(2, "Color Set"),
    COLOR_SYNC(3, "Color Sync"),
    COLOR_SWIM(4, "Color Swim"),
    PARTY(5, "Party"),
    ROMANCE(6, "Romance"),
    CARIBBEAN(7, "Caribbean"),
    AMERICAN(8, "American"),
    SUNSET(9, "Sunset"),
    ROYAL(10, "Royal"),
    SAVE(11, "Save Color"),
    RECALL(12, "Recall Color"),
    BLUE(13, "Blue"),
    GREEN(14, "Green"),
    RED(15, "Red"),
    WHITE(16, "White"),
    MAGENTA(17, "Magenta"),
    THUMPER(18, "Thumper"),
    NEXT_MODE(19, "Next Mode"),
    RESET(20, "Reset"),
    HOLD(21, "Hold");
}

enum class BodyKind { POOL, SPA, OTHER }

enum class ConnectionPath {
    LOCAL_LAN,
    REMOTE_MANUFACTURER,
    SIMULATOR,
    CACHED,
    UNKNOWN
}

/**
 * Normalized connection lifecycle for UI and session logic.
 */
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

enum class CommandLifecycle {
    Pending,
    Applied,
    Failed,
    TimedOut
}

enum class DomainCommandKind {
    SET_CIRCUIT,
    SET_HEAT_SETPOINT,
    SET_HEAT_MODE,
    SEND_LIGHT_COMMAND
}

/**
 * Desired-state intent. Confirmation uses reported equipment state, not TCP write alone.
 */
data class DomainCommand(
    val id: String,
    val kind: DomainCommandKind,
    val circuitId: Int? = null,
    val circuitOn: Boolean? = null,
    val bodyId: Int? = null,
    val temperature: Int? = null,
    val heatMode: HeatMode? = null,
    val lightCommand: LightCommand? = null,
    val elevatedHeatConfirmed: Boolean = false,
    val issuedAtMs: Long = System.currentTimeMillis()
)

data class CommandReceipt(
    val command: DomainCommand,
    val lifecycle: CommandLifecycle,
    val message: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class BodyState(
    val bodyId: Int,
    val kind: BodyKind,
    val displayName: String,
    val currentTemp: Int,
    val heatSetPoint: Int,
    val coolSetPoint: Int = 0,
    val heatMode: HeatMode,
    val heatActive: Boolean
)

data class CircuitState(
    val id: Int,
    val displayName: String,
    val isOn: Boolean,
    val hasDelay: Boolean = false
)

data class ChemistrySnapshot(
    val pH: Float? = null,
    val orp: Int? = null,
    val saltPpm: Int? = null
)

/**
 * Reported equipment snapshot from an adapter. Never optimistically mutated by UI intents.
 */
data class SiteSnapshot(
    val pool: BodyState,
    val spa: BodyState,
    val airTemp: Int = 0,
    val freezeMode: Boolean = false,
    val circuits: List<CircuitState> = emptyList(),
    val chemistry: ChemistrySnapshot = ChemistrySnapshot(),
    val controllerVersion: String? = null,
    val asOfMs: Long = System.currentTimeMillis(),
    val source: ConnectionPath = ConnectionPath.UNKNOWN
) {
    val activeCircuitCount: Int get() = circuits.count { it.isOn }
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
    LIGHT_SHOW,
    LOCAL_DISCOVERY,
    REMOTE_ACCESS
}
