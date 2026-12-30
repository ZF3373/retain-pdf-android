package com.retainpdf.android

import androidx.compose.ui.geometry.Rect
import com.retainpdf.android.ui.*
import org.junit.Assert.*
import org.junit.Test

class ReaderNavigationTest {
    private val outline = PdfOutline(listOf(
        PdfChapter("Part", null, 0),
        PdfChapter("Section", 2, 1),
        PdfChapter("Section", 2, 2),
        PdfChapter("Conclusion", 7, 1),
        PdfChapter("Appendix", 5, 0),
        PdfChapter("Unavailable", null, 0),
    ))

    @Test fun nestedFoldsPreserveOtherBranchesAndChildState() {
        assertTrue(outline.hasChildren(0))
        assertFalse(outline.hasChildren(2))
        assertEquals(listOf(0, 4, 5), outline.visible(setOf(0, 1)))
        assertEquals(listOf(0, 1, 3, 4, 5), outline.visible(setOf(1)))
        assertEquals((0..5).toList(), outline.visible(emptySet()))
    }

    @Test fun currentChapterUsesPageOrderAndHonorsExplicitSamePageSelection() {
        assertNull(outline.current(0, null))
        assertEquals(1, outline.current(2, 1))
        assertEquals(2, outline.current(2, null))
        assertEquals(4, outline.current(6, 1))
        assertEquals(3, outline.current(10, 4))
        assertNull(PdfOutline(emptyList()).current(3, null))
    }

    @Test fun jumpHistoryRestoresFractionAndModeAndDoesNotLoop() {
        val stack = JumpHistory()
        val original = ReaderLocation(ReaderMode.SIDE_BY_SIDE, ReaderPosition(6, .38f))
        val translation = ReaderLocation(ReaderMode.TRANSLATED, ReaderPosition(2, .72f))
        stack.push(original)
        stack.push(original)
        stack.push(translation)
        assertTrue(stack.canReturn)
        assertEquals(translation, stack.pop())
        assertEquals(original, stack.pop())
        assertNull(stack.pop())
        assertFalse(stack.canReturn)
    }

    @Test fun historyIsBoundedAndLocalToOneReader() {
        val stack = JumpHistory()
        repeat(50) { stack.push(ReaderLocation(ReaderMode.SOURCE, ReaderPosition(it))) }
        assertFalse(JumpHistory().canReturn)
        assertEquals((49 downTo 18).toList(), generateSequence { stack.pop()?.position?.page }.toList())
    }

    @Test fun multipleMatchesOnOnePageKeepOffsetsAfterWhitespaceAndCaseFolding() {
        val text = "  Deep    learning\nDEEP learning\nDeep\nlearning"
        val results = pdfMatches(text, " deep  LEARNING ")
        assertEquals(listOf("Deep    learning", "DEEP learning", "Deep\nlearning"), results.map { text.substring(it.range) })
        assertEquals(2, pdfMatches(text, "deep", 2).size)
        assertTrue(pdfMatches(text, "a").isEmpty())
        assertTrue(pdfMatches("", "absent").isEmpty())
    }

    @Test fun mixedWrappedAndNormalMatchesAreInSourceOrderWithoutDuplicates() {
        val text = "experi-\nment experiment experi\u00ad\r\nment"
        assertEquals(listOf("experi-\nment", "experiment", "experi\u00ad\r\nment"),
            pdfMatches(text, "experiment").map { text.substring(it.range) })
        assertEquals("experi-\nment", text.substring(pdfMatches(text, "experiment", 1).single().range))
        val cjk = "深度 \r\n 学习 深度学习"
        assertEquals(listOf(0..7, 9..12), pdfMatches(cjk, "深度学习").map { it.range })
        assertEquals(1, pdfMatches("non-\nlinear", "non-linear").size)
        assertTrue(pdfMatches("non-linear", "nonlinear").isEmpty())
    }

    @Test fun boxesDoNotBridgeColumnsOrLinesAndRespectCharacterRange() {
        val letters = listOf(Rect(2f, 2f, 9f, 10f), Rect(10f, 2f, 20f, 10f), null,
            Rect(21f, 2f, 30f, 10f), Rect(80f, 2f, 90f, 10f), Rect(1f, 12f, 10f, 20f))
        assertEquals(listOf(Rect(.1f, .1f, .3f, .5f), Rect(.8f, .1f, .9f, .5f), Rect(.01f, .6f, .1f, 1f)),
            searchBoxes(letters, 1..5, 100f, 20f))
        assertTrue(searchBoxes(letters, 2..2, 100f, 20f).isEmpty())
    }

    @Test fun thumbnailBudgetIncludesExtremePageShapes() {
        for ((width, height) in listOf(1 to 50000, 50000 to 1, 600 to 800)) {
            val size = renderSize(width, height, 240, 384)
            assertTrue(size.width in 1..384 && size.height in 1..384)
        }
    }
}
