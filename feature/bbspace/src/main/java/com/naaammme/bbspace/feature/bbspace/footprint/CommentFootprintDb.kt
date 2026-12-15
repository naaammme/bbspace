package com.naaammme.bbspace.feature.bbspace.footprint

import android.content.Context
import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "footprint_comment",
    primaryKeys = ["ownerMid", "commentId"],
    indices = [Index(name = "footprint_comment_time", value = ["ownerMid", "notificationTime", "commentId"])]
)
internal data class FootprintComment(
    val ownerMid: Long,
    val commentId: Long,
    val subjectId: Long,
    val subjectType: Long,
    val rootId: Long,
    val content: String,
    val notificationTime: Long
)

@Entity(
    tableName = "footprint_reply",
    primaryKeys = ["ownerMid", "replyId"],
    indices = [
        Index(name = "footprint_reply_comment", value = ["ownerMid", "commentId"]),
        Index(name = "footprint_reply_sender", value = ["ownerMid", "senderMid", "notificationTime", "replyId"])
    ]
)
internal data class FootprintReply(
    val ownerMid: Long,
    val replyId: Long,
    val commentId: Long,
    val senderMid: Long,
    val senderName: String,
    val content: String,
    val notificationTime: Long
)

@Entity(
    tableName = "footprint_danmaku",
    primaryKeys = ["ownerMid", "danmakuId"],
    indices = [Index(name = "footprint_danmaku_time", value = ["ownerMid", "notificationTime", "danmakuId"])]
)
internal data class FootprintDanmaku(
    val ownerMid: Long,
    val danmakuId: Long,
    val content: String,
    val nativeUri: String,
    val notificationTime: Long
) : FootprintRow

@Entity(tableName = "footprint_checkpoint")
internal data class FootprintCheckpoint(
    @PrimaryKey val ownerMid: Long,
    // 空字符串表示已完成本轮，仍保留两类通知的最新时间。
    val tab: String,
    val cursorId: Long?,
    val cursorTime: Long,
    val cursorReplyMsgId: Long,
    val replyPages: Int,
    val likePages: Int,
    @ColumnInfo(defaultValue = "0") val cutoffTime: Long,
    @ColumnInfo(defaultValue = "0") val latestReplyTime: Long,
    @ColumnInfo(defaultValue = "0") val latestLikeTime: Long
)

internal sealed interface FootprintRow

internal data class FootprintCommentRow(
    @Embedded val comment: FootprintComment,
    val replyCount: Int
) : FootprintRow

internal data class FootprintResponder(val mid: Long, val name: String, val replyCount: Int) : FootprintRow

internal data class FootprintReplyRow(
    @Embedded val reply: FootprintReply,
    @Embedded(prefix = "original_") val comment: FootprintComment
) : FootprintRow

private const val ORIGINAL_COLUMNS = """
    c.ownerMid AS original_ownerMid, c.commentId AS original_commentId, c.subjectId AS original_subjectId,
    c.subjectType AS original_subjectType, c.rootId AS original_rootId, c.content AS original_content,
    c.notificationTime AS original_notificationTime
"""

@Dao
internal abstract class CommentFootprintDao {
    @Query(
        """SELECT c.*, (SELECT COUNT(*) FROM footprint_reply AS r
                WHERE r.ownerMid = c.ownerMid AND r.commentId = c.commentId) AS replyCount
            FROM footprint_comment AS c WHERE c.ownerMid = :mid
            ORDER BY c.notificationTime DESC, c.commentId DESC LIMIT :limit"""
    )
    abstract fun observeComments(mid: Long, limit: Int): Flow<List<FootprintCommentRow>>

    @Query("SELECT COUNT(*) FROM footprint_comment WHERE ownerMid = :mid")
    abstract suspend fun countComments(mid: Long): Long

    @Query(
        """SELECT g.mid, g.replyCount, (SELECT r.senderName FROM footprint_reply AS r
                WHERE r.ownerMid = :mid AND r.senderMid = g.mid
                ORDER BY r.notificationTime DESC, r.replyId DESC LIMIT 1) AS name
            FROM (SELECT senderMid AS mid, COUNT(*) AS replyCount, MAX(notificationTime) AS latestTime
                FROM footprint_reply WHERE ownerMid = :mid GROUP BY senderMid
                ORDER BY replyCount DESC, latestTime DESC, mid LIMIT :limit) AS g
            ORDER BY g.replyCount DESC, g.latestTime DESC, g.mid"""
    )
    abstract fun observeResponders(mid: Long, limit: Int): Flow<List<FootprintResponder>>

