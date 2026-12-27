package com.retainpdf.android

import com.retainpdf.android.core.sync.SyncDb
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.core.sync.FolderBackend
import com.retainpdf.android.data.db.Migrations
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager

/**
 * v0.1.0(电脑版 v29 表结构、格式 3)的老库升级:
 * 本机数据迁移到新表后照常同步;老格式的记录电脑版(格式 7)也认得(upgrade_legacy_sync_record)。
 */
class LegacyUpgradeTest {
    private lateinit var base: File
    private lateinit var folder: File
    private val exe = InteropTool.find()
    private val connections = mutableListOf<java.sql.Connection>()

    private val doc = "d0c0000000000000000000000000000000000000000000000000000000000001"
    private val job = "20261001000000-aaaaaa"
    private val upload = "20261001000000-bbbbbb"

    @Before
    fun setUp() {
        base = Files.createTempDirectory("retain-legacy").toFile()
        folder = File(base, "cloud/RetainPDF").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        connections.forEach { runCatching { it.close() } }
        connections.clear()
        base.deleteRecursively()
    }

    private val oldBusinessTables = listOf(
        """
        CREATE TABLE uploads (
            upload_id TEXT PRIMARY KEY, filename TEXT NOT NULL, stored_path TEXT NOT NULL,
            bytes INTEGER NOT NULL, page_count INTEGER NOT NULL, uploaded_at TEXT NOT NULL,
            developer_mode INTEGER NOT NULL, content_hash TEXT NOT NULL DEFAULT '',
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE documents (
            document_id TEXT PRIMARY KEY, title TEXT NOT NULL DEFAULT '',
            authors_json TEXT NOT NULL DEFAULT '[]', year INTEGER, doi TEXT NOT NULL DEFAULT '',
            source_filename TEXT NOT NULL, page_count INTEGER NOT NULL DEFAULT 0,
            bytes INTEGER NOT NULL DEFAULT 0, active_job_id TEXT,
            reading_status TEXT NOT NULL DEFAULT 'unread', added_at TEXT NOT NULL,
            last_opened_at TEXT, updated_at TEXT NOT NULL, active_version_id TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE document_title_state (
            document_id TEXT PRIMARY KEY REFERENCES documents(document_id) ON DELETE CASCADE,
            source TEXT NOT NULL DEFAULT 'filename', locked INTEGER NOT NULL DEFAULT 0,
            suggestion_id TEXT, updated_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE jobs (
            job_id TEXT PRIMARY KEY, workflow TEXT NOT NULL, status_json TEXT NOT NULL,
            created_at TEXT NOT NULL, updated_at TEXT NOT NULL, started_at TEXT, finished_at TEXT,
            upload_id TEXT, pid INTEGER, command_json TEXT NOT NULL, request_json TEXT NOT NULL,
            error TEXT, stage TEXT, stage_detail TEXT, progress_current INTEGER, progress_total INTEGER,
            log_tail_json TEXT NOT NULL, result_json TEXT, runtime_json TEXT, failure_json TEXT,
            document_id TEXT, run_generation INTEGER NOT NULL DEFAULT 0, worker_identity TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE job_artifact_entries (
            job_id TEXT NOT NULL, artifact_key TEXT NOT NULL, artifact_group TEXT NOT NULL,
            artifact_kind TEXT NOT NULL, relative_path TEXT NOT NULL, file_name TEXT,
            content_type TEXT NOT NULL, ready INTEGER NOT NULL, size_bytes INTEGER, checksum TEXT,
            source_stage TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
            PRIMARY KEY(job_id, artifact_key),
            FOREIGN KEY(job_id) REFERENCES jobs(job_id) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE favorites (
            favorite_id TEXT PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            job_id TEXT NOT NULL, page_idx INTEGER NOT NULL, block_id TEXT NOT NULL,
            char_start INTEGER, char_end INTEGER, kind TEXT NOT NULL DEFAULT 'sentence',
            quote_text TEXT NOT NULL, translated_quote_text TEXT NOT NULL DEFAULT '',
            note TEXT NOT NULL DEFAULT '', created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
            asset_id TEXT NOT NULL DEFAULT '', rect_json TEXT NOT NULL DEFAULT ''
        )
        """.trimIndent(),
        """
        CREATE TABLE collections (
            collection_id TEXT PRIMARY KEY, name TEXT NOT NULL,
            parent_id TEXT REFERENCES collections(collection_id) ON DELETE SET NULL,
            sort_order INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE collection_documents (
            collection_id TEXT NOT NULL REFERENCES collections(collection_id) ON DELETE CASCADE,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            added_at TEXT NOT NULL, PRIMARY KEY(collection_id, document_id)
        )
        """.trimIndent(),
        """
        CREATE TABLE glossaries (
            glossary_id TEXT PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '',
            source_lang TEXT NOT NULL DEFAULT '', target_lang TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL DEFAULT 1, entries_json TEXT NOT NULL,
            created_at TEXT NOT NULL, updated_at TEXT NOT NULL, owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
    )

    /** 造一个 v0.1.0 的老库:老表 + 老记账,有一本书、一条收藏、一个合集。 */
    private fun legacyDevice(name: String): Pair<java.sql.Connection, SyncDb> {
        val root = File(base, name).apply { mkdirs() }
        File(root, "db").mkdirs()
        val connection = DriverManager.getConnection("jdbc:sqlite:${File(root, "db/jobs.db").absolutePath}")
        connections += connection
        connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
        val sql = JdbcSql(connection)
        for (statement in oldBusinessTables + com.retainpdf.android.data.db.SyncSchema.CREATE_STATEMENTS) {
            sql.exec(statement)
        }
        sql.exec(
            "INSERT INTO uploads(upload_id, filename, stored_path, bytes, page_count, uploaded_at, developer_mode, content_hash) VALUES('$upload', 'book.pdf', 'uploads/$upload/book.pdf', 11, 3, '2026-10-01T00:00:00Z', 0, '$doc')",
        )
        sql.exec(
            "INSERT INTO documents(document_id, title, authors_json, source_filename, page_count, bytes, active_job_id, added_at, updated_at) VALUES('$doc', 'Legacy Book', '[\"Author A\"]', 'book.pdf', 3, 11, '$job', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        )
        sql.exec("INSERT INTO document_title_state(document_id, source, locked, updated_at) VALUES('$doc', 'user', 1, 't')")
        sql.exec(
            "INSERT INTO jobs(job_id, workflow, status_json, created_at, updated_at, upload_id, pid, command_json, request_json, log_tail_json, runtime_json, document_id) VALUES('$job', '\"book\"', '\"succeeded\"', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z', '$upload', 4242, '[]', '{}', '[]', '{\"stage_started_at\":\"2026-10-01T00:00:01Z\",\"retry_count\":2,\"stage_history\":[{\"stage\":\"translate\",\"enter_at\":\"2026-10-01T00:00:01Z\",\"exit_at\":\"2026-10-01T00:00:02Z\",\"terminal_status\":\"succeeded\"}]}', '$doc')",
        )
        sql.exec(
            "INSERT INTO job_artifact_entries(job_id, artifact_key, artifact_group, artifact_kind, relative_path, content_type, ready, created_at, updated_at) VALUES('$job', 'translated_pdf', 'g', 'k', 'jobs/$job/rendered/book-translated.pdf', 'application/pdf', 1, 't', 't')",
        )
        sql.exec(
            "INSERT INTO favorites(favorite_id, document_id, job_id, page_idx, block_id, kind, quote_text, translated_quote_text, note, created_at, updated_at) VALUES('fav-1', '$doc', '$job', 2, 'b1', 'sentence', 'old quote', '旧译文', 'old note', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        )
        sql.exec("INSERT INTO collections(collection_id, name, created_at) VALUES('col-1', 'Reading list', '2026-10-01T00:00:00Z')")
        sql.exec("INSERT INTO collection_documents(collection_id, document_id, added_at) VALUES('col-1', '$doc', '2026-10-01T00:00:00Z')")
        sql.exec(
            "INSERT INTO glossaries(glossary_id, name, description, source_lang, target_lang, enabled, entries_json, created_at, updated_at) VALUES('g1', 'Terms', '', 'en', 'zh', 1, '[]', 't', 't')",
        )
        // 老记账:格式 3 的 base_json(documents 表、status_json),已经发过、有字段时钟。
        val docRows = org.json.JSONObject()
            .put("documents", org.json.JSONArray().put(
                org.json.JSONObject()
                    .put("document_id", doc).put("title", "Legacy Book").put("authors_json", "[\"Author A\"]")
                    .put("source_filename", "book.pdf").put("page_count", 3).put("bytes", 11)
                    .put("active_job_id", job).put("reading_status", "unread")
                    .put("added_at", "2026-10-01T00:00:00Z").put("updated_at", "2026-10-01T00:00:00Z")
                    .put("owner_user_id", "local"),
            ))
            .put("document_title_state", org.json.JSONArray().put(
                org.json.JSONObject().put("document_id", doc).put("source", "user").put("locked", 1).put("updated_at", "t"),
            ))
        val oldClock = "1759276800000-000000-olddevice0000001"
        sql.exec(
            "INSERT INTO sync_entities(kind, entity_key, clock, deleted, digest, base_json, clocks_json) VALUES('document', '$doc', '$oldClock', 0, 'olddigest', ?, ?)",
            listOf(
                docRows.toString(),
                org.json.JSONObject().put("documents.title", oldClock).put("documents.reading_status", oldClock).toString(),
            ),
        )
        val jobRows = org.json.JSONObject()
            .put("jobs", org.json.JSONArray().put(
                org.json.JSONObject()
                    .put("job_id", job).put("workflow", "\"book\"").put("status_json", "\"succeeded\"")
                    .put("created_at", "2026-10-01T00:00:00Z").put("updated_at", "2026-10-01T00:00:00Z")
                    .put("upload_id", upload).put("command_json", "[]").put("request_json", "{}")
                    .put("log_tail_json", "[]").put("document_id", doc)
                    .put("runtime_json", "{\"stage_started_at\":\"2026-10-01T00:00:01Z\",\"retry_count\":2,\"stage_history\":[{\"stage\":\"translate\",\"enter_at\":\"2026-10-01T00:00:01Z\",\"exit_at\":\"2026-10-01T00:00:02Z\",\"terminal_status\":\"succeeded\"}]}"),
            ))
        sql.exec(
            "INSERT INTO sync_entities(kind, entity_key, clock, deleted, digest, base_json, clocks_json) VALUES('job', '$job', '$oldClock', 0, 'olddigest2', ?, '{}')",
            listOf(jobRows.toString()),
        )
        sql.exec("INSERT INTO sync_state(key, value) VALUES('seeded', '{\"upload\":1,\"document\":2,\"collection\":1,\"collection_member\":1,\"favorite\":1,\"job\":1,\"glossary\":1}')")
        val file = File(root, "uploads/$upload/book.pdf")
        file.parentFile.mkdirs()
        file.writeBytes("%PDF source".toByteArray())
        val translated = File(root, "jobs/$job/rendered/book-translated.pdf")
        translated.parentFile.mkdirs()
        translated.writeBytes("%PDF translated".toByteArray())
        val thumb = File(root, "documents/$doc/thumbnail.jpg")
        thumb.parentFile.mkdirs()
        thumb.writeBytes("jpeg".toByteArray())
        return connection to SyncDb(sql)
    }

    private fun upgradedEngine(name: String, db: SyncDb): SyncEngine {
        val root = File(base, name)
        return SyncEngine(db, root, FolderBackend(folder), name)
    }

    private fun text(connection: java.sql.Connection, sql: String): String? {
        connection.prepareStatement(sql).use { statement ->
            statement.executeQuery().use { result ->
                return if (result.next()) result.getString(1) else null
            }
        }
    }

    @Test
    fun legacyDatabaseMigratesInPlace() {
        val (connection, _) = legacyDevice("tablet")
        val sql = JdbcSql(connection)
        for (statement in com.retainpdf.android.data.db.Schema.createStatements(true) +
            com.retainpdf.android.data.db.SyncSchema.CREATE_STATEMENTS +
            com.retainpdf.android.data.db.SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        assertEquals("Legacy Book", text(connection, "SELECT title FROM item_references WHERE item_id = '$doc'"))
        assertEquals("user", text(connection, "SELECT title_source FROM item_references WHERE item_id = '$doc'"))
        assertEquals("Author A", text(connection, "SELECT literal FROM item_creators WHERE item_id = '$doc'"))
        assertEquals("unread", text(connection, "SELECT reading_status FROM item_files WHERE file_id = '$doc'"))
        assertEquals("succeeded", text(connection, "SELECT status FROM jobs WHERE job_id = '$job'"))
        assertEquals("book", text(connection, "SELECT workflow FROM jobs WHERE job_id = '$job'"))
        assertEquals(2, text(connection, "SELECT retry_count FROM jobs WHERE job_id = '$job'")!!.toInt())
        assertEquals("translate", text(connection, "SELECT stage FROM job_stage_history WHERE job_id = '$job'"))
        // 收藏升级成笔记(页码换成一基)。
        assertEquals("old note", text(connection, "SELECT body FROM item_notes WHERE item_id = 'fav-1'"))
        assertEquals(3, text(connection, "SELECT page FROM item_notes WHERE item_id = 'fav-1'")!!.toInt())
        assertEquals("note", text(connection, "SELECT item_type FROM library_items WHERE item_id = 'fav-1'"))
        assertEquals(1, text(connection, "SELECT COUNT(*) FROM collection_items WHERE collection_id = 'col-1' AND item_id = '$doc'")!!.toInt())
        // 记账里的旧格式改写成新表。
        val baseJson = text(connection, "SELECT base_json FROM sync_entities WHERE kind = 'document'")!!
        assertTrue(baseJson.contains("library_items"))
        assertTrue(!baseJson.contains("\"documents\""))
        val jobBase = text(connection, "SELECT base_json FROM sync_entities WHERE kind = 'job'")!!
        assertTrue(!jobBase.contains("status_json"))
        assertTrue(jobBase.contains("job_stage_history"))
        // 再跑一遍什么都不动(幂等)。
        Migrations.run(sql)
        assertEquals("Legacy Book", text(connection, "SELECT title FROM item_references WHERE item_id = '$doc'"))
    }

    /** 老系统(HarmonyOS 4 / Android 12,SQLite 3.32)没有 DROP COLUMN:迁移照样成功,外键仍指 jobs。 */
    private class NoDropColumnSql(private val inner: JdbcSql) : com.retainpdf.android.core.db.Sql {
        override fun exec(sql: String, args: List<Any?>) {
            if (sql.contains("DROP COLUMN")) {
                throw java.sql.SQLException("[SQLITE_ERROR] SQL error or missing database (near \"DROP\": syntax error)")
            }
            inner.exec(sql, args)
        }

        override fun query(sql: String, args: List<Any?>) = inner.query(sql, args)
        override fun <T> transaction(block: () -> T): T = inner.transaction(block)
    }

    @Test
    fun legacyMigratesOnOldSqlite() {
        val (connection, _) = legacyDevice("tablet")
        val sql = NoDropColumnSql(JdbcSql(connection))
        for (statement in com.retainpdf.android.data.db.Schema.createStatements(true) +
            com.retainpdf.android.data.db.SyncSchema.CREATE_STATEMENTS +
            com.retainpdf.android.data.db.SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        assertEquals("succeeded", text(connection, "SELECT status FROM jobs WHERE job_id = '$job'"))
        assertEquals("translate", text(connection, "SELECT stage FROM job_stage_history WHERE job_id = '$job'"))
        val columns = JdbcSql(connection).query("PRAGMA table_info(jobs)").rows.map { it[1] }
        assertTrue(!columns.contains("status_json") && !columns.contains("runtime_json"))
        // 子表外键没有被改名带偏:删任务照样级联删产物。
        sql.exec("INSERT INTO artifacts(job_id, artifacts_json) VALUES('$job', '{}')")
        sql.exec("PRAGMA foreign_keys=ON")
        sql.exec("DELETE FROM jobs WHERE job_id = '$job'")
        assertEquals(0, text(connection, "SELECT COUNT(*) FROM artifacts WHERE job_id = '$job'")!!.toInt())
    }

    /** 系统 SQLite 没编 JSON1(HarmonyOS 4 实测):建表去掉 json_valid CHECK,老库照样迁移。 */
    private class NoJson1Sql(private val inner: JdbcSql) : com.retainpdf.android.core.db.Sql {
        override fun exec(sql: String, args: List<Any?>) {
            if (sql.contains("json_valid")) {
                throw java.sql.SQLException("[SQLITE_ERROR] no such function: json_valid")
            }
            inner.exec(sql, args)
        }

        override fun query(sql: String, args: List<Any?>) = inner.query(sql, args)
        override fun <T> transaction(block: () -> T): T = inner.transaction(block)
    }

    @Test
    fun legacyMigratesWithoutJson1() {
        val (connection, _) = legacyDevice("tablet")
        val sql = NoJson1Sql(JdbcSql(connection))
        for (statement in com.retainpdf.android.data.db.Schema.createStatements(false) +
            com.retainpdf.android.data.db.SyncSchema.CREATE_STATEMENTS +
            com.retainpdf.android.data.db.SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        assertEquals("Legacy Book", text(connection, "SELECT title FROM item_references WHERE item_id = '$doc'"))
        assertEquals("{}", text(connection, "SELECT extra_csl_json FROM item_references WHERE item_id = '$doc'"))
        assertEquals("succeeded", text(connection, "SELECT status FROM jobs WHERE job_id = '$job'"))
        assertEquals("old note", text(connection, "SELECT body FROM item_notes WHERE item_id = 'fav-1'"))
    }

    @Test
    fun upgradedTabletSyncsWithLatestRust() {
        assumeTrue("跳过:未找到 interop-check", exe != null)
        val (connection, db) = legacyDevice("tablet")
        val sql = JdbcSql(connection)
        for (statement in com.retainpdf.android.data.db.Schema.createStatements(true) +
            com.retainpdf.android.data.db.SyncSchema.CREATE_STATEMENTS +
            com.retainpdf.android.data.db.SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        val engine = upgradedEngine("tablet", db)
        val sent = engine.runCycle()
        assertTrue("exported=${sent.exported}", sent.exported >= 7)
        assertEquals(0, sent.pending)
        // 最新电脑版收到老设备升级后发的内容(书、任务、术语表、合集、成员、上传、笔记)。
        val process = ProcessBuilder(
            listOf(exe!!.absolutePath, "sync", File(base, "pc").apply { mkdirs() }.absolutePath, folder.absolutePath, "pc"),
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals("rust sync 失败:\n$output", 0, process.waitFor())
        val report = org.json.JSONObject(output.trim())
        assertEquals(0, report.getInt("pending"))
        val pc = java.sql.DriverManager.getConnection("jdbc:sqlite:${File(base, "pc/db/jobs.db").absolutePath}")
        connections += pc
        assertEquals("Legacy Book", text(pc, "SELECT title FROM item_references WHERE item_id = '$doc'"))
        assertEquals("succeeded", text(pc, "SELECT status FROM jobs WHERE job_id = '$job'"))
        assertEquals("old note", text(pc, "SELECT body FROM item_notes WHERE item_id = 'fav-1'"))
        assertEquals("%PDF translated", File(base, "pc/jobs/$job/rendered/book-translated.pdf").readText())
        // 电脑版改标题,升级后的平板收得到。
        pc.createStatement().use {
            it.execute("UPDATE item_references SET title = 'Renamed on PC' WHERE item_id = '$doc'")
        }
        val again = ProcessBuilder(
            listOf(exe!!.absolutePath, "sync", File(base, "pc").absolutePath, folder.absolutePath, "pc"),
        ).redirectErrorStream(true).start()
        assertEquals(0, again.waitFor())
        again.inputStream.bufferedReader().readText()
        engine.runCycle()
        assertEquals("Renamed on PC", text(connection, "SELECT title FROM item_references WHERE item_id = '$doc'"))
    }
}
