package com.pentaircontrol.pool.settings

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerTempUnitStoreTest {

    private fun fastPolicy() = ReconnectPolicy(
        failuresBeforeReconnect = 2,
        maxAttempts = 2,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    @Test
    fun remoteController_fahrenheitRestored_acrossNewSession() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val code = "AB-CD-EF"
        val password = "secret-pass-xyz"
        val remote = ScreenLogicRemoteTarget(code, password)
        val key = ControllerIdentity.opaqueKey(remote)!!
        assertFalse(key.contains("AB"))
        assertFalse(key.contains(code))
        assertFalse(key.contains(password))

        val s1 = session(prefs)
        s1.connectWithFactory(remote) { FakeSl() }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(TemperatureUnit.FAHRENHEIT, s1.site.value!!.temperatureUnit)
        s1.disconnect()
        s1.close()

        // New session/ViewModel lifetime — same controller key restores unit
        val s2 = session(prefs)
        s2.connectWithFactory(remote) { FakeSl() }
        assertEquals(TemperatureUnit.FAHRENHEIT, s2.sessionConfirmedTemperatureUnit())
        assertEquals(TemperatureUnit.FAHRENHEIT, s2.site.value!!.temperatureUnit)
        // Preferences never hold raw code or password
        prefs.snapshot().forEach { (k, v) ->
            assertFalse(k.contains(code, ignoreCase = true))
            assertFalse(k.contains("secret", ignoreCase = true))
            assertFalse(v.contains(code, ignoreCase = true))
            assertFalse(v.contains(password))
            assertTrue(v == "F" || v == "C" || k.contains("appearance") || k.contains("prefer"))
        }
        s2.close()
    }

    @Test
    fun remoteController_celsiusRestored() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("11-22-33", "pw")
        val s1 = session(prefs)
        s1.connectWithFactory(remote) { FakeSl() }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s1.close()

        val s2 = session(prefs)
        s2.connectWithFactory(remote) { FakeSl() }
        assertEquals(TemperatureUnit.CELSIUS, s2.site.value!!.temperatureUnit)
        s2.close()
    }

    @Test
    fun localController_preferenceRestores() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val local = ScreenLogicLocalTarget(
            DiscoveredGateway("g", "GW", "192.168.1.50", 80),
            password = "local-secret"
        )
        val s1 = session(prefs)
        s1.connectWithFactory(local) { FakeSl() }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s1.disconnect()
        s1.close()

        val s2 = session(prefs)
        s2.connectWithFactory(local) { FakeSl() }
        assertEquals(TemperatureUnit.FAHRENHEIT, s2.site.value!!.temperatureUnit)
        prefs.snapshot().values.forEach { assertFalse(it.contains("local-secret")) }
        s2.close()
    }

    @Test
    fun controllerB_doesNotInheritControllerA() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val a = ScreenLogicRemoteTarget("AA-AA-AA", "p1")
        val b = ScreenLogicRemoteTarget("BB-BB-BB", "p2")
        assertNotEquals(
            ControllerIdentity.opaqueKey(a),
            ControllerIdentity.opaqueKey(b)
        )
        val s = session(prefs)
        s.connectWithFactory(a) { FakeSl() }
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s.disconnect()

        s.connectWithFactory(b) { FakeSl() }
        // B has no saved unit — remains unknown
        assertNull(s.sessionConfirmedTemperatureUnit())
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s.disconnect()

        s.connectWithFactory(a) { FakeSl() }
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        s.close()
    }

    @Test
    fun simulator_doesNotPersistUnit() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val s = session(prefs)
        s.connectSimulator()
        assertNull(ControllerIdentity.opaqueKey(SimulatorConnectionTarget()))
        // Simulator snapshot already has explicit unit from profile
        assertNotNull(s.site.value!!.temperatureUnit)
        assertTrue(prefs.snapshot().keys.none { it.contains("controller_temp_unit") })
        s.close()
    }

    @Test
    fun disconnect_doesNotEraseSavedScale() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("CC-DD-EE", "x")
        val key = ControllerIdentity.opaqueKey(remote)!!
        val s = session(prefs)
        s.connectWithFactory(remote) { FakeSl() }
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s.disconnect()
        assertEquals(TemperatureUnit.CELSIUS, ControllerTempUnitStore.load(prefs, key))
        assertNull(s.sessionConfirmedTemperatureUnit())
        s.close()
    }

    @Test
    fun forgetSavedScale_removesOnlyThatController() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val a = ScreenLogicRemoteTarget("11-11-11", "p")
        val b = ScreenLogicRemoteTarget("22-22-22", "p")
        val s = session(prefs)
        s.connectWithFactory(a) { FakeSl() }
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s.disconnect()
        s.connectWithFactory(b) { FakeSl() }
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)

        s.forgetSavedTemperatureUnit()
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)
        assertNull(
            ControllerTempUnitStore.load(prefs, ControllerIdentity.opaqueKey(b)!!)
        )
        // A still saved
        assertEquals(
            TemperatureUnit.FAHRENHEIT,
            ControllerTempUnitStore.load(prefs, ControllerIdentity.opaqueKey(a)!!)
        )
        s.close()
    }

    @Test
    fun corruptStoredData_fallsBackToUnknown() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("99-99-99", "p")
        val key = ControllerIdentity.opaqueKey(remote)!!
        prefs.putString(ControllerTempUnitStore.preferenceKey(key), "not-a-unit!!!")
        assertNull(ControllerTempUnitStore.load(prefs, key))

        val s = session(prefs)
        s.connectWithFactory(remote) { FakeSl() }
        assertNull(s.sessionConfirmedTemperatureUnit())
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)
        s.close()
    }

    @Test
    fun opaqueKeys_doNotEmbedRawSystemCode() {
        val remote = ScreenLogicRemoteTarget("A1-B2-C3", "hunter2")
        val key = ControllerIdentity.opaqueKey(remote)!!
        assertEquals(32, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(key.contains("A1", ignoreCase = true))
        assertFalse(key.contains("B2", ignoreCase = true))
        assertFalse(key.contains("hunter"))
    }

    private fun session(prefs: InMemoryAppPreferencesStore) = SiteSession(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        settings = prefs,
        reconnectPolicy = fastPolicy(),
        pollIntervalMs = 60_000
    )

    private class FakeSl : com.pentaircontrol.pool.domain.PoolSystemAdapter {
        override val adapterId = "pentair.screenlogic"
        override val displayName = "fake"
        private val _c = kotlinx.coroutines.flow.MutableStateFlow<com.pentaircontrol.pool.domain.ConnectionStatus>(
            com.pentaircontrol.pool.domain.ConnectionStatus.Disconnected
        )
        override val connection = _c
        private val _s = kotlinx.coroutines.flow.MutableStateFlow<com.pentaircontrol.pool.domain.SiteSnapshot?>(null)
        override val snapshot = _s
        override val capabilities = emptySet<com.pentaircontrol.pool.domain.Capability>()
        private var unit = TemperatureUnit.UNKNOWN

        fun confirmTemperatureUnit(u: TemperatureUnit) {
            unit = u
            _s.value = _s.value?.withConfirmedUnit(u)
        }

        override suspend fun connect(target: com.pentaircontrol.pool.domain.AdapterConnectionTarget) {
            unit = TemperatureUnit.UNKNOWN
            _s.value = com.pentaircontrol.pool.domain.SiteSnapshot(
                bodies = listOf(
                    com.pentaircontrol.pool.domain.BodyState(
                        com.pentaircontrol.pool.domain.BodyId("screenlogic:body:0"),
                        com.pentaircontrol.pool.domain.BodyKind.POOL,
                        "Pool",
                        currentTemp = com.pentaircontrol.pool.domain.Temperature.unknown(80),
                        heatSetPoint = com.pentaircontrol.pool.domain.Temperature.unknown(84)
                    )
                ),
                temperatureUnit = TemperatureUnit.UNKNOWN,
                source = ConnectionPath.REMOTE_MANUFACTURER
            )
            _c.value = com.pentaircontrol.pool.domain.ConnectionStatus.ConnectedRemote(
                "fake", "1.1.1.1", 80
            )
        }

        override suspend fun disconnect() {
            _c.value = com.pentaircontrol.pool.domain.ConnectionStatus.Disconnected
        }

        override suspend fun refresh() = _s.value!!
        override suspend fun sendCommand(command: com.pentaircontrol.pool.domain.DomainCommand) {}
    }
}
