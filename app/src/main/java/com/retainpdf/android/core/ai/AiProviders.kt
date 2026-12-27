package com.retainpdf.android.core.ai

/**
 * AI 服务商:名单、默认地址、默认模型、协议与电脑版
 * frontend/web/src/platform/config/providers.ts 一致。
 * 智谱没有 /responses,按地址换成 OpenAI chat 格式(translationProtocolFor 同款)。
 */
data class AiProvider(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val protocol: String,
)

object AiProviders {
    const val PROTOCOL_RESPONSES = "openai_responses"
    const val PROTOCOL_CHAT = "openai"
    const val PROTOCOL_ANTHROPIC = "anthropic"

    val ALL: List<AiProvider> = listOf(
        AiProvider("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen3.8-flash", PROTOCOL_RESPONSES),
        AiProvider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-flash", PROTOCOL_RESPONSES),
        AiProvider("anthropic", "Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-5", PROTOCOL_ANTHROPIC),
        AiProvider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-5.6-luna", PROTOCOL_RESPONSES),
        AiProvider("zhipu", "智谱", "https://open.bigmodel.cn/api/paas/v4", "GLM-5.3-Flash", PROTOCOL_RESPONSES),
        AiProvider("opencode", "OpenCode Go", "https://opencode.ai/inference/go/v1", "deepseek-v4.1-flash", PROTOCOL_RESPONSES),
        AiProvider("custom", "自定义 API", "", "", PROTOCOL_RESPONSES),
    )

    fun byId(id: String?): AiProvider = ALL.firstOrNull { it.id == id } ?: ALL[1]

    fun isZhipuBaseUrl(baseUrl: String): Boolean =
        runCatching { java.net.URI(baseUrl).host?.endsWith("bigmodel.cn") == true }.getOrDefault(false)

    /** 实际走的协议:显式 openai 保留;Responses + 智谱地址 → chat。 */
    fun wireProtocol(baseUrl: String, protocol: String): String = when {
        protocol == PROTOCOL_CHAT -> PROTOCOL_CHAT
        protocol == PROTOCOL_ANTHROPIC -> PROTOCOL_ANTHROPIC
        isZhipuBaseUrl(baseUrl) -> PROTOCOL_CHAT
        else -> PROTOCOL_RESPONSES
    }
}
