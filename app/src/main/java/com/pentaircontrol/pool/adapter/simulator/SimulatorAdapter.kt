package com.pentaircontrol.pool.adapter.simulator

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTarget
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Configurable in-process equipment simulator. Never talks to real hardware.
 * Supports Fahrenheit and Celsius profiles via [Config.temperatureUnit].
 */
class SimulatorAdapter(
    private val config: Config = Config()
) : PoolSystemAdapter {

    data class Config(
        val profileName: String = "Demo EasyTouch",
        val applyDelayMs: Long = 300L,
        val failNextCommand: Boolean = false,
        val timeoutNextCommand: Boolean = false,
        val hangCommandMs: Long = 0L,
        val disconnectAfterCommands: Int = 0,
        val failNextRefresh: Boolean = false,
        val bodyKinds: Set<BodyKind> = setOf(BodyKind.POOL, BodyKind.SPA),
        val supportCircuits: Boolean = true,
        val supportHeat: Boolean = true,
        val supportLights: Boolean = true,
        /** Explicit unit for this profile — never UNKNOWN for simulator demos. */
        val temperatureUnit: TemperatureUnit = TemperatureUnit.FAHRENHEIT,
        /** Optional second independent light target for multi-target tests. */
        val dualLightTargets: Boolean = false
    )

    override val adapterId: String = ADAPTER_ID
    override val displayName: String = "WestCurrent Simulator"

    private val mutex = Mutex()
    private var connected = false
    private var commandsSent = 0
    private var failNext = config.failNextCommand
    private var timeoutNext = config.timeoutNextCommand
    private var failRefresh = config.failNextRefresh
    private var hangMs = config.hangCommandMs
    private var connectCount = 0

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    override val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private var state = initialSnapshot(config)
    private val _snapshot = MutableStateFlow<SiteSnapshot?>(null)
    override val snapshot: StateFlow<SiteSnapshot?> = _snapshot.asStateFlow()

    override val capabilities: Set<Capability>
        get() = buildSet {
            if (config.supportCircuits) add(Capability.CIRCUIT_TOGGLE)
            if (config.supportHeat) {
                add(Capability.HEAT_SETPOINT)
                add(Capability.HEAT_MODE)
            }
            if (config.supportLights) add(Capability.LIGHT_COMMAND)
        }

    /** Test/inspection: how many times [connect] completed successfully. */
    fun successfulConnectCount(): Int = connectCount

    fun armFailNextCommand() {
        failNext = true
    }

    fun armTimeoutNextCommand(hangMs: Long = 0L) {
        timeoutNext = true
        this.hangMs = hangMs
    }

    fun armFailNextRefresh() {
        failRefresh = true
    }

    fun forceConnectionLoss(reason: String = "Simulated connection loss") {
        connected = false
        _connection.value = ConnectionStatus.StaleOrDegraded(
            lastPath = ConnectionPath.SIMULATOR,
            reason = reason,
            lastSuccessAtMs = _snapshot.value?.asOfMs
        )
    }

    fun restoreConnection() {
        connected = true
        _connection.value = ConnectionStatus.Simulator(config.profileName)
    }

    override suspend fun connect(target: AdapterConnectionTarget) = mutex.withLock {
        _connection.value = ConnectionStatus.Connecting
        delay(20)
        if (target.adapterId != adapterId || target !is SimulatorConnectionTarget) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "SimulatorAdapter only accepts SimulatorConnectionTarget"
            )
            throw IllegalArgumentException(
                "SimulatorAdapter only accepts SimulatorConnectionTarget, got ${target::class.simpleName}"
            )
        }
        connected = true
        commandsSent = 0
        connectCount++
        state = initialSnapshot(config.copy(profileName = target.profileName))
        _snapshot.value = state
        _connection.value = ConnectionStatus.Simulator(target.profileName)
    }

    override suspend fun disconnect() = mutex.withLock {
        connected = false
        _connection.value = ConnectionStatus.Disconnected
    }

    override suspend fun refresh(): SiteSnapshot = mutex.withLock {
        if (!connected) {
            _connection.value = ConnectionStatus.StaleOrDegraded(
                lastPath = ConnectionPath.SIMULATOR,
                reason = "Simulator not connected",
                lastSuccessAtMs = _snapshot.value?.asOfMs
            )
            throw IllegalStateException("Simulator not connected")
        }
        if (failRefresh) {
            failRefresh = false
            _connection.value = ConnectionStatus.StaleOrDegraded(
                lastPath = ConnectionPath.SIMULATOR,
                reason = "Simulated refresh failure",
                lastSuccessAtMs = _snapshot.value?.asOfMs
            )
            throw IllegalStateException("Simulated refresh failure")
        }
        state = tick(state)
        _snapshot.value = state
        _connection.value = ConnectionStatus.Simulator(config.profileName)
        state
    }

    override suspend fun sendCommand(command: DomainCommand) {
        mutex.withLock {
            if (!connected) throw IllegalStateException("Simulator not connected")
            if (failNext) {
                failNext = false
                throw IllegalStateException("Simulated command failure")
            }
        }
        if (hangMs > 0) {
            val wait = hangMs
            hangMs = 0
            delay(wait)
            return
        }
        if (timeoutNext) {
            timeoutNext = false
            return
        }
        delay(config.applyDelayMs)
        mutex.withLock {
            if (!connected) throw IllegalStateException("Simulator not connected")
            state = applyCommand(state, command)
            _snapshot.value = state
            commandsSent++
            if (config.disconnectAfterCommands > 0 &&
                commandsSent >= config.disconnectAfterCommands
            ) {
                connected = false
                _connection.value = ConnectionStatus.StaleOrDegraded(
                    lastPath = ConnectionPath.SIMULATOR,
                    reason = "Simulated disconnect after command",
                    lastSuccessAtMs = state.asOfMs
                )
            }
        }
    }

    private fun applyCommand(current: SiteSnapshot, command: DomainCommand): SiteSnapshot {
        val now = System.currentTimeMillis()
        return when (command.kind) {
            DomainCommandKind.SET_CIRCUIT -> {
                val id = command.circuitId ?: return current
                val on = command.circuitOn ?: return current
                current.copy(
                    circuits = current.circuits.map {
                        if (it.id == id) it.copy(isOn = on) else it
                    },
                    asOfMs = now
                )
            }
            DomainCommandKind.SET_HEAT_SETPOINT -> {
                val bodyId = command.bodyId ?: return current
                val temp = command.temperature ?: return current
                current.copy(
                    bodies = current.bodies.map {
                        if (it.id == bodyId) it.copy(heatSetPoint = temp) else it
                    },
                    asOfMs = now
                )
            }
            DomainCommandKind.SET_HEAT_MODE -> {
                val bodyId = command.bodyId ?: return current
                val mode = command.heatMode ?: return current
                val active = mode != HeatMode.OFF && mode != HeatMode.DONT_CHANGE
                current.copy(
                    bodies = current.bodies.map {
                        if (it.id == bodyId) it.copy(heatMode = mode, heatActive = active) else it
                    },
                    asOfMs = now
                )
            }
            DomainCommandKind.SEND_LIGHT_PROGRAM -> {
                val program = command.lightProgramId?.let { current.lightProgram(it) }
                val lightsOn = program?.category != LightActionCategory.OFF
                current.copy(
                    circuits = current.circuits.map { c ->
                        if (c.displayName.contains("Light", ignoreCase = true)) {
                            c.copy(isOn = lightsOn)
                        } else c
                    },
                    asOfMs = now
                )
            }
        }
    }

    private fun tick(current: SiteSnapshot): SiteSnapshot {
        val bodies = current.bodies.map { body ->
            val set = body.heatSetPoint ?: return@map body
            val cur = body.currentTemp ?: return@map body
            if (body.heatActive && cur.value < set.value) {
                body.copy(currentTemp = cur.copy(value = cur.value + 1))
            } else body
        }
        return current.copy(bodies = bodies, asOfMs = System.currentTimeMillis())
    }

    companion object {
        const val ADAPTER_ID = "westcurrent.simulator"

        val PRIMARY_LIGHT_TARGET: LightTargetId = LightTargetId("simulator:lights:primary")
        val SECONDARY_LIGHT_TARGET: LightTargetId = LightTargetId("simulator:lights:secondary")

        fun bodyId(kind: BodyKind): BodyId = when (kind) {
            BodyKind.POOL -> BodyId("simulator:body:pool")
            BodyKind.SPA -> BodyId("simulator:body:spa")
            BodyKind.OTHER -> BodyId("simulator:body:other")
        }

        fun circuitId(key: String): CircuitId = CircuitId("simulator:circuit:$key")

        fun lightId(key: String): LightProgramId = LightProgramId("simulator:light:$key")

        fun initialSnapshot(config: Config): SiteSnapshot {
            val unit = config.temperatureUnit.let {
                if (it == TemperatureUnit.UNKNOWN) TemperatureUnit.FAHRENHEIT else it
            }
            val isC = unit == TemperatureUnit.CELSIUS

            fun t(fValue: Int, cValue: Int): Temperature =
                if (isC) Temperature.celsius(cValue) else Temperature.fahrenheit(fValue)

            val bodies = buildList {
                if (BodyKind.POOL in config.bodyKinds) {
                    add(
                        BodyState(
                            id = bodyId(BodyKind.POOL),
                            kind = BodyKind.POOL,
                            displayName = "Pool",
                            currentTemp = t(82, 28),
                            heatSetPoint = t(86, 30),
                            heatMode = HeatMode.OFF,
                            heatActive = false,
                            supportsHeat = config.supportHeat
                        )
                    )
                }
                if (BodyKind.SPA in config.bodyKinds) {
                    add(
                        BodyState(
                            id = bodyId(BodyKind.SPA),
                            kind = BodyKind.SPA,
                            displayName = "Spa",
                            currentTemp = t(97, 36),
                            heatSetPoint = t(100, 38),
                            heatMode = HeatMode.HEATER,
                            heatActive = true,
                            supportsHeat = config.supportHeat
                        )
                    )
                }
            }
            val circuits = if (config.supportCircuits) {
                listOf(
                    CircuitState(circuitId("spa"), "Spa", isOn = true, role = CircuitRole.SPA),
                    CircuitState(circuitId("waterfall"), "Waterfall", isOn = false),
                    CircuitState(
                        circuitId("pool_light"), "Pool Light", isOn = true,
                        role = CircuitRole.LIGHT
                    ),
                    CircuitState(
                        circuitId("spa_light"), "Spa Light", isOn = true,
                        role = CircuitRole.LIGHT
                    ),
                    CircuitState(
                        circuitId("cleaner"), "Cleaner", isOn = false,
                        role = CircuitRole.CLEANER
                    ),
                    CircuitState(
                        circuitId("pool_low"), "Pool Low", isOn = true,
                        role = CircuitRole.POOL
                    )
                )
            } else emptyList()

            val lights: List<LightProgram>
            val targets: List<LightTarget>
            if (config.supportLights) {
                if (config.dualLightTargets) {
                    val primaryPrograms = listOf(
                        LightProgram(lightId("all_off"), "All Off", LightActionCategory.OFF, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("party"), "Party", LightActionCategory.SET_PROGRAM, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("blue"), "Blue", LightActionCategory.SET_PROGRAM, ADAPTER_ID, PRIMARY_LIGHT_TARGET)
                    )
                    val secondaryPrograms = listOf(
                        LightProgram(lightId("sec_off"), "Sec Off", LightActionCategory.OFF, ADAPTER_ID, SECONDARY_LIGHT_TARGET),
                        LightProgram(lightId("sec_party"), "Sec Party", LightActionCategory.SET_PROGRAM, ADAPTER_ID, SECONDARY_LIGHT_TARGET)
                    )
                    lights = primaryPrograms + secondaryPrograms
                    targets = listOf(
                        LightTarget(
                            PRIMARY_LIGHT_TARGET, "Primary Lights", ADAPTER_ID,
                            primaryPrograms.map { it.id }.toSet()
                        ),
                        LightTarget(
                            SECONDARY_LIGHT_TARGET, "Secondary Lights", ADAPTER_ID,
                            secondaryPrograms.map { it.id }.toSet()
                        )
                    )
                } else {
                    lights = listOf(
                        LightProgram(lightId("all_off"), "All Off", LightActionCategory.OFF, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("all_on"), "All On", LightActionCategory.ON, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("party"), "Party", LightActionCategory.SET_PROGRAM, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("blue"), "Blue", LightActionCategory.SET_PROGRAM, ADAPTER_ID, PRIMARY_LIGHT_TARGET),
                        LightProgram(lightId("hold"), "Hold", LightActionCategory.HOLD, ADAPTER_ID, PRIMARY_LIGHT_TARGET)
                    )
                    targets = listOf(
                        LightTarget(
                            PRIMARY_LIGHT_TARGET, "Pool & Spa Lights", ADAPTER_ID,
                            lights.map { it.id }.toSet()
                        )
                    )
                }
            } else {
                lights = emptyList()
                targets = emptyList()
            }

            val kinds = buildSet {
                if (config.supportCircuits) add(DomainCommandKind.SET_CIRCUIT)
                if (config.supportHeat) {
                    add(DomainCommandKind.SET_HEAT_SETPOINT)
                    add(DomainCommandKind.SET_HEAT_MODE)
                }
                if (config.supportLights) add(DomainCommandKind.SEND_LIGHT_PROGRAM)
            }

            return SiteSnapshot(
                bodies = bodies,
                circuits = circuits,
                lightPrograms = lights,
                lightTargets = targets,
                airTemp = t(78, 26),
                freezeMode = false,
                chemistry = ChemistrySnapshot(pH = 7.4f, orp = 720, saltPpm = 3200),
                controllerVersion = "Simulator 1.2 (${config.profileName}, ${unit.name})",
                asOfMs = System.currentTimeMillis(),
                source = ConnectionPath.SIMULATOR,
                capabilities = SystemCapabilities(
                    commandKinds = kinds,
                    controllableCircuits = circuits.filter { it.isControllable }.map { it.id }.toSet(),
                    heatCapableBodies = bodies.filter { it.supportsHeat }.map { it.id }.toSet(),
                    lightPrograms = lights.map { it.id }.toSet(),
                    lightTargets = targets.map { it.id }.toSet()
                ),
                temperatureUnit = unit,
                temperatureUnitSource = TemperatureUnitSource.ADAPTER
            )
        }
    }
}
