package com.pentaircontrol.pool.ui

import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.settings.AppPreferencesStore
import com.pentaircontrol.pool.settings.InMemoryAppPreferencesStore
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Appearance is a non-sensitive display preference persisted through the existing
 * preferences abstraction. It must never touch credential/connection keys.
 */
class AppearancePreferenceTest {

    private fun viewModel(prefs: InMemoryAppPreferencesStore): PoolViewModel =
        PoolViewModel(
            sessionFactory = { scope ->
                SiteSession(scope = scope, settings = prefs, pollIntervalMs = 60_000)
            },
            preferences = prefs
        )

    @Test
    fun defaultsToSystem_whenNothingStored() {
        val prefs = InMemoryAppPreferencesStore()
        val vm = viewModel(prefs)
        assertEquals(AppearanceMode.SYSTEM, vm.appearance.value)
        vm.clearForTest()
    }

    @Test
    fun selection_isAppliedAndPersisted() {
        val prefs = InMemoryAppPreferencesStore()
        val vm = viewModel(prefs)
        vm.setAppearance(AppearanceMode.DARK)
        assertEquals(AppearanceMode.DARK, vm.appearance.value)
        assertEquals("dark", prefs.getString(AppPreferencesStore.KEY_APPEARANCE))
        vm.clearForTest()

        // A fresh ViewModel (fresh process, same store) restores the persisted choice.
        val vm2 = viewModel(prefs)
        assertEquals(AppearanceMode.DARK, vm2.appearance.value)
        vm2.clearForTest()
    }

    @Test
    fun lightAndSystem_roundTripToo() {
        val prefs = InMemoryAppPreferencesStore()
        val vm = viewModel(prefs)
        vm.setAppearance(AppearanceMode.LIGHT)
        assertEquals("light", prefs.getString(AppPreferencesStore.KEY_APPEARANCE))
        vm.setAppearance(AppearanceMode.SYSTEM)
        assertEquals("system", prefs.getString(AppPreferencesStore.KEY_APPEARANCE))
        vm.clearForTest()
    }

    @Test
    fun corruptStoredValue_fallsBackToSystem() {
        val prefs = InMemoryAppPreferencesStore()
        prefs.putString(AppPreferencesStore.KEY_APPEARANCE, "hotpink")
        val vm = viewModel(prefs)
        assertEquals(AppearanceMode.SYSTEM, vm.appearance.value)
        vm.clearForTest()
    }

    @Test
    fun appearance_neverTouchesSensitiveConnectionKeys() {
        val prefs = InMemoryAppPreferencesStore()
        val vm = viewModel(prefs)
        vm.setAppearance(AppearanceMode.DARK)
        vm.clearForTest()

        // Stale sensitive keys stay unused.
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_SYSTEM_CODE))
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_REMEMBER_SYSTEM_CODE))
        assertNull(prefs.getString(AppPreferencesStore.STALE_KEY_LAST_PASSWORD))

        // The only key written is the appearance key, and it stores no secrets.
        val written = prefs.snapshot()
        assertEquals(setOf(AppPreferencesStore.KEY_APPEARANCE), written.keys)
        assertTrue(written.values.all { it in listOf("system", "light", "dark") })
    }
}
