package com.retainpdf.android.data

import com.retainpdf.android.core.Json
import com.retainpdf.android.core.db.Sql
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class BookRow(
    val documentId: String,
    val title: String,
    val sourceFilename: String,
    val pageCount: Int,
    val bytes: Long,
    val activeJobId: String?,
    val readingStatus: String,
    val addedAt: String,
    val lastOpenedAt: String?,
    val updatedAt: String,
    val hasTranslation: Boolean,
    val jobStatus: String?,
    val collectionIds: List<String>,
)

data class JobRow(
    val jobId: String,
    val workflow: String,
    val status: String,
    val documentId: String?,
    val createdAt: String,
    val updatedAt: String,
    val finishedAt: String?,
    val error: String?,
)

data class CollectionRow(val collectionId: String, val name: String, val parentId: String?, val count: Int)

data class FavoriteRow(
    val favoriteId: String,
    val documentId: String,
    val jobId: String,
    val pageIdx: Int,
    val kind: String,
    val quoteText: String,
    val translatedQuoteText: String,
    val note: String,
    val createdAt: String,
    val bookTitle: String?,
)

data class GlossaryRow(
    val glossaryId: String,
    val name: String,
    val sourceLang: String,
    val targetLang: String,
    val enabled: Boolean,
    val entries: List<GlossaryEntry>,
    val updatedAt: String,
)

data class GlossaryEntry(val source: String, val target: String, val note: String)

data class ConversationRow(val conversationId: String, val title: String, val documentId: String?, val updatedAt: String)

data class MessageRow(val messageId: String, val seq: Int, val role: String, val content: String, val createdAt: String)

