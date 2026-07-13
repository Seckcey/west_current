package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.data.BodyStatus
import com.pentaircontrol.pool.data.Circuit
import com.pentaircontrol.pool.data.GatewayInfo
import com.pentaircontrol.pool.data.PoolStatus
import com.pentaircontrol.pool.domain.BodyKind
import com.pentaircontrol.pool.domain.BodyState
import com.pentaircontrol.pool.domain.ChemistrySnapshot
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.CircuitVisibility
import com.pentaircontrol.pool.domain.ConnectionPath
import com.pentaircontrol.pool.domain.DiscoveredGateway
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.SystemCapabilities
import com.pentaircontrol.pool.domain.Temperature
import com.pentaircontrol.pool.domain.TemperatureUnit
import com.pentaircontrol.pool.protocol.ControllerConfigDecoder.CircuitConfigRecord
import com.pentaircontrol.pool.data.HeatMode as LegacyHeatMode

/**
 * Maps ScreenLogic DTOs into vendor-neutral domain models.
 * Protocol integers become opaque domain IDs here.
 *
 * ## Temperature unit
 *
 * - `POOLSTATUS` carries raw i32 temperatures with **no** unit field.
 * - `CTRLCONFIG` includes an `isCelsius` byte (decoded by [com.pentaircontrol.pool.protocol.ControllerConfigDecoder]).
 * - Callers pass the **effective** unit (controller-reported preferred over saved/manual fallback).
 * - Never infer unit from locale, IP, or temperature magnitude.
 */
object ScreenLogicMapper {

    fun toDomain(
        status: PoolStatus,
        path: ConnectionPath,
        asOfMs: Long = System.currentTimeMillis(),
        temperatureUnit: TemperatureUnit = TemperatureUnit.UNKNOWN,
        circuitConfig: Map<Int, CircuitConfigRecord> = emptyMap()
    ): SiteSnapshot {
        val bodies = buildList {
            add(bodyToDomain(status.pool, BodyKind.POOL, protocolIndex = 0, temperatureUnit))
            add(bodyToDomain(status.spa, BodyKind.SPA, protocolIndex = 1, temperatureUnit))
        }
        val circuits = circuitsToDomain(status.circuits, circuitConfig)
        val lightPrograms = ScreenLogicLightPrograms.domainPrograms()
        val lightTargets = ScreenLogicLightPrograms.domainTargets()
        val caps = SystemCapabilities(
            commandKinds = setOf(
                DomainCommandKind.SET_CIRCUIT,
                DomainCommandKind.SET_HEAT_SETPOINT,
                DomainCommandKind.SET_HEAT_MODE,
                DomainCommandKind.SEND_LIGHT_PROGRAM
            ),
            // Controller-hidden circuits are not user-facing controls.
            controllableCircuits = circuits
                .filter { it.isControllable && it.visibility != CircuitVisibility.HIDDEN }
                .map { it.id }
                .toSet(),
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

    /**
     * Circuits with controller metadata applied:
     * - Same-protocol-ID duplicate records collapse (first record wins; the
     *   collapse is surfaced in the kept circuit's diagnostics detail).
     * - Distinct IDs are never merged, whatever their names or states.
     * - Roles/visibility come only from structured metadata (conservative).
     * - Duplicate display names among distinct circuits get disambiguated; the
     *   most primary member keeps the clean name, and any circuit that needed a
     *   technical "· Circuit N" suffix is demoted to EQUIPMENT_ONLY so suffixes
     *   never reach the Home surface.
     */
    private fun circuitsToDomain(
        raw: List<Circuit>,
        config: Map<Int, CircuitConfigRecord>
    ): List<CircuitState> {
        // Same-ID duplicate records collapse to the first occurrence only.
        val duplicateCounts = raw.groupingBy { it.id }.eachCount()
        val unique = raw.distinctBy { it.id }

        val candidates = unique.map { c ->
            val record = config[c.id]
            ScreenLogicCircuitSemantics.NameCandidate(
                protocolId = c.id,
                baseName = c.name,
                role = ScreenLogicCircuitSemantics.roleFor(record),
                visibility = ScreenLogicCircuitSemantics.visibilityFor(record)
            )
        }
        val decisions = ScreenLogicCircuitSemantics.disambiguateNames(candidates)

        return unique.map { c ->
            val record = config[c.id]
            val decision = decisions[c.id]
            val baseVisibility = ScreenLogicCircuitSemantics.visibilityFor(record)
            val visibility = if (decision?.suffixed == true &&
                baseVisibility == CircuitVisibility.PRIMARY
            ) {
                // Technical suffixes belong in Equipment, never on Home.
                CircuitVisibility.EQUIPMENT_ONLY
            } else {
                baseVisibility
            }
            val collapsed = (duplicateCounts[c.id] ?: 1) - 1
            val detail = ScreenLogicCircuitSemantics.technicalDetail(c.id, record) +
                if (collapsed > 0) {
                    " · duplicate status records collapsed (${collapsed + 1}×, first kept)"
                } else {
                    ""
                }
            CircuitState(
                id = ScreenLogicIds.circuit(c.id),
                displayName = decision?.label ?: c.name,
                isOn = c.isOn,
                isControllable = true,
                hasDelay = c.hasDelay,
                role = ScreenLogicCircuitSemantics.roleFor(record),
                visibility = visibility,
                // Honest: only a name the controller config actually carried.
                configuredName = record?.configuredName,
                technicalDetail = detail
            )
        }
    }
}
