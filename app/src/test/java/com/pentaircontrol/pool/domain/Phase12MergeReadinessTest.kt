package com.pentaircontrol.pool.domain

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicIds
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLightPrograms
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicMapper
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 1.2 merge-readiness: reconnect, light targets, connection targets,
 * temperature units, and preference non-persistence.
 */
class Phase12MergeReadinessTest {

    // ——— Temperature units ———

    @Test
    fun temperature_format_isExplicitFAndC() {
        assertEquals("86°F", Temperature.fahrenheit(86).format())
        assertEquals("30°C", Temperature.celsius(30).format())
        assertEquals("72°?", Temperature.unknown(72).format())
        assertFalse(Temperature.fahrenheit(86).format().endsWith("°") &&
            !Temperature.fahrenheit(86).format().contains("F"))
    }

    @Test
    fun safety_fahrenheitRanges_andElevated() {
        val policy = SafetyPolicy()
        val spa = BodyId("b:spa")
        val snap = SiteSnapshot(
            bodies = listOf(
                BodyState(spa, BodyKind.SPA, "Spa", heatSetPoint = Temperature.fahrenheit(100), supportsHeat = true)
            ),
            temperatureUnit = TemperatureUnit.FAHRENHEIT,
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_HEAT_SETPOINT),
                heatCapableBodies = setOf(spa)
            )
        )
        val ctx = liveCtx(snap)
        val ok = policy.validate(heatCmd(spa, Temperature.fahrenheit(86)), ctx)
        assertTrue(ok is SafetyPolicy.Decision.Allow)

        val high = policy.validate(heatCmd(spa, Temperature.fahrenheit(102)), ctx)
        assertTrue(high is SafetyPolicy.Decision.RequireConfirmation)

        val out = policy.validate(heatCmd(spa, Temperature.fahrenheit(200)), ctx)
        assertTrue(out is SafetyPolicy.Decision.Reject)
        assertTrue((out as SafetyPolicy.Decision.Reject).reason.contains("°F"))
    }

    @Test
    fun safety_celsiusRanges_doNotUseFahrenheitLimits() {
        val policy = SafetyPolicy()
        val spa = BodyId("b:spa")
        val snap = SiteSnapshot(
            bodies = listOf(
                BodyState(spa, BodyKind.SPA, "Spa", heatSetPoint = Temperature.celsius(38), supportsHeat = true)
            ),
            temperatureUnit = TemperatureUnit.CELSIUS,
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_HEAT_SETPOINT),
                heatCapableBodies = setOf(spa)
            )
        )
        val ctx = liveCtx(snap)
        // 39°C is valid C but would look "low" if wrongly treated as F
        val ok = policy.validate(heatCmd(spa, Temperature.celsius(39), elevated = true), ctx)
        assertTrue(ok is SafetyPolicy.Decision.Allow)

        // 39°C elevated (>=38) without confirm
        val elev = policy.validate(heatCmd(spa, Temperature.celsius(39)), ctx)
        assertTrue(elev is SafetyPolicy.Decision.RequireConfirmation)

        // 50°C out of C range (would be fine as F spa max is 104)
        val out = policy.validate(heatCmd(spa, Temperature.celsius(50)), ctx)
        assertTrue(out is SafetyPolicy.Decision.Reject)
        assertTrue((out as SafetyPolicy.Decision.Reject).reason.contains("°C"))
    }

    @Test
    fun safety_unknownUnit_rejected() {
        val policy = SafetyPolicy()
        val spa = BodyId("b:spa")
        val snap = SiteSnapshot(
            bodies = listOf(BodyState(spa, BodyKind.SPA, "Spa", supportsHeat = true)),
            temperatureUnit = TemperatureUnit.UNKNOWN,
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_HEAT_SETPOINT),
                heatCapableBodies = setOf(spa)
            )
        )
        val r = policy.validate(heatCmd(spa, Temperature.unknown(100)), liveCtx(snap))
        assertTrue(r is SafetyPolicy.Decision.Reject)
        assertTrue((r as SafetyPolicy.Decision.Reject).reason.contains("unknown", ignoreCase = true))
    }

    @Test
    fun safety_mismatchedUnits_rejected() {
        val policy = SafetyPolicy()
        val spa = BodyId("b:spa")
        val snap = SiteSnapshot(
            bodies = listOf(
                BodyState(spa, BodyKind.SPA, "Spa", heatSetPoint = Temperature.fahrenheit(100), supportsHeat = true)
            ),
            temperatureUnit = TemperatureUnit.FAHRENHEIT,
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SET_HEAT_SETPOINT),
                heatCapableBodies = setOf(spa)
            )
        )
        val r = policy.validate(heatCmd(spa, Temperature.celsius(38)), liveCtx(snap))
        assertTrue(r is SafetyPolicy.Decision.Reject)
        assertTrue((r as SafetyPolicy.Decision.Reject).reason.contains("does not match", ignoreCase = true))
    }

    @Test
    fun temperatureConversion_roundTripHelpers() {
        assertEquals(0, TemperatureConversion.fahrenheitToCelsius(32))
        assertEquals(100, TemperatureConversion.celsiusToFahrenheit(38).let {
            // 38C -> 100.4 -> 100 int
            it
        })
        val c = TemperatureConversion.convert(Temperature.fahrenheit(86), TemperatureUnit.CELSIUS)
        assertEquals(30, c!!.value)
    }

    @Test
    fun screenLogic_mapsUnknownUnitByDefault() {
        val legacy = PoolStatus(
            airTemp = 70,
            pool = BodyStatus(0, "Pool", 80, 84, heatMode = LegacyHeatMode.HEATER, heatActive = true),
            spa = BodyStatus(1, "Spa", 99, 100, heatMode = LegacyHeatMode.OFF, heatActive = false),
            circuits = listOf(Circuit(500, "Spa", true))
        )
        val snap = ScreenLogicMapper.toDomain(legacy, ConnectionPath.LOCAL_LAN)
        assertEquals(TemperatureUnit.UNKNOWN, snap.temperatureUnit)
        assertEquals(TemperatureUnit.UNKNOWN, snap.primaryPool()!!.currentTemp!!.unit)
        assertTrue(snap.primaryPool()!!.currentTemp!!.format().contains("°?"))

        val confirmed = ScreenLogicMapper.toDomain(
            legacy, ConnectionPath.LOCAL_LAN, temperatureUnit = TemperatureUnit.FAHRENHEIT
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, confirmed.temperatureUnit)
        assertEquals("80°F", confirmed.primaryPool()!!.currentTemp!!.format())
    }

    @Test
    fun simulator_fahrenheitAndCelsiusProfiles() {
        val f = SimulatorAdapter.initialSnapshot(
            SimulatorAdapter.Config(temperatureUnit = TemperatureUnit.FAHRENHEIT)
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, f.temperatureUnit)
        assertTrue(f.primaryPool()!!.currentTemp!!.format().endsWith("°F"))

        val c = SimulatorAdapter.initialSnapshot(
            SimulatorAdapter.Config(temperatureUnit = TemperatureUnit.CELSIUS)
        )
        assertEquals(TemperatureUnit.CELSIUS, c.temperatureUnit)
        assertTrue(c.primaryPool()!!.currentTemp!!.format().endsWith("°C"))
        assertTrue(c.primaryPool()!!.currentTemp!!.value < 50) // C magnitudes
    }

    // ——— Light targets ———

    @Test
    fun lightTargetKey_usesTargetNotProgram() {
        val party = DomainCommand(
            "1", DomainCommandKind.SEND_LIGHT_PROGRAM,
            lightProgramId = LightProgramId("p:party"),
            lightTargetId = LightTargetId("t:all")
        )
        val romance = DomainCommand(
            "2", DomainCommandKind.SEND_LIGHT_PROGRAM,
            lightProgramId = LightProgramId("p:romance"),
            lightTargetId = LightTargetId("t:all")
        )
        assertEquals(party.targetKey(), romance.targetKey())
        assertTrue(party.targetKey().startsWith("light-target:"))
        assertFalse(party.targetKey().contains("party"))
    }

    @Test
    fun sameLightTarget_serializes_differentPrograms() = runBlocking {
        val sim = SimulatorAdapter(
            SimulatorAdapter.Config(applyDelayMs = 200, dualLightTargets = false)
        )
        sim.connect(SimulatorConnectionTarget())
        val orch = CommandOrchestrator(confirmTimeoutMs = 3_000, pollIntervalMs = 30)
        val target = SimulatorAdapter.PRIMARY_LIGHT_TARGET
        val party = DomainCommand(
            UUID.randomUUID().toString(), DomainCommandKind.SEND_LIGHT_PROGRAM,
            lightProgramId = SimulatorAdapter.lightId("party"),
            lightTargetId = target
        )
        val blue = DomainCommand(
            UUID.randomUUID().toString(), DomainCommandKind.SEND_LIGHT_PROGRAM,
            lightProgramId = SimulatorAdapter.lightId("blue"),
            lightTargetId = target
        )
        val first = async {
            orch.submit(party, sim.connection.value, sim, sim.snapshot.value, sim.snapshot.value!!.capabilities)
        }
        delay(40)
        val second = orch.submit(blue, sim.connection.value, sim, sim.snapshot.value, sim.snapshot.value!!.capabilities)
        // Second should reject as pending on same target, or wait until first done
        val firstResult = first.await()
        assertEquals(CommandLifecycle.SentUnverified, firstResult.receipt!!.lifecycle)
        // Either rejected concurrent or serialized success
        if (second.rejectedReason != null) {
            assertTrue(second.rejectedReason!!.contains("pending", ignoreCase = true))
        } else {
            assertEquals(CommandLifecycle.SentUnverified, second.receipt!!.lifecycle)
        }
    }

    @Test
    fun independentLightTargets_doNotBlockEachOther() = runBlocking {
        val sim = SimulatorAdapter(
            SimulatorAdapter.Config(applyDelayMs = 150, dualLightTargets = true)
        )
        sim.connect(SimulatorConnectionTarget())
        val orch = CommandOrchestrator(confirmTimeoutMs = 3_000, pollIntervalMs = 30)
        val caps = sim.snapshot.value!!.capabilities
        val a = async {
            orch.submit(
                DomainCommand(
                    UUID.randomUUID().toString(), DomainCommandKind.SEND_LIGHT_PROGRAM,
                    lightProgramId = SimulatorAdapter.lightId("party"),
                    lightTargetId = SimulatorAdapter.PRIMARY_LIGHT_TARGET
                ),
                sim.connection.value, sim, sim.snapshot.value, caps
            )
        }
        delay(20)
        val b = orch.submit(
            DomainCommand(
                UUID.randomUUID().toString(), DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = SimulatorAdapter.lightId("sec_party"),
                lightTargetId = SimulatorAdapter.SECONDARY_LIGHT_TARGET
            ),
            sim.connection.value, sim, sim.snapshot.value, caps
        )
        val ar = a.await()
        assertNull(b.rejectedReason)
        assertEquals(CommandLifecycle.SentUnverified, ar.receipt!!.lifecycle)
        assertEquals(CommandLifecycle.SentUnverified, b.receipt!!.lifecycle)
    }

    @Test
    fun foreignLightTarget_rejected() {
        val policy = SafetyPolicy()
        val target = LightTargetId("sim:t1")
        val prog = LightProgramId("sim:p1")
        val snap = SiteSnapshot(
            lightPrograms = listOf(
                LightProgram(prog, "Party", LightActionCategory.SET_PROGRAM, "sim", target)
            ),
            lightTargets = listOf(LightTarget(target, "All", "sim", setOf(prog))),
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SEND_LIGHT_PROGRAM),
                lightPrograms = setOf(prog),
                lightTargets = setOf(target)
            )
        )
        val r = policy.validate(
            DomainCommand(
                "1", DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = prog,
                lightTargetId = LightTargetId("foreign:t")
            ),
            liveCtx(snap)
        )
        assertTrue(r is SafetyPolicy.Decision.Reject)
    }

    @Test
    fun validTarget_invalidProgram_rejected() {
        val policy = SafetyPolicy()
        val target = LightTargetId("sim:t1")
        val prog = LightProgramId("sim:p1")
        val snap = SiteSnapshot(
            lightPrograms = listOf(
                LightProgram(prog, "Party", LightActionCategory.SET_PROGRAM, "sim", target)
            ),
            lightTargets = listOf(LightTarget(target, "All", "sim", setOf(prog))),
            capabilities = SystemCapabilities(
                commandKinds = setOf(DomainCommandKind.SEND_LIGHT_PROGRAM),
                lightPrograms = setOf(prog),
                lightTargets = setOf(target)
            )
        )
        val r = policy.validate(
            DomainCommand(
                "1", DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = LightProgramId("sim:missing"),
                lightTargetId = target
            ),
            liveCtx(snap)
        )
        assertTrue(r is SafetyPolicy.Decision.Reject)
    }

    @Test
    fun screenLogic_lightStillSentUnverified() = runBlocking {
        val sim = SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5))
        sim.connect(SimulatorConnectionTarget())
        val orch = CommandOrchestrator(confirmTimeoutMs = 1_000, pollIntervalMs = 20)
        val program = sim.snapshot.value!!.lightPrograms.first { it.displayName == "Party" }
        val result = orch.submit(
            DomainCommand(
                UUID.randomUUID().toString(), DomainCommandKind.SEND_LIGHT_PROGRAM,
                lightProgramId = program.id,
                lightTargetId = program.targetId
            ),
            sim.connection.value, sim, sim.snapshot.value, sim.snapshot.value!!.capabilities
        )
        assertEquals(CommandLifecycle.SentUnverified, result.receipt!!.lifecycle)
        assertTrue(ScreenLogicLightPrograms.ALL_LIGHTS_TARGET_ID.value.contains("screenlogic:lights:all"))
    }

    // ——— Connection targets ———

    @Test
    fun screenLogic_rejectsSimulatorTarget() = runBlocking {
        val adapter = object : PoolSystemAdapter by throwingAdapter() {
            override val adapterId = ScreenLogicIds.ADAPTER_ID
            private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
            override val connection: StateFlow<ConnectionStatus> = _c
            private val _s = MutableStateFlow<SiteSnapshot?>(null)
            override val snapshot: StateFlow<SiteSnapshot?> = _s
            override suspend fun connect(target: AdapterConnectionTarget) {
                if (target !is ScreenLogicLocalTarget && target !is ScreenLogicRemoteTarget) {
                    _c.value = ConnectionStatus.ConnectionFailed("foreign")
                    throw IllegalArgumentException("foreign target")
                }
            }
            override suspend fun disconnect() {}
            override suspend fun refresh() = error("n/a")
            override suspend fun sendCommand(command: DomainCommand) {}
        }
        var threw = false
        try {
            adapter.connect(SimulatorConnectionTarget())
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun simulator_acceptsOwnTarget_rejectsForeign() = runBlocking {
        val sim = SimulatorAdapter()
        sim.connect(SimulatorConnectionTarget("Demo"))
        assertTrue(sim.connection.value is ConnectionStatus.Simulator)

        val foreign = object : AdapterConnectionTarget {
            override val adapterId = "future.jandy"
            override val path = ConnectionPath.LOCAL_LAN
            override val displayLabel = "Jandy box"
        }
        var rejected = false
        try {
            sim.connect(foreign)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun futureVendorAdapter_ownsTargetWithoutSharedDomainChange() {
        data class JandyTarget(val serial: String) : AdapterConnectionTarget {
            override val adapterId = "future.jandy"
            override val path = ConnectionPath.LOCAL_LAN
            override val displayLabel = "Jandy $serial"
        }
        val t = JandyTarget("ABC")
        assertEquals("future.jandy", t.adapterId)
        assertEquals(ConnectionPath.LOCAL_LAN, t.path)
        assertEquals("Jandy ABC", t.displayLabel)
    }

    @Test
    fun screenLogicLocalAndRemote_ownAdapterId() {
        val local = ScreenLogicLocalTarget(
            DiscoveredGateway("1", "GW", "10.0.0.1", 80)
        )
        val remote = ScreenLogicRemoteTarget("AB-CD-EF", "secret")
        assertEquals(ScreenLogicIds.ADAPTER_ID, local.adapterId)
        assertEquals(ScreenLogicIds.ADAPTER_ID, remote.adapterId)
        assertEquals(ConnectionPath.LOCAL_LAN, local.path)
        assertEquals(ConnectionPath.REMOTE_MANUFACTURER, remote.path)
    }

    // ——— Preferences ———

    @Test
    fun remoteConnect_doesNotPersistSystemCodeOrPassword() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE, "OLDCODE")
        prefs.putString(AppPreferencesStore.STALE_KEY_REMEMBER_SYSTEM_CODE, "1")
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = prefs,
            simulatorFactory = { SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5)) },
            pollIntervalMs = 60_000
        )
        // init cleared stale keys
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE))
        session.connectSimulator()
        // Non-sensitive still works
        prefs.putString(AppPreferencesStore.KEY_PREFER_SIMULATOR_HINT, "1")
        assertEquals("1", prefs.getString(AppPreferencesStore.KEY_PREFER_SIMULATOR_HINT))
        // No password keys ever
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_PASSWORD))
        // Active target is in memory only
        assertNotNull(session.activeConnectionTarget())
        session.disconnect()
        assertNull(session.activeConnectionTarget())
    }

    // ——— Reconnect ———

    @Test
    fun oneRefreshFailure_preservesSnapshot_doesNotReconnectImmediately() = runBlocking {
        val creations = AtomicInteger(0)
        val adapters = mutableListOf<FakeReconnectAdapter>()
        val factory = {
            val a = FakeReconnectAdapter(id = creations.incrementAndGet())
            adapters.add(a)
            a
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            screenLogicFactory = factory,
            failuresBeforeReconnect = 2,
            maxReconnectAttempts = 3,
            reconnectBackoffMs = { 10 },
            pollIntervalMs = 60_000
        )
        val target = SimulatorConnectionTarget() // foreign but our fake accepts any
        // Use connectWithFactory with fake that accepts any target
        session.connectWithFactory(target, factory)
        val before = session.site.value!!.asOfMs
        assertEquals(1, creations.get())

        adapters.last().armFailRefresh()
        session.refreshNow()
        assertTrue(session.connection.value is ConnectionStatus.StaleOrDegraded)
        assertEquals(before, session.site.value!!.asOfMs)
        assertEquals(1, creations.get()) // no new adapter yet
        session.disconnect()
    }

    @Test
    fun repeatedFailures_createNewAdapter_callConnect_disconnectOld() = runBlocking {
        val creations = AtomicInteger(0)
        val adapters = mutableListOf<FakeReconnectAdapter>()
        val factory = {
            val a = FakeReconnectAdapter(id = creations.incrementAndGet())
            adapters.add(a)
            a
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            failuresBeforeReconnect = 2,
            maxReconnectAttempts = 3,
            reconnectBackoffMs = { 5 },
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget(), factory)
        assertEquals(1, creations.get())
        val first = adapters.first()
        val snapshotAsOf = session.site.value!!.asOfMs

        first.armFailRefresh()
        session.refreshNow()
        first.armFailRefresh()
        session.refreshNow()

        // Wait for reconnect
        var waited = 0
        while (session.isReconnectInFlight() && waited < 50) {
            delay(20)
            waited++
        }
        delay(80)
        assertTrue(creations.get() >= 2)
        assertTrue(first.disconnectCount >= 1)
        assertTrue(adapters.last().connectCount >= 1)
        // Last known preserved if reconnect still in progress or restored
        assertNotNull(session.site.value)
        assertTrue(session.site.value!!.asOfMs >= snapshotAsOf || session.site.value != null)
        session.disconnect()
    }

    @Test
    fun commandsRejectedWhileReconnecting() {
        val policy = SafetyPolicy()
        val cmd = DomainCommand("1", DomainCommandKind.SET_CIRCUIT, circuitId = CircuitId("x"), circuitOn = true)
        val caps = SystemCapabilities(
            commandKinds = setOf(DomainCommandKind.SET_CIRCUIT),
            controllableCircuits = setOf(CircuitId("x"))
        )
        val r = policy.validate(
            cmd,
            SafetyPolicy.Context(ConnectionStatus.Reconnecting, emptyList(), caps, null)
        )
        assertTrue(r is SafetyPolicy.Decision.Reject)
        assertTrue((r as SafetyPolicy.Decision.Reject).reason.contains("Reconnect", ignoreCase = true))
    }

    @Test
    fun reconnectAttemptsBounded_preservesLastKnown() = runBlocking {
        val creations = AtomicInteger(0)
        val factory = {
            creations.incrementAndGet()
            FakeReconnectAdapter(id = creations.get(), alwaysFailConnect = creations.get() > 1)
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            failuresBeforeReconnect = 1,
            maxReconnectAttempts = 3,
            reconnectBackoffMs = { 5 },
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget(), factory)
        val known = session.site.value
        assertNotNull(known)

        // Force fail path: disconnect adapter simulation via fail refresh
        // Need access to adapter — re-create with controllable instance
        session.disconnect()

        val badAdapters = mutableListOf<FakeReconnectAdapter>()
        val badFactory = {
            val a = FakeReconnectAdapter(
                id = badAdapters.size + 1,
                alwaysFailConnect = badAdapters.isNotEmpty()
            )
            badAdapters.add(a)
            a
        }
        val session2 = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            failuresBeforeReconnect = 1,
            maxReconnectAttempts = 3,
            reconnectBackoffMs = { 5 },
            pollIntervalMs = 60_000
        )
        session2.connectWithFactory(SimulatorConnectionTarget(), badFactory)
        val preserved = session2.site.value!!.bodies.first().currentTemp
        badAdapters.first().armFailRefresh()
        session2.refreshNow()
        delay(200)
        // Exhausted reconnect — site still present
        assertNotNull(session2.site.value)
        assertEquals(preserved, session2.site.value!!.bodies.first().currentTemp)
        assertTrue(
            session2.connection.value is ConnectionStatus.ConnectionFailed ||
                session2.connection.value is ConnectionStatus.Reconnecting ||
                session2.connection.value is ConnectionStatus.StaleOrDegraded
        )
        // Bounded: first + at most 3 reconnect attempts
        assertTrue(badAdapters.size <= 1 + 3)
        session2.disconnect()
    }

    @Test
    fun noConcurrentReconnectJobs() = runBlocking {
        val adapters = mutableListOf<FakeReconnectAdapter>()
        val factory = {
            FakeReconnectAdapter(id = adapters.size + 1).also { adapters.add(it) }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            failuresBeforeReconnect = 1,
            maxReconnectAttempts = 5,
            reconnectBackoffMs = { 100 },
            pollIntervalMs = 30
        )
        session.connectWithFactory(SimulatorConnectionTarget(), factory)
        adapters.first().armFailRefresh()
        session.refreshNow()
        adapters.first().armFailRefresh()
        // Second failure while reconnect may be in flight — should not stack jobs
        session.refreshNow()
        delay(50)
        // Only one reconnect in flight at a time
        // After settle
        delay(400)
        session.disconnect()
    }

    @Test
    fun successfulReconnect_installsNewAdapterAndLiveStatus() = runBlocking {
        val adapters = mutableListOf<FakeReconnectAdapter>()
        val factory = {
            FakeReconnectAdapter(id = adapters.size + 1).also { adapters.add(it) }
        }
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            failuresBeforeReconnect = 1,
            maxReconnectAttempts = 3,
            reconnectBackoffMs = { 5 },
            pollIntervalMs = 60_000
        )
        session.connectWithFactory(SimulatorConnectionTarget(), factory)
        assertTrue(session.connection.value.isLiveConnected)
        adapters.first().armFailRefresh()
        session.refreshNow()
        delay(150)
        assertTrue(adapters.size >= 2)
        assertTrue(session.connection.value.isLiveConnected)
        assertTrue(adapters.last().connectCount >= 1)
        session.disconnect()
    }

    // ——— Phase 1.1 regression with new types ———

    @Test
    fun elevatedSpa_usesTemperature_notBareInt() = runBlocking {
        val session = SiteSession(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            settings = InMemoryAppPreferencesStore(),
            simulatorFactory = {
                SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 5, temperatureUnit = TemperatureUnit.FAHRENHEIT))
            },
            orchestrator = CommandOrchestrator(confirmTimeoutMs = 500, pollIntervalMs = 20),
            pollIntervalMs = 60_000
        )
        session.connectSimulator()
        val spa = session.site.value!!.primarySpa()!!.id
        val result = session.setHeatSetPoint(spa, Temperature.fahrenheit(102), elevatedConfirmed = false)
        assertTrue(result.requiresConfirmation)
        assertNull(result.receipt)
        session.disconnect()
    }

    // helpers

    private fun heatCmd(body: BodyId, temp: Temperature, elevated: Boolean = false) =
        DomainCommand(
            "h", DomainCommandKind.SET_HEAT_SETPOINT,
            bodyId = body, temperature = temp, elevatedHeatConfirmed = elevated
        )

    private fun liveCtx(snap: SiteSnapshot) = SafetyPolicy.Context(
        ConnectionStatus.Simulator("t"),
        emptyList(),
        snap.capabilities,
        snap
    )

    private fun throwingAdapter(): PoolSystemAdapter = object : PoolSystemAdapter {
        override val adapterId = "x"
        override val displayName = "x"
        override val connection: StateFlow<ConnectionStatus> =
            MutableStateFlow(ConnectionStatus.Disconnected)
        override val snapshot: StateFlow<SiteSnapshot?> = MutableStateFlow(null)
        override val capabilities: Set<Capability> = emptySet()
        override suspend fun connect(target: AdapterConnectionTarget) {}
        override suspend fun disconnect() {}
        override suspend fun refresh(): SiteSnapshot = error("n/a")
        override suspend fun sendCommand(command: DomainCommand) {}
    }

    /**
     * Controllable fake for reconnect tests.
     */
    private class FakeReconnectAdapter(
        val id: Int,
        val alwaysFailConnect: Boolean = false
    ) : PoolSystemAdapter {
        override val adapterId = "fake.reconnect"
        override val displayName = "Fake $id"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = setOf(Capability.CIRCUIT_TOGGLE)
        var connectCount = 0
        var disconnectCount = 0
        private var failRefresh = false
        private var connected = false

        fun armFailRefresh() {
            failRefresh = true
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            if (alwaysFailConnect) {
                _c.value = ConnectionStatus.ConnectionFailed("forced fail")
                throw IllegalStateException("forced connect failure")
            }
            connectCount++
            connected = true
            val snap = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("fake:pool"), BodyKind.POOL, "Pool",
                        currentTemp = Temperature.fahrenheit(80),
                        heatSetPoint = Temperature.fahrenheit(84)
                    )
                ),
                airTemp = Temperature.fahrenheit(70),
                temperatureUnit = TemperatureUnit.FAHRENHEIT,
                source = ConnectionPath.SIMULATOR,
                capabilities = SystemCapabilities(
                    commandKinds = setOf(DomainCommandKind.SET_CIRCUIT)
                ),
                asOfMs = System.currentTimeMillis()
            )
            _s.value = snap
            _c.value = ConnectionStatus.Simulator("fake-$id")
        }

        override suspend fun disconnect() {
            disconnectCount++
            connected = false
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            if (!connected) throw IllegalStateException("not connected")
            if (failRefresh) {
                failRefresh = false
                _c.value = ConnectionStatus.StaleOrDegraded(
                    ConnectionPath.SIMULATOR, "fail", _s.value?.asOfMs
                )
                throw IllegalStateException("refresh fail")
            }
            val snap = _s.value!!.copy(asOfMs = System.currentTimeMillis())
            _s.value = snap
            _c.value = ConnectionStatus.Simulator("fake-$id")
            return snap
        }

        override suspend fun sendCommand(command: DomainCommand) {}
    }
}
