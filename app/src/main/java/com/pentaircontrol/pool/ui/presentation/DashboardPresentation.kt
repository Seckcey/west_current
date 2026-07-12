package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.DomainCommandKind
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.domain.TemperatureUnit

/**
 * Pure-Kotlin derivations for the dashboard. Only ever *selects* from reported state —
 * never fabricates bodies, circuits, or capabilities the system didn't report.
 */

/** Bodies exactly as reported. Pool-only systems must not grow a fake spa. */
fun dashboardBodies(site: SiteSnapshot) = site.bodies

/** True when heat setpoint changes must wait for an explicit unit confirmation. */
fun needsTemperatureUnitConfirmation(site: SiteSnapshot): Boolean =
    site.temperatureUnit == TemperatureUnit.UNKNOWN

/**
 * Everyday quick controls for the dashboard: only circuits the system reports as
 * controllable, favoring pool/spa and currently running equipment. Returns empty
 * when circuit control isn't supported — the section should then be hidden.
 */
fun quickControlCircuits(site: SiteSnapshot, max: Int = 4): List<CircuitState> {
    if (!site.capabilities.supports(DomainCommandKind.SET_CIRCUIT)) return emptyList()
    val controllable = site.circuits.filter {
        it.isControllable && it.id in site.capabilities.controllableCircuits
    }
    fun priority(c: CircuitState): Int {
        val name = c.displayName.lowercase()
        return when {
            "pool" in name && "light" !in name -> 0
            "spa" in name && "light" !in name -> 1
            c.isOn -> 2
            else -> 3
        }
    }
    return controllable.sortedWith(compareBy({ priority(it) }, { it.displayName })).take(max)
}

/** Circuits currently running, in plain language order. */
fun runningCircuits(site: SiteSnapshot): List<CircuitState> =
    site.circuits.filter { it.isOn }

/** True when any body reports active heating. */
fun heatingActive(site: SiteSnapshot): Boolean = site.bodies.any { it.heatActive }

/** True when the Lights tab has anything real to offer. */
fun hasLightControls(site: SiteSnapshot): Boolean =
    site.lightPrograms.isNotEmpty() && site.capabilities.lightPrograms.isNotEmpty()

/** True when the Heat tab has anything real to offer. */
fun hasHeatControls(site: SiteSnapshot): Boolean =
    site.bodies.any { it.supportsHeat } && site.capabilities.heatCapableBodies.isNotEmpty()
