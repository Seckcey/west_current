package com.pentaircontrol.pool.data

data class GatewayInfo(
    val name: String,
    val address: String,
    val port: Int = 80,
    val type: Int = 2,
    val gatewayType: Int = 0,
    val gatewaySubtype: Int = 0,
    val isRemote: Boolean = false,
    val licenseOk: Boolean = true,
    val portOpen: Boolean = true,
    val relayOn: Boolean = false
) {
    val displayLabel: String
        get() = if (isRemote) {
            "$name · remote ($address:$port)"
        } else {
            "$name ($address:$port)"
        }
}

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

data class BodyStatus(
    val bodyId: Int,
    val name: String,
    val currentTemp: Int,
    val heatSetPoint: Int,
    val coolSetPoint: Int = 0,
    val heatMode: HeatMode,
    val heatActive: Boolean
) {
    companion object {
        fun empty(id: Int, name: String) = BodyStatus(
            bodyId = id,
            name = name,
            currentTemp = 0,
            heatSetPoint = 80,
            coolSetPoint = 0,
            heatMode = HeatMode.OFF,
            heatActive = false
        )
    }
}

data class Circuit(
    val id: Int,
    val name: String,
    val isOn: Boolean,
    val colorSet: Int = 0,
    val colorPos: Int = 0,
    val colorStagger: Int = 0,
    val hasDelay: Boolean = false
)

data class PoolStatus(
    val controllerState: Int = 0,
    val freezeMode: Boolean = false,
    val poolDelay: Int = 0,
    val spaDelay: Int = 0,
    val cleanerDelay: Int = 0,
    val airTemp: Int = 0,
    val pool: BodyStatus = BodyStatus.empty(0, "Pool"),
    val spa: BodyStatus = BodyStatus.empty(1, "Spa"),
    val circuits: List<Circuit> = emptyList(),
    val pH: Float? = null,
    val orp: Int? = null,
    val saltPpm: Int? = null,
    val version: String? = null,
    val isDemo: Boolean = false
) {
    val activeCircuitCount: Int get() = circuits.count { it.isOn }
}

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Discovering : ConnectionState()
    data object Connecting : ConnectionState()
    data class Connected(val gateway: GatewayInfo, val isDemo: Boolean = false) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}
