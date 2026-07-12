package com.pentaircontrol.pool.adapter.simulator

import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ConnectionTarget
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Configurable in-process equipment simulator. Never talks to real hardware.
 * Capabilities and body set are configurable for limited-system tests.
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
        /** Which bodies to expose: POOL, SPA, or both. */
        val bodyKinds: Set<BodyKind> = setOf(BodyKind.POOL, BodyKind.SPA),
        val supportCircuits: Boolean = true,
        val supportHeat: Boolean = true,
        val supportLights: Boolean = true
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

    override suspend fun connect(target: ConnectionTarget) = mutex.withLock {
        _connection.value = ConnectionStatus.Connecting
        delay(20)
        if (target !is ConnectionTarget.Simulator) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "SimulatorAdapter only accepts ConnectionTarget.Simulator"
            )
            throw IllegalArgumentException("SimulatorAdapter only accepts simulator targets")
        }
        connected = true
        commandsSent = 0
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
            if (body.heatActive && cur < set) body.copy(currentTemp = cur + 1) else body
        }
        return current.copy(bodies = bodies, asOfMs = System.currentTimeMillis())
    }

    companion object {
        const val ADAPTER_ID = "westcurrent.simulator"

        fun bodyId(kind: BodyKind): BodyId = when (kind) {
            BodyKind.POOL -> BodyId("simulator:body:pool")
            BodyKind.SPA -> BodyId("simulator:body:spa")
            BodyKind.OTHER -> BodyId("simulator:body:other")
        }

        fun circuitId(key: String): CircuitId = CircuitId("simulator:circuit:$key")

        fun lightId(key: String): LightProgramId = LightProgramId("simulator:light:$key")

        fun initialSnapshot(config: Config): SiteSnapshot {
            val bodies = buildList {
                if (BodyKind.POOL in config.bodyKinds) {
                    add(
                        BodyState(
                            id = bodyId(BodyKind.POOL),
                            kind = BodyKind.POOL,
                            displayName = "Pool",
                            currentTemp = 82,
                            heatSetPoint = 86,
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
                            currentTemp = 97,
                            heatSetPoint = 100,
                            heatMode = HeatMode.HEATER,
                            heatActive = true,
                            supportsHeat = config.supportHeat
                        )
                    )
                }
            }
            val circuits = if (config.supportCircuits) {
                listOf(
                    CircuitState(circuitId("spa"), "Spa", isOn = true),
                    CircuitState(circuitId("waterfall"), "Waterfall", isOn = false),
                    CircuitState(circuitId("pool_light"), "Pool Light", isOn = true),
                    CircuitState(circuitId("spa_light"), "Spa Light", isOn = true),
                    CircuitState(circuitId("cleaner"), "Cleaner", isOn = false),
                    CircuitState(circuitId("pool_low"), "Pool Low", isOn = true)
                )
            } else emptyList()

            val lights = if (config.supportLights) {
                listOf(
                    LightProgram(lightId("all_off"), "All Off", LightActionCategory.OFF, ADAPTER_ID),
                    LightProgram(lightId("all_on"), "All On", LightActionCategory.ON, ADAPTER_ID),
                    LightProgram(lightId("party"), "Party", LightActionCategory.SET_PROGRAM, ADAPTER_ID),
                    LightProgram(lightId("blue"), "Blue", LightActionCategory.SET_PROGRAM, ADAPTER_ID),
                    LightProgram(lightId("hold"), "Hold", LightActionCategory.HOLD, ADAPTER_ID)
                )
            } else emptyList()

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
                airTemp = 78,
                freezeMode = false,
                chemistry = ChemistrySnapshot(pH = 7.4f, orp = 720, saltPpm = 3200),
                controllerVersion = "Simulator 1.1 (${config.profileName})",
                asOfMs = System.currentTimeMillis(),
                source = ConnectionPath.SIMULATOR,
                capabilities = SystemCapabilities(
                    commandKinds = kinds,
                    controllableCircuits = circuits.filter { it.isControllable }.map { it.id }.toSet(),
                    heatCapableBodies = bodies.filter { it.supportsHeat }.map { it.id }.toSet(),
                    lightPrograms = lights.map { it.id }.toSet()
                )
            )
        }
    }
}
