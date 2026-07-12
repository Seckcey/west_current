package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.TemperatureUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardPresentationTest {

    private fun poolOnlySite() = SiteSnapshot(
        bodies = listOf(BodyState(BodyId("b:pool"), BodyKind.POOL, "Pool")),
        temperatureUnit = TemperatureUnit.FAHRENHEIT
    )

    @Test
    fun poolOnlySystem_showsExactlyReportedBodies_noFakeSpa() {
        val bodies = dashboardBodies(poolOnlySite())
        assertEquals(1, bodies.size)
        assertEquals(BodyKind.POOL, bodies.single().kind)
        assertTrue(bodies.none { it.kind == BodyKind.SPA })
    }

    @Test
    fun unknownTemperatureUnit_requiresConfirmationPrompt() {
        val unknown = poolOnlySite().copy(temperatureUnit = TemperatureUnit.UNKNOWN)
        assertTrue(needsTemperatureUnitConfirmation(unknown))
        assertFalse(needsTemperatureUnitConfirmation(poolOnlySite()))
    }

    @Test
    fun quickControls_emptyWhenCircuitCommandsUnsupported() {
        val circuits = listOf(CircuitState(CircuitId("c:1"), "Pool", isOn = false))
        val site = poolOnlySite().copy(
            circuits = circuits,
            capabilities = SystemCapabilities(
                commandKinds = emptySet(), // circuit toggle NOT supported
                controllableCircuits = circuits.map { it.id }.toSet()
            )
        )
        assertTrue(quickControlCircuits(site).isEmpty())
    }

    @Test
    fun quickControls_excludeNonControllableCircuits() {
        val controllable = CircuitState(CircuitId("c:1"), "Pool", isOn = false)
        val displayOnly = CircuitState(CircuitId("c:2"), "Aux Status", isOn = true, isControllable = false)
        val notInCapabilities = CircuitState(CircuitId("c:3"), "Mystery", isOn = false)
        val site = poolOnlySite().copy(
            circuits = listOf(controllable, displayOnly, notInCapabilities),
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_CIRCUIT),
                controllableCircuits = setOf(controllable.id, displayOnly.id)
            )
        )
        val quick = quickControlCircuits(site)
        assertEquals(listOf(controllable.id), quick.map { it.id })
    }

    @Test
    fun quickControls_prioritizePoolAndSpa_thenRunning() {
        val circuits = listOf(
            CircuitState(CircuitId("c:cleaner"), "Cleaner", isOn = false),
            CircuitState(CircuitId("c:waterfall"), "Waterfall", isOn = true),
            CircuitState(CircuitId("c:spa"), "Spa", isOn = false),
            CircuitState(CircuitId("c:pool"), "Pool Low", isOn = true),
            CircuitState(CircuitId("c:poollight"), "Pool Light", isOn = false)
        )
        val site = poolOnlySite().copy(
            circuits = circuits,
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_CIRCUIT),
                controllableCircuits = circuits.map { it.id }.toSet()
            )
        )
        val quick = quickControlCircuits(site, max = 3)
        assertEquals(3, quick.size)
        assertEquals(CircuitId("c:pool"), quick[0].id) // pool first
        assertEquals(CircuitId("c:spa"), quick[1].id) // spa second
        assertEquals(CircuitId("c:waterfall"), quick[2].id) // then running equipment
    }

    @Test
    fun lightAndHeatSections_hiddenWithoutRealCapabilities() {
        val bare = poolOnlySite()
        assertFalse(hasLightControls(bare))
        assertFalse(hasHeatControls(bare))

        val program = LightProgram(
            LightProgramId("l:1"), "Party", LightActionCategory.SET_PROGRAM, "t", LightTargetId("t:1")
        )
        // Programs reported but capability set empty → still no controls.
        val programsWithoutCapability = bare.copy(lightPrograms = listOf(program))
        assertFalse(hasLightControls(programsWithoutCapability))

        val withCapability = programsWithoutCapability.copy(
            capabilities = SystemCapabilities(lightPrograms = setOf(program.id))
        )
        assertTrue(hasLightControls(withCapability))

        val heatCapable = bare.copy(
            capabilities = SystemCapabilities(heatCapableBodies = setOf(BodyId("b:pool")))
        )
        assertTrue(hasHeatControls(heatCapable))
    }

    @Test
    fun runningNow_listsOnlyReportedOnCircuits() {
        val site = poolOnlySite().copy(
            circuits = listOf(
                CircuitState(CircuitId("c:1"), "Pool", isOn = true),
                CircuitState(CircuitId("c:2"), "Spa", isOn = false)
            )
        )
        assertEquals(listOf(CircuitId("c:1")), runningCircuits(site).map { it.id })
    }

    @Test
    fun heatingActive_onlyWhenAnyBodyReportsIt() {
        assertFalse(heatingActive(poolOnlySite()))
        val heating = poolOnlySite().copy(
            bodies = listOf(
                BodyState(BodyId("b:pool"), BodyKind.POOL, "Pool", heatActive = true)
            )
        )
        assertTrue(heatingActive(heating))
    }
}
