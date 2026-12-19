package io.legado.app.ui.character

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import com.google.gson.Gson
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.appDb
import io.legado.app.data.entities.CharacterCard
import io.legado.app.databinding.DialogCharacterEditBinding
import io.legado.app.help.ai.CharacterAnalyzer
import io.legado.app.help.ai.CharacterNameIndex
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 编辑人物卡：姓名/别名/身份/性格/当前状态可手动修正
 */
class CharacterEditDialog() : BaseDialogFragment(R.layout.dialog_character_edit, true) {

    companion object {
        private val gson = Gson()
        var onSaved: ((CharacterCard) -> Unit)? = null
    }

    constructor(card: CharacterCard) : this() {
        arguments = Bundle().apply {
            putString("card_json", gson.toJson(card))
        }
    }

    private val binding by viewBinding(DialogCharacterEditBinding::bind)
    private var card: CharacterCard? = null

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val card = arguments?.getString("card_json")?.let {
            runCatching { gson.fromJson(it, CharacterCard::class.java) }.getOrNull()
        } ?: run {
            dismiss()
            return
        }
        this.card = card
        binding.etName.setText(card.name)
        binding.etSurname.setText(card.surname)
        binding.etCourtesy.setText(card.courtesyName)
        binding.etAliases.setText(CharacterAnalyzer.parseAliases(card).joinToString("、"))
        binding.etTitle.setText(card.title)
        binding.etRegime.setText(card.regime)
        binding.etClan.setText(card.clan)
        binding.etIdentity.setText(card.identity)
        binding.etPersonality.setText(card.personality)
        binding.etResume.setText(card.resume)
        binding.etStatus.setText(card.status)
        binding.tvCancel.setOnClickListener { dismiss() }
        binding.tvSave.setOnClickListener { save(card) }
    }

    private fun save(original: CharacterCard) {
        val oldName = original.name
        val newName = binding.etName.text?.toString()?.trim().orEmpty()
            .ifEmpty { original.name }
        val aliases = binding.etAliases.text?.toString().orEmpty()
            .split('、', '，', ',').map { it.trim() }.filter { it.isNotEmpty() }
        original.name = newName
        original.surname = binding.etSurname.text?.toString()?.trim().orEmpty()
        original.courtesyName = binding.etCourtesy.text?.toString()?.trim().orEmpty()
        original.aliases = gson.toJson(aliases)
        original.title = binding.etTitle.text?.toString()?.trim().orEmpty()
        original.regime = binding.etRegime.text?.toString()?.trim().orEmpty()
        original.clan = binding.etClan.text?.toString()?.trim().orEmpty()
        original.identity = binding.etIdentity.text?.toString()?.trim().orEmpty()
        original.personality = binding.etPersonality.text?.toString()?.trim().orEmpty()
        original.resume = binding.etResume.text?.toString()?.trim().orEmpty()
        original.status = binding.etStatus.text?.toString()?.trim().orEmpty()
        original.updatedAt = System.currentTimeMillis()
        execute {
            if (original.bookUrl.isNotEmpty()) {
                if (oldName.isNotEmpty() && oldName != newName) {
                    appDb.characterCardDao.deleteByName(original.bookUrl, oldName)
                }
                appDb.characterCardDao.upsert(original)
                CharacterNameIndex.refresh(original.bookUrl)
            }
            original
        }.onSuccess { updated ->
            toastOnUi(R.string.saved)
            onSaved?.invoke(updated)
            dismiss()
        }.onError {
            toastOnUi(R.string.character_save_failed)
        }
    }

    override fun onDestroyView() {
        onSaved = null
        super.onDestroyView()
    }
}
