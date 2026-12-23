package com.naaammme.bbspace.feature.comment.dialog

import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.CommentReply

@Immutable
data class CommentDialogState(
    val dialogId: Long,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val loadMoreError: String? = null,
    val items: List<CommentReply> = emptyList(),
    val nextOffset: String? = null
) {
    val hasMore: Boolean
        get() = nextOffset != null
}
