package com.naaammme.bbspace.core.published

import android.content.Context
import androidx.room.Room
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class PublishedRecordRepository @Inject constructor(
    private val dao: PublishedRecordDao
) {

    suspend fun save(record: PublishedRecord) {
        dao.upsert(record.toEntity())
    }

    suspend fun insertMissing(records: List<PublishedRecord>): Int {
        if (records.isEmpty()) return 0
        val entities = withContext(Dispatchers.Default) {
            records.map(PublishedRecord::toEntity)
        }
        return dao.insertIgnoreAll(entities).count { it != -1L }
    }

    suspend fun setCommentBanStatus(rpid: Long, isBanned: Boolean) {
        dao.setCommentBanStatus(PublishedRecordKeyTool.comment(rpid), isBanned)
    }

    suspend fun getRecords(
        keyword: String,
        sortDesc: Boolean,
        limit: Int,
        lastItem: PublishedRecord? = null,
        kind: Int? = null
    ): List<PublishedRecord> {
        return dao.getPage(
            buildPublishedRecordPageQuery(
                keyword = keyword,
                sortDesc = sortDesc,
                limit = limit,
                lastItem = lastItem,
                kind = kind
            )
        ).map(PublishedRecordEntity::toModel)
    }

    suspend fun getCount(): Int {
        return dao.getCount()
    }

    suspend fun delete(key: String): Boolean {
        return dao.deleteByKey(key) > 0
    }

    suspend fun exportJson(): String {
        val items = dao.getAll()
        return withContext(Dispatchers.Default) {
            JSONArray().apply {
                items.forEach { item ->
                    put(
                        JSONObject().apply {
                            put("key", item.key)
                            put("kind", item.kind)
                            put("item_id", item.itemId)
                            put("target_id", item.targetId)
                            put("target_type", item.targetType)
                            put("sender_mid", item.senderMid)
                            put("sender_name", item.senderName)
                            put("sender_avatar", item.senderAvatar)
                            put("content", item.content)
                            put("ctime", item.ctime)
                            put("root_id", item.rootId)
                            put("parent_id", item.parentId)
                            put("image_list_json", item.imageListJson ?: JSONObject.NULL)
                            put("is_banned", item.isBanned ?: JSONObject.NULL)
                            put("progress_ms", item.progressMs ?: JSONObject.NULL)
                        }
                    )
                }
            }.toString()
        }
    }

    suspend fun importJson(json: String): Int {
        val items = withContext(Dispatchers.Default) {
            val array = JSONArray(json)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(
                        PublishedRecord(
                            key = item.getString("key"),
                            kind = item.getInt("kind"),
                            itemId = item.getLong("item_id"),
                            targetId = item.getLong("target_id"),
                            targetType = item.getLong("target_type"),
                            senderMid = item.getLong("sender_mid"),
                            senderName = item.getString("sender_name"),
                            senderAvatar = item.getString("sender_avatar"),
                            content = item.getString("content"),
                            ctime = item.getLong("ctime"),
                            rootId = item.optLong("root_id"),
                            parentId = item.optLong("parent_id"),
                            imageListJson = item.opt("image_list_json") as? String,
                            isBanned = item.opt("is_banned") as? Boolean,
                            progressMs = (item.opt("progress_ms") as? Number)?.toLong()
                        ).toEntity()
                    )
                }
            }
        }
        if (items.isEmpty()) return 0
        dao.upsertAll(items)
        return items.size
    }
}

@Module
@InstallIn(SingletonComponent::class)
object PublishedModule {
    @Provides
    @Singleton
    fun providePublishedRecordDb(
        @ApplicationContext context: Context
    ): PublishedRecordDb {
        return Room.databaseBuilder(
            context,
            PublishedRecordDb::class.java,
            "published_record.db"
        )
            .addMigrations(
                PUBLISHED_RECORD_MIGRATION_1_2,
                PUBLISHED_RECORD_MIGRATION_2_3
            )
            .build()
    }

    @Provides
    fun providePublishedRecordDao(db: PublishedRecordDb): PublishedRecordDao {
        return db.dao()
    }
}
