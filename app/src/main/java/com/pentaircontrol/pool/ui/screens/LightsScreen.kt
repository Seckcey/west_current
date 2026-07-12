package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolAqua
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolTeal
import com.pentaircontrol.pool.ui.theme.PoolWarm

@Composable
fun LightsScreen(
    programs: List<LightProgram>,
    controlsEnabled: Boolean,
    onProgram: (LightProgramId, LightTargetId) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Lights",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            if (programs.isEmpty()) {
                "No light programs available from the active adapter."
            } else if (controlsEnabled) {
                "Programs and targets come from the connected system. " +
                    "Light actions are sent but not confirmed as applied — " +
                    "this controller does not report the active program."
            } else {
                "Controls paused — connection is not live."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )

        if (programs.isEmpty()) return

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(programs, key = { it.id.value }) { program ->
                val colors = when (program.category) {
                    LightActionCategory.OFF -> ButtonDefaults.buttonColors(
                        containerColor = PoolDeep,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                    LightActionCategory.ON -> ButtonDefaults.buttonColors(
                        containerColor = PoolAccent,
                        contentColor = PoolDeep
                    )
                    LightActionCategory.SET_PROGRAM -> ButtonDefaults.buttonColors(
                        containerColor = PoolTeal,
                        contentColor = PoolAqua
                    )
                    LightActionCategory.HOLD, LightActionCategory.RECALL ->
                        ButtonDefaults.buttonColors(containerColor = PoolWarm, contentColor = PoolDeep)
                    else -> ButtonDefaults.buttonColors(
                        containerColor = PoolCard,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
                Button(
                    onClick = { onProgram(program.id, program.targetId) },
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = colors
                ) {
                    Text(program.displayName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
