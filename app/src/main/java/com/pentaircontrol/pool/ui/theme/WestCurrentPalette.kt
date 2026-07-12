package com.pentaircontrol.pool.ui.theme

/**
 * WestCurrent brand palette — Southern California coast: deep ocean, clean pool water,
 * warm sunset accents. Pure Kotlin (ARGB Long values, no Android/Compose imports) so
 * contrast relationships are verifiable in plain unit tests.
 *
 * Semantic status colors exist in both modes and are never the sole carrier of meaning
 * in the UI — every status also has a text label and/or icon.
 */
object WestCurrentPalette {

    /** Dark appearance: deep ocean navy, layered surfaces, water-blue accents. */
    object Dark {
        const val background = 0xFF0B1B26      // deep ocean navy (not pure black)
        const val surface = 0xFF13293A         // first raised layer
        const val surfaceRaised = 0xFF1B3A50   // cards
        const val surfaceHighest = 0xFF24485F  // chips / emphasized containers
        const val textPrimary = 0xFFEAF4F8
        const val textSecondary = 0xFFA8C4D0
        const val primary = 0xFF4FC3DD         // clean pool-water blue
        const val onPrimary = 0xFF06222E
        const val secondary = 0xFF6FD5C5       // coastal teal
        const val onSecondary = 0xFF06222E
        const val outline = 0xFF3A5A6E

        // Semantic status colors (foregrounds; containers use low-alpha tints of these).
        // Values are chosen to keep >= 4.5:1 even on their own 16%-alpha tint containers.
        const val connected = 0xFF74D6A8       // sea-glass green
        const val confirmed = 0xFF74D6A8
        const val pending = 0xFF7CC7E8         // in-progress water blue
        const val reconnecting = 0xFFF4C05C    // caution amber
        const val stale = 0xFFF4C05C
        const val sentUnverified = 0xFFC5B3F2  // dusk violet — distinct from confirmed
        const val failed = 0xFFF7B0AA          // coral red
        const val heating = 0xFFF7B26E         // sunset amber
        const val warning = 0xFFF4C05C
    }

    /** Light appearance: warm sand-tinted white, coastal gray surfaces, navy text. */
    object Light {
        const val background = 0xFFF7F5F0      // warm white with a sand tint
        const val surface = 0xFFFFFFFF
        const val surfaceRaised = 0xFFEDF2F4   // coastal gray
        const val surfaceHighest = 0xFFE1EAEE
        const val textPrimary = 0xFF102A3A     // dark navy
        const val textSecondary = 0xFF48626F
        const val primary = 0xFF0E6B85         // restrained deep water blue
        const val onPrimary = 0xFFFFFFFF
        const val secondary = 0xFF13755F       // deep coastal teal
        const val onSecondary = 0xFFFFFFFF
        const val outline = 0xFFA9BEC8

        // Dark enough to stay readable on their own 16%-alpha tint containers.
        const val connected = 0xFF166341
        const val confirmed = 0xFF166341
        const val pending = 0xFF0B5A70
        const val reconnecting = 0xFF6B4600
        const val stale = 0xFF6B4600
        const val sentUnverified = 0xFF5B4693
        const val failed = 0xFF9C201A
        const val heating = 0xFF8A4109
        const val warning = 0xFF6B4600
    }

    /**
     * Composite [fg] at [alpha] over opaque [bg] per sRGB channel — matches how the UI
     * builds status-tinted containers (color.copy(alpha = …) over a surface).
     */
    fun blendOver(fg: Long, alpha: Double, bg: Long): Long {
        fun ch(shift: Int): Long {
            val f = (fg shr shift) and 0xFF
            val b = (bg shr shift) and 0xFF
            return Math.round(alpha * f + (1 - alpha) * b)
        }
        return 0xFF000000L or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * WCAG relative-luminance contrast ratio between two opaque ARGB colors.
     * Used by unit tests to keep the palette honest as it evolves.
     */
    fun contrastRatio(argbA: Long, argbB: Long): Double {
        val la = relativeLuminance(argbA)
        val lb = relativeLuminance(argbB)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF).toDouble() / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val r = channel(16)
        val g = channel(8)
        val b = channel(0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}
