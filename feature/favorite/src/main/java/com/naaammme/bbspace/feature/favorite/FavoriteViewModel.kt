package com.naaammme.bbspace.feature.favorite

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.favorite.FavoriteRepository
import com.naaammme.bbspace.core.model.FavoriteContentCursor
import com.naaammme.bbspace.core.model.FavoriteContentItem
import com.naaammme.bbspace.core.model.FavoriteFolder
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@HiltViewModel
class FavoriteViewModel @Inject constructor(
    private val repo: FavoriteRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        FavoriteUiState(
            content = FavoriteContentUiState(isLoading = true)
        )
    )
    val uiState: StateFlow<FavoriteUiState> = _uiState.asStateFlow()

    private var contentJob: Job? = null
    private var folderJob: Job? = null
    private var createFolderJob: Job? = null

    init {
        loadContent(reset = true, refreshing = false)
    }

    fun selectTab(tab: FavoriteTab) {
        val state = _uiState.value
        if (state.tab == tab) return
        val shouldLoad = when (tab) {
            FavoriteTab.CONTENT -> state.content.items.isEmpty()
            FavoriteTab.FOLDER -> state.folder.folders.isEmpty()
        }
        _uiState.update { it.copy(tab = tab) }
        if (!shouldLoad) return
        when (tab) {
            FavoriteTab.CONTENT -> loadContent(reset = true, refreshing = false)
            FavoriteTab.FOLDER -> loadFolders(refreshing = false)
        }
    }

    fun refresh() {
        when (_uiState.value.tab) {
            FavoriteTab.CONTENT -> {
                contentJob?.cancel()
                loadContent(reset = true, refreshing = true)
            }

            FavoriteTab.FOLDER -> {
                folderJob?.cancel()
                loadFolders(refreshing = true)
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value.content
        if (!state.canLoadMore) return
        loadContent(reset = false, refreshing = false)
    }

    fun createFolder(
        title: String,
        intro: String,
        isPrivate: Boolean,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (createFolderJob?.isActive == true) return
        createFolderJob = viewModelScope.launch {
            _uiState.update { it.copy(folder = it.folder.copy(isCreating = true)) }
            try {
                repo.createFavoriteFolder(title, intro, isPrivate)
                onSuccess()
                folderJob?.cancel()
                loadFolders(refreshing = _uiState.value.folder.folders.isNotEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "创建收藏夹失败" }
                onError(e.message ?: "创建收藏夹失败")
            } finally {
                _uiState.update { it.copy(folder = it.folder.copy(isCreating = false)) }
            }
        }
    }

    fun deleteFolder(folder: FavoriteFolder, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repo.deleteFavoriteFolder(folder.fid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "删除收藏夹失败 fid=${folder.fid}" }
                onError(e.message ?: "删除收藏夹失败")
                return@launch
            }

            _uiState.update { state ->
                val folderState = state.folder
                state.copy(
                    folder = folderState.copy(
                        folders = folderState.folders.filterNot { it.fid == folder.fid }
                    )
                )
            }
        }
    }

    fun deleteItem(item: FavoriteContentItem, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repo.deleteFavoriteItem(item.oid, item.otype)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "删除收藏失败 oid=${item.oid} otype=${item.otype}" }
                onError(e.message ?: "删除收藏失败")
                return@launch
            }

            _uiState.update { state ->
                val content = state.content
                val remaining = content.items.filterNot {
                    it.oid == item.oid && it.otype == item.otype
                }
                state.copy(content = content.copy(items = remaining))
            }
        }
    }

    private fun loadFolders(refreshing: Boolean) {
        if (folderJob?.isActive == true) return
        folderJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    folder = it.folder.copy(
                        isLoading = !refreshing && it.folder.folders.isEmpty(),
                        isRefreshing = refreshing,
                        errorMessage = null
                    )
                )
            }
            runCatching {
                repo.fetchMyFavorites()
            }.onSuccess { page ->
                _uiState.update {
                    it.copy(
                        folder = it.folder.copy(
                            folders = page.folders,
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = null
                        )
                    )
                }
            }.onFailure { e ->
                if (!isActive) return@launch
                Logger.e(TAG, e) { "加载收藏夹失败" }
                _uiState.update {
                    it.copy(
                        folder = it.folder.copy(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = e.message ?: "加载收藏失败"
                        )
                    )
                }
            }
        }
    }

    private fun loadContent(
        reset: Boolean,
        refreshing: Boolean
    ) {
        if (contentJob?.isActive == true) return
        val reqCursor = if (reset) FavoriteContentCursor() else _uiState.value.content.cursor
        contentJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    content = it.content.copy(
                        isLoading = !refreshing && reset && it.content.items.isEmpty(),
                        isRefreshing = refreshing,
                        isLoadingMore = !reset,
                        errorMessage = null,
                        errorOnLoadMore = false
                    )
                )
            }
            runCatching {
                repo.fetchFavoriteContents(reqCursor)
            }.onSuccess { page ->
                _uiState.update {
                    it.copy(
                        content = it.content.copy(
                            items = if (reset) page.items else it.content.items + page.items,
                            cursor = page.cursor,
                            hasMore = page.hasMore,
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            errorMessage = null,
                            errorOnLoadMore = false
                        )
                    )
                }
            }.onFailure { e ->
                if (!isActive) return@launch
                Logger.e(TAG, e) { "加载全部收藏失败" }
                _uiState.update {
                    it.copy(
                        content = it.content.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isLoadingMore = false,
                            errorMessage = e.message ?: "加载收藏失败",
                            errorOnLoadMore = !reset
                        )
                    )
                }
            }
        }
    }

    private companion object {
        const val TAG = "FavoriteViewModel"
    }
}
