package com.retainpdf.android.core.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** 一轮对话里的一条消息(发给模型的)。 */
data class AiTurn(val role: String, val content: String, val imagePng: ByteArray? = null)

/** 模型回答:正文 + 用量(可空)。 */
data class AiAnswer(val text: String, val usageJson: String?)

/**
 * 直连模型接口问答,协议与电脑版 model_executor 一致:
 * - OpenAI chat:/chat/completions,messages + stream
 * - OpenAI Responses:/responses,input + instructions + stream
 * - Anthropic:/messages,system + messages + max_tokens
 * 流式回答边收边回调 onDelta;失败抛 IOException(带可读原因)。
 */
class AiClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val protocol: String,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    private fun endpoint(): String {
        val base = baseUrl.trim().trimEnd('/')
        return when (AiProviders.wireProtocol(base, protocol)) {
            AiProviders.PROTOCOL_ANTHROPIC ->
                if (base.endsWith("/messages")) base else "$base/messages"
            AiProviders.PROTOCOL_RESPONSES ->
                if (base.endsWith("/responses")) base else "$base/responses"
            else ->
                if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }
    }

    private fun authorize(builder: Request.Builder): Request.Builder =
        if (AiProviders.wireProtocol(baseUrl, protocol) == AiProviders.PROTOCOL_ANTHROPIC) {
            builder.header("x-api-key", apiKey).header("anthropic-version", "2023-06-01")
        } else {
            builder.header("Authorization", "Bearer $apiKey")
        }

    private fun AiTurn.message(wire: String): JSONObject {
        val message = JSONObject().put("role", role)
        val responses = wire == AiProviders.PROTOCOL_RESPONSES
        if (!responses && imagePng == null) return message.put("content", content)
        val type = when {
            !responses -> "text"
            role == "assistant" -> "output_text"
            else -> "input_text"
        }
        val parts = JSONArray().put(JSONObject().put("type", type).put("text", content))
        if (imagePng != null) {
            require(role == "user" && imagePng.isNotEmpty())
            val encoded = Base64.getEncoder().encodeToString(imagePng)
            val image = when (wire) {
                AiProviders.PROTOCOL_ANTHROPIC -> JSONObject().put("type", "image").put(
                    "source", JSONObject().put("type", "base64").put("media_type", "image/png").put("data", encoded),
                )
                AiProviders.PROTOCOL_RESPONSES -> JSONObject().put("type", "input_image")
                    .put("image_url", "data:image/png;base64,$encoded")
                else -> JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/png;base64,$encoded"))
            }
            parts.put(image)
        }
        return message.put("content", parts)
    }

    /** system 提示 + 历史消息 + 这次的问题 → 请求体。 */
    private fun body(system: String, turns: List<AiTurn>): JSONObject {
        val wire = AiProviders.wireProtocol(baseUrl, protocol)
        val json = JSONObject().put("model", model).put("stream", true)
        val messages = JSONArray()
        when (wire) {
            AiProviders.PROTOCOL_ANTHROPIC -> {
                json.put("max_tokens", 8192)
                if (system.isNotBlank()) json.put("system", system)
            }
            AiProviders.PROTOCOL_RESPONSES -> {
                if (system.isNotBlank()) json.put("instructions", system)
            }
            else -> if (system.isNotBlank()) messages.put(AiTurn("system", system).message(wire))
        }
        turns.forEach { messages.put(it.message(wire)) }
        return json.put(if (wire == AiProviders.PROTOCOL_RESPONSES) "input" else "messages", messages)
    }

    private fun newCall(system: String, turns: List<AiTurn>): Call {
        val request = authorize(
            Request.Builder().url(endpoint())
                .post(body(system, turns).toString().toRequestBody("application/json".toMediaType())),
        ).header("Accept", "text/event-stream").build()
        return client.newCall(request)
    }

    fun ask(system: String, turns: List<AiTurn>, onDelta: (String) -> Unit = {}): AiAnswer =
        read(newCall(system, turns).execute(), turns.any { it.imagePng != null }, onDelta)

    /** 取消必须同时断开正在等待响应头或下一段正文的连接。 */
    suspend fun askCancellable(system: String, turns: List<AiTurn>, onDelta: (String) -> Unit): AiAnswer =
        suspendCancellableCoroutine { continuation ->
            val call = newCall(system, turns)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        read(response, turns.any { it.imagePng != null }) { delta ->
                            if (!continuation.isActive) throw CancellationException()
                            onDelta(delta)
                        }
                    })
                }
            })
        }

    private fun checkStatus(value: JSONObject, hasImage: Boolean) {
        val nested = value.optJSONObject("response")
        val type = value.optString("type")
        val status = (nested ?: value).optString("status")
        val error = value.optJSONObject("error") ?: nested?.optJSONObject("error")
        val finish = value.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason")
        val stop = (value.optJSONObject("delta") ?: value).optString("stop_reason")
        if (error != null || type == "error" || type == "response.failed" || status == "failed") {
            if (hasImage) throw IOException("图片提问失败，请确认模型支持图片或改用文字提问")
            throw IOException(error?.optString("message")?.takeIf { it.isNotBlank() } ?: "回答失败，请重试")
        }
        if (type == "response.incomplete" || type == "response.cancelled" ||
            status == "incomplete" || status == "cancelled" || finish == "length" ||
            finish == "content_filter" || stop == "max_tokens") {
            throw IOException("回答未完成，请缩短问题或重试")
        }
    }

    private fun read(result: Response, hasImage: Boolean, onDelta: (String) -> Unit): AiAnswer =
        result.use { response ->
            if (!response.isSuccessful) {
                // 网关可能在错误详情中回显整段图片。错误消息会进对话库，图片请求只显示本地提示。
                val detail = if (hasImage) {
                    if (response.code in listOf(400, 413, 415, 422)) "请确认模型支持图片，或缩小选区、改用文字提问" else null
                } else runCatching {
                    val value = JSONObject(response.body?.string() ?: "")
                    value.optJSONObject("error")?.optString("message")
                        ?: value.optString("message").ifBlank { null }
                }.getOrNull()
                val reason = when (response.code) {
                    401, 403 -> "API Key 无效或没有权限"
                    404 -> "接口地址或模型名不对"
                    429 -> "请求太频繁或额度不足"
                    else -> "接口返回 ${response.code}"
                }
                throw IOException(if (detail.isNullOrBlank()) reason else "$reason: $detail")
            }
            val body = response.body ?: throw IOException("接口没有返回内容")
            val contentType = body.contentType()?.toString() ?: ""
            val full = StringBuilder()
            var usage: String? = null
            if (contentType.contains("text/event-stream", ignoreCase = true)) {
                val wire = AiProviders.wireProtocol(baseUrl, protocol)
                var completed = false
                body.source().use { source ->
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") {
                            completed = true
                            break
                        }
                        val value = runCatching { JSONObject(data) }.getOrNull() ?: continue
                        checkStatus(value, hasImage)
                        completed = completed || when (wire) {
                            AiProviders.PROTOCOL_RESPONSES -> value.optString("type") == "response.completed"
                            AiProviders.PROTOCOL_ANTHROPIC -> value.optString("type") == "message_stop"
                            else -> value.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason") == "stop"
                        }
                        usage = extractUsage(value) ?: usage
                        val delta = when (wire) {
                            AiProviders.PROTOCOL_ANTHROPIC ->
                                if (value.optString("type") == "content_block_delta") {
                                    value.optJSONObject("delta")?.takeIf { it.optString("type") == "text_delta" }
                                        ?.optString("text") ?: ""
                                } else ""
                            AiProviders.PROTOCOL_RESPONSES ->
                                if (value.optString("type") == "response.output_text.delta") value.optString("delta") else ""
                            else ->
                                value.optJSONArray("choices")?.optJSONObject(0)
                                    ?.optJSONObject("delta")?.takeUnless { it.isNull("content") }?.optString("content") ?: ""
                        }
                        if (delta.isNotEmpty()) {
                            full.append(delta)
                            onDelta(delta)
                        }
                    }
                }
                if (!completed) throw IOException("回答连接中断，请重试")
            } else {
                // 有的接口不理 stream,直接回整段 JSON。
                val value = try {
                    JSONObject(body.string())
                } catch (_: JSONException) {
                    throw IOException("无法解析接口返回的内容")
                }
                checkStatus(value, hasImage)
                usage = extractUsage(value)
                full.append(
                    when (AiProviders.wireProtocol(baseUrl, protocol)) {
                        AiProviders.PROTOCOL_ANTHROPIC ->
                            value.optJSONArray("content")?.let { arr ->
                                (0 until arr.length()).joinToString("") { arr.optJSONObject(it)?.optString("text") ?: "" }
                            } ?: ""
                        AiProviders.PROTOCOL_RESPONSES ->
                            value.optJSONArray("output")?.let { arr ->
                                buildString {
                                    for (index in 0 until arr.length()) {
                                        val item = arr.optJSONObject(index) ?: continue
                                        val content = item.optJSONArray("content") ?: continue
                                        for (inner in 0 until content.length()) {
                                            append(content.optJSONObject(inner)?.optString("text") ?: "")
                                        }
                                    }
                                }
                            } ?: value.optString("output_text")
                        else ->
                            value.optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("message")?.optString("content") ?: ""
                    },
                )
                if (full.isNotEmpty()) onDelta(full.toString())
            }
            if (full.isEmpty()) throw IOException("模型没有返回内容(检查模型名是否正确)")
            AiAnswer(full.toString(), usage)
        }

    private fun extractUsage(value: JSONObject): String? {
        val usage = value.optJSONObject("usage")
            ?: value.optJSONObject("response")?.optJSONObject("usage")
            ?: return null
        return usage.toString()
    }

    /** 检测接口:发一条最短问题,能答就通。 */
    fun probe(): Long {
        val started = System.nanoTime()
        ask("", listOf(AiTurn("user", "回复\"OK\"两个字母即可")))
        return (System.nanoTime() - started) / 1_000_000
    }
}
