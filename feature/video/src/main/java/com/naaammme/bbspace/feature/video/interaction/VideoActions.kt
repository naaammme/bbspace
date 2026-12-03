package com.naaammme.bbspace.feature.video.interaction

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.model.VideoDetail

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoActions(
    detail: VideoDetail,
    isFavorite: Boolean,
    onDownloadClick: () -> Unit,
    onOpenFavorites: (() -> Unit)?
) {
    val stat = detail.stat
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        stat?.let {
            ActionChip("点赞", it.like)
            ActionChip("投币", it.coin)
        }
        if (onOpenFavorites != null) {
            ActionChip(
                label = if (isFavorite) "已收藏" else "收藏",
                value = stat?.fav,
                selected = isFavorite,
                onClick = onOpenFavorites
            )
        }
        stat?.let { ActionChip("分享", it.share) }
        ActionChip(
            label = "下载",
            onClick = onDownloadClick
        )
    }
}

@Composable
private fun ActionChip(
    label: String,
    value: String? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Surface(
        modifier = if (onClick != null) {
            Modifier.clickable(onClick = onClick)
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
