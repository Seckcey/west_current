package com.pentaircontrol.pool.settings

/**
 * App-private preference store. **Not encrypted.**
 *
 * Values are stored in MODE_PRIVATE SharedPreferences on Android (or in-memory for tests).
 * That is process/user sandbox isolation, not encryption at rest.
 *
 * Phase 1.1: optional last system code only when the user opts in.
 * Passwords must never be stored here.
 *
 * Follow-up before release: Keystore-backed encryption for any remembered identifiers.
 */
interface AppPreferencesStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun remove(key: String)

    companion object {
        const val KEY_LAST_SYSTEM_CODE = "westcurrent.last_system_code"
        const val KEY_REMEMBER_SYSTEM_CODE = "westcurrent.remember_system_code"
    }
}

class InMemoryAppPreferencesStore : AppPreferencesStore {
    private val map = linkedMapOf<String, String>()

    override fun getString(key: String): String? = map[key]

    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

/** @deprecated Use [AppPreferencesStore] / [InMemoryAppPreferencesStore]. */
typealias SecureSettingsStore = AppPreferencesStore

/** @deprecated Use [InMemoryAppPreferencesStore]. */
typealias InMemorySecureSettingsStore = InMemoryAppPreferencesStore
