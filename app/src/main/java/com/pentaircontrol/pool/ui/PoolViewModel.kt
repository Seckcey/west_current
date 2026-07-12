package com.pentaircontrol.pool.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightCommand
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AndroidSecureSettingsStore
import com.pentaircontrol.pool.settings.InMemorySecureSettingsStore
import com.pentaircontrol.pool.settings.SecureSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * UI ViewModel — depends only on [SiteSession] and domain types.
 * Must not import ScreenLogic protocol models or message codes.
 */
class PoolViewModel(
    private val session: SiteSession
) : ViewModel() {

    val connection: StateFlow<ConnectionStatus> = session.connection
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectionStatus.Disconnected)

    val site: StateFlow<SiteSnapshot?> = session.site
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val gateways: StateFlow<List<DiscoveredGateway>> = session.gateways
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val commandReceipts: StateFlow<List<CommandReceipt>> = session.commandReceipts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val lastError: StateFlow<String?> = session.lastError
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pendingHeatConfirmation: StateFlow<SiteSession.PendingHeatConfirmation?> =
        session.pendingConfirmation
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage

    val savedSystemCode: String? get() = session.lastSavedSystemCode()

    fun discover() {
        viewModelScope.launch { session.discoverLocal() }
    }

    fun connect(gateway: DiscoveredGateway, password: String = "") {
        viewModelScope.launch { session.connectLocal(gateway, password) }
    }

    fun connectManual(ip: String, port: Int, password: String) {
        viewModelScope.launch { session.connectManual(ip, port, password) }
    }

    fun connectRemote(systemCode: String, password: String, remember: Boolean = true) {
        viewModelScope.launch { session.connectRemote(systemCode, password, remember) }
    }

    fun connectSimulator() {
        viewModelScope.launch { session.connectSimulator() }
    }

    fun disconnect() {
        viewModelScope.launch { session.disconnect() }
    }

    fun toggleCircuit(circuitId: Int, currentlyOn: Boolean) {
        viewModelScope.launch {
            val receipt = session.toggleCircuit(circuitId, currentlyOn)
            _statusMessage.value = receipt.message ?: receipt.lifecycle.name
        }
    }

    fun setHeatSetPoint(bodyId: Int, temp: Int) {
        viewModelScope.launch {
            val result = session.setHeatSetPoint(bodyId, temp, elevatedConfirmed = false)
            if (!result.requiresConfirmation) {
                _statusMessage.value = result.receipt.message ?: result.receipt.lifecycle.name
            }
        }
    }

    fun confirmElevatedHeat() {
        val pending = session.pendingConfirmation.value ?: return
        viewModelScope.launch {
            session.clearPendingConfirmation()
            val result = session.setHeatSetPoint(
                bodyId = pending.bodyId,
                temperature = pending.temperature,
                elevatedConfirmed = true
            )
            _statusMessage.value = result.receipt.message ?: result.receipt.lifecycle.name
        }
    }

    fun cancelElevatedHeat() {
        session.clearPendingConfirmation()
    }

    fun setHeatMode(bodyId: Int, mode: HeatMode) {
        viewModelScope.launch {
            val receipt = session.setHeatMode(bodyId, mode)
            _statusMessage.value = receipt.message ?: receipt.lifecycle.name
        }
    }

    fun sendLightCommand(command: LightCommand) {
        viewModelScope.launch {
            val receipt = session.sendLight(command)
            _statusMessage.value = receipt.message ?: receipt.lifecycle.name
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    companion object {
        fun factory(app: Application): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val settings: SecureSettingsStore = try {
                        AndroidSecureSettingsStore(app)
                    } catch (_: Exception) {
                        InMemorySecureSettingsStore()
                    }
                    val session = SiteSession(
                        scope = (app as? androidx.lifecycle.ViewModelStoreOwner)
                            ?.let { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate) }
                            ?: kotlinx.coroutines.CoroutineScope(
                                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
                            ),
                        settings = settings
                    )
                    // Prefer viewModelScope via a thin holder — construct session with a dedicated scope
                    return PoolViewModel(
                        SiteSession(
                            scope = kotlinx.coroutines.CoroutineScope(
                                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
                            ),
                            settings = settings
                        )
                    ) as T
                }
            }

        /** Test / desktop-friendly factory without Android secure prefs. */
        fun factoryForTests(
            session: SiteSession
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PoolViewModel(session) as T
            }
        }
    }
}

/**
 * Application-scoped factory using [AndroidViewModel] pattern via custom provider in MainActivity.
 */
class PoolViewModelFactory(
    private val application: Application
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val settings = AndroidSecureSettingsStore(application)
        val session = SiteSession(
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
            ),
            settings = settings
        )
        return PoolViewModel(session) as T
    }
}
