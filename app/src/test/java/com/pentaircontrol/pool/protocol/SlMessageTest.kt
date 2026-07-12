package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.HeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlMessageTest {
    @Test
    fun encodeDecodeHeader() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val packet = SlMessage.encode(
            senderId = 7,
            action = MessageCodes.POOLSTATUS_QUERY,
            payload = payload
        )
        val header = SlMessage.decodeHeader(packet)
        assertEquals(7, header.senderId)
        assertEquals(MessageCodes.POOLSTATUS_QUERY, header.action)
        assertEquals(4, header.dataLength)
    }

    @Test
    fun slStringRoundTrip() {
        val encoded = SlMessage.encodeSlString("Android")
        val reader = SlMessage.Reader(encoded)
        assertEquals("Android", reader.readSlString())
    }

    @Test
    fun loginPayloadNotEmpty() {
        val login = SlMessage.createLoginPayload()
        assertTrue(login.isNotEmpty())
        assertTrue(login.size > 20)
    }

    @Test
    fun heatModeCodesStable() {
        assertEquals(0, HeatMode.OFF.code)
        assertEquals(3, HeatMode.HEATER.code)
    }

    @Test
    fun messageCodesMatchCommunityProtocol() {
        assertEquals(14, MessageCodes.CHALLENGE_QUERY)
        assertEquals(27, MessageCodes.LOCALLOGIN_QUERY)
        assertEquals(12526, MessageCodes.POOLSTATUS_QUERY)
        assertEquals(12530, MessageCodes.BUTTONPRESS_QUERY)
        assertEquals(1444, MessageCodes.DISCOVERY_PORT)
        assertEquals(18003, MessageCodes.GATEWAYDATA_QUERY)
        assertEquals(18004, MessageCodes.GATEWAYDATA_ANSWER)
    }

    @Test
    fun normalizeSystemCodeFormats() {
        assertEquals("Pentair: A1-B2-C3", RemoteLogin.normalizeSystemName("a1-b2-c3"))
        assertEquals("Pentair: A1-B2-C3", RemoteLogin.normalizeSystemName("A1B2C3"))
        assertEquals("Pentair: A1-B2-C3", RemoteLogin.normalizeSystemName("Pentair: a1-b2-c3"))
        assertEquals("Pentair: M8-P6-K4", RemoteLogin.normalizeSystemName("m8p6k4"))
    }

    @Test
    fun loginPayloadUsesByteArrayPassword() {
        val zeros = ByteArray(16)
        val payload = SlMessage.createLoginPayload(zeros)
        assertTrue(payload.size > 20)
    }

    @Test
    fun normalizeSystemCode08_73_19() {
        assertEquals("Pentair: 08-73-19", RemoteLogin.normalizeSystemName("08-73-19"))
        assertEquals("Pentair: 08-73-19", RemoteLogin.normalizeSystemName("087319"))
    }

    /**
     * Real POOLSTATUS_ANSWER captured from system Pentair: 08-73-19.
     * Ensures body count / bodyType layout is decoded (old decoder threw here).
     */
    @Test
    fun decodeLivePoolStatusFrom08_73_19() {
        val hex =
            "01000000002000000000000042000000020000000000000052000000000000006400000064000000" +
                "0000000001000000620000000000000063000000420000000000000007000000f401000000000000" +
                "00000000f50100000000000000000000f60100000000000000000000f70100000000000000000000" +
                "f90100000000000000000000fe0100000000000000000000ff010000000000000000000000000000" +
                "000000000000000000000000000000000000000000000000"
        val payload = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val status = PoolStatusDecoder.decode(payload)
        assertEquals(66, status.airTemp)
        assertEquals(82, status.pool.currentTemp)
        assertEquals(100, status.pool.heatSetPoint)
        assertEquals(98, status.spa.currentTemp)
        assertEquals(99, status.spa.heatSetPoint)
        assertEquals(7, status.circuits.size)
        assertEquals(500, status.circuits[0].id)
    }
}
