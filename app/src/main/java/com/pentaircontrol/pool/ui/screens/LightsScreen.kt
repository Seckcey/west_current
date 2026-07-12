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
import com.pentaircontrol.pool.domain.LightCommand
import com.pentaircontrol.pool.ui.theme.PoolAccent
import com.pentaircontrol.pool.ui.theme.PoolAqua
import com.pentaircontrol.pool.ui.theme.PoolCard
import com.pentaircontrol.pool.ui.theme.PoolDeep
import com.pentaircontrol.pool.ui.theme.PoolTeal
import com.pentaircontrol.pool.ui.theme.PoolWarm

@Composable
fun LightsScreen(
    controlsEnabled: Boolean,
    onCommand: (LightCommand) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Color lights",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            if (controlsEnabled) {
                "Commands are confirmed after the session remains healthy — light shows may not appear as discrete equipment state."
            } else {
                "Controls paused — connection is not live."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(LightCommand.entries) { cmd ->
                val colors = when (cmd) {
                    LightCommand.ALL_OFF -> ButtonDefaults.buttonColors(
                        containerColor = PoolDeep,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                    LightCommand.ALL_ON, LightCommand.WHITE -> ButtonDefaults.buttonColors(
                        containerColor = PoolAccent,
                        contentColor = PoolDeep
                    )
                    LightCommand.PARTY, LightCommand.ROMANCE, LightCommand.SUNSET ->
                        ButtonDefaults.buttonColors(containerColor = PoolWarm, contentColor = PoolDeep)
                    LightCommand.BLUE, LightCommand.CARIBBEAN, LightCommand.ROYAL ->
                        ButtonDefaults.buttonColors(containerColor = PoolTeal, contentColor = PoolAqua)
                    else -> ButtonDefaults.buttonColors(
                        containerColor = PoolCard,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                }
                Button(
                    onClick = { onCommand(cmd) },
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = colors
                ) {
                    Text(cmd.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
