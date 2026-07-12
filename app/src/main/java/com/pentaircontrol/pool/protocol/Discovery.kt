package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.GatewayInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Discovers ScreenLogic protocol adapters on the local subnet via UDP broadcast on port 1444.
 * Packet parsing is delegated to [ScreenLogicDiscoveryParser] (community-aligned layout).
 */
object Discovery {
    private const val SEARCH_MS = 4000

    suspend fun search(timeoutMs: Int = SEARCH_MS): List<GatewayInfo> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, GatewayInfo>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 500
                reuseAddress = true
            }

            // Discovery probe: first byte = 1 (matches node-screenlogic FindUnits)
            val probe = ByteArray(8).also { it[0] = 1 }
            val broadcast = InetAddress.getByName("255.255.255.255")
            val out = DatagramPacket(probe, probe.size, broadcast, MessageCodes.DISCOVERY_PORT)
            socket.send(out)

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    parseResponse(packet)?.let { gw ->
                        found[gw.address] = gw
                    }
                } catch (_: SocketTimeoutException) {
                    // keep polling until deadline
                }
            }
        } catch (_: Exception) {
            // Discovery can fail on restricted networks; return what we have
        } finally {
            socket?.close()
        }
        found.values.toList()
    }

    internal fun parseResponse(packet: DatagramPacket): GatewayInfo? {
        val address = packet.address?.hostAddress ?: return null
        val unit = ScreenLogicDiscoveryParser.parse(packet.data, packet.length, address)
            ?: return null
        return GatewayInfo(
            name = unit.name,
            address = unit.address,
            port = unit.port,
            type = unit.type,
            gatewayType = unit.gatewayType,
            gatewaySubtype = unit.gatewaySubtype
        )
    }

    /**
     * Resolve a remote system via Pentair dispatcher. Prefer [RemoteLogin.resolveGateway].
     */
    suspend fun resolveRemote(systemName: String): GatewayInfo =
        RemoteLogin.resolveGateway(systemName)
}
