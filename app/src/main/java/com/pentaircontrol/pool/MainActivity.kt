package com.pentaircontrol.pool

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pentaircontrol.pool.ui.PoolApp
import com.pentaircontrol.pool.ui.PoolViewModel
import com.pentaircontrol.pool.ui.PoolViewModelFactory
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WestCurrentTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val vm: PoolViewModel = viewModel(factory = PoolViewModelFactory(application))
                    val connection by vm.connection.collectAsStateWithLifecycle()
                    val site by vm.site.collectAsStateWithLifecycle()
                    val gateways by vm.gateways.collectAsStateWithLifecycle()
                    val receipts by vm.commandReceipts.collectAsStateWithLifecycle()
                    val statusMessage by vm.statusMessage.collectAsStateWithLifecycle()
                    val pendingHeat by vm.pendingHeatConfirmation.collectAsStateWithLifecycle()

                    PoolApp(
                        connection = connection,
                        site = site,
                        gateways = gateways,
                        commandReceipts = receipts,
                        statusMessage = statusMessage,
                        pendingHeatConfirmation = pendingHeat,
                        savedSystemCode = vm.savedSystemCode.orEmpty(),
                        onDiscover = vm::discover,
                        onConnect = vm::connect,
                        onManualConnect = vm::connectManual,
                        onRemoteConnect = { code, pass, remember ->
                            vm.connectRemote(code, pass, remember)
                        },
                        onSimulator = vm::connectSimulator,
                        onDisconnect = vm::disconnect,
                        onToggleCircuit = vm::toggleCircuit,
                        onSetPoint = vm::setHeatSetPoint,
                        onHeatMode = vm::setHeatMode,
                        onLightProgram = vm::sendLightProgram,
                        onConfirmElevatedHeat = vm::confirmElevatedHeat,
                        onCancelElevatedHeat = vm::cancelElevatedHeat,
                        onClearStatusMessage = vm::clearStatusMessage
                    )
                }
            }
        }
    }
}
