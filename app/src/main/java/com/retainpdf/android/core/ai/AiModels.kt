package com.retainpdf.android.core.ai

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 服务商列出的一个模型:kind = chat(能对话)/ other(向量、语音、画图之类)。 */
data class AiModel(val id: String, val displayName: String?, val kind: String)

/** 拉取结果:成功带排序去重后的列表;失败带与电脑版同一套人话原因。 */
data class AiModelList(
    val ok: Boolean,
    val summary: String,
    val models: List<AiModel> = emptyList(),
    val chatCount: Int = 0,
)

/**
 * 「从服务商拉取模型」,与电脑版 provider_probe/models.rs 同一套规矩:
 * - OpenAI 格式:GET {base}/models,Bearer;认 {"data":[…]}、裸数组、{"models":[…]},
 *   Gemini 的 "models/…" 前缀去掉。
 * - Anthropic:GET {…/v1}/models,x-api-key + anthropic-version,按 has_more/last_id 翻页。
 * 按 id 排序去重;名字看得出是向量、语音、画图、审核之类的标 other,其余 chat。
 */
object AiModels {
    private const val MAX_MODELS = 2000
    private const val MAX_PAGES = 10

    private val NON_CHAT_MARKERS = listOf(
        "embed", "tts", "whisper", "dall-e", "dalle", "moderation", "rerank", "transcri", "speech", "audio",
        "image", "realtime", "sora", "ocr", "-asr", "voice", "bge-", "text-search", "similarity", "video",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun modelKind(id: String): String {
        val lowered = id.lowercase()
        return if (NON_CHAT_MARKERS.any { lowered.contains(it) }) "other" else "chat"
    }

    /** Anthropic 的地址规范到 …/v1(和电脑版 anthropic_v1_root 一致)。 */
    fun anthropicV1Root(baseUrl: String): String {
        var base = baseUrl.trim().trimEnd('/')
        if (base.endsWith("/messages")) base = base.removeSuffix("/messages")
        return if (base.endsWith("/v1")) base else "$base/v1"
    }

    /** 认得出的列表形状:{"data":[…]}、裸数组、{"models":[…]};认不出返回 null。 */
    fun parseModelList(body: String): List<AiModel>? {
        val trimmed = body.trim()
        val items: JSONArray = runCatching {
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val value = JSONObject(trimmed)
                value.optJSONArray("data") ?: value.optJSONArray("models") ?: return null
            }
        }.getOrNull() ?: return null
        val models = mutableListOf<AiModel>()
        for (index in 0 until items.length()) {
            val item = items.opt(index)
            val rawId = when (item) {
                is String -> item.trim()
                is JSONObject -> run {
                    val obj = item as JSONObject
                    obj.optString("id").trim().ifBlank { obj.optString("name").trim() }
                }
                else -> ""
            }.removePrefix("models/")
            if (rawId.isEmpty()) continue
            val obj = item as? JSONObject
            val displayName = if (obj != null) {
                runCatching { obj.getString("display_name").trim() }.getOrNull()
                    ?: runCatching { obj.getString("displayName").trim() }.getOrNull()
            } else null
            models.add(AiModel(rawId, displayName, modelKind(rawId)))
        }
        return models
    }

    private fun providerMessage(body: String, apiKey: String): String? {
        val message = runCatching {
            val value = JSONObject(body)
            val error = value.opt("error")
            (error as? JSONObject)?.optString("message", "")?.ifBlank { null }
                ?: (error as? String)?.ifBlank { null }
                ?: value.optString("message", "").ifBlank { null }
        }.getOrNull() ?: body.trim().ifBlank { null }
        // 代理或网关失败时常把整页 HTML 塞进响应。压成一行再展示，避免错误
        // 对话框被换行撑满，同时仍保留服务商返回的关键信息。
        val redacted = message?.replace(apiKey, "[已隐藏]")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
        return redacted?.take(160)
    }

    private fun failed(summary: String, detail: String? = null): AiModelList =
        AiModelList(false, if (detail.isNullOrBlank()) summary else "$summary($detail)")

    private fun fetchPage(request: Request, apiKey: String): Any {
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            return failed("连不上接口,请检查接口地址和网络", e.message)
        }
        response.use {
            val body = runCatching { it.body?.string() ?: "" }.getOrElse {
                return failed("读服务商的返回时连接断了,请稍后重试")
            }
            val code = it.code
            if (code in 300..399) {
                return failed("接口地址被重定向了;请填重定向以后的地址(为了不把 Key 带到别处,不跟随重定向)")
            }
            if (it.isSuccessful) return body
            val detail = providerMessage(body, apiKey)
            if (code == 401 || code == 403) return failed("API Key 不对，或没有列出模型的权限（HTTP $code）", detail)
            if (code == 404 || code == 405 || code == 501) {
                return failed("模型列表地址有误，或接口不支持列出模型（/models，HTTP $code）", detail)
            }
            return failed("拉取模型失败（HTTP $code）", detail)
        }
    }

    fun fetch(baseUrl: String, apiKey: String, protocol: String): AiModelList {
        val key = apiKey.trim()
        if (key.isEmpty()) return failed("先填 API Key 再拉取模型")
        if (key.any { it.isWhitespace() || it.code < 0x21 || it.code == 0x7f }) {
            return failed("API Key 里有换行、全角空格等不能用的字符,请重新复制粘贴")
        }
        val anthropic = AiProviders.wireProtocol(baseUrl, protocol) == AiProviders.PROTOCOL_ANTHROPIC
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return failed("先填接口地址")
        val raw = mutableListOf<AiModel>()
        if (anthropic) {
            val url = "${anthropicV1Root(base)}/models"
            var after: String? = null
            for (page in 0 until MAX_PAGES) {
                val builder = Request.Builder()
                    .url(if (after == null) "$url?limit=1000" else "$url?limit=1000&after_id=$after")
                    .header("x-api-key", key)
                    .header("anthropic-version", "2023-06-01")
                val body = fetchPage(builder.get().build(), key)
                if (body is AiModelList) return body
                val items = parseModelList(body as String)
                    ?: return failed("这个接口返回的不是模型列表,可能不支持列出模型,请手动填写模型名")
                raw.addAll(items)
                val value = runCatching { JSONObject(body) }.getOrNull()
                val more = value?.optBoolean("has_more", false) == true
                after = value?.optString("last_id", "")?.trim()?.ifBlank { null }
                if (!more || after == null || raw.size >= MAX_MODELS) break
            }
        } else {
            val request = Request.Builder().url("$base/models")
                .header("Authorization", "Bearer $key").get().build()
            val body = fetchPage(request, key)
            if (body is AiModelList) return body
            raw.addAll(
                parseModelList(body as String)
                    ?: return failed("这个接口返回的不是模型列表,可能不支持列出模型,请手动填写模型名"),
            )
        }
        // 与桌面端一致，同一 ID 以首次出现的记录为准。
        val models = raw.take(MAX_MODELS).distinctBy { it.id }.sortedBy { it.id }
        val chat = models.count { it.kind == "chat" }
        return if (models.isEmpty()) {
            failed("暂无模型。服务商没有返回任何模型，请检查账号的模型访问权限。")
        } else {
            AiModelList(true, "共 ${models.size} 个模型，其中 $chat 个对话模型", models, chat)
        }
    }
}
