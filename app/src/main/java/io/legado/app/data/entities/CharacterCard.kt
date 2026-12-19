package io.legado.app.data.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * 人物卡片，按书籍存储，进度用于防剧透
 */
@Entity(
    tableName = "characterCards",
    primaryKeys = ["bookUrl", "name"],
    indices = [Index("bookUrl")]
)
data class CharacterCard(
    var bookUrl: String = "",
    var name: String = "",
    @ColumnInfo(defaultValue = "''")
    var surname: String = "",
    @ColumnInfo(defaultValue = "''")
    var courtesyName: String = "",
    var aliases: String = "",
    @ColumnInfo(defaultValue = "''")
    var title: String = "",
    @ColumnInfo(defaultValue = "''")
    var clan: String = "",
    @ColumnInfo(defaultValue = "''")
    var regime: String = "",
    var identity: String = "",
    var personality: String = "",
    var status: String = "",
    @ColumnInfo(defaultValue = "''")
    var resume: String = "",
    var relationsJson: String = "",
    var spoilerChapterIndex: Int = 0,
    var spoilerChapterTitle: String = "",
    var updatedAt: Long = 0L
)
