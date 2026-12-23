package com.naaammme.bbspace.feature.space

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.CollapsingTopBarScaffold
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.LiveRouteTool
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.feature.space.archive.spaceArchiveSection
import com.naaammme.bbspace.feature.space.header.spaceHeaderSection
import com.naaammme.bbspace.feature.space.note.SpaceNoteTitleButton
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpaceScreen(
    onBack: () -> Unit,
    onOpenIm: ((Long, String, String?) -> Unit)? = null,
    onOpenRelation: (Long, Int) -> Unit = { _, _ -> },
    onOpenSearch: (Long) -> Unit = {},
    viewModel: SpaceViewModel = hiltViewModel()
) {
    val navigator = LocalContentNavigator.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val videoListState = rememberLazyListState()
    val dynamicListState = rememberLazyListState()
    val listState = when (state.selectedSection) {
        SpaceSection.VIDEO -> videoListState
        SpaceSection.DYNAMIC -> dynamicListState
    }
    val archiveState = rememberUpdatedState(state.archive)
    val dynamicsState = rememberUpdatedState(state.dynamics)
    val selectedSectionState = rememberUpdatedState(state.selectedSection)

    LaunchedEffect(listState, state.selectedSection) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            total to last
        }
            .distinctUntilChanged()
            .filter { (total, last) ->
                when (selectedSectionState.value) {
                    SpaceSection.VIDEO -> archiveState.value.canLoadMore
                    SpaceSection.DYNAMIC -> dynamicsState.value.canLoadMore
                } &&
                        total > 0 &&
                        last >= total - LOAD_MORE_TRIGGER_OFFSET
            }
            .collect {
                when (selectedSectionState.value) {
                    SpaceSection.VIDEO -> viewModel.loadMoreVideos()
                    SpaceSection.DYNAMIC -> viewModel.loadMoreDynamics()
                }
            }
    }

    LaunchedEffect(state.archive.selectedOrder) {
        val needScrollTop = videoListState.firstVisibleItemIndex > 0 ||
                videoListState.firstVisibleItemScrollOffset > 0
        if (needScrollTop) {
            videoListState.scrollToItem(0)
        }
    }

    CollapsingTopBarScaffold(
        topBar = { scrollBehavior ->
            val header = state.header
            TopAppBar(
                title = {
                    if (header != null && header.profile.mid > 0L) {
                        SpaceNoteTitleButton(
                            uid = header.profile.mid,
                            name = header.profile.name,
                            face = header.profile.face
                        )
                    } else {
                        Text(text = state.title)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    if (header != null && header.profile.mid > 0L) {
                        IconButton(onClick = { onOpenSearch(header.profile.mid) }) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "搜索"
                            )
                        }
                        if (onOpenIm != null) {
                            IconButton(
                                onClick = {
                                    onOpenIm.invoke(
                                        header.profile.mid,
                                        header.profile.name,
                                        header.profile.face
                                    )
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.MailOutline,
                                    contentDescription = "聊天"
                                )
                            }
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        val header = state.header
        if (header != null) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                spaceHeaderSection(
                    state = header,
                    onOpenFollowings = {
                        onOpenRelation(header.profile.mid, 0)
                    },
                    onOpenFollowers = {
                        onOpenRelation(header.profile.mid, 1)
                    },
                    onOpenLive = { roomId ->
                        if (roomId > 0L) navigator.openLive(
                            LiveRoute(roomId = roomId, jumpFrom = LiveRouteTool.JUMP_FROM_SPACE)
                        )
                    },
                    onToggleFollow = viewModel::toggleFollow,
                    onToggleBlock = viewModel::toggleBlock
                )
                spaceArchiveSection(
                    state = state.archive,
                    videoCount = header.profile.videoCount,
                    dynamics = state.dynamics,
                    section = state.selectedSection,
                    onSelectOrder = viewModel::selectOrder,
                    onSelectSection = viewModel::selectSection,
                    onRefresh = viewModel::refresh,
                    onLoadMoreVideos = viewModel::loadMoreVideos,
                    onLoadMoreDynamics = viewModel::loadMoreDynamics
                )
            }
        }
    }
}

private const val LOAD_MORE_TRIGGER_OFFSET = 3
