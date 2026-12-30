package com.retainpdf.android

import com.retainpdf.android.data.AiHistoryEntry
import com.retainpdf.android.data.BookPane.SOURCE
import com.retainpdf.android.data.BookPane.TRANSLATED
import com.retainpdf.android.data.MAX_PAPER_CHARS
import com.retainpdf.android.data.PaperPage
import com.retainpdf.android.data.PaperReference
import com.retainpdf.android.data.buildAiHistory
import com.retainpdf.android.data.context
import com.retainpdf.android.data.paperReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PaperContextTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun usesTheBoundDocumentEvenWhenTwoBooksHaveTheSameFilename() {
        val device = TestDevice(temp.root, "reader", temp.newFolder())
        try {
            device.addBook("a", "job-a", "upload-a", "succeeded")
            device.addBook("b", "job-b", "upload-b", "succeeded")
            device.exec("UPDATE item_references SET title='05.pdf', abstract='摘要 ' || item_id")
            device.addConversation("paper", "b")
            device.addConversation("global", null)
            val sql = JdbcSql(device.connection)
            val paper = checkNotNull(sql.paperReference("paper", "b"))
            assertNull(paper.label)
            assertEquals("摘要 b", paper.abstractText)
            assertNull(sql.paperReference("global", null))
            assertThrows(IllegalStateException::class.java) { sql.paperReference("paper", "a") }
            assertThrows(IllegalStateException::class.java) { sql.paperReference("global", "b") }
            assertThrows(IllegalStateException::class.java) { sql.paperReference("gone", "b") }
        } finally {
            device.close()
        }
    }

    @Test fun usesFirstPageTitleAndAbstractWhenTheLibraryOnlyKnowsANumber() {
        val first = PaperPage(SOURCE, 1, "Trial results\nAbstract: Fewer errors.", true)
        val value = PaperReference("05", "").context(listOf(first, first.copy(current = false),
            PaperPage(TRANSLATED, 1, "试验结果\n摘要：错误减少。", true)))
        assertFalse(value.contains("05"))
        assertEquals(1, Regex("Trial results").findAll(value).count())
        assertTrue(value.contains("【原文第 1 页】（当前页）\n> Trial results\n> Abstract: Fewer errors."))
        assertTrue(value.contains("【译文第 1 页】（当前页）\n> 试验结果\n> 摘要：错误减少。"))
    }

    @Test fun pageAndAbstractFallbacksDistinguishMissingTextFromMissingOnePane() {
        val blank = PaperPage(SOURCE, 2, " \n", true)
        val paper = PaperReference("05.PDF", "Only abstract")
        val abstractOnly = paper.context(listOf(blank))
        assertTrue(abstractOnly.contains("Only abstract"))
        assertFalse(abstractOnly.contains("未能提取"))
        val noAbstract = paper.copy(abstractText = "")
        val translated = noAbstract.context(listOf(blank, PaperPage(TRANSLATED, 2, "译文内容", true)))
        assertTrue(translated.contains("译文内容"))
        assertFalse(translated.contains("未能提取") || translated.contains("原文第"))
        assertTrue(noAbstract.context(listOf(blank)).contains("未能提取"))
    }

    @Test fun longAbstractAndPagesShareOneBudgetAndKeepTheActualQuestion() {
        val long = "段落\n".repeat(MAX_PAPER_CHARS)
        val pages = listOf(1, 27).flatMap { page ->
            listOf(SOURCE, TRANSLATED).map { pane ->
                PaperPage(pane, page, "${pane.value}-$page\n$long", page == 27)
            }
        }
        val context = PaperReference("Paper", "摘要开头$long").context(pages)
        assertTrue(context.length <= MAX_PAPER_CHARS)
        assertTrue(context.contains("摘要开头"))
        for (page in pages) assertTrue(context.contains("> ${page.pane.value}-${page.page}"))
        assertTrue(context.indexOf("source-27") < context.indexOf("source-1"))
        val history = listOf(
            AiHistoryEntry("user", "上一问", "1", "complete"),
            AiHistoryEntry("assistant", "上一答", "2", "complete"),
            AiHistoryEntry("user", "总结", "3", "complete"),
        )
        val request = buildAiHistory(history, "3", null, context)
        assertEquals(listOf("上一问", "上一答", "$context\n\n【用户问题】\n总结"), request.map { it.content })
        assertEquals("总结", history.last().text)
        assertEquals("总结", buildAiHistory(history, "3", null).last().content)
    }
}
