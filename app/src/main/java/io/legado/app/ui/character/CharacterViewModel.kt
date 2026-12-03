package io.legado.app.ui.character

import android.app.Application
import com.google.gson.Gson
import io.legado.app.base.BaseViewModel
import io.legado.app.data.appDb
import io.legado.app.data.entities.CharacterCard
import io.legado.app.data.entities.CharacterScan
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.help.ai.CharacterCorpus

class CharacterViewModel(application: Application) : BaseViewModel(application) {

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
        onSuccess: (CharacterCard) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        execute {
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
            if (bookUrl.isNotEmpty()) {
                card.bookUrl = bookUrl
                appDb.characterCardDao.upsert(card)
            }
            card
        }.onSuccess {
            onSuccess.invoke(it)
        }.onError {
            onError.invoke(it)
        }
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
        old.aliases = gson.toJson(
            (CharacterAnalyzer.parseAliases(old) + CharacterAnalyzer.parseAliases(incoming))
                .filter { it.isNotBlank() }
                .distinct()
        )
        val relations = CharacterAnalyzer.parseRelations(old).toMutableList()
        CharacterAnalyzer.parseRelations(incoming).forEach { relation ->
            val exists = relations.any {
                it.target == relation.target && it.type == relation.type
            }
            if (!exists) relations.add(relation)
        }
        old.relationsJson = gson.toJson(relations)
        old.spoilerChapterIndex = incoming.spoilerChapterIndex
        old.spoilerChapterTitle = incoming.spoilerChapterTitle
        old.updatedAt = incoming.updatedAt
        return old
    }
}
