package com.naaammme.bbspace.feature.im

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.BiliPullToRefreshBox
import com.naaammme.bbspace.core.designsystem.component.FilledTabRow
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.ImSessionItem
import com.naaammme.bbspace.feature.im.component.ImSessionCard
import com.naaammme.bbspace.feature.im.conversation.ImConversationScreen
import com.naaammme.bbspace.feature.im.conversation.toConversationArgs
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun ImScreen(
    onOpenConversation: (ImSessionItem) -> Unit,
    onOpenMsgFeed: () -> Unit = {},
    vm: ImViewModel = hiltViewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val showDetailPane = state.isLoggedIn &&
        currentWindowAdaptiveInfo().windowSizeClass.isWidthAtLeastBreakpoint(600)
    var selectedKey by key(state.mid) {
        rememberSaveable { mutableStateOf<String?>(null) }
    }
    val selected = remember(showDetailPane, state.sessions, selectedKey) {
        if (showDetailPane && selectedKey != null) {
            state.sessions.firstOrNull { it.key == selectedKey }
        } else null
    }

    Row(modifier = Modifier.fillMaxSize()) {
        ImListPane(
            state = state,
            vm = vm,
            onOpenConversation = { item ->
                if (showDetailPane) selectedKey = item.key else onOpenConversation(item)
            },
            onOpenMsgFeed = onOpenMsgFeed,
            selectedKey = selected?.key,
            // 左栏需容纳主页面的悬浮导航和搜索按钮。
            modifier = if (showDetailPane) {
                Modifier.widthIn(min = 304.dp).fillMaxWidth(0.38f).fillMaxHeight()
            } else Modifier.fillMaxSize()
        )
        if (showDetailPane) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                val args = remember(selected, state.mid) { selected?.toConversationArgs(state.mid) }
                if (args != null) {
                    key(state.mid, args.talkerId, args.sessionType) {
                        ImConversationScreen(args = args)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImListPane(
    state: ImUiState,
    vm: ImViewModel,
    onOpenConversation: (ImSessionItem) -> Unit,
    onOpenMsgFeed: () -> Unit,
    modifier: Modifier = Modifier,
    selectedKey: String? = null
) {
    val tabTitles = remember(state.tabs) { state.tabs.map { it.title } }
    val selectedTabIndex = remember(state.tabs, state.currentTab) {
        state.tabs.indexOf(state.currentTab).coerceAtLeast(0)
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("消息") },
                actions = {
                    IconButton(onClick = onOpenMsgFeed) {
                        Icon(Icons.Default.Notifications, contentDescription = "通知评论")
                    }
                }
            )
        }
    ) { padding ->
        BiliPullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { vm.refresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!state.isLoggedIn) {
                StateMessageCard(
                    text = "请先登录后查看消息",
                    modifier = Modifier.fillMaxSize().padding(16.dp)
                )
                return@BiliPullToRefreshBox
            }

            if (state.sessions.isEmpty()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    FilledTabRow(
                        tabs = tabTitles,
                        selectedIndex = selectedTabIndex,
                        onSelect = { index -> state.tabs.getOrNull(index)?.let(vm::selectTab) },
                        modifier = Modifier
                            .fillMaxWidth()
                    )
                    when {
                        state.isLoading -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }

                        !state.errorMessage.isNullOrBlank() -> {
                            StateMessageCard(
                                text = state.errorMessage.orEmpty(),
                                modifier = Modifier.fillMaxSize().padding(16.dp),
                                isError = true
                            )
                        }

                        else -> {
                            StateMessageCard(
                                text = "暂无消息",
                                modifier = Modifier.fillMaxSize().padding(16.dp)
                            )
                        }
                    }
                }
                return@BiliPullToRefreshBox
            }

            val listState = rememberLazyListState()
            LaunchedEffect(
                listState,
                state.sessions.size,
                state.canLoadMore,
                state.isLoadingMore,
                state.loadMoreError
            ) {
                snapshotFlow {
                    val total = listState.layoutInfo.totalItemsCount
                    val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    state.canLoadMore &&
                        state.loadMoreError.isNullOrBlank() &&
                        total > 0 &&
                        last >= total - 4
                }
                    .distinctUntilChanged()
                    .collect { shouldLoadMore ->
                        if (shouldLoadMore) vm.loadMore()
                    }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item(key = "im_tabs") {
                    FilledTabRow(
                        tabs = tabTitles,
                        selectedIndex = selectedTabIndex,
                        onSelect = { index -> state.tabs.getOrNull(index)?.let(vm::selectTab) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                items(
                    items = state.sessions,
                    key = { it.key }
                ) { item ->
                    ImSessionCard(
                        item = item,
                        selected = item.key == selectedKey,
                        onClick = if (item.talkerId != null && item.sessionType != null) {
                            { onOpenConversation(item) }
                        } else {
                            null
                        }
                    )
                }

                if (!state.errorMessage.isNullOrBlank()) {
                    item(key = "im_error_footer") {
                        StateMessageCard(
                            text = state.errorMessage.orEmpty(),
                            modifier = Modifier.padding(vertical = 8.dp),
                            isError = true
                        )
                    }
                }

                if (state.isLoadingMore) {
                    item(key = "im_loading_more") {
                        ImLoadingMore()
                    }
                } else if (!state.loadMoreError.isNullOrBlank()) {
                    item(key = "im_load_more_error") {
                        StateMessageCard(
                            text = state.loadMoreError.orEmpty(),
                            modifier = Modifier.padding(vertical = 8.dp),
                            isError = true,
                            actionText = "重试",
                            onAction = vm::loadMore
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImLoadingMore(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}
