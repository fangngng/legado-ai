package io.legado.app.ui.character

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.viewModels
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogCharacterGraphBinding
import io.legado.app.help.ai.AiClient
import io.legado.app.help.ai.CharacterAnalyzer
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
        if (bookUrl.isEmpty()) {
            showEmpty()
            return
        }
        loadGraph(bookUrl)
        maybeAutoScan(bookUrl)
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
        viewModel.scanBook(
            bookUrl,
            ReadBook.durChapterIndex,
            ReadBook.chapterSize,
            ReadBook.curTextChapter?.chapter?.title.orEmpty(),
            onSuccess = { count ->
                if (isAdded) {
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
                if (isAdded) {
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
            val names = cards.map { it.name }
            val edges = cards.flatMap { card ->
                CharacterAnalyzer.parseRelations(card).mapNotNull { relation ->
                    if (relation.target.isNotBlank()) {
                        CharacterGraphView.Edge(card.name, relation.target, relation.type)
                    } else null
                }
            }
            binding.graphView.visible()
            binding.graphView.setData(names, edges)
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
