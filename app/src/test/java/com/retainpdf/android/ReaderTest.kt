package com.retainpdf.android

import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.ReaderMode
import com.retainpdf.android.ui.ReaderPages
import com.retainpdf.android.ui.ReaderPosition
import com.retainpdf.android.ui.matchingSnippet
import com.retainpdf.android.ui.renderSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTest {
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
}
