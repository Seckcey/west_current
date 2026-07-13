package com.pentaircontrol.pool.ui.preview

import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.ConnectionStatus
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTarget
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.ui.screens.ConnectScreen
import com.pentaircontrol.pool.ui.screens.DashboardScreen
import com.pentaircontrol.pool.ui.screens.HeatScreen
import com.pentaircontrol.pool.ui.screens.LightsScreen
import com.pentaircontrol.pool.ui.screens.SettingsScreen
import com.pentaircontrol.pool.ui.theme.AppearanceMode
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/**
 * Design-time previews for the manual visual walkthrough in light and dark
 * appearance. Sample data mirrors the simulator's demo profile — previews never
 * touch adapters or sessions.
 */

private val poolBody = BodyState(
    id = BodyId("preview:body:pool"),
    kind = BodyKind.POOL,
    displayName = "Pool",
    currentTemp = Temperature.fahrenheit(78),
    heatSetPoint = Temperature.fahrenheit(82),
    heatMode = HeatMode.HEATER,
    heatActive = false
)

private val spaBody = BodyState(
    id = BodyId("preview:body:spa"),
    kind = BodyKind.SPA,
    displayName = "Spa",
    currentTemp = Temperature.fahrenheit(99),
    heatSetPoint = Temperature.fahrenheit(102),
    heatMode = HeatMode.HEATER,
    heatActive = true
)

private val circuits = listOf(
    CircuitState(CircuitId("preview:c:pool"), "Pool", isOn = true),
    CircuitState(CircuitId("preview:c:spa"), "Spa", isOn = false),
    CircuitState(CircuitId("preview:c:waterfall"), "Waterfall", isOn = false),
    CircuitState(CircuitId("preview:c:light"), "Pool Light", isOn = true)
)

private val lightTarget = LightTargetId("preview:lt:main")
private val lightPrograms = listOf(
    LightProgram(LightProgramId("preview:lp:on"), "All On", LightActionCategory.ON, "preview", lightTarget),
    LightProgram(LightProgramId("preview:lp:off"), "All Off", LightActionCategory.OFF, "preview", lightTarget),
    LightProgram(LightProgramId("preview:lp:party"), "Party", LightActionCategory.SET_PROGRAM, "preview", lightTarget),
    LightProgram(LightProgramId("preview:lp:blue"), "Blue", LightActionCategory.SET_PROGRAM, "preview", lightTarget)
)

private fun sampleSite(bodies: List<BodyState> = listOf(poolBody, spaBody)) = SiteSnapshot(
    bodies = bodies,
    circuits = circuits,
    lightPrograms = lightPrograms,
    lightTargets = listOf(
        LightTarget(lightTarget, "Pool & Spa Lights", "preview", lightPrograms.map { it.id }.toSet())
    ),
    airTemp = Temperature.fahrenheit(74),
    chemistry = ChemistrySnapshot(pH = 7.4f, saltPpm = 3200),
    controllerVersion = "Preview 1.0",
    capabilities = SystemCapabilities(
        commandKinds = DomainCommandKind.entries.toSet(),
        controllableCircuits = circuits.map { it.id }.toSet(),
        heatCapableBodies = bodies.map { it.id }.toSet(),
        lightPrograms = lightPrograms.map { it.id }.toSet(),
        lightTargets = setOf(lightTarget)
    ),
    temperatureUnit = TemperatureUnit.FAHRENHEIT
)

private val demoConnection = ConnectionStatus.Simulator("Preview")

@Preview(name = "Dashboard · Dark", showBackground = true)
@Composable
private fun DashboardDarkPreview() {
    WestCurrentTheme(appearance = AppearanceMode.DARK) {
        Surface {
            DashboardScreen(
                site = sampleSite(),
                connection = demoConnection,
                controlsEnabled = true,
                pendingCircuits = emptyMap(),
                receipts = emptyList(),
                canRetry = false,
                onRetry = {},
                onToggleCircuit = { _, _ -> },
                onOpenHeat = {},
                onOpenLights = {}
            )
        }
    }
}

