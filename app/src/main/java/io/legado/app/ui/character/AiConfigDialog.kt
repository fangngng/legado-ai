package io.legado.app.ui.character

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.DialogAiConfigBinding
import io.legado.app.help.ai.AiClient
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.setLayout
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * AI 助手配置（OpenAI 兼容）
 */
class AiConfigDialog : BaseDialogFragment(R.layout.dialog_ai_config, true) {

    companion object {
        var onSaved: (() -> Unit)? = null
    }

    private val binding by viewBinding(DialogAiConfigBinding::bind)

    override fun onStart() {
        super.onStart()
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()
        binding.etBaseUrl.setText(
            context.getPrefString(PreferKey.aiApiBaseUrl) ?: AiClient.DEFAULT_BASE_URL
        )
        binding.etApiKey.setText(context.getPrefString(PreferKey.aiApiKey) ?: "")
        binding.etModel.setText(context.getPrefString(PreferKey.aiModel) ?: AiClient.DEFAULT_MODEL)
        binding.etContext.setText(AiClient.contextChars.toString())
        binding.tvCancel.setOnClickListener { dismiss() }
        binding.tvTest.setOnClickListener { testConnection() }
        binding.tvSave.setOnClickListener {
            val baseUrl = binding.etBaseUrl.text?.toString()?.trim().orEmpty()
                .trimEnd('/')
            val apiKey = binding.etApiKey.text?.toString()?.trim().orEmpty()
            val model = binding.etModel.text?.toString()?.trim().orEmpty()
            val contextChars = binding.etContext.text?.toString()?.trim()?.toIntOrNull()
                ?.coerceIn(AiClient.MIN_CONTEXT_CHARS, AiClient.MAX_CONTEXT_CHARS)
                ?: AiClient.DEFAULT_CONTEXT_CHARS
            context.putPrefString(
                PreferKey.aiApiBaseUrl,
                baseUrl.ifEmpty { AiClient.DEFAULT_BASE_URL })
            context.putPrefString(PreferKey.aiApiKey, apiKey)
            context.putPrefString(PreferKey.aiModel, model.ifEmpty { AiClient.DEFAULT_MODEL })
            context.putPrefString(PreferKey.aiContextChars, contextChars.toString())
            toastOnUi(R.string.saved)
            dismiss()
            onSaved?.invoke()
        }
    }

    private fun testConnection() {
        val baseUrl = binding.etBaseUrl.text?.toString()?.trim().orEmpty()
            .trimEnd('/').ifEmpty { AiClient.DEFAULT_BASE_URL }
        val apiKey = binding.etApiKey.text?.toString()?.trim().orEmpty()
        val model = binding.etModel.text?.toString()?.trim().orEmpty()
            .ifEmpty { AiClient.DEFAULT_MODEL }
        if (apiKey.isEmpty()) {
            toastOnUi(R.string.ai_test_need_key)
            return
        }
        binding.tvTest.isEnabled = false
        binding.tvTest.text = getString(R.string.ai_testing)
        execute {
            AiClient.chat("You are a connection tester. Reply with a short greeting.", "ping", baseUrl, apiKey, model)
        }.onSuccess { reply ->
            binding.tvTest.isEnabled = true
            binding.tvTest.text = getString(R.string.ai_test)
            toastOnUi("${getString(R.string.ai_test_ok)} · ${reply.trim().take(20)}")
        }.onError { e ->
            binding.tvTest.isEnabled = true
            binding.tvTest.text = getString(R.string.ai_test)
            toastOnUi(getString(R.string.ai_test_failed, e.localizedMessage ?: "ERROR"))
        }
    }

    override fun onDestroyView() {
        onSaved = null
        super.onDestroyView()
    }
}
