package com.retainpdf.android

import com.retainpdf.android.core.sync.FolderBackend
import com.retainpdf.android.core.sync.SyncDb
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.core.sync.SyncReport
import com.retainpdf.android.core.sync.MaintenancePolicy
import com.retainpdf.android.core.sync.WebDavBackend
import com.retainpdf.android.core.sync.WebDavConfig
import com.retainpdf.android.data.db.Schema
import com.retainpdf.android.data.db.SyncSchema
import com.retainpdf.android.data.db.Migrations
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** 一台模拟的安卓设备:JDBC SQLite + Kotlin 同步引擎。 */
class TestDevice(base: File, name: String, folder: File) {
    val root: File = File(base, name).apply { mkdirs() }.canonicalFile
    val connection: Connection
    val db: SyncDb
    val engine: SyncEngine

    init {
        File(root, "db").mkdirs()
        connection = DriverManager.getConnection("jdbc:sqlite:${File(root, "db/jobs.db").absolutePath}")
        connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
        val sql = JdbcSql(connection)
        for (statement in Schema.createStatements(true) + SyncSchema.CREATE_STATEMENTS + SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        db = SyncDb(sql)
        engine = SyncEngine(db, root, FolderBackend(folder), name)
    }

    fun withPolicy(folder: File, policy: MaintenancePolicy): SyncEngine =
        SyncEngine(db, root, FolderBackend(folder), root.name, policy)

    fun watchfulEngine(folder: File): SyncEngine =
        SyncEngine(db, root, FolderBackend(folder), root.name, MaintenancePolicy(refreshStatesMs = 0))

    fun webdavEngine(url: String, username: String, password: String): SyncEngine =
        SyncEngine(db, root, WebDavBackend.create(WebDavConfig(url, username, password), File(root, "sync-work")), root.name)

    fun sync(): SyncReport = engine.runCycle()

    fun exec(sql: String, vararg args: Any?) {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
            statement.execute()
        }
    }

