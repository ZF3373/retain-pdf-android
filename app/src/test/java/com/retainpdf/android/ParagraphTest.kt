package com.retainpdf.android

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.ui.PageViewport
import com.retainpdf.android.ui.ParagraphMap
import com.retainpdf.android.ui.ParagraphTarget
import com.retainpdf.android.ui.PdfLine
import com.retainpdf.android.ui.groupParagraphs
import com.retainpdf.android.ui.pairedPageTop
import org.junit.Assert.*
import org.junit.Test

class ParagraphTest {
    private fun line(text: String, y: Int, x: Int = 10) =
        PdfLine(text, Rect(x.toFloat(), y - 10f, x + 100f, y.toFloat()))
    private fun groups(vararg lines: PdfLine) = groupParagraphs(lines.toList(), 300f, 400f)

    @Test fun insertedCaptionAndReflowMatchInBothDirections() {
        val a = groups(line("Treatment 47", 60), line("improved results", 75), line("Control 92", 210))
        val b = groups(line("额外说明", 60), line("处理 47 的结果有改善", 140), line("对照 92", 300))
        val map = ParagraphMap(a, b)
        val pair = map.at(BookPane.SOURCE, Offset(0.1f, 0.18f))!!
        assertEquals(2, pair.source.lines.size)
        assertSame(b[1], pair.translated)
        assertSame(pair, map.at(BookPane.TRANSLATED, b[1].box.center))
        assertNull(map.at(BookPane.TRANSLATED, b[0].box.center))
        assertNull(map.at(BookPane.SOURCE, Offset(0.9f, 0.18f)))
        val viewport = PageViewport()
        viewport.toggleZoom(Offset(0.9f, 0.9f))
        viewport.reveal(pair)
        assertTrue(viewport.screenY(pair.source.box.center.y) in 0f..1f)
        assertTrue(viewport.screenY(pair.translated.box.center.y) in 0f..1f)
    }

    @Test fun columnsStaySeparateAndOrdinaryProseMatchesWithoutSharedWords() {
        val a = groups(line("The experiment", 60), line("The result", 60, 180),
            line("continued", 74), line("improved", 74, 180))
        assertEquals(listOf(2, 2), a.map { it.lines.size })
        val b = groups(line("实验继续进行", 88), line("结果有所改善", 88, 180))
        val map = ParagraphMap(a, b)
        assertSame(a[1], map.at(BookPane.TRANSLATED, b[1].box.center)!!.source)
    }

    @Test fun emptyPagesAndContradictoryNumbersDoNotMatch() {
        val a = groups(line("Figure 2", 80))
        for (b in listOf(groups(), groups(line("图 3", 80)))) {
            assertNull(ParagraphMap(a, b).at(BookPane.SOURCE, a.single().box.center))
        }
    }

    @Test fun repeatedYearDoesNotOverrideDifferentFigureNumbers() {
        val a = groups(line("Figure 2 (2024)", 60), line("Figure 4 (2024)", 250))
        val b = groups(line("图 3 (2024)", 60), line("图 4 (2024)", 250))
        val map = ParagraphMap(a, b)
        assertNull(map.at(BookPane.SOURCE, a[0].box.center))
        assertNull(map.at(BookPane.TRANSLATED, b[0].box.center))
        assertSame(b[1], map.at(BookPane.SOURCE, a[1].box.center)!!.translated)
    }

    @Test fun extraOccurrenceOfANumberNeedsIndependentEvidence() {
        val a = groups(line("Trial 47", 60), line("MRI 47", 260))
        val b = groups(line("说明 47", 60), line("试验 47", 110), line("MRI 47", 260))
        for ((source, translated) in listOf(a to b, b to a)) {
            val map = ParagraphMap(source, translated)
            for (p in source.dropLast(1)) assertNull(map.at(BookPane.SOURCE, p.box.center))
            for (p in translated.dropLast(1)) assertNull(map.at(BookPane.TRANSLATED, p.box.center))
            assertSame(translated.last(), map.at(BookPane.SOURCE, source.last().box.center)!!.translated)
        }
    }

