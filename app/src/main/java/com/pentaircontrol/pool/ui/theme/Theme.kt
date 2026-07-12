package com.pentaircontrol.pool.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

/**
 * Semantic status colors for the current appearance. Read via [WestCurrentTheme.status]
 * inside themed content. Color never carries meaning alone — pair with a label or icon.
 */
@Immutable
data class WestCurrentStatusColors(
    val connected: Color,
    val confirmed: Color,
    val pending: Color,
    val reconnecting: Color,
    val stale: Color,
    val sentUnverified: Color,
    val failed: Color,
    val heating: Color,
    val warning: Color
)

private fun c(argb: Long) = Color(argb.toInt())

private val DarkStatusColors = WestCurrentStatusColors(
    connected = c(WestCurrentPalette.Dark.connected),
    confirmed = c(WestCurrentPalette.Dark.confirmed),
    pending = c(WestCurrentPalette.Dark.pending),
    reconnecting = c(WestCurrentPalette.Dark.reconnecting),
    stale = c(WestCurrentPalette.Dark.stale),
    sentUnverified = c(WestCurrentPalette.Dark.sentUnverified),
    failed = c(WestCurrentPalette.Dark.failed),
    heating = c(WestCurrentPalette.Dark.heating),
    warning = c(WestCurrentPalette.Dark.warning)
)

private val LightStatusColors = WestCurrentStatusColors(
    connected = c(WestCurrentPalette.Light.connected),
    confirmed = c(WestCurrentPalette.Light.confirmed),
    pending = c(WestCurrentPalette.Light.pending),
    reconnecting = c(WestCurrentPalette.Light.reconnecting),
    stale = c(WestCurrentPalette.Light.stale),
    sentUnverified = c(WestCurrentPalette.Light.sentUnverified),
    failed = c(WestCurrentPalette.Light.failed),
    heating = c(WestCurrentPalette.Light.heating),
    warning = c(WestCurrentPalette.Light.warning)
)

private val LocalStatusColors = staticCompositionLocalOf { DarkStatusColors }

private val DarkColors = darkColorScheme(
    primary = c(WestCurrentPalette.Dark.primary),
    onPrimary = c(WestCurrentPalette.Dark.onPrimary),
    primaryContainer = c(WestCurrentPalette.Dark.surfaceHighest),
    onPrimaryContainer = c(WestCurrentPalette.Dark.textPrimary),
    secondary = c(WestCurrentPalette.Dark.secondary),
    onSecondary = c(WestCurrentPalette.Dark.onSecondary),
    secondaryContainer = c(WestCurrentPalette.Dark.surfaceHighest),
    onSecondaryContainer = c(WestCurrentPalette.Dark.textPrimary),
    tertiary = c(WestCurrentPalette.Dark.heating),
    onTertiary = c(WestCurrentPalette.Dark.onPrimary),
    background = c(WestCurrentPalette.Dark.background),
    onBackground = c(WestCurrentPalette.Dark.textPrimary),
    surface = c(WestCurrentPalette.Dark.surface),
    onSurface = c(WestCurrentPalette.Dark.textPrimary),
    surfaceVariant = c(WestCurrentPalette.Dark.surfaceRaised),
    onSurfaceVariant = c(WestCurrentPalette.Dark.textSecondary),
    surfaceContainer = c(WestCurrentPalette.Dark.surface),
    surfaceContainerHigh = c(WestCurrentPalette.Dark.surfaceRaised),
    surfaceContainerHighest = c(WestCurrentPalette.Dark.surfaceHighest),
    error = c(WestCurrentPalette.Dark.failed),
    onError = c(WestCurrentPalette.Dark.onPrimary),
    errorContainer = Color(0xFF5C2B27),
    onErrorContainer = Color(0xFFFFDAD5),
    outline = c(WestCurrentPalette.Dark.outline),
    outlineVariant = Color(0xFF2A4557)
)

private val LightColors = lightColorScheme(
    primary = c(WestCurrentPalette.Light.primary),
    onPrimary = c(WestCurrentPalette.Light.onPrimary),
    primaryContainer = Color(0xFFCDE9F2),
    onPrimaryContainer = c(WestCurrentPalette.Light.textPrimary),
    secondary = c(WestCurrentPalette.Light.secondary),
    onSecondary = c(WestCurrentPalette.Light.onSecondary),
    secondaryContainer = Color(0xFFD3EDE4),
    onSecondaryContainer = c(WestCurrentPalette.Light.textPrimary),
    tertiary = c(WestCurrentPalette.Light.heating),
    onTertiary = Color.White,
    background = c(WestCurrentPalette.Light.background),
    onBackground = c(WestCurrentPalette.Light.textPrimary),
    surface = c(WestCurrentPalette.Light.surface),
    onSurface = c(WestCurrentPalette.Light.textPrimary),
    surfaceVariant = c(WestCurrentPalette.Light.surfaceRaised),
    onSurfaceVariant = c(WestCurrentPalette.Light.textSecondary),
    surfaceContainer = c(WestCurrentPalette.Light.surfaceRaised),
    surfaceContainerHigh = c(WestCurrentPalette.Light.surfaceRaised),
    surfaceContainerHighest = c(WestCurrentPalette.Light.surfaceHighest),
    error = c(WestCurrentPalette.Light.failed),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    outline = c(WestCurrentPalette.Light.outline),
    outlineVariant = Color(0xFFC6D5DC)
)

private val WestCurrentTypography = Typography().let { base ->
    base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    )
}

/** Accessors for WestCurrent-specific theme values inside themed content. */
object WestCurrentTheme {
    val status: WestCurrentStatusColors
        @Composable get() = LocalStatusColors.current
}

/**
 * WestCurrent app theme. [appearance] chooses Light, Dark, or following the device
 * setting — the brand palette is preserved in every mode (no dynamic system colors).
 */
@Composable
fun WestCurrentTheme(
    appearance: AppearanceMode = AppearanceMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = appearance.resolveDark(isSystemInDarkTheme())
    CompositionLocalProvider(
        LocalStatusColors provides if (darkTheme) DarkStatusColors else LightStatusColors
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = WestCurrentTypography,
            content = content
        )
    }
}
