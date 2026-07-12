package com.pentaircontrol.pool.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.ToggleOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.ui.screens.CircuitsScreen
import com.pentaircontrol.pool.ui.screens.ConnectScreen
import com.pentaircontrol.pool.ui.screens.DashboardScreen
import com.pentaircontrol.pool.ui.screens.HeatScreen
import com.pentaircontrol.pool.ui.screens.LightsScreen
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolSurface
import com.pentaircontrol.pool.ui.theme.PoolWarm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class Tab(
    val label: String,
    val selected: ImageVector,
    val unselected: ImageVector
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PoolApp(
    connection: ConnectionStatus,
    site: SiteSnapshot?,
    gateways: List<DiscoveredGateway>,
    commandReceipts: List<CommandReceipt>,
    statusMessage: String?,
    pendingHeatConfirmation: SiteSession.PendingHeatConfirmation?,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredGateway, String) -> Unit,
    onManualConnect: (String, Int, String) -> Unit,
    onRemoteConnect: (systemCode: String, password: String) -> Unit,
    onSimulator: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleCircuit: (CircuitId, Boolean) -> Unit,
    onSetPoint: (BodyId, Temperature) -> Unit,
    onHeatMode: (BodyId, HeatMode) -> Unit,
    onLightProgram: (LightProgramId, LightTargetId) -> Unit,
    onConfirmElevatedHeat: () -> Unit,
    onCancelElevatedHeat: () -> Unit,
    onConfirmTemperatureUnit: (TemperatureUnit) -> Unit,
    canRetryConnection: Boolean = false,
    onRetryConnection: () -> Unit = {},
    onClearStatusMessage: () -> Unit
) {
    val showMainShell = connection.isLiveConnected ||
        connection is ConnectionStatus.StaleOrDegraded ||
        connection is ConnectionStatus.Reconnecting ||
        (connection is ConnectionStatus.ConnectionFailed && site != null)

    if (!showMainShell) {
        ConnectScreen(
            connection = connection,
            gateways = gateways,
            onDiscover = onDiscover,
            onConnect = onConnect,
            onManualConnect = onManualConnect,
            onRemoteConnect = onRemoteConnect,
            onSimulator = onSimulator
        )
        return
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        Tab("Home", Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
        Tab("Circuits", Icons.Filled.ToggleOn, Icons.Outlined.ToggleOn),
        Tab("Heat", Icons.Filled.Thermostat, Icons.Outlined.Thermostat),
        Tab("Lights", Icons.Filled.Lightbulb, Icons.Outlined.Lightbulb)
    )

    val pending = commandReceipts.firstOrNull { it.lifecycle == CommandLifecycle.Pending }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            when (connection) {
                                is ConnectionStatus.Simulator -> "WestCurrent · SIMULATOR"
                                is ConnectionStatus.StaleOrDegraded -> "WestCurrent · STALE"
                                is ConnectionStatus.Reconnecting -> "WestCurrent · Reconnecting"
                                is ConnectionStatus.ConnectionFailed -> "WestCurrent · Offline"
                                else -> "WestCurrent"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            connectionSubtitle(connection, site),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onDisconnect) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = "Disconnect",
                            tint = PoolAccent
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PoolSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = PoolDeep) {
                tabs.forEachIndexed { index, t ->
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = {
                            Icon(
                                if (tab == index) t.selected else t.unselected,
                                contentDescription = t.label
                            )
                        },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = PoolAccent,
                            selectedTextColor = PoolAccent,
                            indicatorColor = PoolSurface,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
            }
        },
        snackbarHost = {
            statusMessage?.let { msg ->
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    action = {
                        TextButton(onClick = onClearStatusMessage) { Text("OK") }
                    }
                ) { Text(msg) }
            }
        }
    ) { padding ->
        androidx.compose.foundation.layout.Box(modifier = Modifier.padding(padding)) {
            Column {
                if (connection is ConnectionStatus.Simulator) {
                    Text(
                        "SIMULATOR — not connected to real equipment",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        color = PoolWarm,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                if (connection is ConnectionStatus.StaleOrDegraded) {
                    Text(
                        "Showing last known state · ${connection.reason}",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        color = PoolWarm,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (connection is ConnectionStatus.Reconnecting) {
                    Text(
                        "Reconnecting… last known state is still shown. Commands are paused.",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        color = PoolWarm,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (connection is ConnectionStatus.ConnectionFailed && site != null) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Text(
                            "Connection lost after reconnect attempts · ${connection.message}",
                            color = PoolWarm,
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (canRetryConnection) {
                            TextButton(onClick = onRetryConnection) {
                                Text("Retry connection", color = PoolAccent, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                pending?.let {
                    Text(
                        "Command pending: ${it.message ?: "waiting for equipment…"}",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        color = PoolAccent,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                val snapshot = site
                if (snapshot == null) {
                    Text(
                        "Waiting for equipment status…",
                        modifier = Modifier.padding(24.dp)
                    )
                } else {
                    when (tab) {
                        0 -> DashboardScreen(snapshot, connection)
                        1 -> CircuitsScreen(
                            circuits = snapshot.circuits,
                            controlsEnabled = connection.isLiveConnected,
                            pendingCircuitId = pending?.command?.circuitId,
                            onToggle = onToggleCircuit
                        )
                        2 -> HeatScreen(
                            site = snapshot,
                            controlsEnabled = connection.isLiveConnected,
                            onSetPoint = onSetPoint,
                            onHeatMode = onHeatMode,
                            onConfirmUnit = onConfirmTemperatureUnit
                        )
                        3 -> LightsScreen(
                            programs = snapshot.lightPrograms,
                            controlsEnabled = connection.isLiveConnected &&
                                snapshot.capabilities.lightPrograms.isNotEmpty(),
                            onProgram = onLightProgram
                        )
                    }
                }
            }
        }
    }

    pendingHeatConfirmation?.let { pendingHeat ->
        AlertDialog(
            onDismissRequest = onCancelElevatedHeat,
            title = { Text("Confirm elevated spa heat") },
            text = { Text(pendingHeat.reason) },
            confirmButton = {
                TextButton(onClick = onConfirmElevatedHeat) {
                    Text("Confirm ${pendingHeat.temperature.format()}")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelElevatedHeat) { Text("Cancel") }
            }
        )
    }
}

private fun connectionSubtitle(connection: ConnectionStatus, site: SiteSnapshot?): String {
    val path = connection.displayLabel
    val updated = site?.asOfMs?.let { formatTime(it) } ?: "—"
    return "$path · Updated $updated"
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("h:mm:ss a", Locale.getDefault()).format(Date(ms))
