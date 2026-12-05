package io.legado.app.ui.character

import android.app.Application
import com.google.gson.Gson
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.CharacterCard
import io.legado.app.data.entities.CharacterScan
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.help.ai.CharacterCorpus
import io.legado.app.help.ai.CharacterRelation

class CharacterViewModel(application: Application) : BaseViewModel(application) {

    enum class AnalyzeOutcome { UPDATED, UP_TO_DATE, NO_NEW_CONTENT }

    private val gson = Gson()

    fun getCached(bookUrl: String, name: String, onSuccess: (CharacterCard?) -> Unit) {
        execute {
            appDb.characterCardDao.getByNameOrAlias(bookUrl, name)
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onSuccess.invoke(null)
        }
    }

    fun analyze(
        context: CharacterAnalyzer.Context,
        bookUrl: String,
        forceFull: Boolean = false,
        onSuccess: (CharacterCard, AnalyzeOutcome) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute {
            val old = if (bookUrl.isNotEmpty() && context.selectedText.isNotBlank()) {
                appDb.characterCardDao.getByNameOrAlias(bookUrl, context.selectedText.trim())
            } else null
            when {
                !forceFull && old != null && context.chapterIndex > old.spoilerChapterIndex -> {
                    // 有新读章节：从上次分析章节处增量更新
                    analyzeIncremental(context, old, bookUrl)
                }
                !forceFull && old != null && context.chapterIndex == old.spoilerChapterIndex -> {
                    // 已分析到当前章节，无需重复调用模型
                    old to AnalyzeOutcome.UP_TO_DATE
                }
                else -> {
                    val enriched = if (bookUrl.isNotEmpty() && context.corpus.isEmpty()) {
                        context.copy(
                            corpus = CharacterCorpus.build(
                                bookUrl,
                                context.chapterIndex,
                                context.pageText,
                                context.selectedText
                            )
                        )
                    } else {
                        context
                    }
                    val card = CharacterAnalyzer.analyze(enriched)
                    // 模型偶尔漏写关系：进度未回退时保留已有关系，避免全量刷新丢数据
                    if (old != null && context.chapterIndex >= old.spoilerChapterIndex &&
                        CharacterAnalyzer.parseRelations(card).isEmpty()
                    ) {
                        card.relationsJson = old.relationsJson
                    }
                    if (bookUrl.isNotEmpty()) {
                        card.bookUrl = bookUrl
                        appDb.characterCardDao.upsert(card)
                    }
                    card to AnalyzeOutcome.UPDATED
                }
            }
        }.onSuccess {
            onSuccess.invoke(it.first, it.second)
        }.onError {
            onError.invoke(it)
        }
    }

    /** 新增章节未提及该人物时不调模型，直接返回旧卡（进度不前进，后续可再增量） */
    private fun analyzeIncremental(
        context: CharacterAnalyzer.Context,
        old: CharacterCard,
        bookUrl: String
    ): Pair<CharacterCard, AnalyzeOutcome> {
        val corpus = CharacterCorpus.build(
            bookUrl,
            context.chapterIndex,
            context.pageText,
            context.selectedText,
            // 检索范围：上次分析章节前 10 章（衔接上下文）至当前章
            startIndex = (old.spoilerChapterIndex - 10).coerceAtLeast(0),
            freshSince = old.spoilerChapterIndex
        )
        if (corpus.isBlank()) return old to AnalyzeOutcome.NO_NEW_CONTENT
        val incoming = CharacterAnalyzer.analyzeIncremental(context.copy(corpus = corpus), old)
        val merged = mergeCard(old, incoming)
        merged.bookUrl = bookUrl
        appDb.characterCardDao.upsert(merged)
        return merged to AnalyzeOutcome.UPDATED
    }

    fun getBookCards(bookUrl: String, onSuccess: (List<CharacterCard>) -> Unit) {
        execute {
            appDb.characterCardDao.getByBook(bookUrl)
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onSuccess.invoke(emptyList())
        }
    }

    fun deleteCard(bookUrl: String, name: String, onDone: () -> Unit) {
        execute {
            appDb.characterCardDao.deleteByName(bookUrl, name)
        }.onSuccess {
            onDone.invoke()
        }.onError {
            onDone.invoke()
        }
    }

