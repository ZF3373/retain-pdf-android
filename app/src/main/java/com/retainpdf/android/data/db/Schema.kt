package com.retainpdf.android.data.db

/**
 * 与电脑版 retainpdf-db 相同的表结构(同步涉及的全部表 + 记账表)。
 * 电脑版迁移 v01–v29 的最终形态;这里直接建最终列集,语义一致:
 * 同步按「两边都有的列」取值,多余的列忽略、缺的列用默认值。
 */
object Schema {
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
        CREATE TABLE IF NOT EXISTS jobs (
            job_id TEXT PRIMARY KEY,
            workflow TEXT NOT NULL,
            status_json TEXT NOT NULL,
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
            runtime_json TEXT,
            failure_json TEXT,
            document_id TEXT,
            run_generation INTEGER NOT NULL DEFAULT 0,
            worker_identity TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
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
        CREATE TABLE IF NOT EXISTS documents (
            document_id TEXT PRIMARY KEY,
            title TEXT NOT NULL DEFAULT '',
            authors_json TEXT NOT NULL DEFAULT '[]',
            year INTEGER,
            doi TEXT NOT NULL DEFAULT '',
            source_filename TEXT NOT NULL,
            page_count INTEGER NOT NULL DEFAULT 0,
            bytes INTEGER NOT NULL DEFAULT 0,
            active_job_id TEXT,
            reading_status TEXT NOT NULL DEFAULT 'unread',
            added_at TEXT NOT NULL,
            last_opened_at TEXT,
            updated_at TEXT NOT NULL,
            active_version_id TEXT,
            owner_user_id TEXT NOT NULL DEFAULT 'local'
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_documents_added_at ON documents(added_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS favorites (
            favorite_id TEXT PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            job_id TEXT NOT NULL REFERENCES jobs(job_id) ON DELETE RESTRICT,
            page_idx INTEGER NOT NULL,
            block_id TEXT NOT NULL,
            char_start INTEGER,
            char_end INTEGER,
            kind TEXT NOT NULL DEFAULT 'sentence',
            quote_text TEXT NOT NULL,
            translated_quote_text TEXT NOT NULL DEFAULT '',
            note TEXT NOT NULL DEFAULT '',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            asset_id TEXT NOT NULL DEFAULT '',
            rect_json TEXT NOT NULL DEFAULT ''
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_favorites_document ON favorites(document_id, page_idx)",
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
        CREATE TABLE IF NOT EXISTS collection_documents (
            collection_id TEXT NOT NULL REFERENCES collections(collection_id) ON DELETE CASCADE,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            added_at TEXT NOT NULL,
            PRIMARY KEY(collection_id, document_id)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS assets (
            asset_id TEXT PRIMARY KEY,
            mime TEXT NOT NULL,
            bytes INTEGER NOT NULL,
            width INTEGER,
            height INTEGER,
            created_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS ai_conversations (
            conversation_id TEXT PRIMARY KEY,
            title TEXT NOT NULL DEFAULT '',
            document_id TEXT REFERENCES documents(document_id) ON DELETE SET NULL,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            head_id TEXT NOT NULL DEFAULT '',
            agent_runtime_id TEXT NOT NULL DEFAULT '',
            agent_session_cursor TEXT NOT NULL DEFAULT '',
            agent_session_revision INTEGER NOT NULL DEFAULT 0,
            agent_session_updated_at TEXT NOT NULL DEFAULT ''
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_ai_conversations_updated ON ai_conversations(updated_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS ai_messages (
            message_id TEXT PRIMARY KEY,
            conversation_id TEXT NOT NULL REFERENCES ai_conversations(conversation_id) ON DELETE CASCADE,
            seq INTEGER NOT NULL,
            role TEXT NOT NULL,
            content TEXT NOT NULL,
            citations_json TEXT NOT NULL DEFAULT '[]',
            tool_trace_json TEXT NOT NULL DEFAULT '[]',
            model TEXT NOT NULL DEFAULT '',
            created_at TEXT NOT NULL,
            parent_id TEXT NOT NULL DEFAULT '',
            finish_reason TEXT NOT NULL DEFAULT '',
            UNIQUE(conversation_id, seq)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_ai_messages_parent ON ai_messages(conversation_id, parent_id)",
        """
        CREATE TABLE IF NOT EXISTS document_operations (
            operation_id TEXT PRIMARY KEY,
            conversation_id TEXT REFERENCES ai_conversations(conversation_id) ON DELETE SET NULL,
            request_message_id TEXT NOT NULL DEFAULT '',
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            base_job_id TEXT NOT NULL,
            base_version_id TEXT,
            intent_summary TEXT NOT NULL,
            status TEXT NOT NULL,
            current_attempt INTEGER NOT NULL,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS document_operation_attempts (
            operation_id TEXT NOT NULL REFERENCES document_operations(operation_id) ON DELETE CASCADE,
            attempt INTEGER NOT NULL,
            dispatch_id TEXT NOT NULL UNIQUE,
            program_sha256 TEXT NOT NULL,
            manifest_json TEXT NOT NULL,
            state_json TEXT NOT NULL,
            status TEXT NOT NULL,
            dispatch_intent_at TEXT,
            dispatch_receipt_json TEXT,
            terminal_receipt_at TEXT,
            candidate_pdf_sha256 TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            retry_idempotency_key TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(operation_id, attempt)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS document_operation_events (
            operation_id TEXT NOT NULL REFERENCES document_operations(operation_id) ON DELETE CASCADE,
            seq INTEGER NOT NULL,
            attempt INTEGER NOT NULL,
            ts TEXT NOT NULL,
            event TEXT NOT NULL,
            status TEXT NOT NULL,
            payload_json TEXT NOT NULL DEFAULT '{}',
            PRIMARY KEY(operation_id, seq)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS document_versions (
            version_id TEXT PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            base_version_id TEXT REFERENCES document_versions(version_id) ON DELETE SET NULL,
            operation_id TEXT NOT NULL UNIQUE REFERENCES document_operations(operation_id) ON DELETE CASCADE,
            source_job_id TEXT NOT NULL DEFAULT '',
            artifact_key TEXT NOT NULL,
            content_sha256 TEXT NOT NULL,
            status TEXT NOT NULL,
            created_at TEXT NOT NULL,
            committed_at TEXT
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS document_title_state (
            document_id TEXT PRIMARY KEY REFERENCES documents(document_id) ON DELETE CASCADE,
            source TEXT NOT NULL DEFAULT 'filename'
                CHECK(source IN ('filename', 'pdf_metadata', 'ocr', 'ai', 'user')),
            locked INTEGER NOT NULL DEFAULT 0 CHECK(locked IN (0, 1)),
            suggestion_id TEXT,
            updated_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS document_metadata_suggestions (
            suggestion_id TEXT PRIMARY KEY,
            document_id TEXT NOT NULL REFERENCES documents(document_id) ON DELETE CASCADE,
            source_job_id TEXT,
            artifact_sha256 TEXT NOT NULL,
            fields_json TEXT NOT NULL DEFAULT '["title"]',
            candidates_json TEXT NOT NULL,
            selected_title TEXT NOT NULL,
            generation_method TEXT NOT NULL DEFAULT 'deterministic',
            needs_ai_review INTEGER NOT NULL DEFAULT 0 CHECK(needs_ai_review IN (0, 1)),
            status TEXT NOT NULL DEFAULT 'completed' CHECK(status IN ('completed', 'applied')),
            applied_at TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS agent_calculation_runs (
            calculation_id TEXT PRIMARY KEY,
            conversation_id TEXT NOT NULL REFERENCES ai_conversations(conversation_id) ON DELETE CASCADE,
            request_message_id TEXT NOT NULL DEFAULT '',
            document_id TEXT,
            job_id TEXT,
            tool_name TEXT NOT NULL,
            tool_call_id TEXT NOT NULL DEFAULT '',
            input_refs_json TEXT NOT NULL,
            input_sha256 TEXT NOT NULL,
            status TEXT NOT NULL CHECK(status IN ('running', 'completed', 'failed')),
            result_summary TEXT,
            failure_summary TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            finished_at TEXT
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS agent_calculation_artifacts (
            artifact_id TEXT PRIMARY KEY,
            calculation_id TEXT NOT NULL REFERENCES agent_calculation_runs(calculation_id) ON DELETE CASCADE,
            kind TEXT NOT NULL,
            sha256 TEXT NOT NULL,
            relative_path TEXT NOT NULL,
            mime_type TEXT NOT NULL,
            size_bytes INTEGER NOT NULL CHECK(size_bytes >= 0),
            created_at TEXT NOT NULL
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
}
