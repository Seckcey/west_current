package com.pentaircontrol.pool.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pentaircontrol.pool.ui.presentation.DataLiveness
import com.pentaircontrol.pool.ui.presentation.StatusTone
import com.pentaircontrol.pool.ui.presentation.livenessLabel
import com.pentaircontrol.pool.ui.theme.WestCurrentTheme

/** Map a presentation tone to the themed semantic color. */
@Composable
fun statusToneColor(tone: StatusTone): Color = when (tone) {
    StatusTone.POSITIVE -> WestCurrentTheme.status.connected
    StatusTone.PROGRESS -> WestCurrentTheme.status.pending
    StatusTone.CAUTION -> WestCurrentTheme.status.stale
    StatusTone.PROBLEM -> WestCurrentTheme.status.failed
    StatusTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    StatusTone.SIMULATED -> WestCurrentTheme.status.sentUnverified
}

/**
 * Full-width status banner: icon + text (+ optional action). Meaning is carried by
 * the label text and icon; the tint is reinforcement only.
 */
@Composable
fun StatusBanner(
    icon: ImageVector,
    title: String,
    detail: String?,
    color: Color,
    modifier: Modifier = Modifier,
    inProgress: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (inProgress) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = color
            )
        } else {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(actionLabel, fontWeight = FontWeight.Bold, color = color)
            }
        }
    }
}

/** Small text pill stating how fresh the data is ("Live", "Demo data", "Last known"). */
@Composable
fun LivenessBadge(liveness: DataLiveness, modifier: Modifier = Modifier) {
    val label = livenessLabel(liveness) ?: return
    val color = when (liveness) {
        DataLiveness.LIVE -> WestCurrentTheme.status.connected
        DataLiveness.SIMULATED -> WestCurrentTheme.status.sentUnverified
        DataLiveness.STALE -> WestCurrentTheme.status.stale
        DataLiveness.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        label,
        modifier = modifier
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = color
    )
}

/** Section heading with consistent spacing. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(top = 8.dp, bottom = 2.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground
    )
}

/** Centered empty-state message. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp)
        )
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Horizontal spacer helper for icon/text rows. */
@Composable
fun HGap(width: Int = 8) {
    Spacer(Modifier.width(width.dp))
}

/**
 * Wall-clock that ticks every 30s so "Updated X min ago" stays honest even when
 * no new snapshots arrive (stale / reconnecting / failed states).
 */
@Composable
fun rememberNowMs(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        kotlinx.coroutines.delay(30_000)
        value = System.currentTimeMillis()
    }
}
