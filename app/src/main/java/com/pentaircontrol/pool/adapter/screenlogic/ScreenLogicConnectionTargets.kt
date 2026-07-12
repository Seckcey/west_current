package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway

/**
 * ScreenLogic-owned connection targets. Not part of the shared domain sealed hierarchy.
 *
 * Passwords are held only for the in-process session lifetime — never persisted.
 * [toString] is explicitly redacted so logs and exceptions never leak credentials.
 * These are ordinary classes (not data classes) so Kotlin does not generate a
 * password-including `toString()`.
 */
class ScreenLogicLocalTarget(
    val gateway: DiscoveredGateway,
    val password: String = ""
) : AdapterConnectionTarget {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val path: ConnectionPath = ConnectionPath.LOCAL_LAN
    override val displayLabel: String = gateway.displayName

    override fun toString(): String =
        "ScreenLogicLocalTarget(label=${gateway.displayName}, " +
            "address=${gateway.address}:${gateway.port}, password=***)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScreenLogicLocalTarget) return false
        return gateway == other.gateway && password == other.password
    }

    override fun hashCode(): Int = 31 * gateway.hashCode() + password.hashCode()
}

class ScreenLogicRemoteTarget(
    val systemCode: String,
    val password: String = ""
) : AdapterConnectionTarget {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val path: ConnectionPath = ConnectionPath.REMOTE_MANUFACTURER
    override val displayLabel: String = "Remote ${maskSystemCode(systemCode)}"

    /** Full system code for protocol use only — not for logs. */
    fun systemCodeForConnect(): String = systemCode.trim()

    override fun toString(): String =
        "ScreenLogicRemoteTarget(systemCode=${maskSystemCode(systemCode)}, password=***)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScreenLogicRemoteTarget) return false
        return systemCode == other.systemCode && password == other.password
    }

    override fun hashCode(): Int = 31 * systemCode.hashCode() + password.hashCode()

    companion object {
        fun maskSystemCode(code: String): String {
            val t = code.trim()
            if (t.length <= 2) return "***"
            return t.take(2) + "***"
        }
    }
}
