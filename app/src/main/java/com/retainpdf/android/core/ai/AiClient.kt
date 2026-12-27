package com.retainpdf.android.core.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 一轮对话里的一条消息(发给模型的)。 */
data class AiTurn(val role: String, val content: String)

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

    /** system 提示 + 历史消息 + 这次的问题 → 请求体。 */
    private fun body(system: String, turns: List<AiTurn>): JSONObject {
        val wire = AiProviders.wireProtocol(baseUrl, protocol)
        val json = JSONObject().put("model", model).put("stream", true)
        when (wire) {
            AiProviders.PROTOCOL_ANTHROPIC -> {
                json.put("max_tokens", 8192)
                if (system.isNotBlank()) json.put("system", system)
                json.put("messages", JSONArray().apply {
                    turns.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) }
                })
            }
            AiProviders.PROTOCOL_RESPONSES -> {
                if (system.isNotBlank()) json.put("instructions", system)
                json.put("input", JSONArray().apply {
                    turns.forEach { turn ->
                        put(
                            JSONObject().put("role", turn.role).put(
                                "content", JSONArray().put(
                                    JSONObject()
                                        .put("type", if (turn.role == "assistant") "output_text" else "input_text")
                                        .put("text", turn.content),
                                ),
                            ),
                        )
                    }
                })
            }
            else -> {
                json.put("messages", JSONArray().apply {
                    if (system.isNotBlank()) put(JSONObject().put("role", "system").put("content", system))
                    turns.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) }
                })
            }
        }
        return json
    }

    /** 问一轮。onDelta 收到增量正文(可空实现);返回完整回答。 */
    fun ask(system: String, turns: List<AiTurn>, onDelta: (String) -> Unit = {}): AiAnswer {
        val request = authorize(
            Request.Builder().url(endpoint())
                .post(body(system, turns).toString().toRequestBody("application/json".toMediaType())),
        ).header("Accept", "text/event-stream").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val detail = runCatching {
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
            if (contentType.contains("text/event-stream")) {
                val wire = AiProviders.wireProtocol(baseUrl, protocol)
                body.source().use { source ->
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        val value = runCatching { JSONObject(data) }.getOrNull() ?: continue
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
                                    ?.optJSONObject("delta")?.optString("content") ?: ""
                        }
                        if (delta.isNotEmpty()) {
                            full.append(delta)
                            onDelta(delta)
                        }
                        val error = value.optJSONObject("error")
                        if (error != null) throw IOException(error.optString("message", "接口报错"))
                    }
                }
            } else {
                // 有的接口不理 stream,直接回整段 JSON。
                val value = JSONObject(body.string())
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
            return AiAnswer(full.toString(), usage)
        }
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