    fun text(sql: String, vararg args: Any?): String? {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
            statement.executeQuery().use { result ->
                return if (result.next()) result.getString(1) else null
            }
        }
    }

    fun count(sql: String, vararg args: Any?): Long {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
            statement.executeQuery().use { result ->
                result.next()
                return result.getLong(1)
            }
        }
    }

    fun write(relative: String, bytes: ByteArray) {
        val file = File(root, relative)
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
    }

    fun addBook(documentId: String, jobId: String, uploadId: String, status: String) {
        write("uploads/$uploadId/book.pdf", "%PDF source".toByteArray())
        write("documents/$documentId/thumbnail.jpg", "jpeg".toByteArray())
        write("documents/$documentId/merged/joined.pdf", "%PDF merged".toByteArray())
        write("documents/$documentId/pages/page-001.png", "png".toByteArray())
        write("jobs/$jobId/source/book.pdf", "%PDF source".toByteArray())
        write("jobs/$jobId/ocr/normalized/document.v1.json", """{"pages":[]}""".toByteArray())
        write("jobs/$jobId/translated/page-001.json", """[{"t":"x"}]""".toByteArray())
        write("jobs/$jobId/rendered/book-translated.pdf", "%PDF translated".toByteArray())
        write("jobs/$jobId/rendered/typst/book-overlays/book-overlay.pdf", "%PDF overlay".toByteArray())
        write("jobs/$jobId/rendered/typst/cache/scratch.bin", "cache".toByteArray())
        write("jobs/$jobId/artifacts/render_prewarm/prewarm.json", "{}".toByteArray())
        write("jobs/$jobId/artifacts/render_prewarm/render_source_prewarm_manifest.json", "{\"blocks\":[]}".toByteArray())
        write("jobs/$jobId/artifacts/$jobId-layout.docx", "docx".toByteArray())
        write("jobs/$jobId/phone/pages/page-001.png", "phone-page".toByteArray())
        exec(
            "INSERT INTO uploads(upload_id, filename, stored_path, bytes, page_count, uploaded_at, developer_mode, content_hash) VALUES(?, 'book.pdf', ?, 11, 3, '2026-10-01T00:00:00Z', 0, ?)",
            uploadId, "uploads/$uploadId/book.pdf", documentId,
        )
        exec(
            "INSERT INTO library_items(item_id, item_type, created_at, updated_at) VALUES(?, 'reference', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
            documentId,
        )
        exec(
            "INSERT INTO item_references(item_id, title, title_source, title_locked) VALUES(?, 'Book', 'user', 1)",
            documentId,
        )
        exec(
            "INSERT INTO item_creators(item_id, position, role, literal) VALUES(?, 0, 'author', 'Author A')",
            documentId,
        )
        exec(
            "INSERT INTO item_files(file_id, source_filename, page_count, bytes, active_job_id, added_at, updated_at, item_id) VALUES(?, 'book.pdf', 3, 11, ?, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z', ?)",
            documentId, jobId, documentId,
        )
        exec(
            "INSERT INTO jobs(job_id, workflow, status, created_at, updated_at, upload_id, pid, command_json, request_json, log_tail_json, document_id) VALUES(?, 'book', ?, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z', ?, 4242, ?, '{}', '[]', ?)",
            jobId, status, uploadId,
            "[\"python\", \"--spec\", \"${root.absolutePath}/jobs/$jobId/specs/translate.spec.json\"]",
            documentId,
        )
        exec(
            "INSERT INTO job_stage_history(job_id, seq, stage, enter_at, exit_at, terminal_status) VALUES(?, 0, 'translate', '2026-10-01T00:00:00Z', '2026-10-01T00:01:00Z', 'succeeded')",
            jobId,
        )
        for ((key, path) in listOf(
            "source_pdf" to "jobs/$jobId/source/book.pdf",
            "translated_pdf" to "jobs/$jobId/rendered/book-translated.pdf",
            "typst_render_pdf" to "jobs/$jobId/rendered/typst/book-overlays/book-overlay.pdf",
            "job_root" to "jobs/$jobId",
        )) {
            exec(
                "INSERT INTO job_artifact_entries(job_id, artifact_key, artifact_group, artifact_kind, relative_path, content_type, ready, created_at, updated_at) VALUES(?, ?, 'g', 'k', ?, 'application/pdf', 1, 't', 't')",
                jobId, key, path,
            )
        }
        exec(
            "INSERT INTO pipeline_attempts(job_id, attempt, generation, status, worker_id, created_at, updated_at) VALUES(?, 1, 1, 'succeeded', 'w', 't', 't')",
            jobId,
        )
        exec(
            "INSERT INTO pipeline_stages(job_id, attempt, stage_key, stage_order, generation, status, created_at, updated_at) VALUES(?, 1, 'translate', 1, 1, 'succeeded', 't', 't')",
            jobId,
        )
        exec(
            "INSERT INTO pipeline_units(job_id, attempt, stage_key, unit_key, unit_order, generation, status, page_index, page_hash, committed_at, updated_at) VALUES(?, 1, 'translate', 'page-1', 1, 1, 'committed', 0, 'abc', 't', 't')",
            jobId,
        )
    }

    fun addNote(noteId: String, documentId: String, body: String, page: Int = 1) {
        exec(
            "INSERT INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at) VALUES(?, 'note', ?, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
            noteId, documentId,
        )
        exec(
            "INSERT INTO item_notes(item_id, file_id, pane, page, quote_exact, body) VALUES(?, ?, 'translated', ?, 'quoted text', ?)",
            noteId, documentId, page, body,
        )
    }

    fun addHighlight(itemId: String, documentId: String) {
        exec(
            "INSERT INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at) VALUES(?, 'annotation', ?, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
            itemId, documentId,
        )
        exec(
            "INSERT INTO item_annotations(item_id, file_id, annotation_type, color, pane, page, rects_json, sort_y, quote_exact) VALUES(?, ?, 'highlight', 'yellow', 'translated', 1, '[{\"x\":0.1,\"y\":0.2,\"w\":0.5,\"h\":0.03}]', 0.2, 'highlighted words')",
            itemId, documentId,
        )
    }

    fun addConversation(conversationId: String, documentId: String?, status: String = "open") {
        exec(
            "INSERT INTO ask_conversations(conversation_id, kind, status, title, document_id, created_at, updated_at) VALUES(?, 'main', ?, 'Chat about the book', ?, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
            conversationId, status, documentId,
        )
    }

    fun addMessage(messageId: String, conversationId: String, seq: Int, role: String, text: String, orderKey: String) {
        exec(
            "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, created_at, status, order_key) VALUES(?, ?, ?, ?, ?, '2026-10-01T00:00:00Z', 'complete', ?)",
            messageId, conversationId, seq, role, text, orderKey,
        )
    }

    fun addMemory(memoryId: String, documentId: String, text: String) {
        exec(
            "INSERT INTO ask_memories(memory_id, scope, document_id, category, text, status, origin, created_at, updated_at) VALUES(?, 'book', ?, 'preference', ?, 'active', 'user', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
            memoryId, documentId, text,
        )
    }

    fun close() {
        connection.close()
    }
}
