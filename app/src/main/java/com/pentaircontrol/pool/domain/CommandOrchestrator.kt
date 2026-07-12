package com.pentaircontrol.pool.domain

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks desired commands through lifecycle states.
 *
 * Concurrency: a global short lock protects receipt bookkeeping; **target-scoped** mutexes
 * serialize conflicting commands to the same equipment target without blocking unrelated targets
 * for the full confirmation window.
 */
class CommandOrchestrator(
    private val safetyPolicy: SafetyPolicy = SafetyPolicy(),
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val bookkeeping = Mutex()
    private val targetLocks = ConcurrentHashMap<String, Mutex>()
    private val _receipts = MutableStateFlow<List<CommandReceipt>>(emptyList())
    val receipts: StateFlow<List<CommandReceipt>> = _receipts.asStateFlow()

    data class SubmitResult(
        val receipt: CommandReceipt? = null,
        val requiresConfirmation: Boolean = false,
        val confirmationReason: String? = null,
        val rejectedReason: String? = null
    ) {
        val isConfirmationRequired: Boolean get() = requiresConfirmation
        val isRejected: Boolean get() = rejectedReason != null
    }

    suspend fun submit(
        commandInput: DomainCommand,
        connection: ConnectionStatus,
        adapter: PoolSystemAdapter?,
        currentSnapshot: SiteSnapshot?,
        capabilities: SystemCapabilities
    ): SubmitResult {
        val command = commandInput.copy(
            id = commandInput.id.ifBlank { UUID.randomUUID().toString() },
            issuedAtMs = clock()
        )

        val pendingSnapshot = bookkeeping.withLock { _receipts.value }
        val decision = safetyPolicy.validate(
            command,
            SafetyPolicy.Context(
                connection = connection,
                pendingCommands = pendingSnapshot,
                capabilities = capabilities,
                snapshot = currentSnapshot
            )
        )

        when (decision) {
            is SafetyPolicy.Decision.Reject -> {
                // Rejected preflight — no equipment failure receipt
                return SubmitResult(rejectedReason = decision.reason)
            }
            is SafetyPolicy.Decision.RequireConfirmation -> {
                // Confirmation is not a failed equipment command
                return SubmitResult(
                    requiresConfirmation = true,
                    confirmationReason = decision.reason
                )
            }
            SafetyPolicy.Decision.Allow -> Unit
        }

        if (adapter == null) {
            val receipt = CommandReceipt(
                command = command,
                lifecycle = CommandLifecycle.Failed,
                message = "No equipment adapter is active.",
                updatedAtMs = clock()
            )
            upsert(receipt)
            return SubmitResult(receipt = receipt)
        }

        val targetKey = command.targetKey()
        val targetMutex = targetLocks.getOrPut(targetKey) { Mutex() }

        return targetMutex.withLock {
            // Re-check duplicate under target lock
            val stillDup = bookkeeping.withLock {
                _receipts.value.any {
                    it.lifecycle == CommandLifecycle.Pending &&
                        it.command.targetKey() == targetKey &&
                        similarIntent(it.command, command)
                }
            }
            if (stillDup) {
                return@withLock SubmitResult(
                    rejectedReason = "A matching command is already pending for this equipment."
                )
            }

            val pending = CommandReceipt(
                command = command,
                lifecycle = CommandLifecycle.Pending,
                message = "Sending command…",
                updatedAtMs = clock()
            )
            upsert(pending)

            try {
                adapter.sendCommand(command)
            } catch (e: Exception) {
                val failed = pending.copy(
                    lifecycle = CommandLifecycle.Failed,
                    message = e.message ?: "Adapter failed to send command",
                    updatedAtMs = clock()
                )
                upsert(failed)
                return@withLock SubmitResult(receipt = failed)
            }

            upsert(
                pending.copy(
                    message = "Write accepted by adapter; confirming against reported state…",
                    updatedAtMs = clock()
                )
            )

            val confirmed = awaitConfirmation(adapter, command)
            upsert(confirmed)
            SubmitResult(receipt = confirmed)
        }
    }

    private fun similarIntent(a: DomainCommand, b: DomainCommand): Boolean {
        if (a.kind != b.kind) return false
        return when (a.kind) {
            DomainCommandKind.SET_CIRCUIT -> a.circuitId == b.circuitId
            DomainCommandKind.SET_HEAT_SETPOINT,
            DomainCommandKind.SET_HEAT_MODE -> a.bodyId == b.bodyId
            DomainCommandKind.SEND_LIGHT_PROGRAM -> a.lightProgramId == b.lightProgramId
        }
    }

    private suspend fun awaitConfirmation(
        adapter: PoolSystemAdapter,
        command: DomainCommand
    ): CommandReceipt {
        // Lights: no reported program channel on ScreenLogic — honest unverified outcome
        if (command.kind == DomainCommandKind.SEND_LIGHT_PROGRAM) {
            return try {
                adapter.refresh()
                CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.SentUnverified,
                    message = "Command was sent, but this controller does not report the active light program.",
                    evidence = ConfirmationEvidence.NO_CHANNEL,
                    updatedAtMs = clock()
                )
            } catch (e: Exception) {
                CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.Failed,
                    message = e.message ?: "Light command send could not be verified; session unhealthy.",
                    evidence = ConfirmationEvidence.TRANSPORT_ACK,
                    updatedAtMs = clock()
                )
            }
        }

        val deadline = clock() + confirmTimeoutMs
        var lastSnapshot: SiteSnapshot? = null
        while (clock() < deadline) {
            try {
                val snap = adapter.refresh()
                lastSnapshot = snap
                if (isApplied(command, snap)) {
                    return CommandReceipt(
                        command = command,
                        lifecycle = CommandLifecycle.Applied,
                        message = "Equipment reported the requested state.",
                        evidence = ConfirmationEvidence.REPORTED_STATE,
                        updatedAtMs = clock()
                    )
                }
            } catch (_: Exception) {
            }
            delay(pollIntervalMs)
        }

        lastSnapshot?.let {
            if (isApplied(command, it)) {
                return CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.Applied,
                    message = "Equipment reported the requested state.",
                    evidence = ConfirmationEvidence.REPORTED_STATE,
                    updatedAtMs = clock()
                )
            }
        }

        return CommandReceipt(
            command = command,
            lifecycle = CommandLifecycle.TimedOut,
            message = "Timed out waiting for equipment to report the requested state. " +
                "The command may still have been received — check status and try again if needed.",
            evidence = ConfirmationEvidence.REPORTED_STATE,
            updatedAtMs = clock()
        )
    }

    fun isApplied(command: DomainCommand, snapshot: SiteSnapshot): Boolean {
        return when (command.kind) {
            DomainCommandKind.SET_CIRCUIT -> {
                val id = command.circuitId ?: return false
                val on = command.circuitOn ?: return false
                snapshot.circuit(id)?.isOn == on
            }
            DomainCommandKind.SET_HEAT_SETPOINT -> {
                val bodyId = command.bodyId ?: return false
                val temp = command.temperature ?: return false
                snapshot.body(bodyId)?.heatSetPoint == temp
            }
            DomainCommandKind.SET_HEAT_MODE -> {
                val bodyId = command.bodyId ?: return false
                val mode = command.heatMode ?: return false
                snapshot.body(bodyId)?.heatMode == mode
            }
            DomainCommandKind.SEND_LIGHT_PROGRAM -> false
        }
    }

    private suspend fun upsert(receipt: CommandReceipt) = bookkeeping.withLock {
        val others = _receipts.value.filterNot { it.command.id == receipt.command.id }
        _receipts.value = (listOf(receipt) + others).take(40)
    }

    fun clear() {
        _receipts.value = emptyList()
        targetLocks.clear()
    }

    companion object {
        const val DEFAULT_CONFIRM_TIMEOUT_MS = 8_000L
        const val DEFAULT_POLL_INTERVAL_MS = 400L
    }
}
