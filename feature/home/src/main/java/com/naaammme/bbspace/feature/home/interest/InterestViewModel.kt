package com.naaammme.bbspace.feature.home.interest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.feed.InterestRepository
import com.naaammme.bbspace.core.model.InterestLabel
import com.naaammme.bbspace.core.model.UinterestResponse
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class InterestUiState(
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val response: UinterestResponse? = null
)

@HiltViewModel
class InterestViewModel @Inject constructor(
    private val repo: InterestRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(InterestUiState())
    val uiState: StateFlow<InterestUiState> = _uiState.asStateFlow()

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    private var isMutating = false

    init {
        viewModelScope.launch { load() }
    }

    fun retry() {
        val state = _uiState.value
        if (state.isLoading || state.response != null || isMutating) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch { load() }
    }

    fun toggleLabel(name: String) {
        if (isMutating) return
        val response = _uiState.value.response ?: return
        val existing = response.labels.find { it.name == name }
        if (existing != null) {
            removeLabel(existing)
            return
        }
        if (response.labels.size >= response.maxLabelsCount) {
            _toast.tryEmit("最多添加${response.maxLabelsCount}个标签")
            return
        }
        val oldLabels = response.labels
        val nextLabels = buildList(oldLabels.size + 1) {
            add(InterestLabel(name = name, icon = "", isFixed = true, areaName = ""))
            addAll(oldLabels)
        }
        _uiState.update { it.copy(response = response.copy(labels = nextLabels)) }
        isMutating = true
        viewModelScope.launch {
            try {
                repo.addLabel(nextLabels, name)
            } catch (e: Exception) {
                Logger.e(TAG, e) { "添加兴趣标签失败" }
                _uiState.update { it.copy(response = it.response?.copy(labels = oldLabels)) }
                _toast.tryEmit(e.message?.takeIf { msg -> msg.isNotBlank() } ?: "添加标签失败")
            } finally {
                isMutating = false
            }
        }
    }

    fun removeLabel(label: InterestLabel) {
        if (isMutating) return
        val response = _uiState.value.response ?: return
        val oldLabels = response.labels
        val nextLabels = oldLabels.filterNot { it.name == label.name }
        _uiState.update { it.copy(response = response.copy(labels = nextLabels)) }
        isMutating = true
        viewModelScope.launch {
            try {
                repo.removeLabel(nextLabels, label)
            } catch (e: Exception) {
                Logger.e(TAG, e) { "移除兴趣标签失败" }
                _uiState.update { it.copy(response = it.response?.copy(labels = oldLabels)) }
                _toast.tryEmit(e.message?.takeIf { msg -> msg.isNotBlank() } ?: "移除标签失败")
            } finally {
                isMutating = false
            }
        }
    }

    fun resetToDefault() {
        val state = _uiState.value
        if (state.isLoading || isMutating) return
        isMutating = true
        viewModelScope.launch {
            try {
                repo.resetToDefault()
                val refreshed = repo.fetchUinterest()
                _uiState.update { it.copy(response = refreshed) }
                _toast.tryEmit("已恢复默认偏好")
            } catch (e: Exception) {
                Logger.e(TAG, e) { "恢复默认兴趣标签失败" }
                _toast.tryEmit(e.message?.takeIf { msg -> msg.isNotBlank() } ?: "恢复默认失败")
            } finally {
                isMutating = false
            }
        }
    }

    private suspend fun load() {
        try {
            val response = repo.fetchUinterest()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = null,
                    response = response
                )
            }
        } catch (e: Exception) {
            Logger.e(TAG, e) { "加载兴趣标签失败" }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = e.message ?: "加载兴趣标签失败"
                )
            }
        }
    }

    private companion object {
        const val TAG = "InterestViewModel"
    }
}
