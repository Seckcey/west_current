package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandPresentationTest {

    private val site = SiteSnapshot(
        bodies = listOf(
            BodyState(BodyId("b:spa"), BodyKind.SPA, "Spa")
        ),
        circuits = listOf(
            CircuitState(CircuitId("c:waterfall"), "Waterfall", isOn = false)
        ),
        lightPrograms = listOf(
            LightProgram(
                LightProgramId("l:party"), "Party",
                LightActionCategory.SET_PROGRAM, "test", LightTargetId("t:1")
            )
        )
    )

    @Test
    fun sentUnverified_isNeverWordedAsConfirmed() {
        val text = describeLifecycle(CommandLifecycle.SentUnverified)
        assertEquals("Command sent", text.label)
        val all = (text.label + " " + (text.detail ?: "")).lowercase()
        listOf("confirmed", "applied", "success", "done").forEach { word ->
            assertFalse(
                "SentUnverified must not read as '$word': \"$all\"",
                all.contains(word)
            )
        }
        assertTrue(
            "SentUnverified detail must explain the verification gap",
            (text.detail ?: "").contains("can't verify", ignoreCase = true)
        )
    }

    @Test
    fun applied_saysEquipmentConfirmed() {
        val text = describeLifecycle(CommandLifecycle.Applied)
        assertTrue((text.detail ?: "").contains("confirmed", ignoreCase = true))
    }

    @Test
    fun pending_saysWaiting_andIsNotDone() {
        val text = describeLifecycle(CommandLifecycle.Pending)
        val all = (text.label + " " + (text.detail ?: "")).lowercase()
        assertTrue(all.contains("waiting"))
        assertFalse(all.contains("confirmed the change"))
    }

    @Test
    fun failed_preservesReportedStateInCopy() {
        val text = describeLifecycle(CommandLifecycle.Failed)
        assertTrue(
            "failure copy should reassure previous state is unchanged",
            (text.detail ?: "").contains("previous state", ignoreCase = true)
        )
    }

    @Test
    fun timedOut_isDistinctFromFailedAndConfirmed() {
        val timedOut = describeLifecycle(CommandLifecycle.TimedOut)
        val failed = describeLifecycle(CommandLifecycle.Failed)
        assertFalse(timedOut.label == failed.label)
        assertFalse((timedOut.label + timedOut.detail).lowercase().contains("confirmed the change"))
    }

    @Test
    fun lifecycleTexts_avoidDeveloperJargon() {
        val banned = listOf("adapter", "protocol", "packet", "transport", "null", "lifecycle")
        CommandLifecycle.entries.forEach { lifecycle ->
            val text = describeLifecycle(lifecycle)
            val all = (text.label + " " + (text.detail ?: "")).lowercase()
            banned.forEach { word ->
                assertFalse("'$word' in $lifecycle copy: \"$all\"", all.contains(word))
            }
        }
    }

    @Test
    fun actionDescriptions_useFriendlyNames() {
        val circuitOn = DomainCommand(
            id = "1", kind = DomainCommandKind.SET_CIRCUIT,
            circuitId = CircuitId("c:waterfall"), circuitOn = true
        )
        assertEquals("Turn on Waterfall", describeCommandAction(circuitOn, site))

        val heat = DomainCommand(
            id = "2", kind = DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = BodyId("b:spa"), temperature = Temperature.fahrenheit(100)
        )
        assertEquals("Set Spa heat to 100°F", describeCommandAction(heat, site))

        val light = DomainCommand(
            id = "3", kind = DomainCommandKind.SEND_LIGHT_PROGRAM,
            lightProgramId = LightProgramId("l:party"), lightTargetId = LightTargetId("t:1")
        )
        assertEquals("Lights: Party", describeCommandAction(light, site))
    }

    @Test
    fun rejectionWithRawTransportText_isSoftenedForPrimaryUi() {
        val softened = friendlyRejection(
            "Connection failed: java.net.SocketException: socket reset by peer. " +
                "Reconnect before sending commands."
        )
        assertFalse(softened.lowercase().contains("socket"))
        assertTrue(softened.contains("Reconnect", ignoreCase = true))

        val stale = friendlyRejection(
            "Connection is stale or degraded (refresh failed x3). " +
                "Wait for a live connection before controlling equipment."
        )
        assertFalse(stale.contains("refresh failed"))
        assertTrue(stale.contains("out of date", ignoreCase = true))
    }

    @Test
    fun plainRejections_passThroughUnchanged() {
        val plain = "A matching command is already pending. Wait for it to finish before sending again."
        assertEquals(plain, friendlyRejection(plain))
    }

    @Test
    fun receiptSummary_forUnverifiedLight_isHonest() {
        val receipt = CommandReceipt(
            command = DomainCommand(
                id = "4", kind = DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = LightProgramId("l:party"), lightTargetId = LightTargetId("t:1")
            ),
            lifecycle = CommandLifecycle.SentUnverified
        )
        val summary = receiptSummary(receipt, site)
        assertTrue(summary.startsWith("Command sent"))
        assertFalse(summary.lowercase().contains("confirmed"))
    }
}
