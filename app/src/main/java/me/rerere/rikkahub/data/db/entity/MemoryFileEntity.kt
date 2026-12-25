package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(tableName = "memory_file", primaryKeys = ["assistant_id", "path"])
data class MemoryFileEntity(
    @ColumnInfo("assistant_id")
    val assistantId: String,
    @ColumnInfo("path")
    val path: String,
    @ColumnInfo("content")
    val content: String = "",
    @ColumnInfo("updated_at")
    val updatedAt: Long = 0,
    @ColumnInfo("sources", defaultValue = "'[]'")
    val sources: String = "[]",
    @ColumnInfo("status", defaultValue = "0")
    val status: Int = ACTIVE,
    @ColumnInfo("excluded_at", defaultValue = "0")
    val excludedAt: Long = 0,
) {
    companion object {
        const val ACTIVE = 0
        const val ARCHIVED = 1
        const val DELETED = 2
    }
}
