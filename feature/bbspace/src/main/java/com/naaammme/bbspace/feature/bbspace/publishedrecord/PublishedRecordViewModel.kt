package com.naaammme.bbspace.feature.bbspace.publishedrecord

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.comment.CommentRepository
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_COMMENT
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.published.PublishedRecordRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class PublishedRecordViewModel @Inject constructor(
    private val repo: PublishedRecordRepository,
    private val commentRepo: CommentRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PublishedRecordUiState())
    val uiState: StateFlow<PublishedRecordUiState> = _uiState.asStateFlow()

    private var lastItem: PublishedRecord? = null
    private var queryKeyword = ""
    private var queryVersion = 0

    fun load() {
        viewModelScope.launch {
            refresh(reloadCount = true, keepLoadedItems = true)
        }
    }

    suspend fun exportJson(): String = repo.exportJson()

    suspend fun importJson(json: String): Int {
        val count = repo.importJson(json)
        refresh(reloadCount = true)
        return count
    }

    suspend fun delete(key: String) {
        repo.delete(key)
        refresh(reloadCount = true)
    }

    fun checkComment(rpid: Long) {
        viewModelScope.launch {
            runCatching {
                commentRepo.fetchReplyInfo(rpid) == null
            }.onSuccess { isBanned ->
                _uiState.update { state ->
                    state.copy(
                        items = state.items.map {
                            if (it.kind == PUBLISHED_RECORD_KIND_COMMENT && it.itemId == rpid) {
                                it.copy(isBanned = isBanned)
                            } else {
                                it
                            }
                        }
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }
        }
    }

    fun updateKeywordInput(value: String) {
        if (value == uiState.value.keywordInput) return
        _uiState.update { it.copy(keywordInput = value) }
        if (value.isEmpty() && queryKeyword.isNotEmpty()) {
            search()
        }
    }

    fun selectKind(kind: Int?) {
        if (kind == uiState.value.selectedKind) return
        _uiState.update { it.copy(selectedKind = kind) }
        viewModelScope.launch {
            refresh(reloadCount = false)
        }
    }

    fun search() {
        queryKeyword = uiState.value.keywordInput.trim()
        _uiState.update { it.copy(hasQuery = queryKeyword.isNotEmpty()) }
        viewModelScope.launch {
            refresh(reloadCount = false)
        }
    }

    fun toggleSort() {
        _uiState.update { it.copy(sortDesc = !it.sortDesc) }
        viewModelScope.launch {
            refresh(reloadCount = false)
        }
    }

    fun loadMore() {
        val state = uiState.value
        if (state.isLoading || state.isLoadingMore || !state.hasMore) return
        val currentLastItem = lastItem ?: return
        val requestVersion = queryVersion
        val sortDesc = state.sortDesc
        val selectedKind = state.selectedKind
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingMore = true
                )
            }
            runCatching {
                repo.getRecords(
                    keyword = queryKeyword,
                    sortDesc = sortDesc,
                    limit = PAGE_SIZE + 1,
                    lastItem = currentLastItem,
                    kind = selectedKind
                )
            }.onSuccess { records ->
                if (requestVersion != queryVersion) return@onSuccess
                val hasMore = records.size > PAGE_SIZE
                val items = if (hasMore) records.take(PAGE_SIZE) else records
                lastItem = items.lastOrNull()
                _uiState.update {
                    it.copy(
                        items = it.items + items,
                        isLoadingMore = false,
                        hasMore = hasMore
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (requestVersion != queryVersion) return@onFailure
                _uiState.update {
                    it.copy(
                        isLoadingMore = false,
                        hasMore = false
                    )
                }
            }
        }
    }

    private suspend fun refresh(reloadCount: Boolean, keepLoadedItems: Boolean = false) {
        lastItem = null
        val requestVersion = ++queryVersion
        val state = uiState.value
        val sortDesc = state.sortDesc
        val selectedKind = state.selectedKind
        val limit = if (keepLoadedItems) maxOf(PAGE_SIZE, state.items.size) else PAGE_SIZE
        _uiState.update {
            it.copy(
                isLoading = true,
                isLoadingMore = false,
                error = null,
                hasMore = false
            )
        }
        runCatching {
            val count = if (reloadCount) {
                repo.getCount()
            } else {
                null
            }
            val records = repo.getRecords(
                keyword = queryKeyword,
                sortDesc = sortDesc,
                limit = limit + 1,
                kind = selectedKind
            )
            count to records
        }.onSuccess { (count, records) ->
            if (requestVersion != queryVersion) return@onSuccess
            val hasMore = records.size > limit
            val items = if (hasMore) records.take(limit) else records
            lastItem = items.lastOrNull()
            _uiState.update {
                it.copy(
                    totalCount = count ?: it.totalCount,
                    items = items,
                    isLoading = false,
                    hasMore = hasMore,
                    error = null
                )
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
            if (requestVersion != queryVersion) return@onFailure
            _uiState.update {
                it.copy(
                    isLoading = false,
                    error = err.message ?: "加载记录失败"
                )
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 50
    }
}
