package com.pentaircontrol.pool.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val PoolDeep = Color(0xFF051C24)
val PoolMid = Color(0xFF0A4D68)
val PoolTeal = Color(0xFF088395)
val PoolAccent = Color(0xFF05BFDB)
val PoolAqua = Color(0xFF00FFCA)
val PoolWarm = Color(0xFFFF8C42)
val PoolCoral = Color(0xFFFF6B6B)
val PoolSurface = Color(0xFF0D2E3A)
val PoolCard = Color(0xFF113C4A)
val PoolOnDark = Color(0xFFE8F6F8)

private val DarkColors = darkColorScheme(
    primary = PoolAccent,
    onPrimary = PoolDeep,
    primaryContainer = PoolTeal,
    onPrimaryContainer = PoolOnDark,
    secondary = PoolAqua,
    onSecondary = PoolDeep,
    tertiary = PoolWarm,
    onTertiary = PoolDeep,
    background = PoolDeep,
    onBackground = PoolOnDark,
    surface = PoolSurface,
    onSurface = PoolOnDark,
    surfaceVariant = PoolCard,
    onSurfaceVariant = Color(0xFFB8D4DC),
    error = PoolCoral,
    onError = Color.White,
    outline = PoolTeal
)

private val LightColors = lightColorScheme(
    primary = PoolMid,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB8E8F0),
    onPrimaryContainer = PoolDeep,
    secondary = PoolTeal,
    onSecondary = Color.White,
    tertiary = PoolWarm,
    background = Color(0xFFF0FAFC),
    onBackground = PoolDeep,
    surface = Color.White,
    onSurface = PoolDeep,
    surfaceVariant = Color(0xFFE0F2F5),
    onSurfaceVariant = PoolMid,
    error = PoolCoral,
    outline = PoolTeal
)

@Composable
fun WestCurrentTheme(
    darkTheme: Boolean = true, // Coastal night vibe by default
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme || isSystemInDarkTheme()) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        typography = androidx.compose.material3.Typography(),
        content = content
    )
}

/** @deprecated Use [WestCurrentTheme] */
@Composable
fun PentairPoolTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) = WestCurrentTheme(darkTheme, content)
