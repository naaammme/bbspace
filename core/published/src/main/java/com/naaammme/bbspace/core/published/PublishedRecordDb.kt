package com.naaammme.bbspace.core.published

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val PUBLISHED_RECORD_MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE published_record ADD COLUMN is_banned INTEGER")
    }
}

internal val PUBLISHED_RECORD_MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE published_record ADD COLUMN progress_ms INTEGER")
    }
}

@Database(
    entities = [PublishedRecordEntity::class],
    version = 3,
    exportSchema = false
)
abstract class PublishedRecordDb : RoomDatabase() {
    abstract fun dao(): PublishedRecordDao
}
