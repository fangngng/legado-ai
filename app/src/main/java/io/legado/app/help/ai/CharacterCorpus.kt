package io.legado.app.help.ai

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp

/**
 * 人物分析语料：从已读章节中分层选取正文，控制在字符预算内。
 * 选取优先级：当前章节 > 第一章（开篇常交代身份） > 提及选中文本的章节 > 最近章节。
 * 超预算章节按提及位置截取窗口，避免大章节挤占全部预算。
 */
object CharacterCorpus {

    private const val CURRENT_CHAPTER_CHARS = 20000
    private const val FIRST_CHAPTER_CHARS = 6000
    private const val MATCH_WINDOW_CHARS = 6000
    private const val MATCH_MAX_CHAPTERS = 12
    private const val SCAN_RECENT_CHAPTERS = 250
    private const val SCAN_FIRST_CHAPTERS = 50

    private const val EVIDENCE_MAX_CHARS = 20000
    private const val EVIDENCE_CURRENT_CHARS = 8000
    private const val EVIDENCE_CHAPTER_CHARS = 3000
    private const val EVIDENCE_WINDOW_BEFORE = 80
    private const val EVIDENCE_WINDOW_AFTER = 120

    data class ScanCorpus(val names: List<String>, val evidence: String)

    /**
     * 两阶段梳理的语料：先本地提取人名候选，再围绕候选出现位置组织证据窗口。
     */
    fun buildScanCorpus(bookUrl: String, curIndex: Int): ScanCorpus? {
        if (bookUrl.isEmpty() || curIndex < 0) return null
        val book = appDb.bookDao.getBook(bookUrl) ?: return null
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl, 0, curIndex)
        if (chapters.isEmpty()) return null
        val texts = ArrayList<Pair<BookChapter, String>>()
        for (chapter in scanRange(chapters)) {
            val text = contentOf(book, chapter)?.takeIf { it.isNotEmpty() } ?: continue
            texts.add(chapter to text)
        }
        if (texts.isEmpty()) return null
        val names = CharacterNameExtractor.extract(texts.map { it.second })
        if (names.isEmpty()) return null
        val evidence = buildEvidence(texts, names)
        if (evidence.isBlank()) return null
        return ScanCorpus(names, evidence)
    }

    private fun buildEvidence(
        texts: List<Pair<BookChapter, String>>,
        names: List<String>
    ): String {
        val nameSet = HashSet(names)
        val firstChars = names.map { it[0] }.toHashSet()
        val budget = minOf(AiClient.contextChars, EVIDENCE_MAX_CHARS)
        val half = budget / 2
        val sb = StringBuilder()
        val added = HashSet<Int>()

        fun add(chapter: BookChapter, text: String, maxLen: Int) {
            if (chapter.index in added || sb.length >= budget) return
            val appended = appendChapterEvidence(
                sb, chapter, text, nameSet, firstChars, maxLen, budget
            )
            if (appended) added.add(chapter.index)
        }

        val current = texts.last()
        add(current.first, current.second, EVIDENCE_CURRENT_CHARS)

        val older = texts.dropLast(1)
        for ((chapter, text) in older.asReversed()) {
            if (sb.length >= half) break
            add(chapter, text, EVIDENCE_CHAPTER_CHARS)
        }
        for ((chapter, text) in older) {
            if (sb.length >= budget) break
            add(chapter, text, EVIDENCE_CHAPTER_CHARS)
        }
        return sb.toString().trimEnd()
    }

    private fun appendChapterEvidence(
        sb: StringBuilder,
        chapter: BookChapter,
        text: String,
        nameSet: Set<String>,
        firstChars: Set<Char>,
        maxLen: Int,
        budget: Int
    ): Boolean {
        if (sb.length >= budget) return false
        val windows = ArrayList<IntRange>()
        var i = 0
        var covered = 0
        while (i < text.length && covered < maxLen + 800 && windows.size < 40) {
            if (text[i] in firstChars) {
                var hit = 0
                for (len in 2..4) {
                    if (i + len <= text.length && text.substring(i, i + len) in nameSet) {
                        hit = len
                        break
                    }
                }
                if (hit > 0) {
                    val start = (i - EVIDENCE_WINDOW_BEFORE).coerceAtLeast(0)
                    val end = (i + hit + EVIDENCE_WINDOW_AFTER).coerceAtMost(text.length)
                    windows.add(start until end)
                    covered += end - start
                    i = end
                    continue
                }
            }
            i++
        }
        if (windows.isEmpty()) {
            if (sb.isEmpty()) {
                val take = minOf(EVIDENCE_CURRENT_CHARS / 2, budget)
                sb.append("【第").append(chapter.index + 1).append("章 ")
                    .append(chapter.title).append("】\n")
                sb.append(text.takeLast(take)).append("\n\n")
                return true
            }
            return false
        }
        windows.sortBy { it.first }
        val merged = ArrayList<IntRange>()
        for (w in windows) {
            val last = merged.lastOrNull()
            if (last != null && w.first <= last.last + 1) {
                merged[merged.size - 1] = last.first..maxOf(last.last, w.last)
            } else {
                merged.add(w)
            }
        }
        val piece = buildString {
            merged.forEachIndexed { idx, w ->
                if (idx > 0) append("……")
                append(text, w.first, w.last + 1)
            }
        }
        val take = minOf(maxLen, budget - sb.length)
        if (take <= 0) return false
        sb.append("【第").append(chapter.index + 1).append("章 ")
            .append(chapter.title).append("】\n")
        if (piece.length <= take) {
            sb.append(piece)
        } else {
            sb.append(piece, 0, take).append("……")
        }
        sb.append("\n\n")
        return true
    }


    fun build(bookUrl: String, curIndex: Int, pageText: String, selectedText: String = ""): String {
        if (bookUrl.isEmpty() || curIndex < 0) return pageText
        val book = appDb.bookDao.getBook(bookUrl) ?: return pageText
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl, 0, curIndex)
        if (chapters.isEmpty()) return pageText

        val picked = sortedMapOf<Int, Pair<BookChapter, String>>()
        var remaining = AiClient.contextChars
        val anchor = selectedText.trim().take(20)

        fun add(chapter: BookChapter, raw: String?, maxLen: Int): Boolean {
            if (remaining <= 40 || chapter.index in picked) return false
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val clipped = clip(text, anchor, minOf(maxLen, remaining))
            if (clipped.isEmpty()) return false
            picked[chapter.index] = chapter to clipped
            remaining -= clipped.length + chapter.title.length + 16
            return true
        }

        val current = chapters.last()
        val currentText = contentOf(book, current)
            ?: pageText.takeIf { it.isNotEmpty() }
        add(current, currentText, CURRENT_CHAPTER_CHARS)

        if (current.index > 0) {
            val first = chapters.first()
            if (first.index == 0) add(first, contentOf(book, first), FIRST_CHAPTER_CHARS)
        }

        if (anchor.length >= 2) {
            var matched = 0
            for (chapter in scanRange(chapters).asReversed()) {
                if (remaining <= 0 || matched >= MATCH_MAX_CHAPTERS) break
                if (chapter.index in picked) continue
                val text = contentOf(book, chapter) ?: continue
                if (!text.contains(anchor)) continue
                if (add(chapter, text, MATCH_WINDOW_CHARS)) matched++
            }
        }

        for (chapter in chapters.asReversed()) {
            if (remaining <= 0) break
            if (chapter.index in picked) continue
            add(chapter, contentOf(book, chapter), MATCH_WINDOW_CHARS)
        }

        if (picked.isEmpty()) return pageText
        return buildString {
            picked.values.forEach { (chapter, text) ->
                append("【第").append(chapter.index + 1).append("章 ").append(chapter.title).append("】\n")
                append(text).append("\n\n")
            }
        }.trimEnd()
    }

    private fun scanRange(chapters: List<BookChapter>): List<BookChapter> {
        if (chapters.size <= SCAN_RECENT_CHAPTERS + SCAN_FIRST_CHAPTERS) return chapters
        return (chapters.take(SCAN_FIRST_CHAPTERS) +
                chapters.takeLast(SCAN_RECENT_CHAPTERS))
            .distinctBy { it.index }
            .sortedBy { it.index }
    }

    private fun clip(text: String, anchor: String, maxLen: Int): String {
        if (text.length <= maxLen) return text
        val pos = if (anchor.isNotEmpty()) text.lastIndexOf(anchor) else -1
        val start = if (pos >= 0) (pos - maxLen / 3).coerceIn(0, text.length - maxLen) else 0
        val end = start + maxLen
        return buildString {
            if (start > 0) append("…")
            append(text, start, end)
            if (end < text.length) append("…")
        }
    }

    private fun contentOf(book: Book, chapter: BookChapter): String? =
        runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
}
