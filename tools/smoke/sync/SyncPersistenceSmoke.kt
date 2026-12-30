package com.retainpdf.android

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.retainpdf.android.core.db.ConstraintException
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.sync.FolderBackend
import com.retainpdf.android.core.sync.GitHubBackend
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.SyncDb
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.BookNotes
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.Library
import com.retainpdf.android.data.db.AndroidSql
import com.retainpdf.android.data.db.Schema
import com.retainpdf.android.data.db.SyncSchema
import com.retainpdf.android.fixtures.GitHubFixture
import com.retainpdf.android.ui.PdfDocumentHolder
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** 分两次启动测试进程。第二次只有接收端的数据库和文件，不能靠重新同步通过。 */
class SyncPersistenceSmoke {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.also { check(it.packageName == "com.retainpdf.android.syncqa") }
    private val db = AppDatabase.get(context)
    private val library = Library(db)
    private val folder = File(context.cacheDir, "sync-test")
    private val source = "uploads/u/book.pdf"
    private val translation = "jobs/j/rendered/translated.pdf"
    private val title = "Offline PDF"

    @Test fun rollbackIsolation() {
        SQLiteDatabase.create(null).use { database ->
            database.setForeignKeyConstraintsEnabled(true)
            val sql = AndroidSql(database)
            sql.exec("CREATE TABLE parent(id INTEGER PRIMARY KEY)")
            sql.exec("CREATE TABLE child(id INTEGER REFERENCES parent(id))")
            fun count(table: String) = sql.query("SELECT COUNT(*) FROM $table").rows.single().single()
            repeat(3) {
                val error = runCatching {
                    sql.transaction {
                        sql.exec("PRAGMA defer_foreign_keys = ON")
                        sql.exec("INSERT INTO parent VALUES(1)")
                        sql.exec("INSERT INTO child VALUES(2)")
                    }
                }.exceptionOrNull()
                assertTrue(error.toString(), error is ForeignKeyException)
                assertEquals(0L, count("parent"))
                assertEquals(0L, count("child"))
            }
            val nested = runCatching {
                sql.transaction {
                    sql.exec("INSERT INTO parent VALUES(1)")
                    runCatching { sql.transaction { sql.exec("INSERT INTO parent VALUES(1)") } }
                }
            }.exceptionOrNull()
            assertTrue(nested.toString(), nested is ConstraintException)
            assertEquals(0L, count("parent"))
            // 调用方持有的外层事务不能被内部回滚撤销或提交。
            database.beginTransaction()
            try {
                sql.exec("INSERT INTO parent VALUES(1)")
                val error = runCatching {
                    sql.transaction {
                        sql.exec("INSERT INTO parent VALUES(2)")
                        error("cancel")
                    }
                }.exceptionOrNull()
                assertEquals("cancel", error?.message)
                assertEquals(1L, count("parent"))
                sql.transaction { sql.exec("INSERT INTO child VALUES(1)") }
            } finally {
                database.endTransaction()
            }
            assertEquals(0L, count("parent"))
            assertEquals(0L, count("child"))
        }
    }

    private fun pdf(file: File, pages: Int) {
        file.parentFile!!.mkdirs()
        val pdf = PdfDocument()
        try {
            for (i in 1..pages) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(800, 500, i).create())
                page.canvas.drawText("PDF $i / $pages", 40f, 60f, Paint().apply { textSize = 24f })
                pdf.finishPage(page)
            }
            file.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    private fun drive(port: Int, name: String): SyncEngine {
        val backend = GitHubBackend(PaperSource("sample/library", "", ""), "syncqa",
            File(db.dataRoot, "sync-work"), "http://127.0.0.1:$port/".toHttpUrl())
        return SyncEngine(db.syncDb, db.dataRoot, backend, name)
    }

