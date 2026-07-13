package com.pentaircontrol.pool.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CommandLifecycle
import com.pentaircontrol.pool.domain.CommandReceipt
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.savedpools.ConnectSaveOptions
import com.pentaircontrol.pool.savedpools.LocalRecoveryState
import com.pentaircontrol.pool.savedpools.SavedPoolId
import com.pentaircontrol.pool.savedpools.SavedPoolPasswordPrompt
import com.pentaircontrol.pool.savedpools.SavedPoolsListState
import com.pentaircontrol.pool.session.SiteSession
import com.pentaircontrol.pool.ui.components.StatusBanner
import com.pentaircontrol.pool.ui.components.statusToneColor
import com.pentaircontrol.pool.ui.presentation.describeCommandAction
import com.pentaircontrol.pool.ui.presentation.hasHeatControls
import com.pentaircontrol.pool.ui.presentation.hasLightControls
import com.pentaircontrol.pool.ui.presentation.lastUpdatedText
import com.pentaircontrol.pool.ui.presentation.summarizeConnection
import com.pentaircontrol.pool.ui.screens.CircuitsScreen
import com.pentaircontrol.pool.ui.screens.ConnectScreen
import com.pentaircontrol.pool.ui.screens.DashboardScreen
import com.pentaircontrol.pool.ui.screens.HeatScreen
import com.pentaircontrol.pool.ui.screens.LightsScreen
import com.pentaircontrol.pool.ui.screens.SettingsScreen
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

private const val TAB_HOME = "home"
private const val TAB_EQUIPMENT = "equipment"
private const val TAB_HEAT = "heat"
private const val TAB_LIGHTS = "lights"
private const val TAB_SETTINGS = "settings"

