package com.retainpdf.android.data

import com.retainpdf.android.core.sync.SyncFiles
import com.retainpdf.android.core.db.Sql
import java.io.File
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

enum class BookPane(val value: String, val label: String) {
    SOURCE("source", "原文"), TRANSLATED("translated", "译文");

    companion object {
        // 同步文件夹可能来自较旧版本或第三方写入，未知值按译文处理以免书架整个崩溃。
        fun fromValue(value: Any?): BookPane = entries.firstOrNull { it.value == value?.toString() } ?: TRANSLATED
    }
}

/** 阅读页的笔记(旧版的「收藏」升级成笔记,和电脑版一样进多设备同步)。 */
data class FavoriteRow(
    val favoriteId: String,
    val documentId: String,
    val pageIdx: Int,
    val pane: BookPane,
    val quoteText: String,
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
    val editable: Boolean,
)

data class ConversationRow(
    val conversationId: String,
    val title: String,
    val documentId: String?,
    val updatedAt: String,
    val status: String,
)

data class MessageRow(
    val messageId: String,
    val seq: Int,
    val role: String,
    val content: String,
    val createdAt: String,
    val status: String = "complete",
    val error: String? = null,
)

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

    fun books(query: String? = null, readingStatus: String? = null, collectionId: String? = null, documentId: String? = null): List<BookRow> = read { sql ->
        var where = "WHERE i.item_type NOT IN ('note', 'annotation') AND i.deleted_at IS NULL AND f.file_id IS NOT NULL"
        val args = mutableListOf<Any?>()
        if (documentId != null) {
            where += " AND i.item_id = ?"
            args += documentId
        }
        if (!query.isNullOrBlank()) {
            where += " AND (r.title LIKE ? OR f.source_filename LIKE ?)"
            args += "%$query%"
            args += "%$query%"
        }
        if (readingStatus != null) {
            where += " AND f.reading_status = ?"
            args += readingStatus
        }
        if (collectionId != null) {
            where += " AND EXISTS(SELECT 1 FROM collection_items ci WHERE ci.item_id = i.item_id AND ci.collection_id = ?)"
            args += collectionId
        }
        val rows = sql.query(
            """
            SELECT i.item_id, COALESCE(r.title, ''), f.source_filename, f.page_count, f.bytes, f.active_job_id,
                   f.reading_status, f.added_at, f.last_opened_at, f.updated_at,
                   EXISTS(SELECT 1 FROM jobs j WHERE j.document_id = f.file_id AND j.status = 'succeeded' AND j.workflow <> 'ocr'),
                   (SELECT j.status FROM jobs j WHERE j.job_id = f.active_job_id)
            FROM library_items i
            JOIN item_files f ON f.item_id = i.item_id
            LEFT JOIN item_references r ON r.item_id = i.item_id
            $where ORDER BY f.added_at DESC, i.item_id DESC
            """.trimIndent(),
            args,
        ).rows
        val memberships = if (documentId == null) {
            sql.query("SELECT collection_id, item_id FROM collection_items")
        } else {
            sql.query("SELECT collection_id, item_id FROM collection_items WHERE item_id = ?", listOf(documentId))
        }.rows.groupBy({ it[1] as String }, { it[0] as String })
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
                jobStatus = row[11] as? String,
                collectionIds = memberships[row[0]] ?: emptyList(),
            )
        }
    }

    fun book(documentId: String): BookRow? = books(documentId = documentId).firstOrNull()

    fun jobsFor(documentId: String): List<JobRow> = read { sql ->
        sql.query(
            "SELECT job_id, workflow, status, document_id, created_at, updated_at, finished_at, error FROM jobs WHERE document_id = ? ORDER BY created_at DESC",
            listOf(documentId),
        ).rows.map { row ->
            JobRow(
                jobId = row[0] as String,
                workflow = row[1] as String,
                status = row[2] as String,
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
        sql.query(
            "SELECT stored_path FROM uploads WHERE content_hash = ? ORDER BY uploaded_at DESC",
            listOf(book.documentId),
        ).rows.firstNotNullOfOrNull { resolveDataPath(it[0] as String) }
    }

    private fun resolveDataPath(stored: String): File? =
        SyncFiles.resolveStored(db.dataRoot, stored)?.takeIf { it.isFile }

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
                val obj = org.json.JSONObject(artifactsJson)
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
                    "UPDATE item_references SET title = ?, title_source = 'user', title_locked = 1, title_suggestion_id = NULL WHERE item_id = ?",
                    listOf(title, documentId),
                )
                sql.exec("UPDATE library_items SET updated_at = ? WHERE item_id = ?", listOf(now, documentId))
            }
        }
    }

    fun updateReadingStatus(documentId: String, status: String) {
        require(status in setOf("unread", "reading", "done"))
        db.use { sql ->
            sql.exec(
                "UPDATE item_files SET reading_status = ?, updated_at = ? WHERE file_id = ?",
                listOf(status, nowIso(), documentId),
            )
        }
    }

    fun touchOpened(documentId: String) {
        val now = nowIso()
        db.use { sql ->
            sql.exec(
                """UPDATE item_files SET last_opened_at = ?, updated_at = ?,
                   reading_status = CASE WHEN reading_status = 'unread' THEN 'reading' ELSE reading_status END
                   WHERE file_id = ?""",
                listOf(now, now, documentId),
            )
        }
    }

    /** 导入本地 PDF:与电脑版相同的编号规则(条目编号 = 内容 sha256)。 */
    fun importPdf(tempFile: File, filename: String, pageCount: Int): String {
        require(pageCount > 0) { "PDF 没有可读页面" }
        val hash = SyncFiles.sha256File(tempFile)
        val bytes = tempFile.length()
        val now = nowIso()
        val title = filename.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { filename }
        var pending: File? = null
        try {
            db.use { sql ->
                sql.transaction {
                    val existing = sql.query(
                        "SELECT item_id FROM library_items WHERE item_id = ?", listOf(hash),
                    ).rows.isNotEmpty()
                    if (!existing) {
                        val uploadId = buildId()
                        val relative = "uploads/$uploadId/book.pdf"
                        val target = File(db.dataRoot, relative)
                        // 文件选择器提供的名称只用于显示，磁盘路径始终由本机生成。
                        check(target.parentFile?.mkdirs() == true) { "无法创建导入目录" }
                        pending = target
                        if (!tempFile.renameTo(target)) tempFile.copyTo(target)
                        sql.exec(
                            "INSERT INTO uploads(upload_id, filename, stored_path, bytes, page_count, uploaded_at, developer_mode, content_hash) VALUES(?, ?, ?, ?, ?, ?, 0, ?)",
                            listOf(uploadId, filename, relative, bytes, pageCount, now, hash),
                        )
                        sql.exec(
                            "INSERT INTO library_items(item_id, item_type, created_at, updated_at) VALUES(?, 'reference', ?, ?)",
                            listOf(hash, now, now),
                        )
                        sql.exec(
                            "INSERT INTO item_references(item_id, title) VALUES(?, ?)",
                            listOf(hash, title),
                        )
                        sql.exec(
                            "INSERT INTO item_files(file_id, source_filename, page_count, bytes, added_at, updated_at, item_id) VALUES(?, ?, ?, ?, ?, ?, ?)",
                            listOf(hash, filename, pageCount, bytes, now, now, hash),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            pending?.let { it.delete(); it.parentFile?.delete() }
            throw e
        }
        return hash
    }

    /** 删除书:任务、上传、目录一起清(触发器记删除,同步给其它设备)。 */
    fun deleteBook(documentId: String) {
        val jobIds = jobsFor(documentId).map { it.jobId }
        val uploadIds = read { sql ->
            sql.query("SELECT upload_id FROM uploads WHERE content_hash = ?", listOf(documentId))
                .rows.map { it[0] as String }
        }
        db.use { sql ->
            sql.transaction {
                for (jobId in jobIds) {
                    sql.exec("DELETE FROM jobs WHERE job_id = ?", listOf(jobId))
                }
                for (uploadId in uploadIds) {
                    sql.exec("DELETE FROM uploads WHERE upload_id = ?", listOf(uploadId))
                }
                sql.exec("DELETE FROM library_items WHERE item_id = ?", listOf(documentId))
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
                   (SELECT COUNT(*) FROM collection_items ci JOIN library_items i ON i.item_id = ci.item_id
                     WHERE ci.collection_id = c.collection_id AND i.item_type NOT IN ('note', 'annotation') AND i.deleted_at IS NULL)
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
                    "INSERT OR IGNORE INTO collection_items(collection_id, item_id, added_at) VALUES(?, ?, ?)",
                    listOf(collectionId, documentId, nowIso()),
                )
            } else {
                sql.exec(
                    "DELETE FROM collection_items WHERE collection_id = ? AND item_id = ?",
                    listOf(collectionId, documentId),
                )
            }
        }
    }

    // ---------------------------------------------------------------- 笔记(收藏)

    fun favorites(documentId: String? = null): List<FavoriteRow> = read { sql ->
        val where = if (documentId != null) "AND n.file_id = ?" else ""
        val args = if (documentId != null) listOf(documentId) else emptyList()
        sql.query(
            """
            SELECT n.item_id, n.file_id, n.page, n.quote_exact, n.body, i.created_at, r.title, n.pane
            FROM item_notes n
            JOIN library_items i ON i.item_id = n.item_id
            LEFT JOIN item_references r ON r.item_id = n.file_id
            WHERE i.deleted_at IS NULL $where ORDER BY i.created_at DESC
            """.trimIndent(),
            args,
        ).rows.map { row ->
            FavoriteRow(
                row[0] as String, row[1] as String, (row[2] as Number).toInt() - 1,
                BookPane.fromValue(row[7]),
                row[3] as String, row[4] as String, row[5] as String, row[6] as? String,
            )
        }
    }

    fun addFavorite(documentId: String, pageIdx: Int, pane: BookPane, quote: String, note: String): String {
        val id = "note-${buildId()}"
        val now = nowIso()
        db.use { sql ->
            sql.transaction {
                sql.exec(
                    "INSERT INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at) VALUES(?, 'note', ?, ?, ?)",
                    listOf(id, documentId, now, now),
                )
                sql.exec(
                    """
                    INSERT INTO item_notes(item_id, file_id, pane, page, quote_exact, body)
                    VALUES(?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    listOf(id, documentId, pane.value, pageIdx + 1, quote, note),
                )
            }
        }
        return id
    }

    fun updateFavoriteNote(favoriteId: String, note: String) {
        val now = nowIso()
        db.use { sql ->
            sql.transaction {
                sql.exec("UPDATE item_notes SET body = ? WHERE item_id = ?", listOf(note, favoriteId))
                sql.exec("UPDATE library_items SET updated_at = ? WHERE item_id = ?", listOf(now, favoriteId))
            }
        }
    }

    /** 删是进回收站(和电脑版一样):列表不再出现,别的设备同步这个删除。 */
    fun deleteFavorite(favoriteId: String) {
        val now = nowIso()
        db.use { sql ->
            sql.exec("UPDATE library_items SET deleted_at = ?, updated_at = ? WHERE item_id = ?", listOf(now, now, favoriteId))
        }
    }

    // ---------------------------------------------------------------- 术语表

    fun glossaries(): List<GlossaryRow> = read { sql ->
        sql.query(
            "SELECT glossary_id, name, source_lang, target_lang, enabled, entries_json, updated_at FROM glossaries ORDER BY updated_at DESC",
        ).rows.map { row ->
            val entries = GlossaryEntry.decode(row[5] as String)
            GlossaryRow(
                row[0] as String, row[1] as String, row[2] as String, row[3] as String,
                (row[4] as Number).toLong() != 0L, entries.orEmpty(), row[6] as String, editable = entries != null,
            )
        }
    }

    fun saveGlossary(glossaryId: String?, name: String, sourceLang: String, targetLang: String, enabled: Boolean, entries: List<GlossaryEntry>): String {
        val id = glossaryId ?: "glossary-${buildId()}"
        val now = nowIso()
        val entriesJson = GlossaryEntry.encode(entries)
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
            """
            SELECT conversation_id, title, document_id, updated_at, status FROM ask_conversations
            WHERE kind = 'main' ORDER BY (status = 'open') DESC, updated_at DESC
            """.trimIndent(),
        ).rows.map { ConversationRow(it[0] as String, it[1] as String, it[2] as? String, it[3] as String, it[4] as String) }
    }

    fun messages(conversationId: String): List<MessageRow> = read { sql ->
        sql.query(
            "SELECT message_id, seq, role, text, created_at, status, error_json FROM ask_conversation_messages WHERE conversation_id = ? AND superseded_at IS NULL ORDER BY seq",
            listOf(conversationId),
        ).rows.map {
            MessageRow(
                it[0] as String, (it[1] as Number).toInt(), it[2] as String, it[3] as String, it[4] as String,
                it[5] as String,
                (it[6] as? String)?.let { raw -> runCatching { org.json.JSONObject(raw).optString("message") }.getOrNull() },
            )
        }
    }
}
