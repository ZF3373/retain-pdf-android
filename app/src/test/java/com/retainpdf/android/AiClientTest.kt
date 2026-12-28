package com.retainpdf.android

import com.retainpdf.android.core.ai.AiClient
import com.retainpdf.android.core.ai.AiProviders
import com.retainpdf.android.core.ai.AiTurn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun imageUsesTheSelectedProtocolAndKeepsEarlierTurnsTextOnly() {
        for (wire in listOf(AiProviders.PROTOCOL_RESPONSES, AiProviders.PROTOCOL_CHAT, AiProviders.PROTOCOL_ANTHROPIC)) {
            val result = when (wire) {
                AiProviders.PROTOCOL_RESPONSES -> """{"output_text":"ok"}"""
                AiProviders.PROTOCOL_CHAT -> """{"choices":[{"message":{"content":"ok"}}]}"""
                else -> """{"content":[{"type":"text","text":"ok"}]}"""
            }
            server.enqueue(MockResponse().setBody(result))
            val turns = listOf(AiTurn("user", "上次提问"), AiTurn("assistant", "回答"), AiTurn("user", "推导公式", byteArrayOf(1, 2, 3)))
            assertEquals("ok", AiClient(base, "unused", "test", wire).ask("", turns).text)
            val json = JSONObject(server.takeRequest().body.readUtf8())
            val responses = wire == AiProviders.PROTOCOL_RESPONSES
            val messages = json.getJSONArray(if (responses) "input" else "messages")
            assertEquals(3, messages.length())
            for (index in 0..1) {
                val message = messages.getJSONObject(index)
                if (responses) assertEquals(1, message.getJSONArray("content").length())
                else assertEquals(turns[index].content, message.getString("content"))
            }
            val parts = messages.getJSONObject(2).getJSONArray("content")
            assertEquals(2, parts.length())
            assertEquals(if (responses) "input_text" else "text", parts.getJSONObject(0).getString("type"))
            assertEquals("推导公式", parts.getJSONObject(0).getString("text"))
            val image = parts.getJSONObject(1)
            when (wire) {
                AiProviders.PROTOCOL_RESPONSES -> {
                    assertEquals("input_image", image.getString("type"))
                    assertEquals("data:image/png;base64,AQID", image.getString("image_url"))
                }
                AiProviders.PROTOCOL_CHAT -> {
                    assertEquals("image_url", image.getString("type"))
                    assertEquals("data:image/png;base64,AQID", image.getJSONObject("image_url").getString("url"))
                }
                else -> {
                    assertEquals("image", image.getString("type"))
                    val source = image.getJSONObject("source")
                    assertEquals("base64", source.getString("type"))
                    assertEquals("image/png", source.getString("media_type"))
                    assertEquals("AQID", source.getString("data"))
                }
            }
        }
    }

    @Test fun rejectedImageGivesTextAlternativeWithoutEchoingProviderPayload() {
        val error = """{"error":{"message":"payload-echo"}}"""
        for (response in listOf(MockResponse().setResponseCode(400).setBody(error), sse(error), MockResponse().setBody(error))) {
            server.enqueue(response)
            val result = runCatching {
                AiClient(base, "unused", "test", AiProviders.PROTOCOL_CHAT)
                    .ask("", listOf(AiTurn("user", "question", byteArrayOf(1))))
            }.exceptionOrNull()?.message.orEmpty()
            assertTrue(result.contains("文字提问"))
            assertFalse(result.contains("payload-echo"))
        }
    }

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

    @Test fun partialStreamCannotBecomeASuccessfulResponse() {
        val client = AiClient(base, "unused", "test", AiProviders.PROTOCOL_RESPONSES)
        val partial = """{"type":"response.output_text.delta","delta":"partial"}"""
        for (response in listOf(
            sse(partial), sse(partial, """{"type":"response.failed","response":{"error":{"message":"failed"}}}""", "[DONE]"),
            sse(partial, """{"type":"response.incomplete"}""", "[DONE]"),
            MockResponse().setBody("""{"status":"incomplete","output_text":"partial"}"""),
        )) {
            server.enqueue(response)
            val error = runCatching { client.ask("", listOf(AiTurn("user", "q"))) }.exceptionOrNull()
            assertTrue("未完成的内容被当成了完整回答", error is java.io.IOException)
        }
        server.enqueue(sse(partial, """{"type":"response.completed"}"""))
        assertEquals("partial", client.ask("", listOf(AiTurn("user", "q"))).text)
    }

    @Test fun stopBeforeLastChunkReleasesRequestAndIgnoresLateText() = runBlocking {
        val first = """{"type":"response.output_text.delta","delta":"first"}"""
        server.enqueue(sse(first, first, "[DONE]").throttleBody((first.length + 8).toLong(), 2, TimeUnit.SECONDS))
        val client = AiClient(base, "unused", "test", AiProviders.PROTOCOL_RESPONSES)
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        val started = CompletableDeferred<Unit>()
        val job = launch {
            client.askCancellable("", listOf(AiTurn("user", "q"))) {
                seen.add(it)
                started.complete(Unit)
            }
        }
        withTimeout(4000) { started.await() }
        withTimeout(1000) { job.cancelAndJoin() }
        server.enqueue(MockResponse().setBody("""{"output_text":"ok"}"""))
        val retry = client.askCancellable("", listOf(AiTurn("user", "new"))) {}
        assertEquals("ok", retry.text)
        assertEquals(listOf("first"), seen)
    }

    @Test fun finishReasonsDistinguishNormalEndFromTruncation() {
        for ((protocol, delta, end, truncated) in listOf(
            listOf(AiProviders.PROTOCOL_CHAT, """{"choices":[{"delta":{"content":"ok"}}]}""",
                """{"choices":[{"finish_reason":"stop"}]}""", """{"choices":[{"finish_reason":"length"}]}"""),
            listOf(AiProviders.PROTOCOL_ANTHROPIC, """{"type":"content_block_delta","delta":{"type":"text_delta","text":"ok"}}""",
                """{"type":"message_stop"}""", """{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}"""),
        )) {
            val client = AiClient(base, "unused", "test", protocol)
            val turns = listOf(AiTurn("user", "q"))
            server.enqueue(sse(delta, end))
            assertEquals("ok", client.ask("", turns).text)
            server.enqueue(sse(delta, truncated, "[DONE]"))
            assertTrue(runCatching { client.ask("", turns) }.exceptionOrNull() is java.io.IOException)
        }
    }
}
