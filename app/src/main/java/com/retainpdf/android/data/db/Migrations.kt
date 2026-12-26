package com.retainpdf.android.data.db

import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.sync.ChangeRecord
import com.retainpdf.android.core.sync.EntitySpec
import com.retainpdf.android.core.sync.SyncMerge
import org.json.JSONArray
import org.json.JSONObject

/**
 * v0.1.0(电脑版 v29 表结构)升级到格式 8 的表结构:
 * 书拆成条目 + 明细表(对应电脑版迁移 v36/v37),任务状态改纯文本、阶段历史单独成表(v32/v33),
 * 收藏换成本机的笔记条目(收藏这个种类电脑版已删,不再同步),AI 对话、消息换新表(v39)。
 * 同步记账里的旧内容按 upgrade_legacy_sync_record 改写,合并比的是同一套字段。
 */
object Migrations {
    fun run(sql: Sql) {
        if (tableExists(sql, "documents")) {
            migrateFromV29(sql)
        }
        ensurePendingParents(sql)
    }

    private fun ensurePendingParents(sql: Sql) {
        if (!columnExists(sql, "sync_pending", "parent_kind")) {
            sql.exec("ALTER TABLE sync_pending ADD COLUMN parent_kind TEXT")
            sql.exec("ALTER TABLE sync_pending ADD COLUMN parent_key TEXT")
        }
    }

    private fun migrateFromV29(sql: Sql) {
        sql.transaction {
            migrateDocuments(sql)
            migrateCollections(sql)
            migrateFavorites(sql)
            migrateConversations(sql)
            dropOldTables(sql)
            upgradeSyncStates(sql)
            cleanSyncBookkeeping(sql)
        }
        migrateJobs(sql)
        rebuildTriggers(sql)
        for (kind in EntitySpec.SEED_VERSIONS.keys) {
            val root = EntitySpec.spec(kind)!![0]
            val key = root.keyColumns.joinToString(" || '|' || ") { "r.\"$it\"" }
            sql.exec(
                """
                INSERT OR IGNORE INTO sync_dirty(kind, entity_key, changed_at)
                SELECT '$kind', $key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now') FROM "${root.name}" r WHERE ${EntitySpec.rootFilter(kind)}
                """.trimIndent(),
            )
        }
    }

    private fun tableExists(sql: Sql, table: String): Boolean =
        sql.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", listOf(table)).rows.isNotEmpty()

    private fun columnExists(sql: Sql, table: String, column: String): Boolean =
        sql.query("PRAGMA table_info(\"$table\")").rows.any { it[1] == column }

