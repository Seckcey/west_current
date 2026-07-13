package com.pentaircontrol.pool.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.savedpools.ConnectSaveOptions
import com.pentaircontrol.pool.savedpools.SavedPoolId
import com.pentaircontrol.pool.savedpools.SavedPoolPasswordPrompt
import com.pentaircontrol.pool.savedpools.SavedPoolSummary
import com.pentaircontrol.pool.savedpools.SavedPoolsListState
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme
import java.text.DateFormat
import java.util.Date

private enum class ConnectChoice { FIND, REMOTE, MANUAL, DEMO }

/**
 * Welcome + connection experience. Four plain-language choices; no protocol
 * vocabulary outside the advanced/manual section.
 *
 * Recent pools (Phase 1.6) appear above manual options when the vault has profiles.
 */
@Composable
fun ConnectScreen(
    connection: ConnectionStatus,
    gateways: List<DiscoveredGateway>,
    appearance: AppearanceMode,
    onAppearanceSelected: (AppearanceMode) -> Unit,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredGateway, String, ConnectSaveOptions) -> Unit,
    onManualConnect: (String, Int, String, ConnectSaveOptions) -> Unit,
    onRemoteConnect: (systemCode: String, password: String, ConnectSaveOptions) -> Unit,
    onSimulator: () -> Unit,
    savedPoolsState: SavedPoolsListState = SavedPoolsListState.Available(emptyList()),
    passwordPrompt: SavedPoolPasswordPrompt? = null,
    onConnectSavedPool: (SavedPoolId) -> Unit = {},
    onSubmitSavedPassword: (
        SavedPoolId, String, Boolean, Int, com.pentaircontrol.pool.savedpools.PasswordPromptReason
    ) -> Unit = { _, _, _, _, _ -> },
    onDismissPasswordPrompt: () -> Unit = {},
    onRenameSavedPool: (SavedPoolId, String) -> Unit = { _, _ -> },
    onDeleteSavedPool: (SavedPoolId) -> Unit = {},
    onRetryVault: () -> Unit = {},
    onResetVault: () -> Unit = {},
    localRecovery: com.pentaircontrol.pool.savedpools.LocalRecoveryState =
        com.pentaircontrol.pool.savedpools.LocalRecoveryState.Idle,
    onStartLocalRecovery: (SavedPoolId) -> Unit = {},
    onConnectRecoveredGateway: (SavedPoolId, DiscoveredGateway, String, Boolean) -> Unit =
        { _, _, _, _ -> },
    onDismissLocalRecovery: () -> Unit = {}
) {
    var expanded by rememberSaveable { mutableStateOf<ConnectChoice?>(null) }
    var showAppearanceDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<SavedPoolSummary?>(null) }
    var removeTarget by remember { mutableStateOf<SavedPoolSummary?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    val busy = connection is ConnectionStatus.Connecting ||
        connection is ConnectionStatus.Reconnecting

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(onClick = { showAppearanceDialog = true }) {
                    Icon(
                        Icons.Outlined.Palette,
                        contentDescription = "Appearance",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp)
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "WestCurrent",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "by 8 West Ventures",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "Calm, clear control for your pool.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp, bottom = 22.dp)
            )

            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 14.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        "Connecting…",
                        modifier = Modifier.padding(start = 10.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            when (val pools = savedPoolsState) {
                is SavedPoolsListState.Loading -> Unit
                is SavedPoolsListState.Available -> {
                    if (pools.pools.isNotEmpty()) {
                        RecentPoolsSection(
                            pools = pools.pools,
                            busy = busy,
                            onConnect = onConnectSavedPool,
                            onRename = { renameTarget = it },
                            onRemove = { removeTarget = it }
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
                is SavedPoolsListState.Unreadable -> {
                    VaultUnreadableCard(
                        onRetry = onRetryVault,
                        onReset = { showResetConfirm = true }
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }

            LocalRecoverySection(
                state = localRecovery,
                busy = busy,
                onFind = onStartLocalRecovery,
                onConnectGateway = onConnectRecoveredGateway,
                onDismiss = onDismissLocalRecovery
            )

            ConnectOptionCard(
                icon = Icons.Outlined.Search,
                title = "Find my pool",
                subtitle = "Search for a compatible pool controller on this Wi-Fi.",
                expanded = expanded == ConnectChoice.FIND,
                enabled = !busy,
                onClick = { expanded = if (expanded == ConnectChoice.FIND) null else ConnectChoice.FIND }
            ) {
                FindMyPoolSection(gateways, busy, onDiscover, onConnect)
            }

            ConnectOptionCard(
                icon = Icons.Outlined.Cloud,
                title = "Connect remotely",
                subtitle = "Use your ScreenLogic system code when you're away from home.",
                expanded = expanded == ConnectChoice.REMOTE,
                enabled = !busy,
                onClick = { expanded = if (expanded == ConnectChoice.REMOTE) null else ConnectChoice.REMOTE }
            ) {
                RemoteSection(busy, onRemoteConnect)
            }

            ConnectOptionCard(
                icon = Icons.Outlined.Edit,
                title = "Enter address manually",
                subtitle = "For advanced setups with a known local address.",
                expanded = expanded == ConnectChoice.MANUAL,
                enabled = !busy,
                onClick = { expanded = if (expanded == ConnectChoice.MANUAL) null else ConnectChoice.MANUAL }
            ) {
                ManualSection(busy, onManualConnect)
            }

            ConnectOptionCard(
                icon = Icons.Outlined.PlayCircle,
                title = "Try the demo",
                subtitle = "Explore WestCurrent without connecting to pool equipment.",
                expanded = expanded == ConnectChoice.DEMO,
                enabled = !busy,
                onClick = { expanded = if (expanded == ConnectChoice.DEMO) null else ConnectChoice.DEMO }
            ) {
                Column {
                    Text(
                        "The demo uses a sample pool and spa. It never talks to real equipment, " +
                            "and every screen is clearly labeled Demo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onSimulator,
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .defaultMinSize(minHeight = 48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Start the demo", fontWeight = FontWeight.Bold)
                    }
                }
            }

            when (connection) {
                is ConnectionStatus.ConnectionFailed -> ConnectProblemCard(
                    "Couldn't connect",
                    "WestCurrent couldn't reach a pool controller. Check that you're on the " +
                        "right Wi-Fi, or try the remote option."
                )
                is ConnectionStatus.AuthenticationRequired -> ConnectProblemCard(
                    "Sign-in needed",
                    "The password wasn't accepted. Check it and try again."
                )
                else -> Unit
            }

            Text(
                "You can optionally save a pool on this phone after a successful connection. " +
                    "Saved connection details are encrypted on this device only.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 18.dp, bottom = 32.dp)
            )
        }
    }

    if (showAppearanceDialog) {
        AppearanceDialog(
            current = appearance,
            onSelected = {
                onAppearanceSelected(it)
                showAppearanceDialog = false
            },
            onDismiss = { showAppearanceDialog = false }
        )
    }

    passwordPrompt?.let { prompt ->
        SavedPasswordDialog(
            displayName = prompt.displayName,
            replacing = prompt.isReplacement,
            onSubmit = { password, remember ->
                onSubmitSavedPassword(
                    prompt.profileId, password, remember, prompt.requestEpoch, prompt.reason
                )
            },
            onDismiss = onDismissPasswordPrompt
        )
    }

    renameTarget?.let { target ->
        RenamePoolDialog(
            currentName = target.displayName,
            onConfirm = { name ->
                onRenameSavedPool(target.id, name)
                renameTarget = null
            },
            onDismiss = { renameTarget = null }
        )
    }

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove saved pool?") },
            text = {
                Text(
                    "“${target.displayName}” will be removed from this phone. " +
                        "You can save it again after a future connection."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSavedPool(target.id)
                    removeTarget = null
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Reset saved pools?") },
            text = {
                Text(
                    "This removes all saved pools and their encrypted connection details " +
                        "from this phone. Appearance and other settings are kept."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onResetVault()
                    showResetConfirm = false
                }) { Text("Reset saved pools") }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RecentPoolsSection(
    pools: List<SavedPoolSummary>,
    busy: Boolean,
    onConnect: (SavedPoolId) -> Unit,
    onRename: (SavedPoolSummary) -> Unit,
    onRemove: (SavedPoolSummary) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(
            "Recent pools",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.Start)
                .padding(bottom = 8.dp)
        )
        pools.forEach { pool ->
            RecentPoolCard(
                pool = pool,
                busy = busy,
                onConnect = { onConnect(pool.id) },
                onRename = { onRename(pool) },
                onRemove = { onRemove(pool) }
            )
        }
    }
}

@Composable
private fun RecentPoolCard(
    pool: SavedPoolSummary,
    busy: Boolean,
    onConnect: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 72.dp)
                .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(pool.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    pool.routeKindLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Last connected ${formatLastConnected(pool.lastSuccessAtMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (pool.passwordRequired) "Password required" else "Ready to connect",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (pool.passwordRequired) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        WestCurrentTheme.status.connected
                    },
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            TextButton(
                onClick = onConnect,
                enabled = !busy,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Connect", fontWeight = FontWeight.Bold)
            }
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = {
                            menuOpen = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove") },
                        onClick = {
                            menuOpen = false
                            onRemove()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultUnreadableCard(onRetry: () -> Unit, onReset: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "Saved pools could not be opened on this device.",
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                "You can retry, or reset saved pools on this phone. " +
                    "Reset does not change appearance or other settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(top = 4.dp)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                TextButton(onClick = onRetry) { Text("Retry") }
                TextButton(onClick = onReset) { Text("Reset saved pools") }
            }
        }
    }
}

@Composable
private fun LocalRecoverySection(
    state: com.pentaircontrol.pool.savedpools.LocalRecoveryState,
    busy: Boolean,
    onFind: (SavedPoolId) -> Unit,
    onConnectGateway: (SavedPoolId, DiscoveredGateway, String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        is com.pentaircontrol.pool.savedpools.LocalRecoveryState.Idle -> Unit
        is com.pentaircontrol.pool.savedpools.LocalRecoveryState.NeedsDiscovery -> {
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        "Couldn't reach the saved local address",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Find on Wi‑Fi searches this network only when you ask. " +
                            "WestCurrent will not log into every device automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Button(
                            onClick = { onFind(state.profileId) },
                            enabled = !busy,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) { Text("Find on Wi‑Fi") }
                        TextButton(onClick = onDismiss) { Text("Dismiss") }
                    }
                }
            }
        }
        is com.pentaircontrol.pool.savedpools.LocalRecoveryState.Discovering -> {
            Text(
                "Searching this Wi‑Fi…",
                modifier = Modifier.padding(bottom = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        is com.pentaircontrol.pool.savedpools.LocalRecoveryState.GatewaysFound -> {
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("Select a controller", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Only the device you choose will be tried. " +
                            "The saved controller ID is checked before the connection is kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.gateways.forEach { gw ->
                        TextButton(
                            onClick = {
                                onConnectGateway(state.profileId, gw, "", false)
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(gw.displayName)
                        }
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun SavedPasswordDialog(
    displayName: String,
    replacing: Boolean = false,
    onSubmit: (password: String, remember: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var password by remember { mutableStateOf("") }
    var remember by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Password for $displayName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (replacing) {
                        "The saved password wasn't accepted. Enter a replacement. " +
                            "The old password stays until a new connection succeeds."
                    } else {
                        "Enter the pool password. The system code and address are already saved."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { remember = !remember }
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Checkbox(checked = remember, onCheckedChange = { remember = it })
                    Text(
                        "Remember password securely",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(password, remember) }) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun RenamePoolDialog(
    currentName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename pool") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Pool name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Shared appearance picker dialog (System / Light / Dark). */
@Composable
fun AppearanceDialog(
    current: AppearanceMode,
    onSelected: (AppearanceMode) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Appearance") },
        text = {
            Column {
                AppearanceMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .selectable(
                                selected = mode == current,
                                role = Role.RadioButton,
                                onClick = { onSelected(mode) }
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = mode == current, onClick = null)
                        Column(modifier = Modifier.padding(start = 8.dp)) {
                            Text(mode.displayName, style = MaterialTheme.typography.bodyLarge)
                            if (mode == AppearanceMode.SYSTEM) {
                                Text(
                                    "Follows your phone's light or dark setting",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun ConnectOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (expanded) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, onClick = onClick, role = Role.Button)
                    .defaultMinSize(minHeight = 72.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 14.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun FindMyPoolSection(
    gateways: List<DiscoveredGateway>,
    busy: Boolean,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredGateway, String, ConnectSaveOptions) -> Unit
) {
    var savePool by rememberSaveable { mutableStateOf(false) }
    var rememberPassword by rememberSaveable { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }

    Column {
        Button(
            onClick = onDiscover,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(Icons.Outlined.Search, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("Search this Wi-Fi")
        }
        if (gateways.isEmpty()) {
            Text(
                "Make sure this phone is on the same Wi-Fi as your pool system.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp)
            )
        } else {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password (usually blank)") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
            )
            SaveConsentBlock(
                savePool = savePool,
                onSavePool = {
                    savePool = it
                    if (!it) rememberPassword = false
                },
                rememberPassword = rememberPassword,
                onRememberPassword = { rememberPassword = it },
                showRemember = password.isNotBlank()
            )
            gateways.forEach { gw ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(enabled = !busy, role = Role.Button) {
                            onConnect(
                                gw,
                                password,
                                ConnectSaveOptions(savePool, rememberPassword && savePool)
                            )
                        }
                        .defaultMinSize(minHeight = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Outlined.Wifi,
                        contentDescription = null,
                        tint = WestCurrentTheme.status.connected
                    )
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(gw.displayName, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Found on this network",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        "Connect",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteSection(
    busy: Boolean,
    onRemoteConnect: (String, String, ConnectSaveOptions) -> Unit
) {
    // System code is a credential — never rememberSaveable (process death must not restore it).
    var systemCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var revealSystemCode by remember { mutableStateOf(false) }
    var savePool by rememberSaveable { mutableStateOf(false) }
    var rememberPassword by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Your system code is printed on the ScreenLogic label — 6 characters, " +
                "like A1-B2-C3.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = systemCode,
            onValueChange = { systemCode = it.uppercase() },
            label = { Text("System code") },
            placeholder = { Text("A1-B2-C3") },
            visualTransformation = if (revealSystemCode) {
                androidx.compose.ui.text.input.VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        TextButton(onClick = { revealSystemCode = !revealSystemCode }) {
            Text(if (revealSystemCode) "Hide system code" else "Show system code")
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Remote password (optional)") },
            placeholder = { Text("Leave blank if none set") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        SaveConsentBlock(
            savePool = savePool,
            onSavePool = {
                savePool = it
                if (!it) rememberPassword = false
            },
            rememberPassword = rememberPassword,
            onRememberPassword = { rememberPassword = it },
            showRemember = password.isNotBlank()
        )
        Button(
            onClick = {
                onRemoteConnect(
                    systemCode,
                    password,
                    ConnectSaveOptions(savePool, rememberPassword && savePool)
                )
            },
            enabled = !busy && systemCode.isNotBlank(),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("Connect remotely", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ManualSection(
    busy: Boolean,
    onManualConnect: (String, Int, String, ConnectSaveOptions) -> Unit
) {
    // Local address/port are connection material — never rememberSaveable.
    var ip by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("80") }
    var password by remember { mutableStateOf("") }
    var savePool by rememberSaveable { mutableStateOf(false) }
    var rememberPassword by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Connect straight to a pool controller at a known address on your network.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = ip,
            onValueChange = { ip = it },
            label = { Text("Local address") },
            placeholder = { Text("192.168.1.50") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = port,
            onValueChange = { port = it.filter { ch -> ch.isDigit() }.take(5) },
            label = { Text("Port") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password (usually blank)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        SaveConsentBlock(
            savePool = savePool,
            onSavePool = {
                savePool = it
                if (!it) rememberPassword = false
            },
            rememberPassword = rememberPassword,
            onRememberPassword = { rememberPassword = it },
            showRemember = password.isNotBlank()
        )
        Button(
            onClick = {
                val p = port.toIntOrNull() ?: 80
                if (ip.isNotBlank()) {
                    onManualConnect(
                        ip,
                        p,
                        password,
                        ConnectSaveOptions(savePool, rememberPassword && savePool)
                    )
                }
            },
            enabled = !busy && ip.isNotBlank(),
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("Connect")
        }
    }
}

@Composable
private fun SaveConsentBlock(
    savePool: Boolean,
    onSavePool: (Boolean) -> Unit,
    rememberPassword: Boolean,
    onRememberPassword: (Boolean) -> Unit,
    showRemember: Boolean
) {
    Column(modifier = Modifier.padding(top = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSavePool(!savePool) }
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Checkbox(checked = savePool, onCheckedChange = onSavePool)
            Column {
                Text("Save this pool on this phone", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Stored encrypted on this phone. You can remove it later. " +
                        "Saving never sends equipment commands.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        AnimatedVisibility(visible = savePool && showRemember) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onRememberPassword(!rememberPassword) }
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Checkbox(checked = rememberPassword, onCheckedChange = onRememberPassword)
                Column {
                    Text("Remember password securely", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Optional. Off by default. Password is encrypted on this phone only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectProblemCard(title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Column(Modifier.padding(start = 12.dp)) {
                Text(
                    title,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

private fun formatLastConnected(ms: Long): String {
    if (ms <= 0L) return "unknown"
    return try {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
    } catch (_: Exception) {
        "recently"
    }
}
