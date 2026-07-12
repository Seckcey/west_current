package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolTeal
import com.pentaircontrol.pool.ui.theme.PoolWarm

@Composable
fun HeatScreen(
    site: SiteSnapshot,
    controlsEnabled: Boolean,
    onSetPoint: (BodyId, Temperature) -> Unit,
    onHeatMode: (BodyId, HeatMode) -> Unit,
    onConfirmUnit: (TemperatureUnit) -> Unit = {}
) {
    val heatBodies = site.bodies.filter { it.supportsHeat }
    val unitKnown = site.temperatureUnit != TemperatureUnit.UNKNOWN
    val heatEnabled = controlsEnabled && unitKnown

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!controlsEnabled) {
            Text(
                "Controls paused — showing last known heat state.",
                color = PoolWarm,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (!unitKnown) {
            Card(
                colors = CardDefaults.cardColors(containerColor = PoolCard),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Confirm temperature unit",
                        fontWeight = FontWeight.Bold,
                        color = PoolWarm
                    )
                    Text(
                        "This controller did not report °F or °C. Choose the scale used by your " +
                            "equipment for this session. WestCurrent will not guess from locale or values.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onConfirmUnit(TemperatureUnit.FAHRENHEIT) }) {
                            Text("Use °F")
                        }
                        OutlinedButton(onClick = { onConfirmUnit(TemperatureUnit.CELSIUS) }) {
                            Text("Use °C")
                        }
                    }
                }
            }
        }
        if (heatBodies.isEmpty()) {
            Text(
                "No heat-capable bodies on this system.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            heatBodies.forEach { body ->
                BodyHeatCard(
                    body = body,
                    accent = if (body.kind.name == "SPA") PoolWarm else PoolAccent,
                    enabled = heatEnabled &&
                        body.id in site.capabilities.heatCapableBodies,
                    onSetPoint = { onSetPoint(body.id, it) },
                    onHeatMode = { onHeatMode(body.id, it) }
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BodyHeatCard(
    body: BodyState,
    accent: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
    onSetPoint: (Temperature) -> Unit,
    onHeatMode: (HeatMode) -> Unit
) {
    val setPoint = body.heatSetPoint
        ?: Temperature(80, body.currentTemp?.unit ?: TemperatureUnit.UNKNOWN)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = PoolCard)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    body.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
                Spacer(Modifier.weight(1f))
                if (body.heatActive) {
                    Text("HEATING", color = PoolWarm, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            Text(
                "Current ${body.currentTemp?.format() ?: "—"} · reported setpoint ${setPoint.format()}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
            )

            Text("Set point", style = MaterialTheme.typography.labelLarge)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                IconButton(
                    onClick = {
                        onSetPoint(setPoint.copy(value = setPoint.value - 1))
                    },
                    enabled = enabled,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = PoolDeep)
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease")
                }
                Text(
                    setPoint.format(),
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                IconButton(
                    onClick = {
                        onSetPoint(setPoint.copy(value = setPoint.value + 1))
                    },
                    enabled = enabled,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = PoolDeep)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Increase")
                }
            }

            Text(
                "Heat mode",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 8.dp, bottom = 6.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(HeatMode.OFF, HeatMode.HEATER).forEach { mode ->
                        FilterChip(
                            selected = body.heatMode == mode,
                            onClick = { onHeatMode(mode) },
                            enabled = enabled,
                            label = { Text(mode.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PoolTeal,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(HeatMode.SOLAR, HeatMode.SOLAR_PREFERRED).forEach { mode ->
                        FilterChip(
                            selected = body.heatMode == mode,
                            onClick = { onHeatMode(mode) },
                            enabled = enabled,
                            label = { Text(mode.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PoolTeal,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                            )
                        )
                    }
                }
            }
        }
    }
}
