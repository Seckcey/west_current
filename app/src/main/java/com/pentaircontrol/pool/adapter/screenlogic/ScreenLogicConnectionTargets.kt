package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway

/**
 * ScreenLogic-owned connection targets. Not part of the shared domain sealed hierarchy.
 * Passwords are held only for the in-process session lifetime — never persisted by the app layer.
 */
data class ScreenLogicLocalTarget(
    val gateway: DiscoveredGateway,
    val password: String = ""
) : AdapterConnectionTarget {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val path: ConnectionPath = ConnectionPath.LOCAL_LAN
    override val displayLabel: String = gateway.displayName
}

data class ScreenLogicRemoteTarget(
    val systemCode: String,
    val password: String = ""
) : AdapterConnectionTarget {
    override val adapterId: String = ScreenLogicIds.ADAPTER_ID
    override val path: ConnectionPath = ConnectionPath.REMOTE_MANUFACTURER
    override val displayLabel: String = "Remote ${systemCode.trim()}"
}
