package com.pentaircontrol.pool.adapter.simulator

import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ConnectionTarget
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Configurable in-process equipment simulator for development and automated tests.
 * Never talks to real hardware.
 */
class SimulatorAdapter(
    private val config: Config = Config()
) : PoolSystemAdapter {

    data class Config(
        val profileName: String = "Demo EasyTouch",
        val applyDelayMs: Long = 300L,
        val failNextCommand: Boolean = false,
        val timeoutNextCommand: Boolean = false,
        /** If true, sendCommand blocks longer than typical confirm timeout without applying. */
        val hangCommandMs: Long = 0L,
        val disconnectAfterCommands: Int = 0,
        val failNextRefresh: Boolean = false
    )

    override val adapterId: String = "westcurrent.simulator"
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

    private var state = initialSnapshot(config.profileName)
    private val _snapshot = MutableStateFlow<SiteSnapshot?>(null)
    override val snapshot: StateFlow<SiteSnapshot?> = _snapshot.asStateFlow()

    override val capabilities: Set<Capability> = setOf(
        Capability.CIRCUIT_TOGGLE,
        Capability.HEAT_SETPOINT,
        Capability.HEAT_MODE,
        Capability.LIGHT_SHOW
    )

    /** Test hooks */
    fun armFailNextCommand() {
        failNext = true
    }

    fun armTimeoutNextCommand(hangMs: Long = 15_000L) {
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
        delay(50)
        if (target !is ConnectionTarget.Simulator) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "SimulatorAdapter only accepts ConnectionTarget.Simulator"
            )
            throw IllegalArgumentException("SimulatorAdapter only accepts simulator targets")
        }
        connected = true
        commandsSent = 0
        state = initialSnapshot(target.profileName)
        _snapshot.value = state
        _connection.value = ConnectionStatus.Simulator(target.profileName)
    }

    override suspend fun disconnect() = mutex.withLock {
        connected = false
        _connection.value = ConnectionStatus.Disconnected
        // Keep last snapshot for last-known-state testing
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
        // Mild heater drift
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
            // Still do not apply after hang — tests long send path
            return
        }
        if (timeoutNext) {
            timeoutNext = false
            // Write "accepted" but equipment state never changes — confirmation times out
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
                when (bodyId) {
                    0 -> current.copy(
                        pool = current.pool.copy(heatSetPoint = temp),
                        asOfMs = now
                    )
                    1 -> current.copy(
                        spa = current.spa.copy(heatSetPoint = temp),
                        asOfMs = now
                    )
                    else -> current
                }
            }
            DomainCommandKind.SET_HEAT_MODE -> {
                val bodyId = command.bodyId ?: return current
                val mode = command.heatMode ?: return current
                val active = mode != HeatMode.OFF && mode != HeatMode.DONT_CHANGE
                when (bodyId) {
                    0 -> current.copy(
                        pool = current.pool.copy(heatMode = mode, heatActive = active),
                        asOfMs = now
                    )
                    1 -> current.copy(
                        spa = current.spa.copy(heatMode = mode, heatActive = active),
                        asOfMs = now
                    )
                    else -> current
                }
            }
            DomainCommandKind.SEND_LIGHT_COMMAND -> {
                val lightsOn = command.lightCommand?.name != "ALL_OFF"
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
        val pool = current.pool
        val spa = current.spa
        val newPool = if (pool.heatActive && pool.currentTemp < pool.heatSetPoint) {
            pool.copy(currentTemp = pool.currentTemp + 1)
        } else pool
        val newSpa = if (spa.heatActive && spa.currentTemp < spa.heatSetPoint) {
            spa.copy(currentTemp = spa.currentTemp + 1)
        } else spa
        return current.copy(
            pool = newPool,
            spa = newSpa,
            asOfMs = System.currentTimeMillis()
        )
    }

    companion object {
        fun initialSnapshot(profileName: String): SiteSnapshot = SiteSnapshot(
            pool = BodyState(
                bodyId = 0,
                kind = BodyKind.POOL,
                displayName = "Pool",
                currentTemp = 82,
                heatSetPoint = 86,
                heatMode = HeatMode.OFF,
                heatActive = false
            ),
            spa = BodyState(
                bodyId = 1,
                kind = BodyKind.SPA,
                displayName = "Spa",
                currentTemp = 97,
                heatSetPoint = 100,
                heatMode = HeatMode.HEATER,
                heatActive = true
            ),
            airTemp = 78,
            freezeMode = false,
            circuits = listOf(
                CircuitState(500, "Spa", isOn = true),
                CircuitState(501, "Waterfall", isOn = false),
                CircuitState(502, "Pool Light", isOn = true),
                CircuitState(503, "Spa Light", isOn = true),
                CircuitState(504, "Cleaner", isOn = false),
                CircuitState(505, "Pool Low", isOn = true),
                CircuitState(506, "Yard Light", isOn = false),
                CircuitState(508, "Pool High", isOn = false)
            ),
            chemistry = ChemistrySnapshot(pH = 7.4f, orp = 720, saltPpm = 3200),
            controllerVersion = "Simulator 1.0 ($profileName)",
            asOfMs = System.currentTimeMillis(),
            source = ConnectionPath.SIMULATOR
        )
    }
}
