package com.naaammme.bbspace.feature.comment.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.feature.comment.component.CommentReplyAction
import com.naaammme.bbspace.feature.comment.component.ThreadReplyCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentDialogPane(
    state: CommentDialogState,
    listState: LazyListState,
    currentMid: Long,
    upMid: Long,
    busyReplyIds: Set<Long>,
    onReplyAction: (CommentReplyAction) -> Unit,
    onDismiss: () -> Unit,
    onLoadMore: () -> Unit,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    isDetailMode: Boolean = false
) {
    val stateHolder by rememberUpdatedState(state)
    val shouldLoadMore by remember(listState) {
        derivedStateOf {
            val cur = stateHolder
            val total = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            cur.hasMore &&
                !cur.loading &&
                !cur.loadingMore &&
                cur.loadMoreError.isNullOrBlank() &&
                cur.items.isNotEmpty() &&
                total > 0 &&
                last >= total - 3
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) onLoadMore()
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text("对话列表", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                windowInsets = if (!isDetailMode) WindowInsets(0.dp) else TopAppBarDefaults.windowInsets
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp + bottomPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when {
                    !state.error.isNullOrBlank() && state.items.isEmpty() -> item(key = "dialog_error") {
                        StateMessageCard(text = state.error, isError = true)
                    }
                    state.items.isEmpty() && !state.loading -> item(key = "dialog_empty") {
                        StateMessageCard("暂无对话")
                    }
                    else -> items(items = state.items, key = { it.rpid }, contentType = { "reply" }) { reply ->
                        ThreadReplyCard(
                            reply = reply,
                            currentMid = currentMid,
                            upMid = upMid,
                            isBusy = reply.rpid in busyReplyIds,
                            onAction = onReplyAction
                        )
                    }
                }
                if (!state.loadMoreError.isNullOrBlank()) {
                    item(key = "dialog_load_more_error") {
                        StateMessageCard(text = state.loadMoreError, isError = true)
                    }
                }
            }
        }
    }
}
