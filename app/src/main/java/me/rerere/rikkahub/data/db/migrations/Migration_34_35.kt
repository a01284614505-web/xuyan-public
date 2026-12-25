package me.rerere.rikkahub.data.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Add memory provenance/archive metadata without recreating or deleting existing tables. */
object Migration_34_35 : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `memory_file` ADD COLUMN `sources` TEXT NOT NULL DEFAULT '[]'")
        db.execSQL("ALTER TABLE `memory_file` ADD COLUMN `status` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE `memory_file` ADD COLUMN `excluded_at` INTEGER NOT NULL DEFAULT 0")
    }
}
