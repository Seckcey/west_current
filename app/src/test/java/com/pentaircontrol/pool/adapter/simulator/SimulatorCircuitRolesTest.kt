package com.pentaircontrol.pool.adapter.simulator

import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitVisibility
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Simulator demo profile carries everyday roles so Home behaves like real hardware. */
class SimulatorCircuitRolesTest {

    @Test
    fun demoProfile_assignsEverydayRoles_andStaysPrimary() = runBlocking {
        val adapter = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        adapter.connect(SimulatorConnectionTarget("Demo"))
        val circuits = adapter.snapshot.value!!.circuits

        assertEquals(CircuitRole.SPA, circuits.first { it.displayName == "Spa" }.role)
        assertEquals(CircuitRole.POOL, circuits.first { it.displayName == "Pool Low" }.role)
        assertEquals(CircuitRole.CLEANER, circuits.first { it.displayName == "Cleaner" }.role)
        assertEquals(CircuitRole.LIGHT, circuits.first { it.displayName == "Pool Light" }.role)
        assertEquals(CircuitRole.LIGHT, circuits.first { it.displayName == "Spa Light" }.role)
        assertEquals(CircuitRole.GENERIC, circuits.first { it.displayName == "Waterfall" }.role)
        assertTrue(circuits.all { it.visibility == CircuitVisibility.PRIMARY })
    }
}
