package com.pentaircontrol.pool.ui.theme

/**
 * User-facing appearance choice. Pure Kotlin (no Android/Compose imports) so
 * resolution and persistence round-trips are verifiable in plain unit tests.
 *
 * SYSTEM follows the device light/dark setting while keeping the WestCurrent
 * palette — it never swaps the brand for dynamic system colors.
 */
enum class AppearanceMode(val storageValue: String, val displayName: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    /** Whether the dark WestCurrent theme should be used given the device setting. */
    fun resolveDark(systemInDarkTheme: Boolean): Boolean = when (this) {
        SYSTEM -> systemInDarkTheme
        LIGHT -> false
        DARK -> true
    }

    companion object {
        /** Parse a persisted value; anything unrecognized falls back to SYSTEM. */
        fun fromStorage(value: String?): AppearanceMode =
            entries.firstOrNull { it.storageValue == value } ?: SYSTEM
    }
}
