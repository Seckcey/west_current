package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTarget
import com.pentaircontrol.pool.domain.LightTargetId

/**
 * ScreenLogic-declared light programs and their protocol integers.
 * Not part of the vendor-neutral domain enum.
 *
 * ScreenLogic exposes a single global lighting group for color light commands
 * (`screenlogic:lights:all`). Future multi-zone systems may use multiple targets.
 */
object ScreenLogicLightPrograms {

    val ALL_LIGHTS_TARGET_ID: LightTargetId = LightTargetId("screenlogic:lights:all")

    data class Entry(
        val key: String,
        val displayName: String,
        val category: LightActionCategory,
        val protocolCode: Int
    )

    private val entries: List<Entry> = listOf(
        Entry("all_off", "All Off", LightActionCategory.OFF, 0),
        Entry("all_on", "All On", LightActionCategory.ON, 1),
        Entry("color_set", "Color Set", LightActionCategory.SET_PROGRAM, 2),
        Entry("color_sync", "Color Sync", LightActionCategory.SYNCHRONIZE, 3),
        Entry("color_swim", "Color Swim", LightActionCategory.SET_PROGRAM, 4),
        Entry("party", "Party", LightActionCategory.SET_PROGRAM, 5),
        Entry("romance", "Romance", LightActionCategory.SET_PROGRAM, 6),
        Entry("caribbean", "Caribbean", LightActionCategory.SET_PROGRAM, 7),
        Entry("american", "American", LightActionCategory.SET_PROGRAM, 8),
        Entry("sunset", "Sunset", LightActionCategory.SET_PROGRAM, 9),
        Entry("royal", "Royal", LightActionCategory.SET_PROGRAM, 10),
        Entry("save", "Save Color", LightActionCategory.OTHER, 11),
        Entry("recall", "Recall Color", LightActionCategory.RECALL, 12),
        Entry("blue", "Blue", LightActionCategory.SET_PROGRAM, 13),
        Entry("green", "Green", LightActionCategory.SET_PROGRAM, 14),
        Entry("red", "Red", LightActionCategory.SET_PROGRAM, 15),
        Entry("white", "White", LightActionCategory.SET_PROGRAM, 16),
        Entry("magenta", "Magenta", LightActionCategory.SET_PROGRAM, 17),
        Entry("thumper", "Thumper", LightActionCategory.SET_PROGRAM, 18),
        Entry("next_mode", "Next Mode", LightActionCategory.OTHER, 19),
        Entry("reset", "Reset", LightActionCategory.OTHER, 20),
        Entry("hold", "Hold", LightActionCategory.HOLD, 21)
    )

    fun domainPrograms(): List<LightProgram> = entries.map {
        LightProgram(
            id = ScreenLogicIds.lightProgram(it.key),
            displayName = it.displayName,
            category = it.category,
            adapterId = ScreenLogicIds.ADAPTER_ID,
            targetId = ALL_LIGHTS_TARGET_ID
        )
    }

    fun domainTargets(): List<LightTarget> {
        val programs = domainPrograms()
        return listOf(
            LightTarget(
                id = ALL_LIGHTS_TARGET_ID,
                displayName = "All Lights",
                adapterId = ScreenLogicIds.ADAPTER_ID,
                programIds = programs.map { it.id }.toSet()
            )
        )
    }

    fun protocolCode(id: LightProgramId): Int? {
        val key = ScreenLogicIds.lightKey(id) ?: return null
        return entries.find { it.key == key }?.protocolCode
    }

    fun allIds() = domainPrograms().map { it.id }.toSet()
}