/** 书库读写。写入走业务表,触发器自动记 sync_dirty,同步时发出。 */
class Library(private val db: AppDatabase) {
    fun nowIso(): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC).format(Instant.now())

    fun buildId(): String {
        val ts = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
        val rand = java.security.SecureRandom().nextInt(0xFFFFFF + 1)
        return "%s-%06x".format(ts, rand)
    }

    private fun <T> read(block: (Sql) -> T): T = db.use(block)

    fun books(query: String? = null, readingStatus: String? = null, collectionId: String? = null): List<BookRow> = read { sql ->
        var where = "WHERE 1=1"
        val args = mutableListOf<Any?>()
        if (!query.isNullOrBlank()) {
            where += " AND (d.title LIKE ? OR d.source_filename LIKE ?)"
            args += "%$query%"
            args += "%$query%"
        }
        if (readingStatus != null) {
            where += " AND d.reading_status = ?"
            args += readingStatus
        }
        if (collectionId != null) {
            where += " AND EXISTS(SELECT 1 FROM collection_documents cd WHERE cd.document_id = d.document_id AND cd.collection_id = ?)"
            args += collectionId
        }
        val rows = sql.query(
            """
            SELECT d.document_id, d.title, d.source_filename, d.page_count, d.bytes, d.active_job_id,
                   d.reading_status, d.added_at, d.last_opened_at, d.updated_at,
                   EXISTS(SELECT 1 FROM jobs j WHERE j.document_id = d.document_id AND j.status_json = '"succeeded"' AND COALESCE(j.workflow,'') <> '"ocr"'),
                   (SELECT j.status_json FROM jobs j WHERE j.job_id = d.active_job_id)
            FROM documents d $where ORDER BY d.added_at DESC, d.document_id DESC
            """.trimIndent(),
            args,
        ).rows
        val memberships = sql.query("SELECT collection_id, document_id FROM collection_documents").rows
            .groupBy({ it[1] as String }, { it[0] as String })
        rows.map { row ->
            BookRow(
                documentId = row[0] as String,
                title = row[1] as String,
                sourceFilename = row[2] as String,
                pageCount = (row[3] as Number).toInt(),
                bytes = (row[4] as Number).toLong(),
                activeJobId = row[5] as? String,
                readingStatus = row[6] as String,
                addedAt = row[7] as String,
                lastOpenedAt = row[8] as? String,
                updatedAt = row[9] as String,
                hasTranslation = (row[10] as Number).toLong() != 0L,
                jobStatus = (row[11] as? String)?.let { parseStatus(it) },
                collectionIds = memberships[row[0]] ?: emptyList(),
            )
        }
    }

    fun book(documentId: String): BookRow? = books().firstOrNull { it.documentId == documentId }

    private fun parseStatus(statusJson: String): String = try {
        JSONObject("{\"s\":$statusJson}").getString("s")
    } catch (e: Exception) {
        statusJson.trim('"')
    }

    fun jobsFor(documentId: String): List<JobRow> = read { sql ->
        sql.query(
            "SELECT job_id, workflow, status_json, document_id, created_at, updated_at, finished_at, error FROM jobs WHERE document_id = ? ORDER BY created_at DESC",
            listOf(documentId),
        ).rows.map { row ->
            JobRow(
                jobId = row[0] as String,
                workflow = parseStatus(row[1] as String),
                status = parseStatus(row[2] as String),
                documentId = row[3] as? String,
                createdAt = row[4] as String,
                updatedAt = row[5] as String,
                finishedAt = row[6] as? String,
                error = row[7] as? String,
            )
        }
    }

    /** 这本书可阅读的译文任务:成功的非纯 OCR 任务,新的在前。 */
    fun translatedJobs(documentId: String): List<JobRow> =
        jobsFor(documentId).filter { it.status == "succeeded" && it.workflow != "ocr" }

    fun sourcePdf(book: BookRow): File? = read { sql ->
        val stored = sql.query(
            "SELECT stored_path FROM uploads WHERE content_hash = ? ORDER BY uploaded_at DESC LIMIT 1",
            listOf(book.documentId),
        ).rows.firstOrNull()?.get(0) as? String ?: return@read null
        resolveDataPath(stored)
    }

    fun resolveDataPath(stored: String): File? {
        val stripped = stored.removePrefix("{{data_root}}").trimStart('/')
        val file = File(stripped)
        val absolute = if (file.isAbsolute) file else File(db.dataRoot, stripped)
        return absolute.takeIf { it.isFile }
    }

    /** 任务的译文 PDF:产物登记 translated_pdf,或 artifacts_json.output_pdf。 */
    fun translatedPdf(jobId: String): File? = read { sql ->
        val registered = sql.query(
            "SELECT relative_path FROM job_artifact_entries WHERE job_id = ? AND artifact_key = 'translated_pdf' AND ready = 1",
            listOf(jobId),
        ).rows.firstOrNull()?.get(0) as? String
        registered?.let { resolveDataPath(it) }?.let { return@read it }
        val artifactsJson = sql.query(
            "SELECT artifacts_json FROM artifacts WHERE job_id = ?",
            listOf(jobId),
        ).rows.firstOrNull()?.get(0) as? String
        if (artifactsJson != null) {
            try {
                val obj = JSONObject(artifactsJson)
                for (key in listOf("output_pdf", "previous_output_pdf")) {
                    val path = obj.optString(key, "")
                    if (path.isNotEmpty()) {
                        resolveDataPath(path)?.let { return@read it }
                    }
                }
            } catch (e: Exception) {
            }
        }
        null
    }

    /** 封面/缩略图:documents/<id>/thumbnail.jpg 或 cover.jpg。 */
    fun thumbnail(documentId: String): File? {
        val dir = File(File(db.dataRoot, "documents"), documentId)
        return listOf("thumbnail.jpg", "cover.jpg").map { File(dir, it) }.firstOrNull { it.isFile }
    }

    fun updateTitle(documentId: String, title: String) {
        val now = nowIso()
        db.use { sql ->
            sql.transaction {
                sql.exec(
                    "UPDATE documents SET title = ?, updated_at = ? WHERE document_id = ?",
                    listOf(title, now, documentId),
                )
                sql.exec(
                    """
                    INSERT INTO document_title_state(document_id, source, locked, suggestion_id, updated_at)
                    VALUES(?, 'user', 1, NULL, ?)
                    ON CONFLICT(document_id) DO UPDATE SET source='user', locked=1, suggestion_id=NULL, updated_at=excluded.updated_at
                    """.trimIndent(),
                    listOf(documentId, now),
                )
            }
        }
    }

    fun updateReadingStatus(documentId: String, status: String) {
        require(status in setOf("unread", "reading", "done"))
        db.use { sql ->
            sql.exec(
                "UPDATE documents SET reading_status = ?, updated_at = ? WHERE document_id = ?",
                listOf(status, nowIso(), documentId),
            )
        }
    }

    fun touchOpened(documentId: String) {
        val now = nowIso()
        db.use { sql ->
            sql.exec(
                "UPDATE documents SET last_opened_at = ?, updated_at = ? WHERE document_id = ?",
                listOf(now, now, documentId),
            )
        }
    }

    /** 导入本地 PDF:与电脑版相同的编号规则(document_id = 内容 sha256)。 */
    fun importPdf(source: File, filename: String, pageCount: Int): String {
        val bytes = source.readBytes()
        val hash = Json.sha256Hex(bytes)
        val now = nowIso()
        val title = filename.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { filename }
        db.use { sql ->
            sql.transaction {
                val existing = sql.query(
                    "SELECT document_id FROM documents WHERE document_id = ?", listOf(hash),
                ).rows.isNotEmpty()
                if (!existing) {
                    val uploadId = buildId()
                    val relative = "uploads/$uploadId/$filename"
                    val target = File(db.dataRoot, relative)
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                    sql.exec(
                        "INSERT INTO uploads(upload_id, filename, stored_path, bytes, page_count, uploaded_at, developer_mode, content_hash) VALUES(?, ?, ?, ?, ?, ?, 0, ?)",
                        listOf(uploadId, filename, relative, bytes.size.toLong(), pageCount, now, hash),
                    )
                    sql.exec(
                        "INSERT INTO documents(document_id, title, source_filename, page_count, bytes, added_at, updated_at) VALUES(?, ?, ?, ?, ?, ?, ?)",
                        listOf(hash, title, filename, pageCount, bytes.size.toLong(), now, now),
                    )
                }
            }
        }
        return hash
    }

    /** 删除书:任务、上传、收藏、目录一起清(触发器记删除,同步给其它设备)。 */
    fun deleteBook(documentId: String) {
        val jobIds = jobsFor(documentId).map { it.jobId }
        val uploadIds = read { sql ->
            sql.query("SELECT upload_id FROM uploads WHERE content_hash = ?", listOf(documentId))
                .rows.map { it[0] as String }
        }
        db.use { sql ->
            sql.transaction {
                for (jobId in jobIds) {
                    sql.exec("DELETE FROM favorites WHERE job_id = ?", listOf(jobId))
                    sql.exec("DELETE FROM jobs WHERE job_id = ?", listOf(jobId))
                }
                for (uploadId in uploadIds) {
                    sql.exec("DELETE FROM uploads WHERE upload_id = ?", listOf(uploadId))
                }
                sql.exec("DELETE FROM documents WHERE document_id = ?", listOf(documentId))
            }
        }
        for (jobId in jobIds) File(File(db.dataRoot, "jobs"), jobId).deleteRecursively()
        for (uploadId in uploadIds) File(File(db.dataRoot, "uploads"), uploadId).deleteRecursively()
        File(File(db.dataRoot, "documents"), documentId).deleteRecursively()
    }

    // ---------------------------------------------------------------- 合集

    fun collections(): List<CollectionRow> = read { sql ->
        sql.query(
            """
            SELECT c.collection_id, c.name, c.parent_id,
                   (SELECT COUNT(*) FROM collection_documents cd WHERE cd.collection_id = c.collection_id)
            FROM collections c ORDER BY c.sort_order, c.created_at
            """.trimIndent(),
        ).rows.map { CollectionRow(it[0] as String, it[1] as String, it[2] as? String, (it[3] as Number).toInt()) }
    }

    fun createCollection(name: String): String {
        val id = "col-${buildId()}"
        db.use { sql ->
            sql.exec(
                "INSERT INTO collections(collection_id, name, sort_order, created_at) VALUES(?, ?, 0, ?)",
                listOf(id, name, nowIso()),
            )
        }
        return id
    }

    fun renameCollection(collectionId: String, name: String) {
        db.use { sql -> sql.exec("UPDATE collections SET name = ? WHERE collection_id = ?", listOf(name, collectionId)) }
    }

    fun deleteCollection(collectionId: String) {
        db.use { sql -> sql.exec("DELETE FROM collections WHERE collection_id = ?", listOf(collectionId)) }
    }

    fun setMembership(collectionId: String, documentId: String, member: Boolean) {
        db.use { sql ->
            if (member) {
                sql.exec(
                    "INSERT OR IGNORE INTO collection_documents(collection_id, document_id, added_at) VALUES(?, ?, ?)",
                    listOf(collectionId, documentId, nowIso()),
                )
            } else {
                sql.exec(
                    "DELETE FROM collection_documents WHERE collection_id = ? AND document_id = ?",
                    listOf(collectionId, documentId),
                )
            }
        }
    }

    // ---------------------------------------------------------------- 收藏

    fun favorites(documentId: String? = null): List<FavoriteRow> = read { sql ->
        val where = if (documentId != null) "WHERE f.document_id = ?" else ""
        val args = if (documentId != null) listOf(documentId) else emptyList()
        sql.query(
            """
            SELECT f.favorite_id, f.document_id, f.job_id, f.page_idx, f.kind, f.quote_text,
                   f.translated_quote_text, f.note, f.created_at, d.title
            FROM favorites f LEFT JOIN documents d ON d.document_id = f.document_id
            $where ORDER BY f.created_at DESC
            """.trimIndent(),
            args,
        ).rows.map { row ->
            FavoriteRow(
                row[0] as String, row[1] as String, row[2] as String, (row[3] as Number).toInt(),
                row[4] as String, row[5] as String, row[6] as String, row[7] as String,
                row[8] as String, row[9] as? String,
            )
        }
    }

    fun addFavorite(
        documentId: String, jobId: String, pageIdx: Int, quote: String, translated: String, kind: String = "sentence",
    ): String {
        val id = "fav-${buildId()}"
        val now = nowIso()
        db.use { sql ->
            sql.exec(
                """
                INSERT INTO favorites(favorite_id, document_id, job_id, page_idx, block_id, kind, quote_text, translated_quote_text, note, created_at, updated_at)
                VALUES(?, ?, ?, ?, '', ?, ?, ?, '', ?, ?)
                """.trimIndent(),
                listOf(id, documentId, jobId, pageIdx, kind, quote, translated, now, now),
            )
        }
        return id
    }

    fun updateFavoriteNote(favoriteId: String, note: String) {
        db.use { sql ->
            sql.exec(
                "UPDATE favorites SET note = ?, updated_at = ? WHERE favorite_id = ?",
                listOf(note, nowIso(), favoriteId),
            )
        }
    }

    fun deleteFavorite(favoriteId: String) {
        db.use { sql -> sql.exec("DELETE FROM favorites WHERE favorite_id = ?", listOf(favoriteId)) }
    }

    // ---------------------------------------------------------------- 术语表

    fun glossaries(): List<GlossaryRow> = read { sql ->
        sql.query(
            "SELECT glossary_id, name, source_lang, target_lang, enabled, entries_json, updated_at FROM glossaries ORDER BY updated_at DESC",
        ).rows.map { row ->
            val entries = mutableListOf<GlossaryEntry>()
            try {
                val arr = JSONArray(row[5] as String)
                for (index in 0 until arr.length()) {
                    val entry = arr.getJSONObject(index)
                    entries += GlossaryEntry(
                        entry.optString("source", ""), entry.optString("target", ""), entry.optString("note", ""),
                    )
                }
            } catch (e: Exception) {
            }
            GlossaryRow(
                row[0] as String, row[1] as String, row[2] as String, row[3] as String,
                (row[4] as Number).toLong() != 0L, entries, row[6] as String,
            )
        }
    }

    fun saveGlossary(glossaryId: String?, name: String, sourceLang: String, targetLang: String, enabled: Boolean, entries: List<GlossaryEntry>): String {
        val id = glossaryId ?: "glossary-${buildId()}"
        val now = nowIso()
        val entriesJson = JSONArray().apply {
            entries.forEach { entry ->
                put(
                    JSONObject().put("source", entry.source).put("target", entry.target).put("note", entry.note)
                        .put("level", "").put("match_mode", "").put("context", ""),
                )
            }
        }.toString()
        db.use { sql ->
            if (glossaryId == null) {
                sql.exec(
                    "INSERT INTO glossaries(glossary_id, name, description, source_lang, target_lang, enabled, entries_json, created_at, updated_at) VALUES(?, ?, '', ?, ?, ?, ?, ?, ?)",
                    listOf(id, name, sourceLang, targetLang, if (enabled) 1L else 0L, entriesJson, now, now),
                )
            } else {
                sql.exec(
                    "UPDATE glossaries SET name = ?, source_lang = ?, target_lang = ?, enabled = ?, entries_json = ?, updated_at = ? WHERE glossary_id = ?",
                    listOf(name, sourceLang, targetLang, if (enabled) 1L else 0L, entriesJson, now, id),
                )
            }
        }
        return id
    }

    fun deleteGlossary(glossaryId: String) {
        db.use { sql -> sql.exec("DELETE FROM glossaries WHERE glossary_id = ?", listOf(glossaryId)) }
    }

    // ---------------------------------------------------------------- AI 对话(只读展示,同步自电脑版)

    fun conversations(): List<ConversationRow> = read { sql ->
        sql.query(
            "SELECT conversation_id, title, document_id, updated_at FROM ai_conversations ORDER BY updated_at DESC",
        ).rows.map { ConversationRow(it[0] as String, it[1] as String, it[2] as? String, it[3] as String) }
    }

    fun messages(conversationId: String): List<MessageRow> = read { sql ->
        sql.query(
            "SELECT message_id, seq, role, content, created_at FROM ai_messages WHERE conversation_id = ? ORDER BY seq",
            listOf(conversationId),
        ).rows.map { MessageRow(it[0] as String, (it[1] as Number).toInt(), it[2] as String, it[3] as String, it[4] as String) }
    }
}
