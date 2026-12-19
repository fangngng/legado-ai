package io.legado.app.help.ai

import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp

/**
 * 人物分析语料：先在全书记忆范围内检索人物出现位置，再按时间轴覆盖选章，控制在字符预算内。
 * 单人物分析选取优先级：当前章节 > 最近命中章节（当前处境）> 最早命中章节（人物起点）
 * > 时间轴均匀抽样的命中章节 > 第一章（开篇常交代身份）> 最近章节兜底。
 */
object CharacterCorpus {

    private const val CURRENT_CHAPTER_CHARS = 20000
    private const val FIRST_CHAPTER_CHARS = 6000
    private const val MATCH_WINDOW_CHARS = 6000
    private const val HIT_WINDOW_BEFORE = 80
    private const val HIT_WINDOW_AFTER = 120
    private const val HIT_MAX_WINDOWS = 40
    private const val SPREAD_EDGE_CHAPTERS = 3
    private const val SCAN_RECENT_CHAPTERS = 250
    private const val SCAN_FIRST_CHAPTERS = 50

    private const val EVIDENCE_MAX_CHARS = 20000
    private const val EVIDENCE_CURRENT_CHARS = 8000
    private const val EVIDENCE_CHAPTER_CHARS = 3000
    private const val EVIDENCE_WINDOW_BEFORE = 80
    private const val EVIDENCE_WINDOW_AFTER = 120

    data class ScanCorpus(val names: List<String>, val evidence: String)

    /** 章节正文内存缓存：同一本书的连续人物分析/智能梳理避免重复读盘（按总字符数封顶淘汰最久未用章节） */
    private const val CHAPTER_CACHE_MAX_CHARS = 3_000_000
    private val chapterCache = LinkedHashMap<String, String>(256, 0.75f, true)
    private var chapterCacheChars = 0
    private val chapterCacheLock = Any()

    private fun cachedContent(book: Book, chapter: BookChapter): String? {
        val key = book.bookUrl + "\u0000" + chapter.index
        synchronized(chapterCacheLock) {
            chapterCache[key]?.let { return it }
        }
        val text = contentOf(book, chapter) ?: return null
        synchronized(chapterCacheLock) {
            chapterCache[key] = text
            chapterCacheChars += text.length
            val iterator = chapterCache.entries.iterator()
            while (chapterCacheChars > CHAPTER_CACHE_MAX_CHARS && iterator.hasNext()) {
                val entry = iterator.next()
                iterator.remove()
                chapterCacheChars -= entry.value.length
            }
        }
        return text
    }

