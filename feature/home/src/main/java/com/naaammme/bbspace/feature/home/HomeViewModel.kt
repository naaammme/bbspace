package com.naaammme.bbspace.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.feed.FeedDislikeRepository
import com.naaammme.bbspace.core.feed.PageActionTracker
import com.naaammme.bbspace.core.feed.FeedRepository
import com.naaammme.bbspace.core.settings.FeedPrefs
import com.naaammme.bbspace.core.model.FeedItem
import com.naaammme.bbspace.core.model.ThreePointReason
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val feedRepo: FeedRepository,
    private val feedDislikeRepo: FeedDislikeRepository,
    private val feedPrefs: FeedPrefs,
    private val pageActionTracker: PageActionTracker
) : ViewModel() {

    companion object {
        private const val TAG = "HomeViewModel"
    }

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState = _uiState.asStateFlow()

    private var flush = 0

    private fun FeedItem.actionKey(): String {
        return "$goto|$param|$idx"
    }

    fun refreshPageAction() {
        pageActionTracker.refresh()
    }

    init {
        viewModelScope.launch {
            feedRepo.toastFlow.collect { toast ->
                if (toast.hasToast) {
                    _uiState.update { it.copy(toastMessage = toast.message) }
                }
            }
        }
        loadInitial()
    }

    private fun loadInitial() {
        viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(
                        isRefreshing = true,
                        errorMessage = null
                    )
                }
                flush = 0
                val feed = feedRepo.fetchFeed(idx = 0L, pull = true, flush = flush)
                _uiState.update { it.copy(items = feed.items, hasMore = true) }
                flush++
                if (feed.interestChoose != null) {
                    val done = feedPrefs.interestDone.get()
                    if (!done) {
                        _uiState.update { it.copy(interestChoose = feed.interestChoose) }
                    }
                }
            } catch (e: Exception) {
                Logger.e(TAG, e) { "加载首页失败" }
                _uiState.update { it.copy(errorMessage = e.message) }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun dismissInterest() {
        _uiState.update { it.copy(interestChoose = null) }
    }

    fun submitInterest(interestId: Int, interestResult: String, interestPosIds: String) {
        viewModelScope.launch {
            try {
                feedPrefs.interestDone.set(true)
                _uiState.update {
                    it.copy(
                        interestChoose = null,
                        isRefreshing = true,
                        errorMessage = null
                    )
                }
                val feed = feedRepo.fetchFeedWithInterest(
                    idx = 0L, pull = true, flush = flush,
                    interestId = interestId,
                    interestResult = interestResult,
                    interestPosIds = interestPosIds
                )
                _uiState.update { it.copy(items = feed.items, hasMore = true) }
                flush++
            } catch (e: Exception) {
                Logger.e(TAG, e) { "提交兴趣失败" }
                _uiState.update { it.copy(errorMessage = e.message) }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun refresh() {
        if (_uiState.value.isRefreshing) return
        viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(
                        isRefreshing = true,
                        errorMessage = null
                    )
                }
                val currentTopIdx = _uiState.value.items.firstOrNull()?.idx ?: 0L
                flush = 0
                val feed = feedRepo.fetchFeed(idx = currentTopIdx, pull = true, flush = flush)
                if (feed.items.isNotEmpty()) {
                    val merged = withContext(Dispatchers.Default) {
                        feed.items + _uiState.value.items
                    }
                    _uiState.update { it.copy(items = merged, hasMore = true) }
                    flush++
                }
            } catch (e: Exception) {
                Logger.e(TAG, e) { "刷新失败" }
                _uiState.update { it.copy(errorMessage = e.message) }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.isLoadingMore || state.isRefreshing || !state.hasMore) return
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoadingMore = true) }
                val lastIdx = _uiState.value.items.lastOrNull()?.idx ?: 0L
                val feed = feedRepo.fetchFeed(idx = lastIdx, pull = false, flush = flush)
                _uiState.update { it.copy(items = it.items + feed.items, hasMore = feed.items.isNotEmpty()) }
                flush++
            } catch (e: Exception) {
                Logger.e(TAG, e) { "加载更多失败" }
                _uiState.update { it.copy(errorMessage = e.message) }
            } finally {
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    fun submitDislike(item: FeedItem, reason: ThreePointReason) {
        val context = item.dislikeContext ?: run {
            _uiState.update { it.copy(toastMessage = "当前卡片暂不支持此操作") }
            return
        }
        val itemKey = item.actionKey()
        viewModelScope.launch {
            runCatching { feedDislikeRepo.dislike(context, reason) }
                .onSuccess { result ->
                    _uiState.update { state ->
                        state.copy(
                            dislikedReasons = state.dislikedReasons + (itemKey to reason.name),
                            toastMessage = result.toast
                        )
                    }
                }
                .onFailure { e ->
                    Logger.e(TAG, e as? Exception) { "提交不感兴趣失败" }
                    _uiState.update { state ->
                        state.copy(
                            toastMessage = e.message ?: "提交失败"
                        )
                    }
                }
        }
    }

    fun cancelDislike(item: FeedItem) {
        val context = item.dislikeContext ?: run {
            _uiState.update { it.copy(toastMessage = "当前卡片暂不支持此操作") }
            return
        }
        val itemKey = item.actionKey()
        viewModelScope.launch {
            runCatching { feedDislikeRepo.cancelDislike(context) }
                .onSuccess { result ->
                    _uiState.update { state ->
                        state.copy(
                            dislikedReasons = state.dislikedReasons - itemKey,
                            toastMessage = result.toast
                        )
                    }
                }
                .onFailure { e ->
                    Logger.e(TAG, e as? Exception) { "撤回不感兴趣失败" }
                    _uiState.update { state ->
                        state.copy(
                            toastMessage = e.message ?: "撤回失败"
                        )
                    }
                }
        }
    }

    fun consumeToast() {
        if (_uiState.value.toastMessage.isEmpty()) return
        _uiState.update { it.copy(toastMessage = "") }
    }
}
