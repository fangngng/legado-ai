package io.legado.app.help.ai

import android.os.Handler
import android.os.Looper
import io.legado.app.data.appDb
import io.legado.app.data.entities.CharacterCard
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * 正文已索引人名：收集本书人物卡的姓名/字号/别名（已建档，实线下划线，点击看人物卡），
 * 并后台抽取未建档的人名候选（波浪下划线，点击开始分析）。
 * 后台线程加载，完成后递增 version 并通知阅读页重绘。
 */
object CharacterNameIndex {

    class Match(val start: Int, val end: Int, val cardName: String, val indexed: Boolean)

    private class Term(val text: String, val cardName: String, val indexed: Boolean)

    /** 泛称/称谓不作为别名命中，避免正文中满屏下划线 */
    private val genericTerms = setOf(
        "将军", "大人", "老爷", "公子", "姑娘", "夫人", "先生", "主公", "令君",
        "殿下", "阁下", "军师", "掌门", "宗主", "教主", "帮主", "丞相", "陛下",
        "皇帝", "大王", "王爷", "兄长", "大哥", "二哥", "贤弟", "老师", "师父"
    )

    @Volatile
    var version: Long = 0L
        private set

    @Volatile
    private var termsByFirstChar: Map<Char, List<Term>> = emptyMap()

    @Volatile
    private var loadedBookUrl: String? = null

    @Volatile
    private var loadedChapterIndex: Int = 0

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "CharacterNameIndex") }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<WeakReference<() -> Unit>>()

    fun ensureLoaded(bookUrl: String, chapterIndex: Int) {
        if (bookUrl.isEmpty() || loadedBookUrl == bookUrl) return
        loadedBookUrl = bookUrl
        loadedChapterIndex = chapterIndex
        load(bookUrl, chapterIndex)
    }

    /** 人物卡新增/修改/删除后调用，重新索引当前书的人名 */
    fun refresh(bookUrl: String) {
        if (bookUrl.isEmpty()) return
        loadedBookUrl = bookUrl
        load(bookUrl, loadedChapterIndex)
    }

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) {
            if (listeners.none { it.get() === listener }) {
                listeners.add(WeakReference(listener))
            }
        }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) {
            listeners.removeAll { it.get() === listener || it.get() == null }
        }
    }

    private fun notifyListeners() {
        mainHandler.post {
            synchronized(listeners) {
                val iterator = listeners.iterator()
                while (iterator.hasNext()) {
                    val listener = iterator.next().get()
                    if (listener == null) {
                        iterator.remove()
                    } else {
                        listener.invoke()
                    }
                }
            }
        }
    }

    private fun load(bookUrl: String, chapterIndex: Int) {
        executor.execute {
            val cards = runCatching { appDb.characterCardDao.getByBook(bookUrl) }
                .getOrNull()
                .orEmpty()
            val indexed = buildIndexedTerms(cards)
            if (loadedBookUrl != bookUrl) return@execute
            val candidates = LinkedHashMap<String, String>()
            fun addCandidate(raw: String) {
                val term = raw.trim()
                if (term.length < 2 || term in genericTerms) return
                if (indexed.containsKey(term)) return
                if (indexed.keys.any { indexedTerm ->
                        indexedTerm.contains(term) || term.contains(indexedTerm)
                    }) return
                candidates.putIfAbsent(term, term)
            }
            // 已分析人物的关联人物（relations target）若尚未建档，优先作为波浪线候选，
            // 不依赖词频即可标注，便于点击后补充分析
            cards.forEach { card ->
                CharacterAnalyzer.parseRelations(card).forEach { relation ->
                    addCandidate(relation.target)
                }
            }
            termsByFirstChar = buildTermMap(indexed, candidates)
            version++
            notifyListeners()

            // 再后台抽取人名候选补充（较慢，不阻塞首批下划线显示）
            val names = runCatching {
                CharacterCorpus.buildNameCandidates(bookUrl, chapterIndex)
            }.getOrNull().orEmpty()
            if (loadedBookUrl != bookUrl) return@execute
            val before = candidates.size
            names.forEach { addCandidate(it) }
            if (candidates.size == before) return@execute
            termsByFirstChar = buildTermMap(indexed, candidates)
            version++
            notifyListeners()
        }
    }

    private fun buildIndexedTerms(cards: List<CharacterCard>): Map<String, String> {
        val termToCard = HashMap<String, String>()
        // 本名优先占位，避免别名与其他人物本名冲突时覆盖
        cards.forEach { card ->
            val canonical = card.name.trim()
            if (canonical.length >= 2) termToCard.putIfAbsent(canonical, canonical)
        }
        cards.forEach { card ->
            val canonical = card.name.trim()
            if (canonical.isEmpty()) return@forEach
            fun addTerm(raw: String) {
                val term = raw.trim()
                if (term.length < 2 || term in genericTerms) return
                termToCard.putIfAbsent(term, canonical)
            }
            addTerm(card.courtesyName)
            CharacterAnalyzer.parseAliases(card).forEach { addTerm(it) }
        }
        return termToCard
    }

    private fun buildTermMap(
        indexed: Map<String, String>,
        candidates: Map<String, String>
    ): Map<Char, List<Term>> {
        val map = HashMap<Char, MutableList<Term>>()
        indexed.forEach { (term, cardName) ->
            map.getOrPut(term[0]) { ArrayList() }.add(Term(term, cardName, true))
        }
        candidates.forEach { (term, _) ->
            map.getOrPut(term[0]) { ArrayList() }.add(Term(term, term, false))
        }
        // 同首字下按词长降序，优先匹配更长的名字；同长度已建档优先
        map.values.forEach { list ->
            list.sortWith(
                compareByDescending<Term> { it.text.length }
                    .thenByDescending { if (it.indexed) 1 else 0 }
            )
        }
        return map
    }

    /** 在一行文本中找出所有已建档人名与未建档候选人名（不重叠，最长优先） */
    fun findMatches(text: String): List<Match> {
        if (text.length < 2) return emptyList()
        val byFirst = termsByFirstChar
        if (byFirst.isEmpty()) return emptyList()
        var result: ArrayList<Match>? = null
        var i = 0
        val n = text.length
        while (i < n) {
            val candidates = byFirst[text[i]]
            if (candidates != null) {
                var matched: Term? = null
                for (term in candidates) {
                    val len = term.text.length
                    if (i + len <= n && text.regionMatches(i, term.text, 0, len)) {
                        matched = term
                        break
                    }
                }
                if (matched != null) {
                    if (result == null) result = ArrayList()
                    val end = i + matched.text.length
                    result.add(Match(i, end, matched.cardName, matched.indexed))
                    i = end
                    continue
                }
            }
            i++
        }
        return result ?: emptyList()
    }
}
