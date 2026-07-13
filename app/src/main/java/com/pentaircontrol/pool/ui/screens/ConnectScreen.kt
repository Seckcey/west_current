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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.foundation.selection.selectable
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

private enum class ConnectChoice { FIND, REMOTE, MANUAL, DEMO }

/**
 * Welcome + connection experience. Four plain-language choices; no protocol
 * vocabulary outside the advanced/manual section.
 */
@Composable
fun ConnectScreen(
    connection: ConnectionStatus,
    gateways: List<DiscoveredGateway>,
    appearance: AppearanceMode,
    onAppearanceSelected: (AppearanceMode) -> Unit,
    onDiscover: () -> Unit,
    onConnect: (DiscoveredGateway, String) -> Unit,
    onManualConnect: (String, Int, String) -> Unit,
    onRemoteConnect: (systemCode: String, password: String) -> Unit,
    onSimulator: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf<ConnectChoice?>(null) }
    var showAppearanceDialog by remember { mutableStateOf(false) }
    val busy = connection is ConnectionStatus.Connecting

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
                    "The remote password wasn't accepted. Check it and try again."
                )
                else -> Unit
            }

            Text(
                "System codes and passwords are never saved on this phone.",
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
    onConnect: (DiscoveredGateway, String) -> Unit
) {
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
            gateways.forEach { gw ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(enabled = !busy, role = Role.Button) { onConnect(gw, "") }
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
    onRemoteConnect: (String, String) -> Unit
) {
    var systemCode by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Your system code is printed on the ScreenLogic label — 6 characters, " +
                "like A1-B2-C3. Nothing you enter here is saved on this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = systemCode,
            onValueChange = { systemCode = it.uppercase() },
            label = { Text("System code") },
            placeholder = { Text("A1-B2-C3") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Remote password (optional)") },
            placeholder = { Text("Leave blank if none set") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { onRemoteConnect(systemCode, password) },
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
    onManualConnect: (String, Int, String) -> Unit
) {
    var ip by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("80") }
    var password by remember { mutableStateOf("") }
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
        Button(
            onClick = {
                val p = port.toIntOrNull() ?: 80
                if (ip.isNotBlank()) onManualConnect(ip, p, password)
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
