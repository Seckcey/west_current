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
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.HotTub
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
import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolAqua
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolMid
import com.pentaircontrol.pool.ui.theme.PoolTeal
import com.pentaircontrol.pool.ui.theme.PoolWarm

@Composable
fun DashboardScreen(status: PoolStatus) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (status.isDemo) {
            Card(
                colors = CardDefaults.cardColors(containerColor = PoolTeal.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    "Demo mode — changes stay on this device only",
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = PoolAqua
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            BodyCard(
                body = status.pool,
                icon = Icons.Default.Waves,
                accent = PoolAccent,
                modifier = Modifier.weight(1f)
            )
            BodyCard(
                body = status.spa,
                icon = Icons.Default.HotTub,
                accent = PoolWarm,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatChip(
                icon = Icons.Default.Air,
                label = "Air",
                value = "${status.airTemp}°",
                modifier = Modifier.weight(1f)
            )
            StatChip(
                icon = Icons.Default.LocalFireDepartment,
                label = "Active",
                value = "${status.activeCircuitCount}",
                modifier = Modifier.weight(1f)
            )
        }

        if (status.pH != null || status.orp != null || status.saltPpm != null) {
            Text(
                "Water chemistry",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                status.pH?.let {
                    ChemCard("pH", String.format("%.1f", it), Icons.Default.Science, Modifier.weight(1f))
                }
                status.orp?.let {
                    ChemCard("ORP", "$it mV", Icons.Default.WaterDrop, Modifier.weight(1f))
                }
                status.saltPpm?.let {
                    ChemCard("Salt", "$it ppm", Icons.Default.WaterDrop, Modifier.weight(1f))
                }
            }
        }

        Text(
            "Circuits",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        status.circuits.take(8).forEach { circuit ->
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
                    circuit.name,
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

        status.version?.let {
            Text(
                "Controller: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 24.dp)
            )
        }

        if (status.freezeMode) {
            Text(
                "⚠ Freeze protection active",
                color = PoolWarm,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun BodyCard(
    body: BodyStatus,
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
                .background(
                    Brush.linearGradient(listOf(PoolCard, PoolMid.copy(alpha = 0.7f)))
                )
                .padding(16.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                    Text(
                        body.name,
                        modifier = Modifier.padding(start = 8.dp),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "${body.currentTemp}°",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
                Text(
                    "Set ${body.heatSetPoint}° · ${body.heatMode.label}",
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
private fun StatChip(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = PoolCard)
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = PoolAccent)
            Column(Modifier.padding(start = 12.dp)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
        }
    }
}

@Composable
private fun ChemCard(
    label: String,
    value: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = PoolDeep.copy(alpha = 0.5f))
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = PoolAqua, modifier = Modifier.size(18.dp))
            Text(value, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
