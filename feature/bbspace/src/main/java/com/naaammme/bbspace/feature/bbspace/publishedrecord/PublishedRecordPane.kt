package com.naaammme.bbspace.feature.bbspace.publishedrecord

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.SearchCapsuleField
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_COMMENT
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_LIVE_DANMAKU
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_VIDEO_DANMAKU
import com.naaammme.bbspace.core.model.PublishedRecord
import androidx.compose.ui.Alignment
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import kotlinx.coroutines.launch

@Composable
fun PublishedRecordPane(
    modifier: Modifier = Modifier,
    onOpenCommentDetail: (PublishedRecord) -> Unit = {},
    onOpenTarget: (PublishedRecord) -> Unit = {},
    vm: PublishedRecordViewModel = hiltViewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var pendingDelete by remember { mutableStateOf<PublishedRecord?>(null) }
    val shouldLoadMore by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - LOAD_MORE_TRIGGER_OFFSET
        }
    }

    LaunchedEffect(vm) {
        vm.load()
    }

    LaunchedEffect(shouldLoadMore, state.isLoading, state.isLoadingMore, state.hasMore) {
        if (shouldLoadMore && !state.isLoading && !state.isLoadingMore && state.hasMore && state.items.isNotEmpty()) {
            vm.loadMore()
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PublishedRecordFilterBar(
            keyword = state.keywordInput,
            selectedKind = state.selectedKind,
            sortDesc = state.sortDesc,
            onKeywordChange = vm::updateKeywordInput,
            onSearch = vm::search,
            onSelectKind = vm::selectKind,
            onToggleSort = vm::toggleSort
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(0.dp)
        ) {
            when {
                state.error != null -> {
                    item {
                        StateMessageCard(
                            text = state.error.orEmpty(),
                            isError = true
                        )
                    }
                }

                state.items.isEmpty() && !state.isLoading -> {
                    item {
                        StateMessageCard(
                            text = if (state.queryKeyword.isNotEmpty() || state.selectedKind != null) {
                                "没有匹配的记录"
                            } else {
                                "还没有本地发布记录"
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                else -> {
                    items(
                        items = state.items,
                        key = { it.key }
                    ) { item ->
                        PublishedRecordCard(
                            item = item,
                            onCheck = { vm.checkComment(item.itemId) },
                            onOpenTarget = onOpenTarget,
                            onClick = item.takeIf { it.kind == PUBLISHED_RECORD_KIND_COMMENT }
                                ?.let { { onOpenCommentDetail(it) } },
                            onDelete = { pendingDelete = item }
                        )
                    }
                }
            }

            if (!state.hasMore && state.items.isNotEmpty() && !state.isLoadingMore) {
                item {
                    StateMessageCard(text = "已经到底了")
                }
            }
        }
    }

    pendingDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除记录") },
            text = { Text("只会删除本地记录,不会影响服务器上的内容") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            vm.delete(item.key)
                        }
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

private val recordKindOptions = listOf(
    null to "全部",
    PUBLISHED_RECORD_KIND_COMMENT to "评论",
    PUBLISHED_RECORD_KIND_VIDEO_DANMAKU to "视频弹幕",
    PUBLISHED_RECORD_KIND_LIVE_DANMAKU to "直播弹幕"
)

@Composable
private fun PublishedRecordFilterBar(
    keyword: String,
    selectedKind: Int?,
    sortDesc: Boolean,
    onKeywordChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelectKind: (Int?) -> Unit,
    onToggleSort: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var filterExpanded by remember { mutableStateOf(false) }
    val filterLabel = when (selectedKind) {
        PUBLISHED_RECORD_KIND_COMMENT -> "评论"
        PUBLISHED_RECORD_KIND_VIDEO_DANMAKU -> "视频弹幕"
        PUBLISHED_RECORD_KIND_LIVE_DANMAKU -> "直播弹幕"
        else -> "筛选"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SearchCapsuleField(
            value = keyword,
            onValueChange = onKeywordChange,
            placeholder = "搜索发布内容",
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    focusManager.clearFocus()
                    onSearch()
                }
            )
        )
        Box {
            TextButton(onClick = { filterExpanded = true }) {
                Text(filterLabel)
            }
            DropdownMenu(
                expanded = filterExpanded,
                onDismissRequest = { filterExpanded = false }
            ) {
                recordKindOptions.forEach { (kind, label) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = label,
                                color = if (selectedKind == kind) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        },
                        onClick = {
                            filterExpanded = false
                            onSelectKind(kind)
                        }
                    )
                }
            }
        }
        TextButton(onClick = onToggleSort) {
            Text(if (sortDesc) "最新" else "最早")
        }
    }
}

@Composable
private fun PublishedRecordCard(
    item: PublishedRecord,
    onCheck: () -> Unit,
    onOpenTarget: (PublishedRecord) -> Unit,
    onClick: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    val cardContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = item.content.ifBlank { "(空内容)" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${item.senderName} · ${formatCommentTime(item.ctime)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = buildRecordMeta(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (item.imageListJson != null || item.rootId != 0L || item.parentId != 0L) {
                Text(
                    text = if (item.rootId == 0L && item.parentId == 0L) {
                        "包含图片"
                    } else {
                        "回复评论"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (item.kind == PUBLISHED_RECORD_KIND_COMMENT) {
                    TextButton(onClick = onCheck) {
                        Text("检查评论")
                    }
                } else {
                    TextButton(onClick = { onOpenTarget(item) }) {
                        Text("打开")
                    }
                }
                TextButton(onClick = onDelete) {
                    Text("删除")
                }
            }
        }
    }

    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            cardContent()
        }
    } else {
        Card(
            modifier = Modifier.fillMaxWidth()
        ) {
            cardContent()
        }
    }
}

private fun formatCommentTime(ctime: Long): String {
    if (ctime <= 0L) return "--"
    return DateFormat.format("yyyy-MM-dd HH:mm:ss", ctime * 1000L).toString()
}

private fun buildRecordMeta(item: PublishedRecord): String {
    return when (item.kind) {
        PUBLISHED_RECORD_KIND_COMMENT -> when (item.isBanned) {
            true -> "被shadowban或删除"
            false -> "评论状态正常"
            null -> "未检查状态"
        }
        PUBLISHED_RECORD_KIND_VIDEO_DANMAKU -> "视频弹幕"
        PUBLISHED_RECORD_KIND_LIVE_DANMAKU -> "直播弹幕 · room ${item.targetId}"
        else -> "记录"
    }
}

private const val LOAD_MORE_TRIGGER_OFFSET = 3
