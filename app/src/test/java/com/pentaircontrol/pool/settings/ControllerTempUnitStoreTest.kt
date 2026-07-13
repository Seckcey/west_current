package com.pentaircontrol.pool.settings

import com.pentaircontrol.pool.adapter.screenlogic.ScreenLogicLocalTarget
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
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommand
import com.pentaircontrol.pool.domain.PoolSystemAdapter
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.session.ReconnectPolicy
import com.pentaircontrol.pool.session.SiteSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * Phase 1.5.1: per-controller temperature preferences are keyed **only** by the
 * controller-reported identity — never by system codes, passwords, addresses,
 * ports, or targets. Persistence happens only on explicit user confirmation.
 */
class ControllerTempUnitStoreTest {

    private fun fastPolicy() = ReconnectPolicy(
        failuresBeforeReconnect = 2,
        maxAttempts = 2,
        backoffBeforeAttemptMs = { 0L },
        maxBackoffMs = 0L
    )

    private fun session(prefs: AppPreferencesStore) = SiteSession(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        settings = prefs,
        reconnectPolicy = fastPolicy(),
        pollIntervalMs = 60_000
    )

    private fun remoteTarget(code: String = "AA-BB-CC", password: String = "pw") =
        ScreenLogicRemoteTarget(code, password)

    private fun localTarget(ip: String = "192.168.1.50", port: Int = 80) =
        ScreenLogicLocalTarget(
            DiscoveredGateway(id = "$ip:$port", displayName = "GW", address = ip, port = port)
        )

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { b -> "%02x".format(b) }

    // ——— Identity → key derivation ———

    @Test
    fun preferenceKeys_useV2Prefix_andAreStablePerIdentity() {
        val identity = "pentair.screenlogic:controller:4294967294"
        val key = ControllerTempUnitStore.preferenceKey(identity)
        assertTrue(key.startsWith(AppPreferencesStore.KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2))
        assertEquals(key, ControllerTempUnitStore.preferenceKey(identity))
        assertNotEquals(
            key,
            ControllerTempUnitStore.preferenceKey("pentair.screenlogic:controller:7")
        )
    }

    // ——— Cross-path identity behavior ———

    @Test
    fun remoteAndLocal_sameControllerId_shareTheSamePreference() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:1001"

