package com.pentaircontrol.pool.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pentaircontrol.pool.domain.BodyId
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
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.presentation.RETRY_FAILED_MESSAGE
import com.pentaircontrol.pool.ui.presentation.friendlyRejection
import com.pentaircontrol.pool.ui.presentation.receiptSummary
import com.pentaircontrol.pool.ui.theme.AppearanceMode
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
    private val preferences: AppPreferencesStore = InMemoryAppPreferencesStore(),
    sessionFactory: (CoroutineScope) -> SiteSession
) : ViewModel() {

    private val session: SiteSession = sessionFactory(viewModelScope)

    /** Non-sensitive display preference: System / Light / Dark appearance. */
    private val _appearance = MutableStateFlow(
        AppearanceMode.fromStorage(preferences.getString(AppPreferencesStore.KEY_APPEARANCE))
    )
    val appearance: StateFlow<AppearanceMode> = _appearance

    fun setAppearance(mode: AppearanceMode) {
        _appearance.value = mode
        preferences.putString(AppPreferencesStore.KEY_APPEARANCE, mode.storageValue)
    }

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

    /** True when unit confirmations can be remembered (controller reported an identity). */
    val canRememberTemperatureUnit: StateFlow<Boolean> = session.canRememberTemperatureUnit
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Manually saved temperature fallback for the active controller, or null. */
    val savedTemperatureUnit: StateFlow<TemperatureUnit?> = session.savedTemperatureUnit
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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
                // Raw error text stays in lastError for Diagnostics.
                _statusMessage.value = RETRY_FAILED_MESSAGE
            }
        }
    }

    fun confirmTemperatureUnit(unit: TemperatureUnit) {
        val applied = session.confirmSessionTemperatureUnit(unit)
        val symbol = when (unit) {
            TemperatureUnit.FAHRENHEIT -> "°F"
            TemperatureUnit.CELSIUS -> "°C"
            TemperatureUnit.UNKNOWN -> "unknown"
        }
        // Honest: never announce success for a rejected confirmation, and only
        // claim "remembered" when the controller reported an identity.
        _statusMessage.value = when {
            !applied ->
                "Your pool controller already reports its temperature scale — nothing changed"
            session.canRememberTemperatureUnitForActiveController() ->
                "Temperature unit set to $symbol for this controller"
            else ->
                "Temperature unit set to $symbol for this session"
        }
    }

    /** Forget saved temperature scale for the connected controller only. */
    fun forgetSavedTemperatureUnit() {
        session.forgetSavedTemperatureUnit()
        _statusMessage.value = "Saved temperature scale forgotten for this controller"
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
                _statusMessage.value = friendlyRejection(result.rejectedReason!!)
            result.receipt != null ->
                _statusMessage.value = formatReceipt(result.receipt)
        }
    }

    private fun formatReceipt(receipt: CommandReceipt): String =
        receiptSummary(receipt, site.value)

    /**
     * Clear the transient status message. When [expected] is given, only clears if the
     * current message still matches — so an auto-dismiss timer can't wipe a newer message.
     */
    fun clearStatusMessage(expected: String? = null) {
        if (expected == null) {
            _statusMessage.value = null
        } else {
            _statusMessage.compareAndSet(expected, null)
        }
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
        return PoolViewModel(
            sessionFactory = { scope -> SiteSession(scope = scope, settings = settings) },
            preferences = settings
        ) as T
    }
}
