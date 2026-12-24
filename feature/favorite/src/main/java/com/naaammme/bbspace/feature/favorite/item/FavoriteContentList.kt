package com.naaammme.bbspace.feature.favorite.item

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.CoverImage
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.designsystem.component.VideoListCardSkeleton
import com.naaammme.bbspace.core.model.FavoriteContentItem
import com.naaammme.bbspace.core.model.FavoriteContentTarget
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.core.navigation.open
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

@Composable
fun FavoriteContentList(
    items: List<FavoriteContentItem>,
    isLoadingMore: Boolean,
    errorMessage: String?,
    errorOnLoadMore: Boolean,
    canLoadMore: Boolean,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onDeleteItem: (FavoriteContentItem) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    val navigator = LocalContentNavigator.current
    val shouldLoadMore by rememberUpdatedState(canLoadMore)
    val hasLoadMoreError by rememberUpdatedState(errorOnLoadMore)
    var pendingDelete by remember { mutableStateOf<FavoriteContentItem?>(null) }

    LaunchedEffect(listState) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            total to last
        }
            .distinctUntilChanged()
            .filter { (total, last) ->
                shouldLoadMore &&
                    !hasLoadMoreError &&
                    total > 0 &&
                    last >= total - LOAD_MORE_TRIGGER_OFFSET
            }
            .collect {
                onLoadMore()
            }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(
            items = items,
            key = { it.key },
            contentType = { it.otype }
        ) { item ->
            FavoriteContentCard(
                item = item,
                onOpenContent = navigator::open,
                onLongClick = { pendingDelete = item }
            )
        }

        if (isLoadingMore) {
            items(
                count = LOAD_MORE_SKELETON_COUNT,
                key = { index -> "favorite_content_loading_$index" },
                contentType = { "loading" }
            ) {
                VideoListCardSkeleton()
            }
        }

        if (errorMessage != null && errorOnLoadMore) {
            item(
                key = "favorite_content_error",
                contentType = "error"
            ) {
                StateMessageCard(
                    text = errorMessage.ifBlank { "加载收藏失败" },
                    isError = true,
                    actionText = "重试",
                    onAction = onRetry
                )
            }
        }
    }

    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除收藏") },
            text = { Text("确认删除 ${item.title} 吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteItem(item)
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteContentCard(
    item: FavoriteContentItem,
    onOpenContent: (FavoriteContentTarget) -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        FavoriteContent(
            item = item,
            modifier = Modifier.combinedClickable(
                onClick = { item.target?.let(onOpenContent) },
                onLongClick = onLongClick,
                onLongClickLabel = "删除收藏"
            )
        )
    }
}

@Composable
private fun FavoriteContent(
    item: FavoriteContentItem,
    modifier: Modifier = Modifier
) {
    val meta = buildMetaLine(item)
    val ownerName = item.ownerName?.takeIf { it.isNotBlank() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CoverImage(
            url = item.cover,
            contentDescription = null,
            modifier = Modifier
                .weight(0.38f)
                .aspectRatio(16f / 10f)
        ) {
            item.playbackDesc?.let { text ->
                Text(
                    text = text,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.56f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            ownerName?.let { name ->
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun buildMetaLine(item: FavoriteContentItem): String {
    return buildList {
        item.typeDesc?.takeIf { it.isNotBlank() }?.let(::add)
        item.viewText?.takeIf { it.isNotBlank() }?.let { add("播放 $it") }
        item.danmakuText?.takeIf { it.isNotBlank() }?.let { add("弹幕 $it") }
        if (item.isInvalid) add("已失效")
    }.joinToString(" · ")
}

private const val LOAD_MORE_SKELETON_COUNT = 2
private const val LOAD_MORE_TRIGGER_OFFSET = 3
