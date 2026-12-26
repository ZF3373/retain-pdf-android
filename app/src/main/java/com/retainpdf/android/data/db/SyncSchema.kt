package com.retainpdf.android.data.db

/**
 * 同步记账表与触发器,与电脑版 v17–v20 迁移一致。
 * 触发器把业务表的增删改记成「哪个实体变了」;应用别的设备的改动时
 * sync_apply_guard 里有一行,触发器不记。
 */
object SyncSchema {
    val CREATE_STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS sync_state (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        """
        CREATE TABLE IF NOT EXISTS sync_dirty (
            kind TEXT NOT NULL,
            entity_key TEXT NOT NULL,
            changed_at TEXT NOT NULL,
            PRIMARY KEY(kind, entity_key)
        )
        """.trimIndent(),
        "CREATE TABLE IF NOT EXISTS sync_apply_guard (singleton INTEGER PRIMARY KEY CHECK(singleton = 1))",
        """
        CREATE TABLE IF NOT EXISTS sync_entities (
            kind TEXT NOT NULL,
            entity_key TEXT NOT NULL,
            clock TEXT NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            digest TEXT NOT NULL DEFAULT '',
            base_json TEXT NOT NULL DEFAULT '',
            clocks_json TEXT NOT NULL DEFAULT '{}',
            PRIMARY KEY(kind, entity_key)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS sync_entity_files (
            kind TEXT NOT NULL,
            entity_key TEXT NOT NULL,
            path TEXT NOT NULL,
            sha256 TEXT NOT NULL,
            PRIMARY KEY(kind, entity_key, path)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_sync_entity_files_path ON sync_entity_files(path)",
        "CREATE TABLE IF NOT EXISTS sync_cursors (device_id TEXT PRIMARY KEY, segment INTEGER NOT NULL)",
        """
        CREATE TABLE IF NOT EXISTS sync_pending (
            kind TEXT NOT NULL,
            entity_key TEXT NOT NULL,
            clock TEXT NOT NULL,
            record_json TEXT NOT NULL,
            reason TEXT NOT NULL,
            attempts INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(kind, entity_key)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS sync_file_cache (
            path TEXT PRIMARY KEY,
            size INTEGER NOT NULL,
            mtime_ns INTEGER NOT NULL,
            sha256 TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS sync_blobs (
            sha256 TEXT NOT NULL,
            device TEXT NOT NULL,
            segment INTEGER NOT NULL,
            offset INTEGER NOT NULL,
            length INTEGER NOT NULL,
            PRIMARY KEY(sha256, device, segment)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_sync_blobs_pack ON sync_blobs(device, segment)",
        """
        CREATE TABLE IF NOT EXISTS sync_own_records (
            kind TEXT NOT NULL,
            entity_key TEXT NOT NULL,
            segment INTEGER NOT NULL,
            PRIMARY KEY(kind, entity_key)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_sync_own_records_segment ON sync_own_records(segment)",
        """
        CREATE TABLE IF NOT EXISTS sync_retired_packs (
            device TEXT NOT NULL,
            segment INTEGER NOT NULL,
            since TEXT NOT NULL,
            PRIMARY KEY(device, segment)
        )
        """.trimIndent(),
    )

    private data class TriggerTable(val table: String, val kind: String, val keyExpr: String)

    private val TABLES = listOf(
        TriggerTable("uploads", "upload", "upload_id"),
        TriggerTable("documents", "document", "document_id"),
        TriggerTable("document_title_state", "document", "document_id"),
        TriggerTable("document_metadata_suggestions", "document", "document_id"),
        TriggerTable("collections", "collection", "collection_id"),
        TriggerTable("collection_documents", "collection_member", "collection_id || '|' || document_id"),
        TriggerTable("favorites", "favorite", "favorite_id"),
        TriggerTable("jobs", "job", "job_id"),
        TriggerTable("artifacts", "job", "job_id"),
        TriggerTable("job_artifact_entries", "job", "job_id"),
        TriggerTable("pipeline_attempts", "job", "job_id"),
        TriggerTable("pipeline_stages", "job", "job_id"),
        TriggerTable("pipeline_units", "job", "job_id"),
        TriggerTable("pipeline_dispatches", "job", "job_id"),
        TriggerTable("events", "job", "job_id"),
        TriggerTable("glossaries", "glossary", "glossary_id"),
        TriggerTable("assets", "asset", "asset_id"),
        TriggerTable("ai_conversations", "conversation", "conversation_id"),
        TriggerTable("ai_messages", "conversation", "conversation_id"),
        TriggerTable("agent_calculation_runs", "calculation", "calculation_id"),
        TriggerTable("agent_calculation_artifacts", "calculation", "calculation_id"),
        TriggerTable("document_operations", "operation", "operation_id"),
        TriggerTable("document_operation_attempts", "operation", "operation_id"),
        TriggerTable("document_operation_events", "operation", "operation_id"),
        TriggerTable("document_versions", "operation", "operation_id"),
    )

    fun triggerStatements(): List<String> {
        val out = mutableListOf<String>()
        for (entry in TABLES) {
            val table = entry.table
            val kind = entry.kind
            for (event in listOf("insert", "update", "delete")) {
                val rowPrefix = if (event == "delete") "OLD" else "NEW"
                val key = entry.keyExpr.split(" || ").joinToString(" || ") { part ->
                    val trimmed = part.trim()
                    if (trimmed.startsWith("'")) trimmed else "$rowPrefix.$trimmed"
                }
                out += """
                    CREATE TRIGGER IF NOT EXISTS sync_dirty_${table}_$event AFTER ${event.uppercase()} ON $table
                    WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard)
                    BEGIN
                        INSERT INTO sync_dirty(kind, entity_key, changed_at)
                        VALUES('$kind', $key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                        ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
                    END
                """.trimIndent()
            }
        }
        return out
    }
}
