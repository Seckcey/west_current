package com.pentaircontrol.pool.settings

/**
 * Secure settings abstraction for Phase 1.
 *
 * Production path: [AndroidSecureSettingsStore] uses EncryptedSharedPreferences when available.
 * Tests: [InMemorySecureSettingsStore].
 *
 * Stores only non-equipment-control secrets such as last system code preference.
 * Passwords are stored only when the user opts in (future); Phase 1 stores system code only.
 */
interface SecureSettingsStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun remove(key: String)

    companion object {
        const val KEY_LAST_SYSTEM_CODE = "westcurrent.last_system_code"
        const val KEY_REMEMBER_SYSTEM_CODE = "westcurrent.remember_system_code"
    }
}

class InMemorySecureSettingsStore : SecureSettingsStore {
    private val map = linkedMapOf<String, String>()

    override fun getString(key: String): String? = map[key]

    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}
