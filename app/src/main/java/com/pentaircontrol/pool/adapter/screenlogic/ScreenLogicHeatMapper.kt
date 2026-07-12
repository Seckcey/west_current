package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.HeatMode

/**
 * Owns ScreenLogic heat-mode integer codes. Domain [HeatMode] has no protocol numbers.
 */
object ScreenLogicHeatMapper {
    fun toProtocol(mode: HeatMode): Int = when (mode) {
        HeatMode.OFF -> 0
        HeatMode.SOLAR -> 1
        HeatMode.SOLAR_PREFERRED -> 2
        HeatMode.HEATER -> 3
        HeatMode.DONT_CHANGE -> 4
    }

    fun fromProtocol(code: Int): HeatMode = when (code) {
        0 -> HeatMode.OFF
        1 -> HeatMode.SOLAR
        2 -> HeatMode.SOLAR_PREFERRED
        3 -> HeatMode.HEATER
        4 -> HeatMode.DONT_CHANGE
        else -> HeatMode.OFF
    }
}