    /** 从最近阅读范围本地抽取人名候选（用于正文中未建档人名的波浪下划线提示） */
    fun buildNameCandidates(bookUrl: String, curIndex: Int, limit: Int = 80): List<String> {
        if (bookUrl.isEmpty() || curIndex < 0) return emptyList()
        val book = appDb.bookDao.getBook(bookUrl) ?: return emptyList()
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl, 0, curIndex)
        if (chapters.isEmpty()) return emptyList()
        val texts = ArrayList<String>()
        for (chapter in scanRange(chapters)) {
            val text = cachedContent(book, chapter)?.takeIf { it.isNotEmpty() } ?: continue
            texts.add(text)
        }
        if (texts.isEmpty()) return emptyList()
        return CharacterNameExtractor.extract(texts, limit)
    }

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
            val text = cachedContent(book, chapter)?.takeIf { it.isNotEmpty() } ?: continue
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
        val firstCharFlags = BooleanArray(0x10000)
        names.forEach { firstCharFlags[it[0].code] = true }
        val budget = minOf(AiClient.contextChars, EVIDENCE_MAX_CHARS)
        val half = budget / 2
        val sb = StringBuilder()
        val added = HashSet<Int>()

        fun add(chapter: BookChapter, text: String, maxLen: Int) {
            if (chapter.index in added || sb.length >= budget) return
            val appended = appendChapterEvidence(
                sb, chapter, text, nameSet, firstCharFlags, maxLen, budget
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
        firstCharFlags: BooleanArray,
        maxLen: Int,
        budget: Int
    ): Boolean {
        if (sb.length >= budget) return false
        val windows = ArrayList<IntRange>()
        var i = 0
        var covered = 0
        while (i < text.length && covered < maxLen + 800 && windows.size < 40) {
            if (firstCharFlags[text[i].code]) {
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


    fun build(
        bookUrl: String,
        curIndex: Int,
        pageText: String,
        selectedText: String = "",
        startIndex: Int = -1,
        freshSince: Int = -1
    ): String {
        if (bookUrl.isEmpty() || curIndex < 0) return pageText
        val book = appDb.bookDao.getBook(bookUrl) ?: return pageText
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl, 0, curIndex)
        if (chapters.isEmpty()) return pageText
        // 增量模式（startIndex >= 0）：从上次分析章节前 10 章起检索（含衔接），
        // 不补开篇背景；上次分析点之后的新增章节未提及该人物时返回空串
        val incremental = startIndex >= 0
        val scanStart = startIndex.coerceAtLeast(0)

        val picked = sortedMapOf<Int, Pair<BookChapter, String>>()
        var remaining = AiClient.contextChars
        // 检索词：选中文本 + 已有卡片收录的本名/字号/别名，先检索再分析
        val terms = buildTerms(bookUrl, selectedText)

        fun put(chapter: BookChapter, body: String): Boolean {
            val overhead = chapter.title.length + 16
            if (body.isEmpty() || remaining <= overhead + 40) return false
            picked[chapter.index] = chapter to body
            remaining -= body.length + overhead
            return true
        }

        // 1) 当前章：围绕选区位置截取（增量模式下未提及该人物则不收录）
        val current = chapters.last()
        val currentText = cachedContent(book, current)
            ?: pageText.takeIf { it.isNotEmpty() }
        val currentMentioned = currentText != null && terms.any { currentText.contains(it) }
        if (currentText != null && (!incremental || currentMentioned)) {
            val body = clipAroundTerms(
                currentText.trim(), terms, minOf(CURRENT_CHAPTER_CHARS, remaining)
            )
            put(current, body)
        }

        // 2) 检索范围内提及该人物的章节（增量模式从 startIndex 开始）
        val hits = ArrayList<HitChapter>()
        if (terms.isNotEmpty()) {
            for (chapter in chapters) {
                if (chapter.index < scanStart) continue
                if (chapter.index == current.index) continue
                val text = cachedContent(book, chapter) ?: continue
                val windows = hitWindows(text, terms)
                if (windows.isNotEmpty()) hits.add(HitChapter(chapter, text, windows))
            }
        }

        // 增量模式：上次分析点之后没有新提及，则视为无新内容（衔接段单独出现不触发分析）
        if (incremental && !currentMentioned &&
            hits.none { freshSince < 0 || it.chapter.index > freshSince }
        ) {
            return ""
        }

        // 3) 命中章节：最近（处境）→ 最早（起点）→ 时间轴均匀补全，输出时按章节序拼接
        for (hit in spreadOrder(hits)) {
            if (remaining <= 40) break
            put(hit.chapter, renderWindows(hit, minOf(MATCH_WINDOW_CHARS, remaining)))
        }
        // 预算仍充裕时按时间顺序补入其余命中章节
        for (hit in hits) {
            if (remaining <= 40) break
            if (hit.chapter.index in picked) continue
            put(hit.chapter, renderWindows(hit, minOf(MATCH_WINDOW_CHARS, remaining)))
        }

        if (hits.isEmpty()) {
            // 增量模式没有新内容：返回空串由调用方跳过分析
            if (incremental) return ""
            // 4) 无命中回退：第一章 + 最近章节（保持原行为）
            val first = chapters.first()
            if (first.index == 0 && first.index != current.index) {
                val text = cachedContent(book, first)?.trim().orEmpty()
                put(first, clipAroundTerms(text, terms, minOf(FIRST_CHAPTER_CHARS, remaining)))
            }
            for (chapter in chapters.asReversed()) {
                if (remaining <= 40) break
                if (chapter.index in picked) continue
                val text = cachedContent(book, chapter)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                put(chapter, clipAroundTerms(text, terms, minOf(MATCH_WINDOW_CHARS, remaining)))
            }
        } else if (!incremental && remaining > FIRST_CHAPTER_CHARS) {
            // 命中已覆盖履历、预算仍充裕时补入第一章背景
            val first = chapters.first()
            if (first.index == 0 && first.index !in picked) {
                val text = cachedContent(book, first)?.trim().takeIf { !it.isNullOrEmpty() }
                if (text != null) put(first, clipAroundTerms(text, terms, FIRST_CHAPTER_CHARS))
            }
        }

        if (picked.isEmpty()) return if (incremental) "" else pageText
        return buildString {
            picked.values.forEach { (chapter, text) ->
                append("【第").append(chapter.index + 1).append("章 ").append(chapter.title).append("】\n")
                append(text).append("\n\n")
            }
        }.trimEnd()
    }

    private class HitChapter(
        val chapter: BookChapter,
        val text: String,
        val windows: List<IntRange>
    )

    private fun buildTerms(bookUrl: String, selectedText: String): List<String> {
        val terms = LinkedHashSet<String>()
        val anchor = selectedText.trim().take(20)
        if (anchor.length >= 2) terms.add(anchor)
        runCatching {
            if (bookUrl.isNotEmpty() && anchor.isNotEmpty())
                appDb.characterCardDao.getByNameOrAlias(bookUrl, anchor) else null
        }.getOrNull()?.let { card ->
            if (card.name.length >= 2) terms.add(card.name)
            if (card.courtesyName.length >= 2) terms.add(card.courtesyName)
            CharacterAnalyzer.parseAliases(card).forEach { if (it.length >= 2) terms.add(it) }
        }
        return terms.sortedByDescending { it.length }
    }

    /** 返回章节内所有提及窗口（合并重叠） */
    private fun hitWindows(text: String, terms: List<String>): List<IntRange> {
        if (text.isEmpty() || terms.isEmpty()) return emptyList()
        val raw = ArrayList<IntRange>()
        for (term in terms) {
            var from = 0
            while (raw.size < HIT_MAX_WINDOWS) {
                val i = text.indexOf(term, from)
                if (i < 0) break
                val start = (i - HIT_WINDOW_BEFORE).coerceAtLeast(0)
                val end = (i + term.length + HIT_WINDOW_AFTER).coerceAtMost(text.length)
                raw.add(start until end)
                from = i + term.length
            }
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortBy { it.first }
        val merged = ArrayList<IntRange>()
        for (w in raw) {
            val last = merged.lastOrNull()
            if (last != null && w.first <= last.last + 1) {
                merged[merged.size - 1] = last.first..maxOf(last.last, w.last)
            } else {
                merged.add(w)
            }
        }
        return merged
    }

    /** 选章顺序：最近若干章（当前处境）→ 最早若干章（人物起点）→ 中间均匀抽样 */
    private fun spreadOrder(hits: List<HitChapter>): List<HitChapter> {
        if (hits.size <= SPREAD_EDGE_CHAPTERS * 2) return hits
        val seen = HashSet<Int>()
        val order = ArrayList<HitChapter>()
        fun take(hit: HitChapter) {
            if (seen.add(hit.chapter.index)) order.add(hit)
        }
        hits.takeLast(SPREAD_EDGE_CHAPTERS).forEach(::take)
        hits.take(SPREAD_EDGE_CHAPTERS).forEach(::take)
        val middle = hits.subList(SPREAD_EDGE_CHAPTERS, hits.size - SPREAD_EDGE_CHAPTERS)
        if (middle.isNotEmpty()) {
            val step = ((middle.size + 9) / 10).coerceAtLeast(1)
            var idx = 0
            while (idx < middle.size) {
                take(middle[idx])
                idx += step
            }
        }
        return order
    }

    private fun renderWindows(hit: HitChapter, maxLen: Int): String {
        val piece = buildString {
            hit.windows.forEachIndexed { idx, w ->
                if (idx > 0) append("……")
                append(hit.text, w.first, w.last + 1)
            }
        }.trim()
        if (piece.length <= maxLen) return piece
        val head = maxLen * 2 / 3
        val tail = maxLen - head
        return piece.take(head) + "……" + piece.takeLast(tail)
    }

    private fun clipAroundTerms(text: String, terms: List<String>, maxLen: Int): String {
        if (text.length <= maxLen) return text
        var pos = -1
        for (term in terms) {
            val p = text.lastIndexOf(term)
            if (p > pos) pos = p
        }
        val start = if (pos >= 0) (pos - maxLen / 3).coerceIn(0, text.length - maxLen) else 0
        val end = start + maxLen
        return buildString {
            if (start > 0) append("…")
            append(text, start, end)
            if (end < text.length) append("…")
        }
    }

    private fun scanRange(chapters: List<BookChapter>): List<BookChapter> {
        if (chapters.size <= SCAN_RECENT_CHAPTERS + SCAN_FIRST_CHAPTERS) return chapters
        return (chapters.take(SCAN_FIRST_CHAPTERS) +
                chapters.takeLast(SCAN_RECENT_CHAPTERS))
            .distinctBy { it.index }
            .sortedBy { it.index }
    }

    private fun contentOf(book: Book, chapter: BookChapter): String? =
        runCatching { BookHelp.getContent(book, chapter) }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
}
