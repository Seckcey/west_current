package com.pentaircontrol.pool.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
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
import com.pentaircontrol.pool.savedpools.ConnectSaveOptions
import com.pentaircontrol.pool.savedpools.SavedPoolConnectionResult
import com.pentaircontrol.pool.savedpools.SavedPoolDraftFactory
import com.pentaircontrol.pool.savedpools.SavedPoolId
import com.pentaircontrol.pool.savedpools.SavedPoolPasswordPrompt
import com.pentaircontrol.pool.savedpools.SavedPoolRepository
import com.pentaircontrol.pool.savedpools.SavedPoolRepositoryFactory
import com.pentaircontrol.pool.savedpools.SavedPoolSummary
import com.pentaircontrol.pool.savedpools.SavedPoolsListState
import com.pentaircontrol.pool.savedpools.SavedRouteKind
import com.pentaircontrol.pool.savedpools.VaultException
import com.pentaircontrol.pool.savedpools.VaultHealth
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AndroidAppPreferencesStore
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.presentation.RETRY_FAILED_MESSAGE
import com.pentaircontrol.pool.ui.presentation.friendlyRejection
import com.pentaircontrol.pool.ui.presentation.receiptSummary
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UI ViewModel — domain types only. No protocol models or packet codes.
 *
 * Saved-pool secrets are never held in [StateFlow] or Compose state.
 * Decrypted connection material exists only long enough to begin [SiteSession] connect.
 *
 * [sessionFactory] receives [viewModelScope] so all session work is canceled when the
 * ViewModel is cleared. [onCleared] also calls [SiteSession.close] for adapter teardown.
 */
