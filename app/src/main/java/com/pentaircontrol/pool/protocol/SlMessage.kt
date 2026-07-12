package com.pentaircontrol.pool.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * Binary codec for the ScreenLogic packet format:
 *
 * Header (8 bytes, little-endian):
 *   uint16 senderId
 *   uint16 action (message code)
 *   int32  dataLength
 * Payload: variable, 4-byte aligned strings/arrays
 */
object SlMessage {
    private val ASCII = Charset.forName("US-ASCII")
    const val HEADER_LENGTH = 8

    fun slackForAlignment(len: Int): Int = (4 - len % 4) % 4

    fun encode(senderId: Int, action: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_LENGTH + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(senderId.toShort())
        buf.putShort(action.toShort())
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }

    data class Header(val senderId: Int, val action: Int, val dataLength: Int)

    fun decodeHeader(bytes: ByteArray, offset: Int = 0): Header {
        require(bytes.size - offset >= HEADER_LENGTH) { "Need at least 8 header bytes" }
        val buf = ByteBuffer.wrap(bytes, offset, HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        val senderId = buf.short.toInt() and 0xFFFF
        val action = buf.short.toInt() and 0xFFFF
        val dataLength = buf.int
        return Header(senderId, action, dataLength)
    }

    // --- Payload writers ---

    fun packUInt32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    fun packUInt32x3(a: Int, b: Int, c: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(a).putInt(b).putInt(c).array()

    fun packUInt32x2(a: Int, b: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(a).putInt(b).array()

    /** ScreenLogic length-prefixed string with 4-byte padding. */
    fun encodeSlString(str: String): ByteArray {
        val raw = str.toByteArray(ASCII)
        val pad = slackForAlignment(raw.size)
        val buf = ByteBuffer.allocate(4 + raw.size + pad).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(raw.size)
        buf.put(raw)
        if (pad > 0) buf.put(ByteArray(pad))
        return buf.array()
    }

    /**
     * Login payload matching node-screenlogic:
     * schema=348, connectionType=0, clientVersion string, password as SL byte array (16),
     * procID=2.
     *
     * For **local** connections, password bytes are typically zeros.
     * For **remote**, pass the 16-byte result of [PasswordEncoder.encryptPassword].
     */
    fun createLoginPayload(encryptedPassword: ByteArray = ByteArray(16)): ByteArray {
        val pwd = when {
            encryptedPassword.isEmpty() -> ByteArray(16)
            encryptedPassword.size > 16 -> encryptedPassword.copyOf(16)
            encryptedPassword.size < 16 -> {
                val padded = ByteArray(16)
                encryptedPassword.copyInto(padded)
                padded
            }
            else -> encryptedPassword
        }
        val versionBytes = encodeSlString("Android")
        val passBytes = encodeSlArray(pwd)
        val schema = 348
        val connectionType = 0
        val pid = 2
        val size = 4 + 4 + versionBytes.size + passBytes.size + 4
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(schema)
        buf.putInt(connectionType)
        buf.put(versionBytes)
        buf.put(passBytes)
        buf.putInt(pid)
        return buf.array()
    }

    /** Length-prefixed byte array with 4-byte alignment (writeSLArray). */
    fun encodeSlArray(data: ByteArray): ByteArray {
        val pad = slackForAlignment(data.size)
        val buf = ByteBuffer.allocate(4 + data.size + pad).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(data.size)
        buf.put(data)
        if (pad > 0) buf.put(ByteArray(pad))
        return buf.array()
    }

    // --- Payload readers ---

    class Reader(private val data: ByteArray, start: Int = 0) {
        var offset: Int = start
            private set

        fun remaining(): Int = data.size - offset

        fun readUInt8(): Int {
            val v = data[offset].toInt() and 0xFF
            offset += 1
            return v
        }

        fun readInt16(): Int {
            val v = ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            offset += 2
            return v
        }

        fun readUInt16(): Int = readInt16() and 0xFFFF

        fun readInt32(): Int {
            val v = ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
            offset += 4
            return v
        }

        fun readUInt32(): Int = readInt32()

        fun readSlString(): String {
            val len = readInt32()
            require(len >= 0 && offset + len <= data.size) { "Invalid SL string length $len" }
            val str = String(data, offset, len, ASCII)
            offset += len
            offset += slackForAlignment(len)
            return str
        }

        fun skip(n: Int) {
            offset += n
        }
    }
}
