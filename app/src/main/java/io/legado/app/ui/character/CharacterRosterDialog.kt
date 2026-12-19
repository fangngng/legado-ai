package io.legado.app.ui.character

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.entities.CharacterCard
import io.legado.app.databinding.DialogCharacterRosterBinding
import io.legado.app.databinding.ItemCharacterRosterBinding
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.model.ReadBook
import io.legado.app.utils.invisible
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.visible
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 人物志：本书全部人物卡列表，可进入人物卡或关系图谱
 */
class CharacterRosterDialog() : BaseDialogFragment(R.layout.dialog_character_roster) {

    constructor(bookUrl: String) : this() {
        arguments = Bundle().apply {
            putString("book_url", bookUrl)
        }
    }

    private val viewModel by viewModels<CharacterViewModel>()
    private val binding by viewBinding(DialogCharacterRosterBinding::bind)
    private val adapter = RosterAdapter()
    private var bookUrl = ""
    private var scanning = false
    private var allCards: List<CharacterCard> = emptyList()

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        bookUrl = arguments?.getString("book_url").orEmpty()
        binding.tvTitle.text = getString(R.string.character_roster)
        binding.tvSubtitle.text = ReadBook.book?.name.orEmpty()
        binding.rvCharacters.layoutManager = LinearLayoutManager(requireContext())
        binding.rvCharacters.adapter = adapter
        adapter.onClick = { card ->
            val dialog = CharacterCardDialog(card.name)
            dialog.setOnDismissListener { loadCards() }
            showDialogFragment(dialog)
        }
        binding.tvClose.setOnClickListener { dismiss() }
        binding.tvConfig.setOnClickListener {
            showDialogFragment(AiConfigDialog())
        }
        binding.tvScan.setOnClickListener { startScan() }
        binding.tvMap.setOnClickListener {
            showDialogFragment(CharacterMapDialog(bookUrl))
        }
        binding.tvGraph.setOnClickListener {
            val dialog = CharacterGraphDialog(bookUrl)
            dialog.setOnDismissListener { loadCards() }
            showDialogFragment(dialog)
        }
        binding.etSearch.doOnTextChanged { _, _, _, _ -> applyFilter() }
        loadCards()
    }

    private fun loadCards() {
        if (bookUrl.isEmpty()) {
            showEmpty(true)
            return
        }
        viewModel.getBookCards(bookUrl) { cards ->
            if (!isAdded) return@getBookCards
            allCards = cards.sortedWith(
                compareByDescending<CharacterCard> {
                    CharacterAnalyzer.parseRelations(it).size
                }.thenBy { it.name }
            )
            val showSearch = allCards.size > 20
            binding.etSearch.visible(showSearch)
            if (!showSearch) binding.etSearch.setText("")
            applyFilter()
        }
    }

    private fun applyFilter() {
        val query = binding.etSearch.text?.toString()?.trim().orEmpty()
        val filtered = if (query.isEmpty()) allCards else allCards.filter { matches(it, query) }
        adapter.submit(filtered)
        when {
            allCards.isEmpty() -> {
                binding.tvEmpty.setText(R.string.character_graph_empty)
                showEmpty(true)
            }
            filtered.isEmpty() -> {
                binding.tvEmpty.setText(R.string.character_search_empty)
                showEmpty(true)
            }
            else -> showEmpty(false)
        }
    }

    private fun matches(card: CharacterCard, query: String): Boolean {
        val terms = query.split(' ', '\u3000').filter { it.isNotBlank() }
        if (terms.isEmpty()) return true
        val names = buildList {
            add(card.name)
            add(card.courtesyName)
            addAll(CharacterAnalyzer.parseAliases(card))
        }.filter { it.isNotBlank() }
        return terms.all { term -> names.any { it.contains(term, ignoreCase = true) } }
    }

    private fun showEmpty(empty: Boolean) {
        binding.tvEmpty.visible(empty)
        binding.rvCharacters.visible(!empty)
    }

    private fun startScan() {
        if (scanning || bookUrl.isEmpty()) return
        scanning = true
        binding.tvScan.isEnabled = false
        binding.tvScan.text = getString(R.string.character_scanning)
        val progressRoot = binding.root
        var lastShown = 0
        viewModel.scanBook(
            bookUrl,
            ReadBook.durChapterIndex,
            ReadBook.chapterSize,
            ReadBook.curTextChapter?.chapter?.title.orEmpty(),
            onProgress = { chars ->
                if (chars - lastShown >= 40) {
                    lastShown = chars
                    progressRoot.post {
                        if (isAdded && view != null && scanning) {
                            binding.tvSubtitle.text =
                                getString(R.string.character_scanning_progress, chars)
                        }
                    }
                }
            },
            onSuccess = { count ->
                if (isAdded && view != null) {
                    resetScanButton()
                    if (count > 0) {
                        toastOnUi(getString(R.string.character_scan_done, count))
                    } else {
                        toastOnUi(getString(R.string.character_scan_empty))
                    }
                    loadCards()
                }
            },
            onError = { e ->
                if (isAdded && view != null) {
                    resetScanButton()
                    toastOnUi(getString(R.string.character_scan_failed, e.localizedMessage ?: "ERROR"))
                }
            }
        )
    }

    private fun resetScanButton() {
        scanning = false
        binding.tvScan.isEnabled = true
        binding.tvScan.text = getString(R.string.character_scan)
        binding.tvSubtitle.text = ReadBook.book?.name.orEmpty()
    }

    private fun detailOf(card: CharacterCard): String {
        val parts = ArrayList<String>()
        if (card.title.isNotBlank()) {
            parts.add(card.title)
        } else if (card.identity.isNotBlank()) {
            parts.add(card.identity)
        }
        if (card.regime.isNotBlank()) parts.add(card.regime)
        if (card.clan.isNotBlank()) parts.add(card.clan)
        val aliases = CharacterAnalyzer.parseAliases(card).filter { it.isNotBlank() }
        if (aliases.isNotEmpty()) parts.add(aliases.take(2).joinToString("、"))
        val relationCount = CharacterAnalyzer.parseRelations(card)
            .count { it.target.isNotBlank() }
        if (relationCount > 0) {
            parts.add("${getString(R.string.character_relations)} $relationCount")
        }
        parts.add("第${card.spoilerChapterIndex + 1}章")
        return parts.joinToString(" · ")
    }

    private inner class RosterAdapter : RecyclerView.Adapter<RosterAdapter.Holder>() {

        private val items = ArrayList<CharacterCard>()
        var onClick: ((CharacterCard) -> Unit)? = null

        fun submit(list: List<CharacterCard>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val itemBinding = ItemCharacterRosterBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return Holder(itemBinding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val card = items[position]
            holder.binding.tvName.text = card.name
            holder.binding.tvDetail.text = detailOf(card)
            holder.binding.root.setOnClickListener { onClick?.invoke(card) }
        }

        inner class Holder(val binding: ItemCharacterRosterBinding) :
            RecyclerView.ViewHolder(binding.root)
    }
}