    @Query(
        """SELECT r.*, """ + ORIGINAL_COLUMNS + """
            FROM footprint_reply AS r JOIN footprint_comment AS c
                ON c.ownerMid = r.ownerMid AND c.commentId = r.commentId
            WHERE r.ownerMid = :mid AND r.senderMid = :senderMid
            ORDER BY r.notificationTime DESC, r.replyId DESC LIMIT :limit"""
    )
    abstract fun observeReplies(mid: Long, senderMid: Long, limit: Int): Flow<List<FootprintReplyRow>>

    @Query(
        """SELECT * FROM footprint_danmaku WHERE ownerMid = :mid
            ORDER BY notificationTime DESC, danmakuId DESC LIMIT :limit"""
    )
    abstract fun observeDanmaku(mid: Long, limit: Int): Flow<List<FootprintDanmaku>>

    @Query("SELECT * FROM footprint_comment WHERE ownerMid = :mid")
    abstract suspend fun getAllComments(mid: Long): List<FootprintComment>

    @Query("SELECT * FROM footprint_danmaku WHERE ownerMid = :mid")
    abstract suspend fun getAllDanmaku(mid: Long): List<FootprintDanmaku>

    @Query("SELECT * FROM footprint_checkpoint WHERE ownerMid = :mid")
    abstract fun observeCheckpoint(mid: Long): Flow<FootprintCheckpoint?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun saveCheckpoint(checkpoint: FootprintCheckpoint)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertComments(comments: List<FootprintComment>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertReplies(replies: List<FootprintReply>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun saveDanmaku(danmaku: List<FootprintDanmaku>)

    @Query(
        """UPDATE footprint_reply SET content = :content
            WHERE ownerMid = :mid AND replyId = :replyId AND trim(content, char(9, 10, 13, 32)) = ''"""
    )
    protected abstract suspend fun fillReplyContent(mid: Long, replyId: Long, content: String)

    @Query(
        """UPDATE footprint_comment
            SET notificationTime = MAX(notificationTime, :notificationTime),
                content = CASE WHEN content = '' THEN :content ELSE content END,
                subjectId = CASE WHEN subjectId = 0 THEN :subjectId ELSE subjectId END,
                subjectType = CASE WHEN subjectType = 0 THEN :subjectType ELSE subjectType END,
                rootId = CASE WHEN rootId = 0 THEN :rootId ELSE rootId END
            WHERE ownerMid = :mid AND commentId = :commentId
                AND (notificationTime < :notificationTime OR (content = '' AND :content != '')
                    OR (subjectId = 0 AND :subjectId > 0) OR (subjectType = 0 AND :subjectType > 0)
                    OR (rootId = 0 AND :rootId > 0))"""
    )
    protected abstract suspend fun updateComment(
        mid: Long,
        commentId: Long,
        notificationTime: Long,
        content: String,
        subjectId: Long,
        subjectType: Long,
        rootId: Long
    )

    @Transaction
    open suspend fun savePage(page: CommentFootprint, checkpoint: FootprintCheckpoint) {
        insertComments(page.comments).forEachIndexed { index, rowId ->
            if (rowId == -1L) {
                val comment = page.comments[index]
                updateComment(
                    comment.ownerMid, comment.commentId, comment.notificationTime, comment.content,
                    comment.subjectId, comment.subjectType, comment.rootId
                )
            }
        }
        insertReplies(page.replies).forEachIndexed { index, rowId ->
            if (rowId == -1L) {
                val reply = page.replies[index]
                if (reply.content.isNotBlank()) {
                    fillReplyContent(reply.ownerMid, reply.replyId, reply.content)
                }
            }
        }
        saveDanmaku(page.danmaku)
        saveCheckpoint(checkpoint)
    }
}

@Database(
    entities = [FootprintComment::class, FootprintReply::class, FootprintDanmaku::class, FootprintCheckpoint::class],
    version = 7,
    exportSchema = false
)
internal abstract class CommentFootprintDb : RoomDatabase() {
    abstract fun dao(): CommentFootprintDao
}

@Module
@InstallIn(SingletonComponent::class)
internal object CommentFootprintModule {
    @Provides
    @Singleton
    fun provideCommentFootprintDao(@ApplicationContext context: Context): CommentFootprintDao =
        Room.databaseBuilder(context, CommentFootprintDb::class.java, "comment_footprint.db")
            .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4, 5, 6)
            .build()
            .dao()
}