        // Connect remotely (no controller unit) and confirm Celsius manually.
        val s1 = session(prefs)
        s1.connectWithFactory(remoteTarget(code = "AA-BB-CC")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        assertEquals(identity, s1.activeControllerIdentityForTest())
        s1.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s1.close()

        // Connect locally to the SAME controller (same reported ID, different path).
        val s2 = session(prefs)
        s2.connectWithFactory(localTarget(ip = "10.0.0.7")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        assertEquals(identity, s2.activeControllerIdentityForTest())
        assertEquals(TemperatureUnit.CELSIUS, s2.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.SAVED_OR_SESSION, s2.site.value!!.temperatureUnitSource)
        assertTrue(s2.hasSavedTemperatureUnitForActiveController())
        s2.close()
    }

    @Test
    fun dhcpAddressChange_doesNotChangeIdentity() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:2002"

        val s1 = session(prefs)
        s1.connectWithFactory(localTarget(ip = "192.168.1.50")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s1.close()

        // Router hands out a new address; same controller.
        val s2 = session(prefs)
        s2.connectWithFactory(localTarget(ip = "192.168.1.99")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        assertEquals(TemperatureUnit.FAHRENHEIT, s2.site.value!!.temperatureUnit)
        assertTrue(s2.hasSavedTemperatureUnitForActiveController())
        s2.close()
    }

    @Test
    fun systemCodeChange_doesNotAffectIdentity_onceControllerIdKnown() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:3003"

        val s1 = session(prefs)
        s1.connectWithFactory(remoteTarget(code = "AA-BB-CC")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s1.close()

        // Owner re-registers the adapter and gets a different system code.
        val s2 = session(prefs)
        s2.connectWithFactory(remoteTarget(code = "ZZ-YY-XX")) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        assertEquals(TemperatureUnit.CELSIUS, s2.site.value!!.temperatureUnit)
        assertTrue(s2.hasSavedTemperatureUnitForActiveController())
        s2.close()
    }

    @Test
    fun differentControllerIds_remainIsolated() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val idA = "pentair.screenlogic:controller:1"
        val idB = "pentair.screenlogic:controller:2"

        val s1 = session(prefs)
        s1.connectWithFactory(remoteTarget(code = "AA-AA-AA")) {
            FakeControllerAdapter(controllerUnit = null, identity = idA)
        }
        s1.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        s1.close()

        val s2 = session(prefs)
        s2.connectWithFactory(remoteTarget(code = "BB-BB-BB")) {
            FakeControllerAdapter(controllerUnit = null, identity = idB)
        }
        assertEquals(TemperatureUnit.UNKNOWN, s2.site.value!!.temperatureUnit)
        assertFalse(s2.hasSavedTemperatureUnitForActiveController())
        assertNull(ControllerTempUnitStore.load(prefs, idB))
        assertEquals(TemperatureUnit.CELSIUS, ControllerTempUnitStore.load(prefs, idA))
        s2.close()
    }

    // ——— No credential material, raw or digested ———

    @Test
    fun preferences_containNoCredentialMaterial_rawOrDigested() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val code = "QQ-WW-EE"
        val password = "super-secret-pass"
        val ip = "192.168.44.55"
        val port = 8080
        val identity = "pentair.screenlogic:controller:987654321"

        val s = session(prefs)
        s.connectWithFactory(ScreenLogicRemoteTarget(code, password)) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s.close()

        val s2 = session(prefs)
        s2.connectWithFactory(
            ScreenLogicLocalTarget(
                DiscoveredGateway("$ip:$port", "GW", ip, port), password
            )
        ) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s2.close()

        // Raw credential material must be absent from every key and value.
        val everything = prefs.snapshot().flatMap { (k, v) -> listOf(k, v) }
        val normalizedCode = code.uppercase().replace("-", "").replace(" ", "")
        for (blob in everything) {
            assertFalse(blob.contains(code, ignoreCase = true))
            assertFalse(blob.contains(normalizedCode, ignoreCase = true))
            assertFalse(blob.contains(password, ignoreCase = true))
            assertFalse(blob.contains(ip))
            assertFalse(blob.contains(":$port"))
        }

        // No deterministic digest of the system code (any plausible normalization or
        // the legacy Phase 1.5 material formats) may appear either.
        val digestSources = listOf(
            code,
            normalizedCode,
            code.lowercase(),
            "pentair.screenlogic|remote|$normalizedCode",
            "pentair.screenlogic|local|$ip:$port",
            password
        )
        for (source in digestSources) {
            val digest = sha256Hex(source)
            for (blob in everything) {
                assertFalse(
                    "digest of '$source' must not appear in '$blob'",
                    blob.contains(digest.take(32), ignoreCase = true)
                )
            }
        }

        // Values are only the non-secret scale letters.
        prefs.snapshot()
            .filterKeys { it.startsWith(AppPreferencesStore.KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2) }
            .values.forEach { assertTrue(it == "F" || it == "C") }
    }

    // ——— Missing controller ID → session-only ———

