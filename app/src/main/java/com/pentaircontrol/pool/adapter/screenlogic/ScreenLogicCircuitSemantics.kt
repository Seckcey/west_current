package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.CircuitRole
import com.pentaircontrol.pool.domain.CircuitVisibility
import com.pentaircontrol.pool.protocol.ControllerConfigDecoder.CircuitConfigRecord

/**
 * Semantic interpretation of ScreenLogic circuit configuration metadata.
 * All protocol integers stay inside this adapter; Compose UI only ever sees
 * the vendor-neutral [CircuitRole]/[CircuitVisibility] and preformatted
 * diagnostic strings.
 *
 * Function and interface code tables follow the community references
 * (screenlogicpy / node-screenlogic).
 */
object ScreenLogicCircuitSemantics {

    /** ScreenLogic interface groups (UI grouping the official app uses). */
    enum class InterfaceGroup(val label: String) {
        POOL("Pool"),
        SPA("Spa"),
        FEATURES("Features"),
        SYNC_SWIM("Sync Swim"),
        LIGHTS("Lights"),
        DONT_SHOW("Do Not Show"),
        INVALID("Invalid"),
        OTHER("Other")
    }

    fun interfaceGroupFor(interfaceCode: Int): InterfaceGroup = when (interfaceCode) {
        0 -> InterfaceGroup.POOL
        1 -> InterfaceGroup.SPA
        2 -> InterfaceGroup.FEATURES
        3 -> InterfaceGroup.SYNC_SWIM
        4 -> InterfaceGroup.LIGHTS
        5 -> InterfaceGroup.DONT_SHOW
        6 -> InterfaceGroup.INVALID
        else -> InterfaceGroup.OTHER
    }

    /**
     * Semantic role from the circuit function code. Light-family functions
     * (dimmers, SAm/SAL, IntelliBrite, MagicStream, color wheel) all map to
     * [CircuitRole.LIGHT]. A generic-function circuit on the Features interface
     * becomes [CircuitRole.FEATURE].
     */
    fun roleFor(record: CircuitConfigRecord?): CircuitRole {
        if (record == null) return CircuitRole.GENERIC
        return when (record.functionCode) {
            0 -> if (interfaceGroupFor(record.interfaceCode) == InterfaceGroup.FEATURES) {
                CircuitRole.FEATURE
            } else {
                CircuitRole.GENERIC
            }
            1 -> CircuitRole.SPA
            2 -> CircuitRole.POOL
            3 -> CircuitRole.SECOND_SPA
            4 -> CircuitRole.SECOND_POOL
            5, 6, 15 -> CircuitRole.CLEANER
            7, 8, 9, 10, 11, 12, 16, 17, 19 -> CircuitRole.LIGHT
            13 -> CircuitRole.VALVE
            14 -> CircuitRole.SPILLWAY
            else -> CircuitRole.OTHER
        }
    }

    /**
     * Conservative visibility:
     * - Hidden only when the controller explicitly says don't-show or invalid.
     * - Second Pool / Second Spa stay real equipment but off the Home surface.
     * - Everything else (including circuits with no config record) stays PRIMARY —
     *   absence of metadata is never a reason to hide hardware.
     */
    fun visibilityFor(record: CircuitConfigRecord?): CircuitVisibility {
        if (record == null) return CircuitVisibility.PRIMARY
        return when {
            interfaceGroupFor(record.interfaceCode) == InterfaceGroup.DONT_SHOW ||
                interfaceGroupFor(record.interfaceCode) == InterfaceGroup.INVALID ->
                CircuitVisibility.HIDDEN
            roleFor(record) == CircuitRole.SECOND_POOL ||
                roleFor(record) == CircuitRole.SECOND_SPA ->
                CircuitVisibility.EQUIPMENT_ONLY
            else -> CircuitVisibility.PRIMARY
        }
    }

    /** Human label for a role, or null when the role carries no useful name. */
    fun roleLabel(role: CircuitRole): String? = when (role) {
        CircuitRole.POOL -> "Pool"
        CircuitRole.SECOND_POOL -> "Second Pool"
        CircuitRole.SPA -> "Spa"
        CircuitRole.SECOND_SPA -> "Second Spa"
        CircuitRole.CLEANER -> "Cleaner"
        CircuitRole.LIGHT -> "Light"
        CircuitRole.VALVE -> "Valve"
        CircuitRole.SPILLWAY -> "Spillway"
        CircuitRole.FEATURE -> "Feature"
        CircuitRole.GENERIC, CircuitRole.OTHER -> null
    }

    /** Diagnostics-only technical description. Protocol integers allowed here. */
    fun technicalDetail(protocolId: Int, record: CircuitConfigRecord?): String {
        if (record == null) {
            return "protocol $protocolId · no config record"
        }
        val group = interfaceGroupFor(record.interfaceCode)
        return "protocol $protocolId · function ${record.functionCode} " +
            "(${roleLabel(roleFor(record)) ?: "Generic"}) · " +
            "interface ${record.interfaceCode} (${group.label}) · " +
            "device ${record.deviceId} · flags ${record.flags} · " +
            "runtime ${record.defaultRuntimeSeconds}s"
    }

