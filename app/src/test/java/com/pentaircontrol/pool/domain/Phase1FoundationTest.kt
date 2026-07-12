package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicDiscoveryParser
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicMapper
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.protocol.ScreenLogicDiscoveryParser as ProtocolDiscoveryParser
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.InMemorySecureSettingsStore
import com.pentaircontrol.pool.settings.SecureSettingsStore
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

/**
 * Phase 1 foundation tests — simulator + domain only (no live pool hardware).
 */
class Phase1FoundationTest {

    // ——— Discovery fixtures ———

    @Test
    fun discoveryParser_readsPortAtOffset8_andRequiresType2() {
        val buf = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 2)
        buf.putInt(4, 0xDEADBEEF.toInt())
        buf.putShort(8, 80.toShort())
        buf.put(10, 1)
        buf.put(11, 0)
        val name = "Pentair: AB-CD-EF"
        val nameBytes = name.toByteArray(Charsets.US_ASCII)
        System.arraycopy(nameBytes, 0, buf.array(), 12, nameBytes.size)

        val unit = ProtocolDiscoveryParser.parse(buf.array(), 40, "192.168.1.50")
        assertNotNull(unit)
        assertEquals(80, unit!!.port)
        assertEquals("192.168.1.50", unit.address)

        val domainGw = ScreenLogicDiscoveryParser.parse(buf.array(), 40, "192.168.1.50")
        assertNotNull(domainGw)
        assertEquals(80, domainGw!!.port)
        assertEquals(ConnectionPath.LOCAL_LAN, domainGw.path)
    }

    @Test
    fun discoveryParser_rejectsNonType2() {
        val buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 1)
        buf.putShort(8, 80.toShort())
        assertNull(ProtocolDiscoveryParser.parse(buf.array(), 20, "10.0.0.1"))
    }

    // ——— Mapper ———

    @Test
    fun screenLogicMapper_mapsStatusToDomain() {
        val legacy = PoolStatus(
            airTemp = 70,
            pool = BodyStatus(0, "Pool", 80, 84, heatMode = LegacyHeatMode.HEATER, heatActive = true),
            spa = BodyStatus(1, "Spa", 99, 100, heatMode = LegacyHeatMode.OFF, heatActive = false),
            circuits = listOf(Circuit(500, "Spa", true), Circuit(502, "Pool Light", false)),
            pH = 7.2f,
            orp = 700,
            saltPpm = 3000,
            version = "v1"
        )
        val snap = ScreenLogicMapper.toDomain(legacy, ConnectionPath.LOCAL_LAN, asOfMs = 123L)
        assertEquals(70, snap.airTemp)
        assertEquals(80, snap.pool.currentTemp)
        assertEquals(HeatMode.HEATER, snap.pool.heatMode)
        assertEquals(2, snap.circuits.size)
        assertEquals(500, snap.circuits[0].id)
        assertEquals(ConnectionPath.LOCAL_LAN, snap.source)
    }

    // ——— SafetyPolicy ———

    @Test
    fun safety_rejectsDisconnected() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand(UUID.randomUUID().toString(), DomainCommandKind.SET_CIRCUIT, circuitId = 500, circuitOn = true)
        val decision = policy.validate(cmd, SafetyPolicy.Context(ConnectionStatus.Disconnected, emptyList()))
        assertTrue(decision is SafetyPolicy.Decision.Reject)
    }

    @Test
    fun safety_rejectsOutOfRangeSpaTemp_withoutClamping() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = 1,
            temperature = 120
        )
        val decision = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.Simulator("x"), emptyList())
        )
        assertTrue(decision is SafetyPolicy.Decision.Reject)
        assertTrue((decision as SafetyPolicy.Decision.Reject).reason.contains("out of range"))
    }

    @Test
    fun safety_requiresConfirmationForElevatedSpa() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = 1,
            temperature = 102,
            elevatedHeatConfirmed = false
        )
        val decision = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.Simulator("x"), emptyList())
        )
        assertTrue(decision is SafetyPolicy.Decision.RequireConfirmation)
    }

    @Test
    fun safety_allowsElevatedSpaWhenConfirmed() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = 1,
            temperature = 102,
            elevatedHeatConfirmed = true
        )
        val decision = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.Simulator("x"), emptyList())
        )
        assertEquals(SafetyPolicy.Decision.Allow, decision)
    }

    @Test
    fun safety_rejectsDuplicatePending() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand("a", DomainCommandKind.SET_CIRCUIT, circuitId = 500, circuitOn = true)
        val pending = CommandReceipt(cmd, CommandLifecycle.Pending)
        val decision = policy.validate(
            cmd.copy(id = "b"),
            SafetyPolicy.Context(ConnectionStatus.Simulator("x"), listOf(pending))
        )
        assertTrue(decision is SafetyPolicy.Decision.Reject)
    }

    // ——— Simulator + orchestrator (real short delays via runBlocking) ———

    @Test
    fun simulator_connectDisconnect_andCircuitApplied() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        sim.connect(ConnectionTarget.Simulator("t"))
        assertTrue(sim.connection.value is ConnectionStatus.Simulator)

        val orch = CommandOrchestrator(confirmTimeoutMs = 2_000, pollIntervalMs = 20)
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_CIRCUIT,
            circuitId = 501,
            circuitOn = true
        )
        val result = orch.submit(cmd, sim.connection.value, sim, sim.snapshot.value)
        assertEquals(CommandLifecycle.Applied, result.receipt.lifecycle)
        assertTrue(sim.snapshot.value!!.circuits.first { it.id == 501 }.isOn)

        sim.disconnect()
        assertEquals(ConnectionStatus.Disconnected, sim.connection.value)
        assertNotNull(sim.snapshot.value)
    }

    @Test
    fun writeSuccessWithoutStateChange_timesOut() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        sim.connect(ConnectionTarget.Simulator())
        sim.armTimeoutNextCommand(hangMs = 0)
        val orch = CommandOrchestrator(confirmTimeoutMs = 300, pollIntervalMs = 40)
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_CIRCUIT,
            circuitId = 504,
            circuitOn = true
        )
        val result = orch.submit(cmd, sim.connection.value, sim, sim.snapshot.value)
        assertEquals(CommandLifecycle.TimedOut, result.receipt.lifecycle)
        assertFalse(sim.snapshot.value!!.circuits.first { it.id == 504 }.isOn)
    }

    @Test
    fun adapterFailure_marksFailed() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        sim.connect(ConnectionTarget.Simulator())
        sim.armFailNextCommand()
        val orch = CommandOrchestrator(confirmTimeoutMs = 500, pollIntervalMs = 20)
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_CIRCUIT,
            circuitId = 504,
            circuitOn = true
        )
        val result = orch.submit(cmd, sim.connection.value, sim, sim.snapshot.value)
        assertEquals(CommandLifecycle.Failed, result.receipt.lifecycle)
    }

    @Test
    fun heatSetpoint_pendingToApplied() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        sim.connect(ConnectionTarget.Simulator())
        val orch = CommandOrchestrator(confirmTimeoutMs = 2_000, pollIntervalMs = 20)
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = 0,
            temperature = 88
        )
        val result = orch.submit(cmd, sim.connection.value, sim, sim.snapshot.value)
        assertEquals(CommandLifecycle.Applied, result.receipt.lifecycle)
        assertEquals(88, sim.snapshot.value!!.pool.heatSetPoint)
    }

    @Test
    fun isApplied_falseUntilReportedMatches() {
        val orch = CommandOrchestrator()
        val snap = SimulatorAdapter.initialSnapshot("x")
        val cmd = DomainCommand("1", DomainCommandKind.SET_CIRCUIT, circuitId = 501, circuitOn = true)
        assertFalse(orch.isApplied(cmd, snap))
        val on = snap.copy(
            circuits = snap.circuits.map { if (it.id == 501) it.copy(isOn = true) else it }
        )
        assertTrue(orch.isApplied(cmd, on))
    }

    @Test
    fun simulator_connectionLoss_preservesLastKnownSnapshot() = runBlocking {
        val sim = SimulatorAdapter()
        sim.connect(ConnectionTarget.Simulator())
        val before = sim.snapshot.value
        assertNotNull(before)
        sim.forceConnectionLoss("drop")
        assertTrue(sim.connection.value is ConnectionStatus.StaleOrDegraded)
        assertEquals(before!!.pool.currentTemp, sim.snapshot.value!!.pool.currentTemp)
    }

    @Test
    fun siteSession_simulatorFlow() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemorySecureSettingsStore(),
            simulatorFactory = { SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5)) },
            pollIntervalMs = 60_000,
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 2_000, pollIntervalMs = 20)
        )
        session.connectSimulator("lab")
        assertTrue(session.connection.value is ConnectionStatus.Simulator)
        assertNotNull(session.site.value)

        val receipt = session.toggleCircuit(501, currentlyOn = false)
        assertEquals(CommandLifecycle.Applied, receipt.lifecycle)
        assertTrue(session.site.value!!.circuits.first { it.id == 501 }.isOn)
        session.disconnect()
    }

    @Test
    fun connectionStatus_labels_coverRequiredStates() {
        assertEquals("Disconnected", ConnectionStatus.Disconnected.displayLabel)
        assertTrue(ConnectionStatus.Connecting.displayLabel.contains("Connect"))
        assertTrue(
            ConnectionStatus.ConnectedLocal("g", "1.1.1.1", 80).displayLabel.contains("Local")
        )
        assertTrue(
            ConnectionStatus.ConnectedRemote("Pentair: X", "2.2.2.2", 90).displayLabel.contains("Remote")
        )
        assertTrue(ConnectionStatus.Simulator("Demo").displayLabel.contains("Simulator"))
        assertTrue(ConnectionStatus.Reconnecting.displayLabel.contains("Reconnect"))
        assertTrue(
            ConnectionStatus.StaleOrDegraded(ConnectionPath.LOCAL_LAN, "x", null)
                .displayLabel.contains("Stale")
        )
        assertTrue(ConnectionStatus.AuthenticationRequired.displayLabel.contains("Auth"))
        assertTrue(ConnectionStatus.ConnectionFailed("nope").displayLabel.contains("failed"))
    }

    @Test
    fun secureSettings_rememberSystemCode() {
        val store = InMemorySecureSettingsStore()
        store.putString(SecureSettingsStore.KEY_LAST_SYSTEM_CODE, "AA-BB-CC")
        assertEquals("AA-BB-CC", store.getString(SecureSettingsStore.KEY_LAST_SYSTEM_CODE))
        store.remove(SecureSettingsStore.KEY_LAST_SYSTEM_CODE)
        assertNull(store.getString(SecureSettingsStore.KEY_LAST_SYSTEM_CODE))
    }

    @Test
    fun domainCommandKinds_areVendorNeutral() {
        assertFalse(DomainCommandKind.SET_CIRCUIT.name.contains("12530"))
        assertEquals(4, DomainCommandKind.entries.size)
    }

    @Test
    fun fakeAdapter_writeOkButNoStateChange_timesOutPending() = runBlocking {
        val fake = object : PoolSystemAdapter {
            override val adapterId = "fake"
            override val displayName = "fake"
            private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Simulator("fake"))
            override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
            private val snap = MutableStateFlow(SimulatorAdapter.initialSnapshot("fake"))
            override val snapshot: StateFlow<SiteSnapshot?> = snap.asStateFlow()
            override val capabilities = emptySet<Capability>()
            override suspend fun connect(target: ConnectionTarget) {}
            override suspend fun disconnect() {}
            override suspend fun refresh(): SiteSnapshot = snap.value!!
            override suspend fun sendCommand(command: DomainCommand) {
                // write succeeds without mutating reported state
            }
        }
        val orch = CommandOrchestrator(confirmTimeoutMs = 250, pollIntervalMs = 40)
        val cmd = DomainCommand(
            UUID.randomUUID().toString(),
            DomainCommandKind.SET_CIRCUIT,
            circuitId = 504,
            circuitOn = true
        )
        val result = orch.submit(cmd, fake.connection.value, fake, fake.snapshot.value)
        assertEquals(CommandLifecycle.TimedOut, result.receipt.lifecycle)
        assertTrue(result.receipt.lifecycle != CommandLifecycle.Applied)
    }
}
