package com.pentaircontrol.pool.settings

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import java.security.MessageDigest

/**
 * Opaque, stable per-controller identity for non-secret preferences (e.g. temperature unit).
 *
 * - Does **not** store raw system codes, passwords, or full targets.
 * - Keys are SHA-256 digests of adapter-specific material so labels cannot collide
 *   and secrets never appear in SharedPreferences keys or values.
 * - Future Jandy adapters can add their own material without UI changes.
 */
object ControllerIdentity {

    /**
     * Opaque preference key material for [target], or null when persistence does not apply
     * (simulator, unsupported targets).
     */
    fun opaqueKey(target: AdapterConnectionTarget): String? {
        val material = materialFor(target) ?: return null
        return sha256Hex(material).take(32)
    }

    private fun materialFor(target: AdapterConnectionTarget): String? = when (target) {
        is ScreenLogicRemoteTarget -> {
            val code = normalizeSystemCode(target.systemCodeForConnect())
            if (code.isEmpty()) null else "pentair.screenlogic|remote|$code"
        }
        is ScreenLogicLocalTarget -> {
            val host = target.gateway.address.trim().lowercase()
            val port = target.gateway.port
            if (host.isEmpty()) null else "pentair.screenlogic|local|$host:$port"
        }
        is SimulatorConnectionTarget -> null
        else -> {
            // Future adapters: stable adapterId + path + displayLabel is weak;
            // prefer adapter-specific material when available.
            null
        }
    }

    fun normalizeSystemCode(raw: String): String =
        raw.trim().uppercase().replace(" ", "").replace("-", "")

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { b -> "%02x".format(b) }
    }
}
