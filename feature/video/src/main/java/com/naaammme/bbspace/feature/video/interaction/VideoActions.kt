package com.naaammme.bbspace.feature.video.interaction

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.model.ResolvedVideoIds
import com.naaammme.bbspace.core.video.VideoInteractionTarget

private const val TRIPLE_HOLD_MILLIS = 3_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoActions(
    viewModel: VideoInteractionViewModel,
    biz: PlayBiz,
    ids: ResolvedVideoIds,
    target: VideoInteractionTarget?,
    onDownloadClick: () -> Unit
) {
    val state = viewModel.detail ?: return
    val context = LocalContext.current
    val stat = state.stat
    val reactionTarget = target?.takeIf { biz != PlayBiz.PUGV }
    val liked = reactionTarget != null && state.isLiked
    val hasCoin = reactionTarget != null && state.hasCoin
    val canShare = ids.aid > 0L || !ids.bvid.isNullOrBlank() || ids.epId > 0L || ids.seasonId > 0L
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
                    onLongClick = reactionTarget?.takeIf { biz == PlayBiz.UGC }?.let { { viewModel.triple(it) } }
                )
            }
        }
        if (reactionTarget != null && biz == PlayBiz.UGC) {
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
        if (stat != null || canShare) {
            ActionChip(
                label = "分享",
                value = stat?.share,
                onClick = if (canShare) ({ shareVideo(context, biz, ids, state.title) }) else null
            )
        }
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

private fun shareVideo(
    context: Context,
    biz: PlayBiz,
    ids: ResolvedVideoIds,
    title: String
) {
    val ugcUrl = ids.bvid?.takeIf(String::isNotBlank)?.let { "https://www.bilibili.com/video/$it" }
        ?: ids.aid.takeIf { it > 0L }?.let { "https://www.bilibili.com/video/av$it" }
    val url = when (biz) {
        PlayBiz.PGC -> ids.epId.takeIf { it > 0L }?.let { "https://www.bilibili.com/bangumi/play/ep$it" }
            ?: ids.seasonId.takeIf { it > 0L }?.let { "https://www.bilibili.com/bangumi/play/ss$it" }
            ?: ugcUrl
        PlayBiz.PUGV -> ids.epId.takeIf { it > 0L }?.let { "https://www.bilibili.com/cheese/play/ep$it" }
            ?: ids.seasonId.takeIf { it > 0L }?.let { "https://www.bilibili.com/cheese/play/ss$it" }
            ?: ugcUrl
        PlayBiz.UGC -> ugcUrl
    } ?: return
    val cleanTitle = title.trim()
    val shareText = if (cleanTitle.isNotEmpty()) "$cleanTitle\n$url" else url
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, shareText)
        if (cleanTitle.isNotEmpty()) {
            putExtra(Intent.EXTRA_SUBJECT, cleanTitle)
            putExtra(Intent.EXTRA_TITLE, cleanTitle)
        }
    }
    val chooser = Intent.createChooser(sendIntent, "分享视频").apply {
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    runCatching {
        context.startActivity(chooser)
    }.onFailure {
        Toast.makeText(context, "无法打开系统分享", Toast.LENGTH_SHORT).show()
    }
}
