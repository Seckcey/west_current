package com.pentaircontrol.pool

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pentaircontrol.pool.savedpools.AndroidKeystoreVaultCipher
import com.pentaircontrol.pool.savedpools.SimulatedAtomicVaultFileStore
import com.pentaircontrol.pool.ui.PoolApp
import com.pentaircontrol.pool.ui.PoolViewModel
import com.pentaircontrol.pool.ui.PoolViewModelFactory
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: PoolViewModel = viewModel(factory = PoolViewModelFactory(application))
            val appearance by vm.appearance.collectAsStateWithLifecycle()
            val darkTheme = appearance.resolveDark(isSystemInDarkTheme())

            // Keep status/navigation bar icon contrast in sync with the in-app appearance,
            // which can differ from the device setting.
            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                )
            }

            WestCurrentTheme(appearance = appearance) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val connection by vm.connection.collectAsStateWithLifecycle()
                    val site by vm.site.collectAsStateWithLifecycle()
                    val gateways by vm.gateways.collectAsStateWithLifecycle()
                    val receipts by vm.commandReceipts.collectAsStateWithLifecycle()
                    val statusMessage by vm.statusMessage.collectAsStateWithLifecycle()
                    val pendingHeat by vm.pendingHeatConfirmation.collectAsStateWithLifecycle()
                    val canRetry by vm.canRetryConnection.collectAsStateWithLifecycle()
                    val canRememberUnit by vm.canRememberTemperatureUnit.collectAsStateWithLifecycle()
                    val savedUnit by vm.savedTemperatureUnit.collectAsStateWithLifecycle()
                    val savedPoolsState by vm.savedPoolsState.collectAsStateWithLifecycle()
                    val passwordPrompt by vm.passwordPrompt.collectAsStateWithLifecycle()
                    val localRecovery by vm.localRecovery.collectAsStateWithLifecycle()

                    PoolApp(
                        connection = connection,
                        site = site,
                        gateways = gateways,
                        commandReceipts = receipts,
                        statusMessage = statusMessage,
                        pendingHeatConfirmation = pendingHeat,
                        appearance = appearance,
                        onAppearanceSelected = vm::setAppearance,
                        onDiscover = vm::discover,
                        onConnect = { gw, pass, save -> vm.connect(gw, pass, save) },
                        onManualConnect = { ip, port, pass, save ->
                            vm.connectManual(ip, port, pass, save)
                        },
                        onRemoteConnect = { code, pass, save ->
                            vm.connectRemote(code, pass, save)
                        },
                        onSimulator = vm::connectSimulator,
                        onDisconnect = vm::disconnect,
                        onToggleCircuit = vm::toggleCircuit,
                        onSetPoint = vm::setHeatSetPoint,
                        onHeatMode = vm::setHeatMode,
                        onLightProgram = { programId, targetId ->
                            vm.sendLightProgram(programId, targetId)
                        },
                        onConfirmElevatedHeat = vm::confirmElevatedHeat,
                        onCancelElevatedHeat = vm::cancelElevatedHeat,
                        onConfirmTemperatureUnit = vm::confirmTemperatureUnit,
                        onForgetSavedTemperatureUnit = vm::forgetSavedTemperatureUnit,
                        savedTemperatureUnit = savedUnit,
                        canRememberTemperatureUnit = canRememberUnit,
                        canRetryConnection = canRetry,
                        onRetryConnection = vm::retryConnection,
                        onClearStatusMessage = vm::clearStatusMessage,
                        savedPoolsState = savedPoolsState,
                        passwordPrompt = passwordPrompt,
                        onConnectSavedPool = vm::connectSavedPool,
                        onSubmitSavedPassword = { id, pass, remember, epoch, reason ->
                            vm.submitSavedPoolPassword(id, pass, remember, epoch, reason)
                        },
                        onDismissPasswordPrompt = vm::dismissPasswordPrompt,
                        onRenameSavedPool = vm::renameSavedPool,
                        onDeleteSavedPool = vm::deleteSavedPool,
                        onSaveCurrentPool = { vm.saveCurrentConnectedPool(rememberPassword = false) },
                        onMarkPreferredSavedPool = vm::markPreferredSavedPool,
                        onForgetRememberedPassword = vm::forgetRememberedPassword,
                        onRetryVault = vm::refreshSavedPools,
                        onResetVault = vm::resetSavedPoolsVault,
                        localRecovery = localRecovery,
                        onStartLocalRecovery = vm::startLocalRecoveryDiscovery,
                        onConnectRecoveredGateway = { id, gw, pass, remember ->
                            vm.connectRecoveredGateway(id, gw, pass, remember)
                        },
                        onDismissLocalRecovery = vm::dismissLocalRecovery,
                        // Diagnostics only — no secrets, no "show secret" affordance.
                        vaultDiagnostics =
                            "schema=v1 · alias=${AndroidKeystoreVaultCipher.KEY_ALIAS} · " +
                                "file=${SimulatedAtomicVaultFileStore.VAULT_FILE_NAME} · noBackup"
                    )
                }
            }
        }
    }
}