    fun scanBook(
        bookUrl: String,
        chapterIndex: Int,
        chapterCount: Int,
        chapterTitle: String,
        onSuccess: (Int) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute {
            val book = appDb.bookDao.getBook(bookUrl)
                ?: throw IllegalStateException("book not found")
            val scan = CharacterCorpus.buildScanCorpus(bookUrl, chapterIndex)
            val cards = if (scan != null) {
                CharacterAnalyzer.analyzeNamed(
                    CharacterAnalyzer.NamedContext(
                        bookName = book.name,
                        author = book.author,
                        chapterIndex = chapterIndex,
                        chapterCount = chapterCount,
                        chapterTitle = chapterTitle,
                        namesText = scan.names.joinToString("、"),
                        corpus = scan.evidence
                    )
                )
            } else {
                val corpus = CharacterCorpus.build(bookUrl, chapterIndex, "", "")
                if (corpus.isBlank()) return@execute 0
                CharacterAnalyzer.analyzeBatch(
                    CharacterAnalyzer.BatchContext(
                        bookName = book.name,
                        author = book.author,
                        chapterIndex = chapterIndex,
                        chapterCount = chapterCount,
                        chapterTitle = chapterTitle,
                        corpus = corpus
                    )
                )
            }
            val known = appDb.characterCardDao.getByBook(bookUrl).toMutableList()
            cards.forEach { incoming ->
                incoming.bookUrl = bookUrl
                val match = matchExisting(known, incoming)
                val merged = if (match != null) {
                    known.remove(match)
                    mergeCard(match, incoming)
                } else {
                    incoming
                }
                known.add(merged)
                appDb.characterCardDao.upsert(merged)
            }
            appDb.characterScanDao.upsert(
                CharacterScan(
                    bookUrl = bookUrl,
                    scannedChapterIndex = chapterIndex,
                    scannedChapterTitle = chapterTitle,
                    updatedAt = System.currentTimeMillis()
                )
            )
            cards.size
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onError.invoke(it)
        }
    }

    private fun matchExisting(known: List<CharacterCard>, incoming: CharacterCard): CharacterCard? {
        known.firstOrNull { it.name == incoming.name }?.let { return it }
        val incomingNames = namesOf(incoming)
        if (incomingNames.isEmpty()) return null
        return known.firstOrNull { old ->
            old.name in incomingNames || namesOf(old).any { it in incomingNames }
        }
    }

    private fun namesOf(card: CharacterCard): Set<String> =
        (CharacterAnalyzer.parseAliases(card) + listOf(card.courtesyName))
            .filter { it.isNotBlank() }
            .toSet()

    private fun mergeCard(old: CharacterCard, incoming: CharacterCard): CharacterCard {
        if (incoming.surname.isNotBlank()) old.surname = incoming.surname
        if (incoming.courtesyName.isNotBlank()) old.courtesyName = incoming.courtesyName
        if (incoming.title.isNotBlank()) old.title = incoming.title
        if (incoming.clan.isNotBlank()) old.clan = incoming.clan
        if (incoming.identity.isNotBlank()) old.identity = incoming.identity
        if (incoming.personality.isNotBlank()) old.personality = incoming.personality
        if (incoming.status.isNotBlank()) old.status = incoming.status
        if (incoming.resume.isNotBlank()) old.resume = incoming.resume
        old.aliases = gson.toJson(
            (CharacterAnalyzer.parseAliases(old) + CharacterAnalyzer.parseAliases(incoming))
                .filter { it.isNotBlank() }
                .distinct()
        )
        // 同一对象关系以新值覆盖旧值，避免增量累积出重复条目
        val relationsByTarget = LinkedHashMap<String, CharacterRelation>()
        CharacterAnalyzer.parseRelations(old).forEach { relationsByTarget[it.target] = it }
        CharacterAnalyzer.parseRelations(incoming).forEach { relationsByTarget[it.target] = it }
        old.relationsJson = gson.toJson(relationsByTarget.values.toList())
        old.spoilerChapterIndex = incoming.spoilerChapterIndex
        old.spoilerChapterTitle = incoming.spoilerChapterTitle
        old.updatedAt = incoming.updatedAt
        return old
    }
}
