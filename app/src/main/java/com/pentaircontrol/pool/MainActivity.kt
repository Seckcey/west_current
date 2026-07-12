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
import com.pentaircontrol.pool.ui.theme.PentairPoolTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PentairPoolTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val vm: PoolViewModel = viewModel(factory = PoolViewModel.factory())
                    val connection by vm.connection.collectAsStateWithLifecycle()
                    val status by vm.status.collectAsStateWithLifecycle()
                    val gateways by vm.gateways.collectAsStateWithLifecycle()

                    PoolApp(
                        connection = connection,
                        status = status,
                        gateways = gateways,
                        onDiscover = vm::discover,
                        onConnect = vm::connect,
                        onManualConnect = vm::connectManual,
                        onRemoteConnect = vm::connectRemote,
                        onDemo = vm::connectDemo,
                        onDisconnect = vm::disconnect,
                        onToggleCircuit = vm::toggleCircuit,
                        onSetPoint = vm::setHeatSetPoint,
                        onHeatMode = vm::setHeatMode,
                        onLight = vm::sendLightCommand
                    )
                }
            }
        }
    }
}
