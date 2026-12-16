package com.naaammme.bbspace.feature.im.conversation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.emote.EmoteRepository
import com.naaammme.bbspace.core.im.ImRepository
import com.naaammme.bbspace.core.model.EmotePackage
import com.naaammme.bbspace.core.model.RichTextContent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ImEmotePanel(
    val packages: List<EmotePackage> = emptyList(),
    val emotes: Map<String, RichTextContent.Emote> = emptyMap()
)

@HiltViewModel
class ImConversationViewModel @Inject constructor(
    private val imRepo: ImRepository,
    emoteRepository: EmoteRepository
) : ViewModel() {

    val imPanel: StateFlow<ImEmotePanel> = emoteRepository.imPanelFlow()
        .map { packages -> ImEmotePanel(packages, packages.toRichTextEmotes()) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L, replayExpirationMillis = 0L),
            ImEmotePanel()
        )

    private var loadJob: Job? = null
    private val _uiState = MutableStateFlow(ImConversationUiState())
    val uiState: StateFlow<ImConversationUiState> = _uiState.asStateFlow()

    fun open(args: ImConversationArgs) {
        if (args.matches(_uiState.value.target)) return
        loadJob?.cancel()
        // 每次打开使用独立实例，A → B → A 时仍能区分第一次 A 的发送回包。
        val target = args.copy()
        _uiState.value = ImConversationUiState(target = target, isLoading = target.isValid)
        if (target.isValid) load(target)
    }

    fun loadMore() {
        val state = _uiState.value
        val target = state.target ?: return
        if (!state.hasMoreHistory || state.isLoadingMore) return
        val beforeSeqNo = state.messages.lastOrNull()?.seqNo ?: return
        _uiState.update { it.copy(isLoadingMore = true) }
        load(target, beforeSeqNo)
    }

    private fun load(target: ImConversationArgs, beforeSeqNo: Long? = null) {
        loadJob = viewModelScope.launch {
            val page = try {
                if (beforeSeqNo == null) {
                    imRepo.fetchConversation(target.talkerId, target.sessionType)
                } else {
                    imRepo.fetchOlderMessages(target.talkerId, target.sessionType, beforeSeqNo)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateCurrent(target) { it.copy(isLoading = false, isLoadingMore = false) }
                return@launch
            }
            updateCurrent(target) {
                it.copy(
                    messages = if (beforeSeqNo == null) page.messages else it.messages + page.messages,
                    hasMoreHistory = page.hasMoreHistory,
                    isLoading = false,
                    isLoadingMore = false
                )
            }
            if (beforeSeqNo == null && _uiState.value.target === target) {
                reportAck(target, page.messages.maxOfOrNull { it.seqNo })
            }
        }
    }

    private inline fun updateCurrent(
        target: ImConversationArgs,
        transform: (ImConversationUiState) -> ImConversationUiState
    ) {
        _uiState.update { if (it.target === target) transform(it) else it }
    }

    fun clearSendError() {
        _uiState.update { it.copy(sendErrorMessage = null) }
    }

    fun sendMessage(text: String) {
        val state = _uiState.value
        val target = state.target ?: return
        if (state.isSending || text.isBlank()) return
        if (!target.isValid) {
            _uiState.update { it.copy(sendErrorMessage = "会话信息无效") }
            return
        }
        _uiState.update { it.copy(isSending = true, sendErrorMessage = null) }
        viewModelScope.launch {
            try {
                val message = imRepo.sendConversationMessage(target.talkerId, target.sessionType, text)
                updateCurrent(target) {
                    it.copy(
                        messages = listOf(message) + it.messages,
                        isSending = false,
                        lastSentMessageKey = message.key
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, e) { "send im message failed talkerId=${target.talkerId}" }
                updateCurrent(target) {
                    it.copy(isSending = false, sendErrorMessage = e.message ?: "发送消息失败")
                }
            }
        }
    }

    private suspend fun reportAck(target: ImConversationArgs, seqNo: Long?) {
        if (seqNo == null || seqNo <= 0L) return
        try {
            imRepo.updateAck(target.talkerId, target.sessionType, seqNo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, e) { "update im ack failed talkerId=${target.talkerId}" }
        }
    }

    private companion object {
        const val TAG = "ImConversationViewModel"
    }
}

private fun List<EmotePackage>.toRichTextEmotes(): Map<String, RichTextContent.Emote> = buildMap {
    for (pkg in this@toRichTextEmotes) {
        for (emote in pkg.emotes) {
            if (!emote.isText) {
                put(emote.text, RichTextContent.Emote(emote.richUrl, if (emote.size > 1) 1.5f else 1f))
            }
        }
    }
}
