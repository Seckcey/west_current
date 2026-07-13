package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.SiteSnapshot

/**
 * Plain-language presentation of command lifecycle state. Pure Kotlin so the honesty
 * rules are unit-testable — most importantly: SentUnverified is NEVER worded as
 * confirmed or successful equipment state.
 */

data class CommandStatusText(
    /** Short label, e.g. "Command sent". */
    val label: String,
    /** One supporting sentence, or null. */
    val detail: String?
)

fun describeLifecycle(lifecycle: CommandLifecycle): CommandStatusText = when (lifecycle) {
    CommandLifecycle.Pending -> CommandStatusText(
        label = "Working on it…",
        detail = "Command sent — waiting for your equipment to report the change."
    )
    CommandLifecycle.Applied -> CommandStatusText(
        label = "Done",
        detail = "Your equipment confirmed the change."
    )
    CommandLifecycle.SentUnverified -> CommandStatusText(
        label = "Command sent",
        detail = "This equipment doesn't report back for this action, so WestCurrent can't " +
            "verify the result. Check your pool to see the effect."
    )
    CommandLifecycle.Failed -> CommandStatusText(
        label = "Couldn't make the change",
        detail = "The command didn't go through. Your pool is still in its previous state."
    )
    CommandLifecycle.TimedOut -> CommandStatusText(
        label = "Couldn't verify the change",
        detail = "Your equipment didn't report back in time. Check the current status " +
            "before trying again."
    )
}

/**
 * Friendly one-line description of what a command was trying to do,
 * e.g. "Turn on Spa" or "Set Pool heat to 82°F".
 */
fun describeCommandAction(command: DomainCommand, site: SiteSnapshot?): String {
    return when (command.kind) {
        DomainCommandKind.SET_CIRCUIT -> {
            val name = command.circuitId?.let { id -> site?.circuit(id)?.displayName }
                ?: "equipment"
            if (command.circuitOn == true) "Turn on $name" else "Turn off $name"
        }
        DomainCommandKind.SET_HEAT_SETPOINT -> {
            val name = command.bodyId?.let { id -> site?.body(id)?.displayName } ?: "water"
            val temp = command.temperature?.format()
            if (temp != null) "Set $name heat to $temp" else "Change $name heat setting"
        }
        DomainCommandKind.SET_HEAT_MODE -> {
            val name = command.bodyId?.let { id -> site?.body(id)?.displayName } ?: "water"
            val mode = command.heatMode?.label
            if (mode != null) "Set $name heat mode to $mode" else "Change $name heat mode"
        }
        DomainCommandKind.SEND_LIGHT_PROGRAM -> {
            val program = command.lightProgramId?.let { id -> site?.lightProgram(id)?.displayName }
            if (program != null) "Lights: $program" else "Send light command"
        }
    }
}

/** Combined one-line summary for snackbars: "Command sent: Lights: Party". */
fun receiptSummary(receipt: CommandReceipt, site: SiteSnapshot?): String {
    val status = describeLifecycle(receipt.lifecycle)
    return "${status.label} — ${describeCommandAction(receipt.command, site)}"
}

/**
 * Soften rejection reasons that embed raw transport/exception text before they
 * reach the snackbar. Most SafetyPolicy reasons are already plain language and
 * pass through unchanged; the raw text stays available in Diagnostics.
 */
fun friendlyRejection(raw: String): String {
    val lower = raw.lowercase()
    return when {
        "stale or degraded" in lower ->
            "Data may be out of date. Wait for a live connection before controlling equipment."
        lower.startsWith("connection failed") ->
            "WestCurrent can't reach your pool right now. Reconnect before sending commands."
        else -> raw
    }
}

/** Plain-language text for a failed user-initiated reconnect attempt. */
const val RETRY_FAILED_MESSAGE =
    "Couldn't reconnect. Check your Wi-Fi or try again in a moment."
