package com.retainpdf.android

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.PdfSelection
import com.retainpdf.android.ui.PageViewport
import com.retainpdf.android.ui.pairedPageTop
import com.retainpdf.android.ui.ReaderMode
import com.retainpdf.android.ui.ReaderPages
import com.retainpdf.android.ui.ReaderPosition
import com.retainpdf.android.ui.matchingSnippet
import com.retainpdf.android.ui.pageBounds
import com.retainpdf.android.ui.regionSize
import com.retainpdf.android.ui.renderSize
import com.retainpdf.android.ui.selectionBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTest {
    @Test fun linkedTransformUsesPageFractionsFromEitherSideAndReturnsOnlyOverflow() {
        val view = PageViewport()
        val left = IntSize(1000, 2000)
        val right = IntSize(800, 400)
        val focus = Offset(0.25f, 0.75f)
        view.toggleZoom(focus)
        assertEquals(2f, view.scale)
        assertEquals(focus, view.pagePoint(focus))
        assertEquals(0f, view.transform(1f, Offset(-250f, 500f), left), 0.001f)
        assertEquals(Offset.Zero, view.shift)
        assertEquals(-100f, view.transform(1f, Offset(160f, -300f), right), 0.001f)
        assertEquals(Offset(0.2f, -0.5f), view.shift)
        assertEquals(Offset(0.4f, 0.75f), view.pagePoint(Offset(0.5f, 0.5f)))
        assertEquals(0f, view.transform(0.2f, Offset.Zero, left), 0.001f)
        assertEquals(1f, view.scale)
        assertEquals(Offset.Zero, view.shift)
        view.transform(20f, Offset.Zero, right)
        assertEquals(5f, view.scale)
        view.toggleZoom(focus)
        assertEquals(1f, view.scale)
    }

    @Test fun shortPageAlwaysShowsTheCorrespondingPartOfTheLongPage() {
        for (height in listOf(320, 1500, 2400)) {
            for (top in -900..2300 step 100) {
                val first = maxOf(top, 0)
                val last = minOf(top + 1000, 2400)
                val move = pairedPageTop(height, 2400, top, top + 1000)
                assertTrue(move in 0..(2400 - height))
                for (y in listOf(first, (first + last) / 2, last)) {
                    val other = move + height * y / 2400f
                    assertTrue(other in (first - 0.51f)..(last + 0.51f))
                }
            }
        }
    }

    @Test fun selectionIsPageRelativeInEitherDirectionAndClipsToPage() {
        val size = IntSize(1200, 800)
        val a = Offset(900f, 200f)
        val b = Offset(-50f, 850f)
        val area = selectionBounds(a, b, size)
        assertEquals(area, selectionBounds(b, a, size))
        assertEquals(Rect(0f, 0.25f, 0.75f, 1f), area)
        assertEquals(Rect(0f, 150f, 300f, 600f), area.pageBounds(400f, 600f))
        assertTrue(selectionBounds(a, a, size).isEmpty)
    }

    @Test fun cropRendersSmallFormulaAtHigherResolutionButBoundsLargeScans() {
        assertEquals(IntSize(600, 120), regionSize(150f, 30f))
        for ((width, height) in listOf(10000f to 1f, 1f to 50000f, 600f to 800f, 9000f to 9000f)) {
            val size = regionSize(width, height)
            assertTrue(size.width in 1..1600 && size.height in 1..1600)
            assertTrue(size.width * size.height <= 1_202_000)
        }
    }

    @Test fun questionSeparatesSourceLinesFromPromptAndMarksOneBasedPage() {
        val selected = PdfSelection(BookPane.TRANSLATED, 3, Rect(0f, 0f, 1f, 1f))
        assertEquals("【选区文字 · 译文第 4 页】\n> first\n> second\n\n解释",
            selected.question(" 解释 ", "first\nsecond"))
        assertEquals("【选区截图 · 原文第 4 页】\n推导", selected.copy(pane = BookPane.SOURCE).question("推导", null))
        assertTrue(runCatching { selected.question("解释", " ") }.isFailure)
        assertTrue(runCatching { selected.question("", null) }.isFailure)
    }

    @Test fun singleFileFallsBackToReadablePane() {
        val original = ReaderPages(10, 0)
        assertEquals(ReaderMode.SOURCE, original.available(ReaderMode.SIDE_BY_SIDE))
        assertEquals(0, original.count(ReaderMode.SIDE_BY_SIDE))
        assertEquals(listOf(BookPane.SOURCE), original.panes(ReaderMode.SOURCE, 0))
        val translated = ReaderPages(0, 3)
        assertEquals(ReaderMode.TRANSLATED, translated.available(ReaderMode.SOURCE))
        assertEquals(0, translated.count(ReaderMode.SIDE_BY_SIDE))
        assertEquals(0, ReaderPages(0, 0).count(ReaderMode.SOURCE))
    }

    @Test fun unequalPageCountsNeverOfferANonexistentBookmark() {
        val pages = ReaderPages(10, 3)
        assertEquals(ReaderMode.TRANSLATED, pages.available(null))
        assertEquals(10, pages.count(ReaderMode.SIDE_BY_SIDE))
        assertEquals(3, pages.count(ReaderMode.TRANSLATED))
        assertEquals(listOf(BookPane.TRANSLATED, BookPane.SOURCE), pages.panes(ReaderMode.SIDE_BY_SIDE, 2))
        assertEquals(listOf(BookPane.SOURCE), pages.panes(ReaderMode.SIDE_BY_SIDE, 3))
        assertEquals(listOf(BookPane.TRANSLATED), ReaderPages(3, 10).panes(ReaderMode.SIDE_BY_SIDE, 9))
        assertTrue(pages.panes(ReaderMode.SIDE_BY_SIDE, 10).isEmpty())
    }

    @Test fun positionSurvivesResizeAndShorterFiles() {
        val anchor = ReaderPosition(5, 0.25f)
        assertEquals(125, anchor.offset(500))
        assertEquals(250, anchor.offset(1000))
        assertEquals(anchor, anchor.bounded(6))
        assertEquals(ReaderPosition(2), anchor.bounded(3))
        assertEquals(ReaderPosition(), anchor.bounded(0))
        assertEquals(ReaderPosition(), ReaderPosition(-2, 2f).bounded(3))
        assertEquals(0, ReaderPosition(2, Float.NaN).bounded(3).offset(100))
        assertEquals(99, ReaderPosition(2, 1f).bounded(3).offset(100))
    }

    @Test fun renderBudgetAlsoCoversLongAndWidePages() {
        for ((w, h) in listOf(100 to 20000, 20000 to 1, 600 to 800, 1000 to 1000)) {
            val size = renderSize(w, h, 3200)
            assertTrue(size.width in 1..4096 && size.height in 1..4096)
            assertTrue(size.width.toLong() * size.height < 4_005_000L)
        }
        assertTrue(renderSize(600, 800, 640).width < renderSize(600, 800, 1280).width)
    }

    @Test fun searchHandlesLineBreaksAndPreservesCase() {
        assertEquals("A PDF reader", matchingSnippet(" A  PDF\nreader ", "pdf reader"))
        assertEquals("测试文档", matchingSnippet("测试文档", "文档"))
        assertNull(matchingSnippet("测试文档", "missing"))
        assertNull(matchingSnippet("abc", " "))
        assertEquals(146, matchingSnippet("a".repeat(100) + "XY" + "b".repeat(200), "xy")!!.length)
    }

    @Test fun searchHandlesCjkWrapAndSplitEnglishWords() {
        assertTrue(matchingSnippet("深度 \r\n 学习", "深度学习") != null)
        assertTrue(matchingSnippet("experi-\nment", "Experiment") != null)
        assertTrue(matchingSnippet("non-\nlinear", "non-linear") != null)
        assertNull(matchingSnippet("experi-ment", "experiment"))
        assertNull(matchingSnippet("deep\nlearning", "deeplearning"))
        assertNull(matchingSnippet("深度 学习", "深度学习"))
    }
}
