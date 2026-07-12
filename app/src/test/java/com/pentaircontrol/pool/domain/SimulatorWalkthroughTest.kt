package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Programmatic simulator walkthrough covering Phase 1.3 merge checklist items
 * that do not require live pool hardware.
 *
 * Note: On-device Compose UI rendering requires an emulator/device; this environment
 * had no AVD or attached device. Session/domain behavior for the simulator path
 * is verified here end-to-end.
 */
class SimulatorWalkthroughTest {

    private val fast = ReconnectPolicy(
        failuresBeforeReconnect = 1,
        maxAttempts = 3,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    @Test
    fun simulatorWalkthrough_fAndC_circuits_heat_lights_reconnect_retry_close() = runBlocking {
        // Fahrenheit profile
        val fSim = SimulatorAdapter(
            SimulatorAdapter.Config(applyDelayMs = 5, temperatureUnit = TemperatureUnit.FAHRENHEIT)
        )
        val sessionF = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = { fSim },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 2_000, pollIntervalMs = 20),
            reconnectPolicy = fast,
            pollIntervalMs = 60_000
        )
        sessionF.connectSimulator("Walkthrough F")
        assertTrue(sessionF.connection.value is ConnectionStatus.Simulator)
        val poolF = sessionF.site.value!!.primaryPool()!!
        assertTrue(poolF.currentTemp!!.format().endsWith("°F"))
        assertTrue(sessionF.site.value!!.airTemp!!.format().endsWith("°F"))

        // Circuit pending → applied
        val circuit = sessionF.site.value!!.circuits.first { it.displayName == "Waterfall" }
        val toggle = sessionF.toggleCircuit(circuit.id, circuit.isOn)
        assertEquals(CommandLifecycle.Applied, toggle.receipt!!.lifecycle)

        // Elevated spa confirmation required; cancel path leaves no failure receipt
        val spa = sessionF.site.value!!.primarySpa()!!.id
        val elev = sessionF.setHeatSetPoint(spa, Temperature.fahrenheit(102), elevatedConfirmed = false)
        assertTrue(elev.requiresConfirmation)
        assertNull(elev.receipt)
        sessionF.clearPendingConfirmation()
        val elevOk = sessionF.setHeatSetPoint(spa, Temperature.fahrenheit(102), elevatedConfirmed = true)
        assertEquals(CommandLifecycle.Applied, elevOk.receipt!!.lifecycle)

        // Light SentUnverified
        val party = sessionF.site.value!!.lightPrograms.first { it.displayName == "Party" }
        val light = sessionF.sendLightProgram(party.id, party.targetId)
        assertEquals(CommandLifecycle.SentUnverified, light.receipt!!.lifecycle)
        assertTrue(light.receipt!!.message!!.contains("does not report", ignoreCase = true))

        // Connection loss preserves last known
        val known = sessionF.site.value!!.bodies.first().currentTemp
        fSim.forceConnectionLoss("walkthrough loss")
        assertTrue(fSim.connection.value is ConnectionStatus.StaleOrDegraded)
        assertEquals(known, fSim.snapshot.value!!.bodies.first().currentTemp)

        sessionF.close()
        assertTrue(sessionF.isClosed())
        assertFalse(sessionF.isPollingActive())

        // Celsius profile
        val sessionC = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = {
                SimulatorAdapter(
                    SimulatorAdapter.Config(applyDelayMs = 5, temperatureUnit = TemperatureUnit.CELSIUS)
                )
            },
            reconnectPolicy = fast,
            pollIntervalMs = 60_000
        )
        sessionC.connectSimulator("Walkthrough C")
        assertTrue(sessionC.site.value!!.primaryPool()!!.currentTemp!!.format().endsWith("°C"))
        sessionC.disconnect()
        assertEquals(ConnectionStatus.Disconnected, sessionC.connection.value)
        sessionC.close()

        // Exhausted reconnect + explicit retry
        val adapters = mutableListOf<CountingSim>()
        var allow = true
        val factory = {
            CountingSim(failConnect = !allow && adapters.isNotEmpty()).also { adapters.add(it) }
        }
        val sessionR = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = InMemoryAppPreferencesStore(),
            reconnectPolicy = fast,
            pollIntervalMs = 60_000
        )
        sessionR.connectWithFactory(SimulatorConnectionTarget("retry"), factory)
        val preserved = sessionR.site.value
        allow = false
        adapters.first().armFailRefresh()
        sessionR.refreshNow()
        var spins = 0
        while (sessionR.isReconnectInFlight() && spins < 100) {
            delay(5)
            spins++
        }
        assertTrue(sessionR.connection.value is ConnectionStatus.ConnectionFailed)
        assertNotNull(sessionR.site.value)
        assertEquals(preserved!!.bodies.first().currentTemp, sessionR.site.value!!.bodies.first().currentTemp)
        assertTrue(sessionR.canRetryConnection.value)

        allow = true
        assertTrue(sessionR.retryConnection())
        assertTrue(sessionR.connection.value.isLiveConnected)
        sessionR.close()
        assertTrue(sessionR.isClosed())
    }

    private class CountingSim(private val failConnect: Boolean = false) : PoolSystemAdapter {
        private val inner = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        private var failRefresh = false
        override val adapterId = SimulatorAdapter.ADAPTER_ID
        override val displayName = "counting"
        override val connection get() = inner.connection
        override val snapshot get() = inner.snapshot
        override val capabilities get() = inner.capabilities

        fun armFailRefresh() {
            failRefresh = true
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            if (failConnect) throw IllegalStateException("fail connect")
            inner.connect(target)
        }

        override suspend fun disconnect() = inner.disconnect()

        override suspend fun refresh(): SiteSnapshot {
            if (failRefresh) {
                failRefresh = false
                throw IllegalStateException("fail refresh")
            }
            return inner.refresh()
        }

        override suspend fun sendCommand(command: DomainCommand) = inner.sendCommand(command)
    }
}
