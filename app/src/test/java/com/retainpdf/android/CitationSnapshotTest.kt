package com.retainpdf.android

import com.retainpdf.android.data.*
import com.retainpdf.android.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CitationSnapshotTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = BookPane.SOURCE
    private val conversation = ConversationRow("chat", "title", "book", "", "open")
    private val preview = FullTextPreview("book", source, 1..8, "v1", "question", listOf(
        IndexedPassage(2, "first"), IndexedPassage(2, "removed"), IndexedPassage(5, "last"),
        IndexedPassage(2, "second"),
    ), IndexCoverage(8, emptyList()))
    private val reviewed = preview.copy(passages = preview.passages.filterNot { it.text == "removed" })
    private val question = MessageRow("q", 1, "user", reviewed.question(), "")
    private val answer = MessageRow("a", 4, "assistant", "【原文第 2 页】【原文第3页】【译文第2页】【原文第5页】【原文第2页】", "")
    private val snapshot = reviewed.snapshot("chat", AiAnswerSaved("q", "a", answer.content))

    @Test fun mapsOnlyRetainedPassagesIncludingAllOnOnePage() {
        val refs = snapshot.audit(answer.content)
        assertEquals(listOf(source to 2, source to 3, BookPane.TRANSLATED to 2, source to 5),
            refs.map { it.pane to it.page })
        assertEquals(listOf("first", "second"), refs[0].evidence.map { it.text })
        assertTrue(refs[1].evidence.isEmpty() && refs[2].evidence.isEmpty())
        assertEquals("last", refs[3].evidence.single().text)
        assertFalse(reviewed.context().contains("removed"))
        assertTrue(snapshot.passages.all { reviewed.context().contains("> " + it.text) })
        assertTrue(snapshot.audit("第 2 页【其他论文原文第2页】").isEmpty())
    }

    @Test fun checksBothMessagesByIdEvenWhenNotAdjacent() {
        assertTrue(snapshot.matches(conversation, question, answer))
        assertFalse(snapshot.matches(conversation.copy(documentId = "other"), question, answer))
        assertFalse(snapshot.matches(conversation.copy(conversationId = "other"), question, answer))
        assertFalse(snapshot.matches(conversation, null, answer))
        assertFalse(snapshot.matches(conversation, question.copy(messageId = "other"), answer))
        assertFalse(snapshot.matches(conversation, question.copy(content = "changed"), answer))
        assertFalse(snapshot.matches(conversation, question, answer.copy(messageId = "other")))
        assertFalse(snapshot.matches(conversation, question, answer.copy(content = "changed【原文第2页】")))
    }

    @Test fun rejectsCancelledFailedAndUnfinishedMessages() {
        for (status in listOf("cancelled", "failed", "streaming")) {
            assertFalse(snapshot.matches(conversation, question.copy(status = status), answer))
            assertFalse(snapshot.matches(conversation, question, answer.copy(status = status)))
        }
        assertFalse(snapshot.matches(conversation, question, answer.copy(role = "user")))
    }

    @Test fun onlyActualPagesFromSameFileAndPaneCanOpen() {
        assertTrue(snapshot.canLocate(source, 5, "v1", 5))
        assertFalse(snapshot.canLocate(source, 5, "v2", 5))
        assertFalse(snapshot.canLocate(source, 5, "v1", 4))
        assertFalse(snapshot.canLocate(source, 3, "v1", 8))
        assertFalse(snapshot.canLocate(BookPane.TRANSLATED, 2, "v1", 8))
    }

    @Test fun localCacheChecksKeyAndCorruptOrMissingData() {
        val store = CitationStore(folder.root)
        assertNull(store.read("a"))
        store.save(snapshot)
        assertEquals(snapshot, CitationStore(folder.root).read("a"))
        val file = folder.root.resolve("citations").listFiles()!!.single()
        val json = JSONObject(file.readText())
        for ((key, value) in listOf("answer_message_id" to "other", "pane" to "unknown")) {
            file.writeText(JSONObject(json.toString()).put(key, value).toString())
            assertNull(store.read("a"))
        }
        json.getJSONArray("passages").getJSONObject(0).put("page", 8)
        file.writeText(json.toString())
        assertNull(store.read("a"))
        file.writeText("{")
        assertNull(store.read("a"))
        assertTrue(store.clear())
        assertFalse(file.exists())
    }

    @Test fun clearingOneConversationOrBookLeavesOtherAnswers() {
        val store = CitationStore(folder.root)
        store.save(snapshot)
        val next = snapshot.copy(answerMessageId = "b", conversationId = "another")
        store.save(next)
        store.save(next.copy(answerMessageId = "c", documentId = "book2"))
        store.removeConversation("chat")
        assertNull(store.read("a"))
        assertEquals(next, store.read("b"))
        store.removeDocument("book")
        assertNull(store.read("b"))
        assertNotNull(store.read("c"))
        assertTrue(store.clear())
        assertNull(store.read("c"))
    }

    @Test fun notesUseReviewedPagesAndRequireAllFiveSections() {
        val note = reviewed.copy(prompt = READING_NOTE_PROMPT)
        assertEquals(reviewed.context(), note.context())
        assertTrue(note.question().startsWith("【全文提问 · 原文第 2、5 页】"))
        assertFalse(note.question().contains("first"))
        val body = "## 研究问题\n为何\n## 方法\n对照\n## 实验\n未提供\n## 结论\n有限\n## 局限\n缺乏数据"
        assertTrue(isReadingNote(body))
        assertTrue(isReadingNote(body.replace("对照", "方法描述").replace("为何", "研究问题尚不明确")))
        assertFalse(isReadingNote(body.substringBefore("## 局限")))
        assertFalse(isReadingNote("研究问题、方法、实验、结论和局限"))
        assertFalse(isReadingNote(body.substringBefore("缺乏数据")))
    }
}