    // 只改变当前测试进程的数字格式。两台设备通过 adb 端口转发访问同一份内存仓库。
    @Test fun githubHost() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            GitHubFixture(token = "syncqa").use { remote ->
                val engine = drive(remote.api.port, "Tablet")
                fun importBook(name: String, pages: Int): String {
                    val file = File(context.cacheDir, "$name.pdf")
                    pdf(file, pages)
                    return library.importPdf(file, file.name, pages)
                }
                val id = importBook("Paper", 1)
                val removed = importBook("Remove", 3)
                val removedPdf = checkNotNull(library.sourcePdf(checkNotNull(library.book(removed))))
                pdf(File(db.dataRoot, translation), 2)
                db.use { sql ->
                    sql.exec("""INSERT INTO jobs(job_id,document_id,status,created_at,updated_at,command_json,request_json,log_tail_json)
                        VALUES('j',?,'succeeded','t','t','[]','{}','[]')""", listOf(id))
                    sql.exec("INSERT INTO artifacts VALUES('j', ?)", listOf("""{"output_pdf":"$translation"}"""))
                }
                library.addFavorite(id, 1, BookPane.TRANSLATED, "Quote", "Original")
                assertEquals("conv-main-$id-0001", AiChat(db).ensureMainConversation(id, "Discussion"))
                val sent = engine.runCycle()
                assertEquals(3, sent.blobsUploaded)
                assertTrue(sent.maintenanceError, sent.maintenanceError == null)
                check(File(context.dataDir, "drive-port-${remote.api.port}").createNewFile())
                val deadline = SystemClock.elapsedRealtime() + 90_000
                while (!File(context.filesDir, "peer-done").exists()) {
                    check(SystemClock.elapsedRealtime() < deadline) { "Peer did not finish" }
                    SystemClock.sleep(100)
                }
                val writes = remote.commits
                val received = engine.runCycle()
                assertEquals(0, received.pending + received.rejected)
                assertTrue(received.deleted > 0 && !removedPdf.exists())
                val book = library.books().single()
                assertEquals(id, book.documentId)
                assertEquals("Updated", book.title)
                assertEquals("done", book.readingStatus)
                val note = library.favorites(id).single()
                assertEquals("Reply", note.note)
                assertTrue(note.important)
                assertEquals(0, engine.runCycle().applied)
                assertEquals(writes, remote.commits)
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun githubPeer() {
        check(library.books().isEmpty())
        val port = checkNotNull(InstrumentationRegistry.getArguments().getString("port")).toInt()
        val engine = drive(port, "Peer")
        val received = engine.runCycle()
        assertEquals(0, received.pending + received.rejected)
        assertEquals(3, received.filesWritten)
        val book = library.books().single { it.title == "Paper" }
        PdfDocumentHolder(checkNotNull(library.sourcePdf(book))).use { assertEquals(1, it.pageCount) }
        PdfDocumentHolder(checkNotNull(library.translatedPdf("j"))).use { assertEquals(2, it.pageCount) }
        assertEquals(book.documentId, library.conversations().single().documentId)
        val note = library.favorites(book.documentId).single()
        assertEquals("Original", note.note)
        assertEquals(BookPane.TRANSLATED, note.pane)
        assertEquals(1, note.pageIdx)
        library.updateTitle(book.documentId, "Updated")
        library.updateReadingStatus(book.documentId, "done")
        assertTrue(db.use { BookNotes(it).edit(note, "Reply", true, library.nowIso()) })
        library.deleteBook(library.books().single { it.title == "Remove" }.documentId)
        val reply = engine.runCycle()
        assertTrue(reply.exported > 0)
        assertEquals(0, reply.rejected + reply.pending)
    }

    @Test fun receive() {
        val sender = File(folder, "sender")
        val backend = FolderBackend(File(folder, "shared"))
        pdf(File(sender, source), 1)
        pdf(File(sender, translation), 2)
        SQLiteDatabase.create(null).use { database ->
            database.setForeignKeyConstraintsEnabled(true)
            val sql = AndroidSql(database)
            for (statement in Schema.createStatements(false) + SyncSchema.CREATE_STATEMENTS + SyncSchema.triggerStatements()) {
                sql.exec(statement)
            }
            sql.exec("""INSERT INTO uploads(upload_id,filename,stored_path,bytes,page_count,uploaded_at,developer_mode,content_hash)
                VALUES('u','book.pdf',?, ?,1,'t',0,'book')""", listOf(source, File(sender, source).length()))
            sql.exec("INSERT INTO library_items(item_id,item_type,created_at,updated_at) VALUES('book','reference','t','t')")
            sql.exec("INSERT INTO item_references(item_id,title) VALUES('book',?)", listOf(title))
            sql.exec("""INSERT INTO item_files(file_id,item_id,source_filename,page_count,added_at,updated_at,active_job_id)
                VALUES('book','book','book.pdf',1,'t','t','j')""")
            sql.exec("""INSERT INTO jobs(job_id,document_id,status,created_at,updated_at,command_json,request_json,log_tail_json)
                VALUES('j','book','succeeded','t','t','[]','{}','[]')""")
            sql.exec("""INSERT INTO job_artifact_entries(job_id,artifact_key,artifact_group,artifact_kind,relative_path,content_type,ready,created_at,updated_at)
                VALUES('j','translated_pdf','g','pdf',?,'application/pdf',1,'t','t')""", listOf(translation))
            sql.exec("INSERT INTO collections(collection_id,name,created_at) VALUES('c','Offline','t')")
            sql.exec("INSERT INTO collection_items(collection_id,item_id,added_at) VALUES('c','book','t')")
            // 发送端数据完整，只有发送顺序不同。成员先到，提交时缺少父记录，等同一段的书到齐后重试。
            sql.exec("UPDATE sync_dirty SET changed_at = '2020-01-01T00:00:00Z' WHERE kind = 'collection_member'")
            assertEquals(5, SyncEngine(SyncDb(sql), sender, backend, "Sender").runCycle().exported)
        }
        val report = SyncEngine(db.syncDb, db.dataRoot, backend, "Receiver").runCycle()
        assertEquals(1, report.parked)
        assertEquals(0, report.pending)
        assertEquals(5, report.applied)
        assertEquals(2, report.filesWritten)
        assertTrue(folder.deleteRecursively())
        verifyLibrary()
    }

    private fun verifyLibrary() {
        assertTrue(File(db.dataRoot, source).isFile)
        assertTrue(File(db.dataRoot, translation).isFile)
        val books = library.books()
        assertEquals("PDF files exist but the bookshelf is missing the book", 1, books.size)
        val book = books.single()
        assertEquals(title, book.title)
        assertEquals(listOf("c"), book.collectionIds)
        assertEquals("j", library.translatedJobs(book.documentId).single().jobId)
        assertTrue(db.use { it.query("PRAGMA foreign_key_check").rows.isEmpty() })
        assertEquals(0, db.syncDb.pendingSummary(0).first)
        PdfDocumentHolder(checkNotNull(library.sourcePdf(book))).use { assertEquals(1, it.pageCount) }
        PdfDocumentHolder(checkNotNull(library.translatedPdf("j"))).use { assertEquals(2, it.pageCount) }
    }

    @Test fun reopenOffline() {
        check(!folder.exists())
        verifyLibrary()
        assertEquals(1L, db.use { it.query("SELECT SUM(segment) FROM sync_cursors").rows.single().single() })
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        checkNotNull(device.wait(Until.findObject(By.text(title)), 7000)).click()
        checkNotNull(device.wait(Until.findObject(By.text("对照")), 7000)).click()
        for (pane in listOf("原文", "译文")) {
            assertTrue(pane, device.wait(Until.hasObject(By.desc("${pane}第 1 页")), 7000))
        }
    }
}
