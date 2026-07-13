package com.pentaircontrol.pool.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class AppearanceModeTest {

    @Test
    fun system_followsDeviceConfiguration() {
        assertEquals(true, AppearanceMode.SYSTEM.resolveDark(systemInDarkTheme = true))
        assertEquals(false, AppearanceMode.SYSTEM.resolveDark(systemInDarkTheme = false))
    }

    @Test
    fun light_isAlwaysLight_regardlessOfDevice() {
        assertEquals(false, AppearanceMode.LIGHT.resolveDark(systemInDarkTheme = true))
        assertEquals(false, AppearanceMode.LIGHT.resolveDark(systemInDarkTheme = false))
    }

    @Test
    fun dark_isAlwaysDark_regardlessOfDevice() {
        assertEquals(true, AppearanceMode.DARK.resolveDark(systemInDarkTheme = true))
        assertEquals(true, AppearanceMode.DARK.resolveDark(systemInDarkTheme = false))
    }

    @Test
    fun storageValues_roundTrip() {
        AppearanceMode.entries.forEach { mode ->
            assertEquals(mode, AppearanceMode.fromStorage(mode.storageValue))
        }
    }

    @Test
    fun unknownOrMissingStorage_fallsBackToSystem() {
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromStorage(null))
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromStorage(""))
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromStorage("neon"))
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromStorage("DARK")) // case-sensitive storage
    }
}