    /**
     * Disambiguate duplicate display names among distinct circuits.
     *
     * Input: (protocolId, baseName, role, visibility) per circuit, in protocol
     * order. Output per circuit: final display name plus whether a technical
     * "· Circuit N" suffix was needed (suffixed labels are kept off the Home
     * surface by the mapper). Within a group sharing the same base name
     * (case-insensitive):
     * 1. The member whose semantic role actually matches the shared name keeps
     *    the clean base name; ties break by PRIMARY visibility, everyday role,
     *    then lowest protocol ID — so Home always gets an unsuffixed label.
     * 2. Others take, in order of preference: a role label that differs from the
     *    base name, the dual-speed safe ID-fallback ("Pool Low"/"Pool High" for
     *    the well-known 505/508 pump pair only — positional factory defaults for
     *    other IDs may contradict real wiring), and finally
     *    "base · Circuit <protocolId>".
     * Alternate labels are checked against **every** circuit name in the snapshot
     * (not just the group), so a relabel can never collide with another circuit's
     * genuine configured name. Distinct IDs are never merged.
     */
    fun disambiguateNames(
        circuits: List<NameCandidate>
    ): Map<Int, NameDecision> {
        val result = mutableMapOf<Int, NameDecision>()
        val groups = circuits.groupBy { it.baseName.trim().lowercase() }
        // Global collision set: every base name in the snapshot, plus every label
        // assigned so far. An alternate label may never equal any of these.
        val used = circuits.map { it.baseName.trim().lowercase() }.toMutableSet()
        for ((_, group) in groups) {
            if (group.size == 1) {
                result[group[0].protocolId] = NameDecision(group[0].baseName, suffixed = false)
                continue
            }
            val ordered = group.sortedWith(
                compareBy(
                    // The circuit whose role IS the shared name wins the clean label
                    // (a Pool-function circuit named "Pool" beats a Spa-function one).
                    { if (roleLabel(it.role)?.equals(it.baseName.trim(), true) == true) 0 else 1 },
                    { visibilityRank(it.visibility) },
                    { roleRank(it.role) },
                    { it.protocolId }
                )
            )
            ordered.forEachIndexed { index, c ->
                val decision = if (index == 0) {
                    NameDecision(c.baseName, suffixed = false)
                } else {
                    pickAlternateLabel(c, used)
                }
                used += decision.label.lowercase()
                result[c.protocolId] = decision
            }
        }
        return result
    }

    data class NameCandidate(
        val protocolId: Int,
        val baseName: String,
        val role: CircuitRole,
        val visibility: CircuitVisibility
    )

    data class NameDecision(
        val label: String,
        /** True when the label needed a technical "· Circuit N" suffix. */
        val suffixed: Boolean
    )

    /** The only IDs whose positional factory-default names are trusted for
     *  relabeling: the well-known dual-speed pump pair. */
    private val SAFE_FALLBACK_IDS = setOf(505, 508)

    private fun pickAlternateLabel(c: NameCandidate, used: Set<String>): NameDecision {
        val role = roleLabel(c.role)
        if (role != null &&
            !role.equals(c.baseName, ignoreCase = true) &&
            role.lowercase() !in used
        ) {
            return NameDecision(role, suffixed = false)
        }
        if (c.protocolId in SAFE_FALLBACK_IDS) {
            val fallback = com.pentaircontrol.pool.protocol.ControllerConfigDecoder
                .fallbackName(c.protocolId)
            if (!fallback.equals(c.baseName, ignoreCase = true) &&
                fallback.lowercase() !in used
            ) {
                return NameDecision(fallback, suffixed = false)
            }
        }
        // Globally unique: configured names cannot contain "·" (sanitizer allows
        // ASCII 32..126 only) and protocol IDs are unique after dedup.
        return NameDecision("${c.baseName} · Circuit ${c.protocolId}", suffixed = true)
    }

    private fun visibilityRank(v: CircuitVisibility): Int = when (v) {
        CircuitVisibility.PRIMARY -> 0
        CircuitVisibility.EQUIPMENT_ONLY -> 1
        CircuitVisibility.HIDDEN -> 2
    }

    private fun roleRank(role: CircuitRole): Int = when (role) {
        CircuitRole.POOL, CircuitRole.SPA -> 0
        CircuitRole.CLEANER -> 1
        CircuitRole.LIGHT, CircuitRole.FEATURE -> 2
        CircuitRole.GENERIC -> 3
        CircuitRole.SECOND_POOL, CircuitRole.SECOND_SPA -> 4
        CircuitRole.VALVE, CircuitRole.SPILLWAY, CircuitRole.OTHER -> 5
    }
}
