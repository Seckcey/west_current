package com.pentaircontrol.pool.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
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
import com.pentaircontrol.pool.savedpools.LocalRecoveryState
import com.pentaircontrol.pool.savedpools.PasswordPromptReason
import com.pentaircontrol.pool.savedpools.PasswordSaveDecision
import com.pentaircontrol.pool.savedpools.SaveProfileResult
import com.pentaircontrol.pool.savedpools.SavedPoolConnectionResult
import com.pentaircontrol.pool.savedpools.SavedPoolDraftFactory
import com.pentaircontrol.pool.savedpools.SavedPoolId
import com.pentaircontrol.pool.savedpools.SavedPoolPasswordPrompt
import com.pentaircontrol.pool.savedpools.SavedPoolRepository
import com.pentaircontrol.pool.savedpools.SavedPoolRepositoryFactory
import com.pentaircontrol.pool.savedpools.SavedPoolsListState
import com.pentaircontrol.pool.savedpools.SavedRouteKind
import com.pentaircontrol.pool.savedpools.VaultException
import com.pentaircontrol.pool.savedpools.VaultHealth
import com.pentaircontrol.pool.savedpools.VaultResetResult
import com.pentaircontrol.pool.session.ConnectionAttemptResult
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * UI ViewModel — domain types only.
 *
 * ## Connection request epoch
 * Every user-initiated connect (including saved-pool decrypt) captures a request epoch.
 * Starting request B invalidates A before A may decrypt, connect, install, save, or
 * show a password prompt. Disconnect / [onCleared] invalidates all outstanding work.
 *
 * Secrets never live in [StateFlow]. Post-connect vault writes bind only to
 * [ConnectionAttemptResult.Installed] for that exact attempt.
 */
