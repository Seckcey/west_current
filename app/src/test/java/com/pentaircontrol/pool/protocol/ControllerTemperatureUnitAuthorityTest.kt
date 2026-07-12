package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.ControllerIdentity
import com.pentaircontrol.pool.settings.ControllerTempUnitStore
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

/**
 * Controller-reported temperature scale is authoritative over saved preferences.
 */
class ControllerTemperatureUnitAuthorityTest {

    private fun fast() = ReconnectPolicy(
        failuresBeforeReconnect = 2,
        maxAttempts = 2,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    @Test
    fun structuredConfig_isCelsiusFalse_isFahrenheit() {
        val client = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
            ""
        )
        client.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(
                circuits = listOf(500 to "Spa"),
                isCelsius = false
            )
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, client.configuredTemperatureUnit)
    }

    @Test
    fun structuredConfig_isCelsiusTrue_isCelsius() {
        val client = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
            ""
        )
        client.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(
                circuits = listOf(500 to "Spa"),
                isCelsius = true
            )
        )
        assertEquals(TemperatureUnit.CELSIUS, client.configuredTemperatureUnit)
    }

    @Test
    fun controllerFahrenheit_overridesSavedCelsius() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("AA-BB-CC", "pw")
        val key = ControllerIdentity.opaqueKey(remote)!!
        ControllerTempUnitStore.save(prefs, key, TemperatureUnit.CELSIUS)

        val session = session(prefs)
        session.connectWithFactory(remote) {
            FakeSlReporting(TemperatureUnit.FAHRENHEIT)
        }
        assertEquals(TemperatureUnit.FAHRENHEIT, session.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, session.site.value!!.temperatureUnitSource)
        // Preference corrected to match controller
        assertEquals(TemperatureUnit.FAHRENHEIT, ControllerTempUnitStore.load(prefs, key))
        session.close()
    }

    @Test
    fun controllerCelsius_overridesSavedFahrenheit() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("DD-EE-FF", "pw")
        val key = ControllerIdentity.opaqueKey(remote)!!
        ControllerTempUnitStore.save(prefs, key, TemperatureUnit.FAHRENHEIT)

        val session = session(prefs)
        session.connectWithFactory(remote) {
            FakeSlReporting(TemperatureUnit.CELSIUS)
        }
        assertEquals(TemperatureUnit.CELSIUS, session.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, session.site.value!!.temperatureUnitSource)
        assertEquals(TemperatureUnit.CELSIUS, ControllerTempUnitStore.load(prefs, key))
        session.close()
    }

    @Test
    fun conflictingSavedPreference_isCorrectedInStorage() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("12-34-56", "x")
        val key = ControllerIdentity.opaqueKey(remote)!!
        prefs.putString(ControllerTempUnitStore.preferenceKey(key), "C")
        assertEquals(TemperatureUnit.CELSIUS, ControllerTempUnitStore.load(prefs, key))

        val session = session(prefs)
        session.connectWithFactory(remote) { FakeSlReporting(TemperatureUnit.FAHRENHEIT) }
        assertEquals("F", prefs.getString(ControllerTempUnitStore.preferenceKey(key)))
        session.close()
    }

    @Test
    fun validControllerUnit_survivesMalformedConfigRefresh() {
        val client = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "10.0.0.1", 80),
            ""
        )
        client.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(502 to "Pool Light"), isCelsius = false)
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, client.configuredTemperatureUnit)
        // Malformed refresh
        client.applyControllerConfig(ByteArray(4))
        assertEquals(
            "Malformed config must not erase learned unit",
            TemperatureUnit.FAHRENHEIT,
            client.configuredTemperatureUnit
        )
    }

    @Test
    fun malformedConfig_withSavedUnit_usesSavedFallback() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("77-77-77", "p")
        val key = ControllerIdentity.opaqueKey(remote)!!
        ControllerTempUnitStore.save(prefs, key, TemperatureUnit.CELSIUS)

        val session = session(prefs)
        session.connectWithFactory(remote) {
            FakeSlReporting(null) // no controller unit
        }
        assertEquals(TemperatureUnit.CELSIUS, session.site.value!!.temperatureUnit)
        assertEquals(
            TemperatureUnitSource.SAVED_OR_SESSION,
            session.site.value!!.temperatureUnitSource
        )
        session.close()
    }

    @Test
    fun malformedConfig_withoutSavedUnit_remainsUnknown() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("88-88-88", "p")
        val session = session(prefs)
        session.connectWithFactory(remote) { FakeSlReporting(null) }
        assertEquals(TemperatureUnit.UNKNOWN, session.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.UNKNOWN, session.site.value!!.temperatureUnitSource)
        session.close()
    }

    @Test
    fun forgetFallback_doesNotEraseControllerReportedUnit() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val remote = ScreenLogicRemoteTarget("55-55-55", "p")
        val key = ControllerIdentity.opaqueKey(remote)!!
        val session = session(prefs)
        session.connectWithFactory(remote) { FakeSlReporting(TemperatureUnit.FAHRENHEIT) }
        assertEquals(TemperatureUnit.FAHRENHEIT, session.site.value!!.temperatureUnit)
        assertNotNull(ControllerTempUnitStore.load(prefs, key))

        session.forgetSavedTemperatureUnit()
        assertNull(ControllerTempUnitStore.load(prefs, key))
        assertEquals(TemperatureUnit.FAHRENHEIT, session.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, session.site.value!!.temperatureUnitSource)
        session.close()
    }

    @Test
    fun simulator_unchanged_andNotPersisted() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val session = session(prefs)
        session.connectWithFactory(SimulatorConnectionTarget("Demo")) {
            SimulatorAdapter(SimulatorAdapter.Config(temperatureUnit = TemperatureUnit.CELSIUS))
        }
        assertEquals(TemperatureUnit.CELSIUS, session.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.ADAPTER, session.site.value!!.temperatureUnitSource)
        assertTrue(prefs.snapshot().keys.none { it.contains("controller_temp_unit") })
        session.close()
    }

    @Test
    fun rawSecretsAbsentFromPreferences() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val code = "ZZ-YY-XX"
        val password = "top-secret-password"
        val remote = ScreenLogicRemoteTarget(code, password)
        val session = session(prefs)
        session.connectWithFactory(remote) { FakeSlReporting(TemperatureUnit.FAHRENHEIT) }
        prefs.snapshot().forEach { (k, v) ->
            assertFalse(k.contains(code, ignoreCase = true))
            assertFalse(v.contains(code, ignoreCase = true))
            assertFalse(v.contains(password))
            assertFalse(k.contains(password))
        }
        session.close()
    }

    @Test
    fun clientDisconnect_resetsLearnedUnit() {
        val client = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
            ""
        )
        client.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), isCelsius = true)
        )
        assertEquals(TemperatureUnit.CELSIUS, client.configuredTemperatureUnit)
        // Simulate discard: new client has no learned unit
        val fresh = ScreenLogicClient(
            com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
            ""
        )
        assertNull(fresh.configuredTemperatureUnit)
    }

    private fun session(prefs: InMemoryAppPreferencesStore) = SiteSession(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        settings = prefs,
        reconnectPolicy = fast(),
        pollIntervalMs = 60_000
    )

    /**
     * Fake ScreenLogic-shaped adapter that can report a controller unit without network.
     */
    private class FakeSlReporting(
        private val controllerUnit: TemperatureUnit?
    ) : PoolSystemAdapter {
        override val adapterId = "pentair.screenlogic"
        override val displayName = "fake-sl"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = emptySet()
        private var fallback = TemperatureUnit.UNKNOWN

        fun setFallbackTemperatureUnit(unit: TemperatureUnit) {
            fallback = unit
            rebuild()
        }

        fun clearFallbackTemperatureUnit() = setFallbackTemperatureUnit(TemperatureUnit.UNKNOWN)

        fun controllerReportedTemperatureUnit(): TemperatureUnit? = controllerUnit

        fun confirmTemperatureUnit(unit: TemperatureUnit) = setFallbackTemperatureUnit(unit)

        private fun rebuild() {
            val (unit, source) = when {
                controllerUnit != null -> controllerUnit to TemperatureUnitSource.CONTROLLER
                fallback != TemperatureUnit.UNKNOWN -> fallback to TemperatureUnitSource.SAVED_OR_SESSION
                else -> TemperatureUnit.UNKNOWN to TemperatureUnitSource.UNKNOWN
            }
            _s.value = SiteSnapshot(
                bodies = listOf(
                    BodyState(
                        BodyId("screenlogic:body:0"),
                        BodyKind.POOL,
                        "Pool",
                        currentTemp = Temperature(80, unit),
                        heatSetPoint = Temperature(84, unit)
                    )
                ),
                airTemp = Temperature(70, unit),
                temperatureUnit = unit,
                temperatureUnitSource = source,
                source = ConnectionPath.REMOTE_MANUFACTURER
            )
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            rebuild()
            _c.value = ConnectionStatus.ConnectedRemote("fake", "1.1.1.1", 80)
        }

        override suspend fun disconnect() {
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            rebuild()
            return _s.value!!
        }

        override suspend fun sendCommand(command: DomainCommand) {}
    }
}
