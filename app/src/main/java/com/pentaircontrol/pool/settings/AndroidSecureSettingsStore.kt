package com.pentaircontrol.pool.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Android-backed settings store.
 *
 * Phase 1 uses private SharedPreferences for last system code.
 * EncryptedSharedPreferences can replace this implementation later without
 * changing call sites (same [SecureSettingsStore] interface).
 *
 * Note: values are app-private; not world-readable. Not a password vault.
 */
class AndroidSecureSettingsStore(context: Context) : SecureSettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(
            "westcurrent_secure_prefs",
            Context.MODE_PRIVATE
        )

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String?) {
        prefs.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}
