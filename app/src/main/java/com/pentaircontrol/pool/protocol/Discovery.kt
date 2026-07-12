package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.GatewayInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * Discovers ScreenLogic protocol adapters on the local subnet via UDP broadcast on port 1444.
 */
object Discovery {
    private val ASCII = Charset.forName("US-ASCII")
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

    /**
     * Parse a discovery response. Layout (community protocol):
     * type(int), port(short), gatewayType(byte), gatewaySubtype(byte), name(string...)
     * Implementations vary slightly by firmware; we are best-effort.
     */
    private fun parseResponse(packet: DatagramPacket): GatewayInfo? {
        if (packet.length < 8) return null
        val address = packet.address?.hostAddress ?: return null
        val data = packet.data.copyOf(packet.length)
        return try {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val type = bb.int
            val port = bb.short.toInt() and 0xFFFF
            val gatewayType = bb.get().toInt() and 0xFF
            val gatewaySubtype = bb.get().toInt() and 0xFF
            val nameBytes = ByteArray(maxOf(0, data.size - bb.position()))
            if (nameBytes.isNotEmpty()) {
                bb.get(nameBytes)
            }
            val name = nameBytes.toString(ASCII).trim { it <= ' ' || it == '\u0000' }
                .ifBlank { "Pentair: $address" }

            GatewayInfo(
                name = name,
                address = address,
                port = if (port in 1..65535) port else MessageCodes.DEFAULT_TCP_PORT,
                type = type,
                gatewayType = gatewayType,
                gatewaySubtype = gatewaySubtype
            )
        } catch (_: Exception) {
            GatewayInfo(
                name = "ScreenLogic @ $address",
                address = address,
                port = MessageCodes.DEFAULT_TCP_PORT
            )
        }
    }

    /**
     * Resolve a remote system via Pentair dispatcher. Prefer [RemoteLogin.resolveGateway].
     */
    suspend fun resolveRemote(systemName: String): GatewayInfo =
        RemoteLogin.resolveGateway(systemName)
}
