package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.ui.components.EmptyState
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/**
 * Equipment tab: every reported circuit as a scannable row with a generous switch.
 * While a command is pending, the switch keeps showing the *reported* state; the
 * requested state appears as text with a spinner, and the control locks to prevent
 * repeated taps. Switches only render for circuits the system's capabilities
 * actually declare controllable — same rule as the dashboard quick controls.
 */
@Composable
fun CircuitsScreen(
    site: SiteSnapshot,
    controlsEnabled: Boolean,
    pendingCircuits: Map<CircuitId, Boolean?>,
    onToggle: (CircuitId, Boolean) -> Unit
) {
    // Controller-hidden circuits stay out of Equipment (they remain in Diagnostics).
    val circuits = com.pentaircontrol.pool.ui.presentation.equipmentCircuits(site)
    if (circuits.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.Tune,
            title = "No equipment yet",
            body = "When WestCurrent connects to your pool, the pumps, lights, and " +
                "features it reports will appear here.",
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    val circuitCommandsSupported = site.capabilities.supports(DomainCommandKind.SET_CIRCUIT)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                if (controlsEnabled) {
                    "Flip a switch to send a command. WestCurrent waits for your " +
                        "equipment to report the change before showing it as done."
                } else {
                    "Controls are paused because the connection isn't live. " +
                        "The last known state is shown."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        items(circuits, key = { it.id.value }) { circuit ->
            CircuitRow(
                circuit = circuit,
                controllable = circuit.isControllable &&
                    circuitCommandsSupported &&
                    circuit.id in site.capabilities.controllableCircuits,
                pending = circuit.id in pendingCircuits,
                pendingRequestedOn = pendingCircuits[circuit.id],
                controlsEnabled = controlsEnabled,
                onToggle = { onToggle(circuit.id, circuit.isOn) }
            )
        }
    }
}

@Composable
private fun CircuitRow(
    circuit: CircuitState,
    controllable: Boolean,
    pending: Boolean,
    pendingRequestedOn: Boolean?,
    controlsEnabled: Boolean,
    onToggle: () -> Unit
) {
    val statusText = when {
        pending && pendingRequestedOn == true -> "Turning on — waiting for equipment"
        pending && pendingRequestedOn == false -> "Turning off — waiting for equipment"
        pending -> "Waiting for equipment"
        !controllable -> "Display only"
        circuit.hasDelay -> "Delay active — try again shortly"
        circuit.isOn -> "On"
        else -> "Off"
    }
    val interactive = controllable && controlsEnabled && !pending && !circuit.hasDelay
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (circuit.isOn) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        // One toggleable node: TalkBack reads "name, status, switch" and toggles in place.
        val rowModifier = if (controllable) {
            Modifier.toggleable(
                value = circuit.isOn,
                enabled = interactive,
                role = Role.Switch,
                onValueChange = { onToggle() }
            )
        } else {
            Modifier.semantics(mergeDescendants = true) {}
        }
        Row(
            rowModifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(circuit.displayName, style = MaterialTheme.typography.titleSmall)
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (pending) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        pending -> WestCurrentTheme.status.pending
                        !controllable || circuit.hasDelay ->
                            MaterialTheme.colorScheme.onSurfaceVariant
                        circuit.isOn -> WestCurrentTheme.status.connected
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (pending) {
                CircularProgressIndicator(
                    modifier = Modifier.padding(end = 12.dp).size(20.dp),
                    strokeWidth = 2.dp,
                    color = WestCurrentTheme.status.pending
                )
            }
            if (controllable) {
                // Switch reflects the REPORTED state until equipment confirms.
                // onCheckedChange = null merges it into the row's toggleable semantics.
                Switch(
                    checked = circuit.isOn,
                    onCheckedChange = null,
                    enabled = interactive
                )
            }
        }
    }
}
