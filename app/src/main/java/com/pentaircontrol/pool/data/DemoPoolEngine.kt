package com.pentaircontrol.pool.data

/**
 * In-memory pool simulator so the app is fully usable without ScreenLogic hardware.
 */
class DemoPoolEngine {
    private var state = PoolStatus(
        controllerState = 1,
        freezeMode = false,
        airTemp = 78,
        pool = BodyStatus(
            bodyId = 0,
            name = "Pool",
            currentTemp = 82,
            heatSetPoint = 86,
            heatMode = HeatMode.OFF,
            heatActive = false
        ),
        spa = BodyStatus(
            bodyId = 1,
            name = "Spa",
            currentTemp = 97,
            heatSetPoint = 100,
            heatMode = HeatMode.HEATER,
            heatActive = true
        ),
        circuits = listOf(
            Circuit(500, "Spa", isOn = true),
            Circuit(501, "Waterfall", isOn = false),
            Circuit(502, "Pool Light", isOn = true),
            Circuit(503, "Spa Light", isOn = true),
            Circuit(504, "Cleaner", isOn = false),
            Circuit(505, "Pool Low", isOn = true),
            Circuit(506, "Yard Light", isOn = false),
            Circuit(508, "Pool High", isOn = false),
            Circuit(510, "Feature 1", isOn = false),
            Circuit(511, "Feature 2", isOn = false)
        ),
        pH = 7.4f,
        orp = 720,
        saltPpm = 3200,
        version = "Demo 1.0",
        isDemo = true
    )

    val status: PoolStatus get() = state

    fun tick() {
        // Mild simulated drift toward setpoints when heater active
        val pool = state.pool
        val spa = state.spa
        val newPool = if (pool.heatActive && pool.currentTemp < pool.heatSetPoint) {
            pool.copy(currentTemp = pool.currentTemp + 1)
        } else pool
        val newSpa = if (spa.heatActive && spa.currentTemp < spa.heatSetPoint) {
            spa.copy(currentTemp = spa.currentTemp + 1)
        } else if (!spa.heatActive && spa.currentTemp > 90) {
            spa.copy(currentTemp = spa.currentTemp - 1)
        } else spa
        state = state.copy(pool = newPool, spa = newSpa)
    }

    fun setCircuit(circuitId: Int, on: Boolean) {
        state = state.copy(
            circuits = state.circuits.map {
                if (it.id == circuitId) it.copy(isOn = on) else it
            }
        )
        // Spa circuit mirrors spa heat activity loosely
        if (circuitId == 500) {
            state = state.copy(
                spa = state.spa.copy(heatActive = on && state.spa.heatMode != HeatMode.OFF)
            )
        }
    }

    fun setHeatSetPoint(bodyId: Int, temp: Int) {
        state = when (bodyId) {
            0 -> state.copy(pool = state.pool.copy(heatSetPoint = temp.coerceIn(40, 104)))
            1 -> state.copy(spa = state.spa.copy(heatSetPoint = temp.coerceIn(40, 104)))
            else -> state
        }
    }

    fun setHeatMode(bodyId: Int, mode: HeatMode) {
        state = when (bodyId) {
            0 -> state.copy(
                pool = state.pool.copy(
                    heatMode = mode,
                    heatActive = mode != HeatMode.OFF && mode != HeatMode.DONT_CHANGE
                )
            )
            1 -> state.copy(
                spa = state.spa.copy(
                    heatMode = mode,
                    heatActive = mode != HeatMode.OFF && mode != HeatMode.DONT_CHANGE
                )
            )
            else -> state
        }
    }

    fun sendLightCommand(command: LightCommand) {
        val lightsOn = command != LightCommand.ALL_OFF
        state = state.copy(
            circuits = state.circuits.map { c ->
                if (c.name.contains("Light", ignoreCase = true)) c.copy(isOn = lightsOn) else c
            }
        )
    }
}