private data class TabSpec(
    val route: String,
    val label: String,
    val selected: androidx.compose.ui.graphics.vector.ImageVector,
    val unselected: androidx.compose.ui.graphics.vector.ImageVector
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
    appearance: AppearanceMode,
    onAppearanceSelected: (AppearanceMode) -> Unit,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredGateway, String, ConnectSaveOptions) -> Unit,
    onManualConnect: (String, Int, String, ConnectSaveOptions) -> Unit,
    onRemoteConnect: (systemCode: String, password: String, ConnectSaveOptions) -> Unit,
    onSimulator: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleCircuit: (CircuitId, Boolean) -> Unit,
    onSetPoint: (BodyId, Temperature) -> Unit,
    onHeatMode: (BodyId, HeatMode) -> Unit,
    onLightProgram: (LightProgramId, LightTargetId) -> Unit,
    onConfirmElevatedHeat: () -> Unit,
    onCancelElevatedHeat: () -> Unit,
    onConfirmTemperatureUnit: (TemperatureUnit) -> Unit,
    onForgetSavedTemperatureUnit: () -> Unit = {},
    savedTemperatureUnit: TemperatureUnit? = null,
    canRememberTemperatureUnit: Boolean = true,
    canRetryConnection: Boolean = false,
    onRetryConnection: () -> Unit = {},
    onClearStatusMessage: (String?) -> Unit,
    savedPoolsState: SavedPoolsListState = SavedPoolsListState.Available(emptyList()),
    passwordPrompt: SavedPoolPasswordPrompt? = null,
    onConnectSavedPool: (SavedPoolId) -> Unit = {},
    onSubmitSavedPassword: (
        SavedPoolId, String, Boolean, Int, com.pentaircontrol.pool.savedpools.PasswordPromptReason
    ) -> Unit = { _, _, _, _, _ -> },
    onDismissPasswordPrompt: () -> Unit = {},
    onRenameSavedPool: (SavedPoolId, String) -> Unit = { _, _ -> },
    onDeleteSavedPool: (SavedPoolId) -> Unit = {},
    onSaveCurrentPool: () -> Unit = {},
    onMarkPreferredSavedPool: (SavedPoolId) -> Unit = {},
    onForgetRememberedPassword: (SavedPoolId, com.pentaircontrol.pool.savedpools.SavedRouteKind) -> Unit =
        { _, _ -> },
    onRetryVault: () -> Unit = {},
    onResetVault: () -> Unit = {},
    vaultDiagnostics: String? = null,
    localRecovery: LocalRecoveryState = LocalRecoveryState.Idle,
    onStartLocalRecovery: (SavedPoolId) -> Unit = {},
    onConnectRecoveredGateway: (SavedPoolId, DiscoveredGateway, String, Boolean) -> Unit =
        { _, _, _, _ -> },
    onDismissLocalRecovery: () -> Unit = {}
) {
    val showMainShell = connection.isLiveConnected ||
        connection is ConnectionStatus.StaleOrDegraded ||
        connection is ConnectionStatus.Reconnecting ||
        (connection is ConnectionStatus.ConnectionFailed && site != null)

    // Auto-dismiss lives above the shell check so a message can't linger invisibly
    // across disconnect/reconnect. Clearing is message-specific: a newer message
    // is never wiped by an older message's timer.
    LaunchedEffect(statusMessage) {
        if (statusMessage != null) {
            kotlinx.coroutines.delay(8_000)
            onClearStatusMessage(statusMessage)
        }
    }

    if (!showMainShell) {
        ConnectScreen(
            connection = connection,
            gateways = gateways,
            appearance = appearance,
            onAppearanceSelected = onAppearanceSelected,
            onDiscover = onDiscover,
            onConnect = onConnect,
            onManualConnect = onManualConnect,
            onRemoteConnect = onRemoteConnect,
            onSimulator = onSimulator,
            savedPoolsState = savedPoolsState,
            passwordPrompt = passwordPrompt,
            onConnectSavedPool = onConnectSavedPool,
            onSubmitSavedPassword = onSubmitSavedPassword,
            onDismissPasswordPrompt = onDismissPasswordPrompt,
            onRenameSavedPool = onRenameSavedPool,
            onDeleteSavedPool = onDeleteSavedPool,
            onRetryVault = onRetryVault,
            onResetVault = onResetVault,
            localRecovery = localRecovery,
            onStartLocalRecovery = onStartLocalRecovery,
            onConnectRecoveredGateway = onConnectRecoveredGateway,
            onDismissLocalRecovery = onDismissLocalRecovery
        )
        return
    }

    var tab by rememberSaveable { mutableStateOf(TAB_HOME) }

    val tabs = buildList {
        add(TabSpec(TAB_HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home))
        if (site != null && site.circuits.isNotEmpty()) {
            add(TabSpec(TAB_EQUIPMENT, "Equipment", Icons.Filled.Tune, Icons.Outlined.Tune))
        }
        if (site != null && hasHeatControls(site)) {
            add(TabSpec(TAB_HEAT, "Heat", Icons.Filled.Thermostat, Icons.Outlined.Thermostat))
        }
        if (site != null && hasLightControls(site)) {
            add(TabSpec(TAB_LIGHTS, "Lights", Icons.Filled.Lightbulb, Icons.Outlined.Lightbulb))
        }
        add(TabSpec(TAB_SETTINGS, "Settings", Icons.Filled.Settings, Icons.Outlined.Settings))
    }
    if (tabs.none { it.route == tab }) tab = TAB_HOME

    // Back from any section returns Home first — predictable phone back behavior.
    BackHandler(enabled = tab != TAB_HOME) { tab = TAB_HOME }

    val summary = summarizeConnection(connection, canRetryConnection, hasLastKnownData = site != null)

    val pendingReceipts = commandReceipts.filter { it.lifecycle == CommandLifecycle.Pending }
    // circuitId -> requested on/off, so pending rows can state the real direction.
    val pendingCircuits: Map<CircuitId, Boolean?> = pendingReceipts
        .filter { it.command.kind == DomainCommandKind.SET_CIRCUIT }
        .mapNotNull { r -> r.command.circuitId?.let { it to r.command.circuitOn } }
        .toMap()
    val pendingBodyIds = pendingReceipts
        .filter {
            it.command.kind == DomainCommandKind.SET_HEAT_SETPOINT ||
                it.command.kind == DomainCommandKind.SET_HEAT_MODE
        }
        .mapNotNull { it.command.bodyId }
        .toSet()
    val pendingLightTargetIds = pendingReceipts
        .filter { it.command.kind == DomainCommandKind.SEND_LIGHT_PROGRAM }
        .mapNotNull { it.command.lightTargetId }
        .toSet()

    val nowMs by com.pentaircontrol.pool.ui.components.rememberNowMs()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            if (connection is ConnectionStatus.Simulator) "WestCurrent · Demo"
                            else "WestCurrent",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${summary.headline} · ${lastUpdatedText(site?.asOfMs, nowMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t.route,
                        onClick = { tab = t.route },
                        icon = {
                            Icon(
                                if (tab == t.route) t.selected else t.unselected,
                                contentDescription = t.label
                            )
                        },
                        label = { Text(t.label) }
                    )
                }
            }
        },
        snackbarHost = {
            statusMessage?.let { msg ->
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    action = {
                        TextButton(onClick = { onClearStatusMessage(null) }) { Text("OK") }
                    }
                ) { Text(msg) }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            Column {
                ShellBanners(
                    connection = connection,
                    canRetry = canRetryConnection,
                    onRetry = onRetryConnection,
                    pendingReceipt = pendingReceipts.maxByOrNull { it.updatedAtMs },
                    site = site
                )

                val snapshot = site
                if (snapshot == null) {
                    Column(modifier = Modifier.padding(24.dp)) {
                        CircularProgressIndicator()
                        Text(
                            "Waiting for your pool's status…",
                            modifier = Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                } else {
                    when (tab) {
                        TAB_HOME -> DashboardScreen(
                            site = snapshot,
                            connection = connection,
                            controlsEnabled = connection.isLiveConnected,
                            pendingCircuits = pendingCircuits,
                            receipts = commandReceipts,
                            canRetry = canRetryConnection,
                            onRetry = onRetryConnection,
                            onToggleCircuit = onToggleCircuit,
                            onOpenHeat = { tab = TAB_HEAT },
                            onOpenLights = { tab = TAB_LIGHTS }
                        )
                        TAB_EQUIPMENT -> CircuitsScreen(
                            site = snapshot,
                            controlsEnabled = connection.isLiveConnected,
                            pendingCircuits = pendingCircuits,
                            onToggle = onToggleCircuit
                        )
                        TAB_HEAT -> HeatScreen(
                            site = snapshot,
                            controlsEnabled = connection.isLiveConnected,
                            pendingBodyIds = pendingBodyIds,
                            onSetPoint = onSetPoint,
                            onHeatMode = onHeatMode,
                            onConfirmUnit = onConfirmTemperatureUnit,
                            canRememberUnit = canRememberTemperatureUnit
                        )
                        TAB_LIGHTS -> LightsScreen(
                            site = snapshot,
                            controlsEnabled = connection.isLiveConnected,
                            pendingTargetIds = pendingLightTargetIds,
                            onProgram = onLightProgram
                        )
                        TAB_SETTINGS -> SettingsScreen(
                            appearance = appearance,
                            onAppearanceSelected = onAppearanceSelected,
                            connection = connection,
                            site = snapshot,
                            canRetry = canRetryConnection,
                            onRetry = onRetryConnection,
                            onDisconnect = onDisconnect,
                            onConfirmUnit = onConfirmTemperatureUnit,
                            onForgetSavedUnit = onForgetSavedTemperatureUnit,
                            savedUnit = savedTemperatureUnit,
                            canRememberUnit = canRememberTemperatureUnit,
                            receipts = commandReceipts,
                            savedPoolsState = savedPoolsState,
                            onRenameSavedPool = onRenameSavedPool,
                            onDeleteSavedPool = onDeleteSavedPool,
                            onSaveCurrentPool = onSaveCurrentPool,
                            onMarkPreferred = onMarkPreferredSavedPool,
                            onForgetRememberedPassword = onForgetRememberedPassword,
                            onResetVault = onResetVault,
                            vaultDiagnostics = vaultDiagnostics
                        )
                    }
                }
            }
        }
    }

    pendingHeatConfirmation?.let { pendingHeat ->
        AlertDialog(
            onDismissRequest = onCancelElevatedHeat,
            title = { Text("Heat the spa to ${pendingHeat.temperature.format()}?") },
            text = {
                Text(
                    pendingHeat.reason + "\n\nNothing is sent until you confirm.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmElevatedHeat) {
                    Text(
                        "Heat to ${pendingHeat.temperature.format()}",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelElevatedHeat) { Text("Cancel") }
            }
        )
    }
}

/** Persistent plain-language state banners shown on every tab. */
@Composable
private fun ShellBanners(
    connection: ConnectionStatus,
    canRetry: Boolean,
    onRetry: () -> Unit,
    pendingReceipt: CommandReceipt?,
    site: SiteSnapshot?
) {
    val summary = summarizeConnection(connection, canRetry, hasLastKnownData = site != null)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        when (connection) {
            is ConnectionStatus.Simulator -> StatusBanner(
                icon = Icons.Outlined.Visibility,
                title = "Demo mode — sample pool",
                detail = "Nothing here controls real equipment.",
                color = statusToneColor(summary.tone),
                modifier = Modifier.padding(top = 8.dp)
            )
            is ConnectionStatus.Reconnecting -> StatusBanner(
                icon = Icons.Outlined.Update,
                title = "Trying to reconnect",
                detail = "Controls are paused. Your last pool status is still shown.",
                color = statusToneColor(summary.tone),
                inProgress = true,
                modifier = Modifier.padding(top = 8.dp)
            )
            is ConnectionStatus.StaleOrDegraded -> StatusBanner(
                icon = Icons.Outlined.Update,
                title = "Data may be out of date",
                detail = "Showing the last update WestCurrent received.",
                color = statusToneColor(summary.tone),
                actionLabel = if (summary.showRetry) "Retry" else null,
                onAction = if (summary.showRetry) onRetry else null,
                modifier = Modifier.padding(top = 8.dp)
            )
            is ConnectionStatus.ConnectionFailed -> StatusBanner(
                icon = Icons.Outlined.CloudOff,
                title = "Connection lost",
                detail = summary.detail,
                color = statusToneColor(summary.tone),
                actionLabel = if (summary.showRetry) "Retry" else null,
                onAction = if (summary.showRetry) onRetry else null,
                modifier = Modifier.padding(top = 8.dp)
            )
            else -> Unit
        }
        if (pendingReceipt != null) {
            StatusBanner(
                icon = Icons.Outlined.Update,
                title = "Working on it…",
                detail = describeCommandAction(pendingReceipt.command, site) +
                    " — waiting for your equipment to confirm.",
                color = WestCurrentTheme.status.pending,
                inProgress = true,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}
