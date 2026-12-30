package com.naaammme.bbspace.core.model.im

import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.User
import com.naaammme.bbspace.core.model.VideoTarget

sealed interface MsgFeedTarget {
    @Immutable
    data class Video(
        val target: VideoTarget,
        val seekToMs: Long? = null
    ) : MsgFeedTarget

    @Immutable
    data class Dynamic(
        val opusId: String,
        val opusType: Int = 0
    ) : MsgFeedTarget
}

@Immutable
data class MsgFeedItem(
    val msgId: Long,
    val msgTime: Long,
    val isUnread: Boolean,
    val canOpenDetail: Boolean,
    val actionText: String,
    val users: List<User>,
    val coverImage: String?,

    val subjectId: Long,
    val rootId: Long,
    val sourceId: Long,
    val businessId: Long,
    val sourceContent: String,
    val rootReplyContent: String,
    val targetReplyContent: String,
    val replyDetails: MsgFeedReplyDetails? = null,
    val danmakuUri: String? = null,
    val target: MsgFeedTarget? = null,
)

@Immutable
data class MsgFeedReplyDetails(
    val targetId: Long,
    val content: String,
)

@Immutable
data class MsgFeedCursor(
    val id: Long,
    val time: Long,
    val replymsgid: Long,
    val isEnd: Boolean,
)

@Immutable
data class MsgFeedPage(
    val cursor: MsgFeedCursor?,
    val msgCards: List<MsgFeedItem>,
    val limitMessage: String? = null,
)
