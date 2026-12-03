package io.legado.app.data.entities

import androidx.room.Entity

/**
 * 主动识别的扫描进度，按书籍记录已梳理到的章节
 */
@Entity(tableName = "characterScans", primaryKeys = ["bookUrl"])
data class CharacterScan(
    var bookUrl: String = "",
    var scannedChapterIndex: Int = 0,
    var scannedChapterTitle: String = "",
    var updatedAt: Long = 0L
)
