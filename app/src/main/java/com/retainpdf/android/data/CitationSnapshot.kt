package com.retainpdf.android.data

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 一次全文请求只涉及一篇论文的一个栏位。页码从 1 开始。 */
internal data class CitationEvidence(val page: Int, val text: String)

internal data class CitationSnapshot(
    val documentId: String,
    val pane: BookPane,
    val version: String,
    val passages: List<CitationEvidence>,
    val conversationId: String,
    val questionMessageId: String,
    val answerMessageId: String,
    val questionHash: String,
    val answerHash: String,
) {
    init {
        require(listOf(documentId, version, conversationId, questionMessageId, answerMessageId,
            questionHash, answerHash).none { it.isBlank() })
        require(passages.isNotEmpty() && passages.all { it.page > 0 && it.text.isNotBlank() })
    }

    fun matches(chat: ConversationRow, question: MessageRow?, answer: MessageRow): Boolean =
        chat.documentId == documentId && chat.conversationId == conversationId &&
            question?.messageId == questionMessageId && question.role == "user" && question.status == "complete" &&
            answer.messageId == answerMessageId && answer.role == "assistant" && answer.status == "complete" &&
            Json.sha256Hex(question.content) == questionHash && Json.sha256Hex(answer.content) == answerHash

    fun canLocate(target: BookPane, page: Int, diskVersion: String, pageCount: Int): Boolean =
        pane == target && diskVersion == version && page in 1..pageCount && passages.any { it.page == page }
}

internal data class CitationReference(val pane: BookPane, val page: Int, val evidence: List<CitationEvidence>) {
    val label get() = "${pane.label}第 $page 页"
}

private val citationPattern = Regex("【(原文|译文)第\\s*(\\d{1,9})\\s*页】")

/** 引用只精确到页。同页的所有已发片段都要展示，不能推断模型依据了哪一句。 */
internal fun CitationSnapshot.audit(answer: String): List<CitationReference> =
    citationPattern.findAll(answer).map { match ->
        val pane = BookPane.entries.first { it.label == match.groupValues[1] }
        val page = match.groupValues[2].toInt()
        CitationReference(pane, page, passages.filter { pane == this.pane && it.page == page })
    }.distinctBy { it.pane to it.page }.toList()

/** 仅存于应用缓存。缺失、旧版、损坏或键不匹配都按没有证据处理。 */
internal class CitationStore(cacheDir: File) {
    private val dir = File(cacheDir, "citations")
    private fun path(id: String) = File(dir, "${Json.sha256Hex(id)}.json")

    @Synchronized
    fun save(snapshot: CitationSnapshot) {
        dir.mkdirs()
        val json = JSONObject().put("document_id", snapshot.documentId).put("pane", snapshot.pane.value)
            .put("version", snapshot.version).put("conversation_id", snapshot.conversationId)
            .put("question_message_id", snapshot.questionMessageId).put("answer_message_id", snapshot.answerMessageId)
            .put("question_hash", snapshot.questionHash).put("answer_hash", snapshot.answerHash)
            .put("passages", JSONArray().apply {
                snapshot.passages.forEach { put(JSONObject().put("page", it.page).put("text", it.text)) }
            })
        // 损坏的缓存即使仍可解析，也不能把旧回答引到另一页。
        json.put("checksum", Json.sha256Hex(Json.canonical(json)))
        val temp = File.createTempFile("citation-", ".tmp", dir)
        try {
            temp.writeText(json.toString())
            check(temp.renameTo(path(snapshot.answerMessageId)))
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun read(answerMessageId: String): CitationSnapshot? = runCatching {
        val file = path(answerMessageId)
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        val checksum = json.remove("checksum") as? String ?: return null
        check(checksum == Json.sha256Hex(Json.canonical(json)))
        check(json.getString("answer_message_id") == answerMessageId)
        val pane = BookPane.entries.single { it.value == json.getString("pane") }
        val values = json.getJSONArray("passages")
        CitationSnapshot(json.getString("document_id"), pane, json.getString("version"),
            List(values.length()) { index ->
                val item = values.getJSONObject(index)
                CitationEvidence(item.getInt("page"), item.getString("text"))
            }, json.getString("conversation_id"), json.getString("question_message_id"), answerMessageId,
            json.getString("question_hash"), json.getString("answer_hash"))
    }.getOrNull()

    @Synchronized
    private fun removeWhere(key: String, id: String) {
        for (file in dir.listFiles().orEmpty()) {
            if (runCatching { JSONObject(file.readText()).optString(key) == id }.getOrDefault(false)) file.delete()
        }
    }

    fun removeDocument(documentId: String) = removeWhere("document_id", documentId)
    fun removeConversation(conversationId: String) = removeWhere("conversation_id", conversationId)

    @Synchronized fun clear(): Boolean {
        val files = dir.listFiles() ?: return !dir.exists()
        return files.map { it.delete() || !it.exists() }.all { it }
    }
}
