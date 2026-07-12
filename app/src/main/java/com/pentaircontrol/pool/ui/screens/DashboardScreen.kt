package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.HotTub
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolAqua
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolMid
import com.pentaircontrol.pool.ui.theme.PoolWarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(site: SiteSnapshot, connection: ConnectionStatus) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = PoolCard),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    "Connection: ${connection.displayLabel}",
                    fontWeight = FontWeight.SemiBold,
                    color = PoolAccent
                )
                Text(
                    "Last updated: ${formatTime(site.asOfMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (site.bodies.isEmpty()) {
            Text(
                "No water bodies reported for this system.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                site.bodies.take(2).forEach { body ->
                    val icon = when (body.kind) {
                        BodyKind.SPA -> Icons.Default.HotTub
                        else -> Icons.Default.Waves
                    }
                    val accent = if (body.kind == BodyKind.SPA) PoolWarm else PoolAccent
                    BodyCard(body, icon, accent, Modifier.weight(1f))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatChip(
                Icons.Default.Air,
                "Air",
                site.airTemp?.format() ?: "—",
                Modifier.weight(1f)
            )
            StatChip(
                Icons.Default.LocalFireDepartment,
                "Running",
                "${site.activeCircuitCount}",
                Modifier.weight(1f)
            )
        }

        val chem = site.chemistry
        if (chem.pH != null || chem.orp != null || chem.saltPpm != null) {
            Text(
                "Water chemistry",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                chem.pH?.let {
                    ChemCard("pH", String.format("%.1f", it), Icons.Default.Science, Modifier.weight(1f))
                }
                chem.orp?.let {
                    ChemCard("ORP", "$it mV", Icons.Default.WaterDrop, Modifier.weight(1f))
                }
                chem.saltPpm?.let {
                    ChemCard("Salt", "$it ppm", Icons.Default.WaterDrop, Modifier.weight(1f))
                }
            }
        }

        Text("Equipment", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        site.circuits.take(8).forEach { circuit ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PoolCard, RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(
                            if (circuit.isOn) PoolAqua else Color.Gray,
                            RoundedCornerShape(50)
                        )
                )
                Text(
                    circuit.displayName,
                    modifier = Modifier.padding(start = 12.dp).weight(1f),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    if (circuit.isOn) "ON" else "OFF",
                    color = if (circuit.isOn) PoolAqua else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }

        site.controllerVersion?.let {
            Text(
                "Controller: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp)
            )
        }

        if (site.freezeMode) {
            Text(
                "Freeze protection active",
                color = PoolWarm,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun BodyCard(
    body: BodyState,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.height(160.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(PoolCard, PoolMid.copy(alpha = 0.7f))))
                .padding(16.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                    Text(
                        body.displayName,
                        modifier = Modifier.padding(start = 8.dp),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    body.currentTemp?.format() ?: "—",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
                val set = body.heatSetPoint?.let { "Set ${it.format()}" } ?: "No setpoint"
                val mode = body.heatMode?.label ?: "No heat"
                Text(
                    "$set · $mode",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (body.heatActive) {
                    Text("Heating", color = PoolWarm, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun StatChip(icon: ImageVector, label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = PoolCard)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = PoolAccent)
            Column(modifier = Modifier.padding(start = 12.dp)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
        }
    }
}

@Composable
private fun ChemCard(label: String, value: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = PoolDeep.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = PoolAqua, modifier = Modifier.size(18.dp))
            Text(value, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("MMM d, h:mm:ss a", Locale.getDefault()).format(Date(ms))
