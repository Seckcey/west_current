package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.ui.theme.PoolAqua
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolTeal

@Composable
fun CircuitsScreen(
    circuits: List<CircuitState>,
    controlsEnabled: Boolean,
    pendingCircuitId: CircuitId?,
    onToggle: (CircuitId, Boolean) -> Unit
) {
    if (circuits.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("No circuits reported", style = MaterialTheme.typography.titleMedium)
            Text(
                "Connect to equipment or open the Simulator.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                if (controlsEnabled) {
                    "Switches send a command, then wait for equipment to report the new state."
                } else {
                    "Controls paused — connection is not live. Last known state is shown."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        items(circuits, key = { it.id.value }) { circuit ->
            val pending = pendingCircuitId == circuit.id
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (circuit.isOn) PoolTeal.copy(alpha = 0.35f) else PoolCard
                )
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(circuit.displayName, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                pending -> "Pending confirmation…"
                                !circuit.isControllable -> "Not controllable"
                                circuit.hasDelay -> "Delay active"
                                else -> "Reported ${if (circuit.isOn) "ON" else "OFF"}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (pending) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 12.dp).size(20.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Switch(
                        checked = circuit.isOn,
                        onCheckedChange = { onToggle(circuit.id, circuit.isOn) },
                        enabled = controlsEnabled && !pending && circuit.isControllable,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PoolDeep,
                            checkedTrackColor = PoolAqua,
                            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            uncheckedTrackColor = PoolDeep
                        )
                    )
                }
            }
        }
    }
}
