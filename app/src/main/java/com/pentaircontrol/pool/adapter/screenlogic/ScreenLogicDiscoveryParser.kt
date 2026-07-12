package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.protocol.ScreenLogicDiscoveryParser as ProtocolDiscoveryParser

/**
 * Domain-facing wrapper over the pure protocol discovery parser.
 */
object ScreenLogicDiscoveryParser {
    fun parse(packetData: ByteArray, length: Int, address: String): DiscoveredGateway? {
        val unit = ProtocolDiscoveryParser.parse(packetData, length, address) ?: return null
        return DiscoveredGateway(
            id = "${unit.address}:${unit.port}",
            displayName = unit.name,
            address = unit.address,
            port = unit.port,
            path = ConnectionPath.LOCAL_LAN
        )
    }
}
