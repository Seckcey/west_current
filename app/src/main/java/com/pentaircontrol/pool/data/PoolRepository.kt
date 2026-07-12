package com.pentaircontrol.pool.data

import com.pentaircontrol.pool.protocol.Discovery
import com.pentaircontrol.pool.protocol.RemoteLogin
import com.pentaircontrol.pool.protocol.ScreenLogicClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * High-level pool control API. Switches between live ScreenLogic client and demo mode.
 * Supports local LAN discovery and remote connect via system code (XX-XX-XX).
 */
class PoolRepository {
    private val mutex = Mutex()
    private var client: ScreenLogicClient? = null
    private var demo: DemoPoolEngine? = null

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _status = MutableStateFlow(PoolStatus())
    val status: StateFlow<PoolStatus> = _status.asStateFlow()

    private val _gateways = MutableStateFlow<List<GatewayInfo>>(emptyList())
    val gateways: StateFlow<List<GatewayInfo>> = _gateways.asStateFlow()

    suspend fun discover() {
        _connection.value = ConnectionState.Discovering
        try {
            val found = Discovery.search()
            _gateways.value = found
            if (found.isEmpty()) {
                _connection.value = ConnectionState.Error(
                    "No ScreenLogic gateways found on this Wi‑Fi network. " +
                        "Use Remote Connect with your system code, manual IP, or Demo Mode."
                )
            } else {
                _connection.value = ConnectionState.Disconnected
            }
        } catch (e: Exception) {
            _connection.value = ConnectionState.Error(e.message ?: "Discovery failed")
        }
    }

    /**
     * Remote connect using the 6-character adapter code (e.g. A1-B2-C3 / Pentair: A1-B2-C3)
     * and optional remote access password (often blank; default in ScreenLogic is often 1234).
     */
    suspend fun connectRemote(systemCode: String, password: String = "") {
        _connection.value = ConnectionState.Connecting
        try {
            val gateway = RemoteLogin.resolveGateway(systemCode)
            connect(gateway, password)
        } catch (e: Exception) {
            client = null
            _connection.value = ConnectionState.Error(
                e.message ?: "Remote connect failed for $systemCode"
            )
        }
    }

    suspend fun connect(gateway: GatewayInfo, password: String = "") = mutex.withLock {
        disconnectInternal()
        _connection.value = ConnectionState.Connecting
        try {
            val c = ScreenLogicClient(gateway, password)
            c.connect()
            try {
                c.refreshControllerConfig()
            } catch (_: Exception) {
                // Non-fatal — circuit names fall back to defaults
            }
            val status = try {
                var s = c.getPoolStatus()
                val version = try {
                    c.getVersion()
                } catch (_: Exception) {
                    null
                }
                s.copy(version = version)
            } catch (e: Exception) {
                // Login succeeded but status decode/read failed — still treat as hard fail
                // with a clear stage so we can tell it apart from dispatcher/login issues.
                throw Exception(
                    "Connected to ${gateway.address}:${gateway.port} but failed reading pool status: " +
                        (e.message ?: e.javaClass.simpleName),
                    e
                )
            }
            client = c
            demo = null
            _status.value = status
            _connection.value = ConnectionState.Connected(gateway, isDemo = false)
        } catch (e: Exception) {
            try {
                client?.disconnect()
            } catch (_: Exception) {
            }
            client = null
            _connection.value = ConnectionState.Error(
                e.message ?: "Failed to connect to ${gateway.address}"
            )
        }
    }

    suspend fun connectDemo() = mutex.withLock {
        disconnectInternal()
        val engine = DemoPoolEngine()
        demo = engine
        client = null
        _status.value = engine.status
        _connection.value = ConnectionState.Connected(
            GatewayInfo(name = "Demo Pool", address = "127.0.0.1", port = 0),
            isDemo = true
        )
    }

    suspend fun refresh() = mutex.withLock {
        val c = client
        val d = demo
        when {
            c != null && c.isConnected -> {
                try {
                    var status = c.getPoolStatus()
                    status = status.copy(version = _status.value.version)
                    _status.value = status
                } catch (e: Exception) {
                    _connection.value = ConnectionState.Error(e.message ?: "Refresh failed")
                }
            }
            d != null -> {
                d.tick()
                _status.value = d.status
            }
        }
    }

    suspend fun setCircuit(circuitId: Int, on: Boolean) = mutex.withLock {
        val c = client
        val d = demo
        when {
            c != null -> {
                c.setCircuitState(circuitId, on)
                delay(200)
                _status.value = c.getPoolStatus().copy(version = _status.value.version)
            }
            d != null -> {
                d.setCircuit(circuitId, on)
                _status.value = d.status
            }
        }
    }

    suspend fun setHeatSetPoint(bodyId: Int, temp: Int) = mutex.withLock {
        val c = client
        val d = demo
        when {
            c != null -> {
                c.setHeatSetPoint(bodyId, temp)
                delay(200)
                _status.value = c.getPoolStatus().copy(version = _status.value.version)
            }
            d != null -> {
                d.setHeatSetPoint(bodyId, temp)
                _status.value = d.status
            }
        }
    }

    suspend fun setHeatMode(bodyId: Int, mode: HeatMode) = mutex.withLock {
        val c = client
        val d = demo
        when {
            c != null -> {
                c.setHeatMode(bodyId, mode.code)
                delay(200)
                _status.value = c.getPoolStatus().copy(version = _status.value.version)
            }
            d != null -> {
                d.setHeatMode(bodyId, mode)
                _status.value = d.status
            }
        }
    }

    suspend fun sendLightCommand(command: LightCommand) = mutex.withLock {
        val c = client
        val d = demo
        when {
            c != null -> {
                c.sendLightCommand(command.code)
                delay(200)
                _status.value = c.getPoolStatus().copy(version = _status.value.version)
            }
            d != null -> {
                d.sendLightCommand(command)
                _status.value = d.status
            }
        }
    }

    suspend fun disconnect() = mutex.withLock {
        disconnectInternal()
        _connection.value = ConnectionState.Disconnected
    }

    private suspend fun disconnectInternal() {
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        client = null
        demo = null
        _status.value = PoolStatus()
    }
}
