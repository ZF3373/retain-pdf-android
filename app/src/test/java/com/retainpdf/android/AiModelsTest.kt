package com.retainpdf.android

import com.retainpdf.android.core.ai.AiModels
import com.retainpdf.android.core.ai.AiProviders
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** «FromServiceModelList»:form,sort,Anthropic paging,error msg,align with desktop provider_probe/models.rs. */
class AiModelsTest {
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

    private fun json(body: String, code: Int = 200): MockResponse =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun bareArrayAndModelsShapesAreAccepted() {
        server.enqueue(json("""["m-z","m-a"]"""))
        val bare = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertTrue(bare.ok)
        assertEquals(listOf("m-a", "m-z"), bare.models.map { it.id })
        server.takeRequest()

        server.enqueue(json("""{"models":[{"name":"models/gemini-x"},{"id":"qwen-max"}]}"""))
        val named = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertTrue(named.ok)
        assertEquals(listOf("gemini-x", "qwen-max"), named.models.map { it.id })
    }

    @Test
    fun openaiModelsAreSortedDeduplicatedAndClassified() {
        server.enqueue(
            json(
                """{"data":[
                    {"id":"text-embedding-3-large"},
                    {"id":"gpt-b","display_name":"B 模型"},
                    {"id":"gpt-a"},
                    {"id":"gpt-b"},
                    {"id":"models/gemini-2.5-pro"},
                    {"id":"whisper-1"}
                ]}""",
            ),
        )
        val result = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_RESPONSES)
        assertTrue(result.ok)
        assertEquals(listOf("gemini-2.5-pro", "gpt-a", "gpt-b", "text-embedding-3-large", "whisper-1"), result.models.map { it.id })
        assertEquals(3, result.chatCount)
        assertEquals("B 模型", result.models.first { it.id == "gpt-b" }.displayName)
        assertEquals("other", result.models.first { it.id == "whisper-1" }.kind)
        val request = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer sk-test", request.getHeader("Authorization"))
    }

    @Test
    fun anthropicModelsArePagedWithAnthropicHeaders() {
        server.enqueue(json("""{"data":[{"id":"claude-a","display_name":"Claude A"}],"has_more":true,"last_id":"claude-a"}"""))
        server.enqueue(json("""{"data":[{"id":"claude-b"}],"has_more":false,"last_id":"claude-b"}"""))
        val result = AiModels.fetch(base, "sk-ant", AiProviders.PROTOCOL_ANTHROPIC)
        assertTrue(result.ok)
        assertEquals(listOf("claude-a", "claude-b"), result.models.map { it.id })
        val first = server.takeRequest()
        assertEquals("/v1/models?limit=1000", first.path)
        assertEquals("sk-ant", first.getHeader("x-api-key"))
        assertEquals("2023-06-01", first.getHeader("anthropic-version"))
        assertNull(first.getHeader("Authorization"))
        val second = server.takeRequest()
        assertEquals("/v1/models?limit=1000&after_id=claude-a", second.path)
    }

    @Test
    fun anthropicRootGetsV1WhenMissing() {
        assertEquals("https://api.anthropic.com/v1", AiModels.anthropicV1Root("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1", AiModels.anthropicV1Root("https://api.anthropic.com/v1/messages"))
        assertEquals("https://api.anthropic.com/v1", AiModels.anthropicV1Root("https://api.anthropic.com/v1/"))
    }

    @Test
    fun unauthorizedSaysKeyProblemAndRedactsKey() {
        server.enqueue(json("""{"error":{"message":"invalid key sk-secret-123"}}""", 401))
        val result = AiModels.fetch(base, "sk-secret-123", AiProviders.PROTOCOL_CHAT)
        assertFalse(result.ok)
        assertTrue(result.summary.contains("API Key 不对"))
        assertFalse(result.summary.contains("sk-secret-123"))
        assertTrue(result.summary.contains("[已隐藏]"))
    }

    @Test
    fun notFoundSaysUnsupported() {
        server.enqueue(json("not found", 404))
        val result = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertFalse(result.ok)
        assertTrue(result.summary.contains("不支持列出模型"))
    }

    @Test
    fun htmlBodySaysNotAModelList() {
        server.enqueue(MockResponse().setBody("<html>relay</html>"))
        val result = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertFalse(result.ok)
        assertTrue(result.summary.contains("不是模型列表"))
    }

    @Test
    fun redirectIsNotFollowed() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example/v1/models"))
        val result = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertFalse(result.ok)
        assertTrue(result.summary.contains("重定向"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun emptyListAndBadKeyAreRejected() {
        server.enqueue(json("""{"data":[]}"""))
        val empty = AiModels.fetch(base, "sk-test", AiProviders.PROTOCOL_CHAT)
        assertFalse(empty.ok)
        assertTrue(empty.summary.contains("没有返回任何模型"))

        val noKey = AiModels.fetch(base, "  ", AiProviders.PROTOCOL_CHAT)
        assertFalse(noKey.ok)
        assertTrue(noKey.summary.contains("先填 API Key"))

        val badKey = AiModels.fetch(base, "sk-a\nb", AiProviders.PROTOCOL_CHAT)
        assertFalse(badKey.ok)
        assertTrue(badKey.summary.contains("不能用的字符"))
    }

    @Test
    fun kindMarkersMatchDesktop() {
        assertEquals("other", AiModels.modelKind("BGE-m3"))
        assertEquals("other", AiModels.modelKind("dall-e-3"))
        assertEquals("other", AiModels.modelKind("qwen-ocr-latest"))
        assertEquals("chat", AiModels.modelKind("deepseek-chat"))
        assertEquals("chat", AiModels.modelKind("GLM-5.3-Flash"))
    }
}
