package com.pentaircontrol.pool.adapter.simulator

import com.pentaircontrol.pool.domain.AdapterConnectionTarget
import com.pentaircontrol.pool.domain.ConnectionPath

/**
 * Simulator-owned connection target. Not shared with ScreenLogic / future vendor packages.
 */
data class SimulatorConnectionTarget(
    val profileName: String = "Demo EasyTouch"
) : AdapterConnectionTarget {
    override val adapterId: String = SimulatorAdapter.ADAPTER_ID
    override val path: ConnectionPath = ConnectionPath.SIMULATOR
    override val displayLabel: String = "Simulator · $profileName"
}
