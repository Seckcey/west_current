package com.pentaircontrol.pool.protocol

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicRemoteTarget
import com.pentaircontrol.pool.adapter.simulator.SimulatorAdapter
import com.pentaircontrol.pool.adapter.simulator.SimulatorConnectionTarget
import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.Capability
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.ControllerPreferenceIdentityProvider
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Controller-reported temperature scale is authoritative for display, but is
 * **never persisted** and never rewrites a saved fallback. Saved/manual values
 * apply only while the controller does not report a scale.
 */
class ControllerTemperatureUnitAuthorityTest {

    private fun fast() = ReconnectPolicy(
        failuresBeforeReconnect = 2,
        maxAttempts = 2,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    private fun session(prefs: InMemoryAppPreferencesStore) = SiteSession(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        settings = prefs,
        reconnectPolicy = fast(),
        pollIntervalMs = 60_000
    )

    private fun client() = ScreenLogicClient(
        com.pentaircontrol.pool.data.GatewayInfo("t", "127.0.0.1", 80),
        ""
    )

    // ——— Client-level: strict unit decode & retention ———

    @Test
    fun structuredConfig_isCelsiusFalse_isFahrenheit() {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), isCelsius = false)
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, c.configuredTemperatureUnit)
    }

    @Test
    fun structuredConfig_isCelsiusTrue_isCelsius() {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), isCelsius = true)
        )
        assertEquals(TemperatureUnit.CELSIUS, c.configuredTemperatureUnit)
    }

    @Test
    fun invalidUnitBytes_neverBecomeAuthoritative() {
        listOf(2, 3, 100, 255).forEach { raw ->
            val c = client()
            c.applyControllerConfig(
                ControllerConfigDecoder.buildFixture(
                    listOf(500 to "Spa"),
                    unitByteOverride = raw
                )
            )
            assertNull("byte $raw must not set a unit", c.configuredTemperatureUnit)
        }
    }

    @Test
    fun validUnit_survivesLaterInvalidUnitByte() {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), isCelsius = true)
        )
        assertEquals(TemperatureUnit.CELSIUS, c.configuredTemperatureUnit)
        // Later refresh delivers an invalid unit byte — learned unit must remain.
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), unitByteOverride = 255)
        )
        assertEquals(TemperatureUnit.CELSIUS, c.configuredTemperatureUnit)
    }

    @Test
    fun validControllerUnit_survivesMalformedConfigRefresh() {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(
                listOf(502 to "Pool Light"),
                isCelsius = false,
                controllerId = 8811L
            )
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, c.configuredTemperatureUnit)
        assertEquals(8811L, c.controllerId)
        c.applyControllerConfig(ByteArray(4)) // malformed
        assertEquals(
            "Malformed config must not erase learned unit",
            TemperatureUnit.FAHRENHEIT,
            c.configuredTemperatureUnit
        )
        assertEquals(
            "Malformed config must not erase learned controller ID",
            8811L,
            c.controllerId
        )
    }

    @Test
    fun sentinelControllerIds_yieldNoPreferenceIdentity() {
        assertNull(
            com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
                .identityFromControllerId(0L)
        )
        assertNull(
            com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
                .identityFromControllerId(0xFFFF_FFFFL)
        )
        assertNull(
            com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
                .identityFromControllerId(null)
        )
        assertEquals(
            "pentair.screenlogic:controller:4294967294",
            com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicAdapter
                .identityFromControllerId(4294967294L)
        )
    }

    @Test
    fun controllerId_learnedIndependently_ofInvalidUnitByte() {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(
                listOf(500 to "Spa"),
                controllerId = 4294967294L,
                unitByteOverride = 2
            )
        )
        assertEquals(4294967294L, c.controllerId)
        assertNull(c.configuredTemperatureUnit)
        assertEquals(
            "pentair.screenlogic:controller:4294967294",
            "pentair.screenlogic:controller:${c.controllerId}"
        )
    }

    @Test
    fun clientDisconnect_resetsLearnedState() = runBlocking {
        val c = client()
        c.applyControllerConfig(
            ControllerConfigDecoder.buildFixture(listOf(500 to "Spa"), isCelsius = true)
        )
        assertEquals(TemperatureUnit.CELSIUS, c.configuredTemperatureUnit)
        assertEquals(1L, c.controllerId)
        c.disconnect()
        assertNull(c.configuredTemperatureUnit)
        assertNull(c.controllerId)
    }

    // ——— Session-level: precedence without persistence ———

    @Test
    fun controllerFahrenheit_overridesSavedCelsius_withoutRewritingIt() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:600"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)

        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("AA-BB-CC", "pw")) {
            FakeSlReporting(TemperatureUnit.FAHRENHEIT, identity)
        }
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        // The conflicting saved fallback is left alone — not rewritten, not deleted.
        assertEquals(TemperatureUnit.CELSIUS, ControllerTempUnitStore.load(prefs, identity))
        s.close()
    }

    @Test
    fun controllerCelsius_overridesSavedFahrenheit_withoutRewritingIt() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:601"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.FAHRENHEIT)

        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("DD-EE-FF", "pw")) {
            FakeSlReporting(TemperatureUnit.CELSIUS, identity)
        }
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        assertEquals(TemperatureUnit.FAHRENHEIT, ControllerTempUnitStore.load(prefs, identity))
        s.close()
    }

    @Test
    fun manualConfirm_cannotOverrideControllerReportedUnit() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:602"
        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("AA-11-22", "pw")) {
            FakeSlReporting(TemperatureUnit.FAHRENHEIT, identity)
        }
        val applied = s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        assertFalse("rejected confirmation must report false, not success", applied)
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        // And nothing was persisted by the rejected confirmation.
        assertNull(ControllerTempUnitStore.load(prefs, identity))
        s.close()
    }

    @Test
    fun acceptedConfirm_reportsTrue() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("AA-33-44", "pw")) {
            FakeSlReporting(null, "pentair.screenlogic:controller:607")
        }
        assertTrue(s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS))
        s.close()
    }

    @Test
    fun noControllerUnit_savedFallbackApplies() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:603"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)

        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("77-77-77", "p")) {
            FakeSlReporting(null, identity)
        }
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)
        assertEquals(
            TemperatureUnitSource.SAVED_OR_SESSION,
            s.site.value!!.temperatureUnitSource
        )
        s.close()
    }

    @Test
    fun noControllerUnit_noSavedFallback_remainsUnknown() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("88-88-88", "p")) {
            FakeSlReporting(null, "pentair.screenlogic:controller:604")
        }
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.UNKNOWN, s.site.value!!.temperatureUnitSource)
        s.close()
    }

    @Test
    fun forgetFallback_doesNotEraseControllerReportedUnit() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:605"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)

        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget("55-55-55", "p")) {
            FakeSlReporting(TemperatureUnit.FAHRENHEIT, identity)
        }
        assertTrue(s.hasSavedTemperatureUnitForActiveController())

        s.forgetSavedTemperatureUnit()
        assertNull(ControllerTempUnitStore.load(prefs, identity))
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        s.close()
    }

    @Test
    fun simulator_adapterAuthoritative_andNotPersisted() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val s = session(prefs)
        s.connectWithFactory(SimulatorConnectionTarget("Demo")) {
            SimulatorAdapter(SimulatorAdapter.Config(temperatureUnit = TemperatureUnit.CELSIUS))
        }
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.ADAPTER, s.site.value!!.temperatureUnitSource)
        assertTrue(prefs.snapshot().keys.none { it.contains("controller_temp_unit") })
        s.close()
    }

    @Test
    fun rawSecretsAbsentFromPreferences() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val code = "ZZ-YY-XX"
        val password = "top-secret-password"
        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget(code, password)) {
            FakeSlReporting(null, "pentair.screenlogic:controller:606")
        }
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        prefs.snapshot().forEach { (k, v) ->
            assertFalse(k.contains(code, ignoreCase = true))
            assertFalse(v.contains(code, ignoreCase = true))
            assertFalse(v.contains(password))
            assertFalse(k.contains(password))
        }
        s.close()
    }

    /**
     * Fake ScreenLogic-shaped adapter that can report a controller unit and a
     * controller-reported identity without any network.
     */
    private class FakeSlReporting(
        private val controllerUnit: TemperatureUnit?,
        private val identity: String? = null
    ) : PoolSystemAdapter, ControllerPreferenceIdentityProvider {
        override val adapterId = "pentair.screenlogic"
        override val displayName = "fake-sl"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = emptySet()

        override fun controllerPreferenceIdentity(): String? = identity

        private fun rebuild() {
            val (unit, source) = when {
                controllerUnit != null -> controllerUnit to TemperatureUnitSource.CONTROLLER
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