    @Test
    fun missingControllerId_confirmationIsSessionOnly_andPromptReturns() = runBlocking {
        val counting = WriteCountingStore()
        val s = session(counting)
        s.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = null, identity = null)
        }
        assertNull(s.activeControllerIdentityForTest())
        assertFalse(s.canRememberTemperatureUnitForActiveController())

        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        // Applied for the session…
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.SAVED_OR_SESSION, s.site.value!!.temperatureUnitSource)
        // …but nothing persisted.
        assertEquals(0, counting.tempUnitWrites)
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        assertTrue(counting.snapshot().none {
            it.key.startsWith(AppPreferencesStore.KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2)
        })
        s.close()

        // "Later process start": fresh session, same store → safe prompt again.
        val s2 = session(counting)
        s2.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = null, identity = null)
        }
        assertEquals(TemperatureUnit.UNKNOWN, s2.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.UNKNOWN, s2.site.value!!.temperatureUnitSource)
        s2.close()
    }

    // ——— Simulator never persists ———

    @Test
    fun simulator_hasNoPersistentControllerIdentity() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val s = session(prefs)
        s.connectWithFactory(SimulatorConnectionTarget("Demo")) {
            SimulatorAdapter(SimulatorAdapter.Config(applyDelayMs = 0))
        }
        assertNull(s.activeControllerIdentityForTest())
        assertFalse(s.canRememberTemperatureUnitForActiveController())
        assertTrue(prefs.snapshot().keys.none { it.contains("controller_temp_unit") })
        s.close()
    }

    // ——— Legacy key migration ———

    @Test
    fun legacyTargetDerivedKeys_areRemovedOnMigration() {
        val prefs = InMemoryAppPreferencesStore()
        val legacy1 = AppPreferencesStore.LEGACY_KEY_PREFIX_CONTROLLER_TEMP_UNIT + "abcd1234"
        val legacy2 = AppPreferencesStore.LEGACY_KEY_PREFIX_CONTROLLER_TEMP_UNIT + "ffff0000"
        prefs.putString(legacy1, "F")
        prefs.putString(legacy2, "C")
        // A v2 key and unrelated keys must survive.
        val v2Key = ControllerTempUnitStore.preferenceKey("pentair.screenlogic:controller:5")
        prefs.putString(v2Key, "C")
        prefs.putString(AppPreferencesStore.KEY_APPEARANCE, "dark")

        // Session construction runs the migration.
        val s = session(prefs)
        assertNull(prefs.getString(legacy1))
        assertNull(prefs.getString(legacy2))
        assertEquals("C", prefs.getString(v2Key))
        assertEquals("dark", prefs.getString(AppPreferencesStore.KEY_APPEARANCE))
        s.close()

        // Idempotent: running again changes nothing.
        prefs.migrateLegacyControllerTempUnitKeys()
        assertEquals("C", prefs.getString(v2Key))
        assertEquals("dark", prefs.getString(AppPreferencesStore.KEY_APPEARANCE))
    }

    @Test
    fun removeByPrefix_refusesShortPrefixes() {
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString("westcurrent.appearance", "dark")
        prefs.removeByPrefix("") // guarded no-op
        prefs.removeByPrefix("west") // guarded no-op
        assertEquals("dark", prefs.getString("westcurrent.appearance"))
    }

    // ——— Write counting: polling never writes ———

    @Test
    fun controllerReportedUnit_zeroWrites_onConnectAndTenPolls() = runBlocking {
        val counting = WriteCountingStore()
        val fake = FakeControllerAdapter(
            controllerUnit = TemperatureUnit.FAHRENHEIT,
            identity = "pentair.screenlogic:controller:42"
        )
        val s = session(counting)
        s.connectWithFactory(remoteTarget()) { fake }
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        assertEquals(0, counting.tempUnitWrites)

        repeat(10) { s.refreshNow() }
        assertEquals("polling must never write temperature preferences", 0, counting.tempUnitWrites)
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        s.close()
    }

    @Test
    fun manualConfirmation_writesExactlyOnce_reconfirmZero_changeOne() = runBlocking {
        val counting = WriteCountingStore()
        val s = session(counting)
        s.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(
                controllerUnit = null,
                identity = "pentair.screenlogic:controller:77"
            )
        }
        assertEquals(0, counting.tempUnitWrites)

        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(1, counting.tempUnitWrites)

        // Reconfirming the same value is a no-op write-wise.
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        assertEquals(1, counting.tempUnitWrites)

        // Polling afterwards never writes.
        repeat(10) { s.refreshNow() }
        assertEquals(1, counting.tempUnitWrites)

        // Changing the saved value writes exactly once more.
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        assertEquals(2, counting.tempUnitWrites)
        s.close()
    }

    // ——— Forget remains forgotten ———

    @Test
    fun forget_clearsFallback_andTenRefreshesDoNotRecreateIt() = runBlocking {
        val counting = WriteCountingStore()
        val identity = "pentair.screenlogic:controller:314"
        val s = session(counting)
        s.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        assertTrue(s.hasSavedTemperatureUnitForActiveController())
        assertEquals(1, counting.tempUnitWrites)

        s.forgetSavedTemperatureUnit()
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        assertNull(ControllerTempUnitStore.load(counting, identity))

        repeat(10) { s.refreshNow() }
        assertFalse(
            "ten refreshes must not recreate the saved fallback",
            s.hasSavedTemperatureUnitForActiveController()
        )
        assertNull(ControllerTempUnitStore.load(counting, identity))
        assertEquals("no writes after forget", 1, counting.tempUnitWrites)
        s.close()
    }

    @Test
    fun forget_survivesReconnect_andControllerReportedUnitStaysVisible() = runBlocking {
        val counting = WriteCountingStore()
        val identity = "pentair.screenlogic:controller:2718"
        // Seed a saved fallback from an earlier build alongside a controller-reported unit.
        ControllerTempUnitStore.save(counting, identity, TemperatureUnit.CELSIUS)
        assertEquals(1, counting.tempUnitWrites)

        val s = session(counting)
        s.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = TemperatureUnit.FAHRENHEIT, identity = identity)
        }
        // Controller wins on display; saved fallback exists underneath.
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        assertTrue(s.hasSavedTemperatureUnitForActiveController())

        s.forgetSavedTemperatureUnit()
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        // Controller-reported scale remains displayed and authoritative.
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        s.close()

        // Reconnect (fresh session = fresh process, same store): still forgotten.
        val s2 = session(counting)
        s2.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = TemperatureUnit.FAHRENHEIT, identity = identity)
        }
        assertFalse(
            "reconnect must not recreate the saved fallback",
            s2.hasSavedTemperatureUnitForActiveController()
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, s2.site.value!!.temperatureUnit)
        repeat(10) { s2.refreshNow() }
        assertFalse(s2.hasSavedTemperatureUnitForActiveController())
        assertEquals(
            "forget + reconnect + polls: only the original seed write",
            1,
            counting.tempUnitWrites
        )
        s2.close()
    }

    @Test
    fun forget_survivesAutomaticReconnect() = runBlocking {
        val counting = WriteCountingStore()
        val identity = "pentair.screenlogic:controller:8100"
        var current: FakeControllerAdapter? = null
        val factory = {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
                .also { current = it }
        }
        val s = session(counting)
        s.connectWithFactory(remoteTarget(), factory)
        s.confirmSessionTemperatureUnit(TemperatureUnit.CELSIUS)
        assertEquals(1, counting.tempUnitWrites)

        s.forgetSavedTemperatureUnit()
        assertFalse(s.hasSavedTemperatureUnitForActiveController())

        // Force the automatic reconnect path (failuresBeforeReconnect = 2).
        current!!.failNextRefreshes = 10
        s.refreshNow()
        s.refreshNow()
        var spins = 0
        while ((s.isReconnectInFlight() || !s.connection.value.isLiveConnected) && spins < 400) {
            kotlinx.coroutines.delay(5)
            spins++
        }
        assertTrue("reconnect should complete: ${s.connection.value}", s.connection.value.isLiveConnected)

        assertFalse(
            "automatic reconnect must not recreate the saved fallback",
            s.hasSavedTemperatureUnitForActiveController()
        )
        assertNull(ControllerTempUnitStore.load(counting, identity))
        assertEquals("no writes from reconnect", 1, counting.tempUnitWrites)
        assertEquals(
            "forgotten fallback must not resurrect on the snapshot",
            TemperatureUnit.UNKNOWN,
            s.site.value!!.temperatureUnit
        )
        s.close()
    }

    @Test
    fun forget_survivesExplicitRetry() = runBlocking {
        val counting = WriteCountingStore()
        val identity = "pentair.screenlogic:controller:8200"
        val failConnects = java.util.concurrent.atomic.AtomicBoolean(false)
        var current: FakeControllerAdapter? = null
        val factory = {
            FakeControllerAdapter(
                controllerUnit = null,
                identity = identity,
                failConnect = failConnects.get()
            ).also { current = it }
        }
        val s = session(counting)
        s.connectWithFactory(remoteTarget(), factory)
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s.forgetSavedTemperatureUnit()
        assertEquals(1, counting.tempUnitWrites)

        // Exhaust automatic reconnect (connects now fail) to unlock explicit retry.
        failConnects.set(true)
        current!!.failNextRefreshes = 100
        s.refreshNow()
        s.refreshNow()
        var spins = 0
        while ((s.isReconnectInFlight() || !s.canRetryConnection.value) && spins < 400) {
            kotlinx.coroutines.delay(5)
            spins++
        }
        assertTrue("retry should be offered: ${s.connection.value}", s.canRetryConnection.value)

        // Explicit user retry succeeds against a healthy controller again.
        failConnects.set(false)
        assertTrue(s.retryConnection())
        assertFalse(
            "explicit retry must not recreate the saved fallback",
            s.hasSavedTemperatureUnitForActiveController()
        )
        assertNull(ControllerTempUnitStore.load(counting, identity))
        assertEquals("no writes from retry", 1, counting.tempUnitWrites)
        assertEquals(TemperatureUnit.UNKNOWN, s.site.value!!.temperatureUnit)
        s.close()
    }

    // ——— Superseded connect must not contaminate the new session ———

    @Test
    fun staleSupersededConnect_cannotContaminateNewControllerState() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val idA = "pentair.screenlogic:controller:9001"
        val idB = "pentair.screenlogic:controller:9002"
        // Controller A has a saved Celsius fallback that the stale connect would restore.
        ControllerTempUnitStore.save(prefs, idA, TemperatureUnit.CELSIUS)

        val s = session(prefs)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val fakeA = FakeControllerAdapter(
            controllerUnit = null,
            identity = idA,
            connectGate = gate
        )

        // Connect to A hangs inside its handshake…
        val jobA = async {
            s.connectWithFactory(remoteTarget(code = "AA-AA-AA")) { fakeA }
        }
        fakeA.connectEntered.await()

        // …user connects to B meanwhile; B installs and reports Fahrenheit.
        s.connectWithFactory(remoteTarget(code = "BB-BB-BB")) {
            FakeControllerAdapter(controllerUnit = TemperatureUnit.FAHRENHEIT, identity = idB)
        }
        assertEquals(idB, s.activeControllerIdentityForTest())

        // A's stale connect resumes after being superseded.
        gate.complete(Unit)
        jobA.await()

        // The superseded attempt must not have contaminated B's session.
        assertEquals(idB, s.activeControllerIdentityForTest())
        assertNull(
            "stale connect must not restore controller A's saved unit",
            s.sessionConfirmedTemperatureUnit()
        )
        assertEquals(TemperatureUnit.FAHRENHEIT, s.site.value!!.temperatureUnit)
        assertEquals(TemperatureUnitSource.CONTROLLER, s.site.value!!.temperatureUnitSource)
        assertFalse(s.hasSavedTemperatureUnitForActiveController())
        s.close()
    }

    // ——— Mid-session identity change (different physical controller) ———

    @Test
    fun identityChangeMidSession_adoptsNewControllersSavedFallback() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val idA = "pentair.screenlogic:controller:9101"
        val idB = "pentair.screenlogic:controller:9102"
        ControllerTempUnitStore.save(prefs, idA, TemperatureUnit.CELSIUS)
        ControllerTempUnitStore.save(prefs, idB, TemperatureUnit.FAHRENHEIT)

        val fake = FakeControllerAdapter(controllerUnit = null, identity = idA)
        val s = session(prefs)
        s.connectWithFactory(remoteTarget()) { fake }
        assertEquals(TemperatureUnit.CELSIUS, s.site.value!!.temperatureUnit)

        // The same target now reaches a different physical controller.
        fake.identityValue = idB
        s.refreshNow()
        assertEquals(idB, s.activeControllerIdentityForTest())
        assertEquals(
            "controller B must get ITS OWN saved fallback, not A's",
            TemperatureUnit.FAHRENHEIT,
            s.site.value!!.temperatureUnit
        )
        assertEquals(TemperatureUnitSource.SAVED_OR_SESSION, s.site.value!!.temperatureUnitSource)

        // And a controller with no saved value gets none carried over.
        fake.identityValue = "pentair.screenlogic:controller:9103"
        s.refreshNow()
        assertEquals(
            "controller C has no saved fallback and must not inherit one",
            TemperatureUnit.UNKNOWN,
            s.site.value!!.temperatureUnit
        )
        s.close()
    }

    @Test
    fun disconnect_doesNotEraseSavedScale() = runBlocking {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:161"
        val s = session(prefs)
        s.connectWithFactory(remoteTarget()) {
            FakeControllerAdapter(controllerUnit = null, identity = identity)
        }
        s.confirmSessionTemperatureUnit(TemperatureUnit.FAHRENHEIT)
        s.disconnect()
        assertEquals(TemperatureUnit.FAHRENHEIT, ControllerTempUnitStore.load(prefs, identity))
        s.close()
    }

    @Test
    fun corruptStoredValue_isIgnoredSafely() {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:13"
        prefs.putString(ControllerTempUnitStore.preferenceKey(identity), "PLUTONIUM")
        assertNull(ControllerTempUnitStore.load(prefs, identity))
    }

    @Test
    fun saveUnknown_clearsInsteadOfStoring() {
        val prefs = InMemoryAppPreferencesStore()
        val identity = "pentair.screenlogic:controller:99"
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.CELSIUS)
        ControllerTempUnitStore.save(prefs, identity, TemperatureUnit.UNKNOWN)
        assertNull(ControllerTempUnitStore.load(prefs, identity))
    }

    // ——— Helpers ———

    /** Counts temperature-preference writes so polling behavior is provable. */
    private class WriteCountingStore : AppPreferencesStore {
        private val delegate = InMemoryAppPreferencesStore()
        var tempUnitWrites = 0
            private set

        override fun getString(key: String): String? = delegate.getString(key)

        override fun putString(key: String, value: String?) {
            if (key.startsWith(AppPreferencesStore.KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2)) {
                tempUnitWrites++
            }
            delegate.putString(key, value)
        }

        override fun remove(key: String) = delegate.remove(key)

        override fun removeByPrefix(prefix: String) = delegate.removeByPrefix(prefix)

        fun snapshot(): Map<String, String> = delegate.snapshot()
    }

    /**
     * ScreenLogic-shaped fake: reports an optional controller unit and an optional
     * controller-reported preference identity — no network, no credentials.
     * Knobs cover reconnect (failing refreshes/connects), superseded-connect races
     * (gated connect), and mid-session identity changes.
     */
    private class FakeControllerAdapter(
        private val controllerUnit: TemperatureUnit?,
        identity: String?,
        private val failConnect: Boolean = false,
        private val connectGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    ) : PoolSystemAdapter, ControllerPreferenceIdentityProvider {
        override val adapterId = "pentair.screenlogic"
        override val displayName = "fake-sl"
        private val _c = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Disconnected)
        override val connection: StateFlow<ConnectionStatus> = _c.asStateFlow()
        private val _s = MutableStateFlow<SiteSnapshot?>(null)
        override val snapshot: StateFlow<SiteSnapshot?> = _s.asStateFlow()
        override val capabilities: Set<Capability> = emptySet()

        /** Mutable so tests can simulate a different physical controller mid-session. */
        var identityValue: String? = identity

        /** Number of upcoming refresh() calls that should fail. */
        var failNextRefreshes: Int = 0

        val connectEntered = kotlinx.coroutines.CompletableDeferred<Unit>()

        override fun controllerPreferenceIdentity(): String? = identityValue

        private fun build(): SiteSnapshot {
            val unit = controllerUnit
            return if (unit != null) {
                SiteSnapshot(
                    bodies = listOf(
                        BodyState(
                            BodyId("screenlogic:body:0"), BodyKind.POOL, "Pool",
                            currentTemp = Temperature(80, unit)
                        )
                    ),
                    temperatureUnit = unit,
                    temperatureUnitSource = TemperatureUnitSource.CONTROLLER,
                    source = ConnectionPath.REMOTE_MANUFACTURER
                )
            } else {
                SiteSnapshot(
                    bodies = listOf(
                        BodyState(
                            BodyId("screenlogic:body:0"), BodyKind.POOL, "Pool",
                            currentTemp = Temperature(80, TemperatureUnit.UNKNOWN)
                        )
                    ),
                    temperatureUnit = TemperatureUnit.UNKNOWN,
                    temperatureUnitSource = TemperatureUnitSource.UNKNOWN,
                    source = ConnectionPath.REMOTE_MANUFACTURER
                )
            }
        }

        override suspend fun connect(target: AdapterConnectionTarget) {
            connectEntered.complete(Unit)
            connectGate?.await()
            if (failConnect) throw IllegalStateException("simulated connect failure")
            _s.value = build()
            _c.value = ConnectionStatus.ConnectedRemote("fake", "203.0.113.10", 80)
        }

        override suspend fun disconnect() {
            _c.value = ConnectionStatus.Disconnected
        }

        override suspend fun refresh(): SiteSnapshot {
            if (failNextRefreshes > 0) {
                failNextRefreshes--
                throw IllegalStateException("simulated refresh failure")
            }
            val s = build()
            _s.value = s
            return s
        }

        override suspend fun sendCommand(command: DomainCommand) {}
    }
}
