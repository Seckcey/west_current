package com.pentaircontrol.pool.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HotTub
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Pool
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.ui.components.LivenessBadge
import com.pentaircontrol.pool.ui.components.SectionHeader
import com.pentaircontrol.pool.ui.components.rememberNowMs
import com.pentaircontrol.pool.ui.presentation.describeCommandAction
import com.pentaircontrol.pool.ui.presentation.describeLifecycle
import com.pentaircontrol.pool.ui.presentation.heatingActive
import com.pentaircontrol.pool.ui.presentation.hasHeatControls
import com.pentaircontrol.pool.ui.presentation.hasLightControls
import com.pentaircontrol.pool.ui.presentation.lastUpdatedText
import com.pentaircontrol.pool.ui.presentation.needsTemperatureUnitConfirmation
import com.pentaircontrol.pool.ui.presentation.quickControlCircuits
import com.pentaircontrol.pool.ui.presentation.runningCircuits
import com.pentaircontrol.pool.ui.presentation.summarizeConnection
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/**
 * Home screen. Answers at a glance: connected? ready? what's running? how warm?
 * heating? anything wrong? command pending? live or stale?
 */
@Composable
fun DashboardScreen(
    site: SiteSnapshot,
    connection: ConnectionStatus,
    controlsEnabled: Boolean,
    pendingCircuits: Map<CircuitId, Boolean?>,
    receipts: List<CommandReceipt>,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onToggleCircuit: (CircuitId, Boolean) -> Unit,
    onOpenHeat: () -> Unit,
    onOpenLights: () -> Unit
) {
    val summary = summarizeConnection(connection, canRetry, hasLastKnownData = true)
    val nowMs by rememberNowMs()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1 — Connection at a glance
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Row(
                Modifier.padding(16.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            summary.headline,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.size(8.dp))
                        LivenessBadge(summary.liveness)
                    }
                    Text(
                        lastUpdatedText(site.asOfMs, nowMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (summary.showRetry) {
                    TextButton(onClick = onRetry) {
                        Text("Retry", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 2 — Water temperatures (reported bodies only; never fabricate a spa)
        if (site.bodies.isEmpty()) {
            Text(
                "This system doesn't report any pool or spa water yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            site.bodies.chunked(2).forEach { rowBodies ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowBodies.forEach { body ->
                        BodyCard(body, Modifier.weight(1f))
                    }
                    if (rowBodies.size == 1 && site.bodies.size > 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // 3 — Warnings
        if (needsTemperatureUnitConfirmation(site)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        WestCurrentTheme.status.warning.copy(alpha = 0.15f),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp)
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Outlined.Thermostat,
                    contentDescription = null,
                    tint = WestCurrentTheme.status.warning
                )
                Text(
                    "Your system didn't say if it uses °F or °C. Open the Heat tab to confirm.",
                    modifier = Modifier.padding(start = 10.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        if (site.freezeMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        WestCurrentTheme.status.warning.copy(alpha = 0.15f),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(12.dp)
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Outlined.AcUnit,
                    contentDescription = null,
                    tint = WestCurrentTheme.status.warning
                )
                Text(
                    "Freeze protection is running to protect your equipment.",
                    modifier = Modifier.padding(start = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 4 — Everyday quick controls
        val quick = quickControlCircuits(site)
        if (quick.isNotEmpty()) {
            SectionHeader("Quick controls")
            quick.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowItems.forEach { circuit ->
                        QuickToggleCard(
                            name = circuit.displayName,
                            isOn = circuit.isOn,
                            pending = circuit.id in pendingCircuits,
                            hasDelay = circuit.hasDelay,
                            enabled = controlsEnabled &&
                                circuit.id !in pendingCircuits &&
                                !circuit.hasDelay,
                            onToggle = { onToggleCircuit(circuit.id, circuit.isOn) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (hasHeatControls(site)) {
                    ShortcutCard(
                        icon = Icons.Outlined.Thermostat,
                        label = "Heat",
                        detail = if (heatingActive(site)) "Heating now" else "Set temperature",
                        emphasized = heatingActive(site),
                        onClick = onOpenHeat,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (hasLightControls(site)) {
                    ShortcutCard(
                        icon = Icons.Outlined.Lightbulb,
                        label = "Lights",
                        detail = "Programs & scenes",
                        emphasized = false,
                        onClick = onOpenLights,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 5 — What's running now
        SectionHeader("Running now")
        val running = runningCircuits(site)
        if (running.isEmpty()) {
            Text(
                "Nothing is running right now.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    running.forEach { circuit ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                .semantics(mergeDescendants = true) {},
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Outlined.Waves,
                                contentDescription = null,
                                tint = WestCurrentTheme.status.connected,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                circuit.displayName,
                                modifier = Modifier.padding(start = 10.dp).weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                "On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = WestCurrentTheme.status.connected
                            )
                        }
                    }
                }
            }
        }

        // 6 — Recent command feedback (honest lifecycle, no log dump)
        val latest = receipts.maxByOrNull { it.updatedAtMs }
        if (latest != null) {
            SectionHeader("Last command")
            RecentCommandCard(latest, site)
            var showHistory by rememberSaveable { mutableStateOf(false) }
            val history = receipts.sortedByDescending { it.updatedAtMs }.drop(1).take(5)
            if (history.isNotEmpty()) {
                TextButton(onClick = { showHistory = !showHistory }) {
                    Text(if (showHistory) "Hide earlier commands" else "Show earlier commands")
                }
                AnimatedVisibility(visible = showHistory) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        history.forEach { RecentCommandCard(it, site) }
                    }
                }
            }
        }

        // 7 — Conditions (air / chemistry) when reported
        val chem = site.chemistry
        val hasChem = chem.pH != null || chem.orp != null || chem.saltPpm != null
        if (site.airTemp != null || hasChem) {
            SectionHeader("Conditions")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                site.airTemp?.let {
                    ConditionTile(Icons.Outlined.Air, "Air", it.format(), Modifier.weight(1f))
                }
                chem.pH?.let {
                    ConditionTile(
                        Icons.Outlined.Science, "pH",
                        String.format(java.util.Locale.US, "%.1f", it), Modifier.weight(1f)
                    )
                }
                chem.orp?.let {
                    ConditionTile(Icons.Outlined.Science, "ORP", "$it mV", Modifier.weight(1f))
                }
                chem.saltPpm?.let {
                    ConditionTile(Icons.Outlined.Science, "Salt", "$it ppm", Modifier.weight(1f))
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun BodyCard(body: BodyState, modifier: Modifier = Modifier) {
    val isSpa = body.kind == BodyKind.SPA
    val accent = if (isSpa) WestCurrentTheme.status.heating else MaterialTheme.colorScheme.primary
    Card(
        modifier = modifier.defaultMinSize(minHeight = 140.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isSpa) Icons.Outlined.HotTub else Icons.Outlined.Pool,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    body.displayName,
                    modifier = Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                body.currentTemp?.format() ?: "—",
                style = MaterialTheme.typography.headlineLarge,
                color = accent,
                modifier = if (body.currentTemp == null) {
                    Modifier.semantics { contentDescription = "No temperature reading yet" }
                } else {
                    Modifier
                }
            )
            val target = body.heatSetPoint?.let { "Target ${it.format()}" }
            val mode = body.heatMode?.label
            Text(
                listOfNotNull(target, mode).joinToString(" · ").ifEmpty { "No heat settings" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (body.heatActive) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .background(
                            WestCurrentTheme.status.heating.copy(alpha = 0.16f),
                            RoundedCornerShape(50)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Icon(
                        Icons.Filled.LocalFireDepartment,
                        contentDescription = null,
                        tint = WestCurrentTheme.status.heating,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        "Heating now",
                        modifier = Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = WestCurrentTheme.status.heating
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickToggleCard(
    name: String,
    isOn: Boolean,
    pending: Boolean,
    hasDelay: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isOn) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        // One toggleable node so TalkBack announces "name, status" and toggles in place.
        Row(
            Modifier
                .toggleable(
                    value = isOn,
                    enabled = enabled && !pending,
                    role = Role.Switch,
                    onValueChange = { onToggle() }
                )
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(
                    when {
                        pending -> "Waiting…"
                        hasDelay -> "Delay active"
                        isOn -> "On"
                        else -> "Off"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (pending) {
                        WestCurrentTheme.status.pending
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (pending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = WestCurrentTheme.status.pending
                )
            } else {
                Switch(
                    checked = isOn,
                    onCheckedChange = null,
                    enabled = enabled
                )
            }
        }
    }
}

@Composable
private fun ShortcutCard(
    icon: ImageVector,
    label: String,
    detail: String,
    emphasized: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (emphasized) WestCurrentTheme.status.heating else MaterialTheme.colorScheme.primary
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = accent)
            Column(Modifier.padding(start = 12.dp)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (emphasized) accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun RecentCommandCard(receipt: CommandReceipt, site: SiteSnapshot?) {
    val status = describeLifecycle(receipt.lifecycle)
    val (icon, color) = lifecycleIconAndColor(receipt.lifecycle)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (receipt.lifecycle == CommandLifecycle.Pending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = color
                )
            } else {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.padding(start = 12.dp)) {
                Text(
                    "${status.label} — ${describeCommandAction(receipt.command, site)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                status.detail?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun lifecycleIconAndColor(lifecycle: CommandLifecycle): Pair<ImageVector, Color> =
    when (lifecycle) {
        CommandLifecycle.Pending ->
            Icons.Outlined.Schedule to WestCurrentTheme.status.pending
        CommandLifecycle.Applied ->
            Icons.Outlined.CheckCircle to WestCurrentTheme.status.confirmed
        CommandLifecycle.SentUnverified ->
            Icons.AutoMirrored.Outlined.Send to WestCurrentTheme.status.sentUnverified
        CommandLifecycle.Failed ->
            Icons.Outlined.ErrorOutline to WestCurrentTheme.status.failed
        CommandLifecycle.TimedOut ->
            Icons.AutoMirrored.Outlined.HelpOutline to WestCurrentTheme.status.stale
    }

@Composable
private fun ConditionTile(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            Modifier.padding(12.dp).semantics(mergeDescendants = true) {},
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(value, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
