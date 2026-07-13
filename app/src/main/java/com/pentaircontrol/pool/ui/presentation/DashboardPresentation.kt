package com.pentaircontrol.pool.ui.presentation

import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitState
import com.pentaircontrol.pool.domain.CircuitVisibility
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
 * Everyday quick controls for the dashboard. Home is a convenience surface, not
 * the full equipment inventory:
 * - Only PRIMARY-visibility, controllable, capability-declared circuits qualify
 *   (hidden and equipment-only circuits can never become quick controls).
 * - At most ONE control per everyday role (Pool / Spa / Cleaner). Two distinct
 *   circuits that both fill the Pool role produce a single Pool card; the other
 *   circuit remains available in Equipment.
 * - Each returned entry is one circuit with its own original [CircuitState.id] —
 *   controls are never merged into a multi-circuit switch.
 * Returns empty when circuit control isn't supported.
 */
fun quickControlCircuits(site: SiteSnapshot, max: Int = 4): List<CircuitState> {
    if (!site.capabilities.supports(DomainCommandKind.SET_CIRCUIT)) return emptyList()
    val eligible = site.circuits.filter {
        it.isControllable &&
            it.id in site.capabilities.controllableCircuits &&
            it.visibility == CircuitVisibility.PRIMARY
    }

    val result = mutableListOf<CircuitState>()
    val everydayRoles = listOf(CircuitRole.POOL, CircuitRole.SPA, CircuitRole.CLEANER)
    for (slot in everydayRoles) {
        val pick = eligible
            .filter { effectiveQuickRole(it) == slot }
            // Metadata-confirmed role beats a name-inferred one; then the cleanest
            // (undecorated) display name, so Home never shows technical suffixes.
            .sortedWith(compareBy({ if (it.role == slot) 0 else 1 }, { it.displayName }))
            .firstOrNull()
        if (pick != null) result += pick
    }

    fun fillPriority(c: CircuitState): Int = if (c.isOn) 0 else 1
    val taken = result.map { it.id }.toSet()
    val rest = eligible
        .filter { it.id !in taken && effectiveQuickRole(it) == null }
        .sortedWith(compareBy({ fillPriority(it) }, { it.displayName }))
    for (c in rest) {
        if (result.size >= max) break
        result += c
    }
    return result.take(max)
}

/**
 * The everyday-role slot a circuit competes for on Home. Adapter-reported roles
 * win; for GENERIC/OTHER circuits the display name provides a conservative hint
 * (this is only used to prevent duplicate Home cards — never to merge, hide, or
 * command circuits).
 */
private fun effectiveQuickRole(c: CircuitState): CircuitRole? = when (c.role) {
    CircuitRole.POOL, CircuitRole.SPA, CircuitRole.CLEANER -> c.role
    CircuitRole.GENERIC, CircuitRole.OTHER -> {
        val name = c.displayName.lowercase()
        when {
            "pool" in name && "light" !in name -> CircuitRole.POOL
            "spa" in name && "light" !in name -> CircuitRole.SPA
            else -> null
        }
    }
    else -> null
}

/** Circuits currently running, in plain language order (controller-hidden excluded). */
fun runningCircuits(site: SiteSnapshot): List<CircuitState> =
    site.circuits.filter { it.isOn && it.visibility != CircuitVisibility.HIDDEN }

/**
 * Circuits for the Equipment tab: everything real, including equipment-only
 * secondaries — only controller-hidden (don't-show/invalid) circuits are excluded.
 */
fun equipmentCircuits(site: SiteSnapshot): List<CircuitState> =
    site.circuits.filter { it.visibility != CircuitVisibility.HIDDEN }

/** True when any body reports active heating. */
fun heatingActive(site: SiteSnapshot): Boolean = site.bodies.any { it.heatActive }

/** True when the Lights tab has anything real to offer. */
fun hasLightControls(site: SiteSnapshot): Boolean =
    site.lightPrograms.isNotEmpty() && site.capabilities.lightPrograms.isNotEmpty()

/** True when the Heat tab has anything real to offer. */
fun hasHeatControls(site: SiteSnapshot): Boolean =
    site.bodies.any { it.supportsHeat } && site.capabilities.heatCapableBodies.isNotEmpty()
