package com.pentaircontrol.pool.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * Pure discovery response parser aligned with community clients (node-screenlogic FindUnits):
 *
 * Layout (little-endian):
 * - int32 type at offset 0 (must be 2 for ScreenLogic unit)
 * - int16 port at offset 8
 * - uint8 gatewayType at 10
 * - uint8 gatewaySubtype at 11
 * - name bytes from 12 (typically through ~29, null-padded)
 *
 * Bytes 4–7 are reserved / type-adjacent fields and must NOT be read as the port.
 */
object ScreenLogicDiscoveryParser {
    private val ASCII = Charset.forName("US-ASCII")
    const val TYPE_SCREENLOGIC = 2
    const val DEFAULT_PORT = 80

    data class ParsedUnit(
        val type: Int,
        val port: Int,
        val gatewayType: Int,
        val gatewaySubtype: Int,
        val name: String,
        val address: String
    )

    fun parse(packetData: ByteArray, length: Int, address: String): ParsedUnit? {
        if (length < 12 || address.isBlank()) return null
        val data = if (packetData.size == length) packetData else packetData.copyOf(length)
        return try {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val type = bb.getInt(0)
            if (type != TYPE_SCREENLOGIC) return null

            val portRaw = bb.getShort(8).toInt() and 0xFFFF
            val port = if (portRaw in 1..65535) portRaw else DEFAULT_PORT
            val gatewayType = bb.get(10).toInt() and 0xFF
            val gatewaySubtype = bb.get(11).toInt() and 0xFF
            val nameEnd = minOf(data.size, 29)
            val nameBytes = if (nameEnd > 12) data.copyOfRange(12, nameEnd) else ByteArray(0)
            val name = nameBytes.toString(ASCII)
                .trim { it <= ' ' || it == '\u0000' }
                .ifBlank { "ScreenLogic @ $address" }

            ParsedUnit(
                type = type,
                port = port,
                gatewayType = gatewayType,
                gatewaySubtype = gatewaySubtype,
                name = name,
                address = address
            )
        } catch (_: Exception) {
            null
        }
    }
}
