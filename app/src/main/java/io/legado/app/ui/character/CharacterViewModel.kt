package io.legado.app.ui.character

import android.app.Application
import com.google.gson.Gson
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.CharacterCard
import io.legado.app.data.entities.CharacterScan
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.help.ai.CharacterCorpus
import io.legado.app.help.ai.CharacterNameIndex
import io.legado.app.help.ai.CharacterRelation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

class CharacterViewModel(application: Application) : BaseViewModel(application) {

    enum class AnalyzeOutcome { UPDATED, UP_TO_DATE, NO_NEW_CONTENT }

    companion object {
        /** 分析/梳理任务不随弹层关闭而取消：后台继续完成并自动写库、刷新正文人名索引 */
        private val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }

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
        onProgress: ((Int) -> Unit)? = null,
        onSuccess: (CharacterCard, AnalyzeOutcome) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute(scope = taskScope) {
            val old = if (bookUrl.isNotEmpty() && context.selectedText.isNotBlank()) {
                appDb.characterCardDao.getByNameOrAlias(bookUrl, context.selectedText.trim())
            } else null
            when {
                !forceFull && old != null && context.chapterIndex > old.spoilerChapterIndex -> {
                    // 有新读章节：从上次分析章节处增量更新
                    analyzeIncremental(context, old, bookUrl, onProgress)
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
                    val result = CharacterAnalyzer.analyze(enriched, onProgress)
                    // 弹层关闭会取消协程：取消后不再写库、不更新人物
                    ensureActive()
                    val card = result.card
                    // 模型偶尔漏写关系：进度未回退时保留已有关系，避免全量刷新丢数据
                    if (old != null && context.chapterIndex >= old.spoilerChapterIndex &&
                        CharacterAnalyzer.parseRelations(card).isEmpty()
                    ) {
                        card.relationsJson = old.relationsJson
                    }
                    if (bookUrl.isNotEmpty()) {
                        card.bookUrl = bookUrl
                        appDb.characterCardDao.upsert(card)
                        upsertOthers(bookUrl, result.others)
                        CharacterNameIndex.refresh(bookUrl)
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
    private suspend fun analyzeIncremental(
        context: CharacterAnalyzer.Context,
        old: CharacterCard,
        bookUrl: String,
        onProgress: ((Int) -> Unit)?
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
        val incoming = CharacterAnalyzer.analyzeIncremental(context.copy(corpus = corpus), old, onProgress)
        coroutineContext.ensureActive()
        val merged = mergeCard(old, incoming)
        merged.bookUrl = bookUrl
        appDb.characterCardDao.upsert(merged)
        CharacterNameIndex.refresh(bookUrl)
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
            CharacterNameIndex.refresh(bookUrl)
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
        onProgress: ((Int) -> Unit)? = null,
        onSuccess: (Int) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute(scope = taskScope) {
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
                    ),
                    onProgress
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
                    ),
                    onProgress
                )
            }
            ensureActive()
            val known = appDb.characterCardDao.getByBook(bookUrl).toMutableList()
            cards.forEach { incoming ->
                ensureActive()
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
            CharacterNameIndex.refresh(bookUrl)
            cards.size
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onError.invoke(it)
        }
    }

    /** 大语料全量分析顺带识别的其他人物：新人物直接建档，已有卡片只补空缺字段，不覆盖更完整的内容与进度 */
    private fun upsertOthers(bookUrl: String, others: List<CharacterCard>) {
        if (others.isEmpty()) return
        val known = appDb.characterCardDao.getByBook(bookUrl).toMutableList()
        others.forEach { incoming ->
            incoming.bookUrl = bookUrl
            val match = matchExisting(known, incoming)
            if (match == null) {
                known.add(incoming)
                appDb.characterCardDao.upsert(incoming)
            } else if (fillMissingCard(match, incoming)) {
                appDb.characterCardDao.upsert(match)
            }
        }
    }

    private fun fillMissingCard(old: CharacterCard, incoming: CharacterCard): Boolean {
        var changed = false
        if (old.surname.isBlank() && incoming.surname.isNotBlank()) {
            old.surname = incoming.surname
            changed = true
        }
        if (old.courtesyName.isBlank() && incoming.courtesyName.isNotBlank()) {
            old.courtesyName = incoming.courtesyName
            changed = true
        }
        if (old.title.isBlank() && incoming.title.isNotBlank()) {
            old.title = incoming.title
            changed = true
        }
        if (old.clan.isBlank() && incoming.clan.isNotBlank()) {
            old.clan = incoming.clan
            changed = true
        }
        if (old.regime.isBlank() && incoming.regime.isNotBlank()) {
            old.regime = incoming.regime
            changed = true
        }
        if (old.identity.isBlank() && incoming.identity.isNotBlank()) {
            old.identity = incoming.identity
            changed = true
        }
        if (old.personality.isBlank() && incoming.personality.isNotBlank()) {
            old.personality = incoming.personality
            changed = true
        }
        if (old.status.isBlank() && incoming.status.isNotBlank()) {
            old.status = incoming.status
            changed = true
        }
        val oldAliases = CharacterAnalyzer.parseAliases(old)
        val aliases = (oldAliases + CharacterAnalyzer.parseAliases(incoming))
            .filter { it.isNotBlank() }
            .distinct()
        if (aliases.size > oldAliases.size) {
            old.aliases = gson.toJson(aliases)
            changed = true
        }
        val relations = LinkedHashMap<String, CharacterRelation>()
        CharacterAnalyzer.parseRelations(old).forEach { relations[it.target] = it }
        val oldRelationCount = relations.size
        CharacterAnalyzer.parseRelations(incoming).forEach { rel ->
            if (rel.target.isNotBlank() && !relations.containsKey(rel.target)) {
                relations[rel.target] = rel
            }
        }
        if (relations.size > oldRelationCount) {
            old.relationsJson = gson.toJson(relations.values.toList())
            changed = true
        }
        if (changed) old.updatedAt = incoming.updatedAt
        return changed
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
        if (incoming.regime.isNotBlank()) old.regime = incoming.regime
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
