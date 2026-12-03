package io.legado.app.help.ai

import io.legado.app.constant.PreferKey
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.getPrefString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * OpenAI 兼容 chat completions 客户端
 */
object AiClient {

    const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    const val DEFAULT_MODEL = "gpt-4o-mini"
    const val DEFAULT_CONTEXT_CHARS = 60000
    const val MIN_CONTEXT_CHARS = 4000
    const val MAX_CONTEXT_CHARS = 200000

    val baseUrl: String
        get() = appCtx.getPrefString(PreferKey.aiApiBaseUrl)?.trimEnd('/')?.ifEmpty { null }
            ?: DEFAULT_BASE_URL

    val apiKey: String
        get() = appCtx.getPrefString(PreferKey.aiApiKey) ?: ""

    val model: String
        get() = appCtx.getPrefString(PreferKey.aiModel)?.ifEmpty { null } ?: DEFAULT_MODEL

    val contextChars: Int
        get() = appCtx.getPrefString(PreferKey.aiContextChars)?.toIntOrNull()
            ?.coerceIn(MIN_CONTEXT_CHARS, MAX_CONTEXT_CHARS) ?: DEFAULT_CONTEXT_CHARS

    val isConfigured: Boolean
        get() = apiKey.isNotEmpty() && baseUrl.isNotEmpty()

    private val client by lazy {
        okHttpClient.newBuilder()
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * 调用 chat completions，返回 assistant 内容
     */
    fun chat(system: String, user: String): String =
        chat(system, user, baseUrl, apiKey, model)

    fun chat(system: String, user: String, baseUrl: String, apiKey: String, model: String): String {
        val thinkingModel = baseUrl.contains("volces.com")
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("temperature", 0.3)
            if (thinkingModel) {
                // 火山方舟的 DeepSeek 混合推理模型默认开启思考，人物梳理任务收益低但耗时是数倍
                put("thinking", JSONObject().put("type", "disabled"))
            }
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", system)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", user)
                })
            })
        }
        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $apiKey")
            .build()
        val body = try {
            execute(request, client)
        } catch (e: IOException) {
            // 部分 VPN 会向系统声明不可用的 HTTP 代理，连接失败时回退直连重试
            execute(request, client.newBuilder().proxy(Proxy.NO_PROXY).build())
        }
        val content = JSONObject(body)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content")
        if (content.isBlank()) throw IllegalStateException("AI 返回内容为空")
        return content
    }

    private fun execute(request: Request, client: OkHttpClient): String {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "HTTP ${response.code}: ${body.take(300)}"
                )
            }
            return body
        }
    }
}
