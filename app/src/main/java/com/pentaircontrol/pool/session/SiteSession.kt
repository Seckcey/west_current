package com.pentaircontrol.pool.session

import androidx.annotation.VisibleForTesting
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CommandOrchestrator
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.domain.ControllerPreferenceIdentityProvider
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.ControllerTempUnitStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Application session: owns active adapter, last-known snapshot, connection presentation,
 * and command orchestration.
 *
 * ## Lifecycle (Phase 1.4)
 * Construct with a scope owned by the caller (typically [androidx.lifecycle.viewModelScope]).
 * [close] is **non-blocking**: it synchronously invalidates the session and schedules
 * best-effort adapter disposal on [cleanup] without blocking the caller thread.
 *
 * ## Connection generation
 * A monotonic [connectionGeneration] is bumped on disconnect, close, and new-target connect.
 * Reconnect/retry cycles capture the generation and refuse to install if it no longer matches.
 *
 * ## Reconnect / retry ownership
 * Automatic reconnect and explicit retry share one [reconnectJob] + single-flight flag.
 * Disconnect/close cancel that job so stale connects cannot install.
 */
class SiteSession(
    private val scope: CoroutineScope,
    private val settings: AppPreferencesStore,
    private val screenLogicFactory: () -> PoolSystemAdapter = { ScreenLogicAdapter() },
    private val simulatorFactory: () -> SimulatorAdapter = { SimulatorAdapter() },
    private val orchestrator: CommandOrchestrator = CommandOrchestrator(),
    private val pollIntervalMs: Long = 5_000L,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy.PRODUCTION,
    private val instrumentation: ReconnectInstrumentation = ReconnectInstrumentation.NOOP,
    private val cleanup: AdapterCleanupScheduler = AdapterCleanupScheduler()
) {
    private val installMutex = Mutex()
    private val adapterRef = AtomicReference<PoolSystemAdapter?>(null)
    private var pollJob: Job? = null
    /** Owns both automatic reconnect and explicit retry. */
    private var reconnectJob: Job? = null
    private val reconnectInFlight = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    /**
     * Monotonic generation. Bumped on disconnect, close, and new connection target selection.
     * Install only when the cycle's captured generation still matches.
     */
    private val connectionGeneration = AtomicInteger(0)

    private var lastLivePath: ConnectionPath = ConnectionPath.UNKNOWN

    /** In-memory only — never persisted. Cleared on disconnect/close. */
    private val activeTargetRef = AtomicReference<AdapterConnectionTarget?>(null)
    private val activeFactoryRef = AtomicReference<(() -> PoolSystemAdapter)?>(null)
    /**
     * Expected controller identity for the active connection session (saved-pool reconnect).
     * Enforced on initial install, automatic reconnect, and explicit retry.
     * Cleared on unrelated new target, disconnect, and close.
     */
    private val expectedControllerIdentityRef = AtomicReference<String?>(null)
    private var consecutiveRefreshFailures: Int = 0

    /**
     * User-confirmed fallback temperature unit for the **current** connection session.
     * Holds only user-confirmed or saved values — never controller-reported units
     * (those live on the adapter/snapshot and take precedence). Restored from
     * per-controller prefs once the controller reports its identity; cleared from
     * memory on disconnect/close (prefs retained until explicitly forgotten).
     */
    private val confirmedTemperatureUnit = AtomicReference<TemperatureUnit?>(null)

    /**
     * Controller-reported preference identity for the active connection
     * (see [ControllerPreferenceIdentityProvider]). Null for the simulator,
     * for adapters that don't report one, and until the controller's own ID
     * has been decoded. Never derived from credentials, addresses, or targets.
     */
    private val activeControllerIdentity = AtomicReference<String?>(null)

    private val lastReconnectAttempts = AtomicInteger(0)

    private val _connection = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    private val _site = MutableStateFlow<SiteSnapshot?>(null)
    val site: StateFlow<SiteSnapshot?> = _site.asStateFlow()

    private val _gateways = MutableStateFlow<List<DiscoveredGateway>>(emptyList())
    val gateways: StateFlow<List<DiscoveredGateway>> = _gateways.asStateFlow()

    val commandReceipts: StateFlow<List<CommandReceipt>> = orchestrator.receipts

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _lastReject = MutableStateFlow<String?>(null)
    val lastReject: StateFlow<String?> = _lastReject.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingHeatConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingHeatConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _canRetryConnection = MutableStateFlow(false)
    val canRetryConnection: StateFlow<Boolean> = _canRetryConnection.asStateFlow()

    /**
     * True when a manual unit confirmation can be remembered for the active
     * controller (a controller-reported identity exists). False → session-only.
     */
    private val _canRememberTemperatureUnit = MutableStateFlow(false)
    val canRememberTemperatureUnit: StateFlow<Boolean> = _canRememberTemperatureUnit.asStateFlow()

    /**
     * The manually saved fallback for the active controller, or null when none exists.
     * Lets the UI distinguish "remembered" from "session-only differs from remembered".
     */
    private val _savedTemperatureUnit = MutableStateFlow<TemperatureUnit?>(null)
    val savedTemperatureUnit: StateFlow<TemperatureUnit?> = _savedTemperatureUnit.asStateFlow()

    data class PendingHeatConfirmation(
        val bodyId: BodyId,
        val temperature: Temperature,
        val reason: String
    )

    init {
        settings.clearSensitiveConnectionKeys()
        // Idempotent: purge legacy Phase 1.5 target-derived temperature-unit keys.
        settings.migrateLegacyControllerTempUnitKeys()
    }

    fun isClosed(): Boolean = closed.get()

    /**
     * Idempotent, **non-blocking** teardown for [androidx.lifecycle.ViewModel.onCleared].
     *
     * Synchronously: marks closed, bumps generation, cancels poll/reconnect/retry,
     * clears credentials/target/unit/receipts, detaches adapter reference, publishes Disconnected.
     * Does **not** wait on mutex, network, or adapter disconnect.
     * Best-effort [PoolSystemAdapter.disconnect] runs asynchronously via [cleanup].
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        invalidateGeneration()
        cancelPoll()
        cancelReconnectOwned()
        _canRetryConnection.value = false
        val old = adapterRef.getAndSet(null)
        clearCredentialsSync()
        orchestrator.clear()
        _pendingConfirmation.value = null
        _connection.value = ConnectionStatus.Disconnected
        cleanup.scheduleDisconnect(old)
    }

    suspend fun discoverLocal() {
        discoverLocalInternal(publishConnectionState = true)
    }

    /**
     * Side-effect-contained discovery for saved-local recovery: does not force the global
     * connection state to Connecting, so it cannot clobber another in-flight connection.
     */
    suspend fun discoverLocalQuiet(): List<DiscoveredGateway> =
        discoverLocalInternal(publishConnectionState = false)

    private suspend fun discoverLocalInternal(publishConnectionState: Boolean): List<DiscoveredGateway> {
        if (closed.get()) {
            if (publishConnectionState) {
                _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            }
            return emptyList()
        }
        if (publishConnectionState) {
            _connection.value = ConnectionStatus.Connecting
            _lastError.value = null
        }
        return try {
            val sl = screenLogicFactory()
            val found = sl.discoverGateways()
            _gateways.value = found
            if (publishConnectionState) {
                if (found.isEmpty()) {
                    _connection.value = ConnectionStatus.ConnectionFailed(
                        "No ScreenLogic gateways found on this Wi‑Fi. " +
                            "Use Remote Connect, manual IP, or Simulator."
                    )
                } else {
                    _connection.value = ConnectionStatus.Disconnected
                }
            }
            found
        } catch (e: Exception) {
            if (publishConnectionState) {
                _connection.value = ConnectionStatus.ConnectionFailed(
                    e.message ?: "Discovery failed"
                )
            }
            emptyList()
        }
    }

    suspend fun connectLocal(
        gateway: DiscoveredGateway,
        password: String = "",
        expectedControllerIdentity: String? = null
    ): ConnectionAttemptResult =
        connect(ScreenLogicLocalTarget(gateway, password), screenLogicFactory, expectedControllerIdentity)

    suspend fun connectManual(
        ip: String,
        port: Int,
        password: String = "",
        expectedControllerIdentity: String? = null
    ): ConnectionAttemptResult {
        val gw = DiscoveredGateway(
            id = "$ip:$port",
            displayName = "Manual $ip",
            address = ip.trim(),
            port = port,
            path = ConnectionPath.LOCAL_LAN
        )
        return connectLocal(gw, password, expectedControllerIdentity)
    }

    suspend fun connectRemote(
        systemCode: String,
        password: String = "",
        expectedControllerIdentity: String? = null
    ): ConnectionAttemptResult =
        connect(
            ScreenLogicRemoteTarget(systemCode.trim(), password),
            screenLogicFactory,
            expectedControllerIdentity
        )

    suspend fun connectSimulator(profileName: String = "Demo EasyTouch"): ConnectionAttemptResult =
        connect(
            SimulatorConnectionTarget(profileName),
            { simulatorFactory() },
            expectedControllerIdentity = null
        )

    /**
     * Overload without expected identity — preserves existing trailing-lambda and
     * two-argument call sites (`connectWithFactory(target) { ... }` /
     * `connectWithFactory(target, factory)`).
     */
    suspend fun connectWithFactory(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ): ConnectionAttemptResult =
        connect(target, factory, expectedControllerIdentity = null)

    /**
     * Connect with optional pre-install controller-identity validation for saved pools.
     */
    suspend fun connectWithFactory(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter,
        expectedControllerIdentity: String?
    ): ConnectionAttemptResult =
        connect(target, factory, expectedControllerIdentity)

    /**
     * Saved-pool reconnect using this session's [screenLogicFactory] (same adapter path
     * as manual/remote connect — no second engine, injectable in tests).
     */
    suspend fun connectWithSessionFactory(
        target: AdapterConnectionTarget,
        expectedControllerIdentity: String? = null
    ): ConnectionAttemptResult =
        connect(target, screenLogicFactory, expectedControllerIdentity)

    suspend fun connectWithAdapter(
        target: AdapterConnectionTarget,
        newAdapter: PoolSystemAdapter,
        expectedControllerIdentity: String? = null
    ): ConnectionAttemptResult =
        connect(target, { newAdapter }, expectedControllerIdentity)

    /**
     * Connect a candidate privately, validate optional expected controller identity,
     * then install only if generation/target still own the session.
     *
     * Never publishes mismatched candidate site data or enables equipment controls
     * for a rejected candidate.
     */
    private suspend fun connect(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter,
        expectedControllerIdentity: String?
    ): ConnectionAttemptResult {
        if (closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            _lastError.value = CLOSED_MESSAGE
            return ConnectionAttemptResult.Closed()
        }

        // New target selection: invalidate any in-flight reconnect/retry for prior generation.
        val gen = invalidateGeneration()
        cancelPoll()
        cancelReconnectOwned()
        val previous = adapterRef.getAndSet(null)
        cleanup.scheduleDisconnect(previous)

        orchestrator.clear()
        _lastError.value = null
        _lastReject.value = null
        _canRetryConnection.value = false
        consecutiveRefreshFailures = 0
        // Clear installed-session identity only — candidate identity is private until install.
        confirmedTemperatureUnit.set(null)
        activeControllerIdentity.set(null)
        _canRememberTemperatureUnit.value = false
        _savedTemperatureUnit.value = null
        activeTargetRef.set(target)
        activeFactoryRef.set(factory)
        // Persist expected identity for reconnect/retry of this same session.
        expectedControllerIdentityRef.set(expectedControllerIdentity)
        _connection.value = ConnectionStatus.Connecting

        instrumentation.onAdapterCreated()
        val newAdapter = factory()
        try {
            instrumentation.onConnectCall()
            newAdapter.connect(target)
            if (closed.get() || connectionGeneration.get() != gen || activeTargetRef.get() !== target) {
                cleanup.scheduleDisconnect(newAdapter)
                return if (closed.get()) ConnectionAttemptResult.Closed(gen)
                else ConnectionAttemptResult.Superseded(gen)
            }

            // Candidate snapshot — not yet published.
            var snap = newAdapter.snapshot.value ?: newAdapter.refresh()
            val candidateIdentity = readCandidateIdentity(newAdapter)

            val identityCheck = validateCandidateIdentity(
                expected = expectedControllerIdentity,
                candidate = candidateIdentity
            )
            if (identityCheck != null) {
                cleanup.scheduleDisconnect(newAdapter)
                if (closed.get() || connectionGeneration.get() != gen) {
                    return if (closed.get()) ConnectionAttemptResult.Closed(gen)
                    else ConnectionAttemptResult.Superseded(gen)
                }
                _connection.value = ConnectionStatus.ConnectionFailed(identityCheck.userMessage)
                _lastError.value = identityCheck.reason
                return ConnectionAttemptResult.Rejected(
                    generation = gen,
                    reason = identityCheck.reason,
                    code = identityCheck.code
                )
            }

            // Prepare effective unit on the candidate without mutating global identity first.
            snap = applyCandidateTemperatureUnit(newAdapter, snap, candidateIdentity)

            if (!tryInstallAdapter(gen, target, newAdapter, snap, candidateIdentity)) {
                cleanup.scheduleDisconnect(newAdapter)
                return when {
                    closed.get() -> {
                        _connection.value = ConnectionStatus.Disconnected
                        ConnectionAttemptResult.Closed(gen)
                    }
                    connectionGeneration.get() != gen || activeTargetRef.get() !== target ->
                        ConnectionAttemptResult.Superseded(gen)
                    else -> {
                        _connection.value = ConnectionStatus.ConnectionFailed(
                            "Connection was canceled."
                        )
                        ConnectionAttemptResult.Failed(gen, "Connection was canceled.")
                    }
                }
            }
            return ConnectionAttemptResult.Installed(
                generation = gen,
                target = target,
                controllerIdentity = candidateIdentity,
                connectionStatus = _connection.value
            )
        } catch (e: Exception) {
            cleanup.scheduleDisconnect(newAdapter)
            if (closed.get()) return ConnectionAttemptResult.Closed(gen)
            if (connectionGeneration.get() != gen || activeTargetRef.get() !== target) {
                return ConnectionAttemptResult.Superseded(gen)
            }
            val status = newAdapter.connection.value
            val auth = status is ConnectionStatus.AuthenticationRequired
            _connection.value = when (status) {
                is ConnectionStatus.AuthenticationRequired -> status
                is ConnectionStatus.ConnectionFailed -> status
                else -> ConnectionStatus.ConnectionFailed(
                    e.message ?: "Connection failed"
                )
            }
            _lastError.value = e.message
            return ConnectionAttemptResult.Failed(
                generation = gen,
                message = e.message ?: "Connection failed",
                authenticationRequired = auth
            )
        }
    }

    /**
     * User confirmation of a fallback temperature scale.
     *
     * Applied to the current session when accepted. **Persisted only when** the
     * controller has not reported a unit itself, a controller-reported preference
     * identity exists, and the value differs from what is already stored (see
     * [ControllerTempUnitStore.save]). Controller-/adapter-reported units are never
     * overridden and never written to preferences.
     *
     * @return true when the confirmation was applied; false when it was rejected
     * (closed session, UNKNOWN unit, or an authoritative unit already in effect) —
     * callers must not report success for a rejected confirmation.
     */
    fun confirmSessionTemperatureUnit(unit: TemperatureUnit): Boolean {
        if (closed.get()) return false
        if (unit == TemperatureUnit.UNKNOWN) return false
        // Never override an authoritative unit (controller-reported or simulator profile).
        val current = _site.value
        if (current?.temperatureUnitSource == TemperatureUnitSource.CONTROLLER ||
            current?.temperatureUnitSource == TemperatureUnitSource.ADAPTER
        ) {
            return false
        }
        confirmedTemperatureUnit.set(unit)
        val a = adapterRef.get()
        applyFallbackToAdapter(a, unit)
        _site.value = current?.withConfirmedUnit(unit, TemperatureUnitSource.SAVED_OR_SESSION)
            ?: a?.snapshot?.value
        // Persist only under a controller-reported identity. Without one, the
        // confirmation is session-only and nothing is written.
        activeControllerIdentity.get()?.let { identity ->
            ControllerTempUnitStore.save(settings, identity, unit)
            _savedTemperatureUnit.value = unit
        }
        return true
    }

    /**
     * Clears the **saved fallback** preference for the active controller and the
     * in-memory session fallback. Does **not** erase a controller-reported unit on
     * the live snapshot — and because polling never writes preferences, the cleared
     * value stays cleared through refreshes, reconnects, and process restarts.
     */
    fun forgetSavedTemperatureUnit() {
        if (closed.get()) return
        activeControllerIdentity.get()?.let { identity ->
            ControllerTempUnitStore.clear(settings, identity)
        }
        _savedTemperatureUnit.value = null
        confirmedTemperatureUnit.set(null)
        val a = adapterRef.get()
        if (a is ScreenLogicAdapter) {
            a.clearFallbackTemperatureUnit()
            // Prefer adapter snapshot (still has controller unit if reported).
            _site.value = a.snapshot.value
        } else if (_site.value?.temperatureUnitSource == TemperatureUnitSource.CONTROLLER ||
            _site.value?.temperatureUnitSource == TemperatureUnitSource.ADAPTER
        ) {
            // Keep authoritative unit
        } else {
            _site.value = _site.value?.withConfirmedUnit(
                TemperatureUnit.UNKNOWN,
                TemperatureUnitSource.UNKNOWN
            )
        }
    }

    fun sessionConfirmedTemperatureUnit(): TemperatureUnit? = confirmedTemperatureUnit.get()

    fun hasSavedTemperatureUnitForActiveController(): Boolean {
        val identity = activeControllerIdentity.get() ?: return false
        return ControllerTempUnitStore.load(settings, identity) != null
    }

    /** True when confirmations can be remembered (controller reported an identity). */
    fun canRememberTemperatureUnitForActiveController(): Boolean =
        activeControllerIdentity.get() != null

    /**
     * Controller-reported preference identity for the active connection, or null.
     * Never derived from credentials. Safe for saved-pool merge matching only —
     * not for encryption and not for UI display of secrets.
     */
    fun activeControllerIdentity(): String? = activeControllerIdentity.get()

    @VisibleForTesting
    fun activeControllerIdentityForTest(): String? = activeControllerIdentity.get()

    /**
     * Invalidates the current generation, cancels reconnect/retry, stops poll,
     * clears credentials. Adapter dispose is asynchronous.
     */
    suspend fun disconnect() {
        if (closed.get()) return
        invalidateGeneration()
        cancelPoll()
        cancelReconnectOwned()
        val old = adapterRef.getAndSet(null)
        clearCredentialsSync()
        consecutiveRefreshFailures = 0
        orchestrator.clear()
        _canRetryConnection.value = false
        _pendingConfirmation.value = null
        _connection.value = ConnectionStatus.Disconnected
        cleanup.scheduleDisconnect(old)
    }

    /**
     * Explicit retry after automatic reconnect exhaustion.
     * Shares [reconnectJob] with automatic reconnect (single-flight, cancelable by disconnect/close).
     */
    suspend fun retryConnection(): Boolean {
        if (closed.get()) {
            _lastError.value = CLOSED_MESSAGE
            return false
        }
        if (!reconnectInFlight.compareAndSet(false, true)) {
            return false
        }
        val target = activeTargetRef.get()
        val factory = activeFactoryRef.get()
        if (target == null || factory == null) {
            reconnectInFlight.set(false)
            _lastError.value = "No saved connection for retry. Connect again."
            _canRetryConnection.value = false
            return false
        }
        val gen = connectionGeneration.get()
        _canRetryConnection.value = false
        _connection.value = ConnectionStatus.Reconnecting

        val result = CompletableDeferred<Boolean>()
        reconnectJob = scope.launch {
            try {
                instrumentation.onReconnectCycleStart()
                try {
                    val ok = attemptConnectCycle(
                        target = target,
                        factory = factory,
                        generation = gen,
                        maxAttempts = reconnectPolicy.maxAttempts,
                        recordAttempts = true
                    )
                    result.complete(ok)
                } finally {
                    instrumentation.onReconnectCycleEnd()
                }
            } catch (e: CancellationException) {
                result.complete(false)
                throw e
            } catch (_: Exception) {
                result.complete(false)
            } finally {
                reconnectInFlight.set(false)
            }
        }
        return try {
            result.await()
        } catch (_: CancellationException) {
            false
        }
    }

    suspend fun refreshNow() {
        if (closed.get()) return
        val gen = connectionGeneration.get()
        val a = adapterRef.get() ?: return
        try {
            val snap = a.refresh()
            if (closed.get()) return
            _site.value = reconcileEffectiveTemperatureUnit(a, snap, gen)
            consecutiveRefreshFailures = 0
            _connection.value = a.connection.value
        } catch (e: Exception) {
            handleRefreshFailure(e.message ?: "Refresh failed")
        }
    }

    suspend fun toggleCircuit(circuitId: CircuitId, currentlyOn: Boolean): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_CIRCUIT,
                circuitId = circuitId,
                circuitOn = !currentlyOn
            )
        )
    }

    suspend fun setHeatSetPoint(
        bodyId: BodyId,
        temperature: Temperature,
        elevatedConfirmed: Boolean = false
    ): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        val result = submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_HEAT_SETPOINT,
                bodyId = bodyId,
                temperature = temperature,
                elevatedHeatConfirmed = elevatedConfirmed
            )
        )
        if (result.requiresConfirmation) {
            _pendingConfirmation.value = PendingHeatConfirmation(
                bodyId = bodyId,
                temperature = temperature,
                reason = result.confirmationReason ?: "Confirmation required"
            )
        } else {
            _pendingConfirmation.value = null
        }
        return result
    }

    fun clearPendingConfirmation() {
        _pendingConfirmation.value = null
    }

    suspend fun setHeatMode(bodyId: BodyId, mode: HeatMode): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SET_HEAT_MODE,
                bodyId = bodyId,
                heatMode = mode
            )
        )
    }

    suspend fun sendLightProgram(
        programId: LightProgramId,
        targetId: LightTargetId? = null
    ): CommandOrchestrator.SubmitResult {
        if (closed.get()) return closedReject()
        val resolvedTarget = targetId
            ?: _site.value?.lightProgram(programId)?.targetId
        return submit(
            DomainCommand(
                id = UUID.randomUUID().toString(),
                kind = DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = programId,
                lightTargetId = resolvedTarget
            )
        )
    }

    private fun closedReject() = CommandOrchestrator.SubmitResult(
        rejectedReason = CLOSED_MESSAGE
    )

    private fun activeCapabilities(): SystemCapabilities {
        return _site.value?.capabilities ?: SystemCapabilities()
    }

    private suspend fun submit(command: DomainCommand): CommandOrchestrator.SubmitResult {
        val a = adapterRef.get()
        val result = orchestrator.submit(
            commandInput = command,
            connection = _connection.value,
            adapter = a,
            currentSnapshot = _site.value,
            capabilities = activeCapabilities()
        )
        if (result.rejectedReason != null) {
            _lastReject.value = result.rejectedReason
        }
        if (a != null && _connection.value.isLiveConnected && !closed.get()) {
            try {
                val gen = connectionGeneration.get()
                val snap = a.snapshot.value ?: a.refresh()
                _site.value = reconcileEffectiveTemperatureUnit(a, snap, gen)
                _connection.value = a.connection.value
            } catch (_: Exception) {
            }
        }
        return result
    }

    private fun startPolling(forGeneration: Int) {
        if (closed.get()) return
        cancelPoll()
        pollJob = scope.launch {
            while (isActive && !closed.get() && connectionGeneration.get() == forGeneration) {
                delay(pollIntervalMs)
                if (closed.get() || reconnectInFlight.get()) continue
                if (connectionGeneration.get() != forGeneration) break
                val status = _connection.value
                if (status.isLiveConnected || status is ConnectionStatus.StaleOrDegraded) {
                    try {
                        val a = adapterRef.get() ?: continue
                        val snap = a.refresh()
                        if (closed.get() || connectionGeneration.get() != forGeneration) break
                        _site.value = reconcileEffectiveTemperatureUnit(a, snap, forGeneration)
                        consecutiveRefreshFailures = 0
                        _connection.value = a.connection.value
                    } catch (e: Exception) {
                        if (!closed.get() && connectionGeneration.get() == forGeneration) {
                            handleRefreshFailure(e.message ?: "Lost equipment connection")
                        }
                    }
                }
            }
        }
    }

    private fun handleRefreshFailure(reason: String) {
        if (closed.get()) return
        consecutiveRefreshFailures++
        _connection.value = ConnectionStatus.StaleOrDegraded(
            lastPath = lastLivePath,
            reason = reason,
            lastSuccessAtMs = _site.value?.asOfMs
        )
        _lastError.value = reason
        if (consecutiveRefreshFailures >= reconnectPolicy.failuresBeforeReconnect) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (closed.get()) return
        if (!reconnectInFlight.compareAndSet(false, true)) {
            return
        }
        val gen = connectionGeneration.get()
        val target = activeTargetRef.get()
        val factory = activeFactoryRef.get()
        if (target == null || factory == null) {
            reconnectInFlight.set(false)
            return
        }
        reconnectJob = scope.launch {
            try {
                if (closed.get() || connectionGeneration.get() != gen) return@launch
                instrumentation.onReconnectCycleStart()
                try {
                    performBoundedReconnect(gen, target, factory)
                } finally {
                    instrumentation.onReconnectCycleEnd()
                }
            } finally {
                reconnectInFlight.set(false)
            }
        }
    }

    private suspend fun performBoundedReconnect(
        generation: Int,
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        if (closed.get() || connectionGeneration.get() != generation) return
        if (activeTargetRef.get() !== target) return

        _connection.value = ConnectionStatus.Reconnecting
        _canRetryConnection.value = false

        // Detach failed adapter without bumping generation (same connection session).
        val failed = adapterRef.getAndSet(null)
        cleanup.scheduleDisconnect(failed)

        val ok = attemptConnectCycle(
            target = target,
            factory = factory,
            generation = generation,
            maxAttempts = reconnectPolicy.maxAttempts,
            recordAttempts = true
        )
        if (!ok && !closed.get() && connectionGeneration.get() == generation) {
            _canRetryConnection.value =
                activeTargetRef.get() != null && activeFactoryRef.get() != null
        }
    }

    /**
     * @return true if a live adapter was installed for [generation]
     */
    private suspend fun attemptConnectCycle(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter,
        generation: Int,
        maxAttempts: Int,
        recordAttempts: Boolean
    ): Boolean {
        var lastError: String? = null
        var attempts = 0
        for (attempt in 0 until maxAttempts) {
            if (!isGenerationLive(generation, target)) return false
            val delayMs = reconnectPolicy.delayBeforeAttempt(attempt)
            if (delayMs > 0) delay(delayMs)
            if (!isGenerationLive(generation, target)) return false
            attempts++
            _connection.value = ConnectionStatus.Reconnecting
            instrumentation.onAdapterCreated()
            val fresh = factory()
            try {
                applyFallbackToAdapter(fresh, confirmedTemperatureUnit.get())
                instrumentation.onConnectCall()
                fresh.connect(target)
                var snap = fresh.snapshot.value ?: fresh.refresh()
                val candidateIdentity = readCandidateIdentity(fresh)
                val expected = expectedControllerIdentityRef.get()
                val identityCheck = validateCandidateIdentity(expected, candidateIdentity)
                if (identityCheck != null) {
                    cleanup.scheduleDisconnect(fresh)
                    lastError = identityCheck.reason
                    // Keep trying within the cycle only for transient connect failures;
                    // identity rejection is definitive for this candidate.
                    continue
                }
                snap = applyCandidateTemperatureUnit(fresh, snap, candidateIdentity)
                if (!tryInstallAdapter(generation, target, fresh, snap, candidateIdentity)) {
                    cleanup.scheduleDisconnect(fresh)
                    return false
                }
                if (recordAttempts) lastReconnectAttempts.set(attempts)
                return true
            } catch (e: CancellationException) {
                cleanup.scheduleDisconnect(fresh)
                throw e
            } catch (e: Exception) {
                lastError = e.message
                cleanup.scheduleDisconnect(fresh)
            }
        }
        if (recordAttempts) lastReconnectAttempts.set(attempts)
        if (isGenerationLive(generation, target)) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                "Reconnection failed after $maxAttempts attempts" +
                    (lastError?.let { ": $it" } ?: ".")
            )
            _lastError.value = lastError
        }
        return false
    }

    private fun isGenerationLive(generation: Int, target: AdapterConnectionTarget): Boolean {
        return !closed.get() &&
            connectionGeneration.get() == generation &&
            activeTargetRef.get() === target
    }

    /**
     * Install only if session is open, generation matches, and target is still active.
     * @return true if installed
     */
    private suspend fun tryInstallAdapter(
        generation: Int,
        target: AdapterConnectionTarget,
        fresh: PoolSystemAdapter,
        snap: SiteSnapshot,
        candidateIdentity: String?
    ): Boolean {
        if (!isGenerationLive(generation, target)) return false
        return installMutex.withLock {
            if (!isGenerationLive(generation, target)) return@withLock false
            // Install only after validation — first publication of site/connection.
            adapterRef.set(fresh)
            _site.value = snap
            consecutiveRefreshFailures = 0
            lastLivePath = target.path
            _connection.value = fresh.connection.value
            _canRetryConnection.value = false
            // Global identity is applied only on successful install.
            applyInstalledIdentity(candidateIdentity, fresh)
            instrumentation.onSuccessfulInstall()
            startPolling(forGeneration = generation)
            true
        }
    }

    /** Read candidate identity without mutating global session state. */
    private fun readCandidateIdentity(adapter: PoolSystemAdapter): String? =
        (adapter as? ControllerPreferenceIdentityProvider)?.controllerPreferenceIdentity()

    private data class IdentityReject(
        val code: ConnectionAttemptResult.RejectCode,
        val reason: String,
        val userMessage: String
    )

    /**
     * When an expected saved identity is known:
     * - matching candidate → ok
     * - different candidate → IDENTITY_MISMATCH
     * - candidate reports none → CONTROLLER_IDENTITY_UNAVAILABLE (fail closed)
     * When no expected identity: install allowed even if candidate identity is null.
     */
    private fun validateCandidateIdentity(
        expected: String?,
        candidate: String?
    ): IdentityReject? {
        if (expected == null) return null
        if (candidate == null) {
            return IdentityReject(
                code = ConnectionAttemptResult.RejectCode.CONTROLLER_IDENTITY_UNAVAILABLE,
                reason = "ControllerIdentityUnavailable",
                userMessage = "The controller did not report its identity. Connection was not kept."
            )
        }
        if (expected != candidate) {
            return IdentityReject(
                code = ConnectionAttemptResult.RejectCode.IDENTITY_MISMATCH,
                reason = "Controller identity mismatch",
                userMessage = "That device doesn't match the saved pool."
            )
        }
        return null
    }

    @VisibleForTesting
    fun expectedControllerIdentityForTest(): String? = expectedControllerIdentityRef.get()

    /**
     * Apply temperature fallback on a candidate adapter using prefs for the candidate
     * identity, without writing to [activeControllerIdentity] until install.
     */
    private fun applyCandidateTemperatureUnit(
        adapter: PoolSystemAdapter,
        snap: SiteSnapshot,
        candidateIdentity: String?
    ): SiteSnapshot {
        when (snap.temperatureUnitSource) {
            TemperatureUnitSource.CONTROLLER,
            TemperatureUnitSource.ADAPTER -> return snap
            TemperatureUnitSource.SAVED_OR_SESSION,
            TemperatureUnitSource.UNKNOWN -> Unit
        }
        if (snap.temperatureUnit != TemperatureUnit.UNKNOWN &&
            snap.temperatureUnitSource == TemperatureUnitSource.SAVED_OR_SESSION
        ) {
            return snap
        }
        val fallback = candidateIdentity?.let { ControllerTempUnitStore.load(settings, it) }
            ?: confirmedTemperatureUnit.get()
            ?: return snap
        if (fallback == TemperatureUnit.UNKNOWN) return snap
        applyFallbackToAdapter(adapter, fallback)
        return snap.withConfirmedUnit(fallback, TemperatureUnitSource.SAVED_OR_SESSION)
    }

    /**
     * Apply controller identity for an installed session (never for a rejected candidate).
     * Mid-session identity changes adopt the new controller's saved fallback and drop the old.
     */
    private fun applyInstalledIdentity(identity: String?, adapter: PoolSystemAdapter) {
        if (identity == null) {
            _canRememberTemperatureUnit.value = false
            _savedTemperatureUnit.value = null
            return
        }
        val previous = activeControllerIdentity.get()
        if (identity == previous) return
        activeControllerIdentity.set(identity)
        _canRememberTemperatureUnit.value = true
        val saved = ControllerTempUnitStore.load(settings, identity)
        _savedTemperatureUnit.value = saved
        if (previous != null) {
            // Controller switch mid-session: do not leak previous controller's fallback.
            confirmedTemperatureUnit.set(saved)
            applyFallbackToAdapter(adapter, saved ?: TemperatureUnit.UNKNOWN)
        } else if (saved != null && confirmedTemperatureUnit.get() == null) {
            confirmedTemperatureUnit.set(saved)
            applyFallbackToAdapter(adapter, saved)
        }
    }

    /**
     * Effective unit precedence for installed session polls/refreshes:
     * 1. Controller-reported / adapter-declared unit already on [snap]
     * 2. Saved or session fallback ([confirmedTemperatureUnit])
     * 3. UNKNOWN (heat commands stay blocked)
     *
     * Never mutates global identity from a candidate that is not installed.
     */
    private fun reconcileEffectiveTemperatureUnit(
        adapter: PoolSystemAdapter,
        snap: SiteSnapshot,
        expectedGeneration: Int
    ): SiteSnapshot {
        // Mid-session identity updates only for the installed adapter/generation.
        if (!closed.get() && connectionGeneration.get() == expectedGeneration &&
            adapterRef.get() === adapter
        ) {
            val identity = readCandidateIdentity(adapter)
            if (identity != null && identity != activeControllerIdentity.get()) {
                applyInstalledIdentity(identity, adapter)
            }
        }
        when (snap.temperatureUnitSource) {
            TemperatureUnitSource.CONTROLLER,
            TemperatureUnitSource.ADAPTER -> return snap
            TemperatureUnitSource.SAVED_OR_SESSION,
            TemperatureUnitSource.UNKNOWN -> Unit
        }

        if (snap.temperatureUnit != TemperatureUnit.UNKNOWN &&
            snap.temperatureUnitSource == TemperatureUnitSource.SAVED_OR_SESSION
        ) {
            return snap
        }

        val fallback = confirmedTemperatureUnit.get() ?: return snap
        if (fallback == TemperatureUnit.UNKNOWN) return snap
        applyFallbackToAdapter(adapter, fallback)
        return snap.withConfirmedUnit(fallback, TemperatureUnitSource.SAVED_OR_SESSION)
    }

    private fun applyFallbackToAdapter(adapter: PoolSystemAdapter?, unit: TemperatureUnit?) {
        if (adapter == null || unit == null) return
        if (adapter is ScreenLogicAdapter) {
            adapter.setFallbackTemperatureUnit(unit)
        }
    }

    private fun clearCredentialsSync() {
        activeTargetRef.set(null)
        activeFactoryRef.set(null)
        expectedControllerIdentityRef.set(null)
        confirmedTemperatureUnit.set(null)
        activeControllerIdentity.set(null)
        _canRememberTemperatureUnit.value = false
        _savedTemperatureUnit.value = null
        // Preference store retains per-controller unit; do not wipe it on disconnect.
    }

    private fun invalidateGeneration(): Int = connectionGeneration.incrementAndGet()

    private fun cancelPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun cancelReconnectOwned() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectInFlight.set(false)
    }

    fun isReconnectInFlight(): Boolean = reconnectInFlight.get()

    fun isPollingActive(): Boolean = pollJob?.isActive == true

    @VisibleForTesting
    fun lastAutomaticReconnectAttempts(): Int = lastReconnectAttempts.get()

    @VisibleForTesting
    fun connectionGenerationForTest(): Int = connectionGeneration.get()

    /**
     * In-memory connection target for the active session only.
     * Used to optionally save a pool after success. Never persisted to ordinary preferences.
     * Callers must not put this into StateFlow or logs.
     */
    fun activeConnectionTarget(): AdapterConnectionTarget? = activeTargetRef.get()

    @VisibleForTesting
    fun activeConnectionTargetForTest(): AdapterConnectionTarget? = activeTargetRef.get()

    @VisibleForTesting
    fun adapterForTest(): PoolSystemAdapter? = adapterRef.get()

    @VisibleForTesting
    suspend fun awaitCleanupIdle() = cleanup.awaitIdle()

    @VisibleForTesting
    fun cleanupScheduledCount(): Int = cleanup.scheduledCount()

    @VisibleForTesting
    fun cleanupCompletedCount(): Int = cleanup.completedCount()

    companion object {
        const val CLOSED_MESSAGE = "Session is closed."
    }
}
