package com.pentaircontrol.pool.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.domain.LightActionCategory
import com.pentaircontrol.pool.domain.LightProgram
import com.pentaircontrol.pool.domain.LightProgramId
import com.pentaircontrol.pool.domain.LightTargetId
import com.pentaircontrol.pool.domain.SiteSnapshot
import com.pentaircontrol.pool.ui.components.EmptyState
import com.pentaircontrol.pool.ui.components.SectionHeader
import com.pentaircontrol.pool.ui.components.StatusBanner
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/**
 * Lights tab. Programs come only from adapter-reported state, grouped by light
 * target and by kind of action. Honest feedback: these controllers don't report
 * the active program, so commands are shown as sent — never as confirmed.
 */
@Composable
fun LightsScreen(
    site: SiteSnapshot,
    controlsEnabled: Boolean,
    pendingTargetIds: Set<LightTargetId>,
    onProgram: (LightProgramId, LightTargetId) -> Unit
) {
    val programs = site.lightPrograms
    if (programs.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.Lightbulb,
            title = "No light controls",
            body = "This system doesn't report any controllable lights.",
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatusBanner(
            icon = Icons.Outlined.Info,
            title = "Lights don't report back",
            detail = "Your controller accepts light commands but can't say which " +
                "program is active. WestCurrent shows commands as sent, not confirmed.",
            color = WestCurrentTheme.status.sentUnverified
        )

        if (!controlsEnabled) {
            Text(
                "Controls are paused because the connection isn't live.",
                color = WestCurrentTheme.status.stale,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        val byTarget = programs.groupBy { it.targetId }
        val showTargetNames = byTarget.size > 1
        byTarget.forEach { (targetId, targetPrograms) ->
            val targetName = site.lightTarget(targetId)?.displayName
            if (showTargetNames && targetName != null) {
                SectionHeader(targetName)
            }
            val pending = targetId in pendingTargetIds
            if (pending) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = WestCurrentTheme.status.pending
                    )
                    Text(
                        "Sending a light command…",
                        modifier = Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = WestCurrentTheme.status.pending
                    )
                }
            }
            ProgramGroups(
                programs = targetPrograms,
                enabled = controlsEnabled && !pending,
                onProgram = { onProgram(it, targetId) }
            )
        }
        Spacer(Modifier.height(20.dp))
    }
}

private fun categoryLabel(category: LightActionCategory): String = when (category) {
    LightActionCategory.ON, LightActionCategory.OFF -> "Power"
    LightActionCategory.SET_PROGRAM -> "Color programs"
    LightActionCategory.SYNCHRONIZE -> "Synchronize"
    LightActionCategory.HOLD, LightActionCategory.RECALL -> "Hold & recall colors"
    LightActionCategory.OTHER -> "More"
}

private val categoryOrder = listOf(
    "Power", "Color programs", "Synchronize", "Hold & recall colors", "More"
)

@Composable
private fun ProgramGroups(
    programs: List<LightProgram>,
    enabled: Boolean,
    onProgram: (LightProgramId) -> Unit
) {
    val grouped = programs.groupBy { categoryLabel(it.category) }
    categoryOrder.forEach { label ->
        val group = grouped[label] ?: return@forEach
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
        group.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowItems.forEach { program ->
                    ProgramButton(
                        program = program,
                        enabled = enabled,
                        onClick = { onProgram(program.id) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ProgramButton(
    program: LightProgram,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isPrimaryAction = program.category == LightActionCategory.ON ||
        program.category == LightActionCategory.SET_PROGRAM
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 56.dp),
        shape = RoundedCornerShape(14.dp),
        colors = if (isPrimaryAction) {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        } else {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        }
    ) {
        Text(
            program.displayName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}
