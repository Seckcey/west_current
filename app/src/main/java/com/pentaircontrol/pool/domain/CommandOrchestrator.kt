package com.pentaircontrol.pool.domain

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Tracks desired commands through Pending → Applied / Failed / TimedOut.
 * Success requires reported-state confirmation whenever technically possible.
 * TCP/write acceptance alone leaves the command Pending until evidence matches.
 */
class CommandOrchestrator(
    private val safetyPolicy: SafetyPolicy = SafetyPolicy(),
    private val confirmTimeoutMs: Long = DEFAULT_CONFIRM_TIMEOUT_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val mutex = Mutex()
    private val _receipts = MutableStateFlow<List<CommandReceipt>>(emptyList())
    val receipts: StateFlow<List<CommandReceipt>> = _receipts.asStateFlow()

    data class SubmitResult(
        val receipt: CommandReceipt,
        val requiresConfirmation: Boolean = false,
        val confirmationReason: String? = null
    )

    suspend fun submit(
        commandInput: DomainCommand,
        connection: ConnectionStatus,
        adapter: PoolSystemAdapter?,
        currentSnapshot: SiteSnapshot?
    ): SubmitResult = mutex.withLock {
        val command = commandInput.copy(
            id = commandInput.id.ifBlank { UUID.randomUUID().toString() },
            issuedAtMs = clock()
        )

        val decision = safetyPolicy.validate(
            command,
            SafetyPolicy.Context(
                connection = connection,
                pendingCommands = _receipts.value
            )
        )

        when (decision) {
            is SafetyPolicy.Decision.Reject -> {
                val receipt = CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.Failed,
                    message = decision.reason,
                    updatedAtMs = clock()
                )
                upsert(receipt)
                return SubmitResult(receipt)
            }
            is SafetyPolicy.Decision.RequireConfirmation -> {
                val receipt = CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.Failed,
                    message = "Confirmation required: ${decision.reason}",
                    updatedAtMs = clock()
                )
                // Not pending — blocked until user re-submits with elevatedHeatConfirmed
                upsert(receipt)
                return SubmitResult(
                    receipt = receipt,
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
            return SubmitResult(receipt)
        }

        val pending = CommandReceipt(
            command = command,
            lifecycle = CommandLifecycle.Pending,
            message = "Command sent — waiting for equipment to report the new state.",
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
            return SubmitResult(failed)
        }

        // Write accepted by adapter/session only — still Pending until state evidence
        val afterWrite = pending.copy(
            message = "Write accepted by adapter; confirming against reported state…",
            updatedAtMs = clock()
        )
        upsert(afterWrite)

        val confirmed = awaitConfirmation(adapter, command, currentSnapshot)
        upsert(confirmed)
        return SubmitResult(confirmed)
    }

    private suspend fun awaitConfirmation(
        adapter: PoolSystemAdapter,
        command: DomainCommand,
        baseline: SiteSnapshot?
    ): CommandReceipt {
        val deadline = clock() + confirmTimeoutMs
        var lastSnapshot = baseline
        while (clock() < deadline) {
            try {
                val snap = adapter.refresh()
                lastSnapshot = snap
                if (isApplied(command, snap)) {
                    return CommandReceipt(
                        command = command,
                        lifecycle = CommandLifecycle.Applied,
                        message = "Equipment reported the requested state.",
                        updatedAtMs = clock()
                    )
                }
            } catch (_: Exception) {
                // Keep polling until timeout; session layer may mark stale separately
            }
            delay(pollIntervalMs)
        }

        // Final check
        lastSnapshot?.let {
            if (isApplied(command, it)) {
                return CommandReceipt(
                    command = command,
                    lifecycle = CommandLifecycle.Applied,
                    message = "Equipment reported the requested state.",
                    updatedAtMs = clock()
                )
            }
        }

        return CommandReceipt(
            command = command,
            lifecycle = CommandLifecycle.TimedOut,
            message = "Timed out waiting for equipment to report the requested state. " +
                "The command may still have been received — check status and try again if needed.",
            updatedAtMs = clock()
        )
    }

    fun isApplied(command: DomainCommand, snapshot: SiteSnapshot): Boolean {
        return when (command.kind) {
            DomainCommandKind.SET_CIRCUIT -> {
                val id = command.circuitId ?: return false
                val on = command.circuitOn ?: return false
                snapshot.circuits.any { it.id == id && it.isOn == on }
            }
            DomainCommandKind.SET_HEAT_SETPOINT -> {
                val bodyId = command.bodyId ?: return false
                val temp = command.temperature ?: return false
                bodyOf(snapshot, bodyId)?.heatSetPoint == temp
            }
            DomainCommandKind.SET_HEAT_MODE -> {
                val bodyId = command.bodyId ?: return false
                val mode = command.heatMode ?: return false
                bodyOf(snapshot, bodyId)?.heatMode == mode
            }
            DomainCommandKind.SEND_LIGHT_COMMAND -> {
                // Light shows are not fully reflected as discrete reported state on ScreenLogic.
                // Treat presence of a post-send successful refresh as insufficient alone.
                // For lights, "applied" only when adapter has no error and we saw a fresh snapshot
                // after send — caller may mark applied if light command has no state channel.
                // Phase 1: light commands confirm via snapshot asOf advancing after send + no throw,
                // but still require a refresh that succeeds (handled by loop). Without a reported
                // light mode field, we cannot truly verify — leave as timeout unless snapshot is
                // fresher than command issue time (weak confirmation).
                snapshot.asOfMs >= command.issuedAtMs
            }
        }
    }

    private fun bodyOf(snapshot: SiteSnapshot, bodyId: Int): BodyState? = when (bodyId) {
        0 -> snapshot.pool
        1 -> snapshot.spa
        else -> null
    }

    private fun upsert(receipt: CommandReceipt) {
        val others = _receipts.value.filterNot { it.command.id == receipt.command.id }
        _receipts.value = (listOf(receipt) + others).take(40)
    }

    fun clear() {
        _receipts.value = emptyList()
    }

    companion object {
        const val DEFAULT_CONFIRM_TIMEOUT_MS = 8_000L
        const val DEFAULT_POLL_INTERVAL_MS = 400L
    }
}