@Preview(name = "Dashboard · Light", showBackground = true)
@Composable
private fun DashboardLightPreview() {
    WestCurrentTheme(appearance = AppearanceMode.LIGHT) {
        Surface {
            DashboardScreen(
                site = sampleSite(),
                connection = demoConnection,
                controlsEnabled = true,
                pendingCircuits = emptyMap(),
                receipts = emptyList(),
                canRetry = false,
                onRetry = {},
                onToggleCircuit = { _, _ -> },
                onOpenHeat = {},
                onOpenLights = {}
            )
        }
    }
}

@Preview(name = "Dashboard · Pool only · Light", showBackground = true)
@Composable
private fun DashboardPoolOnlyPreview() {
    WestCurrentTheme(appearance = AppearanceMode.LIGHT) {
        Surface {
            DashboardScreen(
                site = sampleSite(bodies = listOf(poolBody)),
                connection = demoConnection,
                controlsEnabled = true,
                pendingCircuits = emptyMap(),
                receipts = emptyList(),
                canRetry = false,
                onRetry = {},
                onToggleCircuit = { _, _ -> },
                onOpenHeat = {},
                onOpenLights = {}
            )
        }
    }
}

@Preview(name = "Connect · Dark", showBackground = true)
@Composable
private fun ConnectDarkPreview() {
    WestCurrentTheme(appearance = AppearanceMode.DARK) {
        ConnectScreen(
            connection = ConnectionStatus.Disconnected,
            gateways = emptyList(),
            appearance = AppearanceMode.DARK,
            onAppearanceSelected = {},
            onDiscover = {},
            onConnect = { _, _, _ -> },
            onManualConnect = { _, _, _, _ -> },
            onRemoteConnect = { _, _, _ -> },
            onSimulator = {}
        )
    }
}

@Preview(name = "Connect · Light", showBackground = true)
@Composable
private fun ConnectLightPreview() {
    WestCurrentTheme(appearance = AppearanceMode.LIGHT) {
        ConnectScreen(
            connection = ConnectionStatus.Disconnected,
            gateways = emptyList(),
            appearance = AppearanceMode.LIGHT,
            onAppearanceSelected = {},
            onDiscover = {},
            onConnect = { _, _, _ -> },
            onManualConnect = { _, _, _, _ -> },
            onRemoteConnect = { _, _, _ -> },
            onSimulator = {}
        )
    }
}

@Preview(name = "Heat · Dark", showBackground = true)
@Composable
private fun HeatDarkPreview() {
    WestCurrentTheme(appearance = AppearanceMode.DARK) {
        Surface {
            HeatScreen(
                site = sampleSite(),
                controlsEnabled = true,
                pendingBodyIds = emptySet(),
                onSetPoint = { _, _ -> },
                onHeatMode = { _, _ -> },
                onConfirmUnit = {}
            )
        }
    }
}

@Preview(name = "Heat · Unknown unit · Light", showBackground = true)
@Composable
private fun HeatUnknownUnitPreview() {
    WestCurrentTheme(appearance = AppearanceMode.LIGHT) {
        Surface {
            HeatScreen(
                site = sampleSite().copy(temperatureUnit = TemperatureUnit.UNKNOWN),
                controlsEnabled = true,
                pendingBodyIds = emptySet(),
                onSetPoint = { _, _ -> },
                onHeatMode = { _, _ -> },
                onConfirmUnit = {}
            )
        }
    }
}

@Preview(name = "Lights · Dark", showBackground = true)
@Composable
private fun LightsDarkPreview() {
    WestCurrentTheme(appearance = AppearanceMode.DARK) {
        Surface {
            LightsScreen(
                site = sampleSite(),
                controlsEnabled = true,
                pendingTargetIds = emptySet(),
                onProgram = { _, _ -> }
            )
        }
    }
}

@Preview(name = "Settings · Light", showBackground = true)
@Composable
private fun SettingsLightPreview() {
    WestCurrentTheme(appearance = AppearanceMode.LIGHT) {
        Surface {
            SettingsScreen(
                appearance = AppearanceMode.SYSTEM,
                onAppearanceSelected = {},
                connection = demoConnection,
                site = sampleSite(),
                canRetry = false,
                onRetry = {},
                onDisconnect = {},
                onConfirmUnit = {},
                receipts = emptyList()
            )
        }
    }
}
