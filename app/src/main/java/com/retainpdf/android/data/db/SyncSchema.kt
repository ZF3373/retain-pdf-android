package com.retainpdf.android.data.db

/**
 * 同步记账表与触发器,与电脑版 v17–v56 迁移一致(格式 7)。
 * 触发器把业务表的增删改记成「哪个实体变了」;应用别的设备的改动时
 * sync_apply_guard 里有一行,触发器不记;可缺的外键置空时记进 sync_missing_refs,目标到了补上。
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
            parent_kind TEXT,
            parent_key TEXT,
            PRIMARY KEY(kind, entity_key)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS sync_missing_refs (
            table_name TEXT NOT NULL,
            row_id TEXT NOT NULL,
            column_name TEXT NOT NULL,
            target TEXT NOT NULL,
            PRIMARY KEY(table_name, row_id, column_name)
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
        TriggerTable("item_references", "document", "item_id"),
        TriggerTable("item_creators", "document", "item_id"),
        TriggerTable("item_files", "document", "item_id"),
        TriggerTable("item_title_suggestions", "document", "item_id"),
        TriggerTable("item_tags", "document", "item_id"),
        TriggerTable("item_relations", "document", "subject_item_id"),
        TriggerTable("collections", "collection", "collection_id"),
        TriggerTable("collection_items", "collection_member", "collection_id || '|' || item_id"),
        TriggerTable("tags", "tag", "tag_id"),
        TriggerTable("jobs", "job", "job_id"),
        TriggerTable("artifacts", "job", "job_id"),
        TriggerTable("job_artifact_entries", "job", "job_id"),
        TriggerTable("job_stage_history", "job", "job_id"),
        TriggerTable("pipeline_attempts", "job", "job_id"),
        TriggerTable("pipeline_stages", "job", "job_id"),
        TriggerTable("pipeline_units", "job", "job_id"),
        TriggerTable("pipeline_dispatches", "job", "job_id"),
        TriggerTable("events", "job", "job_id"),
        TriggerTable("glossaries", "glossary", "glossary_id"),
        TriggerTable("item_notes", "book_note", "item_id"),
        TriggerTable("item_annotations", "book_highlight", "item_id"),
        TriggerTable("ask_conversation_messages", "ask_message", "message_id"),
        TriggerTable("ask_memories", "ask_memory", "memory_id"),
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
        for (event in listOf("insert", "update")) {
            for (itemType in listOf("document" to "NEW.item_type NOT IN ('note', 'annotation')", "note" to "NEW.item_type IN ('note', 'annotation')")) {
                val suffix = if (itemType.first == "document") "" else "_mark"
                val kindExpr = if (itemType.first == "document") {
                    "'document'"
                } else {
                    "CASE NEW.item_type WHEN 'note' THEN 'book_note' ELSE 'book_highlight' END"
                }
                out += """
                    CREATE TRIGGER IF NOT EXISTS sync_dirty_library_items${suffix}_$event AFTER ${event.uppercase()} ON library_items
                    WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard) AND ${itemType.second}
                    BEGIN
                        INSERT INTO sync_dirty(kind, entity_key, changed_at)
                        VALUES($kindExpr, NEW.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                        ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
                    END
                """.trimIndent()
            }
        }
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_library_items_delete AFTER DELETE ON library_items
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard) AND OLD.item_type NOT IN ('note', 'annotation')
            BEGIN
                INSERT INTO sync_dirty(kind, entity_key, changed_at)
                VALUES('document', OLD.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_library_items_mark_delete AFTER DELETE ON library_items
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard) AND OLD.item_type IN ('note', 'annotation')
            BEGIN
                INSERT INTO sync_dirty(kind, entity_key, changed_at)
                VALUES(CASE OLD.item_type WHEN 'note' THEN 'book_note' ELSE 'book_highlight' END, OLD.item_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_ask_conversations_insert AFTER INSERT ON ask_conversations
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard)
            BEGIN
                INSERT INTO sync_dirty(kind, entity_key, changed_at)
                VALUES('ask_conversation', NEW.conversation_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_ask_conversations_update AFTER UPDATE ON ask_conversations
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard)
            BEGIN
                INSERT INTO sync_dirty(kind, entity_key, changed_at)
                VALUES('ask_conversation', NEW.conversation_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_ask_conversations_delete AFTER DELETE ON ask_conversations
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard) AND (OLD.parent_id IS NULL OR EXISTS (SELECT 1 FROM ask_conversations WHERE conversation_id = OLD.parent_id))
            BEGIN
                INSERT INTO sync_dirty(kind, entity_key, changed_at)
                VALUES('ask_conversation', OLD.conversation_id, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
                ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_dirty_ask_conversations_cascade AFTER DELETE ON ask_conversations
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard) AND OLD.parent_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM ask_conversations WHERE conversation_id = OLD.parent_id)
            BEGIN
                DELETE FROM sync_dirty WHERE kind = 'ask_conversation' AND entity_key = OLD.conversation_id;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS item_notes_remove_item AFTER DELETE ON item_notes
            BEGIN DELETE FROM library_items WHERE item_id = OLD.item_id AND item_type = 'note'; END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS item_annotations_remove_item AFTER DELETE ON item_annotations
            BEGIN DELETE FROM library_items WHERE item_id = OLD.item_id AND item_type = 'annotation'; END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS ask_main_archive_before_document_delete BEFORE DELETE ON item_files
            BEGIN
                UPDATE ask_conversations
                SET status = 'archived', updated_at = strftime('%Y-%m-%dT%H:%M:%SZ', 'now')
                WHERE kind = 'main' AND status = 'open' AND document_id = OLD.file_id;
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS item_files_item_required_insert BEFORE INSERT ON item_files WHEN NEW.item_id IS NULL
            BEGIN SELECT RAISE(ABORT, 'item_files.item_id is required'); END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS item_files_item_required_update BEFORE UPDATE OF item_id ON item_files WHEN NEW.item_id IS NULL
            BEGIN SELECT RAISE(ABORT, 'item_files.item_id is required'); END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS library_items_inherit_owner AFTER INSERT ON library_items
            BEGIN
                UPDATE library_items SET owner_user_id = COALESCE(
                    (SELECT u.owner_user_id FROM uploads u WHERE u.content_hash = NEW.item_id ORDER BY u.uploaded_at LIMIT 1),
                    owner_user_id
                ) WHERE item_id = NEW.item_id AND owner_user_id = 'local';
            END
        """.trimIndent()
        out += """
            CREATE TRIGGER IF NOT EXISTS events_assign_uid AFTER INSERT ON events WHEN NEW.event_uid = ''
            BEGIN UPDATE events SET event_uid = lower(hex(randomblob(16))) WHERE job_id = NEW.job_id AND seq = NEW.seq; END
        """.trimIndent()
        for ((table, pk, columns) in SOFT_REF_TABLES) {
            val updates = columns.joinToString(", ") { it.first }
            val remembers = columns.joinToString("\n") { (column, _, _) ->
                """
                INSERT OR REPLACE INTO sync_missing_refs(table_name, row_id, column_name, target)
                SELECT '$table', NEW.$pk, '$column', OLD.$column WHERE OLD.$column IS NOT NULL AND NEW.$column IS NULL;
                """.trimIndent()
            }
            out += """
                CREATE TRIGGER IF NOT EXISTS sync_refs_${table}_remember AFTER UPDATE OF $updates ON $table
                WHEN EXISTS (SELECT 1 FROM sync_apply_guard)
                BEGIN
                $remembers
                END
            """.trimIndent()
            for ((column, _, _) in columns) {
                out += """
                    CREATE TRIGGER IF NOT EXISTS sync_refs_${table}_${column}_forget AFTER UPDATE OF $column ON $table
                    WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard)
                    BEGIN DELETE FROM sync_missing_refs WHERE table_name = '$table' AND row_id = NEW.$pk AND column_name = '$column'; END
                """.trimIndent()
            }
        }
        out += """
            CREATE TRIGGER IF NOT EXISTS sync_refs_ask_conversations_status_forget AFTER UPDATE OF status ON ask_conversations
            WHEN NOT EXISTS (SELECT 1 FROM sync_apply_guard)
            BEGIN DELETE FROM sync_missing_refs WHERE table_name = 'ask_conversations' AND row_id = NEW.conversation_id AND column_name = 'status'; END
        """.trimIndent()
        return out
    }

    /** 可缺的外键:(表, 主键列, [(列, 指向的表, 指向的列)])。与 local_view.rs 的 soft_refs 一致。 */
    val SOFT_REF_TABLES: List<Triple<String, String, List<Triple<String, String, String>>>> = listOf(
        Triple(
            "ask_conversations", "conversation_id",
            listOf(
                Triple("forked_from_message_id", "ask_conversation_messages", "message_id"),
                Triple("document_id", "item_files", "file_id"),
            ),
        ),
        Triple(
            "ask_conversation_messages", "message_id",
            listOf(
                Triple("side_conversation_id", "ask_conversations", "conversation_id"),
                Triple("document_id", "item_files", "file_id"),
            ),
        ),
        Triple(
            "ask_memories", "memory_id",
            listOf(
                Triple("superseded_by", "ask_memories", "memory_id"),
                Triple("source_conversation_id", "ask_conversations", "conversation_id"),
                Triple("source_message_id", "ask_conversation_messages", "message_id"),
            ),
        ),
        Triple(
            "item_notes", "item_id",
            listOf(
                Triple("source_conversation_id", "ask_conversations", "conversation_id"),
                Triple("source_message_id", "ask_conversation_messages", "message_id"),
                Triple("translation_version_id", "translation_versions", "version_id"),
            ),
        ),
        Triple(
            "item_annotations", "item_id",
            listOf(Triple("translation_version_id", "translation_versions", "version_id")),
        ),
    )
}