    @Test fun distantMatchesStayVisibleWithoutExposingBlankPageEdges() {
        val a = groups(line("Trial 47", 45))
        val b = groups(line("试验 47", 365))
        val pair = ParagraphMap(a, b).at(BookPane.SOURCE, a.single().box.center)!!
        val view = PageViewport()
        for (pane in listOf(BookPane.SOURCE, BookPane.TRANSLATED)) {
            val other = if (pane == BookPane.SOURCE) BookPane.TRANSLATED else BookPane.SOURCE
            val start = if (pane == BookPane.SOURCE) 0 else 3000
            view.tap = PageViewport.Tap(pane, pair[pane].box.center)
            view.reveal(pair, 0.25f)
            assertEquals(0f, view.alignment(pane))
            for (height in listOf(4000, 2200, 600)) {
                val top = pairedPageTop(height, 4000, start, start + 1000, view.alignment(other))
                val focus = top + height * pair[other].box.center.y
                assertTrue(focus in start.toFloat()..(start + 1000f))
                if (height > 1000) assertTrue(top <= start && top + height >= start + 1000)
                else assertTrue(top >= start && top + height <= start + 1000)
            }
            view.clearFocus()
            assertEquals(0f, view.alignment(other))
            assertNull(view.highlight)
        }
    }

    @Test fun splitTranslationMatchesFromAllThreeParagraphsAndLeavesTheGapEmpty() {
        val a = groups(line("Trial 47 improved", 60), line("over control 85.", 75), line("Follow up 72", 250))
        val b = groups(line("额外说明", 60), line("试验 47 的结果", 130), line("有所改善。", 145),
            line("对照组 85 未改善。", 185), line("随访 72", 260))
        val map = ParagraphMap(a, b)
        val pair = map.at(BookPane.SOURCE, a[0].lines.last().box.center)!!
        assertSame(a[0], pair.source)
        assertEquals(b[1].lines + b[2].lines, pair.translated.lines)
        for (line in pair.translated.lines) assertSame(pair, map.at(BookPane.TRANSLATED, line.box.center))
        assertNull(map.at(BookPane.TRANSLATED, Offset(0.1f, 165f / 400f)))
        assertNull(map.at(BookPane.TRANSLATED, b[0].box.center))
        assertSame(b[3], map.at(BookPane.SOURCE, a[1].box.center)!!.translated)
        val viewport = PageViewport()
        viewport.transform(5f, Offset.Zero, androidx.compose.ui.unit.IntSize(1000, 1600))
        viewport.reveal(pair)
        for (line in pair.source.lines + pair.translated.lines) {
            assertTrue(viewport.screenY(line.box.top) >= 0f)
            assertTrue(viewport.screenY(line.box.bottom) <= 1f)
        }
    }

    @Test fun adjacentProseCanSplitWithOneOrNoSharedTerms() {
        for (term in listOf("MRI", "")) {
            val a = groups(line("$term The experiment continued", 100), line("and all the results improved.", 115))
            val b = groups(line("$term 实验在相同条件下继续进行。", 90), line("所有结果均有所改善。", 125))
            val map = ParagraphMap(a, b)
            val pair = map.at(BookPane.SOURCE, a[0].lines.first().box.center)!!
            assertEquals(b.flatMap { it.lines }, pair.translated.lines)
            assertSame(pair, map.at(BookPane.TRANSLATED, b.last().box.center))
        }
    }

    @Test fun splitCannotAbsorbAnotherColumnOrAnUnrelatedNumber() {
        val a = groups(line("Trial 47 continued", 100), line("through phase 85", 115))
        for (b in listOf(
            groups(line("试验 47 仍在继续", 100), line("阶段 85", 130, 180)),
            groups(line("试验 47 仍在继续", 100), line("另一项试验 62", 130)),
            groups(line("试验 47 仍在继续", 100), line("阶段 85", 360)),
        )) {
            val pair = ParagraphMap(a, b).at(BookPane.SOURCE, a[0].lines.first().box.center)!!
            assertTrue(pair.translated in b)
        }
    }

