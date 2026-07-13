package com.pentaircontrol.pool.settings

import com.pentaircontrol.pool.domain.TemperatureUnit
import java.security.MessageDigest

/**
 * Per-controller temperature unit preferences (v2).
 *
 * Keys are derived **only** from a controller-reported preference identity
 * (see ControllerPreferenceIdentityProvider) — e.g.
 * `pentair.screenlogic:controller:<unsigned-controller-id>` — hashed for key
 * length. System codes, passwords, IP addresses, ports, and connection targets
 * are never used as key material. Values are non-secret ("F" / "C").
 *
 * Writes are idempotent: [save] no-ops when the stored value already matches,
 * so polling or repeated confirmation never touches storage.
 */
object ControllerTempUnitStore {

    /** Legacy Phase 1.5 prefix whose keys were derived from connection targets. Purged. */
    const val LEGACY_KEY_PREFIX = AppPreferencesStore.LEGACY_KEY_PREFIX_CONTROLLER_TEMP_UNIT

    /** Current prefix for controller-ID-derived keys. */
    const val KEY_PREFIX = AppPreferencesStore.KEY_PREFIX_CONTROLLER_TEMP_UNIT_V2

    /** Preference key for a controller-reported identity (hashed only for key length). */
    fun preferenceKey(controllerIdentity: String): String =
        KEY_PREFIX + sha256Hex(controllerIdentity).take(32)

    fun load(store: AppPreferencesStore, controllerIdentity: String): TemperatureUnit? {
        val raw = store.getString(preferenceKey(controllerIdentity)) ?: return null
        return when (raw.trim().uppercase()) {
            "F" -> TemperatureUnit.FAHRENHEIT
            "C" -> TemperatureUnit.CELSIUS
            else -> null // malformed — ignore safely
        }
    }

    /**
     * Persist a user-confirmed fallback. No-ops when the stored value already
     * matches [unit]. [TemperatureUnit.UNKNOWN] clears the entry.
     */
    fun save(store: AppPreferencesStore, controllerIdentity: String, unit: TemperatureUnit) {
        if (unit == TemperatureUnit.UNKNOWN) {
            clear(store, controllerIdentity)
            return
        }
        if (load(store, controllerIdentity) == unit) return
        val value = if (unit == TemperatureUnit.CELSIUS) "C" else "F"
        store.putString(preferenceKey(controllerIdentity), value)
    }

    fun clear(store: AppPreferencesStore, controllerIdentity: String) {
        if (store.getString(preferenceKey(controllerIdentity)) == null) return
        store.remove(preferenceKey(controllerIdentity))
    }

    /**
     * One-time, idempotent purge of legacy Phase 1.5 keys that were derived from
     * connection targets (system-code / IP hashes). Safe to call repeatedly.
     */
    fun migrateLegacyKeys(store: AppPreferencesStore) {
        store.removeByPrefix(LEGACY_KEY_PREFIX)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { b -> "%02x".format(b) }
    }
}
