package com.retainpdf.android

import com.retainpdf.android.data.AiHistoryEntry
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.buildAiHistory
import com.retainpdf.android.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.sql.DriverManager
import kotlin.coroutines.EmptyCoroutineContext

class FullTextIndexTest {
    private val db = DriverManager.getConnection("jdbc:sqlite::memory:")
    private val index = FullTextIndex(JdbcSql(db)).apply { create() }
    private val job = EmptyCoroutineContext

    @After fun close() = db.close()

    @Test fun matchesReaderAcrossWhitespaceCaseWrapsAndLiteralPunctuation() {
        val texts = listOf("Deep   LEARNING 中文\n检索", "experi-\nment and YEAR-\nround",
            "100% _x + -- OR \"term\"", "deep x learning", "a\nb", "experi\u00ad\nment", "")
        texts.forEachIndexed { i, text -> index.add(i + 1, text) }
        for (q in listOf("deep learning", "中文检索", "experiment", "year-round", "yearround",
            "100%", "_x", "--", " + ", "a b", "\"term\"", "OR", "ab OR xx", "absent", " ")) {
            val expected = texts.mapIndexedNotNull { i, text -> matchingSnippet(text, q)?.let { IndexedPassage(i + 1, it) } }
            assertEquals(q, expected, index.search(q, 100, job))
        }
    }

    @Test fun indexKeepsPageNumbersIncludingEmptyPagesAndDoesNotDuplicateRepeatedMatches() {
        for (i in 1..42) index.add(i, if (i in 3..6 || i == 11) " \u0000 " else "test test $i")
        assertEquals(IndexCoverage(42, listOf(3, 4, 5, 6, 11)), index.coverage())
        assertTrue(index.coverage().notice().contains("第 3–6、11 页"))
        assertEquals(37, index.search("test", 100, job).size)
        assertEquals(42, index.search("test", 100, job).last().page)
        assertEquals(17, index.search("test", 17, job).size)
        assertTrue(index.search("test", 0, job).isEmpty())
    }

    @Test fun interruptedLookupDoesNotReturnPartialHits() {
        index.add(1, "example")
        val cancelled = Job().apply { cancel() }
        assertThrows(CancellationException::class.java) { index.search("example", 100, cancelled) }
        assertThrows(CancellationException::class.java) { index.retrieve("example", 1..1, cancelled) }
    }

    @Test fun rankedResultsAreBoundedAndRestrictedToTheSelectedPages() {
        index.add(1, "hidden alpha beta")
        for (page in 2..30) index.add(page, "alpha on page $page\n\nrepeated alpha")
        index.add(31, "alpha beta result")
        index.add(32, "outside alpha beta")
        val matches = index.retrieve("How does alpha compare with beta?", 2..31, job)
        assertEquals(6, matches.size)
        assertEquals(IndexedPassage(31, "alpha beta result"), matches.first())
        assertTrue(matches.all { it.page in 2..31 })
        assertEquals(1, matches.count { it.text == "repeated alpha" })
        assertTrue(index.retrieve("no-match", 1..32, job).isEmpty())
        assertTrue(index.retrieve("what is the", 1..32, job).isEmpty())
    }

    @Test fun retrievesChineseAndWrappedWordsAndDoesNotSendWholePages() {
        index.add(1, "不相关的段落\n\n深度\n学习用于图像识别。")
        index.add(2, "An experi-\nment shows a reduction.\n\nNot part of the experiment.")
        assertEquals("深度学习用于图像识别。", index.retrieve("论文如何进行图像识别？", 1..2, job).first().text)
        val hits = index.retrieve("experiment", 2..2, job)
        assertEquals(2, hits.size)
        assertTrue(hits.first().text.contains("experi-ment"))
        assertTrue(index.retrieve("图像识别", 2..2, job).isEmpty())
    }

    @Test fun onlyUseKeywordsAndNeverInterpretQuestionTextAsFtsSyntax() {
        val prompt = (1..60).joinToString(" OR ") { "C$it:(token$it) **" }
        index.add(1, "Unique C2 token3")
        index.add(2, "unrelated")
        assertEquals(32, questionTerms(prompt).size)
        assertEquals(listOf(1), index.retrieve(prompt, 1..2, job).map { it.page })
    }

    @Test fun longParagraphsKeepMatchesAcrossChunkBoundariesWithoutSplittingSurrogates() {
        index.add(1, "x".repeat(1197) + "needle" + "a".repeat(1196) + "😀" + "needle")
        val matches = index.retrieve("needle", 1..1, job)
        assertTrue(matches.isNotEmpty())
        assertTrue(matches.all { it.text.contains("needle") && it.text.length <= 1200 &&
            !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate() })
    }

    @Test fun nestedSectionsStopAtNextSiblingOrAncestorAndIgnoreMissingDestinations() {
        val outline = PdfOutline(listOf(PdfChapter("Part", 0, 0), PdfChapter("A", 1, 1),
            PdfChapter("B", 2, 2), PdfChapter("Missing", null, 1), PdfChapter("Part", 6, 0),
            PdfChapter("Same page", 6, 0), PdfChapter("Invalid", 42, 0)))
        assertEquals(1..6, outline.chapterPages(0, 9))
        assertEquals(2..6, outline.chapterPages(1, 9))
        assertEquals(3..6, outline.chapterPages(2, 9))
        assertNull(outline.chapterPages(3, 9))
        assertEquals(7..7, outline.chapterPages(4, 9))
        assertEquals(7..9, outline.chapterPages(5, 9))
        assertNull(outline.chapterPages(6, 9))
    }

    @Test fun onlyReviewedTextIsSentAndItIsNotStoredInTheQuestion() {
        val preview = FullTextPreview("book", BookPane.TRANSLATED, 3..6, "version", "What is the result?",
            listOf(IndexedPassage(4, "excluded"), IndexedPassage(6, "chosen")), IndexCoverage(8, listOf(1)))
        val reviewed = preview.copy(passages = preview.passages.drop(1))
        val saved = reviewed.question()
        assertEquals("【全文提问 · 译文第 6 页】\nWhat is the result?", saved)
        val entries = listOf(AiHistoryEntry("user", "excluded", "a", "complete"),
            AiHistoryEntry("assistant", "old answer", "b", "complete"), AiHistoryEntry("user", saved, "c", "complete"))
        val request = buildAiHistory(entries, "c", null, reviewed.context(), onlyQuestion = saved).single()
        assertTrue(request.content.contains("【译文第 6 页】\n> chosen"))
        assertFalse(request.content.contains("excluded"))
        assertFalse(request.content.contains("old answer"))
        assertEquals(3, buildAiHistory(entries, "c", null).size)
        assertThrows(IllegalStateException::class.java) {
            buildAiHistory(entries, "c", null, reviewed.context(), onlyQuestion = "changed")
        }
        assertThrows(IllegalArgumentException::class.java) { reviewed.copy(passages = emptyList()).context() }
        assertThrows(IllegalArgumentException::class.java) { reviewed.copy(pages = 3..5).context() }
    }
}
