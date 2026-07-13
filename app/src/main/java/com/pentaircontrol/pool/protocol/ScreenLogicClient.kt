package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.GatewayInfo
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.domain.TemperatureUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * TCP client for a Pentair ScreenLogic protocol adapter (local or remote).
 *
 * Connection flow:
 * 1. TCP connect to adapter IP:port (from LAN discovery or remote dispatcher)
 * 2. Send CONNECTSERVERHOST\r\n\r\n
 * 3. CHALLENGE_QUERY → challenge string
 * 4. LOCALLOGIN_QUERY with password encrypted against challenge
 *    (remote access password from ScreenLogic settings; often blank → zeros)
 * 5. Issue POOLSTATUS / control messages
 */
class ScreenLogicClient(
    private val gateway: GatewayInfo,
    private val password: String = ""
) {
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var output: BufferedOutputStream? = null
    private val writeMutex = Mutex()
    private val senderId = AtomicInteger(0)
    private val circuitNames = mutableMapOf<Int, String>()

    /** Structured CTRLCONFIG circuit records from the last successful decode. */
    private val circuitRecords = mutableMapOf<Int, ControllerConfigDecoder.CircuitConfigRecord>()

    /** Copy of the structured circuit configuration, keyed by protocol circuit ID. */
    fun circuitConfigRecords(): Map<Int, ControllerConfigDecoder.CircuitConfigRecord> =
        circuitRecords.toMap()

    /**
     * Controller-reported temperature scale from a successful CTRLCONFIG decode.
     * Retained for the client lifetime; a later malformed refresh does not clear it.
     * Reset only when this client instance is discarded / disconnected.
     */
    private val learnedConfiguredUnit = AtomicReference<TemperatureUnit?>(null)

    /**
     * Unit from structured controller configuration, if known.
     * `isCelsius == true` → [TemperatureUnit.CELSIUS], false → [TemperatureUnit.FAHRENHEIT].
     * Null when config has not successfully reported a scale.
     */
    val configuredTemperatureUnit: TemperatureUnit?
        get() = learnedConfiguredUnit.get()

    /**
     * Controller-reported identity (unsigned 32-bit) from the last successfully decoded
     * CTRLCONFIG header. Retained for the client lifetime; a later malformed refresh
     * does not clear it. Reset when this client instance disconnects.
     */
    private val learnedControllerId = AtomicReference<Long?>(null)

    /** Controller-reported unsigned identity, or null when not (yet) decoded. */
    val controllerId: Long?
        get() = learnedControllerId.get()

    @Volatile
    var isConnected: Boolean = false
        private set

    val gatewayInfo: GatewayInfo get() = gateway

    suspend fun connect(timeoutMs: Int = 15_000) = withContext(Dispatchers.IO) {
        disconnectInternal()
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.soTimeout = 20_000
            s.connect(InetSocketAddress(gateway.address, gateway.port), timeoutMs)
        } catch (e: Exception) {
            throw ScreenLogicException(
                "Could not reach adapter at ${gateway.address}:${gateway.port}" +
                    if (gateway.isRemote) {
                        " (remote). Check phone internet, or try again if the adapter just woke up."
                    } else {
                        ". Confirm the IP and that you're on the same Wi‑Fi."
                    } + " (${e.message ?: e.javaClass.simpleName})",
                e
            )
        }
        socket = s
        input = BufferedInputStream(s.getInputStream())
        output = BufferedOutputStream(s.getOutputStream())

        // Protocol adapter handshake
        try {
            val connectPing = "CONNECTSERVERHOST\r\n\r\n".toByteArray(Charsets.US_ASCII)
            output!!.write(connectPing)
            output!!.flush()
            delay(250)

            // Challenge string (used to encrypt remote password)
            val challengePayload = request(MessageCodes.CHALLENGE_QUERY)
            val challengeString = try {
                if (challengePayload.isNotEmpty()) {
                    SlMessage.Reader(challengePayload).readSlString()
                } else {
                    ""
                }
            } catch (_: Exception) {
                String(challengePayload).trim { it <= ' ' || it == '\u0000' }
            }

            // Encrypt remote access password with challenge (blank → 16 zero bytes)
            val encrypted = if (password.isBlank() || challengeString.isBlank()) {
                ByteArray(16)
            } else {
                PasswordEncoder.encryptPassword(password, challengeString)
            }

            try {
                request(MessageCodes.LOCALLOGIN_QUERY, SlMessage.createLoginPayload(encrypted))
            } catch (e: ScreenLogicException) {
                if (e.message?.contains("Login rejected", ignoreCase = true) == true ||
                    e.message?.contains("rejected", ignoreCase = true) == true
                ) {
                    throw ScreenLogicException(
                        "Login rejected by gateway. Check the remote access password " +
                            "(set in ScreenLogic General Settings). Leave blank if none is set. " +
                            "Some systems use default 1234.",
                        e
                    )
                }
                throw e
            }

            isConnected = true
        } catch (e: Exception) {
            disconnectInternal()
            if (e is ScreenLogicException) throw e
            throw ScreenLogicException(
                "Handshake failed with ${gateway.address}:${gateway.port}: " +
                    (e.message ?: e.javaClass.simpleName),
                e
            )
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        isConnected = false
        learnedConfiguredUnit.set(null)
        learnedControllerId.set(null)
        circuitNames.clear()
        circuitRecords.clear()
        try {
            input?.close()
        } catch (_: Exception) {
        }
        try {
            output?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        input = null
        output = null
        socket = null
    }

    suspend fun getVersion(): String = withContext(Dispatchers.IO) {
        val payload = request(MessageCodes.VERSION_QUERY)
        if (payload.isEmpty()) return@withContext "Unknown"
        try {
            SlMessage.Reader(payload).readSlString()
        } catch (_: Exception) {
            String(payload).trim { it <= ' ' || it == '\u0000' }
        }
    }

    suspend fun getPoolStatus(): PoolStatus = withContext(Dispatchers.IO) {
        ensureConnected()
        val payload = request(MessageCodes.POOLSTATUS_QUERY, SlMessage.packUInt32(0))
        val status = PoolStatusDecoder.decode(payload)
        PoolStatusDecoder.applyCircuitNames(status, circuitNames)
    }

    /**
     * Best-effort controller config for structured circuit ID→name mapping.
     * Uses [ControllerConfigDecoder] — never sequential string assignment.
     */
    suspend fun refreshControllerConfig() = withContext(Dispatchers.IO) {
        ensureConnected()
        try {
            // node-screenlogic / screenlogicpy send two u32 zeros for controller config
            val payload = request(
                MessageCodes.CTRLCONFIG_QUERY,
                SlMessage.packUInt32x2(0, 0)
            )
            applyControllerConfig(payload)
        } catch (_: Exception) {
            // Non-fatal — status still works with safe ID fallback names
        }
    }

    /**
     * Apply a CTRLCONFIG payload (network or test fixture).
     * Circuit names update when structured records decode successfully.
     * Configured temperature unit is only **written** when [ControllerConfigDecoder.Result.isCelsius]
     * is non-null — a failed/malformed decode never erases a previously learned unit.
     */
    fun applyControllerConfig(payload: ByteArray) {
        val decoded = ControllerConfigDecoder.decode(payload)
        if (decoded.circuitCount > 0 || decoded.circuitNamesById.isNotEmpty()) {
            circuitNames.clear()
            circuitNames.putAll(decoded.circuitNamesById)
            circuitRecords.clear()
            circuitRecords.putAll(decoded.circuitRecords)
        }
        val isC = decoded.isCelsius
        if (isC != null) {
            learnedConfiguredUnit.set(
                if (isC) TemperatureUnit.CELSIUS else TemperatureUnit.FAHRENHEIT
            )
        }
        // Identity and unit are learned independently: a payload with a valid header but
        // an invalid unit byte still yields a usable controller ID.
        decoded.controllerId?.let { learnedControllerId.set(it) }
    }

    suspend fun setCircuitState(circuitId: Int, on: Boolean) = withContext(Dispatchers.IO) {
        ensureConnected()
        val state = if (on) 1 else 0
        val payload = SlMessage.packUInt32x3(0, circuitId, state)
        request(MessageCodes.BUTTONPRESS_QUERY, payload)
    }

    suspend fun setHeatSetPoint(bodyId: Int, temperature: Int) = withContext(Dispatchers.IO) {
        ensureConnected()
        val payload = SlMessage.packUInt32x3(0, bodyId, temperature)
        request(MessageCodes.SETHEATTEMP_QUERY, payload)
    }

    suspend fun setHeatMode(bodyId: Int, modeCode: Int) = withContext(Dispatchers.IO) {
        ensureConnected()
        val payload = SlMessage.packUInt32x3(0, bodyId, modeCode)
        request(MessageCodes.SETHEATMODE_QUERY, payload)
    }

    /**
     * Color light command (0=all off … 21=hold). See HeatMode / LightCommand enums in data package.
     */
    suspend fun sendLightCommand(command: Int) = withContext(Dispatchers.IO) {
        ensureConnected()
        val payload = SlMessage.packUInt32x2(0, command)
        request(MessageCodes.LIGHTCOMMAND_QUERY, payload)
    }

    suspend fun ping() = withContext(Dispatchers.IO) {
        ensureConnected()
        request(MessageCodes.PING_QUERY)
    }

    private fun ensureConnected() {
        check(isConnected && socket?.isConnected == true) { "Not connected to ScreenLogic" }
    }

    private suspend fun request(action: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        return writeMutex.withLock {
            val sid = senderId.incrementAndGet() and 0xFFFF
            val packet = SlMessage.encode(sid, action, payload)
            val out = output ?: throw IllegalStateException("No output stream")
            val inp = input ?: throw IllegalStateException("No input stream")
            out.write(packet)
            out.flush()

            // Read response header + body. Skip unsolicited messages until matching answer or timeout.
            val expectedAnswer = action + 1
            val deadline = System.currentTimeMillis() + 8_000
            while (System.currentTimeMillis() < deadline) {
                val headerBytes = readFully(inp, SlMessage.HEADER_LENGTH)
                val header = SlMessage.decodeHeader(headerBytes)
                val body = if (header.dataLength > 0) {
                    readFully(inp, header.dataLength)
                } else {
                    ByteArray(0)
                }

                when (header.action) {
                    MessageCodes.ERROR_LOGIN_REJECTED ->
                        throw ScreenLogicException("Login rejected — check password")
                    MessageCodes.ERROR_INVALID_REQUEST ->
                        throw ScreenLogicException("Invalid request ($action)")
                    MessageCodes.ERROR_BAD_PARAMETER ->
                        throw ScreenLogicException("Bad parameter ($action)")
                    expectedAnswer, action -> return@withLock body
                    MessageCodes.STATUS_CHANGED,
                    MessageCodes.COLOR_UPDATE,
                    MessageCodes.CHEMISTRY_CHANGED -> {
                        // unsolicited push — ignore for request/response
                        continue
                    }
                    else -> {
                        // Unexpected message; if empty body login-style ack, accept for login
                        if (action == MessageCodes.LOCALLOGIN_QUERY) return@withLock body
                        continue
                    }
                }
            }
            throw ScreenLogicException("Timeout waiting for response to action $action")
        }
    }

    private fun readFully(inp: BufferedInputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = inp.read(buf, off, len - off)
            if (n < 0) throw ScreenLogicException("Connection closed by gateway")
            off += n
        }
        return buf
    }
}

class ScreenLogicException(message: String, cause: Throwable? = null) : Exception(message, cause)