    @Test fun ordinaryNeighborsWithSeparateMatchesRemainIndependent() {
        val a = groups(line("Model 42", 90), line("Trial 85", 125))
        val b = groups(line("模型 42", 90), line("试验 85", 125))
        val map = ParagraphMap(a, b)
        for (i in a.indices) assertSame(b[i], map.at(BookPane.SOURCE, a[i].box.center)!!.translated)
    }

    @Test fun mergedTranslationIsReachableFromBothOriginals() {
        val a = groups(line("Trial 47", 80), line("Control 85", 120))
        val b = groups(line("试验 47 和对照 85", 90))
        val map = ParagraphMap(a, b)
        val pair = map.at(BookPane.TRANSLATED, b.single().box.center)!!
        assertEquals(a.flatMap { it.lines }, pair.source.lines)
        for (p in a) assertSame(pair, map.at(BookPane.SOURCE, p.box.center))
        assertNull(map.at(BookPane.SOURCE, Offset(0.1f, 0.25f)))
    }

    @Test fun changingColumnBaselinesDoesNotChangeReadingOrder() {
        val a = groups(line("Trial 47", 80), line("Control 85", 84, 180))
        val b = groups(line("试验 47", 96), line("对照 85", 84, 180))
        val map = ParagraphMap(a, b)
        for (p in a) assertEquals(p.numbers, map.at(BookPane.SOURCE, p.box.center)?.translated?.numbers)
    }

    @Test fun captionInOtherColumnDoesNotBreakSplitOrMerge() {
        val a = groups(line("Trial 47 vs Control 85", 80), line("Table 61", 103, 180))
        val b = groups(line("试验 47", 80), line("对照 85", 120), line("表 61", 103, 180))
        val map = ParagraphMap(a, b)
        val other = ParagraphMap(b, a)
        for (p in b) {
            val target = if ("61" in p.numbers) a[1] else a[0]
            assertSame(target, map.at(BookPane.TRANSLATED, p.box.center)?.source)
            assertSame(target, other.at(BookPane.SOURCE, p.box.center)?.translated)
        }
    }

    @Test fun mergedTranslationDoesNotAbsorbOtherColumnsOrUnrelatedNumbers() {
        val b = groups(line("试验 47 和对照 85", 90))
        for (other in listOf(line("Control 85", 120, 180), line("Trial 63", 120), line("Control 85", 290))) {
            val a = groups(line("Trial 47", 80), other)
            assertTrue(ParagraphMap(a, b).at(BookPane.TRANSLATED, b.single().box.center)!!.source in a)
        }
    }

    @Test fun firstTapLinksSecondTapOnEitherHighlightedLineOffersOnlyTheMatchedText() {
        val a = groups(line("Trial 47 improved", 60), line("over control 85.", 75))
        val b = groups(line("试验 47 继续", 90), line("取得进展。", 105), line("对照 85", 145))
        val pair = ParagraphMap(a, b).at(BookPane.TRANSLATED, b.last().box.center)!!
        val v = PageViewport()
        v.press(BookPane.SOURCE, 4, a.first().box.center, Offset.Zero)
        assertNull(v.menu)
        v.reveal(pair)
        val pos = Offset(210f, 180f)
        v.press(BookPane.TRANSLATED, 4, b.last().box.center, pos)
        val target = ParagraphTarget(4, BookPane.TRANSLATED, pair, pos)
        assertEquals(target, v.menu)
        assertEquals("试验 47 继续取得进展。\n\n对照 85", target.excerpt)
        assertEquals("Trial 47 improved over control 85.\n\n" + target.excerpt, target.bilingual)
        assertSame(pair, v.highlight)
        v.press(BookPane.TRANSLATED, 4, Offset(0.1f, 120f / 400), pos)
        assertNull(v.menu)
        assertNull(v.highlight)
        v.press(BookPane.TRANSLATED, 4, Offset(0.1f, 120f / 400), pos)
        assertNull(v.menu)
        v.reveal(pair)
        v.clearFocus()
        v.press(BookPane.TRANSLATED, 4, b.last().box.center, pos)
        assertNull(v.menu)
    }
}
