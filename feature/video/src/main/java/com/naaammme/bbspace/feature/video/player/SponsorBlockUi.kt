package com.naaammme.bbspace.feature.video.player

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockAction
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun SponsorBlockButton(
    stateFlow: StateFlow<SponsorBlockState>,
    onAction: (SponsorBlockAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val actions = remember(stateFlow) { stateFlow.map { it.action }.distinctUntilChanged() }
    val currentAction by actions.collectAsStateWithLifecycle(initialValue = null)
    val action = currentAction ?: return
    TextButton(
        onClick = { onAction(action) },
        modifier = modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
    ) {
        Text(
            when (action) {
                SponsorBlockAction.Skip -> "跳过广告"
                SponsorBlockAction.Undo -> "撤销跳过"
            }
        )
    }
}

@Composable
internal fun sponsorBlockTrackMarkers(
    stateFlow: StateFlow<SponsorBlockState>,
    durationMs: Long
): Modifier {
    val rangeChanges = remember(stateFlow) { stateFlow.map { it.ranges }.distinctUntilChanged() }
    val ranges by rangeChanges.collectAsStateWithLifecycle(initialValue = emptyList())
    if (ranges.isEmpty() || durationMs <= 0L) return Modifier
    return remember(ranges, durationMs) {
        Modifier.drawWithCache {
            val markers = ranges.mapNotNull { range ->
                val start = (range.startMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
                val end = (range.endMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
                if (end <= start) null else {
                    val left = if (layoutDirection == LayoutDirection.Rtl) 1f - end else start
                    Triple(
                        Color(range.category.color),
                        Offset(left * size.width, 0f),
                        Size((end - start) * size.width, size.height)
                    )
                }
            }
            onDrawWithContent {
                drawContent()
                markers.forEach { (color, offset, markerSize) ->
                    drawRect(color, topLeft = offset, size = markerSize)
                }
            }
        }
    }
}
