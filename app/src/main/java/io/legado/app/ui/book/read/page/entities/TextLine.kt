package io.legado.app.ui.book.read.page.entities

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Paint.FontMetrics
import android.graphics.Path
import android.os.Build
import androidx.annotation.Keep
import io.legado.app.help.PaintPool
import io.legado.app.help.ai.CharacterNameIndex
import io.legado.app.help.book.isImage
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.ContentTextView
import io.legado.app.ui.book.read.page.entities.TextPage.Companion.emptyTextPage
import io.legado.app.ui.book.read.page.entities.column.BaseColumn
import io.legado.app.ui.book.read.page.entities.column.TextColumn
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.canvasrecorder.recordIfNeededThenDraw
import io.legado.app.utils.dpToPx
import kotlin.math.min

/**
 * 行信息
 */
@Keep
@Suppress("unused", "MemberVisibilityCanBePrivate")
data class TextLine(
    var text: String = "",
    private val textColumns: ArrayList<BaseColumn> = arrayListOf(),
    var lineTop: Float = 0f,
    var lineBase: Float = 0f,
    var lineBottom: Float = 0f,
    var indentWidth: Float = 0f,
    var paragraphNum: Int = 0,
    var chapterPosition: Int = 0,
    var pagePosition: Int = 0,
    val isTitle: Boolean = false,
    var isParagraphEnd: Boolean = false,
    var isImage: Boolean = false,
    var startX: Float = 0f,
    var indentSize: Int = 0,
    var extraLetterSpacing: Float = 0f,
    var extraLetterSpacingOffsetX: Float = 0f,
    var wordSpacing: Float = 0f,
    var exceed: Boolean = false,
    var onlyTextColumn: Boolean = true,
) {

    val columns: List<BaseColumn> get() = textColumns
    val charSize: Int get() = text.length
    val lineStart: Float get() = textColumns.firstOrNull()?.start ?: 0f
    val lineEnd: Float get() = textColumns.lastOrNull()?.end ?: 0f
    val chapterIndices: IntRange get() = chapterPosition..chapterPosition + charSize
    val height: Float inline get() = lineBottom - lineTop
    val canvasRecorder = CanvasRecorderFactory.create()
    var searchResultColumnCount = 0
    var isReadAloud: Boolean = false
        set(value) {
            if (field != value) {
                invalidate()
            }
            if (value) {
                textPage.hasReadAloudSpan = true
            }
            field = value
        }
    var textPage: TextPage = emptyTextPage
    var isLeftLine = true
    /** 已索引人名区间缓存，按 CharacterNameIndex.version 惰性刷新 */
    private var nameSpanVersion: Long = -1L
    private var nameSpanStarts: IntArray = IntArray(0)
    private var nameSpanEnds: IntArray = IntArray(0)
    private var nameSpanCards: Array<String> = emptyArray()
    private var nameSpanIndexed: BooleanArray = BooleanArray(0)

    fun addColumn(column: BaseColumn) {
        if (column !is TextColumn) {
            onlyTextColumn = false
        }
        column.textLine = this
        textColumns.add(column)
    }

    fun getColumn(index: Int): BaseColumn {
        return textColumns.getOrElse(index) {
            textColumns.last()
        }
    }

    fun getColumnReverseAt(index: Int, offset: Int = 0): BaseColumn {
        return textColumns[textColumns.lastIndex - offset - index]
    }

    fun getColumnsCount(): Int {
        return textColumns.size
    }

    fun upTopBottom(durY: Float, textHeight: Float, fontMetrics: FontMetrics) {
        lineTop = ChapterProvider.paddingTop + durY
        lineBottom = lineTop + textHeight
        lineBase = lineBottom - fontMetrics.descent
    }

    fun isTouch(x: Float, y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
                && x >= lineStart
                && x <= lineEnd
    }

    fun isTouchY(y: Float, relativeOffset: Float): Boolean {
        return y > lineTop + relativeOffset
                && y < lineBottom + relativeOffset
    }

    fun isVisible(relativeOffset: Float): Boolean {
        val top = lineTop + relativeOffset
        val bottom = lineBottom + relativeOffset
        val width = bottom - top
        val visibleTop = ChapterProvider.paddingTop
        val visibleBottom = ChapterProvider.visibleBottom
        val visible = when {
            // 完全可视
            top >= visibleTop && bottom <= visibleBottom -> true
            top <= visibleTop && bottom >= visibleBottom -> true
            // 上方第一行部分可视
            top < visibleTop && bottom > visibleTop && bottom < visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (bottom - visibleTop) / width
                    visibleRate > 0.6
                }
            }
            // 下方第一行部分可视
            top > visibleTop && top < visibleBottom && bottom > visibleBottom -> {
                if (isImage) {
                    true
                } else {
                    val visibleRate = (visibleBottom - top) / width
                    visibleRate > 0.6
                }
            }
            // 不可视
            else -> false
        }
        return visible
    }

    fun draw(view: ContentTextView, canvas: Canvas) {
        if (AppConfig.optimizeRender) {
            canvasRecorder.recordIfNeededThenDraw(canvas, view.width, height.toInt()) {
                drawTextLine(view, this)
            }
        } else {
            drawTextLine(view, canvas)
        }
    }

    private fun drawTextLine(view: ContentTextView, canvas: Canvas) {
        if (checkFastDraw()) {
            fastDrawTextLine(view, canvas)
        } else {
            for (i in columns.indices) {
                columns[i].draw(view, canvas)
            }
        }
        if (!isImage) {
            drawNameHighlightUnderlines(canvas)
        }

        // 墨水屏模式下的朗读和搜索下划线
        if (AppConfig.isEInkMode && (isReadAloud || searchResultColumnCount > 0)) {
            val underlinePaint = PaintPool.obtain()
            underlinePaint.set(ChapterProvider.contentPaint)
            underlinePaint.strokeWidth = 1.dpToPx().toFloat()
            val lineY = height - 1.dpToPx()
            canvas.drawLine(lineStart + indentWidth, lineY, lineEnd, lineY, underlinePaint)
            PaintPool.recycle(underlinePaint)
        }
        
        if (ReadBookConfig.underline && !isImage && ReadBook.book?.isImage != true) {
            drawUnderline(canvas)
        }
    }

    @SuppressLint("NewApi")
    private fun fastDrawTextLine(view: ContentTextView, canvas: Canvas) {
        val textPaint = if (isTitle) {
            ChapterProvider.titlePaint
        } else {
            ChapterProvider.contentPaint
        }
        val textColor = if (isReadAloud) {
            ThemeStore.accentColor
        } else {
            ReadBookConfig.textColor
        }
        if (textPaint.color != textColor) {
            textPaint.color = textColor
        }
        val paint = PaintPool.obtain()
        paint.set(textPaint)
        val letterSpacing = paint.letterSpacing * paint.textSize
        val letterSpacingHalf = letterSpacing * 0.5f
        if (extraLetterSpacing != 0f) {
            paint.letterSpacing += extraLetterSpacing
        }
        if (wordSpacing != 0f) {
            paint.wordSpacing = wordSpacing
        }
        val offsetX = if (atLeastApi35) letterSpacingHalf else extraLetterSpacingOffsetX
        canvas.drawText(text, indentSize, text.length, startX + offsetX, lineBase - lineTop, paint)
        PaintPool.recycle(paint)
        for (i in columns.indices) {
            val column = columns[i] as TextColumn
            if (column.selected) {
                canvas.drawRect(column.start, 0f, column.end, height, view.selectedPaint)
            }
        }
    }

    /**
     * 绘制下划线
     */
    private fun drawUnderline(canvas: Canvas) {
        val lineY = height - 1.dpToPx()
        canvas.drawLine(
            lineStart + indentWidth,
            lineY,
            lineEnd,
            lineY,
            ChapterProvider.contentPaint
        )
    }

    private fun ensureNameSpans() {
        val version = CharacterNameIndex.version
        if (nameSpanVersion == version) return
        nameSpanVersion = version
        val matches = if (isTitle) emptyList() else CharacterNameIndex.findMatches(text)
        if (matches.isEmpty()) {
            nameSpanStarts = IntArray(0)
            nameSpanEnds = IntArray(0)
            nameSpanCards = emptyArray()
            nameSpanIndexed = BooleanArray(0)
            return
        }
        nameSpanStarts = IntArray(matches.size) { matches[it].start }
        nameSpanEnds = IntArray(matches.size) { matches[it].end }
        nameSpanCards = Array(matches.size) { matches[it].cardName }
        nameSpanIndexed = BooleanArray(matches.size) { matches[it].indexed }
    }

    /** 触摸字符是否落在已标注人名上，返回人物名（已建档返回卡名，未建档返回候选名） */
    fun linkedNameAt(charIndex: Int): String? {
        if (charIndex < 0 || columns.size != text.length) return null
        ensureNameSpans()
        for (i in nameSpanStarts.indices) {
            if (charIndex >= nameSpanStarts[i] && charIndex < nameSpanEnds[i]) {
                return nameSpanCards[i]
            }
        }
        return null
    }

    /** 人名下划线：已建档人名实线，未建档候选人名波浪线，颜色与正文一致 */
    private fun drawNameHighlightUnderlines(canvas: Canvas) {
        if (columns.size != text.length) return
        ensureNameSpans()
        if (nameSpanStarts.isEmpty()) return
        val underlinePaint = PaintPool.obtain()
        underlinePaint.color = if (isReadAloud) ThemeStore.accentColor else ReadBookConfig.textColor
        underlinePaint.style = Paint.Style.STROKE
        underlinePaint.strokeWidth = 1.dpToPx().toFloat()
        underlinePaint.isAntiAlias = true
        val lineY = height - 1.dpToPx()
        for (i in nameSpanStarts.indices) {
            val startCol = columns[nameSpanStarts[i]]
            val endCol = columns[nameSpanEnds[i] - 1]
            if (startCol !is TextColumn || endCol !is TextColumn) continue
            if (nameSpanIndexed[i]) {
                canvas.drawLine(startCol.start, lineY, endCol.end, lineY, underlinePaint)
            } else {
                drawWavyUnderline(canvas, startCol.start, endCol.end, lineY, underlinePaint)
            }
        }
        PaintPool.recycle(underlinePaint)
    }

    /** 波浪下划线：提示未建档人名，点击开始分析 */
    private fun drawWavyUnderline(canvas: Canvas, x1: Float, x2: Float, y: Float, paint: Paint) {
        val halfWave = 3f.dpToPx()
        val amp = 1.5f.dpToPx()
        val path = Path()
        path.moveTo(x1, y)
        var x = x1
        var up = true
        while (x < x2) {
            val end = min(x + halfWave, x2)
            val controlY = if (up) y - amp * 2f else y + amp * 2f
            path.quadTo((x + end) / 2f, controlY, end, y)
            x = end
            up = !up
        }
        canvas.drawPath(path, paint)
    }

    fun checkFastDraw(): Boolean {
        if (!AppConfig.optimizeRender || exceed || !onlyTextColumn || textPage.isMsgPage) {
            return false
        }
        if (wordSpacing != 0f && (!atLeastApi26 || !wordSpacingWorking)) {
            return false
        }
        return searchResultColumnCount == 0
    }

    fun invalidate() {
        invalidateSelf()
        textPage.invalidate()
    }

    fun invalidateSelf() {
        canvasRecorder.invalidate()
    }

    fun recycleRecorder() {
        canvasRecorder.recycle()
    }

    @SuppressLint("NewApi")
    companion object {
        val emptyTextLine = TextLine()
        private val atLeastApi26 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        private val atLeastApi35 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM
        private val wordSpacingWorking by lazy {
            // issue 3785 3846
            val paint = PaintPool.obtain()
            val text = "一二 三"
            val width1 = paint.measureText(text)
            try {
                paint.wordSpacing = 10f
                val width2 = paint.measureText(text)
                width2 - width1 == 10f
            } catch (e: NoSuchMethodError) {
                false
            } finally {
                PaintPool.recycle(paint)
            }
        }
    }

}
