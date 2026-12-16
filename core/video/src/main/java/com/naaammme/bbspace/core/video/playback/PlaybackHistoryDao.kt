package com.naaammme.bbspace.core.video.playback

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
abstract class PlaybackHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsert(item: PlaybackHistoryEntity)

    @Query("SELECT * FROM playback_history WHERE id = :id LIMIT 1")
    abstract suspend fun getById(id: String): PlaybackHistoryEntity?

    @Query(
        """
        DELETE FROM playback_history
        WHERE uid = :uid
          AND id NOT IN (
            SELECT id FROM playback_history
            WHERE uid = :uid
            ORDER BY updatedAt DESC, id DESC
            LIMIT :limit
          )
        """
    )
    protected abstract suspend fun trimByUid(
        uid: Long,
        limit: Int
    )

    @Transaction
    open suspend fun upsertAndTrim(
        item: PlaybackHistoryEntity,
        limit: Int
    ) {
        upsert(item)
        trimByUid(item.uid, limit)
    }
}
