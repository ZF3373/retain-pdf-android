package com.retainpdf.android

import com.retainpdf.android.core.ai.AiClient
import com.retainpdf.android.core.ai.AiProviders
import com.retainpdf.android.data.AiHistoryEntry
import com.retainpdf.android.data.buildAiHistory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** 失败或主动停止的提问保留在界面里，但不能污染下一次模型请求。 */
class AiChatHistoryTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun failedPageQuestionIsNotRepeatedWhenRetriedOrFollowedUp() {
        val excerpt = "【原文第 3 页】\n摘录内容"
        val turns = buildAiHistory(
            listOf(
                AiHistoryEntry("user", "先前成功的问题", "m1", "complete"),
                AiHistoryEntry("assistant", "先前成功的回答", "m2", "complete"),
                AiHistoryEntry("user", excerpt, "m3", "complete"),
                AiHistoryEntry("assistant", "", "m4", "failed"),
                // 用户按“重试”后重新确认同一摘录，本轮只应出现这一份。
                AiHistoryEntry("user", excerpt, "m5", "complete"),
            ),
            questionId = "m5",
            imagePng = null,
        )

        assertEquals(listOf("先前成功的问题", "先前成功的回答", excerpt), turns.map { it.content })
        assertEquals(1, turns.count { it.content == excerpt })

        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        AiClient(server.url("/v1").toString(), "test-key", "test-model", AiProviders.PROTOCOL_CHAT)
            .ask("", turns)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        val messages = body.getJSONArray("messages")
        assertEquals(3, messages.length())
        assertEquals(excerpt, messages.getJSONObject(2).getString("content"))
        assertEquals(turns.map { it.content }, List(messages.length()) { messages.getJSONObject(it).getString("content") })
    }

    @Test
    fun changedPageAfterFailureDoesNotSendOldExcerpt() {
        val oldExcerpt = "【原文第 2 页】旧页"
        val newExcerpt = "【原文第 4 页】新页"
        val turns = buildAiHistory(
            listOf(
                AiHistoryEntry("user", oldExcerpt, "old", "cancelled"),
                AiHistoryEntry("assistant", "", "failed", "failed"),
                AiHistoryEntry("user", newExcerpt, "new", "complete"),
            ),
            questionId = "new",
            imagePng = null,
        )

        assertEquals(listOf(newExcerpt), turns.map { it.content })
        assertFalse(turns.any { it.content == oldExcerpt })
    }

    @Test
    fun interruptedAndUnansweredQuestionsStayOutOfFollowUps() {
        val entries = listOf(
            AiHistoryEntry("user", "成功", "1", "complete"),
            AiHistoryEntry("side_summary", "摘要", "2", "complete"),
            AiHistoryEntry("assistant", "回答", "3", "complete"),
            AiHistoryEntry("user", "中断的截图", "4", "complete"),
            AiHistoryEntry("assistant", "半成品", "5", "interrupted"),
            AiHistoryEntry("user", "没有回答的摘录", "6", "complete"),
            AiHistoryEntry("user", "追问", "7", "complete"),
            AiHistoryEntry("user", "同步时晚到的消息", "8", "complete"),
        )
        val turns = buildAiHistory(entries, "7", null)
        assertEquals(listOf("成功", "回答", "追问"), turns.map { it.content })
        assertTrue(turns.none { it.imagePng != null })
        assertThrows(IllegalStateException::class.java) { buildAiHistory(entries, "gone", null) }
    }

    @Test
    fun stoppedScreenshotQuestionDoesNotResendItsImage() {
        val question = "【选区截图 · 公式】请解释"
        val turns = buildAiHistory(
            listOf(
                AiHistoryEntry("user", question, "stopped", "cancelled"),
                AiHistoryEntry("user", question, "retry", "complete"),
            ),
            questionId = "retry",
            imagePng = byteArrayOf(1, 2, 3),
        )

        assertEquals(1, turns.size)
        assertEquals(question, turns.single().content)
        assertTrue(turns.single().imagePng?.contentEquals(byteArrayOf(1, 2, 3)) == true)
    }
}
