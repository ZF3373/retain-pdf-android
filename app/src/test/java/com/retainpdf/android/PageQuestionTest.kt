package com.retainpdf.android

import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.MAX_EXCERPT_CHARS
import com.retainpdf.android.ui.PageExcerpt
import com.retainpdf.android.ui.PageTextException
import com.retainpdf.android.ui.QuestionPages
import org.junit.Assert.*
import org.junit.Test

class PageQuestionTest {
    private fun range(first: String, last: String) = QuestionPages.parse(BookPane.SOURCE, first, last, 8)

    @Test fun acceptsOnlyBoundedContinuousPagesInTheSelectedFile() {
        assertEquals(4..8, range("4", "8")?.pages)
        assertEquals(8..8, range("8", "8")?.pages)
        for ((first, last) in listOf("0" to "1", "2" to "1", "1" to "6", "8" to "9",
            "1" to "", "1" to "2.0", "a" to "2", "9999999999" to "9999999999")) {
            assertNull(range(first, last))
        }
    }

    @Test fun previewAndQuestionUseOnlyTheChosenPagesInReadingOrder() {
        val range = checkNotNull(range("2", "3"))
        val excerpt = PageExcerpt(range, mapOf(3 to "B", 2 to " A\nA2 ", 1 to "Never send"))
        assertEquals("【原文第 2 页】\n> A\n> A2\n\n【原文第 3 页】\n> B", excerpt.preview)
        val question = excerpt.question(" Compare ")
        assertTrue(question.startsWith("【指定页 · 原文第 2–3 页】\n${excerpt.preview}\n\nCompare\n"))
        assertFalse(question.contains("Never send"))
        assertEquals(range, QuestionPages.fromQuestion(question))
        assertThrows(IllegalArgumentException::class.java) { excerpt.question(" ") }
    }

    @Test fun missingOrExcessTextIsNeverSilentlyOmittedOrTruncated() {
        val range = checkNotNull(range("1", "2"))
        val long = "x".repeat(MAX_EXCERPT_CHARS - 1)
        for (values in listOf(mapOf(1 to "A"), mapOf(1 to "A", 2 to "\u0000\n "), mapOf(1 to long, 2 to "ab"))) {
            assertThrows(PageTextException::class.java) { PageExcerpt(range, values) }
        }
        assertTrue(PageExcerpt(range, mapOf(1 to long, 2 to "b")).preview.endsWith("> b"))
    }

    @Test fun onlyCitationsWithinReviewedPagesAndPaneAreJumpTargets() {
        val range = checkNotNull(QuestionPages.parse(BookPane.TRANSLATED, "4", "4", 4))
        val question = PageExcerpt(range, mapOf(4 to "excerpt")).question("why")
        assertEquals(range, QuestionPages.fromQuestion(question))
        assertEquals(listOf(4), range.citedIn("【原文第 4 页】【译文第4页】【译文第 4 页】【译文第 3 页】"))
        assertNull(QuestionPages.fromQuestion("普通问题\n$question"))
        assertNull(QuestionPages.fromQuestion("【指定页 · 原文第 1–100 页】\n"))
        assertEquals(listOf(3, 2), range("2", "3")!!.citedIn("【原文第 3 页】【原文第 2 页】【原文第 300 页】"))
    }
}
