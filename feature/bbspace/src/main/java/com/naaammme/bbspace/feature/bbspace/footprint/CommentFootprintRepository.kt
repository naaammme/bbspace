package com.naaammme.bbspace.feature.bbspace.footprint

import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.im.ImRepository
import com.naaammme.bbspace.core.model.MsgFeedTab
import com.naaammme.bbspace.core.model.im.MsgFeedCursor
import com.naaammme.bbspace.core.published.PublishedRecordRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random

internal data class CommentFootprint(
    val comments: List<FootprintComment>,
    val replies: List<FootprintReply>,
    val danmaku: List<FootprintDanmaku>
)

internal sealed interface FootprintSection {
    data object Comments : FootprintSection
    data object Responders : FootprintSection
    data class Replies(val senderMid: Long) : FootprintSection
    data object Danmaku : FootprintSection
}

@Singleton
internal class CommentFootprintRepository @Inject constructor(
    private val dao: CommentFootprintDao,
    private val imRepository: ImRepository,
    private val authProvider: AuthProvider,
    private val publishedRecordRepository: PublishedRecordRepository
) {
    private val syncMutex = Mutex()

    fun observeCheckpoint(mid: Long) = dao.observeCheckpoint(mid)

    suspend fun importToPublished(mid: Long): Int = syncMutex.withLock {
        val comments = dao.getAllComments(mid)
        val danmaku = dao.getAllDanmaku(mid)
        val records = withContext(Dispatchers.Default) {
            comments.mapNotNull(FootprintComment::toPublishedRecord) +
                danmaku.mapNotNull(FootprintDanmaku::toPublishedRecord)
        }
        publishedRecordRepository.insertMissing(records)
    }

    fun observeRows(mid: Long, section: FootprintSection, limit: Int): Flow<List<FootprintRow>> =
        when (section) {
            FootprintSection.Comments -> dao.observeComments(mid, limit)
            FootprintSection.Responders -> dao.observeResponders(mid, limit)
            is FootprintSection.Replies -> dao.observeReplies(mid, section.senderMid, limit)
            FootprintSection.Danmaku -> dao.observeDanmaku(mid, limit)
        }

    suspend fun sync(mid: Long, onProgress: (MsgFeedTab, Int, Int) -> Unit): Long = syncMutex.withLock {
        require(mid > 0L) { "请先登录" }
        val saved = dao.observeCheckpoint(mid).first()
        val pending = saved?.takeIf { it.tab.isNotEmpty() }
        var tab = pending?.let { MsgFeedTab.valueOf(it.tab) } ?: MsgFeedTab.COMMENTS
        var cursor = pending?.let { checkpoint ->
            checkpoint.cursorId?.let { MsgFeedCursor(it, checkpoint.cursorTime, checkpoint.cursorReplyMsgId, false) }
        }
        var replyPages = pending?.replyPages ?: 0
        var likePages = pending?.likePages ?: 0
        var latestReplyTime = saved?.latestReplyTime ?: 0L
        var latestLikeTime = saved?.latestLikeTime ?: 0L
        // 本轮已写入的新时间不能抬高截止线；恢复时沿用暂停前的截止线。
        var cutoffTime = pending?.cutoffTime ?: latestReplyTime
        while (true) {
            onProgress(tab, replyPages, likePages)
            delay(Random.nextLong(2_000L, 5_001L))
            check(authProvider.mid == mid) { "登录账号已切换" }
            val page = imRepository.fetchMsgFeedList(
                tab = tab,
                cursor = cursor,
                includeReplyDetails = tab == MsgFeedTab.COMMENTS
            )
            check(authProvider.mid == mid) { "登录账号已切换" }
            page.limitMessage?.let { error(it) }

            val cards = page.msgCards.takeWhile { it.msgTime <= 0L || it.msgTime >= cutoffTime }
            val reachedCutoff = cards.size < page.msgCards.size
            val next = page.cursor?.takeUnless { it.isEnd || reachedCutoff || (it.time > 0L && it.time < cutoffTime) }
            check(next == null || next != cursor) { "通知分页游标未前进" }
            val nextTab = when {
                next != null -> tab
                tab == MsgFeedTab.COMMENTS -> MsgFeedTab.LIKES
                else -> null
            }
            val records = withContext(Dispatchers.Default) { mapFootprintPage(mid, cards, tab) }
            val newestTime = cards.maxOfOrNull { it.msgTime } ?: 0L
            if (tab == MsgFeedTab.COMMENTS) {
                replyPages++
                latestReplyTime = maxOf(latestReplyTime, newestTime)
            } else {
                likePages++
                latestLikeTime = maxOf(latestLikeTime, newestTime)
            }
            val nextCutoff = when {
                next != null -> cutoffTime
                nextTab == MsgFeedTab.LIKES -> latestLikeTime
                else -> 0L
            }
            val checkpoint = FootprintCheckpoint(
                ownerMid = mid,
                tab = nextTab?.name.orEmpty(),
                cursorId = next?.id,
                cursorTime = next?.time ?: 0L,
                cursorReplyMsgId = next?.replymsgid ?: 0L,
                replyPages = replyPages,
                likePages = likePages,
                cutoffTime = nextCutoff,
                latestReplyTime = latestReplyTime,
                latestLikeTime = latestLikeTime
            )
            dao.savePage(records, checkpoint)
            onProgress(tab, replyPages, likePages)

            if (nextTab == null) break
            tab = nextTab
            cursor = next
            cutoffTime = nextCutoff
        }
        dao.countComments(mid)
    }
}
