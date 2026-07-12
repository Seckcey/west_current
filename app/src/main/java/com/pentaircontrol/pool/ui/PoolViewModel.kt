package com.pentaircontrol.pool.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AndroidAppPreferencesStore
import com.pentaircontrol.pool.settings.AppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * UI ViewModel — domain types only. No protocol models or packet codes.
 *
 * [sessionFactory] receives [viewModelScope] so all session work is canceled when the
 * ViewModel is cleared. [onCleared] also calls [SiteSession.close] for adapter teardown
 * (disconnect runs under NonCancellable after scope cancellation).
 *
 * Do not use GlobalScope or an application-lifetime free-floating scope.
 */
class PoolViewModel(
    sessionFactory: (CoroutineScope) -> SiteSession
) : ViewModel() {

    private val session: SiteSession = sessionFactory(viewModelScope)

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

    val canRetryConnection: StateFlow<Boolean> = session.canRetryConnection
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage

    /** Test hook: inspect the bound session. */
    internal fun sessionForTest(): SiteSession = session

    fun discover() {
        viewModelScope.launch { session.discoverLocal() }
    }

    fun connect(gateway: DiscoveredGateway, password: String = "") {
        viewModelScope.launch { session.connectLocal(gateway, password) }
    }

    fun connectManual(ip: String, port: Int, password: String) {
        viewModelScope.launch { session.connectManual(ip, port, password) }
    }

    fun connectRemote(systemCode: String, password: String) {
        viewModelScope.launch { session.connectRemote(systemCode, password) }
    }

    fun connectSimulator() {
        viewModelScope.launch { session.connectSimulator() }
    }

    fun disconnect() {
        viewModelScope.launch { session.disconnect() }
    }

    /** Explicit user retry after automatic reconnect exhaustion (same in-memory target). */
    fun retryConnection() {
        viewModelScope.launch {
            val ok = session.retryConnection()
            if (!ok && session.lastError.value != null) {
                _statusMessage.value = session.lastError.value
            }
        }
    }

    fun confirmTemperatureUnit(unit: TemperatureUnit) {
        session.confirmSessionTemperatureUnit(unit)
        _statusMessage.value = "Temperature unit set to ${when (unit) {
            TemperatureUnit.FAHRENHEIT -> "°F"
            TemperatureUnit.CELSIUS -> "°C"
            TemperatureUnit.UNKNOWN -> "unknown"
        }} for this session"
    }

    fun toggleCircuit(circuitId: CircuitId, currentlyOn: Boolean) {
        viewModelScope.launch {
            val result = session.toggleCircuit(circuitId, currentlyOn)
            publishResult(result)
        }
    }

    fun setHeatSetPoint(bodyId: BodyId, temp: Temperature) {
        viewModelScope.launch {
            val result = session.setHeatSetPoint(bodyId, temp, elevatedConfirmed = false)
            if (!result.requiresConfirmation) {
                publishResult(result)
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
            publishResult(result)
        }
    }

    fun cancelElevatedHeat() {
        session.clearPendingConfirmation()
    }

    fun setHeatMode(bodyId: BodyId, mode: HeatMode) {
        viewModelScope.launch {
            publishResult(session.setHeatMode(bodyId, mode))
        }
    }

    fun sendLightProgram(programId: LightProgramId, targetId: LightTargetId? = null) {
        viewModelScope.launch {
            publishResult(session.sendLightProgram(programId, targetId))
        }
    }

    private fun publishResult(result: com.pentaircontrol.pool.domain.CommandOrchestrator.SubmitResult) {
        when {
            result.rejectedReason != null ->
                _statusMessage.value = result.rejectedReason
            result.receipt != null ->
                _statusMessage.value = formatReceipt(result.receipt)
        }
    }

    private fun formatReceipt(receipt: CommandReceipt): String {
        val prefix = when (receipt.lifecycle) {
            CommandLifecycle.Pending -> "Pending"
            CommandLifecycle.Applied -> "Confirmed"
            CommandLifecycle.SentUnverified -> "Sent (unverified)"
            CommandLifecycle.Failed -> "Failed"
            CommandLifecycle.TimedOut -> "Timed out"
        }
        return listOfNotNull(prefix, receipt.message).joinToString(": ")
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    override fun onCleared() {
        session.close()
        super.onCleared()
    }

    /** Test-only: invoke the same cleanup path as [onCleared]. */
    @androidx.annotation.VisibleForTesting
    fun clearForTest() {
        onCleared()
    }
}

class PoolViewModelFactory(
    private val application: Application
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val settings: AppPreferencesStore = AndroidAppPreferencesStore(application)
        return PoolViewModel { scope ->
            SiteSession(scope = scope, settings = settings)
        } as T
    }
}
