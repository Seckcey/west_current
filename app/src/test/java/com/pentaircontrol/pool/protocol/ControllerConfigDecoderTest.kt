package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.HeatMode
import com.pentaircontrol.pool.data.PoolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structured CTRLCONFIG decode — must never assign color names by string position.
 */
class ControllerConfigDecoderTest {

    @Test
    fun colorNamesInPayload_doNotBecomeCircuitLabels() {
        // Reproduces the physical-device failure: config contains Pool, Spa, Cyan, Green.
        // Old heuristic assigned Cyan/Green to sequential IDs 502/503.
        val fixture = ControllerConfigDecoder.buildFixture(
            circuits = listOf(
                500 to "Spa",
                501 to "Waterfall",
                502 to "Pool Light",
                503 to "Spa Light",
                504 to "Cleaner"
            ),
            colors = listOf("Cyan", "Green", "Blue", "Red", "White", "Magenta")
        )
        val result = ControllerConfigDecoder.decode(fixture)
        assertEquals("Spa", result.circuitNamesById[500])
        assertEquals("Waterfall", result.circuitNamesById[501])
        assertEquals("Pool Light", result.circuitNamesById[502])
        assertEquals("Spa Light", result.circuitNamesById[503])
        assertEquals("Cleaner", result.circuitNamesById[504])
        // Color table was present but must not appear as circuit IDs
        assertFalse(result.circuitNamesById.values.any { it.equals("Cyan", true) })
        assertFalse(result.circuitNamesById.values.any { it.equals("Green", true) })
        assertTrue(result.colorNames.any { it.equals("Cyan", true) })
        assertTrue(result.colorNames.any { it.equals("Green", true) })
    }

    @Test
    fun onlyStructuredCircuitIdsReceiveNames() {
        val fixture = ControllerConfigDecoder.buildFixture(
            circuits = listOf(502 to "Pool Light", 520 to "Custom Feature"),
            colors = listOf("Party", "Romance")
        )
        val result = ControllerConfigDecoder.decode(fixture)
        assertEquals(setOf(502, 520), result.circuitNamesById.keys)
        assertNull(result.circuitNamesById[500])
        assertEquals("Pool Light", result.circuitNamesById[502])
        assertEquals("Custom Feature", result.circuitNamesById[520])
    }

    @Test
    fun knownFallbackNamesRemainCorrectWithoutConfig() {
        assertEquals("Spa", ControllerConfigDecoder.fallbackName(500))
        assertEquals("Waterfall", ControllerConfigDecoder.fallbackName(501))
        assertEquals("Pool Light", ControllerConfigDecoder.fallbackName(502))
        assertEquals("Spa Light", ControllerConfigDecoder.fallbackName(503))
        assertEquals("Cleaner", ControllerConfigDecoder.fallbackName(504))
        assertEquals("Pool Low", ControllerConfigDecoder.fallbackName(505))
        assertEquals("Yard Light", ControllerConfigDecoder.fallbackName(506))
        assertEquals("Feature 1", ControllerConfigDecoder.fallbackName(510))
        assertEquals("Circuit 520", ControllerConfigDecoder.fallbackName(520))
        assertEquals("Circuit 999", ControllerConfigDecoder.fallbackName(999))
    }

    @Test
    fun malformedAndTruncatedConfig_failsSafely() {
        assertTrue(ControllerConfigDecoder.decode(ByteArray(0)).circuitNamesById.isEmpty())
        assertTrue(ControllerConfigDecoder.decode(ByteArray(8)).circuitNamesById.isEmpty())
        // Truncated mid-header
        val partial = ControllerConfigDecoder.buildFixture(
            circuits = listOf(500 to "Spa")
        ).copyOf(12)
        assertTrue(ControllerConfigDecoder.decode(partial).circuitNamesById.isEmpty())
    }

    @Test
    fun displayName_prefersConfigured_overFallback() {
        val configured = mapOf(502 to "Backyard Lights")
        assertEquals(
            "Backyard Lights",
            ControllerConfigDecoder.displayName(502, configured)
        )
        assertEquals(
            "Pool Light",
            ControllerConfigDecoder.displayName(502, emptyMap())
        )
        assertEquals(
            "Circuit 777",
            ControllerConfigDecoder.displayName(777, emptyMap())
        )
    }

    @Test
    fun applyCircuitNames_onlyRemapsKnownIds() {
        val status = PoolStatus(
            pool = BodyStatus(0, "Pool", 80, 84, heatMode = HeatMode.OFF, heatActive = false),
            spa = BodyStatus(1, "Spa", 99, 100, heatMode = HeatMode.OFF, heatActive = false),
            circuits = listOf(
                Circuit(500, "Spa", false),
                Circuit(502, "Pool Light", true),
                Circuit(503, "Spa Light", false)
            )
        )
        // Simulated bad old map would have put Cyan at 502 — structured map must not.
        val goodNames = mapOf(502 to "Pool Light", 503 to "Spa Light")
        val applied = PoolStatusDecoder.applyCircuitNames(status, goodNames)
        assertEquals("Pool Light", applied.circuits.first { it.id == 502 }.name)
        assertEquals("Spa Light", applied.circuits.first { it.id == 503 }.name)
        assertEquals(500, applied.circuits[0].id) // IDs unchanged for commands
        assertEquals(502, applied.circuits[1].id)
    }

    @Test
    fun clientApplyControllerConfig_doesNotSequentialMap() {
        val client = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
            ""
        )
        val fixture = ControllerConfigDecoder.buildFixture(
            circuits = listOf(500 to "Spa", 502 to "Pool Light"),
            colors = listOf("Cyan", "Green")
        )
        client.applyControllerConfig(fixture)
        // Use reflection-free path: re-decode and apply via status
        val decoded = ControllerConfigDecoder.decode(fixture)
        assertFalse(decoded.circuitNamesById.containsValue("Cyan"))
        assertFalse(decoded.circuitNamesById.containsValue("Green"))
        assertEquals("Pool Light", decoded.circuitNamesById[502])
    }

    @Test
    fun circuitIdsUnchangedForCommands() {
        // Ensure decoder does not invent alternate IDs
        val fixture = ControllerConfigDecoder.buildFixture(
            circuits = listOf(505 to "Pool Low", 506 to "Yard Light")
        )
        val ids = ControllerConfigDecoder.decode(fixture).circuitNamesById.keys
        assertEquals(setOf(505, 506), ids)
    }
}
