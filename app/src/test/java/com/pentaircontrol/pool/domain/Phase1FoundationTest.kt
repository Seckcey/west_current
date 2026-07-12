package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicHeatMapper
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicIds
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLightPrograms
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicMapper
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.protocol.ScreenLogicDiscoveryParser as ProtocolDiscoveryParser
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.pentaircontrol.pool.data.HeatMode as LegacyHeatMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

class Phase1FoundationTest {

    // ——— Discovery ———

    @Test
    fun discoveryParser_readsPortAtOffset8_andRequiresType2() {
        val buf = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 2)
        buf.putInt(4, 0xDEADBEEF.toInt())
        buf.putShort(8, 80.toShort())
        buf.put(10, 1)
        buf.put(11, 0)
        val name = "Pentair: AB-CD-EF"
        System.arraycopy(name.toByteArray(Charsets.US_ASCII), 0, buf.array(), 12, name.length)
        val unit = ProtocolDiscoveryParser.parse(buf.array(), 40, "192.168.1.50")
        assertNotNull(unit)
        assertEquals(80, unit!!.port)
    }

    @Test
    fun discoveryParser_rejectsNonType2() {
        val buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 1)
        buf.putShort(8, 80.toShort())
        assertNull(ProtocolDiscoveryParser.parse(buf.array(), 20, "10.0.0.1"))
    }

    // ——— Domain neutrality ———

    @Test
    fun domainHeatMode_hasNoProtocolNumericMappingProperties() {
        assertEquals("Heater", HeatMode.HEATER.label)
        assertEquals("Off", HeatMode.OFF.label)
        assertEquals(3, ScreenLogicHeatMapper.toProtocol(HeatMode.HEATER))
        assertEquals(HeatMode.HEATER, ScreenLogicHeatMapper.fromProtocol(3))
        assertEquals(0, ScreenLogicHeatMapper.toProtocol(HeatMode.OFF))
    }

    @Test
    fun lightProtocolValues_onlyInScreenLogicAdapter() {
        val programs = ScreenLogicLightPrograms.domainPrograms()
        assertTrue(programs.isNotEmpty())
        assertTrue(programs.all { it.adapterId == ScreenLogicIds.ADAPTER_ID })
        assertTrue(programs.all { it.targetId == ScreenLogicLightPrograms.ALL_LIGHTS_TARGET_ID })
        val party = programs.find { it.displayName == "Party" }
        assertNotNull(party)
        assertEquals(5, ScreenLogicLightPrograms.protocolCode(party!!.id))
        assertTrue(DomainCommandKind.SEND_LIGHT_PROGRAM.name.contains("LIGHT"))
    }

    @Test
    fun screenLogic_mapsIntsToStableOpaqueIds() {
        val legacy = PoolStatus(
            airTemp = 70,
            pool = BodyStatus(0, "Pool", 80, 84, heatMode = LegacyHeatMode.HEATER, heatActive = true),
            spa = BodyStatus(1, "Spa", 99, 100, heatMode = LegacyHeatMode.OFF, heatActive = false),
            circuits = listOf(Circuit(500, "Spa", true))
        )
        val snap = ScreenLogicMapper.toDomain(legacy, ConnectionPath.LOCAL_LAN)
        assertEquals(BodyId("screenlogic:body:0"), snap.primaryPool()!!.id)
        assertEquals(CircuitId("screenlogic:circuit:500"), snap.circuits[0].id)
        assertTrue(snap.primaryPool()!!.id.value.startsWith("screenlogic:"))
        assertEquals(ScreenLogicLightPrograms.ALL_LIGHTS_TARGET_ID, snap.lightTargets.first().id)
    }

    @Test
    fun poolOnly_and_spaOnly_snapshots_work() {
        val poolOnly = SimulatorAdapter.initialSnapshot(
            SimulatorAdapter.Config(bodyKinds = setOf(BodyKind.POOL), supportLights = false)
        )
        assertEquals(1, poolOnly.bodies.size)
        assertNotNull(poolOnly.primaryPool())
        assertNull(poolOnly.primarySpa())

        val spaOnly = SimulatorAdapter.initialSnapshot(
            SimulatorAdapter.Config(bodyKinds = setOf(BodyKind.SPA))
        )
        assertEquals(1, spaOnly.bodies.size)
        assertNotNull(spaOnly.primarySpa())
        assertNull(spaOnly.primaryPool())
    }

    @Test
    fun fakeNonScreenLogicAdapter_providesDomainTypesOnly() = runBlocking {
        val fake = limitedAdapter(
            kinds = setOf(DomainCommandKind.SET_CIRCUIT),
            circuits = setOf(CircuitId("fake:circuit:filter")),
            bodies = emptySet(),
            lights = emptySet()
        )
        fake.connect(SimulatorConnectionTarget())
        val snap = fake.snapshot.value!!
        assertTrue(snap.bodies.isEmpty() || snap.bodies.none { it.id.value.startsWith("screenlogic:") })
        assertTrue(snap.circuits.all { it.id.value.startsWith("fake:") })
    }

    // ——— Safety / connection states ———

    @Test
    fun safety_staleAndReconnecting_messages_areReachable() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand("1", DomainCommandKind.SET_CIRCUIT, circuitId = CircuitId("x"), circuitOn = true)
        val caps = SystemCapabilities(commandKinds = setOf(DomainCommandKind.SET_CIRCUIT), controllableCircuits = setOf(CircuitId("x")))
        val stale = policy.validate(
            cmd,
            SafetyPolicy.Context(
                ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "timeout", null),
                emptyList(),
                caps,
                null
            )
        )
        assertTrue(stale is SafetyPolicy.Decision.Reject)
        assertTrue((stale as SafetyPolicy.Decision.Reject).reason.contains("stale", ignoreCase = true))

        val reconnecting = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.Reconnecting, emptyList(), caps, null)
        )
        assertTrue((reconnecting as SafetyPolicy.Decision.Reject).reason.contains("Reconnect", ignoreCase = true))

        val auth = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.AuthenticationRequired, emptyList(), caps, null)
        )
        assertTrue((auth as SafetyPolicy.Decision.Reject).reason.contains("Authentication", ignoreCase = true))
    }

    @Test
    fun safety_elevatedSpa_requireConfirmation_notFailedReceipt() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = { sim },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 1_000, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val spaId = session.site.value!!.primarySpa()!!.id
        val before = session.commandReceipts.value.size
        val result = session.setHeatSetPoint(spaId, Temperature.fahrenheit(102), elevatedConfirmed = false)
        assertTrue(result.requiresConfirmation)
        assertNull(result.receipt)
        assertEquals(before, session.commandReceipts.value.size)
        assertFalse(session.commandReceipts.value.any { it.lifecycle == CommandLifecycle.Failed })
        session.disconnect()
    }

    // ——— SiteSession full path capabilities ———

    @Test
    fun siteSession_rejectsHeatWhenAdapterHasNoHeatCapability() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = {
                SimulatorAdapter(
                    SimulatorAdapter.Config(
                        supportHeat = false,
                        supportLights = false,
                        bodyKinds = setOf(BodyKind.POOL)
                    )
                )
            },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 500, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val body = session.site.value!!.bodies.first().id
        val result = session.setHeatSetPoint(body, Temperature.fahrenheit(86))
        assertNotNull(result.rejectedReason)
        assertTrue(
            result.rejectedReason!!.contains("does not support", ignoreCase = true) ||
                result.rejectedReason!!.contains("heat", ignoreCase = true)
        )
        session.disconnect()
    }

    @Test
    fun siteSession_rejectsLightWhenNoLights() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = {
                SimulatorAdapter(SimulatorAdapter.Config(supportLights = false))
            },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 500, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val result = session.sendLightProgram(LightProgramId("simulator:light:party"))
        assertNotNull(result.rejectedReason)
        session.disconnect()
    }

    @Test
    fun siteSession_rejectsUnknownCircuit() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = { SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5)) },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 500, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val result = session.toggleCircuit(CircuitId("unknown:circuit"), currentlyOn = false)
        assertNotNull(result.rejectedReason)
        assertTrue(
            result.rejectedReason!!.contains("not controllable", ignoreCase = true) ||
                result.rejectedReason!!.contains("unknown", ignoreCase = true)
        )
        session.disconnect()
    }

    @Test
    fun siteSession_poolOnly_noFabricatedSpa() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = {
                SimulatorAdapter(
                    SimulatorAdapter.Config(bodyKinds = setOf(BodyKind.POOL), supportLights = false)
                )
            },
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val site = session.site.value!!
        assertNull(site.primarySpa())
        assertNotNull(site.primaryPool())
        assertEquals(1, site.bodies.size)
        session.disconnect()
    }

    @Test
    fun siteSession_lightProgramsComeFromAdapterOnly() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = { SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5)) },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 1_500, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val programs = session.site.value!!.lightPrograms
        assertTrue(programs.isNotEmpty())
        assertTrue(programs.all { it.adapterId == SimulatorAdapter.ADAPTER_ID })
        val bad = session.sendLightProgram(ScreenLogicIds.lightProgram("party"))
        assertNotNull(bad.rejectedReason)
        session.disconnect()
    }

    // ——— Command lifecycle ———

    @Test
    fun circuit_pendingToApplied_usesDomainIds() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        sim.connect(SimulatorConnectionTarget())
        val orch = CommandOrchestrator(confirmTimeoutMs = 2_000, pollIntervalMs = 20)
        val id = SimulatorAdapter.circuitId("waterfall")
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_CIRCUIT,
            circuitId = id,
            circuitOn = true
        )
        val result = orch.submit(
            cmd,
            sim.connection.value,
            sim,
            sim.snapshot.value,
            sim.snapshot.value!!.capabilities
        )
        assertEquals(CommandLifecycle.Applied, result.receipt!!.lifecycle)
        assertTrue(sim.snapshot.value!!.circuit(id)!!.isOn)
    }

    @Test
    fun light_command_isSentUnverified_notApplied() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        sim.connect(SimulatorConnectionTarget())
        val orch = CommandOrchestrator(confirmTimeoutMs = 1_000, pollIntervalMs = 20)
        val programId = SimulatorAdapter.lightId("party")
        val result = orch.submit(
            DomainCommand(
                UUID.randomUUID().toString(),
                DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = programId,
                lightTargetId = SimulatorAdapter.PRIMARY_LIGHT_TARGET
            ),
            sim.connection.value,
            sim,
            sim.snapshot.value,
            sim.snapshot.value!!.capabilities
        )
        assertEquals(CommandLifecycle.SentUnverified, result.receipt!!.lifecycle)
        assertTrue(result.receipt!!.message!!.contains("does not report", ignoreCase = true))
        assertFalse(result.receipt!!.message!!.contains("Equipment reported the requested state."))
    }

    @Test
    fun writeSuccessWithoutStateChange_timesOut() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        sim.connect(SimulatorConnectionTarget())
        sim.armTimeoutNextCommand(0)
        val orch = CommandOrchestrator(confirmTimeoutMs = 300, pollIntervalMs = 40)
        val id = SimulatorAdapter.circuitId("cleaner")
        val result = orch.submit(
            DomainCommand(UUID.randomUUID().toString(), DomainCommandKind.SET_CIRCUIT, circuitId = id, circuitOn = true),
            sim.connection.value,
            sim,
            sim.snapshot.value,
            sim.snapshot.value!!.capabilities
        )
        assertEquals(CommandLifecycle.TimedOut, result.receipt!!.lifecycle)
    }

    @Test
    fun connectionLoss_preservesLastKnown() = runBlocking {
        val sim = SimulatorAdapter()
        sim.connect(SimulatorConnectionTarget())
        val before = sim.snapshot.value
        sim.forceConnectionLoss("drop")
        assertTrue(sim.connection.value is ConnectionStatus.StaleOrDegraded)
        assertEquals(before!!.bodies.first().currentTemp, sim.snapshot.value!!.bodies.first().currentTemp)
    }

    // helpers

    private fun limitedAdapter(
        kinds: Set<DomainCommandKind>,
        circuits: Set<CircuitId>,
        bodies: Set<BodyId>,
        lights: Set<LightProgramId>
    ): PoolSystemAdapter {
        val caps = SystemCapabilities(kinds, circuits, bodies, lights)
        val snap = SiteSnapshot(
            bodies = emptyList(),
            circuits = circuits.map { CircuitState(it, it.value, false) },
            lightPrograms = emptyList(),
            capabilities = caps,
            source = ConnectionPath.SIMULATOR,
            temperatureUnit = TemperatureUnit.FAHRENHEIT
        )
        return object : PoolSystemAdapter {
            override val adapterId = "fake"
            override val displayName = "fake"
            private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
            override val connection = _c.asStateFlow()
            private val _s = MutableStateFlow<SiteSnapshot?>(null)
            override val snapshot = _s.asStateFlow()
            override val capabilities = setOf(Capability.CIRCUIT_TOGGLE)
            override suspend fun connect(target: AdapterConnectionTarget) {
                _c.value = ConnectionStatus.Simulator("fake")
                _s.value = snap
            }
            override suspend fun disconnect() {
                _c.value = ConnectionStatus.Disconnected
            }
            override suspend fun refresh(): SiteSnapshot = _s.value!!
            override suspend fun sendCommand(command: DomainCommand) {}
        }
    }
}
