package com.pentaircontrol.pool.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.SafetyPolicy
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.ui.components.EmptyState
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/**
 * Heat tab. Adjusting the target is local until the user taps Apply — nothing is
 * sent while stepping. The reported target stays visible so pending vs. reported
 * is never ambiguous. Safety validation (including elevated-spa confirmation)
 * still happens downstream in SafetyPolicy, unchanged.
 */
@Composable
fun HeatScreen(
    site: SiteSnapshot,
    controlsEnabled: Boolean,
    pendingBodyIds: Set<BodyId>,
    onSetPoint: (BodyId, Temperature) -> Unit,
    onHeatMode: (BodyId, HeatMode) -> Unit,
    onConfirmUnit: (TemperatureUnit) -> Unit,
    canRememberUnit: Boolean = true
) {
    val heatBodies = site.bodies.filter {
        it.supportsHeat && it.id in site.capabilities.heatCapableBodies
    }
    val unitKnown = site.temperatureUnit != TemperatureUnit.UNKNOWN
    val heatEnabled = controlsEnabled && unitKnown

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!controlsEnabled) {
            Text(
                "Controls are paused because the connection isn't live. " +
                    "The last known heat settings are shown.",
                color = WestCurrentTheme.status.stale,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        if (!unitKnown) {
            TemperatureUnitCard(onConfirmUnit, canRemember = canRememberUnit)
        }

        if (heatBodies.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Thermostat,
                title = "No heating available",
                body = "This system doesn't report any water that can be heated."
            )
        } else {
            heatBodies.forEach { body ->
                BodyHeatCard(
                    body = body,
                    siteUnit = site.temperatureUnit,
                    enabled = heatEnabled && body.id !in pendingBodyIds,
                    pending = body.id in pendingBodyIds,
                    onSetPoint = { onSetPoint(body.id, it) },
                    onHeatMode = { onHeatMode(body.id, it) }
                )
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

/**
 * Friendly session unit confirmation — never framed as a technical fault.
 * [canRemember] is false when the controller hasn't provided an identity, in
 * which case the choice is honest about applying to this session only.
 */
@Composable
fun TemperatureUnitCard(
    onConfirmUnit: (TemperatureUnit) -> Unit,
    canRemember: Boolean = true
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Which scale does your system use?", style = MaterialTheme.typography.titleMedium)
            Text(
                "Your pool system didn't say whether it measures in Fahrenheit or Celsius. " +
                    "To keep heat changes safe, WestCurrent won't guess — please confirm " +
                    "the scale shown on your pool equipment.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { onConfirmUnit(TemperatureUnit.FAHRENHEIT) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) { Text("Fahrenheit (°F)") }
                OutlinedButton(
                    onClick = { onConfirmUnit(TemperatureUnit.CELSIUS) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) { Text("Celsius (°C)") }
            }
            Text(
                if (canRemember) {
                    "WestCurrent remembers your choice for this pool controller only."
                } else {
                    "This controller didn't provide an ID, so your choice applies to " +
                        "this session only and will be asked again next time."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BodyHeatCard(
    body: BodyState,
    siteUnit: TemperatureUnit,
    enabled: Boolean,
    pending: Boolean,
    onSetPoint: (Temperature) -> Unit,
    onHeatMode: (HeatMode) -> Unit
) {
    val isSpa = body.kind == BodyKind.SPA
    val accent = if (isSpa) WestCurrentTheme.status.heating else MaterialTheme.colorScheme.primary
    val unit = body.heatSetPoint?.unit
        ?: body.currentTemp?.unit
        ?: siteUnit
    val reported = body.heatSetPoint
    val limits = SafetyPolicy.limitsFor(body.kind, unit)
    val comfortableDefault = (if (unit == TemperatureUnit.CELSIUS) 27 else 80)
        .let { d -> limits?.let { d.coerceIn(it.min, it.max) } ?: d }
    val startValue = reported?.value ?: comfortableDefault

    // Local draft — stepping never sends a command. Resets when the reported
    // target changes; survives rotation and process death.
    var draft by rememberSaveable(body.id.value, reported?.value, reported?.unit) {
        mutableIntStateOf(startValue)
    }
    val dirty = reported == null || draft != reported.value

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    body.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                if (body.heatActive) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .background(
                                WestCurrentTheme.status.heating.copy(alpha = 0.16f),
                                RoundedCornerShape(50)
                            )
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .semantics(mergeDescendants = true) {}
                    ) {
                        Icon(
                            Icons.Filled.LocalFireDepartment,
                            contentDescription = null,
                            tint = WestCurrentTheme.status.heating,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Heating now",
                            modifier = Modifier.padding(start = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = WestCurrentTheme.status.heating
                        )
                    }
                }
            }

            Row(modifier = Modifier.padding(top = 10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Water now",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        body.currentTemp?.format() ?: "—",
                        style = MaterialTheme.typography.headlineMedium,
                        color = accent
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "Current target",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        reported?.format() ?: "Not set",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Text(
                "New target",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 14.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                FilledIconButton(
                    onClick = { draft -= 1 },
                    enabled = enabled && (limits == null || draft > limits.min),
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                ) {
                    Icon(Icons.Filled.Remove, contentDescription = "Lower target temperature")
                }
                Text(
                    Temperature(draft, unit).format(),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (dirty) accent else MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        // Announce stepper changes to screen readers as they happen.
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = "New target " + Temperature(draft, unit).format()
                        }
                )
                FilledIconButton(
                    onClick = { draft += 1 },
                    enabled = enabled && (limits == null || draft < limits.max),
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Raise target temperature")
                }
            }
            if (limits != null) {
                Text(
                    "Allowed range ${limits.min}–${limits.max}${if (unit == TemperatureUnit.CELSIUS) "°C" else "°F"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AnimatedVisibility(visible = dirty || pending) {
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { onSetPoint(Temperature(draft, unit)) },
                        enabled = enabled && dirty && unit != TemperatureUnit.UNKNOWN,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (pending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Waiting for equipment…")
                        } else {
                            Text(
                                "Set to ${Temperature(draft, unit).format()}",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (!pending && reported != null && dirty) {
                        TextButton(onClick = { draft = reported.value }) {
                            Text("Cancel")
                        }
                    }
                }
            }

            Text(
                "Heat source",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                listOf(HeatMode.OFF, HeatMode.HEATER).forEach { mode ->
                    FilterChip(
                        selected = body.heatMode == mode,
                        onClick = { onHeatMode(mode) },
                        enabled = enabled,
                        label = { Text(mode.label) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            ) {
                listOf(HeatMode.SOLAR, HeatMode.SOLAR_PREFERRED).forEach { mode ->
                    FilterChip(
                        selected = body.heatMode == mode,
                        onClick = { onHeatMode(mode) },
                        enabled = enabled,
                        label = { Text(mode.label) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    )
                }
            }
        }
    }
}
