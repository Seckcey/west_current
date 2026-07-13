package com.pentaircontrol.pool.settings

/**
 * App-private preference store. **Not encrypted.**
 *
 * Values are stored in MODE_PRIVATE SharedPreferences on Android (or in-memory for tests).
 * That is process/user sandbox isolation, not encryption at rest.
 *
 * Phase 1.2: system codes and passwords are **never** persisted. Only non-sensitive display /
 * preference flags may live here. Connection targets and remote passwords remain in-process
 * memory for the session / bounded reconnect lifetime only.
 *
 * Follow-up (future security sprint): Keystore-backed protected storage if identifiers must
 * be remembered.
 */
interface AppPreferencesStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun remove(key: String)

    /**
     * Remove every key starting with [prefix]. Narrowly scoped maintenance operation
     * for migrating away from retired key families — it exposes no key or value
     * contents and must not be surfaced in production UI. No-ops on a blank or
     * suspiciously short prefix so a bug can never wipe unrelated preferences.
     */
    fun removeByPrefix(prefix: String)

    /**
     * Remove stale keys that previously stored system codes or remember-flags.
     * Safe to call repeatedly.
     */
    fun clearSensitiveConnectionKeys() {
        remove(STALE_KEY_LAST_SYSTEM_CODE)
        remove(STALE_KEY_REMEMBER_SYSTEM_CODE)
        remove(STALE_KEY_LAST_PASSWORD) // never should have existed; clear if present
    }

    /**
     * One-time, idempotent migration: purge legacy Phase 1.5 per-controller
     * temperature-unit keys whose digests were derived from connection targets
     * (system codes / IP:port). Current keys derive only from controller-reported
     * IDs under [KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2]. Safe to call repeatedly.
     */
    fun migrateLegacyControllerTempUnitKeys() {
        removeByPrefix(LEGACY_KEY_PREFIX_CONTROLLER_TEMP_UNIT)
    }

    companion object {
        /** Stale keys from Phase 1.0/1.1 — cleared and ignored. */
        const val STALE_KEY_LAST_SYSTEM_CODE = "westcurrent.last_system_code"
        const val STALE_KEY_REMEMBER_SYSTEM_CODE = "westcurrent.remember_system_code"
        const val STALE_KEY_LAST_PASSWORD = "westcurrent.last_password"

        /** Example non-sensitive preference key (display). */
        const val KEY_PREFER_SIMULATOR_HINT = "westcurrent.prefer_simulator_hint"

        /** Non-sensitive display preference: appearance choice ("system" | "light" | "dark"). */
        const val KEY_APPEARANCE = "westcurrent.appearance"

        /**
         * Legacy Phase 1.5 prefix — keys were digests of connection targets
         * (system code / IP:port). Never written anymore; actively removed by
         * [migrateLegacyControllerTempUnitKeys].
         */
        const val LEGACY_KEY_PREFIX_CONTROLLER_TEMP_UNIT = "westcurrent.controller_temp_unit."

        /**
         * Per-controller temperature unit keys (v2): prefix + digest of a
         * controller-reported identity only (see ControllerTempUnitStore).
         * Never derived from system codes, passwords, addresses, or ports.
         */
        const val KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2 = "westcurrent.controller_temp_unit_v2."

        /** Guard for [removeByPrefix]: prefixes shorter than this are ignored. */
        const val MIN_REMOVE_PREFIX_LENGTH = 12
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

    override fun removeByPrefix(prefix: String) {
        if (prefix.length < AppPreferencesStore.MIN_REMOVE_PREFIX_LENGTH) return
        map.keys.filter { it.startsWith(prefix) }.forEach { map.remove(it) }
    }

    /** Test helper: inspect raw map (including after stale clear). */
    fun snapshot(): Map<String, String> = map.toMap()
}

/** @deprecated Use [AppPreferencesStore] / [InMemoryAppPreferencesStore]. */
typealias SecureSettingsStore = AppPreferencesStore

/** @deprecated Use [InMemoryAppPreferencesStore]. */
typealias InMemorySecureSettingsStore = InMemoryAppPreferencesStore
