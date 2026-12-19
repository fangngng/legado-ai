package io.legado.app.help.ai

import io.legado.app.constant.PreferKey
import io.legado.app.help.http.okHttpClient
import io.legado.app.utils.getPrefString
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        val request = buildRequest(system, user, baseUrl, apiKey, model, stream = false)
        val body = try {
            execute(request, client)
        } catch (e: IOException) {
            // 部分 VPN 会向系统声明不可用的 HTTP 代理，连接失败时回退直连重试
            execute(request, client.newBuilder().proxy(Proxy.NO_PROXY).build())
        }
        return parseChatContent(body)
    }

    /**
     * 流式调用 chat completions：边接收边回调已累计字数，返回完整 assistant 内容。
     * 取消协程会中止底层 HTTP 请求；服务端不支持流式（返回整包 JSON）时自动回退为非流式解析
     */
    suspend fun chatStream(system: String, user: String, onProgress: ((Int) -> Unit)? = null): String {
        val request = buildRequest(system, user, baseUrl, apiKey, model, stream = true)
        return try {
            awaitStream(request, client, onProgress)
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            awaitStream(request, client.newBuilder().proxy(Proxy.NO_PROXY).build(), onProgress)
        }
    }

    private suspend fun awaitStream(
        request: Request,
        client: OkHttpClient,
        onProgress: ((Int) -> Unit)?
    ): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation {
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!cont.isActive) {
                    runCatching { response.close() }
                    return
                }
                try {
                    val content = readStreamResponse(response, onProgress)
                    if (cont.isActive) cont.resume(content)
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    private fun buildRequest(
        system: String,
        user: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        stream: Boolean
    ): Request {
        val thinkingModel = baseUrl.contains("volces.com")
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("temperature", 0.3)
            if (stream) put("stream", true)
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
        return Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    private fun parseChatContent(body: String): String {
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

    private fun readStreamResponse(
        response: Response,
        onProgress: ((Int) -> Unit)?
    ): String = response.use { resp ->
        if (!resp.isSuccessful) {
            val body = resp.body?.string().orEmpty()
            throw IllegalStateException("HTTP ${resp.code}: ${body.take(300)}")
        }
        val body = resp.body ?: throw IllegalStateException("AI 返回内容为空")
        val contentType = body.contentType()?.toString().orEmpty()
        if (!contentType.contains("text/event-stream")) {
            return@use parseChatContent(body.string())
        }
        val content = StringBuilder()
        val source = body.source()
        var lastReport = 0
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val payload = line.substring(5).trim()
            if (payload.isEmpty() || payload == "[DONE]") continue
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            val choices = obj.optJSONArray("choices") ?: continue
            if (choices.length() == 0) continue
            val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
            val piece = delta.optString("content")
            if (piece.isNotEmpty()) {
                content.append(piece)
                if (onProgress != null && content.length - lastReport >= 16) {
                    lastReport = content.length
                    onProgress(content.length)
                }
            }
        }
        if (onProgress != null) onProgress(content.length)
        if (content.isBlank()) throw IllegalStateException("AI 返回内容为空")
        content.toString()
    }
}
