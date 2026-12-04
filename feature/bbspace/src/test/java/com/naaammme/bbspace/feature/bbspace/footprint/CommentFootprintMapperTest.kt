package com.naaammme.bbspace.feature.bbspace.footprint

import com.naaammme.bbspace.core.model.MsgFeedTab
import com.naaammme.bbspace.core.model.User
import com.naaammme.bbspace.core.model.im.MsgFeedItem
import com.naaammme.bbspace.core.model.im.MsgFeedReplyDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentFootprintMapperTest {
    @Test
    fun nestedReplyUsesTargetComment() {
        val page = mapReplies(replyCard())

        assertEquals(20L, page.comments.single().commentId)
        assertEquals(10L, page.comments.single().rootId)
        assertEquals("我的楼中楼评论", page.comments.single().content)
        assertEquals(30L, page.replies.single().replyId)
        assertEquals(2L, page.replies.single().senderMid)
    }

    @Test
    fun rootContentIsUsedOnlyWhenItIsTheTarget() {
        val root = replyCard(targetId = 10L).copy(targetReplyContent = "")
        val nested = replyCard().copy(targetReplyContent = "")

        assertEquals("根评论", mapReplies(root).comments.single().content)
        assertEquals("", mapReplies(nested).comments.single().content)
    }

    @Test
    fun directVideoCommentDoesNotEnterReplyRanking() {
        val page = mapReplies(replyCard(targetId = 0L).copy(rootId = 0L))

        assertTrue(page.comments.isEmpty())
        assertTrue(page.replies.isEmpty())
    }

    @Test
    fun commentLikeRecoversOwnCommentButDoesNotRecordReply() {
        val card = replyCard().copy(
            sourceContent = "我的评论",
            replyDetails = null
        )

        val page = mapFootprintPage(OWNER, listOf(card), MsgFeedTab.LIKES)

        assertEquals(30L, page.comments.single().commentId)
        assertEquals("我的评论", page.comments.single().content)
        assertTrue(page.replies.isEmpty())
        assertTrue(page.danmaku.isEmpty())
    }

    @Test
    fun danmakuLikeKeepsCoverTextNativeUriAndTime() {
        val uri = "bilibili://video/113973215105368?dm_progress=971356&cid=28295826105&dmid=1778572311545564672"
        val card = replyCard().copy(
            canOpenDetail = false,
            sourceId = 1778572311545564672L,
            sourceContent = "two steps ahead",
            msgTime = 1796043280L,
            replyDetails = null,
            danmakuUri = uri
        )

        val page = mapFootprintPage(OWNER, listOf(card), MsgFeedTab.LIKES)

        assertEquals(
            FootprintDanmaku(OWNER, 1778572311545564672L, "two steps ahead", uri, 1796043280L),
            page.danmaku.single()
        )
        assertTrue(page.comments.isEmpty())
        assertTrue(page.replies.isEmpty())
    }

    @Test
    fun rootTextFromNotificationCoverIsNotUsedAsReplyBody() {
        val card = replyCard(text = "").copy(sourceContent = "根评论预览")

        assertEquals("", mapReplies(card).replies.single().content)
    }

    private fun mapReplies(card: MsgFeedItem) = mapFootprintPage(OWNER, listOf(card), MsgFeedTab.COMMENTS)

    private fun replyCard(targetId: Long = 20L, text: String = "对方的回复") = MsgFeedItem(
        msgId = 15L,
        msgTime = 100L,
        isUnread = false,
        canOpenDetail = true,
        actionText = "",
        users = listOf(User(mid = 2L, name = "回复者", avatar = "")),
        coverImage = null,
        subjectId = 1L,
        rootId = 10L,
        sourceId = 30L,
        businessId = 1L,
        sourceContent = "对方的回复",
        rootReplyContent = "根评论",
        targetReplyContent = "我的楼中楼评论",
        replyDetails = MsgFeedReplyDetails(targetId, text)
    )

    private companion object {
        const val OWNER = 1L
    }
}
