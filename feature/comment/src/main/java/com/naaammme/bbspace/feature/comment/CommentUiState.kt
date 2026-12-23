package com.naaammme.bbspace.feature.comment

import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.COMMENT_FILTER_ALL
import com.naaammme.bbspace.core.model.CommentFilterTag
import com.naaammme.bbspace.core.model.CommentPage
import com.naaammme.bbspace.core.model.CommentReply
import com.naaammme.bbspace.core.model.CommentSort
import com.naaammme.bbspace.core.model.CommentSubject
import com.naaammme.bbspace.feature.comment.editor.CommentEditorTarget
import com.naaammme.bbspace.feature.comment.thread.CommentThreadState

@Immutable
data class CommentUiState(
    val subject: CommentSubject? = null,
    val upMid: Long = 0L,
    val currentMid: Long = 0L,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val busyReplyIds: Set<Long> = emptySet(),
    val error: String? = null,
    val loadMoreError: String? = null,
    val title: String = "评论",
    val count: Long = 0L,
    val sort: CommentSort = CommentSort.HOT,
    val canSwitchSort: Boolean = true,
    val filterTags: List<CommentFilterTag> = emptyList(),
    val selectedFilter: String = COMMENT_FILTER_ALL,
    val items: List<CommentReply> = emptyList(),
    val threadPane: CommentThreadState? = null,
    val replyCheckDialogText: String? = null,
    val nextOffset: String? = null,
    val endText: String? = null
) {
    val hasMore: Boolean
        get() = nextOffset != null
}

internal fun CommentPage.toUiState(current: CommentUiState): CommentUiState {
    return CommentUiState(
        subject = subject,
        upMid = upMid.takeIf { it > 0L } ?: current.upMid,
        currentMid = current.currentMid,
        busyReplyIds = current.busyReplyIds,
        loading = false,
        title = title,
        count = count,
        sort = sort,
        canSwitchSort = canSwitchSort,
        filterTags = filterTags,
        selectedFilter = selectedFilter,
        items = items,
        nextOffset = nextOffset,
        endText = endText
    )
}

internal fun mergeReplies(
    current: List<CommentReply>,
    append: List<CommentReply>
): List<CommentReply> = current + append

internal fun CommentUiState.updateReply(
    rpid: Long,
    transform: (CommentReply) -> CommentReply
): CommentUiState {
    val nextItems = items.updateReply(rpid, transform)
    val thread = threadPane ?: return if (nextItems === items) this else copy(items = nextItems)
    val nextRoot = if (thread.root.rpid == rpid) transform(thread.root) else thread.root
    val nextThreadItems = thread.items.updateReply(rpid, transform)
    val dialog = thread.dialog
    val nextDialog = dialog?.let { current ->
        val nextDialogItems = current.items.updateReply(rpid, transform)
        if (nextDialogItems === current.items) current else current.copy(items = nextDialogItems)
    }
    if (nextItems === items && nextRoot == thread.root &&
        nextThreadItems === thread.items && nextDialog === dialog
    ) {
        return this
    }
    return copy(
        items = nextItems,
        threadPane = thread.copy(
            root = nextRoot,
            items = nextThreadItems,
            dialog = nextDialog
        )
    )
}

private fun List<CommentReply>.updateReply(
    rpid: Long,
    transform: (CommentReply) -> CommentReply
): List<CommentReply> {
    val index = indexOfFirst { it.rpid == rpid }
    if (index < 0) return this
    val current = this[index]
    val updated = transform(current)
    if (updated == current) return this
    return toMutableList().apply {
        this[index] = updated
    }
}

internal fun CommentUiState.insertPublishedReply(
    target: CommentEditorTarget,
    reply: CommentReply
): CommentUiState {
    val nextCount = count + 1L
    if (!target.isReply) {
        val insertIndex = items.indexOfFirst { it.topLabel == null }
            .let { index -> if (index >= 0) index else items.size }
        return copy(
            count = nextCount,
            items = items.toMutableList().apply {
                add(insertIndex, reply)
            }
        )
    }

    val thread = threadPane
    if (thread != null && thread.rootRpid == target.rootRpid) {
        val nextRoot = thread.root.copy(
            replyCount = thread.root.replyCount + 1L,
            replyEntryText = null
        )
        val insertIndex = if (target.parentRpid == target.rootRpid) {
            0
        } else {
            (thread.items.indexOfFirst { it.rpid == target.parentRpid } + 1).coerceAtLeast(0)
        }
        val nextDialog = thread.dialog?.takeIf {
            reply.rootRpid == thread.rootRpid && reply.dialogId == it.dialogId
        }?.let { dialog ->
            dialog.copy(items = mergeReplies(dialog.items, listOf(reply)))
        } ?: thread.dialog
        return copy(
            count = nextCount,
            items = items.map { item ->
                if (item.rpid == thread.rootRpid) nextRoot else item
            },
            threadPane = thread.copy(
                root = nextRoot,
                count = thread.count + 1L,
                items = thread.items.toMutableList().apply {
                    add(insertIndex.coerceAtMost(size), reply)
                },
                dialog = nextDialog
            )
        )
    }

    return copy(
        count = nextCount,
        items = items.map { item ->
            if (item.rpid == target.rootRpid) {
                item.copy(
                    replyCount = item.replyCount + 1L,
                    replyEntryText = null
                )
            } else {
                item
            }
        }
    )
}

internal fun CommentUiState.removeDeletedReply(
    reply: CommentReply
): CommentUiState {
    val thread = threadPane
    if (thread != null && thread.root.rpid != reply.rpid) {
        val nextThreadItems = thread.items.filterNot { it.rpid == reply.rpid }
        val nextDialog = thread.dialog?.copy(items = thread.dialog.items.filterNot { it.rpid == reply.rpid })
        val removedFromDialog = thread.dialog != null && nextDialog != null && nextDialog.items.size != thread.dialog.items.size
        if (nextThreadItems.size != thread.items.size || removedFromDialog) {
            val nextRoot = thread.root.copy(
                replyCount = (thread.root.replyCount - 1L).coerceAtLeast(0L),
                replyEntryText = null
            )
            return copy(
                count = (count - 1L).coerceAtLeast(0L),
                items = items.map { if (it.rpid == thread.rootRpid) nextRoot else it },
                threadPane = thread.copy(
                    root = nextRoot,
                    count = (thread.count - 1L).coerceAtLeast(0L),
                    items = nextThreadItems,
                    dialog = nextDialog
                )
            )
        }
    }

    val nextItems = items.filterNot { it.rpid == reply.rpid }
    val removedFromMain = nextItems.size != items.size
    val isThreadRoot = thread?.root?.rpid == reply.rpid
    if (!removedFromMain && !isThreadRoot) return this
    return copy(
        count = (count - 1L).coerceAtLeast(0L),
        items = nextItems,
        threadPane = if (isThreadRoot) null else thread
    )
}
