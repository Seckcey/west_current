package com.pentaircontrol.pool.domain

/**
 * SafetyPolicy v0.2 — reject unsafe / unsupported intents before they reach an adapter.
 * Does not silently clamp or convert temperatures. Capabilities come from the active system.
 *
 * Temperature ranges are unit-explicit (Fahrenheit and Celsius). Unknown units reject heat
 * setpoint commands.
 */
class SafetyPolicy {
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

        if (temp.unit == TemperatureUnit.UNKNOWN) {
            return Decision.Reject(
                "Temperature unit is unknown. Confirm °F or °C for this session before " +
                    "changing heat setpoints. WestCurrent will not guess the unit."
            )
        }

        if (bodyId !in context.capabilities.heatCapableBodies) {
            return Decision.Reject("This body does not support heat control on the active system.")
        }

        val body = context.snapshot?.body(bodyId)
        if (body != null && !body.supportsHeat) {
            return Decision.Reject("\"${body.displayName}\" does not support heating.")
        }

        // Mismatched command vs body / system unit
        val bodyUnit = body?.heatSetPoint?.unit ?: body?.currentTemp?.unit
        val systemUnit = context.snapshot?.temperatureUnit
        if (bodyUnit != null && bodyUnit != TemperatureUnit.UNKNOWN && bodyUnit != temp.unit) {
            return Decision.Reject(
                "Command unit (${temp.unit.label()}) does not match body unit " +
                    "(${bodyUnit.label()}). Convert explicitly before sending."
            )
        }
        if (systemUnit != null && systemUnit != TemperatureUnit.UNKNOWN && systemUnit != temp.unit) {
            return Decision.Reject(
                "Command unit (${temp.unit.label()}) does not match system unit " +
                    "(${systemUnit.label()})."
            )
        }
        if (systemUnit == TemperatureUnit.UNKNOWN) {
            return Decision.Reject(
                "System temperature unit is unknown. Confirm °F or °C for this session first."
            )
        }

        val kind = body?.kind
        val limits = limitsFor(kind, temp.unit)
            ?: return Decision.Reject("Unsupported temperature unit for heat safety limits.")

        val label = body?.displayName ?: "Body"
        if (temp.value < limits.min || temp.value > limits.max) {
            return Decision.Reject(
                "$label temperature ${temp.format()} is out of range " +
                    "(${limits.min}–${limits.max}${temp.unit.symbol()}). " +
                    "WestCurrent will not clamp this value — enter a valid temperature."
            )
        }

        if (kind == BodyKind.SPA &&
            temp.value >= limits.elevatedThreshold &&
            !command.elevatedHeatConfirmed
        ) {
            return Decision.RequireConfirmation(
                "Spa setpoint ${temp.format()} is elevated " +
                    "(≥ ${limits.elevatedThreshold}${temp.unit.symbol()}). " +
                    "Confirm only if you intend to heat the spa this high."
            )
        }

        return Decision.Allow
    }

    private fun validateLight(command: DomainCommand, context: Context): Decision {
        val programId = command.lightProgramId
            ?: return Decision.Reject("Light command is missing a program id.")
        val targetId = command.lightTargetId
            ?: return Decision.Reject("Light command is missing a light target id.")

        if (targetId !in context.capabilities.lightTargets) {
            return Decision.Reject("Light target is unknown or not controllable on this system.")
        }
        if (programId !in context.capabilities.lightPrograms) {
            return Decision.Reject(
                "Light program is not available on this system (or lighting is not supported)."
            )
        }

        val target = context.snapshot?.lightTarget(targetId)
        if (target != null && programId !in target.programIds) {
            return Decision.Reject(
                "Program is not available for light target \"${target.displayName}\"."
            )
        }

        val program = context.snapshot?.lightProgram(programId)
        if (program != null && program.targetId != targetId) {
            return Decision.Reject(
                "Program \"${program.displayName}\" does not belong to the selected light target."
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
                a.lightTargetId == b.lightTargetId && a.lightProgramId == b.lightProgramId
        }
    }

    data class TempLimits(val min: Int, val max: Int, val elevatedThreshold: Int)

    companion object {
        // Fahrenheit (legacy EasyTouch-style bounds)
        const val SPA_MIN_F = 40
        const val SPA_MAX_F = 104
        const val POOL_MIN_F = 40
        const val POOL_MAX_F = 104
        const val ELEVATED_SPA_F = 100

        // Celsius equivalents (rounded): 40°F≈4°C, 104°F≈40°C, 100°F≈38°C
        const val SPA_MIN_C = 4
        const val SPA_MAX_C = 40
        const val POOL_MIN_C = 4
        const val POOL_MAX_C = 40
        const val ELEVATED_SPA_C = 38

        fun limitsFor(kind: BodyKind?, unit: TemperatureUnit): TempLimits? {
            return when (unit) {
                TemperatureUnit.FAHRENHEIT -> when (kind) {
                    BodyKind.SPA -> TempLimits(SPA_MIN_F, SPA_MAX_F, ELEVATED_SPA_F)
                    BodyKind.POOL, BodyKind.OTHER, null ->
                        TempLimits(POOL_MIN_F, POOL_MAX_F, ELEVATED_SPA_F)
                }
                TemperatureUnit.CELSIUS -> when (kind) {
                    BodyKind.SPA -> TempLimits(SPA_MIN_C, SPA_MAX_C, ELEVATED_SPA_C)
                    BodyKind.POOL, BodyKind.OTHER, null ->
                        TempLimits(POOL_MIN_C, POOL_MAX_C, ELEVATED_SPA_C)
                }
                TemperatureUnit.UNKNOWN -> null
            }
        }
    }
}

private fun TemperatureUnit.label(): String = when (this) {
    TemperatureUnit.FAHRENHEIT -> "Fahrenheit"
    TemperatureUnit.CELSIUS -> "Celsius"
    TemperatureUnit.UNKNOWN -> "unknown"
}

private fun TemperatureUnit.symbol(): String = when (this) {
    TemperatureUnit.FAHRENHEIT -> "°F"
    TemperatureUnit.CELSIUS -> "°C"
    TemperatureUnit.UNKNOWN -> "°?"
}
