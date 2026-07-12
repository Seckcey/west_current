package com.pentaircontrol.pool.domain

/**
 * SafetyPolicy v0 — reject unsafe / unsupported intents before they reach an adapter.
 * Does not silently clamp user values.
 */
class SafetyPolicy(
    private val spaMinTemp: Int = DEFAULT_SPA_MIN,
    private val spaMaxTemp: Int = DEFAULT_SPA_MAX,
    private val elevatedSpaThreshold: Int = DEFAULT_ELEVATED_SPA_THRESHOLD,
    private val poolMinTemp: Int = DEFAULT_POOL_MIN,
    private val poolMaxTemp: Int = DEFAULT_POOL_MAX
) {
    sealed class Decision {
        data object Allow : Decision()
        data class RequireConfirmation(val reason: String) : Decision()
        data class Reject(val reason: String) : Decision()
    }

    data class Context(
        val connection: ConnectionStatus,
        val pendingCommands: List<CommandReceipt>,
        val supported: Set<DomainCommandKind> = DEFAULT_SUPPORTED
    )

    fun validate(command: DomainCommand, context: Context): Decision {
        if (!context.connection.isLiveConnected) {
            return Decision.Reject(
                "Cannot send commands while disconnected. Connect locally, remotely, or open the simulator first."
            )
        }
        if (context.connection is ConnectionStatus.StaleOrDegraded) {
            // Stale still allows reads of last-known; writes rejected until live again
            return Decision.Reject(
                "Connection is stale or degraded. Wait for a live connection before controlling equipment."
            )
        }
        if (context.connection is ConnectionStatus.Reconnecting) {
            return Decision.Reject("Reconnecting to equipment. Try again in a moment.")
        }
        if (command.kind !in context.supported) {
            return Decision.Reject(
                "This command is not supported in WestCurrent yet (${command.kind.name})."
            )
        }

        val duplicate = context.pendingCommands.any { receipt ->
            receipt.lifecycle == CommandLifecycle.Pending && isDuplicate(receipt.command, command)
        }
        if (duplicate) {
            return Decision.Reject(
                "A matching command is already pending. Wait for it to finish before sending again."
            )
        }

        return when (command.kind) {
            DomainCommandKind.SET_HEAT_SETPOINT -> validateHeatSetpoint(command)
            DomainCommandKind.SET_CIRCUIT,
            DomainCommandKind.SET_HEAT_MODE,
            DomainCommandKind.SEND_LIGHT_COMMAND -> Decision.Allow
        }
    }

    private fun validateHeatSetpoint(command: DomainCommand): Decision {
        val bodyId = command.bodyId
            ?: return Decision.Reject("Heat setpoint is missing a pool or spa body.")
        val temp = command.temperature
            ?: return Decision.Reject("Heat setpoint is missing a temperature value.")

        val (min, max, label) = when (bodyId) {
            0 -> Triple(poolMinTemp, poolMaxTemp, "Pool")
            1 -> Triple(spaMinTemp, spaMaxTemp, "Spa")
            else -> return Decision.Reject("Unknown body id $bodyId for heat control.")
        }

        if (temp < min || temp > max) {
            return Decision.Reject(
                "$label temperature $temp° is out of range ($min–$max°). " +
                    "WestCurrent will not clamp this value — enter a valid temperature."
            )
        }

        if (bodyId == 1 && temp >= elevatedSpaThreshold && !command.elevatedHeatConfirmed) {
            return Decision.RequireConfirmation(
                "Spa setpoint $temp° is elevated (≥ $elevatedSpaThreshold°). " +
                    "Confirm only if you intend to heat the spa this high."
            )
        }

        return Decision.Allow
    }

    private fun isDuplicate(a: DomainCommand, b: DomainCommand): Boolean {
        if (a.kind != b.kind) return false
        return when (a.kind) {
            DomainCommandKind.SET_CIRCUIT ->
                a.circuitId == b.circuitId && a.circuitOn == b.circuitOn
            DomainCommandKind.SET_HEAT_SETPOINT ->
                a.bodyId == b.bodyId && a.temperature == b.temperature
            DomainCommandKind.SET_HEAT_MODE ->
                a.bodyId == b.bodyId && a.heatMode == b.heatMode
            DomainCommandKind.SEND_LIGHT_COMMAND ->
                a.lightCommand == b.lightCommand
        }
    }

    companion object {
        const val DEFAULT_SPA_MIN = 40
        const val DEFAULT_SPA_MAX = 104
        const val DEFAULT_POOL_MIN = 40
        const val DEFAULT_POOL_MAX = 104
        /** Inclusive threshold requiring explicit elevated-heat confirmation for spa. */
        const val DEFAULT_ELEVATED_SPA_THRESHOLD = 100

        val DEFAULT_SUPPORTED: Set<DomainCommandKind> = setOf(
            DomainCommandKind.SET_CIRCUIT,
            DomainCommandKind.SET_HEAT_SETPOINT,
            DomainCommandKind.SET_HEAT_MODE,
            DomainCommandKind.SEND_LIGHT_COMMAND
        )
    }
}
