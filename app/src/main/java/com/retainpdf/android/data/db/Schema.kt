package com.retainpdf.android.data.db

/**
 * 与电脑版 retainpdf-db 相同的表结构(同步涉及的全部表)。
 * 电脑版 v36–v56 迁移后的形态(同步格式 7):书是「条目 library_items + 明细表」,
 * 笔记、高亮也是条目;任务状态存纯文本;阅读页的对话、消息、记忆各自成表。
 * 同步按「两边都有的列」取值,多余的列忽略、缺的列用默认值。
 */
object Schema {
    /** 本机表结构的版本(记在 sync_state 的 schema_version,升级后重放等待区)。 */
    const val SCHEMA_VERSION = 56

    /** jobs 建表语句;老库升级时同一份定义换个表名重建(老系统 SQLite 不支持 DROP COLUMN)。 */
    fun jobsTable(name: String): String = """
        CREATE TABLE IF NOT EXISTS "$name" (
            job_id TEXT PRIMARY KEY,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            started_at TEXT,
            finished_at TEXT,
            upload_id TEXT,
            pid INTEGER,
            command_json TEXT NOT NULL,
            request_json TEXT NOT NULL,
            error TEXT,
            stage TEXT,
            stage_detail TEXT,
            progress_current INTEGER,
            progress_total INTEGER,
            log_tail_json TEXT NOT NULL,
            result_json TEXT,
            failure_json TEXT,
            document_id TEXT,
            run_generation INTEGER NOT NULL DEFAULT 0,
            worker_identity TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local',
            status TEXT NOT NULL DEFAULT 'queued',
            workflow TEXT NOT NULL DEFAULT 'book',
            parent_job_id TEXT REFERENCES jobs(job_id) ON DELETE SET NULL,
            stage_entered_at TEXT,
            last_error_at TEXT,
            retry_count INTEGER NOT NULL DEFAULT 0,
            last_retry_at TEXT
        )
    """.trimIndent()

