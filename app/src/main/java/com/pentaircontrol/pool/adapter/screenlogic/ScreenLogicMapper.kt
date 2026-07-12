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
import com.pentaircontrol.pool.domain.HeatMode
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.data.HeatMode as LegacyHeatMode

/**
 * Maps ScreenLogic-facing DTOs (protocol layer) into vendor-neutral domain models.
 * UI must only consume domain types produced here.
 */
object ScreenLogicMapper {

    fun toDomain(
        status: PoolStatus,
        path: ConnectionPath,
        asOfMs: Long = System.currentTimeMillis()
    ): SiteSnapshot {
        return SiteSnapshot(
            pool = bodyToDomain(status.pool, BodyKind.POOL),
            spa = bodyToDomain(status.spa, BodyKind.SPA),
            airTemp = status.airTemp,
            freezeMode = status.freezeMode,
            circuits = status.circuits.map { circuitToDomain(it) },
            chemistry = ChemistrySnapshot(
                pH = status.pH,
                orp = status.orp,
                saltPpm = status.saltPpm
            ),
            controllerVersion = status.version,
            asOfMs = asOfMs,
            source = path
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

    fun domainHeatToLegacy(mode: HeatMode): LegacyHeatMode = when (mode) {
        HeatMode.OFF -> LegacyHeatMode.OFF
        HeatMode.SOLAR -> LegacyHeatMode.SOLAR
        HeatMode.SOLAR_PREFERRED -> LegacyHeatMode.SOLAR_PREFERRED
        HeatMode.HEATER -> LegacyHeatMode.HEATER
        HeatMode.DONT_CHANGE -> LegacyHeatMode.DONT_CHANGE
    }

    fun legacyHeatToDomain(mode: LegacyHeatMode): HeatMode = when (mode) {
        LegacyHeatMode.OFF -> HeatMode.OFF
        LegacyHeatMode.SOLAR -> HeatMode.SOLAR
        LegacyHeatMode.SOLAR_PREFERRED -> HeatMode.SOLAR_PREFERRED
        LegacyHeatMode.HEATER -> HeatMode.HEATER
        LegacyHeatMode.DONT_CHANGE -> HeatMode.DONT_CHANGE
    }

    private fun bodyToDomain(body: BodyStatus, kind: BodyKind): BodyState =
        BodyState(
            bodyId = body.bodyId,
            kind = kind,
            displayName = body.name,
            currentTemp = body.currentTemp,
            heatSetPoint = body.heatSetPoint,
            coolSetPoint = body.coolSetPoint,
            heatMode = legacyHeatToDomain(body.heatMode),
            heatActive = body.heatActive
        )

    private fun circuitToDomain(c: Circuit): CircuitState =
        CircuitState(
            id = c.id,
            displayName = c.name,
            isOn = c.isOn,
            hasDelay = c.hasDelay
        )
}
