package com.retainpdf.android

import com.retainpdf.android.core.ai.AiClient
import com.retainpdf.android.core.ai.AiProviders
import com.retainpdf.android.core.ai.AiTurn
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 三种协议的流式问答解析 + 请求体/地址拼装,与电脑版 model_executor 一致。 */
class AiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var base: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        base = server.url("/v1").toString()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sse(vararg lines: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody(lines.joinToString("") { "data: $it\n\n" })

    @Test
    fun openaiChatStreamsDeltas() {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"content":"你"}}]}""",
                """{"choices":[{"delta":{"content":"好"}}]}""",
                """{"choices":[{"delta":{}}],"usage":{"prompt_tokens":3,"completion_tokens":2}}""",
                "[DONE]",
            ),
        )
        val deltas = StringBuilder()
        val answer = AiClient(base, "sk-test", "deepseek-chat", AiProviders.PROTOCOL_CHAT)
            .ask("系统", listOf(AiTurn("user", "hi"))) { deltas.append(it) }
        assertEquals("你好", answer.text)
        assertEquals("你好", deltas.toString())
        assertEquals(2, JSONObject(answer.usageJson!!).getInt("completion_tokens"))
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-test", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("deepseek-chat", body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("system", body.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals("user", body.getJSONArray("messages").getJSONObject(1).getString("role"))
    }

    @Test
    fun responsesStreamsOutputTextDeltas() {
        server.enqueue(
            sse(
                """{"type":"response.output_text.delta","delta":"Hel"}""",
                """{"type":"response.output_text.delta","delta":"lo"}""",
                """{"type":"response.completed","response":{"usage":{"input_tokens":5,"output_tokens":2}}}""",
                "[DONE]",
            ),
        )
        val answer = AiClient(base, "sk-test", "gpt-x", AiProviders.PROTOCOL_RESPONSES)
            .ask("提示", listOf(AiTurn("user", "q"), AiTurn("assistant", "a"), AiTurn("user", "q2")))
        assertEquals("Hello", answer.text)
        assertEquals(5, JSONObject(answer.usageJson!!).getInt("input_tokens"))
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("提示", body.getString("instructions"))
        val input = body.getJSONArray("input")
        assertEquals(3, input.length())
        assertEquals("input_text", input.getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("type"))
        assertEquals("output_text", input.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("type"))
    }

    @Test
    fun anthropicStreamsTextDeltas() {
        server.enqueue(
            sse(
                """{"type":"content_block_delta","delta":{"type":"text_delta","text":"早"}}""",
                """{"type":"content_block_delta","delta":{"type":"text_delta","text":"安"}}""",
                """{"type":"message_delta","usage":{"output_tokens":4}}""",
                "[DONE]",
            ),
        )
        val answer = AiClient(base, "sk-ant", "claude-x", AiProviders.PROTOCOL_ANTHROPIC)
            .ask("sys", listOf(AiTurn("user", "hi")))
        assertEquals("早安", answer.text)
        val request = server.takeRequest()
        assertEquals("/v1/messages", request.path)
        assertEquals("sk-ant", request.getHeader("x-api-key"))
        assertEquals("2023-06-01", request.getHeader("anthropic-version"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("sys", body.getString("system"))
        assertTrue(body.getInt("max_tokens") > 0)
    }

    @Test
    fun nonStreamingJsonBodyIsParsed() {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"整段回答"}}],"usage":{"prompt_tokens":1}}"""),
        )
        val answer = AiClient(base, "k", "m", AiProviders.PROTOCOL_CHAT).ask("", listOf(AiTurn("user", "q")))
        assertEquals("整段回答", answer.text)
    }

    @Test
    fun unauthorizedSaysKeyInvalid() {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"error":{"message":"invalid key"}}"""),
        )
        val error = runCatching {
            AiClient(base, "bad", "m", AiProviders.PROTOCOL_CHAT).ask("", listOf(AiTurn("user", "q")))
        }.exceptionOrNull()
        assertTrue("应说明 Key 无效: ${error?.message}", error?.message?.contains("API Key 无效") == true)
        assertTrue(error?.message?.contains("invalid key") == true)
    }

    @Test
    fun zhipuResponsesFallsBackToChat() {
        assertEquals("openai", AiProviders.wireProtocol("https://open.bigmodel.cn/api/paas/v4", "openai_responses"))
        assertEquals("openai_responses", AiProviders.wireProtocol("https://api.deepseek.com/v1", "openai_responses"))
        assertEquals("openai", AiProviders.wireProtocol("https://open.bigmodel.cn/api/paas/v4", "openai"))
        assertEquals("anthropic", AiProviders.wireProtocol("https://api.anthropic.com/v1", "anthropic"))
    }
}