    val CREATE_STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS uploads (
            upload_id TEXT PRIMARY KEY,
            filename TEXT NOT NULL,
            stored_path TEXT NOT NULL,
            bytes INTEGER NOT NULL,
            page_count INTEGER NOT NULL,
            uploaded_at TEXT NOT NULL,
            developer_mode INTEGER NOT NULL,
            content_hash TEXT NOT NULL DEFAULT '',
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS library_items (
            item_id TEXT PRIMARY KEY,
            item_type TEXT NOT NULL CHECK (item_type IN ('reference', 'note', 'annotation') OR item_type LIKE 'plugin:%'),
            parent_item_id TEXT REFERENCES library_items(item_id) ON DELETE CASCADE,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            deleted_at TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_library_items_created ON library_items(created_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS item_references (
            item_id TEXT PRIMARY KEY REFERENCES library_items(item_id) ON DELETE CASCADE,
            csl_type TEXT NOT NULL DEFAULT 'document',
            title TEXT NOT NULL DEFAULT '',
            title_source TEXT NOT NULL DEFAULT 'filename',
            title_locked INTEGER NOT NULL DEFAULT 0 CHECK (title_locked IN (0, 1)),
            title_suggestion_id TEXT,
            short_title TEXT NOT NULL DEFAULT '',
            issued TEXT NOT NULL DEFAULT '',
            year INTEGER,
            container_title TEXT NOT NULL DEFAULT '',
            volume TEXT NOT NULL DEFAULT '',
            issue TEXT NOT NULL DEFAULT '',
            pages TEXT NOT NULL DEFAULT '',
            publisher TEXT NOT NULL DEFAULT '',
            doi TEXT NOT NULL DEFAULT '',
            isbn TEXT NOT NULL DEFAULT '',
            url TEXT NOT NULL DEFAULT '',
            language TEXT NOT NULL DEFAULT '',
            abstract TEXT NOT NULL DEFAULT '',
            extra_csl_json TEXT NOT NULL DEFAULT '{}' JSON_VALID_CHECK
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_creators (
            item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            position INTEGER NOT NULL,
            role TEXT NOT NULL DEFAULT 'author',
            family TEXT NOT NULL DEFAULT '',
            given TEXT NOT NULL DEFAULT '',
            literal TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(item_id, position)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_files (
            file_id TEXT PRIMARY KEY,
            source_filename TEXT NOT NULL,
            page_count INTEGER NOT NULL DEFAULT 0,
            bytes INTEGER NOT NULL DEFAULT 0,
            active_job_id TEXT,
            reading_status TEXT NOT NULL DEFAULT 'unread',
            added_at TEXT NOT NULL,
            last_opened_at TEXT,
            updated_at TEXT NOT NULL,
            item_id TEXT REFERENCES library_items(item_id) ON DELETE CASCADE,
            chosen_version_id TEXT REFERENCES translation_versions(version_id) ON DELETE SET NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_item_files_added ON item_files(added_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS item_title_suggestions (
            suggestion_id TEXT PRIMARY KEY,
            item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            source_job_id TEXT,
            artifact_sha256 TEXT NOT NULL,
            fields_json TEXT NOT NULL DEFAULT '["title"]',
            candidates_json TEXT NOT NULL,
            selected_title TEXT NOT NULL,
            generation_method TEXT NOT NULL DEFAULT 'deterministic',
            needs_ai_review INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'completed',
            applied_at TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS tags (
            tag_id TEXT PRIMARY KEY,
            name TEXT NOT NULL CHECK (length(trim(name)) > 0),
            color TEXT NOT NULL DEFAULT '' CHECK (color = '' OR (length(color) = 7 AND color GLOB '#[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]')),
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_tags (
            item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            tag_id TEXT NOT NULL REFERENCES tags(tag_id) ON DELETE CASCADE,
            added_at TEXT NOT NULL,
            PRIMARY KEY(item_id, tag_id)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_relations (
            subject_item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            relation TEXT NOT NULL CHECK (relation IN ('related', 'cites', 'derived_from')),
            object_item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            created_at TEXT NOT NULL,
            PRIMARY KEY(subject_item_id, relation, object_item_id),
            CHECK (subject_item_id <> object_item_id)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_notes (
            item_id TEXT PRIMARY KEY REFERENCES library_items(item_id) ON DELETE CASCADE,
            file_id TEXT NOT NULL REFERENCES item_files(file_id) ON DELETE CASCADE,
            pane TEXT NOT NULL CHECK (pane IN ('source', 'translated')),
            page INTEGER NOT NULL CHECK (page >= 1),
            translation_version_id TEXT REFERENCES translation_versions(version_id) ON DELETE SET NULL,
            block_id TEXT,
            point_x REAL CHECK (point_x IS NULL OR (point_x >= 0 AND point_x <= 1)),
            point_y REAL CHECK (point_y IS NULL OR (point_y >= 0 AND point_y <= 1)),
            quote_exact TEXT NOT NULL DEFAULT '',
            body TEXT NOT NULL,
            source_conversation_id TEXT REFERENCES ask_conversations(conversation_id) ON DELETE SET NULL,
            source_message_id TEXT REFERENCES ask_conversation_messages(message_id) ON DELETE SET NULL,
            important INTEGER NOT NULL DEFAULT 0 CHECK (important IN (0, 1)),
            CHECK ((point_x IS NULL) = (point_y IS NULL))
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_item_notes_file ON item_notes(file_id, page)",
        """
        CREATE TABLE IF NOT EXISTS item_annotations (
            item_id TEXT PRIMARY KEY REFERENCES library_items(item_id) ON DELETE CASCADE,
            file_id TEXT NOT NULL REFERENCES item_files(file_id) ON DELETE CASCADE,
            annotation_type TEXT NOT NULL CHECK (annotation_type IN ('highlight')),
            color TEXT NOT NULL CHECK (color IN ('yellow')),
            pane TEXT NOT NULL CHECK (pane IN ('source', 'translated')),
            page INTEGER NOT NULL CHECK (page >= 1),
            translation_version_id TEXT REFERENCES translation_versions(version_id) ON DELETE SET NULL,
            block_id TEXT,
            rects_json TEXT NOT NULL,
            sort_y REAL NOT NULL CHECK (sort_y >= 0 AND sort_y <= 1),
            quote_exact TEXT NOT NULL DEFAULT '',
            important INTEGER NOT NULL DEFAULT 0 CHECK (important IN (0, 1))
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_item_annotations_file ON item_annotations(file_id, page)",
        // 手写只在本机保存，不注册同步触发器。译文按任务区分，原文的 job_id 为空串。
        """
        CREATE TABLE IF NOT EXISTS local_ink_strokes (
            document_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            pane TEXT NOT NULL,
            job_id TEXT NOT NULL,
            page INTEGER NOT NULL,
            seq INTEGER NOT NULL,
            color INTEGER NOT NULL,
            width REAL NOT NULL,
            points BLOB NOT NULL,
            PRIMARY KEY(document_id, pane, job_id, page, seq)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS local_ink_photos (
            document_id TEXT NOT NULL, pane TEXT NOT NULL, job_id TEXT NOT NULL,
            page INTEGER NOT NULL, seq INTEGER NOT NULL, image BLOB NOT NULL,
            PRIMARY KEY(document_id, pane, job_id, page, seq),
            FOREIGN KEY(document_id, pane, job_id, page, seq)
                REFERENCES local_ink_strokes(document_id, pane, job_id, page, seq) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS local_ink_recordings (
            id INTEGER PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            pane TEXT NOT NULL, job_id TEXT NOT NULL, page INTEGER NOT NULL,
            created INTEGER NOT NULL, duration INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS local_ink_audio (
            recording INTEGER NOT NULL REFERENCES local_ink_recordings(id) ON DELETE CASCADE,
            part INTEGER NOT NULL, data BLOB NOT NULL,
            PRIMARY KEY(recording, part)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS item_note_versions (
            seq INTEGER PRIMARY KEY,
            item_id TEXT NOT NULL REFERENCES item_notes(item_id) ON DELETE CASCADE,
            body TEXT NOT NULL,
            replaced_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS translation_versions (
            version_id TEXT PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES item_files(file_id) ON DELETE CASCADE,
            base_version_id TEXT,
            origin TEXT NOT NULL DEFAULT '',
            label TEXT NOT NULL DEFAULT '',
            hidden_at TEXT,
            created_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS collections (
            collection_id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            parent_id TEXT REFERENCES collections(collection_id) ON DELETE SET NULL,
            sort_order INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NOT NULL,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS collection_items (
            collection_id TEXT NOT NULL REFERENCES collections(collection_id) ON DELETE CASCADE,
            item_id TEXT NOT NULL REFERENCES library_items(item_id) ON DELETE CASCADE,
            added_at TEXT NOT NULL,
            PRIMARY KEY(collection_id, item_id)
        )
        """.trimIndent(),
        jobsTable("jobs"),
        "CREATE INDEX IF NOT EXISTS idx_jobs_updated_at ON jobs(updated_at DESC)",
        "CREATE INDEX IF NOT EXISTS idx_jobs_upload_id ON jobs(upload_id)",
        """
        CREATE TABLE IF NOT EXISTS artifacts (
            job_id TEXT PRIMARY KEY,
            artifacts_json TEXT NOT NULL,
            FOREIGN KEY(job_id) REFERENCES jobs(job_id) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS job_artifact_entries (
            job_id TEXT NOT NULL,
            artifact_key TEXT NOT NULL,
            artifact_group TEXT NOT NULL,
            artifact_kind TEXT NOT NULL,
            relative_path TEXT NOT NULL,
            file_name TEXT,
            content_type TEXT NOT NULL,
            ready INTEGER NOT NULL,
            size_bytes INTEGER,
            checksum TEXT,
            source_stage TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            PRIMARY KEY(job_id, artifact_key),
            FOREIGN KEY(job_id) REFERENCES jobs(job_id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_job_artifact_entries_job_id ON job_artifact_entries(job_id)",
        """
        CREATE TABLE IF NOT EXISTS job_stage_history (
            job_id TEXT NOT NULL REFERENCES jobs(job_id) ON DELETE CASCADE,
            seq INTEGER NOT NULL,
            stage TEXT NOT NULL,
            detail TEXT,
            enter_at TEXT NOT NULL,
            exit_at TEXT,
            duration_ms INTEGER,
            terminal_status TEXT,
            progress_current INTEGER,
            progress_total INTEGER,
            PRIMARY KEY(job_id, seq)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS events (
            job_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            ts TEXT NOT NULL,
            level TEXT NOT NULL,
            stage TEXT,
            stage_detail TEXT,
            provider TEXT,
            provider_stage TEXT,
            event TEXT NOT NULL,
            event_type TEXT,
            progress_current INTEGER,
            progress_total INTEGER,
            payload_json TEXT,
            retry_count INTEGER,
            elapsed_ms INTEGER,
            message TEXT NOT NULL,
            event_uid TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(job_id, seq)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_events_job_seq ON events(job_id, seq)",
        "CREATE UNIQUE INDEX IF NOT EXISTS idx_events_uid ON events(event_uid) WHERE event_uid <> ''",
        """
        CREATE TABLE IF NOT EXISTS glossaries (
            glossary_id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            description TEXT NOT NULL DEFAULT '',
            source_lang TEXT NOT NULL DEFAULT '',
            target_lang TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL DEFAULT 1,
            entries_json TEXT NOT NULL,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_glossaries_updated_at ON glossaries(updated_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS ask_conversations (
            conversation_id TEXT PRIMARY KEY,
            kind TEXT NOT NULL CHECK (kind IN ('main', 'side')),
            parent_id TEXT REFERENCES ask_conversations(conversation_id) ON DELETE CASCADE,
            forked_from_message_id TEXT REFERENCES ask_conversation_messages(message_id) ON DELETE SET NULL,
            status TEXT NOT NULL CHECK (status IN ('open', 'closed', 'archived')),
            title TEXT NOT NULL DEFAULT '',
            summary TEXT,
            document_id TEXT REFERENCES item_files(file_id) ON DELETE SET NULL,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            closed_at TEXT,
            CHECK ((kind = 'main') = (parent_id IS NULL)),
            CHECK (kind = 'side' OR status IN ('open', 'archived'))
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_ask_conversations_updated ON ask_conversations(updated_at DESC)",
        "CREATE UNIQUE INDEX IF NOT EXISTS idx_ask_conversations_one_open_main ON ask_conversations(COALESCE(document_id, '')) WHERE kind = 'main' AND status = 'open'",
        "CREATE INDEX IF NOT EXISTS idx_ask_conversations_main_document ON ask_conversations(document_id, status) WHERE kind = 'main'",
        """
        CREATE TABLE IF NOT EXISTS ask_conversation_messages (
            message_id TEXT PRIMARY KEY,
            conversation_id TEXT NOT NULL REFERENCES ask_conversations(conversation_id) ON DELETE CASCADE,
            seq INTEGER NOT NULL CHECK (seq >= 1),
            role TEXT NOT NULL CHECK (role IN ('user', 'assistant', 'side_summary')),
            text TEXT NOT NULL,
            thought TEXT,
            usage_json TEXT,
            agent_id TEXT,
            side_conversation_id TEXT REFERENCES ask_conversations(conversation_id) ON DELETE SET NULL,
            document_id TEXT REFERENCES item_files(file_id) ON DELETE SET NULL,
            job_id TEXT,
            version_id TEXT,
            pane TEXT CHECK (pane IS NULL OR pane IN ('source', 'translated')),
            page INTEGER CHECK (page IS NULL OR page >= 1),
            selection_json TEXT,
            client_message_id TEXT,
            created_at TEXT NOT NULL,
            superseded_at TEXT,
            edited_from TEXT,
            session_id TEXT,
            extra_selections_json TEXT,
            status TEXT NOT NULL DEFAULT 'complete' CHECK (status IN ('streaming', 'complete', 'cancelled', 'failed', 'interrupted')),
            blocks_json TEXT,
            error_json TEXT,
            order_key TEXT,
            UNIQUE(conversation_id, client_message_id),
            UNIQUE(conversation_id, seq)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS ask_memories (
            memory_id TEXT PRIMARY KEY,
            scope TEXT NOT NULL CHECK (scope IN ('user', 'book')),
            document_id TEXT REFERENCES item_files(file_id) ON DELETE CASCADE,
            category TEXT NOT NULL CHECK (category IN ('preference', 'background', 'style', 'progress', 'term', 'conclusion', 'other')),
            text TEXT NOT NULL CHECK (length(trim(text)) > 0),
            status TEXT NOT NULL CHECK (status IN ('active', 'superseded', 'deleted')),
            superseded_by TEXT REFERENCES ask_memories(memory_id) ON DELETE SET NULL,
            origin TEXT NOT NULL CHECK (origin IN ('agent', 'user')),
            agent_id TEXT,
            source_conversation_id TEXT REFERENCES ask_conversations(conversation_id) ON DELETE SET NULL,
            source_message_id TEXT REFERENCES ask_conversation_messages(message_id) ON DELETE SET NULL,
            source_job_id TEXT,
            source_page INTEGER CHECK (source_page IS NULL OR source_page >= 1),
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            deleted_at TEXT,
            CHECK ((scope = 'book') = (document_id IS NOT NULL))
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS pipeline_attempts (
            job_id TEXT NOT NULL REFERENCES jobs(job_id) ON DELETE CASCADE,
            attempt INTEGER NOT NULL,
            generation INTEGER NOT NULL,
            status TEXT NOT NULL,
            worker_id TEXT NOT NULL,
            current_stage TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            finished_at TEXT,
            auto_resume_count INTEGER NOT NULL DEFAULT 0,
            auto_resume_progress INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(job_id, attempt)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS pipeline_stages (
            job_id TEXT NOT NULL,
            attempt INTEGER NOT NULL,
            stage_key TEXT NOT NULL,
            stage_order INTEGER NOT NULL,
            generation INTEGER NOT NULL,
            status TEXT NOT NULL,
            last_committed_unit_key TEXT,
            last_committed_unit_order INTEGER,
            last_page_hash TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            finished_at TEXT,
            raw_stage TEXT,
            substage TEXT,
            stage_detail TEXT,
            progress_current INTEGER,
            progress_total INTEGER,
            progress_unit TEXT,
            producer_seq INTEGER,
            observation_payload_json TEXT NOT NULL DEFAULT '{}',
            PRIMARY KEY(job_id, attempt, stage_key),
            FOREIGN KEY(job_id, attempt) REFERENCES pipeline_attempts(job_id, attempt) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS pipeline_units (
            job_id TEXT NOT NULL,
            attempt INTEGER NOT NULL,
            stage_key TEXT NOT NULL,
            unit_key TEXT NOT NULL,
            unit_order INTEGER NOT NULL,
            generation INTEGER NOT NULL,
            producer_generation INTEGER,
            status TEXT NOT NULL,
            page_index INTEGER,
            page_hash TEXT NOT NULL,
            payload_json TEXT NOT NULL DEFAULT '{}',
            committed_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            PRIMARY KEY(job_id, attempt, stage_key, unit_key),
            FOREIGN KEY(job_id, attempt, stage_key)
                REFERENCES pipeline_stages(job_id, attempt, stage_key) ON DELETE CASCADE
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS pipeline_dispatches (
            job_id TEXT NOT NULL,
            attempt INTEGER NOT NULL,
            stage_key TEXT NOT NULL,
            dispatch_key TEXT NOT NULL,
            generation INTEGER NOT NULL,
            provider TEXT NOT NULL,
            operation TEXT NOT NULL,
            request_hash TEXT NOT NULL,
            status TEXT NOT NULL,
            receipt_json TEXT,
            ambiguity_reason TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            receipted_at TEXT,
            PRIMARY KEY(job_id, attempt, dispatch_key),
            FOREIGN KEY(job_id, attempt) REFERENCES pipeline_attempts(job_id, attempt) ON DELETE CASCADE
        )
        """.trimIndent(),
    )

    private const val JSON_CHECK = "CHECK (json_valid(extra_csl_json))"

    /**
     * 老系统(HarmonyOS 4 / Android 12-)的系统 SQLite 可能没编 JSON1,没有 json_valid 函数;
     * 探测一下,没有就去掉那条 CHECK(写入侧本来就只存合法 JSON,同步协议不受影响)。
     */
    fun createStatements(hasJson1: Boolean): List<String> {
        val replacement = if (hasJson1) JSON_CHECK else ""
        return CREATE_STATEMENTS.map { it.replace("JSON_VALID_CHECK", replacement) }
    }
}