class PoolViewModel(
    private val preferences: AppPreferencesStore = InMemoryAppPreferencesStore(),
    private val savedPools: SavedPoolRepository? = null,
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

    val canRememberTemperatureUnit: StateFlow<Boolean> = session.canRememberTemperatureUnit
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val savedTemperatureUnit: StateFlow<TemperatureUnit?> = session.savedTemperatureUnit
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage

    // ——— Saved pools (non-secret UI state only) ———

    private val _savedPoolsState =
        MutableStateFlow<SavedPoolsListState>(SavedPoolsListState.Loading)
    val savedPoolsState: StateFlow<SavedPoolsListState> = _savedPoolsState.asStateFlow()

    private val _passwordPrompt = MutableStateFlow<SavedPoolPasswordPrompt?>(null)
    val passwordPrompt: StateFlow<SavedPoolPasswordPrompt?> = _passwordPrompt.asStateFlow()

    /** Profile id of the currently connected saved pool, if any (non-secret). */
    private val _activeSavedProfileId = MutableStateFlow<SavedPoolId?>(null)
    val activeSavedProfileId: StateFlow<SavedPoolId?> = _activeSavedProfileId.asStateFlow()

    /** Pending password-remember consent for a password-prompt reconnect (not a secret). */
    private var pendingRememberPassword: Boolean = false
    private var pendingPasswordProfileId: SavedPoolId? = null
    private var pendingPasswordRouteKind: SavedRouteKind? = null

    init {
        refreshSavedPools()
    }

    /** Test hook: inspect the bound session. */
    internal fun sessionForTest(): SiteSession = session

    internal fun savedPoolsForTest(): SavedPoolRepository? = savedPools

    fun refreshSavedPools() {
        val repo = savedPools
        if (repo == null) {
            _savedPoolsState.value = SavedPoolsListState.Available(emptyList())
            return
        }
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { repo.list() }
                _savedPoolsState.value = SavedPoolsListState.Available(list)
            } catch (e: VaultException) {
                if (e.health == VaultHealth.EMPTY) {
                    _savedPoolsState.value = SavedPoolsListState.Available(emptyList())
                } else {
                    _savedPoolsState.value = SavedPoolsListState.Unreadable(e.health)
                }
            } catch (_: Exception) {
                _savedPoolsState.value =
                    SavedPoolsListState.Unreadable(VaultHealth.LOCKED_OR_UNAVAILABLE)
            }
        }
    }

    fun discover() {
        viewModelScope.launch { session.discoverLocal() }
    }

    fun connect(
        gateway: DiscoveredGateway,
        password: String = "",
        save: ConnectSaveOptions = ConnectSaveOptions()
    ) {
        viewModelScope.launch {
            session.connectLocal(gateway, password)
            maybeSaveLocal(gateway, password, save)
        }
    }

    fun connectManual(
        ip: String,
        port: Int,
        password: String,
        save: ConnectSaveOptions = ConnectSaveOptions()
    ) {
        val gw = DiscoveredGateway(
            id = "$ip:$port",
            displayName = "Manual $ip",
            address = ip.trim(),
            port = port
        )
        connect(gw, password, save)
    }

    fun connectRemote(
        systemCode: String,
        password: String,
        save: ConnectSaveOptions = ConnectSaveOptions()
    ) {
        viewModelScope.launch {
            session.connectRemote(systemCode, password)
            if (!session.connection.value.isLiveConnected) return@launch
            if (!save.savePool || savedPools == null) return@launch
            try {
                val identity = session.activeControllerIdentity()
                val draft = SavedPoolDraftFactory.fromRemote(
                    systemCode = systemCode,
                    password = password,
                    displayName = "Remote pool",
                    controllerIdentity = identity,
                    savePassword = save.rememberPassword
                )
                withContext(Dispatchers.IO) {
                    savedPools.saveAfterSuccessfulConnection(draft)
                }
                refreshSavedPools()
            } catch (_: Exception) {
                _statusMessage.value =
                    "Connected, but the pool could not be saved securely on this phone."
            }
        }
    }

    fun connectSimulator() {
        viewModelScope.launch { session.connectSimulator() }
    }

    /**
     * One-tap reconnect from a saved profile summary.
     * Decrypts on IO; never puts secrets into StateFlow.
     * If password is required and not stored, shows [passwordPrompt] only.
     */
    fun connectSavedPool(profileId: SavedPoolId) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            _passwordPrompt.value = null
            val result = try {
                withContext(Dispatchers.IO) {
                    repo.loadConnection(profileId)
                }
            } catch (e: VaultException) {
                _statusMessage.value = vaultFailureMessage(e.health)
                return@launch
            }
            when (result) {
                is SavedPoolConnectionResult.PasswordRequired -> {
                    _passwordPrompt.value = SavedPoolPasswordPrompt(
                        profileId = result.profileId,
                        displayName = result.displayName,
                        routeKind = result.routeKind
                    )
                }
                is SavedPoolConnectionResult.Ready -> {
                    completeSavedConnect(repo, result, passwordOverride = null, rememberPassword = false)
                }
                is SavedPoolConnectionResult.VaultUnavailable -> {
                    _savedPoolsState.value = SavedPoolsListState.Unreadable(result.health)
                    _statusMessage.value = vaultFailureMessage(result.health)
                }
                is SavedPoolConnectionResult.NotFound -> {
                    _statusMessage.value = "That saved pool is no longer available."
                    refreshSavedPools()
                }
                is SavedPoolConnectionResult.Failure -> {
                    _statusMessage.value = result.message
                }
                is SavedPoolConnectionResult.IdentityMismatch -> {
                    _statusMessage.value = result.message
                }
            }
        }
    }

    /**
     * Complete a password-required reconnect. Password is not retained in UI state.
     */
    fun submitSavedPoolPassword(
        profileId: SavedPoolId,
        password: String,
        rememberPassword: Boolean = false
    ) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            _passwordPrompt.value = null
            pendingRememberPassword = rememberPassword
            pendingPasswordProfileId = profileId
            val result = try {
                withContext(Dispatchers.IO) {
                    repo.loadConnection(profileId, passwordOverride = password)
                }
            } catch (e: VaultException) {
                _statusMessage.value = vaultFailureMessage(e.health)
                return@launch
            }
            when (result) {
                is SavedPoolConnectionResult.Ready -> {
                    pendingPasswordRouteKind = null
                    completeSavedConnect(repo, result, password, rememberPassword)
                }
                is SavedPoolConnectionResult.PasswordRequired -> {
                    _passwordPrompt.value = SavedPoolPasswordPrompt(
                        profileId = result.profileId,
                        displayName = result.displayName,
                        routeKind = result.routeKind
                    )
                }
                is SavedPoolConnectionResult.VaultUnavailable -> {
                    _statusMessage.value = vaultFailureMessage(result.health)
                }
                else -> {
                    _statusMessage.value = "Couldn't prepare that saved pool."
                }
            }
        }
    }

    fun dismissPasswordPrompt() {
        _passwordPrompt.value = null
        pendingRememberPassword = false
        pendingPasswordProfileId = null
        pendingPasswordRouteKind = null
    }

    fun renameSavedPool(profileId: SavedPoolId, displayName: String) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.rename(profileId, displayName) }
                refreshSavedPools()
                _statusMessage.value = "Saved pool renamed"
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't rename that saved pool."
            }
        }
    }

    fun deleteSavedPool(profileId: SavedPoolId) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.delete(profileId) }
                if (_activeSavedProfileId.value == profileId) {
                    _activeSavedProfileId.value = null
                    _statusMessage.value =
                        "Saved pool removed. The current connection can continue until you disconnect."
                } else {
                    _statusMessage.value = "Saved pool removed"
                }
                refreshSavedPools()
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't remove that saved pool."
            }
        }
    }

    fun markPreferredSavedPool(profileId: SavedPoolId) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.markPreferredRecent(profileId) }
                refreshSavedPools()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Save the currently connected pool if it was not saved at connect time.
     * Uses the in-memory session target only (never ordinary preferences).
     */
    fun saveCurrentConnectedPool(rememberPassword: Boolean = false) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            if (!session.connection.value.isLiveConnected) {
                _statusMessage.value = "Connect first, then save this pool."
                return@launch
            }
            val target = session.activeConnectionTarget()
            val identity = session.activeControllerIdentity()
            try {
                val draft = when (target) {
                    is ScreenLogicRemoteTarget -> SavedPoolDraftFactory.fromRemote(
                        systemCode = target.systemCodeForConnect(),
                        password = target.password,
                        displayName = "Remote pool",
                        controllerIdentity = identity,
                        savePassword = rememberPassword
                    )
                    is ScreenLogicLocalTarget -> SavedPoolDraftFactory.fromLocal(
                        gateway = target.gateway,
                        password = target.password,
                        controllerIdentity = identity,
                        savePassword = rememberPassword
                    )
                    else -> {
                        _statusMessage.value = "This connection type can't be saved yet."
                        return@launch
                    }
                }
                withContext(Dispatchers.IO) { repo.saveAfterSuccessfulConnection(draft) }
                refreshSavedPools()
                _statusMessage.value = "Pool saved securely on this phone"
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't save this pool securely."
            }
        }
    }

    fun resetSavedPoolsVault() {
        val repo = savedPools ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { repo.resetVault() }
                _activeSavedProfileId.value = null
                _passwordPrompt.value = null
                _savedPoolsState.value = SavedPoolsListState.Available(emptyList())
                _statusMessage.value = "Saved pools were reset on this phone"
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't reset saved pools."
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            session.disconnect()
            _activeSavedProfileId.value = null
            dismissPasswordPrompt()
        }
    }

    fun retryConnection() {
        viewModelScope.launch {
            val ok = session.retryConnection()
            if (!ok && session.lastError.value != null) {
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
        _statusMessage.value = when {
            !applied ->
                "Your pool controller already reports its temperature scale — nothing changed"
            session.canRememberTemperatureUnitForActiveController() ->
                "Temperature unit set to $symbol for this controller"
            else ->
                "Temperature unit set to $symbol for this session"
        }
    }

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

    private suspend fun maybeSaveLocal(
        gateway: DiscoveredGateway,
        password: String,
        save: ConnectSaveOptions
    ) {
        if (!session.connection.value.isLiveConnected) return
        if (!save.savePool || savedPools == null) return
        try {
            val identity = session.activeControllerIdentity()
            val draft = SavedPoolDraftFactory.fromLocal(
                gateway = gateway,
                password = password,
                controllerIdentity = identity,
                savePassword = save.rememberPassword
            )
            withContext(Dispatchers.IO) {
                savedPools.saveAfterSuccessfulConnection(draft)
            }
            refreshSavedPools()
        } catch (_: Exception) {
            _statusMessage.value =
                "Connected, but the pool could not be saved securely on this phone."
        }
    }

    private suspend fun completeSavedConnect(
        repo: SavedPoolRepository,
        ready: SavedPoolConnectionResult.Ready,
        passwordOverride: String?,
        rememberPassword: Boolean
    ) {
        val expectedIdentity = withContext(Dispatchers.IO) {
            repo.expectedControllerIdentity(ready.profileId)
        }
        // Use the same ScreenLogic factory path as ordinary connects.
        session.connectWithFactory(ready.connectionTarget) { ScreenLogicAdapter() }

        if (!session.connection.value.isLiveConnected) {
            // Failed reconnect: keep profile, keep last-success timestamp.
            _statusMessage.value =
                "Couldn't reconnect to ${ready.displayName}. You can try again or remove it in Settings."
            return
        }

        // Identity mismatch: reject install by disconnecting the candidate.
        val actualIdentity = session.activeControllerIdentity()
        if (expectedIdentity != null && actualIdentity != null &&
            expectedIdentity != actualIdentity
        ) {
            session.disconnect()
            _statusMessage.value =
                "That device doesn't match the saved pool. Connection was not kept."
            return
        }

        _activeSavedProfileId.value = ready.profileId
        try {
            withContext(Dispatchers.IO) {
                repo.recordSuccessfulConnection(ready.profileId, System.currentTimeMillis())
                // Update local address if we connected via a local target (DHCP recovery path).
                val target = ready.connectionTarget
                if (target is ScreenLogicLocalTarget) {
                    repo.updateLocalAddress(
                        profileId = ready.profileId,
                        address = target.gateway.address,
                        port = target.gateway.port,
                        gatewayLabel = target.gateway.displayName,
                        controllerIdentity = actualIdentity ?: expectedIdentity
                    )
                }
                if (rememberPassword && passwordOverride != null) {
                    val kind = when (target) {
                        is ScreenLogicRemoteTarget -> SavedRouteKind.SCREENLOGIC_REMOTE
                        is ScreenLogicLocalTarget -> SavedRouteKind.SCREENLOGIC_LOCAL
                        else -> null
                    }
                    if (kind != null) {
                        repo.updatePasswordAfterSuccess(
                            profileId = ready.profileId,
                            kind = kind,
                            password = passwordOverride,
                            rememberPassword = true
                        )
                    }
                }
            }
            refreshSavedPools()
        } catch (_: Exception) {
            // Connection succeeded; vault update is best-effort.
        }
        pendingRememberPassword = false
        pendingPasswordProfileId = null
    }

    private fun vaultFailureMessage(health: VaultHealth): String = when (health) {
        VaultHealth.EMPTY -> "No saved pools on this phone."
        VaultHealth.KEYSTORE_MISSING,
        VaultHealth.KEY_INVALIDATED,
        VaultHealth.AUTH_TAG_FAILURE,
        VaultHealth.CORRUPT,
        VaultHealth.UNSUPPORTED_SCHEMA,
        VaultHealth.IO_FAILURE,
        VaultHealth.LOCKED_OR_UNAVAILABLE ->
            "Saved pools could not be opened on this device."
        VaultHealth.AVAILABLE -> "Saved pools are available."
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
        val production = SavedPoolRepositoryFactory.create(application, settings)
        return PoolViewModel(
            preferences = settings,
            savedPools = production.repository,
            sessionFactory = { scope -> SiteSession(scope = scope, settings = settings) }
        ) as T
    }
}
