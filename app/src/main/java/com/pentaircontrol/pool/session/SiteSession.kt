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
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.ControllerIdentity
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
    private var consecutiveRefreshFailures: Int = 0

    /**
     * User-confirmed temperature unit for the **current** connection session.
     * Survives automatic reconnect to the same target; restored from per-controller prefs
     * on connect; cleared from memory on disconnect/close (prefs retained until forgotten).
     */
    private val confirmedTemperatureUnit = AtomicReference<TemperatureUnit?>(null)

    /** Opaque controller key for the active target (null for simulator / unsupported). */
    private val activeControllerKey = AtomicReference<String?>(null)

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

    data class PendingHeatConfirmation(
        val bodyId: BodyId,
        val temperature: Temperature,
        val reason: String
    )

    init {
        settings.clearSensitiveConnectionKeys()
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
        if (closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            return
        }
        _connection.value = ConnectionStatus.Connecting
        _lastError.value = null
        try {
            val sl = screenLogicFactory()
            val found = sl.discoverGateways()
            _gateways.value = found
            if (found.isEmpty()) {
                _connection.value = ConnectionStatus.ConnectionFailed(
                    "No ScreenLogic gateways found on this Wi‑Fi. " +
                        "Use Remote Connect, manual IP, or Simulator."
                )
            } else {
                _connection.value = ConnectionStatus.Disconnected
            }
        } catch (e: Exception) {
            _connection.value = ConnectionStatus.ConnectionFailed(
                e.message ?: "Discovery failed"
            )
        }
    }

    suspend fun connectLocal(gateway: DiscoveredGateway, password: String = "") {
        connect(ScreenLogicLocalTarget(gateway, password), screenLogicFactory)
    }

    suspend fun connectManual(ip: String, port: Int, password: String = "") {
        val gw = DiscoveredGateway(
            id = "$ip:$port",
            displayName = "Manual $ip",
            address = ip.trim(),
            port = port,
            path = ConnectionPath.LOCAL_LAN
        )
        connectLocal(gw, password)
    }

    suspend fun connectRemote(systemCode: String, password: String = "") {
        connect(
            ScreenLogicRemoteTarget(systemCode.trim(), password),
            screenLogicFactory
        )
    }

    suspend fun connectSimulator(profileName: String = "Demo EasyTouch") {
        connect(
            SimulatorConnectionTarget(profileName),
            { simulatorFactory() }
        )
    }

    suspend fun connectWithFactory(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        connect(target, factory)
    }

    suspend fun connectWithAdapter(target: AdapterConnectionTarget, newAdapter: PoolSystemAdapter) {
        connect(target) { newAdapter }
    }

    private suspend fun connect(
        target: AdapterConnectionTarget,
        factory: () -> PoolSystemAdapter
    ) {
        if (closed.get()) {
            _connection.value = ConnectionStatus.ConnectionFailed(CLOSED_MESSAGE)
            _lastError.value = CLOSED_MESSAGE
            return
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
        // New target: clear in-memory unit, then restore only this controller's saved preference.
        confirmedTemperatureUnit.set(null)
        val controllerKey = ControllerIdentity.opaqueKey(target)
        activeControllerKey.set(controllerKey)
        restoreSavedTemperatureUnit(controllerKey)
        activeTargetRef.set(target)
        activeFactoryRef.set(factory)
        _connection.value = ConnectionStatus.Connecting

        instrumentation.onAdapterCreated()
        val newAdapter = factory()
        try {
            // Seed fallback before connect so first snapshot can use saved unit if needed.
            applyFallbackToAdapter(newAdapter, confirmedTemperatureUnit.get())
            instrumentation.onConnectCall()
            newAdapter.connect(target)
            var snap = newAdapter.snapshot.value ?: newAdapter.refresh()
            snap = reconcileEffectiveTemperatureUnit(newAdapter, snap)
            if (!tryInstallAdapter(gen, target, newAdapter, snap)) {
                cleanup.scheduleDisconnect(newAdapter)
                if (closed.get()) {
                    _connection.value = ConnectionStatus.Disconnected
                } else if (connectionGeneration.get() != gen) {
                    // Superseded by disconnect/close/another connect — leave their state.
                } else {
                    _connection.value = ConnectionStatus.ConnectionFailed(
                        "Connection was canceled."
                    )
                }
                return
            }
        } catch (e: Exception) {
            cleanup.scheduleDisconnect(newAdapter)
            if (closed.get() || connectionGeneration.get() != gen) return
            val status = newAdapter.connection.value
            _connection.value = when (status) {
                is ConnectionStatus.AuthenticationRequired -> status
                is ConnectionStatus.ConnectionFailed -> status
                else -> ConnectionStatus.ConnectionFailed(
                    e.message ?: "Connection failed"
                )
            }
            _lastError.value = e.message
        }
    }

    fun confirmSessionTemperatureUnit(unit: TemperatureUnit) {
        if (closed.get()) return
        if (unit == TemperatureUnit.UNKNOWN) return
        // Never override a controller-reported unit.
        val current = _site.value
        if (current?.temperatureUnitSource == TemperatureUnitSource.CONTROLLER) {
            return
        }
        confirmedTemperatureUnit.set(unit)
        val a = adapterRef.get()
        applyFallbackToAdapter(a, unit)
        if (current?.temperatureUnitSource != TemperatureUnitSource.CONTROLLER) {
            _site.value = current?.withConfirmedUnit(unit, TemperatureUnitSource.SAVED_OR_SESSION)
                ?: a?.snapshot?.value
        }
        // Persist fallback for this controller only (opaque key — never system code / password).
        // Simulator / adapter-declared units are not persisted here (no controller key).
        activeControllerKey.get()?.let { key ->
            ControllerTempUnitStore.save(settings, key, unit)
        }
    }

    /**
     * Clears the **saved fallback** preference for the active controller.
     * Does **not** erase a controller-reported unit on the live snapshot.
     */
    fun forgetSavedTemperatureUnit() {
        if (closed.get()) return
        activeControllerKey.get()?.let { key ->
            ControllerTempUnitStore.clear(settings, key)
        }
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
        val key = activeControllerKey.get() ?: return false
        return ControllerTempUnitStore.load(settings, key) != null
    }

    @VisibleForTesting
    fun activeControllerKeyForTest(): String? = activeControllerKey.get()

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
        val a = adapterRef.get() ?: return
        try {
            val snap = a.refresh()
            if (closed.get()) return
            _site.value = reconcileEffectiveTemperatureUnit(a, snap)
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
                val snap = a.snapshot.value ?: a.refresh()
                _site.value = reconcileEffectiveTemperatureUnit(a, snap)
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
                        _site.value = reconcileEffectiveTemperatureUnit(a, snap)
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
                snap = reconcileEffectiveTemperatureUnit(fresh, snap)
                if (!tryInstallAdapter(generation, target, fresh, snap)) {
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
        snap: SiteSnapshot
    ): Boolean {
        if (!isGenerationLive(generation, target)) return false
        return installMutex.withLock {
            if (!isGenerationLive(generation, target)) return@withLock false
            adapterRef.set(fresh)
            _site.value = snap
            consecutiveRefreshFailures = 0
            lastLivePath = target.path
            _connection.value = fresh.connection.value
            _canRetryConnection.value = false
            instrumentation.onSuccessfulInstall()
            startPolling(forGeneration = generation)
            true
        }
    }

    /**
     * Effective unit precedence:
     * 1. Controller-reported / adapter-declared unit already on [snap]
     * 2. Saved or session fallback ([confirmedTemperatureUnit])
     * 3. UNKNOWN
     *
     * When the controller reports a unit, persist it (correcting any conflicting saved value).
     * Simulator (ADAPTER source) is never written to preferences.
     */
    private fun reconcileEffectiveTemperatureUnit(
        adapter: PoolSystemAdapter,
        snap: SiteSnapshot
    ): SiteSnapshot {
        when (snap.temperatureUnitSource) {
            TemperatureUnitSource.CONTROLLER -> {
                if (snap.temperatureUnit != TemperatureUnit.UNKNOWN) {
                    confirmedTemperatureUnit.set(snap.temperatureUnit)
                    activeControllerKey.get()?.let { key ->
                        ControllerTempUnitStore.save(settings, key, snap.temperatureUnit)
                    }
                }
                return snap
            }
            TemperatureUnitSource.ADAPTER -> {
                // Simulator / profile — authoritative, not persisted.
                return snap
            }
            TemperatureUnitSource.SAVED_OR_SESSION,
            TemperatureUnitSource.UNKNOWN -> {
                // May still need fallback if UNKNOWN
            }
        }

        if (snap.temperatureUnit != TemperatureUnit.UNKNOWN &&
            snap.temperatureUnitSource == TemperatureUnitSource.SAVED_OR_SESSION
        ) {
            return snap
        }

        val fallback = confirmedTemperatureUnit.get()
        if (fallback != null && fallback != TemperatureUnit.UNKNOWN) {
            applyFallbackToAdapter(adapter, fallback)
            // If adapter already has controller unit after apply, re-read
            if (adapter is ScreenLogicAdapter) {
                val reported = adapter.controllerReportedTemperatureUnit()
                if (reported != null) {
                    val corrected = snap.withConfirmedUnit(reported, TemperatureUnitSource.CONTROLLER)
                    activeControllerKey.get()?.let { key ->
                        ControllerTempUnitStore.save(settings, key, reported)
                    }
                    confirmedTemperatureUnit.set(reported)
                    return corrected
                }
            }
            return snap.withConfirmedUnit(fallback, TemperatureUnitSource.SAVED_OR_SESSION)
        }
        return snap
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
        confirmedTemperatureUnit.set(null)
        activeControllerKey.set(null)
        // Preference store retains per-controller unit; do not wipe it on disconnect.
    }

    private fun restoreSavedTemperatureUnit(controllerKey: String?) {
        if (controllerKey == null) return
        val saved = ControllerTempUnitStore.load(settings, controllerKey) ?: return
        confirmedTemperatureUnit.set(saved)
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