    /** 触发器全部按现在的表重建:老库带来的旧触发器(引用已删的表、旧的种类名)一并换掉。 */
    private fun rebuildTriggers(sql: Sql) {
        sql.transaction {
            sql.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").rows.forEach {
                sql.exec("DROP TRIGGER IF EXISTS \"${it[0] as String}\"")
            }
            for (statement in SyncSchema.triggerStatements()) sql.exec(statement)
        }
    }

    private fun dropOldTables(sql: Sql) {
        for (table in listOf(
            "ai_messages", "ai_conversations",
            "agent_calculation_artifacts", "agent_calculation_runs",
            "document_versions", "document_operation_events", "document_operation_attempts", "document_operations",
            "assets", "favorites", "collection_documents",
            "document_metadata_suggestions", "document_title_state", "documents",
        )) {
            sql.exec("DROP TABLE IF EXISTS \"$table\"")
        }
    }

    private fun migrateDocuments(sql: Sql) {
        sql.exec(
            """
            INSERT OR IGNORE INTO library_items(item_id, item_type, created_at, updated_at, owner_user_id)
            SELECT document_id, 'reference', added_at, updated_at, owner_user_id FROM documents
            """.trimIndent(),
        )
        sql.exec(
            """
            INSERT OR IGNORE INTO item_references(item_id, title, year, doi)
            SELECT document_id, title, year, doi FROM documents
            """.trimIndent(),
        )
        if (tableExists(sql, "document_title_state")) {
            sql.exec(
                """
                UPDATE item_references SET
                    title_source = (SELECT s.source FROM document_title_state s WHERE s.document_id = item_references.item_id),
                    title_locked = (SELECT s.locked FROM document_title_state s WHERE s.document_id = item_references.item_id),
                    title_suggestion_id = (SELECT s.suggestion_id FROM document_title_state s WHERE s.document_id = item_references.item_id)
                WHERE EXISTS (SELECT 1 FROM document_title_state s WHERE s.document_id = item_references.item_id)
                """.trimIndent(),
            )
        }
        sql.query("SELECT document_id, authors_json FROM documents").rows.forEach { row ->
            val id = row[0] as String
            val authors = try {
                JSONArray(row[1] as? String ?: "[]")
            } catch (e: Exception) {
                JSONArray()
            }
            for (position in 0 until authors.length()) {
                val author = authors.get(position)
                val literal = if (author is String) author else author.toString()
                sql.exec(
                    "INSERT OR IGNORE INTO item_creators(item_id, position, role, literal) VALUES(?, ?, 'author', ?)",
                    listOf(id, position.toLong(), literal),
                )
            }
        }
        sql.exec(
            """
            INSERT OR IGNORE INTO item_files(file_id, source_filename, page_count, bytes, active_job_id, reading_status, added_at, last_opened_at, updated_at, item_id)
            SELECT document_id, source_filename, page_count, bytes, active_job_id, reading_status, added_at, last_opened_at, updated_at, document_id FROM documents
            """.trimIndent(),
        )
        if (tableExists(sql, "document_metadata_suggestions")) {
            sql.exec(
                """
                INSERT OR IGNORE INTO item_title_suggestions(suggestion_id, item_id, source_job_id, artifact_sha256, fields_json, candidates_json,
                    selected_title, generation_method, needs_ai_review, status, applied_at, created_at, updated_at)
                SELECT suggestion_id, document_id, source_job_id, artifact_sha256, fields_json, candidates_json,
                    selected_title, generation_method, needs_ai_review, status, applied_at, created_at, updated_at
                FROM document_metadata_suggestions
                """.trimIndent(),
            )
        }
    }

    private fun migrateCollections(sql: Sql) {
        if (!tableExists(sql, "collection_documents")) return
        sql.exec(
            """
            INSERT OR IGNORE INTO collection_items(collection_id, item_id, added_at)
            SELECT collection_id, document_id, added_at FROM collection_documents
            """.trimIndent(),
        )
    }

    private fun migrateJobs(sql: Sql) {
        if (!columnExists(sql, "jobs", "status_json")) return
        if (!columnExists(sql, "jobs", "status")) {
            sql.exec("ALTER TABLE jobs ADD COLUMN status TEXT NOT NULL DEFAULT 'queued'")
            sql.exec("ALTER TABLE jobs ADD COLUMN parent_job_id TEXT REFERENCES jobs(job_id) ON DELETE SET NULL")
            sql.exec("ALTER TABLE jobs ADD COLUMN stage_entered_at TEXT")
            sql.exec("ALTER TABLE jobs ADD COLUMN last_error_at TEXT")
            sql.exec("ALTER TABLE jobs ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0")
            sql.exec("ALTER TABLE jobs ADD COLUMN last_retry_at TEXT")
        }
        sql.query("SELECT job_id, status_json, workflow, runtime_json FROM jobs").rows.forEach { row ->
            val jobId = row[0] as String
            val status = (row[1] as? String)?.trim('"') ?: "queued"
            val workflow = (row[2] as? String)?.trim('"') ?: "book"
            sql.exec("UPDATE jobs SET status = ?, workflow = ? WHERE job_id = ?", listOf(status, workflow, jobId))
            val runtime = try {
                JSONObject(row[3] as? String ?: "null")
            } catch (e: Exception) {
                JSONObject()
            }
            fun field(name: String): Any? = if (runtime.has(name) && !runtime.isNull(name)) runtime.get(name) else null
            sql.exec(
                "UPDATE jobs SET stage_entered_at = ?, last_error_at = ?, retry_count = ?, last_retry_at = ? WHERE job_id = ?",
                listOf(
                    field("stage_started_at"), field("last_error_at"),
                    (runtime.opt("retry_count") as? Number)?.toLong() ?: 0L, field("last_retry_at"), jobId,
                ),
            )
            val history = runtime.optJSONArray("stage_history") ?: return@forEach
            for (seq in 0 until history.length()) {
                val entry = history.optJSONObject(seq) ?: continue
                if (entry.opt("stage") !is String) continue
                sql.exec(
                    """
                    INSERT OR IGNORE INTO job_stage_history(job_id, seq, stage, detail, enter_at, exit_at, duration_ms, terminal_status, progress_current, progress_total)
                    VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    listOf(
                        jobId, seq.toLong(), entry.getString("stage"),
                        entry.opt("detail").takeIf { it != JSONObject.NULL },
                        entry.opt("enter_at").takeIf { it != JSONObject.NULL } ?: "",
                        entry.opt("exit_at").takeIf { it != JSONObject.NULL },
                        (entry.opt("duration_ms") as? Number)?.toLong(),
                        entry.opt("terminal_status").takeIf { it != JSONObject.NULL },
                        (entry.opt("progress_current") as? Number)?.toLong(),
                        (entry.opt("progress_total") as? Number)?.toLong(),
                    ),
                )
            }
        }
        rebuildJobs(sql)
    }

    /**
     * 去掉 status_json / runtime_json 两列:整表重建。
     * ALTER TABLE … DROP COLUMN 要 SQLite 3.35+(Android 13 / HarmonyOS 4 的老系统没有),
     * 而且 jobs 被十来张表外键指着,RENAME 会把那些外键改指到临时表上;重建同名表则都不受影响。
     */
    private fun rebuildJobs(sql: Sql) {
        sql.exec("PRAGMA foreign_keys=OFF")
        try {
            sql.exec(Schema.jobsTable("jobs_upgrade_new"))
            val columns = sql.query("PRAGMA table_info(jobs)").rows.map { it[1] as String }
                .filter { it != "status_json" && it != "runtime_json" }
            val names = columns.joinToString(", ") { "\"$it\"" }
            sql.exec("INSERT INTO jobs_upgrade_new($names) SELECT $names FROM jobs")
            sql.exec("DROP TABLE jobs")
            sql.exec("ALTER TABLE jobs_upgrade_new RENAME TO jobs")
            sql.exec("CREATE INDEX IF NOT EXISTS idx_jobs_updated_at ON jobs(updated_at DESC)")
            sql.exec("CREATE INDEX IF NOT EXISTS idx_jobs_upload_id ON jobs(upload_id)")
        } finally {
            sql.exec("PRAGMA foreign_keys=ON")
        }
    }

    private fun migrateFavorites(sql: Sql) {
        if (!tableExists(sql, "favorites")) return
        sql.query(
            "SELECT favorite_id, document_id, page_idx, block_id, quote_text, note, created_at, updated_at FROM favorites",
        ).rows.forEach { row ->
            val id = row[0] as String
            val documentId = row[1] as String
            sql.exec(
                """
                INSERT OR IGNORE INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at)
                VALUES(?, 'note', ?, ?, ?)
                """.trimIndent(),
                listOf(id, documentId, row[6] as String, row[7] as String),
            )
            sql.exec(
                """
                INSERT OR IGNORE INTO item_notes(item_id, file_id, pane, page, block_id, quote_exact, body)
                VALUES(?, ?, 'translated', ?, ?, ?, ?)
                """.trimIndent(),
                listOf(id, documentId, (row[2] as Number).toLong() + 1, row[3] as String, row[4] as String, row[5] as String),
            )
        }
    }

    private fun migrateConversations(sql: Sql) {
        if (!tableExists(sql, "ai_conversations")) return
        sql.exec(
            """
            INSERT OR IGNORE INTO ask_conversations(conversation_id, kind, status, title, document_id, created_at, updated_at)
            SELECT conversation_id, 'main', 'archived', title, document_id, created_at, updated_at FROM ai_conversations
            """.trimIndent(),
        )
        if (!tableExists(sql, "ai_messages")) return
        sql.exec(
            """
            INSERT OR IGNORE INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, created_at, status)
            SELECT message_id, conversation_id, seq, role, content, created_at, 'complete' FROM ai_messages
            """.trimIndent(),
        )
    }

    /** 同步记账里旧格式的书、成员、任务按现在的表结构改写。 */
    private fun upgradeSyncStates(sql: Sql) {
        val rows = sql.query("SELECT kind, entity_key, base_json, clocks_json FROM sync_entities").rows
        for (row in rows) {
            val kind = row[0] as String
            val key = row[1] as String
            val baseJson = row[2] as String
            if (baseJson.isEmpty()) continue
            val base = try {
                ChangeRecord.rowsFromJson(JSONObject(baseJson))
            } catch (e: Exception) {
                continue
            }
            val clocks = try {
                val obj = JSONObject(row[3] as String)
                val out = linkedMapOf<String, String>()
                for (key in obj.keys()) out[key] = obj.getString(key)
                out
            } catch (e: Exception) {
                emptyMap()
            }
            val upgraded = SyncMerge.upgradeLegacyRecord(kind, base, clocks)
            val jobRows = base["jobs"]?.firstOrNull()
            val legacyJob = kind == "job" && jobRows != null && (
                jobRows.has("runtime_json") || jobRows.has("status_json") ||
                    (jobRows.opt("workflow") as? String)?.startsWith("\"") == true
                )
            val withJob = when {
                legacyJob -> SyncMerge.upgradeLegacyJob(upgraded?.first ?: base) to (upgraded?.second ?: clocks)
                else -> upgraded
            }
            val (newRows, newClocks) = withJob ?: continue
            sql.exec(
                "UPDATE sync_entities SET base_json = ?, clocks_json = ? WHERE kind = ? AND entity_key = ?",
                listOf(
                    ChangeRecord.rowsToJson(newRows).toString(),
                    JSONObject(newClocks).toString(), kind, key,
                ),
            )
        }
    }

    /** 删掉的种类、旧格式的等待区记录清掉;登记版本清空,下一轮把现有内容重新登记。 */
    private fun cleanSyncBookkeeping(sql: Sql) {
        val retired = EntitySpec.RETIRED_KINDS.joinToString(", ") { "'$it'" }
        sql.exec("DELETE FROM sync_entities WHERE kind IN ($retired)")
        sql.exec("DELETE FROM sync_entity_files WHERE kind IN ($retired)")
        sql.exec("DELETE FROM sync_own_records WHERE kind IN ($retired)")
        sql.exec("DELETE FROM sync_dirty WHERE kind IN ($retired)")
        sql.query("SELECT kind, record_json FROM sync_pending").rows.forEach { row ->
            val kind = row[0] as String
            val stale = try {
                val record = JSONObject(row[1] as String)
                val recordRows = record.optJSONObject("rows")
                kind == "document" && recordRows?.has("documents") == true ||
                    kind == "collection_member" && recordRows?.has("collection_documents") == true ||
                    kind == "job" && recordRows?.optJSONArray("jobs")?.optJSONObject(0)?.has("status_json") == true
            } catch (e: Exception) {
                true
            }
            if (stale) sql.exec("DELETE FROM sync_pending WHERE kind = ? AND record_json = ?", listOf(kind, row[1] as String))
        }
        sql.exec("DELETE FROM sync_state WHERE key = 'seeded'")
    }
}
