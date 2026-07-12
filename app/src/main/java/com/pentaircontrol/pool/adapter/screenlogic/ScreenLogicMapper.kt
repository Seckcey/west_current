package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.GatewayInfo
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.data.HeatMode as LegacyHeatMode

/**
 * Maps ScreenLogic DTOs into vendor-neutral domain models.
 * Protocol integers become opaque domain IDs here.
 *
 * ## Temperature unit evidence (Phase 1.2)
 *
 * Inspected protocol surfaces in this codebase and community references:
 * - Pool status (`POOLSTATUS`) decodes raw i32 temperature values with **no unit field**.
 * - `CTRLCONFIG` refresh is best-effort for circuit names only; this client does not decode
 *   a temperature-scale flag from the controller config payload.
 * - Official ScreenLogic UI allows Fahrenheit/Celsius in General Settings, and community
 *   APIs note values are "in whatever scale your pool is set to" — but that scale is **not**
 *   exposed as a reliable field on the IP status path we implement today.
 *
 * Therefore [temperatureUnit] defaults to [TemperatureUnit.UNKNOWN] unless the caller
 * supplies a session-confirmed unit. We do **not** infer °F from locale, IP, or magnitude.
 */
object ScreenLogicMapper {

    fun toDomain(
        status: PoolStatus,
        path: ConnectionPath,
        asOfMs: Long = System.currentTimeMillis(),
        temperatureUnit: TemperatureUnit = TemperatureUnit.UNKNOWN
    ): SiteSnapshot {
        val bodies = buildList {
            add(bodyToDomain(status.pool, BodyKind.POOL, protocolIndex = 0, temperatureUnit))
            add(bodyToDomain(status.spa, BodyKind.SPA, protocolIndex = 1, temperatureUnit))
        }
        val circuits = status.circuits.map { circuitToDomain(it) }
        val lightPrograms = ScreenLogicLightPrograms.domainPrograms()
        val lightTargets = ScreenLogicLightPrograms.domainTargets()
        val caps = SystemCapabilities(
            commandKinds = setOf(
                DomainCommandKind.SET_CIRCUIT,
                DomainCommandKind.SET_HEAT_SETPOINT,
                DomainCommandKind.SET_HEAT_MODE,
                DomainCommandKind.SEND_LIGHT_PROGRAM
            ),
            controllableCircuits = circuits.filter { it.isControllable }.map { it.id }.toSet(),
            heatCapableBodies = bodies.filter { it.supportsHeat }.map { it.id }.toSet(),
            lightPrograms = lightPrograms.map { it.id }.toSet(),
            lightTargets = lightTargets.map { it.id }.toSet()
        )
        return SiteSnapshot(
            bodies = bodies,
            circuits = circuits,
            lightPrograms = lightPrograms,
            lightTargets = lightTargets,
            airTemp = Temperature(status.airTemp, temperatureUnit),
            freezeMode = status.freezeMode,
            chemistry = ChemistrySnapshot(
                pH = status.pH,
                orp = status.orp,
                saltPpm = status.saltPpm
            ),
            controllerVersion = status.version,
            asOfMs = asOfMs,
            source = path,
            capabilities = caps,
            temperatureUnit = temperatureUnit
        )
    }

    fun gatewayInfoToDiscovered(gw: GatewayInfo): DiscoveredGateway =
        DiscoveredGateway(
            id = "${gw.address}:${gw.port}",
            displayName = gw.name,
            address = gw.address,
            port = gw.port,
            path = if (gw.isRemote) ConnectionPath.REMOTE_MANUFACTURER else ConnectionPath.LOCAL_LAN
        )

    fun discoveredToGatewayInfo(gw: DiscoveredGateway, isRemote: Boolean = false): GatewayInfo =
        GatewayInfo(
            name = gw.displayName,
            address = gw.address,
            port = gw.port,
            isRemote = isRemote
        )

    private fun bodyToDomain(
        body: BodyStatus,
        kind: BodyKind,
        protocolIndex: Int,
        unit: TemperatureUnit
    ): BodyState =
        BodyState(
            id = ScreenLogicIds.body(protocolIndex),
            kind = kind,
            displayName = body.name,
            currentTemp = Temperature(body.currentTemp, unit),
            heatSetPoint = Temperature(body.heatSetPoint, unit),
            coolSetPoint = Temperature(body.coolSetPoint, unit),
            heatMode = ScreenLogicHeatMapper.fromProtocol(legacyHeatCode(body.heatMode)),
            heatActive = body.heatActive,
            supportsHeat = true
        )

    private fun legacyHeatCode(mode: LegacyHeatMode): Int = mode.code

    private fun circuitToDomain(c: Circuit): CircuitState =
        CircuitState(
            id = ScreenLogicIds.circuit(c.id),
            displayName = c.name,
            isOn = c.isOn,
            isControllable = true,
            hasDelay = c.hasDelay
        )
}
