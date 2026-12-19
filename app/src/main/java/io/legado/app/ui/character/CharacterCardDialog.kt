package io.legado.app.ui.character

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.entities.CharacterCard
import io.legado.app.databinding.DialogCharacterCardBinding
import io.legado.app.help.ai.AiClient
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.model.ReadBook
import io.legado.app.utils.setHtml
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import io.legado.app.utils.invisible
import io.legado.app.utils.gone

/**
 * 人物卡片：划词后查看人物信息、关系与当前状态
 */
class CharacterCardDialog() : BaseDialogFragment(R.layout.dialog_character_card) {

    constructor(name: String, pageText: String = "") : this() {
        arguments = Bundle().apply {
            putString("name", name)
            putString("page_text", pageText)
        }
    }

    private val viewModel by viewModels<CharacterViewModel>()
    private val binding by viewBinding(DialogCharacterCardBinding::bind)

    private var name: String = ""
    private var pageText: String = ""
    private var currentCard: CharacterCard? = null

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        name = arguments?.getString("name").orEmpty().trim()
        pageText = arguments?.getString("page_text").orEmpty()
        if (name.isEmpty()) {
            toastOnUi(R.string.cannot_empty)
            dismiss()
            return
        }
        binding.tvTitle.text = name
        binding.tvRefresh.setOnClickListener { analyze(force = true) }
        binding.tvFullAnalyze.setOnClickListener { analyze(force = true, forceFull = true) }
        binding.tvEdit.setOnClickListener { editCard() }
        binding.tvShare.setOnClickListener { shareCard() }
        binding.tvDelete.setOnClickListener { confirmDelete() }
        binding.tvConfig.setOnClickListener {
            AiConfigDialog.onSaved = { analyze(force = true) }
            showDialogFragment(AiConfigDialog())
        }
        binding.tvGraph.setOnClickListener {
            val bookUrl = ReadBook.book?.bookUrl ?: ""
            if (bookUrl.isEmpty()) {
                toastOnUi(R.string.character_graph_empty)
            } else {
                showDialogFragment(CharacterGraphDialog(bookUrl, currentCard?.name ?: name))
            }
        }
        loadCacheThenAnalyze()
    }

    private fun loadCacheThenAnalyze() {
        val bookUrl = ReadBook.book?.bookUrl ?: ""
        if (bookUrl.isEmpty()) {
            analyze(force = false)
            return
        }
        viewModel.getCached(bookUrl, name) { cached ->
            if (cached != null) {
                render(cached, fromCache = true)
            } else if (AiClient.isConfigured) {
                analyze(force = false)
            } else {
                showNotConfigured()
            }
        }
    }

    private fun showNotConfigured() {
        binding.tvContent.setHtml("<p>${getString(R.string.ai_not_configured)}</p>")
        binding.tvContent.visible()
        binding.tvProgress.text = ""
    }

    private fun analyze(force: Boolean, forceFull: Boolean = false) {
        if (!AiClient.isConfigured) {
            showNotConfigured()
            return
        }
        val book = ReadBook.book
        val textChapter = ReadBook.curTextChapter
        val context = CharacterAnalyzer.Context(
            bookName = book?.name.orEmpty(),
            author = book?.author.orEmpty(),
            chapterIndex = ReadBook.durChapterIndex,
            chapterCount = ReadBook.chapterSize,
            chapterTitle = textChapter?.title ?: textChapter?.chapter?.title.orEmpty(),
            selectedText = name,
            pageText = pageText
        )
        val previousProgress = binding.tvProgress.text
        binding.tvProgress.text = getString(R.string.character_analyzing)
        binding.rotateLoading.visible()
        if (!force) binding.tvContent.gone()
        val progressRoot = binding.root
        var lastShown = 0
        viewModel.analyze(
            context = context,
            bookUrl = book?.bookUrl ?: "",
            forceFull = forceFull,
            onProgress = { chars ->
                if (chars - lastShown >= 40) {
                    lastShown = chars
                    progressRoot.post {
                        if (isAdded && view != null) {
                            binding.tvProgress.text =
                                getString(R.string.character_analyzing_progress, chars)
                        }
                    }
                }
            },
            onSuccess = { card, outcome ->
                if (isAdded && view != null) {
                    binding.rotateLoading.invisible()
                    binding.tvContent.visible()
                    render(card, fromCache = false, outcome = outcome)
                }
            },
            onError = { e ->
                if (isAdded && view != null) {
                    binding.rotateLoading.invisible()
                    binding.tvProgress.text = previousProgress
                    binding.tvContent.visible()
                    val hint = e.localizedMessage ?: "ERROR"
                    binding.tvContent.setHtml(
                        "<p><b>${getString(R.string.analysis_failed)}</b></p><p>${escape(hint)}</p>"
                    )
                }
            }
        )
    }

    private fun render(
        card: CharacterCard,
        fromCache: Boolean,
        outcome: CharacterViewModel.AnalyzeOutcome? = null
    ) {
        currentCard = card
        binding.tvTitle.text = card.name.ifEmpty { name }
        val state = when {
            fromCache -> getString(R.string.character_cached)
            outcome == CharacterViewModel.AnalyzeOutcome.UP_TO_DATE ->
                getString(R.string.character_uptodate)
            outcome == CharacterViewModel.AnalyzeOutcome.NO_NEW_CONTENT ->
                getString(R.string.character_no_new_content)
            else -> getString(R.string.character_updated)
        }
        val chapter = card.spoilerChapterTitle
        binding.tvProgress.text = buildString {
            append("${getString(R.string.character_status)}：")
            append("第${card.spoilerChapterIndex + 1}章")
            if (chapter.isNotEmpty()) append("「$chapter」")
            append(" · $state")
        }
        val aliases = CharacterAnalyzer.parseAliases(card)
        val relations = CharacterAnalyzer.parseRelations(card)
        val html = buildString {
            if (aliases.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_aliases)}：</b>")
                append(aliases.joinToString("、") { escape(it) })
                append("</p>")
            }
            if (card.courtesyName.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_courtesy_name)}：</b>")
                append(escape(card.courtesyName))
                append("</p>")
            }
            if (card.surname.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_surname)}：</b>")
                append(escape(card.surname))
                append("</p>")
            }
            if (card.regime.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_regime)}：</b>")
                append(escape(card.regime))
                append("</p>")
            }
            if (card.clan.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_clan)}：</b>")
                append(escape(card.clan))
                append("</p>")
            }
            if (card.identity.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_identity)}：</b>")
                append(escape(card.identity))
                append("</p>")
            }
            if (card.title.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_title)}：</b>")
                append(escape(card.title))
                append("</p>")
            }
            if (card.personality.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_personality)}：</b>")
                append(escape(card.personality))
                append("</p>")
            }
            if (card.resume.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_resume)}：</b>")
                append(escape(card.resume))
                append("</p>")
            }
            if (card.status.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_status)}：</b>")
                append(escape(card.status))
                append("</p>")
            }
            if (relations.isNotEmpty()) {
                append("<p><b>${getString(R.string.character_relations)}：</b></p><ul>")
                relations.filter { it.target.isNotBlank() }.forEach {
                    append("<li>")
                    if (it.target != card.name) {
                        append("<a href=\"character:${Uri.encode(it.target)}\">${escape(it.target)}</a>")
                    } else {
                        append(escape(it.target))
                    }
                    if (it.type.isNotBlank()) append("（${escape(it.type)}）")
                    if (it.note.isNotBlank()) append("：${escape(it.note)}")
                    append("</li>")
                }
                append("</ul>")
            }
        }
        binding.tvContent.setHtml(html.ifEmpty { "<p>${getString(R.string.character_empty_result)}</p>" })
        emphasizeLabels()
        bindRelationLinks()
    }

    /** 字段名加粗并用正文色突出，与内容区分 */
    private fun emphasizeLabels() {
        val text = SpannableStringBuilder(binding.tvContent.text ?: return)
        val labelColor = ContextCompat.getColor(requireContext(), R.color.primaryText)
        val labels = listOf(
            R.string.character_aliases,
            R.string.character_courtesy_name,
            R.string.character_surname,
            R.string.character_regime,
            R.string.character_clan,
            R.string.character_identity,
            R.string.character_title,
            R.string.character_personality,
            R.string.character_resume,
            R.string.character_status,
            R.string.character_relations
        ).map { getString(it) + "：" }
        labels.forEach { label ->
            var start = text.indexOf(label)
            while (start >= 0) {
                val end = start + label.length
                text.setSpan(
                    ForegroundColorSpan(labelColor), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                text.setSpan(
                    StyleSpan(Typeface.BOLD), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                text.setSpan(
                    RelativeSizeSpan(1.08f), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                start = text.indexOf(label, end)
            }
        }
        binding.tvContent.setText(text, TextView.BufferType.SPANNABLE)
    }

    /** 关系人名可点击，跳转到对应人物的人物卡 */
    private fun bindRelationLinks() {
        // TextView 回读的 text 是不可变 SpannedString，替换 span 需先复制为可变副本
        val text = SpannableStringBuilder(binding.tvContent.text ?: return)
        val urlSpans = text.getSpans(0, text.length, URLSpan::class.java)
            .filter { it.url.startsWith("character:") }
        if (urlSpans.isEmpty()) {
            binding.tvContent.movementMethod = null
            return
        }
        val linkColor = ContextCompat.getColor(requireContext(), R.color.accent)
        urlSpans.forEach { span ->
            val target = Uri.decode(span.url.removePrefix("character:"))
            val start = text.getSpanStart(span)
            val end = text.getSpanEnd(span)
            val flags = text.getSpanFlags(span)
            text.removeSpan(span)
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    openCharacter(target)
                }

                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = linkColor
                    ds.isUnderlineText = true
                }
            }, start, end, flags)
        }
        binding.tvContent.setText(text, TextView.BufferType.SPANNABLE)
        binding.tvContent.movementMethod = LinkMovementMethod.getInstance()
    }

    private fun openCharacter(target: String) {
        if (target.isBlank() || target == currentCard?.name) return
        showDialogFragment(CharacterCardDialog(target))
    }

    private fun editCard() {
        val card = currentCard
        if (card == null) {
            toastOnUi(R.string.character_share_empty)
            return
        }
        CharacterEditDialog.onSaved = { updated -> render(updated, fromCache = true) }
        showDialogFragment(CharacterEditDialog(card))
    }

    private fun shareCard() {
        val card = currentCard
        if (card == null) {
            toastOnUi(R.string.character_share_empty)
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText(card))
        }
        startActivity(Intent.createChooser(intent, getString(R.string.character_share_chooser)))
    }

    private fun shareText(card: CharacterCard): String = buildString {
        append(card.name)
        val aliases = CharacterAnalyzer.parseAliases(card)
        if (aliases.isNotEmpty()) append("（").append(aliases.joinToString("、")).append("）")
        append('\n')
        if (card.courtesyName.isNotEmpty()) {
            append(getString(R.string.character_courtesy_name)).append("：").append(card.courtesyName).append('\n')
        }
        if (card.surname.isNotEmpty()) {
            append(getString(R.string.character_surname)).append("：").append(card.surname).append('\n')
        }
        if (card.regime.isNotEmpty()) {
            append(getString(R.string.character_regime)).append("：").append(card.regime).append('\n')
        }
        if (card.clan.isNotEmpty()) {
            append(getString(R.string.character_clan)).append("：").append(card.clan).append('\n')
        }
        if (card.identity.isNotEmpty()) {
            append(getString(R.string.character_identity)).append("：").append(card.identity).append('\n')
        }
        if (card.title.isNotEmpty()) {
            append(getString(R.string.character_title)).append("：").append(card.title).append('\n')
        }
        if (card.personality.isNotEmpty()) {
            append(getString(R.string.character_personality)).append("：").append(card.personality).append('\n')
        }
        if (card.resume.isNotEmpty()) {
            append(getString(R.string.character_resume)).append("：").append(card.resume).append('\n')
        }
        if (card.status.isNotEmpty()) {
            append(getString(R.string.character_status)).append("：").append(card.status).append('\n')
        }
        val relations = CharacterAnalyzer.parseRelations(card).filter { it.target.isNotBlank() }
        if (relations.isNotEmpty()) {
            append(getString(R.string.character_relations)).append(":\n")
            relations.forEach {
                append("- ").append(it.target)
                if (it.type.isNotBlank()) append("（").append(it.type).append("）")
                if (it.note.isNotBlank()) append("：").append(it.note)
                append('\n')
            }
        }
        append("——第${card.spoilerChapterIndex + 1}章")
        if (card.spoilerChapterTitle.isNotEmpty()) {
            append("「").append(card.spoilerChapterTitle).append("」")
        }
    }

    private fun confirmDelete() {
        val card = currentCard
        if (card == null) {
            toastOnUi(R.string.character_share_empty)
            return
        }
        val bookUrl = card.bookUrl.ifEmpty { ReadBook.book?.bookUrl.orEmpty() }
        if (bookUrl.isEmpty()) return
        AlertDialog.Builder(requireContext())
            .setMessage(getString(R.string.character_delete_confirm, card.name.ifEmpty { name }))
            .setPositiveButton(R.string.ok) { _, _ ->
                viewModel.deleteCard(bookUrl, card.name) {
                    toastOnUi(R.string.character_deleted)
                    dismiss()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
