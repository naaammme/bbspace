package com.naaammme.bbspace.feature.bbspace.footprint

import com.naaammme.bbspace.core.model.MsgFeedTab
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_COMMENT
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_VIDEO_DANMAKU
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool
import com.naaammme.bbspace.core.model.im.MsgFeedItem

internal fun mapFootprintPage(mid: Long, items: List<MsgFeedItem>, tab: MsgFeedTab): CommentFootprint {
    val comments = mutableListOf<FootprintComment>()
    val replies = mutableListOf<FootprintReply>()
    val danmaku = mutableListOf<FootprintDanmaku>()
    for (item in items) {
        if (item.sourceId <= 0L) continue
        val reply = item.replyDetails
        if (tab == MsgFeedTab.LIKES) {
            val danmakuUri = item.danmakuUri
            if (danmakuUri != null) {
                danmaku += FootprintDanmaku(
                    ownerMid = mid,
                    danmakuId = item.sourceId,
                    content = item.sourceContent,
                    nativeUri = danmakuUri,
                    notificationTime = item.msgTime
                )
            } else if (reply == null && item.canOpenDetail) {
                comments += item.toFootprintComment(mid, item.sourceId, item.sourceContent)
            }
        } else if (tab == MsgFeedTab.COMMENTS && reply != null && reply.targetId > 0L) {
            val targetContent = item.targetReplyContent.ifBlank {
                if (reply.targetId == item.rootId) item.rootReplyContent else ""
            }
            comments += item.toFootprintComment(mid, reply.targetId, targetContent)

            val sender = item.users.singleOrNull()?.takeIf { it.mid > 0L } ?: continue
            replies += FootprintReply(
                ownerMid = mid,
                replyId = item.sourceId,
                commentId = reply.targetId,
                senderMid = sender.mid,
                senderName = sender.name,
                content = reply.content,
                notificationTime = item.msgTime
            )
        }
    }
    return CommentFootprint(comments, replies, danmaku)
}

private fun MsgFeedItem.toFootprintComment(mid: Long, commentId: Long, content: String) =
    FootprintComment(
        ownerMid = mid,
        commentId = commentId,
        subjectId = subjectId,
        subjectType = businessId,
        rootId = rootId,
        content = content.trim(),
        notificationTime = msgTime
    )

private val videoAidRegex = Regex("""bilibili://video/(\d+)""")
private val videoCidRegex = Regex("""[?&]cid=(\d+)""")

internal fun FootprintComment.toPublishedRecord(): PublishedRecord? {
    if (subjectId <= 0L || subjectType <= 0L) return null
    return PublishedRecord(
        key = PublishedRecordKeyTool.comment(commentId),
        kind = PUBLISHED_RECORD_KIND_COMMENT,
        itemId = commentId,
        targetId = subjectId,
        targetType = subjectType,
        senderMid = ownerMid,
        senderName = "我",
        senderAvatar = "",
        content = content,
        ctime = notificationTime,
        rootId = rootId
    )
}

internal fun FootprintDanmaku.toPublishedRecord(): PublishedRecord? {
    val aid = videoAidRegex.find(nativeUri)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }
        ?: return null
    val cid = videoCidRegex.find(nativeUri)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }
        ?: return null
    return PublishedRecord(
        key = PublishedRecordKeyTool.videoDanmaku(cid, aid, danmakuId),
        kind = PUBLISHED_RECORD_KIND_VIDEO_DANMAKU,
        itemId = danmakuId,
        targetId = aid,
        targetType = cid,
        senderMid = ownerMid,
        senderName = "我",
        senderAvatar = "",
        content = content,
        ctime = notificationTime
    )
}
