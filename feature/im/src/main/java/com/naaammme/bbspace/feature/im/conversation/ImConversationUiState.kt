package com.naaammme.bbspace.feature.im.conversation

import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.ImMessage
import com.naaammme.bbspace.core.model.ImSessionItem

@Immutable
data class ImConversationArgs(
    val talkerId: Long,
    val sessionType: Int,
    val title: String = "",
    val avatar: String? = null,
    val mid: Long? = null
) {
    val isValid: Boolean get() = talkerId > 0L && sessionType > 0

    fun matches(other: ImConversationArgs?): Boolean =
        other != null &&
            talkerId == other.talkerId &&
            sessionType == other.sessionType &&
            mid == other.mid
}

internal fun ImSessionItem.toConversationArgs(mid: Long? = null): ImConversationArgs? {
    return ImConversationArgs(
        talkerId = talkerId ?: return null,
        sessionType = sessionType ?: return null,
        title = name,
        avatar = avatar,
        mid = mid
    )
}

@Immutable
data class ImConversationUiState(
    val target: ImConversationArgs? = null,
    val messages: List<ImMessage> = emptyList(),
    val hasMoreHistory: Boolean = false,
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val isSending: Boolean = false,
    val sendErrorMessage: String? = null,
    val lastSentMessageKey: Long? = null
)
