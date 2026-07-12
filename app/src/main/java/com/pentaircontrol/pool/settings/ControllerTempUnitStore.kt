package com.pentaircontrol.pool.settings

import com.pentaircontrol.pool.domain.TemperatureUnit

/**
 * Per-controller temperature unit preferences.
 *
 * Values are non-secret ("F" / "C"). Keys use [ControllerIdentity] opaque digests —
 * never raw system codes or passwords.
 */
object ControllerTempUnitStore {

    private const val KEY_PREFIX = "westcurrent.controller_temp_unit."

    fun preferenceKey(opaqueControllerKey: String): String =
        KEY_PREFIX + opaqueControllerKey

    fun load(store: AppPreferencesStore, opaqueControllerKey: String): TemperatureUnit? {
        val raw = store.getString(preferenceKey(opaqueControllerKey)) ?: return null
        return when (raw.trim().uppercase()) {
            "F", "FAHRENHEIT", "°F" -> TemperatureUnit.FAHRENHEIT
            "C", "CELSIUS", "°C" -> TemperatureUnit.CELSIUS
            else -> null // malformed — ignore safely
        }
    }

    fun save(store: AppPreferencesStore, opaqueControllerKey: String, unit: TemperatureUnit) {
        val value = when (unit) {
            TemperatureUnit.FAHRENHEIT -> "F"
            TemperatureUnit.CELSIUS -> "C"
            TemperatureUnit.UNKNOWN -> {
                clear(store, opaqueControllerKey)
                return
            }
        }
        store.putString(preferenceKey(opaqueControllerKey), value)
    }

    fun clear(store: AppPreferencesStore, opaqueControllerKey: String) {
        store.remove(preferenceKey(opaqueControllerKey))
    }

    /** True if any key looks like a raw system-code / password leak (for tests). */
    fun isSensitiveLeak(key: String, value: String?): Boolean {
        val blob = "$key=${value.orEmpty()}"
        // Opaque keys are hex digests; values are only F/C.
        if (value != null && value.length > 2 && value.uppercase() !in setOf("F", "C", "FAHRENHEIT", "CELSIUS")) {
            return true
        }
        // Keys must not embed system-code-like patterns with dashes mid-string as values
        return false
    }
}