class PoolViewModel(
    private val preferences: AppPreferencesStore = InMemoryAppPreferencesStore(),
    private val savedPools: SavedPoolRepository? = null,
    sessionFactory: (CoroutineScope) -> SiteSession
) : ViewModel() {

    private val session: SiteSession = sessionFactory(viewModelScope)

    private val connectionRequestEpoch = AtomicInteger(0)
    private var activeConnectionJob: Job? = null
    private var localRecoveryJob: Job? = null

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

    private val _savedPoolsState =
        MutableStateFlow<SavedPoolsListState>(SavedPoolsListState.Loading)
    val savedPoolsState: StateFlow<SavedPoolsListState> = _savedPoolsState.asStateFlow()

    private val _passwordPrompt = MutableStateFlow<SavedPoolPasswordPrompt?>(null)
    val passwordPrompt: StateFlow<SavedPoolPasswordPrompt?> = _passwordPrompt.asStateFlow()

    private val _activeSavedProfileId = MutableStateFlow<SavedPoolId?>(null)
    val activeSavedProfileId: StateFlow<SavedPoolId?> = _activeSavedProfileId.asStateFlow()

    private val _localRecovery = MutableStateFlow<LocalRecoveryState>(LocalRecoveryState.Idle)
    val localRecovery: StateFlow<LocalRecoveryState> = _localRecovery.asStateFlow()

    init {
        refreshSavedPools()
    }

    internal fun sessionForTest(): SiteSession = session
    internal fun savedPoolsForTest(): SavedPoolRepository? = savedPools
    internal fun connectionRequestEpochForTest(): Int = connectionRequestEpoch.get()

    /** Begin a new user connection request; invalidates all prior request epochs. */
    private fun beginConnectionRequest(): Int {
        activeConnectionJob?.cancel()
        localRecoveryJob?.cancel()
        val epoch = connectionRequestEpoch.incrementAndGet()
        _passwordPrompt.value = null
        return epoch
    }

    private fun isRequestLive(epoch: Int): Boolean =
        connectionRequestEpoch.get() == epoch && !session.isClosed()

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
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            val result = session.connectLocal(gateway, password)
            if (!isRequestLive(epoch)) return@launch
            handleConnectResult(
                epoch = epoch,
                result = result,
                save = save,
                profileId = null,
                routeKind = SavedRouteKind.SCREENLOGIC_LOCAL,
                draftBuilder = { identity ->
                    SavedPoolDraftFactory.fromLocal(
                        gateway = gateway,
                        password = password,
                        controllerIdentity = identity,
                        passwordDecision = SavedPoolDraftFactory.decisionForConnection(
                            save.rememberPassword, password.isEmpty()
                        )
                    )
                }
            )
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
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            val result = session.connectRemote(systemCode, password)
            if (!isRequestLive(epoch)) return@launch
            handleConnectResult(
                epoch = epoch,
                result = result,
                save = save,
                profileId = null,
                routeKind = SavedRouteKind.SCREENLOGIC_REMOTE,
                draftBuilder = { identity ->
                    SavedPoolDraftFactory.fromRemote(
                        systemCode = systemCode,
                        password = password,
                        displayName = "Remote pool",
                        controllerIdentity = identity,
                        passwordDecision = SavedPoolDraftFactory.decisionForConnection(
                            save.rememberPassword, password.isEmpty()
                        )
                    )
                }
            )
        }
    }

    fun connectSimulator() {
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            session.connectSimulator()
        }
    }

    fun connectSavedPool(profileId: SavedPoolId) {
        val repo = savedPools ?: return
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            val load = try {
                withContext(Dispatchers.IO) { repo.loadConnection(profileId) }
            } catch (e: VaultException) {
                if (!isRequestLive(epoch)) return@launch
                _statusMessage.value = vaultFailureMessage(e.health)
                return@launch
            }
            if (!isRequestLive(epoch)) return@launch
            when (load) {
                is SavedPoolConnectionResult.PasswordRequired -> {
                    if (!isRequestLive(epoch)) return@launch
                    _passwordPrompt.value = SavedPoolPasswordPrompt(
                        profileId = load.profileId,
                        displayName = load.displayName,
                        routeKind = load.routeKind,
                        reason = if (load.replacingFailedStoredPassword) {
                            PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD
                        } else {
                            PasswordPromptReason.MISSING_PASSWORD
                        },
                        requestEpoch = epoch
                    )
                }
                is SavedPoolConnectionResult.Ready -> {
                    completeSavedConnect(
                        epoch = epoch,
                        repo = repo,
                        ready = load,
                        passwordOverride = null,
                        rememberPassword = false,
                        promptReason = PasswordPromptReason.MISSING_PASSWORD
                    )
                }
                is SavedPoolConnectionResult.VaultUnavailable -> {
                    _savedPoolsState.value = SavedPoolsListState.Unreadable(load.health)
                    _statusMessage.value = vaultFailureMessage(load.health)
                }
                is SavedPoolConnectionResult.NotFound -> {
                    _statusMessage.value = "That saved pool is no longer available."
                    refreshSavedPools()
                }
                is SavedPoolConnectionResult.Failure -> {
                    // loadConnection failures are vault/route prep, not live reachability.
                    _statusMessage.value = load.message
                }
                is SavedPoolConnectionResult.IdentityMismatch -> {
                    _statusMessage.value = load.message
                }
            }
        }
    }

    fun submitSavedPoolPassword(
        profileId: SavedPoolId,
        password: String,
        rememberPassword: Boolean = false,
        promptEpoch: Int? = null,
        reason: PasswordPromptReason = PasswordPromptReason.MISSING_PASSWORD
    ) {
        val repo = savedPools ?: return
        // Stale password prompt for an older request must not connect.
        if (promptEpoch != null && promptEpoch != connectionRequestEpoch.get()) {
            _passwordPrompt.value = null
            return
        }
        // Capture replacement context before beginConnectionRequest clears the prompt.
        val promptReason = reason
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            _passwordPrompt.value = null
            val load = try {
                withContext(Dispatchers.IO) {
                    repo.loadConnection(profileId, passwordOverride = password)
                }
            } catch (e: VaultException) {
                if (!isRequestLive(epoch)) return@launch
                _statusMessage.value = vaultFailureMessage(e.health)
                return@launch
            }
            if (!isRequestLive(epoch)) return@launch
            when (load) {
                is SavedPoolConnectionResult.Ready -> {
                    completeSavedConnect(
                        epoch = epoch,
                        repo = repo,
                        ready = load,
                        passwordOverride = password,
                        rememberPassword = rememberPassword,
                        promptReason = promptReason
                    )
                }
                is SavedPoolConnectionResult.PasswordRequired -> {
                    if (!isRequestLive(epoch)) return@launch
                    _passwordPrompt.value = SavedPoolPasswordPrompt(
                        profileId = load.profileId,
                        displayName = load.displayName,
                        routeKind = load.routeKind,
                        reason = promptReason,
                        requestEpoch = epoch
                    )
                }
                else -> {
                    if (isRequestLive(epoch)) {
                        _statusMessage.value = "Couldn't prepare that saved pool."
                    }
                }
            }
        }
    }

    fun dismissPasswordPrompt() {
        _passwordPrompt.value = null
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
                if (_localRecovery.value is LocalRecoveryState.NeedsDiscovery &&
                    (_localRecovery.value as LocalRecoveryState.NeedsDiscovery).profileId == profileId
                ) {
                    _localRecovery.value = LocalRecoveryState.Idle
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
                withContext(Dispatchers.IO) { repo.setPreferred(profileId, preferred = true) }
                refreshSavedPools()
            } catch (_: Exception) {
            }
        }
    }

    fun forgetRememberedPassword(profileId: SavedPoolId, kind: SavedRouteKind) {
        val repo = savedPools ?: return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    repo.applyPasswordDecision(
                        profileId, kind, password = null,
                        decision = PasswordSaveDecision.REMOVE_EXISTING
                    )
                }
                refreshSavedPools()
                _statusMessage.value = "Remembered password removed for this pool"
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't update password settings."
            }
        }
    }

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
                        passwordDecision = SavedPoolDraftFactory.decisionForConnection(
                            rememberPassword, target.password.isEmpty()
                        )
                    )
                    is ScreenLogicLocalTarget -> SavedPoolDraftFactory.fromLocal(
                        gateway = target.gateway,
                        password = target.password,
                        controllerIdentity = identity,
                        passwordDecision = SavedPoolDraftFactory.decisionForConnection(
                            rememberPassword, target.password.isEmpty()
                        )
                    )
                    else -> {
                        _statusMessage.value = "This connection type can't be saved yet."
                        return@launch
                    }
                }
                when (val r = withContext(Dispatchers.IO) {
                    repo.saveAfterSuccessfulConnection(draft)
                }) {
                    is SaveProfileResult.Saved -> {
                        refreshSavedPools()
                        _statusMessage.value = "Pool saved securely on this phone"
                    }
                    is SaveProfileResult.ProfileLimitReached -> {
                        _statusMessage.value =
                            "You've reached the saved-pool limit (${r.maxProfiles}). " +
                                "Remove an old pool in Settings, then try again."
                    }
                    is SaveProfileResult.VaultError -> {
                        _statusMessage.value = "Couldn't save this pool securely."
                    }
                }
            } catch (_: Exception) {
                _statusMessage.value = "Couldn't save this pool securely."
            }
        }
    }

    fun resetSavedPoolsVault() {
        val repo = savedPools ?: return
        viewModelScope.launch {
            when (val r = withContext(Dispatchers.IO) { repo.resetVault() }) {
                VaultResetResult.Success -> {
                    _activeSavedProfileId.value = null
                    _passwordPrompt.value = null
                    _localRecovery.value = LocalRecoveryState.Idle
                    _savedPoolsState.value = SavedPoolsListState.Available(emptyList())
                    _statusMessage.value = "Saved pools were reset on this phone"
                }
                is VaultResetResult.PartialFailure -> {
                    _statusMessage.value =
                        "Saved pools reset was incomplete. You can try again."
                    refreshSavedPools()
                }
            }
        }
    }

    // ——— Local DHCP recovery ———

    fun startLocalRecoveryDiscovery(profileId: SavedPoolId) {
        val epoch = connectionRequestEpoch.get()
        localRecoveryJob?.cancel()
        localRecoveryJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            _localRecovery.value = LocalRecoveryState.Discovering(profileId)
            val found = try {
                // Quiet discovery: do not publish global Connecting and clobber other work.
                session.discoverLocalQuiet()
            } catch (_: Exception) {
                emptyList()
            }
            // Stale discovery must exit without publishing gateways or changing state.
            if (!isRequestLive(epoch)) return@launch
            if (_localRecovery.value !is LocalRecoveryState.Discovering &&
                _localRecovery.value !is LocalRecoveryState.NeedsDiscovery
            ) {
                return@launch
            }
            _localRecovery.value = if (found.isEmpty()) {
                LocalRecoveryState.NeedsDiscovery(
                    profileId = profileId,
                    message = "No controllers found on this Wi‑Fi."
                )
            } else {
                LocalRecoveryState.GatewaysFound(profileId, found)
            }
        }
    }

    fun connectRecoveredGateway(
        profileId: SavedPoolId,
        gateway: DiscoveredGateway,
        password: String = "",
        rememberPassword: Boolean = false
    ) {
        val repo = savedPools ?: return
        val epoch = beginConnectionRequest()
        activeConnectionJob = viewModelScope.launch {
            if (!isRequestLive(epoch)) return@launch
            val expected = withContext(Dispatchers.IO) {
                repo.expectedControllerIdentity(profileId)
            }
            if (!isRequestLive(epoch)) return@launch
            // When expected identity is unavailable, do not silently replace routes.
            if (expected == null) {
                _statusMessage.value =
                    "This saved pool has no controller ID yet. " +
                        "Connect only if you're sure this is the same pool, " +
                        "or remove and re-save it."
                // Still allow explicit user selection but require identity when available after connect
            }
            val result = session.connectLocal(
                gateway = gateway,
                password = password,
                expectedControllerIdentity = expected
            )
            if (!isRequestLive(epoch)) return@launch
            when (result) {
                is ConnectionAttemptResult.Installed -> {
                    // Update address only after identity validation (enforced in SiteSession).
                    if (expected != null && result.controllerIdentity != null &&
                        expected != result.controllerIdentity
                    ) {
                        // Should not install — defensive
                        return@launch
                    }
                    if (expected == null && result.controllerIdentity == null) {
                        // Conservative: do not update encrypted address without identity evidence
                        _statusMessage.value =
                            "Connected, but the saved address was not updated " +
                                "(controller ID unavailable)."
                    } else {
                        withContext(Dispatchers.IO) {
                            repo.updateLocalAddress(
                                profileId = profileId,
                                address = gateway.address,
                                port = gateway.port,
                                gatewayLabel = gateway.displayName,
                                controllerIdentity = result.controllerIdentity ?: expected
                            )
                            repo.recordSuccessfulConnection(
                                profileId, System.currentTimeMillis()
                            )
                            if (rememberPassword && password.isNotEmpty()) {
                                repo.applyPasswordDecision(
                                    profileId,
                                    SavedRouteKind.SCREENLOGIC_LOCAL,
                                    password,
                                    PasswordSaveDecision.STORE_NEW
                                )
                            }
                        }
                        _statusMessage.value = "Local address updated for this saved pool"
                    }
                    _activeSavedProfileId.value = profileId
                    _localRecovery.value = LocalRecoveryState.Idle
                    refreshSavedPools()
                }
                is ConnectionAttemptResult.Rejected -> {
                    _statusMessage.value = when (result.code) {
                        ConnectionAttemptResult.RejectCode.CONTROLLER_IDENTITY_UNAVAILABLE ->
                            "The controller did not report its identity. Address not updated."
                        ConnectionAttemptResult.RejectCode.IDENTITY_MISMATCH ->
                            "That device doesn't match the saved pool. Address not updated."
                    }
                    _localRecovery.value = LocalRecoveryState.NeedsDiscovery(
                        profileId,
                        "Couldn't confirm this is the same pool. Try another device or cancel."
                    )
                }
                is ConnectionAttemptResult.Failed -> {
                    if (result.authenticationRequired) {
                        _passwordPrompt.value = SavedPoolPasswordPrompt(
                            profileId = profileId,
                            displayName = gateway.displayName,
                            routeKind = SavedRouteKind.SCREENLOGIC_LOCAL,
                            reason = PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD,
                            requestEpoch = epoch
                        )
                    } else {
                        _statusMessage.value = "Couldn't connect to the selected device."
                    }
                }
                is ConnectionAttemptResult.Superseded,
                is ConnectionAttemptResult.Closed -> Unit
            }
        }
    }

    fun dismissLocalRecovery() {
        localRecoveryJob?.cancel()
        localRecoveryJob = null
        _localRecovery.value = LocalRecoveryState.Idle
    }

    fun disconnect() {
        beginConnectionRequest() // invalidate outstanding vault/connect work
        viewModelScope.launch {
            session.disconnect()
            _activeSavedProfileId.value = null
            _passwordPrompt.value = null
            _localRecovery.value = LocalRecoveryState.Idle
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
            publishResult(session.toggleCircuit(circuitId, currentlyOn))
        }
    }

    fun setHeatSetPoint(bodyId: BodyId, temp: Temperature) {
        viewModelScope.launch {
            val result = session.setHeatSetPoint(bodyId, temp, elevatedConfirmed = false)
            if (!result.requiresConfirmation) publishResult(result)
        }
    }

    fun confirmElevatedHeat() {
        val pending = session.pendingConfirmation.value ?: return
        viewModelScope.launch {
            session.clearPendingConfirmation()
            publishResult(
                session.setHeatSetPoint(
                    bodyId = pending.bodyId,
                    temperature = pending.temperature,
                    elevatedConfirmed = true
                )
            )
        }
    }

    fun cancelElevatedHeat() {
        session.clearPendingConfirmation()
    }

    fun setHeatMode(bodyId: BodyId, mode: HeatMode) {
        viewModelScope.launch { publishResult(session.setHeatMode(bodyId, mode)) }
    }

    fun sendLightProgram(programId: LightProgramId, targetId: LightTargetId? = null) {
        viewModelScope.launch { publishResult(session.sendLightProgram(programId, targetId)) }
    }

    private suspend fun completeSavedConnect(
        epoch: Int,
        repo: SavedPoolRepository,
        ready: SavedPoolConnectionResult.Ready,
        passwordOverride: String?,
        rememberPassword: Boolean,
        promptReason: PasswordPromptReason
    ) {
        if (!isRequestLive(epoch)) return
        val result = session.connectWithSessionFactory(
            ready.connectionTarget,
            ready.expectedControllerIdentity
        )
        if (!isRequestLive(epoch)) return
        when (result) {
            is ConnectionAttemptResult.Installed -> {
                // Bind success only to this attempt's generation/target ownership.
                _activeSavedProfileId.value = ready.profileId
                try {
                    withContext(Dispatchers.IO) {
                        repo.recordSuccessfulConnection(
                            ready.profileId, System.currentTimeMillis()
                        )
                        val target = ready.connectionTarget
                        if (target is ScreenLogicLocalTarget) {
                            // Only update address when identity validation allowed install.
                            if (ready.expectedControllerIdentity == null ||
                                result.controllerIdentity != null
                            ) {
                                repo.updateLocalAddress(
                                    profileId = ready.profileId,
                                    address = target.gateway.address,
                                    port = target.gateway.port,
                                    gatewayLabel = target.gateway.displayName,
                                    controllerIdentity = result.controllerIdentity
                                        ?: ready.expectedControllerIdentity
                                )
                            }
                        }
                        if (passwordOverride != null) {
                            val decision = passwordDecisionAfterPrompt(
                                promptReason = promptReason,
                                rememberPassword = rememberPassword,
                                passwordBlank = passwordOverride.isEmpty()
                            )
                            if (decision != PasswordSaveDecision.PRESERVE_EXISTING) {
                                repo.applyPasswordDecision(
                                    ready.profileId,
                                    ready.routeKind,
                                    passwordOverride,
                                    decision
                                )
                            }
                        }
                    }
                    refreshSavedPools()
                } catch (_: Exception) {
                }
                _localRecovery.value = LocalRecoveryState.Idle
            }
            is ConnectionAttemptResult.Rejected -> {
                when (result.code) {
                    ConnectionAttemptResult.RejectCode.CONTROLLER_IDENTITY_UNAVAILABLE -> {
                        _statusMessage.value =
                            "The controller did not report its identity. Connection was not kept."
                        if (ready.routeKind == SavedRouteKind.SCREENLOGIC_LOCAL &&
                            isRequestLive(epoch)
                        ) {
                            offerLocalRecovery(ready.profileId, epoch)
                        }
                    }
                    ConnectionAttemptResult.RejectCode.IDENTITY_MISMATCH -> {
                        _statusMessage.value =
                            "That device doesn't match the saved pool. Connection was not kept."
                        if (ready.routeKind == SavedRouteKind.SCREENLOGIC_LOCAL &&
                            isRequestLive(epoch)
                        ) {
                            offerLocalRecovery(ready.profileId, epoch)
                        }
                    }
                }
            }
            is ConnectionAttemptResult.Failed -> {
                val looksLikeAuth = result.authenticationRequired ||
                    result.message.contains("auth", ignoreCase = true) ||
                    result.message.contains("password", ignoreCase = true) ||
                    result.message.contains("sign-in", ignoreCase = true)
                when {
                    ready.usedStoredPassword && looksLikeAuth -> {
                        // Keep profile and old vault password; prompt for replacement only.
                        // Replacement context is explicit — not inferred from usedStoredPassword on Ready.
                        _passwordPrompt.value = SavedPoolPasswordPrompt(
                            profileId = ready.profileId,
                            displayName = ready.displayName,
                            routeKind = ready.routeKind,
                            reason = PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD,
                            requestEpoch = epoch
                        )
                        _statusMessage.value = "The saved password wasn't accepted."
                    }
                    looksLikeAuth -> {
                        _passwordPrompt.value = SavedPoolPasswordPrompt(
                            profileId = ready.profileId,
                            displayName = ready.displayName,
                            routeKind = ready.routeKind,
                            reason = PasswordPromptReason.MISSING_PASSWORD,
                            requestEpoch = epoch
                        )
                        _statusMessage.value = "Sign-in needed."
                    }
                    ready.routeKind == SavedRouteKind.SCREENLOGIC_LOCAL && isRequestLive(epoch) -> {
                        // Reachability failure only for local routes → Find on Wi‑Fi.
                        offerLocalRecovery(ready.profileId, epoch)
                        _statusMessage.value =
                            "Couldn't reconnect to ${ready.displayName}. You can try again or remove it in Settings."
                    }
                    else -> {
                        _statusMessage.value =
                            "Couldn't reconnect to ${ready.displayName}. You can try again or remove it in Settings."
                    }
                }
            }
            is ConnectionAttemptResult.Superseded,
            is ConnectionAttemptResult.Closed -> {
                // Must not record success or disconnect another profile's session.
            }
        }
    }

    /**
     * Password persistence after a password-prompt connection.
     * Replacement context is explicit — never inferred from usedStoredPassword on the Ready result.
     */
    private fun passwordDecisionAfterPrompt(
        promptReason: PasswordPromptReason,
        rememberPassword: Boolean,
        passwordBlank: Boolean
    ): PasswordSaveDecision = when (promptReason) {
        PasswordPromptReason.MISSING_PASSWORD -> {
            if (rememberPassword && !passwordBlank) PasswordSaveDecision.STORE_NEW
            else if (rememberPassword && passwordBlank) PasswordSaveDecision.STORE_NEW
            else PasswordSaveDecision.PRESERVE_EXISTING // keeps password-required / no store
        }
        PasswordPromptReason.REPLACE_REJECTED_STORED_PASSWORD -> {
            if (rememberPassword && !passwordBlank) PasswordSaveDecision.STORE_NEW
            else PasswordSaveDecision.REMOVE_EXISTING // known-bad removed so next attempt prompts
        }
    }

    private suspend fun handleConnectResult(
        epoch: Int,
        result: ConnectionAttemptResult,
        save: ConnectSaveOptions,
        profileId: SavedPoolId?,
        routeKind: SavedRouteKind,
        draftBuilder: (String?) -> com.pentaircontrol.pool.savedpools.SavedPoolDraft
    ) {
        if (!isRequestLive(epoch)) return
        when (result) {
            is ConnectionAttemptResult.Installed -> {
                if (profileId != null) {
                    _activeSavedProfileId.value = profileId
                }
                if (save.savePool && savedPools != null) {
                    try {
                        val draft = draftBuilder(result.controllerIdentity)
                        when (val r = withContext(Dispatchers.IO) {
                            savedPools.saveAfterSuccessfulConnection(draft)
                        }) {
                            is SaveProfileResult.Saved -> refreshSavedPools()
                            is SaveProfileResult.ProfileLimitReached -> {
                                _statusMessage.value =
                                    "Connected, but saved-pool limit reached (${r.maxProfiles}). " +
                                        "Remove an old pool to save this one."
                            }
                            is SaveProfileResult.VaultError -> {
                                _statusMessage.value =
                                    "Connected, but the pool could not be saved securely on this phone."
                            }
                        }
                    } catch (_: Exception) {
                        if (isRequestLive(epoch)) {
                            _statusMessage.value =
                                "Connected, but the pool could not be saved securely on this phone."
                        }
                    }
                }
            }
            is ConnectionAttemptResult.Failed,
            is ConnectionAttemptResult.Rejected,
            is ConnectionAttemptResult.Superseded,
            is ConnectionAttemptResult.Closed -> {
                // Must not save credentials for non-installed attempts.
            }
        }
    }

    /**
     * Local reachability recovery only. Never activated for remote failures or auth failures.
     * Message is sanitized — no raw addresses or exception text.
     */
    private fun offerLocalRecovery(profileId: SavedPoolId, epoch: Int) {
        if (!isRequestLive(epoch)) return
        _localRecovery.value = LocalRecoveryState.NeedsDiscovery(
            profileId = profileId,
            message = "Couldn't reach the saved home address on this network."
        )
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

    fun clearStatusMessage(expected: String? = null) {
        if (expected == null) {
            _statusMessage.value = null
        } else {
            _statusMessage.compareAndSet(expected, null)
        }
    }

    override fun onCleared() {
        localRecoveryJob?.cancel()
        beginConnectionRequest()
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
