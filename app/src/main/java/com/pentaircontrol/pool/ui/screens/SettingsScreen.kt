package com.pentaircontrol.pool.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.CircuitVisibility
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.domain.TemperatureUnitSource
import com.pentaircontrol.pool.ui.components.rememberNowMs
import com.pentaircontrol.pool.ui.presentation.lastUpdatedText
import com.pentaircontrol.pool.ui.presentation.summarizeConnection
import com.pentaircontrol.pool.ui.theme.AppearanceMode

/**
 * Settings: appearance, temperature units, connection info, about, and a clearly
 * separated Diagnostics section where technical detail is allowed to live.
 */
@Composable
fun SettingsScreen(
    appearance: AppearanceMode,
    onAppearanceSelected: (AppearanceMode) -> Unit,
    connection: ConnectionStatus,
    site: SiteSnapshot?,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit,
    onConfirmUnit: (TemperatureUnit) -> Unit,
    onForgetSavedUnit: () -> Unit = {},
    /** The manually saved fallback for the active controller, or null when none exists. */
    savedUnit: TemperatureUnit? = null,
    /** True when confirmations can be remembered (controller reported an identity). */
    canRememberUnit: Boolean = true,
    receipts: List<CommandReceipt>
) {
    val hasSavedUnit = savedUnit != null
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Appearance
        SettingsCard(title = "Appearance") {
            AppearanceMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .selectable(
                            selected = appearance == mode,
                            role = Role.RadioButton,
                            onClick = { onAppearanceSelected(mode) }
                        )
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = appearance == mode, onClick = null)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(mode.displayName, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            when (mode) {
                                AppearanceMode.SYSTEM -> "Follows your phone's light or dark setting"
                                AppearanceMode.LIGHT -> "Always use the light coastal look"
                                AppearanceMode.DARK -> "Always use the deep-water dark look"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Temperature units — controller-reported is authoritative
        SettingsCard(title = "Temperature") {
            when {
                site == null -> Text(
                    "Connect to a pool system to see temperature settings.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                site.temperatureUnitSource == TemperatureUnitSource.CONTROLLER &&
                    site.temperatureUnit != TemperatureUnit.UNKNOWN -> {
                    Text(
                        "Temperatures are shown in ${
                            if (site.temperatureUnit == TemperatureUnit.CELSIUS) "Celsius (°C)"
                            else "Fahrenheit (°F)"
                        }.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Reported by your pool controller.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    // Only offer Forget when a remembered fallback actually exists.
                    if (hasSavedUnit) {
                        TextButton(
                            onClick = onForgetSavedUnit,
                            modifier = Modifier.padding(top = 8.dp)
                        ) {
                            Text("Forget saved temperature scale")
                        }
                        Text(
                            "Removes only a remembered fallback for this controller. " +
                                "The scale reported by the equipment stays in use.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                site.temperatureUnitSource == TemperatureUnitSource.ADAPTER &&
                    site.temperatureUnit != TemperatureUnit.UNKNOWN -> {
                    Text(
                        "Simulator temperatures use ${
                            if (site.temperatureUnit == TemperatureUnit.CELSIUS) "Celsius (°C)"
                            else "Fahrenheit (°F)"
                        } for this profile.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                site.temperatureUnit == TemperatureUnit.UNKNOWN -> {
                    Text(
                        if (canRememberUnit) {
                            "Confirm °F or °C for this controller. WestCurrent saves your " +
                                "choice for this pool only (not your system code or password)."
                        } else {
                            "Confirm °F or °C to use for now. This controller didn't provide " +
                                "an ID, so the choice can't be remembered for it and applies " +
                                "to this session only."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    TemperatureUnitCard(onConfirmUnit, canRemember = canRememberUnit)
                }
                else -> {
                    // Saved / session fallback
                    Text(
                        "Temperatures for this controller are shown in ${
                            if (site.temperatureUnit == TemperatureUnit.CELSIUS) "Celsius (°C)"
                            else "Fahrenheit (°F)"
                        }.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        when {
                            // Only claim "remembered" when the stored value IS the shown one.
                            savedUnit == site.temperatureUnit -> "Remembered for this controller."
                            hasSavedUnit ->
                                "Confirmed for this session only. ${
                                    if (savedUnit == TemperatureUnit.CELSIUS) "Celsius (°C)"
                                    else "Fahrenheit (°F)"
                                } is what's remembered for this controller."
                            else -> "Confirmed for this session only."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Text(
                        "Change scale",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                    )
                    TemperatureUnitCard(onConfirmUnit, canRemember = canRememberUnit)
                    // Only offer Forget when a remembered fallback actually exists.
                    if (hasSavedUnit) {
                        TextButton(
                            onClick = onForgetSavedUnit,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text("Forget saved temperature scale")
                        }
                        Text(
                            "Removes only this controller's saved scale. " +
                                "You will be asked again next time unless the controller reports one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Connection
        val summary = summarizeConnection(connection, canRetry, hasLastKnownData = site != null)
        SettingsCard(title = "Connection") {
            Text(summary.headline, style = MaterialTheme.typography.titleSmall)
            summary.detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val nowMs by rememberNowMs()
            Text(
                lastUpdatedText(site?.asOfMs, nowMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 10.dp)
            ) {
                if (summary.showRetry) {
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) { Text("Retry connection") }
                }
                OutlinedButton(
                    onClick = onDisconnect,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) { Text("Disconnect") }
            }
        }

        // About
        SettingsCard(title = "About WestCurrent") {
            val context = LocalContext.current
            val versionName = remember(context) {
                runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull() ?: "—"
            }
            Text("WestCurrent by 8 West Ventures, LLC", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Calm, clear pool control. Version $versionName.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "System codes and passwords are never saved on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        // Diagnostics — the one place technical detail is allowed
        var showDiagnostics by rememberSaveable { mutableStateOf(false) }
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(role = Role.Button) { showDiagnostics = !showDiagnostics },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Technical details for troubleshooting",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        if (showDiagnostics) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (showDiagnostics) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AnimatedVisibility(visible = showDiagnostics) {
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        DiagnosticRow("Connection", summary.technicalDetail)
                        DiagnosticRow("Data source", site?.source?.name ?: "—")
                        DiagnosticRow("Controller", site?.controllerVersion ?: "—")
                        DiagnosticRow(
                            "Temperature unit",
                            site?.let { "${it.temperatureUnit.name} (${it.temperatureUnitSource.name})" } ?: "—"
                        )
                        DiagnosticRow(
                            "Bodies / circuits / programs",
                            site?.let {
                                "${it.bodies.size} / ${it.circuits.size} / ${it.lightPrograms.size}"
                            } ?: "—"
                        )
                        // Configured circuits — read-only metadata so duplicate or
                        // hidden circuits can be identified on real controllers.
                        if (site != null && site.circuits.isNotEmpty()) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            var showCircuits by rememberSaveable { mutableStateOf(false) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable(role = Role.Button) { showCircuits = !showCircuits },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Configured circuits (${site.circuits.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    if (showCircuits) Icons.Filled.ExpandLess
                                    else Icons.Filled.ExpandMore,
                                    contentDescription = if (showCircuits) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            AnimatedVisibility(visible = showCircuits) {
                                Column {
                                    site.circuits.forEach { c ->
                                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                            Text(
                                                c.displayName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                buildString {
                                                    append("id ${c.id.value}\n")
                                                    c.technicalDetail?.let { append("$it\n") }
                                                    append("configured name: ${c.configuredName ?: "—"}\n")
                                                    append("role ${c.role} · ${c.visibility}\n")
                                                    // Honest controllability: what commands would
                                                    // actually be accepted, not the raw flag.
                                                    val commandable = c.isControllable &&
                                                        c.id in site.capabilities.controllableCircuits
                                                    append(
                                                        "state ${if (c.isOn) "ON" else "OFF"} · " +
                                                            when {
                                                                commandable -> "controllable"
                                                                c.visibility ==
                                                                    CircuitVisibility.HIDDEN ->
                                                                    "hidden — commands rejected"
                                                                else -> "display only"
                                                            } +
                                                            if (c.hasDelay) " · delay active" else ""
                                                    )
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (receipts.isNotEmpty()) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Text(
                                "Recent commands",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                            receipts.sortedByDescending { it.updatedAtMs }.take(10).forEach { r ->
                                Text(
                                    "${r.lifecycle} · ${r.command.kind}" +
                                        (r.evidence?.let { " · $it" } ?: "") +
                                        (r.message?.let { " — $it" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            content()
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.6f)
        )
    }
}
