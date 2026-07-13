package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.CircuitVisibility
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

    // ——— Phase 1.5.2: duplicate-safe Home, visibility-aware surfaces ———

    private fun siteWith(vararg circuits: CircuitState) = poolOnlySite().copy(
        circuits = circuits.toList(),
        capabilities = SystemCapabilities(
            commandKinds = setOf(DomainCommandKind.SET_CIRCUIT),
            controllableCircuits = circuits
                .filter { it.visibility != CircuitVisibility.HIDDEN }
                .map { it.id }.toSet()
        )
    )

    @Test
    fun home_showsOnlyOnePrimaryPoolQuickControl() {
        // Frankie's controller: two distinct circuits both filling the Pool role.
        val pool = CircuitState(
            CircuitId("sl:505"), "Pool", isOn = false, role = CircuitRole.POOL
        )
        val poolHigh = CircuitState(
            CircuitId("sl:508"), "Pool High", isOn = false, role = CircuitRole.POOL
        )
        val spa = CircuitState(CircuitId("sl:500"), "Spa", isOn = true, role = CircuitRole.SPA)
        val site = siteWith(pool, poolHigh, spa)

        val quick = quickControlCircuits(site)
        assertEquals(
            "exactly one Pool-role quick control",
            1,
            quick.count { it.role == CircuitRole.POOL }
        )
        // The metadata-confirmed clean name wins the Home slot; the exact original
        // CircuitId is the command target.
        assertEquals(CircuitId("sl:505"), quick.first { it.role == CircuitRole.POOL }.id)
        // The other circuit is not lost — it remains in Equipment.
        assertTrue(equipmentCircuits(site).any { it.id == CircuitId("sl:508") })
        // No duplicated ids — one switch can never fan out to multiple circuits.
        assertEquals(quick.size, quick.map { it.id }.toSet().size)
    }

    @Test
    fun home_nameInferredDuplicates_alsoCollapse_whenMetadataAbsent() {
        val a = CircuitState(CircuitId("sl:600"), "Pool", isOn = false)
        val b = CircuitState(CircuitId("sl:601"), "Pool · Circuit 601", isOn = false)
        val site = siteWith(a, b)
        val quick = quickControlCircuits(site)
        assertEquals(1, quick.size)
        assertEquals(CircuitId("sl:600"), quick[0].id)
        assertEquals(2, equipmentCircuits(site).size)
    }

    @Test
    fun hiddenCircuits_neverAppearAnywhereButDiagnostics() {
        val hidden = CircuitState(
            CircuitId("sl:519"), "AuxEx", isOn = true,
            visibility = CircuitVisibility.HIDDEN
        )
        val spa = CircuitState(CircuitId("sl:500"), "Spa", isOn = true, role = CircuitRole.SPA)
        val site = siteWith(hidden, spa)

        assertTrue(quickControlCircuits(site).none { it.id == hidden.id })
        assertTrue(equipmentCircuits(site).none { it.id == hidden.id })
        assertTrue(runningCircuits(site).none { it.id == hidden.id })
        // Still present on the snapshot itself for the Diagnostics screen.
        assertTrue(site.circuits.any { it.id == hidden.id })
    }

    @Test
    fun equipmentOnlyCircuits_stayOffHome_butRemainInEquipment() {
        val secondPool = CircuitState(
            CircuitId("sl:510"), "Second Pool", isOn = false,
            role = CircuitRole.SECOND_POOL,
            visibility = CircuitVisibility.EQUIPMENT_ONLY
        )
        val pool = CircuitState(
            CircuitId("sl:505"), "Pool", isOn = false, role = CircuitRole.POOL
        )
        val site = siteWith(pool, secondPool)
        assertTrue(quickControlCircuits(site).none { it.id == secondPool.id })
        assertTrue(equipmentCircuits(site).any { it.id == secondPool.id })
    }

    @Test
    fun home_showsOnlyOneSpa_andOneCleaner_quickControl() {
        val spaA = CircuitState(CircuitId("sl:500"), "Spa", isOn = true, role = CircuitRole.SPA)
        val spaB = CircuitState(CircuitId("sl:503"), "Spa Jets", isOn = true, role = CircuitRole.SPA)
        val cleanerA = CircuitState(
            CircuitId("sl:504"), "Cleaner", isOn = false, role = CircuitRole.CLEANER
        )
        val cleanerB = CircuitState(
            CircuitId("sl:507"), "Floor Cleaner", isOn = false, role = CircuitRole.CLEANER
        )
        val site = siteWith(spaA, spaB, cleanerA, cleanerB)
        val quick = quickControlCircuits(site)
        assertEquals(1, quick.count { it.role == CircuitRole.SPA })
        assertEquals(1, quick.count { it.role == CircuitRole.CLEANER })
        // Losers stay in Equipment.
        assertEquals(4, equipmentCircuits(site).size)
    }

    @Test
    fun quickControls_preserveOriginalCircuitIds() {
        val pool = CircuitState(CircuitId("sl:505"), "Pool", isOn = false, role = CircuitRole.POOL)
        val cleaner = CircuitState(
            CircuitId("sl:504"), "Cleaner", isOn = false, role = CircuitRole.CLEANER
        )
        val site = siteWith(pool, cleaner)
        val quick = quickControlCircuits(site)
        assertTrue(quick.all { q -> site.circuits.any { it.id == q.id } })
        assertEquals(quick.map { it.id }.toSet().size, quick.size)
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
