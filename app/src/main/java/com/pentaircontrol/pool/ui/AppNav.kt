package com.pentaircontrol.pool.ui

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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import com.pentaircontrol.pool.data.ConnectionState
import com.pentaircontrol.pool.data.GatewayInfo
import com.pentaircontrol.pool.data.HeatMode
import com.pentaircontrol.pool.data.LightCommand
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.ui.screens.CircuitsScreen
import com.pentaircontrol.pool.ui.screens.ConnectScreen
import com.pentaircontrol.pool.ui.screens.DashboardScreen
import com.pentaircontrol.pool.ui.screens.HeatScreen
import com.pentaircontrol.pool.ui.screens.LightsScreen
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolSurface

private data class Tab(
    val label: String,
    val selected: ImageVector,
    val unselected: ImageVector
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PoolApp(
    connection: ConnectionState,
    status: PoolStatus,
    gateways: List<GatewayInfo>,
    onDiscover: () -> Unit,
    onConnect: (GatewayInfo, String) -> Unit,
    onManualConnect: (String, Int, String) -> Unit,
    onRemoteConnect: (systemCode: String, password: String) -> Unit,
    onDemo: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleCircuit: (Int, Boolean) -> Unit,
    onSetPoint: (Int, Int) -> Unit,
    onHeatMode: (Int, HeatMode) -> Unit,
    onLight: (LightCommand) -> Unit
) {
    if (connection !is ConnectionState.Connected) {
        ConnectScreen(
            connection = connection,
            gateways = gateways,
            onDiscover = onDiscover,
            onConnect = onConnect,
            onManualConnect = onManualConnect,
            onRemoteConnect = onRemoteConnect,
            onDemo = onDemo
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            connection.isDemo -> "Demo Pool"
                            connection.gateway.isRemote -> connection.gateway.name
                            else -> connection.gateway.name
                        },
                        fontWeight = FontWeight.SemiBold
                    )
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
        }
    ) { padding ->
        androidx.compose.foundation.layout.Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> DashboardScreen(status)
                1 -> CircuitsScreen(status.circuits, onToggleCircuit)
                2 -> HeatScreen(status, onSetPoint, onHeatMode)
                3 -> LightsScreen(onLight)
            }
        }
    }
}
