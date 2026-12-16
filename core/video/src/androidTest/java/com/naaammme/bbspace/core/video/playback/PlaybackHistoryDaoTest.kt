package com.naaammme.bbspace.core.video.playback

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackHistoryDaoTest {
    @Test
    fun upsertAndTrimOnlyEvictsOldestRowsForTheSameAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, PlaybackHistoryDb::class.java).build()
        try {
            val dao = db.dao()
            val oldest = PlaybackHistoryEntity(
                id = "1-oldest",
                uid = 1,
                biz = "ugc",
                aid = 10,
                cid = 20,
                epId = null,
                seasonId = null,
                durationMs = 60_000,
                progressMs = 10_000,
                watchMs = 10_000,
                updatedAt = 1,
                finished = false
            )
            val otherAccount = oldest.copy(id = "2-other", uid = 2)
            val middle = oldest.copy(id = "1-middle", aid = 11, cid = 21, updatedAt = 2)
            val newest = oldest.copy(id = "1-newest", aid = 12, cid = 22, updatedAt = 3)

            listOf(oldest, otherAccount, middle, newest).forEach { dao.upsertAndTrim(it, limit = 2) }

            assertNull(dao.getById(oldest.id))
            assertEquals(otherAccount, dao.getById(otherAccount.id))
            assertEquals(middle, dao.getById(middle.id))
            assertEquals(newest, dao.getById(newest.id))
        } finally {
            db.close()
        }
    }
}
