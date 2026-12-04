package com.naaammme.bbspace.feature.video.interaction

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.video.VideoInteractionTarget

private const val TRIPLE_HOLD_MILLIS = 3_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoActions(
    viewModel: VideoInteractionViewModel,
    biz: PlayBiz,
    target: VideoInteractionTarget?,
    onDownloadClick: () -> Unit
) {
    val state = viewModel.detail ?: return
    val stat = state.stat
    val reactionTarget = target?.takeIf { biz == PlayBiz.UGC }
    val liked = reactionTarget != null && state.isLiked
    val hasCoin = reactionTarget != null && state.hasCoin
    var showCoinDialog by remember { mutableStateOf(false) }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (stat != null || reactionTarget != null) {
            val configuration = LocalViewConfiguration.current
            val likeConfiguration = remember(configuration) {
                object : ViewConfiguration by configuration {
                    override val longPressTimeoutMillis = TRIPLE_HOLD_MILLIS
                }
            }
            CompositionLocalProvider(LocalViewConfiguration provides likeConfiguration) {
                ActionChip(
                    label = if (liked) "已点赞" else "点赞",
                    value = stat?.like,
                    selected = liked,
                    onClick = reactionTarget?.let { { viewModel.toggleLike(it) } },
                    onLongClick = reactionTarget?.let { { viewModel.triple(it) } }
                )
            }
        }
        if (reactionTarget != null) {
            ActionChip(
                label = if (state.isDisliked) "已点踩" else "点踩",
                selected = state.isDisliked,
                onClick = { viewModel.toggleDislike(reactionTarget) }
            )
        }
        if (stat != null || reactionTarget != null) {
            ActionChip(
                label = if (hasCoin) "已投币" else "投币",
                value = stat?.coin,
                selected = hasCoin,
                onClick = if (reactionTarget != null) ({ showCoinDialog = true }) else null
            )
        }
        if (target != null && target.actionId != null && biz != PlayBiz.PUGV) {
            ActionChip(
                label = if (state.isFavorite) "已收藏" else "收藏",
                value = stat?.fav,
                selected = state.isFavorite,
                onClick = { viewModel.openFavorites(biz, target) }
            )
        }
        stat?.let { ActionChip("分享", it.share) }
        ActionChip(
            label = "下载",
            onClick = onDownloadClick
        )
    }
    if (showCoinDialog && reactionTarget != null) {
        AlertDialog(
            onDismissRequest = { showCoinDialog = false },
            title = { Text("投币") },
            confirmButton = {
                Row {
                    for (count in 1..2) {
                        TextButton(
                            onClick = {
                                showCoinDialog = false
                                viewModel.addCoins(reactionTarget, count)
                            }
                        ) { Text("投 $count 枚") }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showCoinDialog = false }) { Text("取消") }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActionChip(
    label: String,
    value: String? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null
) {
    Surface(
        modifier = if (onClick != null) {
            Modifier.combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick != null) "一键三连" else null
            )
        } else {
            Modifier
        },
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minWidth = 76.dp, minHeight = 36.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = if (value == null) {
                    MaterialTheme.typography.titleSmall
                } else {
                    MaterialTheme.typography.labelMedium
                }
            )
            value?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.titleSmall
                )
            }
        }
    }
}
