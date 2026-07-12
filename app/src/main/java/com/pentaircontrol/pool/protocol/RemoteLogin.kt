package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.GatewayInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Resolves a ScreenLogic system over the internet via Pentair's dispatcher.
 *
 * System name format used by ScreenLogic Connect:
 *   `Pentair: XX-XX-XX`
 * where XX-XX-XX is the 6-character alphanumeric code printed on the
 * protocol adapter (lower right, same side as the power LED).
 *
 * Flow:
 * 1. TCP connect to screenlogicserver.pentair.com:500
 * 2. Send GATEWAYDATA_QUERY (18003) with system name (twice)
 * 3. Parse response → public IP + port of the adapter
 * 4. Caller opens a normal ScreenLogic session to that host with remote password
 */
object RemoteLogin {

    // Adapter codes are 6 alphanumeric chars (not only hex), e.g. M8-P6-K4 or A1-B2-C3
    private val CODE_PATTERN = Regex(
        """^(?:Pentair:\s*)?([0-9A-Za-z]{2})-?([0-9A-Za-z]{2})-?([0-9A-Za-z]{2})$"""
    )

    /**
     * Normalize user input into the canonical system name `Pentair: XX-XX-XX`.
     * Accepts: `A1B2C3`, `A1-B2-C3`, `Pentair: A1-B2-C3`, mixed case.
     */
    fun normalizeSystemName(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) throw ScreenLogicException("System code is required")

        val compact = trimmed.replace(" ", "")
        val m = CODE_PATTERN.find(compact)
        if (m != null) {
            val a = m.groupValues[1].uppercase()
            val b = m.groupValues[2].uppercase()
            val c = m.groupValues[3].uppercase()
            return "Pentair: $a-$b-$c"
        }

        if (trimmed.startsWith("Pentair:", ignoreCase = true)) {
            return "Pentair: " + trimmed.substringAfter(':').trim().uppercase()
        }

        throw ScreenLogicException(
            "Invalid system code. Use the 6-character code from the adapter " +
                "label (format XX-XX-XX), e.g. A1-B2-C3."
        )
    }

    suspend fun resolveGateway(systemNameOrCode: String, timeoutMs: Int = 12_000): GatewayInfo =
        withContext(Dispatchers.IO) {
            val systemName = normalizeSystemName(systemNameOrCode)
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = timeoutMs
                socket.connect(
                    InetSocketAddress(
                        MessageCodes.REMOTE_DISPATCHER_HOST,
                        MessageCodes.REMOTE_DISPATCHER_PORT
                    ),
                    timeoutMs
                )
                val out = BufferedOutputStream(socket.getOutputStream())
                val inp = BufferedInputStream(socket.getInputStream())

                val payload =
                    SlMessage.encodeSlString(systemName) + SlMessage.encodeSlString(systemName)
                val packet = SlMessage.encode(0, MessageCodes.GATEWAYDATA_QUERY, payload)
                out.write(packet)
                out.flush()

                val headerBytes = readFully(inp, SlMessage.HEADER_LENGTH)
                val header = SlMessage.decodeHeader(headerBytes)
                val body = if (header.dataLength > 0) {
                    readFully(inp, header.dataLength)
                } else {
                    ByteArray(0)
                }

                if (header.action != MessageCodes.GATEWAYDATA_ANSWER &&
                    header.action != MessageCodes.GATEWAYDATA_QUERY
                ) {
                    throw ScreenLogicException(
                        "Unexpected dispatcher response (${header.action}) for $systemName"
                    )
                }

                parseGatewayResponse(body, systemName)
            } catch (e: ScreenLogicException) {
                throw e
            } catch (e: Exception) {
                throw ScreenLogicException(
                    "Remote lookup failed for $systemName: ${e.message ?: e.javaClass.simpleName}",
                    e
                )
            } finally {
                try {
                    socket.close()
                } catch (_: Exception) {
                }
            }
        }

    private fun parseGatewayResponse(body: ByteArray, systemName: String): GatewayInfo {
        val r = SpMessage.Reader(body)
        val gatewayFound = r.readUInt8() != 0
        val licenseOk = r.readUInt8() != 0
        val ipAddr = r.readSlString()
        val port = r.readUInt16()
        val portOpen = if (r.remaining() > 0) r.readUInt8() != 0 else true
        val relayOn = if (r.remaining() > 0) r.readUInt8() != 0 else false

        if (!gatewayFound) {
            throw ScreenLogicException(
                "System not found: $systemName. Check the code on the protocol adapter " +
                    "and that remote access is enabled."
            )
        }
        if (ipAddr.isBlank()) {
            throw ScreenLogicException(
                "Gateway found but no IP returned for $systemName. " +
                    "The adapter may be offline or not registered with Pentair."
            )
        }
        if (!portOpen && port == 0) {
            throw ScreenLogicException(
                "Gateway port is closed for $systemName. Ensure the adapter has internet access."
            )
        }

        return GatewayInfo(
            name = systemName,
            address = ipAddr,
            port = if (port in 1..65535) port else MessageCodes.DEFAULT_TCP_PORT,
            isRemote = true,
            licenseOk = licenseOk,
            portOpen = portOpen,
            relayOn = relayOn
        )
    }

    private fun readFully(inp: BufferedInputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = inp.read(buf, off, len - off)
            if (n < 0) throw ScreenLogicException("Dispatcher closed the connection")
            off += n
        }
        return buf
    }

    /** Avoid extending final Reader — thin alias wrapper. */
    private object SpMessage {
        class Reader(data: ByteArray) {
            private val inner = SlMessage.Reader(data)
            fun remaining() = inner.remaining()
            fun readUInt8() = inner.readUInt8()
            fun readUInt16() = inner.readUInt16()
            fun readSlString() = inner.readSlString()
        }
    }
}
