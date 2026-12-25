package com.naaammme.bbspace.feature.search

import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.SearchFilter
import com.naaammme.bbspace.core.model.SearchHistoryOrder
import com.naaammme.bbspace.core.model.SearchItem
import com.naaammme.bbspace.core.model.SearchNav
import com.naaammme.bbspace.core.model.SearchOp
import com.naaammme.bbspace.core.model.SearchOrder
import com.naaammme.bbspace.core.model.SearchReq
import com.naaammme.bbspace.core.model.SearchSuggest
import com.naaammme.bbspace.core.model.SearchTime
import com.naaammme.bbspace.core.model.SearchType
import com.naaammme.bbspace.core.search.SearchRepository
import com.naaammme.bbspace.core.settings.SystemPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repo: SearchRepository,
    systemPrefs: SystemPrefs
) : ViewModel() {

    var input by mutableStateOf("")
        private set

    private var isEditing by mutableStateOf(true)
    private var suggestionEnabled by mutableStateOf(systemPrefs.searchSuggestion.current)

    val showSuggestions: Boolean
        get() = suggestionEnabled && isEditing && input.isNotBlank()

    var keyword by mutableStateOf("")
        private set

    var navs by mutableStateOf<List<SearchNav>>(emptyList())
        private set

    var selectedType by mutableIntStateOf(SearchType.ALL)
        private set

    var filters by mutableStateOf<List<SearchFilter>>(emptyList())
        private set

    var selectedMap by mutableStateOf<Map<String, Set<String>>>(emptyMap())
        private set

    var time by mutableStateOf(SearchTime())
        private set

    var isLoading by mutableStateOf(false)
        private set

    var isLoadingMore by mutableStateOf(false)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    val canLoadMore: Boolean
        get() = next.isNotBlank()

    val hasActiveFilter: Boolean
        get() = selectedMap.values.any { it.isNotEmpty() }

    private val _items = MutableStateFlow<List<SearchItem>>(emptyList())
    val items = _items.asStateFlow()
    private val itemKeys = hashSetOf<String>()

    private val suggestQuery = MutableStateFlow("")
    // 依赖 android.util.LruCache，若后续补纯 JVM 单测需替换或 mock
    private val suggestCache = LruCache<String, List<SearchSuggest>>(SUGGEST_CACHE_SIZE)
    val suggestions = combine(
        suggestQuery.map { it.trim() },
        systemPrefs.searchSuggestion.flow.onEach { suggestionEnabled = it }
    ) { query, enabled ->
        if (enabled) query else ""
    }
        .distinctUntilChanged()
        .debounce { query ->
            if (query.isEmpty() || suggestCache[query] != null) 0L else SUGGEST_DEBOUNCE_MS
        }
        .transformLatest { query ->
            loadSuggestions(query)?.let { emit(it) }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val historyOrder = MutableStateFlow(SearchHistoryOrder.TIME)
    val currentHistoryOrder = historyOrder.asStateFlow()
    val histories = historyOrder
        .flatMapLatest { order -> repo.observeHistory(order) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private var next = ""
    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null

    fun updateInput(value: String) {
        input = value
        isEditing = true
        suggestQuery.value = value
    }

    fun onInputFocus() {
        if (isEditing) return
        isEditing = true
        if (input.isNotBlank()) {
            suggestQuery.value = input
        }
    }

    fun submitSearch(
        value: String = input,
        recordHistory: Boolean = true
    ) {
        val query = value.trim()
        input = query
        if (query.isEmpty()) return
        isEditing = false
        suggestQuery.value = ""
        if (query != keyword) {
            clearSearchState()
        } else if (isLoading) {
            return
        }
        launchSearch(query, selectedType, recordHistory)
    }

    fun switchType(type: Int) {
        if (type == selectedType || keyword.isBlank()) return
        selectedType = type
        clearTabState()
        launchSearch(keyword, type)
    }

    fun toggleHistoryOrder() {
        historyOrder.value = when (historyOrder.value) {
            SearchHistoryOrder.TIME -> SearchHistoryOrder.HOT
            SearchHistoryOrder.HOT -> SearchHistoryOrder.TIME
        }
    }

    fun deleteHistory(keyword: String) {
        viewModelScope.launch {
            repo.deleteHistory(keyword)
        }
    }

    fun toggleFilterOp(filter: SearchFilter, op: SearchOp) {
        val picked = selectedMap[filter.key].orEmpty()
        val nextParams = when {
            op.isDefault -> emptySet()
            filter.single -> if (op.param in picked) emptySet() else setOf(op.param)
            else -> if (op.param in picked) picked - op.param else picked + op.param
        }
        val nextSel = selectedMap.toMutableMap().apply {
            if (nextParams.isEmpty()) remove(filter.key) else put(filter.key, nextParams)
        }
        val isCustomTime = nextSel[SINCE_KEY]?.singleOrNull() == CUSTOM_TIME
        val nextTime = if (isCustomTime) time else SearchTime()
        if (nextSel == selectedMap && nextTime == time) return
        selectedMap = nextSel
        time = nextTime
        if (keyword.isBlank()) return
        if (filter.key == SINCE_KEY && isCustomTime) return
        launchSearch(keyword, selectedType)
    }

    fun updateCustomTime(nextTime: SearchTime) {
        if (time == nextTime) return
        time = nextTime
        if (keyword.isNotBlank()) {
            launchSearch(keyword, selectedType)
        }
    }

    fun consumeBack(): Boolean {
        if (showSuggestions && keyword.isNotBlank()) {
            isEditing = false
            input = keyword
            suggestQuery.value = ""
            return true
        }
        val hasState = keyword.isNotBlank() ||
            _items.value.isNotEmpty() ||
            isLoading ||
            isLoadingMore ||
            errorMessage != null
        if (!hasState) return false
        clearSearchState()
        input = ""
        isEditing = true
        suggestQuery.value = ""
        return true
    }

    fun loadMore() {
        if (keyword.isBlank() || next.isBlank() || isLoading || isLoadingMore) return
        val query = keyword
        val type = selectedType
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            try {
                isLoadingMore = true
                errorMessage = null
                val page = repo.search(buildReq(query, type, next))
                next = page.next
                _items.value += page.items.filter { itemKeys.add(it.key) }
                if (page.filters.isNotEmpty()) {
                    syncFilters(page.filters)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "搜索翻页失败" }
                errorMessage = e.message
            } finally {
                if (currentJob === loadMoreJob) {
                    isLoadingMore = false
                }
            }
        }
    }

    private suspend fun loadSuggestions(query: String): List<SearchSuggest>? {
        if (query.isEmpty()) return emptyList()
        suggestCache[query]?.let { return it }
        return try {
            repo.fetchSuggestions(query).also { suggestCache.put(query, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, e) { "获取搜索建议失败" }
            null
        }
    }

    private fun launchSearch(
        query: String,
        type: Int,
        recordHistory: Boolean = false
    ) {
        cancelRequests()
        searchJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            try {
                isLoading = true
                next = ""
                itemKeys.clear()
                _items.value = emptyList()
                errorMessage = null
                if (recordHistory) {
                    repo.recordHistory(query)
                }
                val page = repo.search(buildReq(query, type, ""))
                if (type == SearchType.ALL) {
                    keyword = page.keyword
                    input = page.keyword
                    if (page.navs.isNotEmpty()) {
                        navs = page.navs
                    }
                }
                next = page.next
                syncFilters(page.filters)
                _items.value = page.items.filter { itemKeys.add(it.key) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "搜索失败" }
                errorMessage = e.message
            } finally {
                if (currentJob === searchJob) {
                    isLoading = false
                }
            }
        }
    }

    private fun cancelRequests() {
        searchJob?.cancel()
        searchJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        isLoading = false
        isLoadingMore = false
    }

    private fun buildReq(query: String, type: Int, next: String): SearchReq {
        val filterMap = buildMap {
            filters.forEach { filter ->
                val picked = selectedMap[filter.key].orEmpty()
                if (picked.isEmpty()) return@forEach
                val value = filter.ops
                    .asSequence()
                    .map { it.param }
                    .filter { it in picked }
                    .joinToString(",")
                if (value.isNotBlank()) {
                    put(filter.key, value)
                }
            }
        }
        return SearchReq(
            keyword = query,
            type = type,
            next = next,
            order = SearchOrder.fromParam(selectedMap[SORT_KEY]?.firstOrNull()),
            filterMap = filterMap,
            time = time
        )
    }

    private fun syncFilters(nextFilters: List<SearchFilter>) {
        filters = nextFilters
        selectedMap = buildMap {
            nextFilters.forEach { filter ->
                val picked = selectedMap[filter.key].orEmpty()
                val valid = filter.ops
                    .asSequence()
                    .filter { !it.isDefault }
                    .map { it.param }
                    .filter { it in picked }
                    .toList()
                if (valid.isEmpty()) return@forEach
                put(filter.key, if (filter.single) setOf(valid.first()) else valid.toSet())
            }
        }
        if (selectedMap[SINCE_KEY]?.singleOrNull() != CUSTOM_TIME) {
            time = SearchTime()
        }
    }

    private fun clearTabState() {
        cancelRequests()
        next = ""
        filters = emptyList()
        time = SearchTime()
        selectedMap = emptyMap()
        errorMessage = null
        itemKeys.clear()
        _items.value = emptyList()
    }

    private fun clearSearchState() {
        keyword = ""
        navs = emptyList()
        selectedType = SearchType.ALL
        clearTabState()
    }

    internal companion object {
        private const val TAG = "SearchViewModel"
        private const val SUGGEST_DEBOUNCE_MS = 160L
        private const val SUGGEST_CACHE_SIZE = 50
        const val SORT_KEY = "sort"
        const val SINCE_KEY = "since"
        const val CUSTOM_TIME = "custom"
    }
}
