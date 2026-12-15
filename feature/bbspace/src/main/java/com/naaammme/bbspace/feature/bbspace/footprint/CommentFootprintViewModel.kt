package com.naaammme.bbspace.feature.bbspace.footprint

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.MsgFeedTab
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class CommentFootprintViewModel @Inject constructor(
    private val repository: CommentFootprintRepository,
    private val auth: AuthRepository
) : ViewModel() {
    val currentMid = auth.currentMidFlow
    private val _syncState = MutableStateFlow(FootprintSyncState())
    val syncState = _syncState.asStateFlow()
    private var syncJob: Job? = null

    val checkpoint = currentMid.flatMapLatest { mid ->
        if (mid > 0L) repository.observeCheckpoint(mid) else flowOf(null)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun observeRows(mid: Long, section: FootprintSection, limit: Int) =
        syncState.map { it.isSyncing && it.mid == mid }.distinctUntilChanged().flatMapLatest { syncing ->
            val rows = repository.observeRows(mid, section, limit)
            // 同步中也能切换标签，但不随每次写入刷新列表。
            if (syncing) rows.take(1) else rows
        }

    fun sync() {
        val mid = currentMid.value
        if (mid <= 0L || _syncState.value.isImporting) return
        if (syncJob?.isActive == true && _syncState.value.mid == mid) return
        syncJob?.cancel()
        _syncState.value = FootprintSyncState(mid = mid, isSyncing = true)
        syncJob = viewModelScope.launch {
            try {
                val totalComments = repository.sync(mid) { tab, replyPages, likePages ->
                    _syncState.value = _syncState.value.copy(tab = tab, replyPages = replyPages, likePages = likePages)
                }
                _syncState.value = _syncState.value.copy(
                    isSyncing = false,
                    message = "同步完成 · 共 $totalComments 条评论"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("CommentFootprint", e) { "同步评论通知失败" }
                _syncState.value = _syncState.value.copy(
                    isSyncing = false,
                    message = "同步未完成：${e.message ?: "读取通知失败"}"
                )
            }
        }
    }

    fun stopSync() {
        if (!_syncState.value.isSyncing) return
        syncJob?.cancel()
        _syncState.value = _syncState.value.copy(isSyncing = false, message = "同步已暂停")
    }

    fun importToPublished() {
        val mid = currentMid.value
        val state = _syncState.value
        if (mid <= 0L || state.isSyncing || state.isImporting) return
        _syncState.value = state.copy(mid = mid, isImporting = true, message = "正在导入到我发布的")
        viewModelScope.launch {
            try {
                val count = repository.importToPublished(mid)
                val msg = if (count > 0) "已补充 $count 条记录到我发布的" else "没有可补充的新记录"
                _syncState.value = _syncState.value.copy(isImporting = false, message = msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("CommentFootprint", e) { "导入评论足迹失败" }
                _syncState.value = _syncState.value.copy(isImporting = false, message = "导入失败")
            }
        }
    }
}

internal data class FootprintSyncState(
    val mid: Long = 0L,
    val isSyncing: Boolean = false,
    val isImporting: Boolean = false,
    val tab: MsgFeedTab = MsgFeedTab.COMMENTS,
    val replyPages: Int = 0,
    val likePages: Int = 0,
    val message: String? = null
)
