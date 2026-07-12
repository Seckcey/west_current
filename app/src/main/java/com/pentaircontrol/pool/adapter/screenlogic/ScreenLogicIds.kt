package com.pentaircontrol.pool.adapter.screenlogic

import com.pentaircontrol.pool.domain.BodyId
import com.pentaircontrol.pool.domain.CircuitId
import com.pentaircontrol.pool.domain.LightProgramId

/**
 * ScreenLogic-qualified opaque domain IDs.
 * Protocol integers stay inside this adapter boundary only.
 */
object ScreenLogicIds {
    const val ADAPTER_ID = "pentair.screenlogic"

    fun body(protocolIndex: Int): BodyId =
        BodyId("screenlogic:body:$protocolIndex")

    fun circuit(protocolId: Int): CircuitId =
        CircuitId("screenlogic:circuit:$protocolId")

    fun lightProgram(key: String): LightProgramId =
        LightProgramId("screenlogic:light:$key")

    /** Extract protocol body index for wire encoding only. */
    fun protocolBodyIndex(id: BodyId): Int? {
        val prefix = "screenlogic:body:"
        if (!id.value.startsWith(prefix)) return null
        return id.value.removePrefix(prefix).toIntOrNull()
    }

    /** Extract protocol circuit id for wire encoding only. */
    fun protocolCircuitId(id: CircuitId): Int? {
        val prefix = "screenlogic:circuit:"
        if (!id.value.startsWith(prefix)) return null
        return id.value.removePrefix(prefix).toIntOrNull()
    }

    fun lightKey(id: LightProgramId): String? {
        val prefix = "screenlogic:light:"
        if (!id.value.startsWith(prefix)) return null
        return id.value.removePrefix(prefix)
    }
}
