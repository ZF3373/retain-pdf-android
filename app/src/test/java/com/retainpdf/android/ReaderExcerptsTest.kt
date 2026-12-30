package com.retainpdf.android

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import com.retainpdf.android.data.*
import com.retainpdf.android.ui.PdfPageSpace
import com.retainpdf.android.ui.ReaderPages
import com.retainpdf.android.ui.unavailableReason
import org.junit.Assert.*
import org.junit.Test

class ReaderExcerptsTest {
    private fun favorite(page: Int, text: String, body: String = "", pane: BookPane = BookPane.SOURCE) =
        FavoriteRow(text, "book", page, pane, text, body, "time", "Paper", important = body.isNotEmpty())

    private val mark = BookHighlight("mark", BookPane.TRANSLATED, 0, "translation", emptyList(),
        TranslationIssue.UNKNOWN_VERSION)

    @Test fun entriesAreGroupedByNumericPageAndPaneWithoutDuplicatingNotes() {
        val entries = readingExcerpts(listOf(favorite(10, "last"), favorite(1, "second"),
            favorite(0, "first", "remember"), favorite(1, "translated", pane = BookPane.TRANSLATED)), listOf(mark))
        assertEquals(listOf(0, 0, 1, 1, 10), entries.map { it.page })
        assertEquals(listOf("笔记", "高亮", "书签", "书签", "书签"), entries.map { it.label })
        assertEquals(listOf("first", "translation", "second", "translated", "last"), entries.map { it.quote })
        val text = buildString { writeReadingMarkdown("论文 A", entries) }
        assertTrue(text.startsWith("# 论文 A\n"))
        assertEquals(listOf("## 第 1 页", "## 第 2 页", "## 第 11 页"), text.lines().filter { it.startsWith("## ") })
        assertTrue(text.contains("### 原文 · 笔记 · 重要"))
        assertTrue(text.contains("### 译文 · 高亮"))
        assertTrue(text.contains("### 译文 · 书签"))
        assertEquals(1, text.lines().count { it.trim() == "remember" })
    }

    @Test fun plainTextCannotInsertHeadingsLinksOrHtmlAndLinesSurvive() {
        val entries = readingExcerpts(listOf(favorite(0, "one\r\n\r\n# two\n![a](b)", "<tag> & *x*"),
            favorite(3, "", "note only")), emptyList())
        val text = buildString { writeReadingMarkdown("Study\n# 2", entries) }
        assertTrue(text.startsWith("# Study \\# 2\n"))
        assertTrue(text.contains("> one  \n>   \n> \\# two  \n> \\!\\[a\\]\\(b\\)"))
        assertTrue(text.contains("&lt;tag&gt; &amp; \\*x\\*"))
        assertTrue(text.contains("note only"))
        assertTrue(readingExcerpts(emptyList(), emptyList()).isEmpty())
    }

    @Test fun defaultFileNameDoesNotContainPathComponentsOrSplitAnEmoji() {
        assertEquals("阅读摘录.md", markdownFileName(" ... "))
        assertEquals("A_B_C_D_E.md", markdownFileName("A/B\\C:D\nE"))
        assertEquals("a".repeat(63) + ".md", markdownFileName("a".repeat(63) + "📚"))
    }

    @Test fun summaryDoesNotJumpToStaleOrUnavailableHighlights() {
        assertEquals("本机没有这一页", mark.unavailableReason(ReaderPages(5, 0)))
        val pages = ReaderPages(5, 2)
        assertEquals("译文版本无法确认", mark.unavailableReason(pages))
        assertEquals("缺少有效坐标", mark.copy(translationIssue = null).unavailableReason(pages))
        val valid = mark.copy(translationIssue = null, rects = listOf(HighlightRect(0f, .5f, .2f, .1f)))
        assertNull(valid.unavailableReason(pages))
        assertEquals("本机没有这一页", valid.copy(page = 2).unavailableReason(pages))
    }

    @Test fun internalLinkUsesCropOriginAndClockwiseRotation() {
        fun area(angle: Int) = PdfPageSpace(10f, 20f, 200f, 400f, angle)
            .area(60f, 70f, 110f, 120f)
        assertEquals(Rect(.25f, .75f, .5f, .875f), area(0))
        assertEquals(Rect(.125f, .25f, .25f, .5f), area(90))
        assertEquals(Rect(.5f, .125f, .75f, .25f), area(180))
        assertEquals(Rect(.75f, .5f, .875f, .75f), area(270))
    }

    @Test fun wrappedLinkLeavesBlankSpaceBetweenLinesUntouched() {
        val space = PdfPageSpace(0f, 0f, 100f, 100f, 0)
        val bounds = Rect(.1f, .2f, .9f, .5f)
        val areas = space.linkAreas(bounds, floatArrayOf(
            50f, 80f, 90f, 80f, 50f, 70f, 90f, 70f,
            10f, 60f, 30f, 60f, 10f, 50f, 30f, 50f,
        ))
        assertEquals(2, areas.size)
        assertTrue(areas[0].contains(Offset(.7f, .25f)))
        assertTrue(areas[1].contains(Offset(.2f, .45f)))
        assertTrue(areas.none { it.contains(Offset(.5f, .35f)) })
        assertEquals(listOf(bounds), space.linkAreas(bounds, floatArrayOf(1f)))
        assertNull(space.area(Float.NEGATIVE_INFINITY, 0f, 1f, 1f))
    }

    @Test fun linkClipsToPageAndMissingDestinationAxisFallsBackToTop() {
        val page = PdfPageSpace(10f, 20f, 200f, 400f, 0)
        assertNull(page.area(0f, 0f, 10f, 20f))
        assertNull(page.area(60f, 40f, 60f, 80f))
        assertEquals(Rect(0f, .75f, .5f, 1f), page.area(110f, 120f, 0f, 0f))
        assertEquals(.75f, page.fraction(null, 120), .0001f)
        assertEquals(0f, page.fraction(20, -1), .0001f)
        val rotated = PdfPageSpace(10f, 20f, 200f, 400f, 270)
        assertEquals(.75f, rotated.fraction(60, 120), .0001f)
        assertEquals(0f, rotated.fraction(null, 120), .0001f)
    }
}
