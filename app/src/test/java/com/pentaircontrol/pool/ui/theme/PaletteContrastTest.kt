package com.pentaircontrol.pool.ui.theme

import com.pentaircontrol.pool.ui.theme.WestCurrentPalette.contrastRatio
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Basic WCAG-style contrast relationships for the WestCurrent palette in both
 * appearances. Body-text pairs must reach 4.5:1; large text / icon accents 3:1.
 */
class PaletteContrastTest {

    private fun assertContrast(minimum: Double, fg: Long, bg: Long, label: String) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast $ratio should be >= $minimum",
            ratio >= minimum
        )
    }

    // ——— Dark appearance ———

    @Test
    fun dark_primaryText_readableOnAllSurfaces() {
        val p = WestCurrentPalette.Dark
        assertContrast(7.0, p.textPrimary, p.background, "dark text/background")
        assertContrast(4.5, p.textPrimary, p.surface, "dark text/surface")
        assertContrast(4.5, p.textPrimary, p.surfaceRaised, "dark text/surfaceRaised")
        assertContrast(4.5, p.textPrimary, p.surfaceHighest, "dark text/surfaceHighest")
    }

    @Test
    fun dark_secondaryText_readableOnSurfaces() {
        val p = WestCurrentPalette.Dark
        assertContrast(4.5, p.textSecondary, p.background, "dark secondary/background")
        assertContrast(4.5, p.textSecondary, p.surface, "dark secondary/surface")
        assertContrast(4.5, p.textSecondary, p.surfaceRaised, "dark secondary/surfaceRaised")
    }

    @Test
    fun dark_primaryButton_readable() {
        val p = WestCurrentPalette.Dark
        assertContrast(4.5, p.onPrimary, p.primary, "dark onPrimary/primary")
        assertContrast(3.0, p.primary, p.background, "dark primary accent/background")
    }

    @Test
    fun dark_statusColors_readableAsTextOnSurfaces() {
        val p = WestCurrentPalette.Dark
        val statuses = mapOf(
            "connected" to p.connected,
            "pending" to p.pending,
            "stale" to p.stale,
            "sentUnverified" to p.sentUnverified,
            "failed" to p.failed,
            "heating" to p.heating,
            "warning" to p.warning
        )
        statuses.forEach { (name, color) ->
            assertContrast(4.5, color, p.surface, "dark $name/surface")
            assertContrast(3.0, color, p.surfaceRaised, "dark $name/surfaceRaised")
        }
    }

    @Test
    fun dark_backgroundIsNotPureBlack_andSurfacesLayerDistinctly() {
        val p = WestCurrentPalette.Dark
        assertTrue("background must not be pure black", p.background != 0xFF000000)
        // Each layer should be measurably lighter than the one below it.
        assertTrue(contrastRatio(p.surface, p.background) > 1.05)
        assertTrue(contrastRatio(p.surfaceRaised, p.surface) > 1.05)
        assertTrue(contrastRatio(p.surfaceHighest, p.surfaceRaised) > 1.05)
    }

    // ——— Light appearance ———

    @Test
    fun light_primaryText_readableOnAllSurfaces() {
        val p = WestCurrentPalette.Light
        assertContrast(7.0, p.textPrimary, p.background, "light text/background")
        assertContrast(7.0, p.textPrimary, p.surface, "light text/surface")
        assertContrast(4.5, p.textPrimary, p.surfaceRaised, "light text/surfaceRaised")
        assertContrast(4.5, p.textPrimary, p.surfaceHighest, "light text/surfaceHighest")
    }

    @Test
    fun light_secondaryText_readableOnSurfaces() {
        val p = WestCurrentPalette.Light
        assertContrast(4.5, p.textSecondary, p.background, "light secondary/background")
        assertContrast(4.5, p.textSecondary, p.surface, "light secondary/surface")
        assertContrast(4.5, p.textSecondary, p.surfaceRaised, "light secondary/surfaceRaised")
    }

    @Test
    fun light_primaryButton_readable() {
        val p = WestCurrentPalette.Light
        assertContrast(4.5, p.onPrimary, p.primary, "light onPrimary/primary")
        assertContrast(3.0, p.primary, p.background, "light primary accent/background")
    }

    @Test
    fun light_statusColors_readableAsTextOnSurfaces() {
        val p = WestCurrentPalette.Light
        val statuses = mapOf(
            "connected" to p.connected,
            "pending" to p.pending,
            "stale" to p.stale,
            "sentUnverified" to p.sentUnverified,
            "failed" to p.failed,
            "heating" to p.heating,
            "warning" to p.warning
        )
        statuses.forEach { (name, color) ->
            assertContrast(4.5, color, p.surface, "light $name/surface")
            assertContrast(3.0, color, p.surfaceRaised, "light $name/surfaceRaised")
        }
    }

    // ——— Alpha-tinted containers (badges, pills, banners) ———
    // The UI draws status text in its own color on a 12–16% tint of that color.
    // These asserts mirror that exact composite so the palette can't regress.

    @Test
    fun dark_statusText_readableOnOwnTintContainers() {
        val p = WestCurrentPalette.Dark
        val statuses = mapOf(
            "connected" to p.connected,
            "pending" to p.pending,
            "stale" to p.stale,
            "sentUnverified" to p.sentUnverified,
            "failed" to p.failed,
            "heating" to p.heating,
            "warning" to p.warning
        )
        listOf(p.surface, p.surfaceRaised).forEach { base ->
            statuses.forEach { (name, color) ->
                val tinted = WestCurrentPalette.blendOver(color, 0.16, base)
                assertContrast(4.5, color, tinted, "dark $name on own 16% tint over $base")
            }
        }
    }

    @Test
    fun light_statusText_readableOnOwnTintContainers() {
        val p = WestCurrentPalette.Light
        val statuses = mapOf(
            "connected" to p.connected,
            "pending" to p.pending,
            "stale" to p.stale,
            "sentUnverified" to p.sentUnverified,
            "failed" to p.failed,
            "heating" to p.heating,
            "warning" to p.warning
        )
        listOf(p.surface, p.surfaceRaised, p.background).forEach { base ->
            statuses.forEach { (name, color) ->
                val tinted = WestCurrentPalette.blendOver(color, 0.16, base)
                assertContrast(4.5, color, tinted, "light $name on own 16% tint over $base")
            }
        }
    }

    @Test
    fun light_connectedText_readableOnPrimaryTintedCircuitRow() {
        val p = WestCurrentPalette.Light
        // CircuitRow "On" state: connected-colored text over primary at 12% on surfaceVariant.
        val container = WestCurrentPalette.blendOver(p.primary, 0.12, p.surfaceRaised)
        assertContrast(4.5, p.connected, container, "light connected on primary-tinted row")
    }
}
