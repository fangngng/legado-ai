package io.legado.app.ui.character

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogCharacterGraphBinding
import io.legado.app.help.ai.AiClient
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.lib.theme.ThemeStore
import io.legado.app.model.ReadBook
import io.legado.app.utils.invisible
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.visible
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 人物关系图谱：从本书已有人物卡生成
 */
class CharacterGraphDialog() : BaseDialogFragment(R.layout.dialog_character_graph) {

    constructor(bookUrl: String, focusName: String = "") : this() {
        arguments = Bundle().apply {
            putString("book_url", bookUrl)
            putString("focus_name", focusName)
        }
    }

    private val viewModel by viewModels<CharacterViewModel>()
    private val binding by viewBinding(DialogCharacterGraphBinding::bind)
    private var scanning = false
    private var focusName = ""
    private val relationCategories = arrayOf(
        CharacterGraphView.RelationCategory.ALL,
        CharacterGraphView.RelationCategory.FACTION,
        CharacterGraphView.RelationCategory.FAMILY,
        CharacterGraphView.RelationCategory.ENEMY,
        CharacterGraphView.RelationCategory.MASTER,
        CharacterGraphView.RelationCategory.FRIEND
    )

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bookUrl = arguments?.getString("book_url").orEmpty()
        focusName = arguments?.getString("focus_name").orEmpty()
        binding.tvSubtitle.text = getString(R.string.character_graph) + " · " +
                (ReadBook.book?.name ?: "") + "\n" + getString(R.string.character_graph_hint)
        binding.tvClose.setOnClickListener { dismiss() }
        binding.tvScan.setOnClickListener { startScan(bookUrl, manual = true) }
        setupCategorySpinner()
        if (bookUrl.isEmpty()) {
            showEmpty()
            return
        }
        loadGraph(bookUrl)
        maybeAutoScan(bookUrl)
    }

    private fun setupCategorySpinner() {
        val labels = arrayOf(
            getString(R.string.character_graph_category_all),
            getString(R.string.character_graph_category_faction),
            getString(R.string.character_graph_category_family),
            getString(R.string.character_graph_category_enemy),
            getString(R.string.character_graph_category_master),
            getString(R.string.character_graph_category_friend)
        )
        val context = requireContext()
        val textColor = ThemeStore.textColorPrimary(context)
        val adapter = object : ArrayAdapter<String>(
            context,
            android.R.layout.simple_spinner_item,
            labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return (super.getView(position, convertView, parent) as TextView).apply {
                    setTextColor(textColor)
                    textSize = 14f
                }
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                return (super.getDropDownView(position, convertView, parent) as TextView).apply {
                    setTextColor(textColor)
                    textSize = 14f
                }
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerMode.adapter = adapter
        binding.spinnerMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                binding.graphView.setRelationCategory(relationCategories[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun maybeAutoScan(bookUrl: String) {
        if (!AiClient.isConfigured) return
        viewModel.getBookCards(bookUrl) { cards ->
            if (cards.isEmpty()) startScan(bookUrl, manual = false)
        }
    }

    private fun startScan(bookUrl: String, manual: Boolean) {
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
                            binding.tvScan.text =
                                getString(R.string.character_scanning_progress, chars)
                        }
                    }
                }
            },
            onSuccess = { count ->
                if (isAdded && view != null) {
                    resetScanButton()
                    if (count > 0) {
                        if (manual) toastOnUi(getString(R.string.character_scan_done, count))
                        loadGraph(bookUrl)
                    } else if (manual) {
                        toastOnUi(getString(R.string.character_scan_empty))
                    }
                }
            },
            onError = { e ->
                if (isAdded && view != null) {
                    resetScanButton()
                    if (manual) {
                        toastOnUi(
                            getString(
                                R.string.character_scan_failed,
                                e.localizedMessage ?: "ERROR"
                            )
                        )
                    }
                }
            }
        )
    }

    private fun resetScanButton() {
        scanning = false
        binding.tvScan.isEnabled = true
        binding.tvScan.text = getString(R.string.character_scan)
    }

    private fun loadGraph(bookUrl: String) {
        viewModel.getBookCards(bookUrl) { cards ->
            if (cards.isEmpty()) {
                showEmpty()
                return@getBookCards
            }
            binding.tvEmpty.invisible()
            val nodes = cards.map { CharacterGraphView.NodeInput(it.name, it.clan, it.regime) }
            val edges = cards.flatMap { card ->
                CharacterAnalyzer.parseRelations(card).mapNotNull { relation ->
                    if (relation.target.isNotBlank()) {
                        CharacterGraphView.Edge(card.name, relation.target, relation.type)
                    } else null
                }
            }
            binding.graphView.visible()
            binding.graphView.setData(nodes, edges)
            if (focusName.isNotEmpty()) {
                binding.graphView.post { binding.graphView.focusNode(focusName) }
            }
            binding.graphView.onNodeClick = { name ->
                val cardDialog = CharacterCardDialog(name)
                cardDialog.setOnDismissListener { loadGraph(bookUrl) }
                showDialogFragment(cardDialog)
            }
        }
    }

    private fun showEmpty() {
        binding.graphView.invisible()
        binding.tvEmpty.visible()
    }
}
