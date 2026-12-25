package com.naaammme.bbspace.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.CollapsingTopBarScaffold
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.designsystem.component.VideoListCardSkeleton
import com.naaammme.bbspace.core.model.SearchArticle
import com.naaammme.bbspace.core.model.SearchAuthor
import com.naaammme.bbspace.core.model.SearchBangumi
import com.naaammme.bbspace.core.model.SearchContent
import com.naaammme.bbspace.core.model.SearchFilter
import com.naaammme.bbspace.core.model.SearchLive
import com.naaammme.bbspace.core.model.SearchNav
import com.naaammme.bbspace.core.model.SearchOp
import com.naaammme.bbspace.core.model.SearchTime
import com.naaammme.bbspace.core.model.SearchVideo
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.feature.search.filter.SearchFilterPopup
import com.naaammme.bbspace.feature.search.history.SearchHistoryPanel
import com.naaammme.bbspace.feature.search.result.SearchArticleCard
import com.naaammme.bbspace.feature.search.result.SearchAuthorCard
import com.naaammme.bbspace.feature.search.result.SearchBangumiCard
import com.naaammme.bbspace.feature.search.result.SearchCard
import com.naaammme.bbspace.feature.search.result.SearchContentCard
import com.naaammme.bbspace.feature.search.result.SearchLiveCard
import com.naaammme.bbspace.feature.search.suggest.SearchSuggestList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    viewModel: SearchViewModel = hiltViewModel()
) {
    val navigator = LocalContentNavigator.current
    val results by viewModel.items.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val histories by viewModel.histories.collectAsStateWithLifecycle()
    val historyOrder by viewModel.currentHistoryOrder.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val itemCount = results.size
    val hasItems = itemCount > 0
    val showSuggestions = viewModel.showSuggestions
    val handleBack = {
        if (!viewModel.consumeBack()) {
            onBack()
        }
    }

    val shouldLoadMore by remember(
        listState,
        itemCount,
        viewModel.canLoadMore
    ) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            viewModel.canLoadMore &&
                    !viewModel.isLoading &&
                    !viewModel.isLoadingMore &&
                    viewModel.errorMessage == null &&
                    itemCount > 0 &&
                    last >= itemCount - 3
        }
    }

    BackHandler(onBack = handleBack)

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) {
            viewModel.loadMore()
        }
    }

    LaunchedEffect(viewModel.keyword, viewModel.selectedType) {
        listState.scrollToItem(0)
    }

    CollapsingTopBarScaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = { scrollBehavior ->
            SearchTopBar(
                text = viewModel.input,
                autoFocus = viewModel.keyword.isBlank() && viewModel.input.isBlank(),
                onTextChange = viewModel::updateInput,
                onFocus = viewModel::onInputFocus,
                onBack = handleBack,
                onSearch = {
                    viewModel.submitSearch()
                },
                onOpenSpace = { uid ->
                    keyboard?.hide()
                    navigator.openSpace(SpaceRoute(mid = uid))
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!showSuggestions && (viewModel.navs.isNotEmpty() || viewModel.filters.isNotEmpty())) {
                SearchCategoryBar(
                    navs = viewModel.navs,
                    selectedType = viewModel.selectedType,
                    filters = viewModel.filters,
                    selectedMap = viewModel.selectedMap,
                    time = viewModel.time,
                    hasActiveFilter = viewModel.hasActiveFilter,
                    onSelectType = { type ->
                        keyboard?.hide()
                        viewModel.switchType(type)
                    },
                    onDismissKeyboard = { keyboard?.hide() },
                    onToggleFilter = viewModel::toggleFilterOp,
                    onTimeChange = viewModel::updateCustomTime
                )
            }

            when {
                showSuggestions -> {
                    SearchSuggestList(
                        items = suggestions,
                        onSelect = { keyword ->
                            focusManager.clearFocus(force = true)
                            keyboard?.hide()
                            viewModel.submitSearch(keyword)
                        },
                        onDismissKeyboard = { keyboard?.hide() }
                    )
                }

                viewModel.isLoading && !hasItems -> SearchLoadingList()

                viewModel.errorMessage != null && !hasItems -> {
                    StateMessageCard(
                        text = viewModel.errorMessage.orEmpty().ifBlank { "搜索失败" },
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        isError = true,
                        actionText = "重试",
                        onAction = {
                            keyboard?.hide()
                            viewModel.submitSearch(
                                value = viewModel.keyword.ifBlank { viewModel.input },
                                recordHistory = false
                            )
                        }
                    )
                }

                viewModel.keyword.isBlank() -> {
                    if (histories.isNotEmpty()) {
                        SearchHistoryPanel(
                            histories = histories,
                            order = historyOrder,
                            onToggleOrder = viewModel::toggleHistoryOrder,
                            onSearch = { keyword ->
                                focusManager.clearFocus(force = true)
                                keyboard?.hide()
                                viewModel.submitSearch(keyword)
                            },
                            onDelete = viewModel::deleteHistory
                        )
                    }
                }

                !hasItems -> StateMessageCard(
                    text = "没有找到结果",
                    modifier = Modifier.fillMaxSize().padding(16.dp)
                )

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = results,
                            key = { it.key },
                            contentType = { it::class }
                        ) { result ->
                            when (result) {
                                is SearchAuthor -> SearchAuthorCard(
                                    author = result,
                                    onClick = { navigator.openSpace(SpaceRoute(mid = result.mid, name = result.name)) }
                                )
                                is SearchVideo -> SearchCard(
                                    video = result,
                                    onClick = { navigator.openVideo(result.target) }
                                )
                                is SearchLive -> SearchLiveCard(
                                    live = result,
                                    onClick = { navigator.openLive(result.route) }
                                )
                                is SearchBangumi -> SearchBangumiCard(
                                    bangumi = result,
                                    onClick = {
                                        val target = result.target
                                        if (target != null) {
                                            navigator.openVideo(target)
                                        } else if (result.fallbackUrl.isNotBlank()) {
                                            navigator.openWeb(result.fallbackUrl)
                                        }
                                    }
                                )
                                is SearchArticle -> SearchArticleCard(
                                    article = result,
                                    onClick = {
                                        val opusId = result.opusId
                                        if (!opusId.isNullOrBlank()) {
                                            navigator.openDynamic(opusId, result.opusType)
                                        } else if (result.uri.isNotBlank()) {
                                            navigator.openWeb(result.uri)
                                        }
                                    }
                                )
                                is SearchContent -> SearchContentCard(result, navigator::openWeb)
                            }
                        }

                        if (viewModel.isLoadingMore) {
                            items(
                                count = LOAD_MORE_SKELETON_COUNT,
                                key = { index -> "loading_$index" },
                                contentType = { "skeleton" }
                            ) {
                                VideoListCardSkeleton()
                            }
                        }

                        if (viewModel.errorMessage != null) {
                            item(
                                key = "load_more_error",
                                contentType = "error"
                            ) {
                                StateMessageCard(
                                    text = viewModel.errorMessage.orEmpty().ifBlank { "搜索失败" },
                                    isError = true,
                                    actionText = "重试",
                                    onAction = viewModel::loadMore
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchCategoryBar(
    navs: List<SearchNav>,
    selectedType: Int,
    filters: List<SearchFilter>,
    selectedMap: Map<String, Set<String>>,
    time: SearchTime,
    hasActiveFilter: Boolean,
    onSelectType: (Int) -> Unit,
    onDismissKeyboard: () -> Unit,
    onToggleFilter: (SearchFilter, SearchOp) -> Unit,
    onTimeChange: (SearchTime) -> Unit
) {
    var showFilterPopup by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, bottom = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (navs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    navs.forEach { nav ->
                        val selected = nav.type == selectedType
                        Surface(
                            onClick = { onSelectType(nav.type) },
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        ) {
                            Text(
                                text = nav.name,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            if (filters.isNotEmpty()) {
                SearchFilterButton(
                    active = hasActiveFilter || showFilterPopup,
                    onClick = {
                        onDismissKeyboard()
                        showFilterPopup = !showFilterPopup
                    }
                )
            }
        }

        if (showFilterPopup && filters.isNotEmpty()) {
            Box(modifier = Modifier.fillMaxWidth()) {
                SearchFilterPopup(
                    filters = filters,
                    selectedMap = selectedMap,
                    time = time,
                    onToggle = onToggleFilter,
                    onTimeChange = onTimeChange,
                    onDismiss = { showFilterPopup = false }
                )
            }
        }
    }
}

@Composable
private fun SearchFilterButton(
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = if (active) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        }
    ) {
        Icon(
            imageVector = Icons.Default.Menu,
            contentDescription = "筛选",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            tint = if (active) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
private fun SearchLoadingList(modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(
            count = INIT_SKELETON_COUNT,
            key = { index -> "skeleton_$index" },
            contentType = { "skeleton" }
        ) {
            VideoListCardSkeleton()
        }
    }
}

private const val INIT_SKELETON_COUNT = 8
private const val LOAD_MORE_SKELETON_COUNT = 2
