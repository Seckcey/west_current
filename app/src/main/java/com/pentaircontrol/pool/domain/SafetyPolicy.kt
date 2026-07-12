package com.pentaircontrol.pool.domain

/**
 * SafetyPolicy v0.1 — reject unsafe / unsupported intents before they reach an adapter.
 * Does not silently clamp user values. Capabilities come from the active system, not defaults.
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
        val capabilities: SystemCapabilities,
        val snapshot: SiteSnapshot?
    )

    fun validate(command: DomainCommand, context: Context): Decision {
        // Order matters: specific unavailable states before generic disconnected.
        when (val c = context.connection) {
            is ConnectionStatus.Reconnecting ->
                return Decision.Reject("Reconnecting to equipment. Try again in a moment.")
            is ConnectionStatus.StaleOrDegraded ->
                return Decision.Reject(
                    "Connection is stale or degraded (${c.reason}). " +
                        "Wait for a live connection before controlling equipment."
                )
            is ConnectionStatus.AuthenticationRequired ->
                return Decision.Reject(
                    "Authentication required. Check the remote access password and reconnect."
                )
            is ConnectionStatus.Connecting ->
                return Decision.Reject("Still connecting. Wait until the session is live.")
            is ConnectionStatus.ConnectionFailed ->
                return Decision.Reject(
                    "Connection failed: ${c.message}. Reconnect before sending commands."
                )
            ConnectionStatus.Disconnected ->
                return Decision.Reject(
                    "Cannot send commands while disconnected. " +
                        "Connect locally, remotely, or open the simulator first."
                )
            is ConnectionStatus.ConnectedLocal,
            is ConnectionStatus.ConnectedRemote,
            is ConnectionStatus.Simulator -> Unit
        }

        if (!context.capabilities.supports(command.kind)) {
            return Decision.Reject(
                "This system does not support ${command.kind.name.replace('_', ' ').lowercase()}."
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
            DomainCommandKind.SET_CIRCUIT -> validateCircuit(command, context)
            DomainCommandKind.SET_HEAT_SETPOINT -> validateHeatSetpoint(command, context)
            DomainCommandKind.SET_HEAT_MODE -> validateHeatMode(command, context)
            DomainCommandKind.SEND_LIGHT_PROGRAM -> validateLight(command, context)
        }
    }

    private fun validateCircuit(command: DomainCommand, context: Context): Decision {
        val id = command.circuitId
            ?: return Decision.Reject("Circuit command is missing a circuit id.")
        if (command.circuitOn == null) {
            return Decision.Reject("Circuit command is missing on/off state.")
        }
        if (id !in context.capabilities.controllableCircuits) {
            return Decision.Reject("Circuit is unknown or not controllable on this system.")
        }
        val circuit = context.snapshot?.circuit(id)
        if (circuit != null && !circuit.isControllable) {
            return Decision.Reject("Circuit \"${circuit.displayName}\" is not controllable.")
        }
        return Decision.Allow
    }

    private fun validateHeatMode(command: DomainCommand, context: Context): Decision {
        val bodyId = command.bodyId
            ?: return Decision.Reject("Heat mode command is missing a body.")
        if (command.heatMode == null) {
            return Decision.Reject("Heat mode command is missing a mode.")
        }
        if (bodyId !in context.capabilities.heatCapableBodies) {
            return Decision.Reject("This body does not support heat control on the active system.")
        }
        val body = context.snapshot?.body(bodyId)
        if (body != null && !body.supportsHeat) {
            return Decision.Reject("\"${body.displayName}\" does not support heating.")
        }
        return Decision.Allow
    }

    private fun validateHeatSetpoint(command: DomainCommand, context: Context): Decision {
        val bodyId = command.bodyId
            ?: return Decision.Reject("Heat setpoint is missing a body.")
        val temp = command.temperature
            ?: return Decision.Reject("Heat setpoint is missing a temperature value.")

        if (bodyId !in context.capabilities.heatCapableBodies) {
            return Decision.Reject("This body does not support heat control on the active system.")
        }

        val body = context.snapshot?.body(bodyId)
        if (body != null && !body.supportsHeat) {
            return Decision.Reject("\"${body.displayName}\" does not support heating.")
        }

        val kind = body?.kind
        val (min, max, label) = when (kind) {
            BodyKind.SPA -> Triple(spaMinTemp, spaMaxTemp, body.displayName)
            BodyKind.POOL -> Triple(poolMinTemp, poolMaxTemp, body?.displayName ?: "Pool")
            BodyKind.OTHER, null -> Triple(poolMinTemp, poolMaxTemp, body?.displayName ?: "Body")
        }

        if (temp < min || temp > max) {
            return Decision.Reject(
                "$label temperature $temp° is out of range ($min–$max°). " +
                    "WestCurrent will not clamp this value — enter a valid temperature."
            )
        }

        if (kind == BodyKind.SPA && temp >= elevatedSpaThreshold && !command.elevatedHeatConfirmed) {
            return Decision.RequireConfirmation(
                "Spa setpoint $temp° is elevated (≥ $elevatedSpaThreshold°). " +
                    "Confirm only if you intend to heat the spa this high."
            )
        }

        return Decision.Allow
    }

    private fun validateLight(command: DomainCommand, context: Context): Decision {
        val programId = command.lightProgramId
            ?: return Decision.Reject("Light command is missing a program id.")
        if (programId !in context.capabilities.lightPrograms) {
            return Decision.Reject(
                "Light program is not available on this system (or lighting is not supported)."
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
            DomainCommandKind.SEND_LIGHT_PROGRAM ->
                a.lightProgramId == b.lightProgramId
        }
    }

    companion object {
        const val DEFAULT_SPA_MIN = 40
        const val DEFAULT_SPA_MAX = 104
        const val DEFAULT_POOL_MIN = 40
        const val DEFAULT_POOL_MAX = 104
        const val DEFAULT_ELEVATED_SPA_THRESHOLD = 100
    }
}
