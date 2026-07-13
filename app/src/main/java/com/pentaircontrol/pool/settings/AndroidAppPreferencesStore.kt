package com.pentaircontrol.pool.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Android app-private SharedPreferences store.
 *
 * **Not encrypted.** MODE_PRIVATE only prevents other apps from reading the file;
 * it does not encrypt contents at rest.
 *
 * On construction, clears stale system-code preference keys from earlier builds.
 */
class AndroidAppPreferencesStore(context: Context) : AppPreferencesStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(
            "westcurrent_app_prefs",
            Context.MODE_PRIVATE
        )

    init {
        clearSensitiveConnectionKeys()
        // Idempotent: purge legacy target-derived temperature-unit keys (Phase 1.5.1).
        migrateLegacyControllerTempUnitKeys()
    }

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String?) {
        prefs.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun removeByPrefix(prefix: String) {
        if (prefix.length < AppPreferencesStore.MIN_REMOVE_PREFIX_LENGTH) return
        val matching = prefs.all.keys.filter { it.startsWith(prefix) }
        if (matching.isEmpty()) return
        prefs.edit().apply {
            matching.forEach { remove(it) }
        }.apply()
    }
}

/** @deprecated Use [AndroidAppPreferencesStore]. */
typealias AndroidSecureSettingsStore = AndroidAppPreferencesStore
