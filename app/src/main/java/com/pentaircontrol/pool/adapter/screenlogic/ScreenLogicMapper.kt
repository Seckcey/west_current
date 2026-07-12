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
import com.pentaircontrol.pool.data.HeatMode as LegacyHeatMode

/**
 * Maps ScreenLogic DTOs into vendor-neutral domain models.
 * Protocol integers become opaque domain IDs here.
 */
object ScreenLogicMapper {

    fun toDomain(
        status: PoolStatus,
        path: ConnectionPath,
        asOfMs: Long = System.currentTimeMillis()
    ): SiteSnapshot {
        val bodies = buildList {
            add(bodyToDomain(status.pool, BodyKind.POOL, protocolIndex = 0))
            // EasyTouch often reports spa even when unused; still include when present in payload.
            add(bodyToDomain(status.spa, BodyKind.SPA, protocolIndex = 1))
        }
        val circuits = status.circuits.map { circuitToDomain(it) }
        val lightPrograms = ScreenLogicLightPrograms.domainPrograms()
        val caps = SystemCapabilities(
            commandKinds = setOf(
                DomainCommandKind.SET_CIRCUIT,
                DomainCommandKind.SET_HEAT_SETPOINT,
                DomainCommandKind.SET_HEAT_MODE,
                DomainCommandKind.SEND_LIGHT_PROGRAM
            ),
            controllableCircuits = circuits.filter { it.isControllable }.map { it.id }.toSet(),
            heatCapableBodies = bodies.filter { it.supportsHeat }.map { it.id }.toSet(),
            lightPrograms = lightPrograms.map { it.id }.toSet()
        )
        return SiteSnapshot(
            bodies = bodies,
            circuits = circuits,
            lightPrograms = lightPrograms,
            airTemp = status.airTemp,
            freezeMode = status.freezeMode,
            chemistry = ChemistrySnapshot(
                pH = status.pH,
                orp = status.orp,
                saltPpm = status.saltPpm
            ),
            controllerVersion = status.version,
            asOfMs = asOfMs,
            source = path,
            capabilities = caps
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

    private fun bodyToDomain(body: BodyStatus, kind: BodyKind, protocolIndex: Int): BodyState =
        BodyState(
            id = ScreenLogicIds.body(protocolIndex),
            kind = kind,
            displayName = body.name,
            currentTemp = body.currentTemp,
            heatSetPoint = body.heatSetPoint,
            coolSetPoint = body.coolSetPoint,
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
