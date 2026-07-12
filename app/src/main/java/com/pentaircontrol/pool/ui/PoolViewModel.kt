package com.pentaircontrol.pool.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pentaircontrol.pool.data.ConnectionState
import com.pentaircontrol.pool.data.GatewayInfo
import com.pentaircontrol.pool.data.HeatMode
import com.pentaircontrol.pool.data.LightCommand
import com.pentaircontrol.pool.data.PoolRepository
import com.pentaircontrol.pool.data.PoolStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PoolViewModel(
    private val repository: PoolRepository = PoolRepository()
) : ViewModel() {

    val connection: StateFlow<ConnectionState> = repository.connection
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectionState.Disconnected)

    val status: StateFlow<PoolStatus> = repository.status
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PoolStatus())

    val gateways: StateFlow<List<GatewayInfo>> = repository.gateways
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var pollJob: Job? = null

    fun discover() {
        viewModelScope.launch { repository.discover() }
    }

    fun connect(gateway: GatewayInfo, password: String = "") {
        viewModelScope.launch {
            repository.connect(gateway, password)
            startPolling()
        }
    }

    fun connectManual(ip: String, port: Int, password: String) {
        val gw = GatewayInfo(
            name = "Manual",
            address = ip.trim(),
            port = port
        )
        connect(gw, password)
    }

    /**
     * Remote connect with system code from the protocol adapter label (XX-XX-XX)
     * and optional remote access password.
     */
    fun connectRemote(systemCode: String, password: String) {
        viewModelScope.launch {
            repository.connectRemote(systemCode, password)
            startPolling()
        }
    }

    fun connectDemo() {
        viewModelScope.launch {
            repository.connectDemo()
            startPolling()
        }
    }

    fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        viewModelScope.launch { repository.disconnect() }
    }

    fun refresh() {
        viewModelScope.launch { repository.refresh() }
    }

    fun toggleCircuit(circuitId: Int, currentlyOn: Boolean) {
        viewModelScope.launch { repository.setCircuit(circuitId, !currentlyOn) }
    }

    fun setHeatSetPoint(bodyId: Int, temp: Int) {
        viewModelScope.launch { repository.setHeatSetPoint(bodyId, temp) }
    }

    fun setHeatMode(bodyId: Int, mode: HeatMode) {
        viewModelScope.launch { repository.setHeatMode(bodyId, mode) }
    }

    fun sendLightCommand(command: LightCommand) {
        viewModelScope.launch { repository.sendLightCommand(command) }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                delay(5_000)
                if (connection.value is ConnectionState.Connected) {
                    repository.refresh()
                }
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PoolViewModel() as T
            }
        }
    }
}
