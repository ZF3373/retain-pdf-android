use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{bail, Context, Result};
use retainpdf_data::db::Db;
use retainpdf_data::sync::SyncEngine;
use rusqlite::{params, Connection};

fn conn(root: &Path) -> Result<Connection> {
    let conn = Connection::open(root.join("db").join("jobs.db"))?;
    conn.execute_batch("PRAGMA foreign_keys=ON;")?;
    Ok(conn)
}

fn write(root: &Path, relative: &str, bytes: &[u8]) -> Result<()> {
    let path = root.join(relative);
    fs::create_dir_all(path.parent().unwrap())?;
    fs::write(path, bytes)?;
    Ok(())
}

fn add_book(root: &Path, document_id: &str, job_id: &str, upload_id: &str, status: &str) -> Result<()> {
    write(root, &format!("uploads/{upload_id}/book.pdf"), b"%PDF source")?;
    write(root, &format!("documents/{document_id}/thumbnail.jpg"), b"jpeg")?;
    write(root, &format!("documents/{document_id}/merged/joined.pdf"), b"%PDF merged")?;
    write(root, &format!("documents/{document_id}/pages/page-001.png"), b"png")?;
    write(root, &format!("jobs/{job_id}/source/book.pdf"), b"%PDF source")?;
    write(root, &format!("jobs/{job_id}/ocr/normalized/document.v1.json"), br#"{"pages":[]}"#)?;
    write(root, &format!("jobs/{job_id}/translated/page-001.json"), br#"[{"t":"x"}]"#)?;
    write(root, &format!("jobs/{job_id}/rendered/book-translated.pdf"), b"%PDF translated")?;
    write(root, &format!("jobs/{job_id}/rendered/typst/book-overlays/book-overlay.pdf"), b"%PDF overlay")?;
    write(root, &format!("jobs/{job_id}/rendered/typst/cache/scratch.bin"), b"cache")?;
    write(root, &format!("jobs/{job_id}/artifacts/render_prewarm/prewarm.json"), b"{}")?;
    write(root, &format!("jobs/{job_id}/artifacts/render_prewarm/render_source_prewarm_manifest.json"), b"{\"blocks\":[]}")?;
    write(root, &format!("jobs/{job_id}/artifacts/{job_id}-layout.docx"), b"docx")?;
    write(root, &format!("jobs/{job_id}/phone/pages/page-001.png"), b"phone-page")?;
    let db = conn(root)?;
    let root_text = root.to_string_lossy().to_string();
    db.execute(
        "INSERT INTO uploads(upload_id, filename, stored_path, bytes, page_count, uploaded_at, developer_mode, content_hash)
         VALUES(?1, 'book.pdf', ?2, 11, 3, '2026-10-01T00:00:00Z', 0, ?3)",
        params![upload_id, format!("uploads/{upload_id}/book.pdf"), document_id],
    )?;
    db.execute(
        "INSERT INTO library_items(item_id, item_type, created_at, updated_at)
         VALUES(?1, 'reference', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![document_id],
    )?;
    db.execute(
        "INSERT INTO item_references(item_id, title, title_source, title_locked) VALUES(?1, 'Book', 'user', 1)",
        params![document_id],
    )?;
    db.execute(
        "INSERT INTO item_creators(item_id, position, role, literal) VALUES(?1, 0, 'author', 'Author A')",
        params![document_id],
    )?;
    db.execute(
        "INSERT INTO item_files(file_id, source_filename, page_count, bytes, active_job_id, added_at, updated_at, item_id)
         VALUES(?1, 'book.pdf', 3, 11, ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z', ?1)",
        params![document_id, job_id],
    )?;
    db.execute(
        "INSERT INTO jobs(job_id, workflow, status, created_at, updated_at, upload_id, pid, command_json, request_json, log_tail_json, document_id)
         VALUES(?1, 'book', ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z', ?3, 4242, ?4, '{}', '[]', ?5)",
        params![
            job_id,
            status,
            upload_id,
            format!("[\"python\", \"--spec\", \"{root_text}/jobs/{job_id}/specs/translate.spec.json\"]"),
            document_id
        ],
    )?;
    db.execute(
        "INSERT INTO job_stage_history(job_id, seq, stage, enter_at, exit_at, terminal_status)
         VALUES(?1, 0, 'translate', '2026-10-01T00:00:00Z', '2026-10-01T00:01:00Z', 'succeeded')",
        params![job_id],
    )?;
    for (key, path) in [
        ("source_pdf", format!("jobs/{job_id}/source/book.pdf")),
        ("translated_pdf", format!("jobs/{job_id}/rendered/book-translated.pdf")),
        ("typst_render_pdf", format!("jobs/{job_id}/rendered/typst/book-overlays/book-overlay.pdf")),
        ("job_root", format!("jobs/{job_id}")),
    ] {
        db.execute(
            "INSERT INTO job_artifact_entries(job_id, artifact_key, artifact_group, artifact_kind, relative_path, content_type, ready, created_at, updated_at)
             VALUES(?1, ?2, 'g', 'k', ?3, 'application/pdf', 1, 't', 't')",
            params![job_id, key, path],
        )?;
    }
    db.execute(
        "INSERT INTO pipeline_attempts(job_id, attempt, generation, status, worker_id, created_at, updated_at)
         VALUES(?1, 1, 1, 'succeeded', 'w', 't', 't')",
        params![job_id],
    )?;
    db.execute(
        "INSERT INTO pipeline_stages(job_id, attempt, stage_key, stage_order, generation, status, created_at, updated_at)
         VALUES(?1, 1, 'translate', 1, 1, 'succeeded', 't', 't')",
        params![job_id],
    )?;
    db.execute(
        "INSERT INTO pipeline_units(job_id, attempt, stage_key, unit_key, unit_order, generation, status, page_index, page_hash, committed_at, updated_at)
         VALUES(?1, 1, 'translate', 'page-1', 1, 1, 'committed', 0, 'abc', 't', 't')",
        params![job_id],
    )?;
    Ok(())
}

fn add_glossary(root: &Path, glossary_id: &str) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO glossaries(glossary_id, name, description, source_lang, target_lang, enabled, entries_json, created_at, updated_at)
         VALUES(?1, 'Terms', '', 'en', 'zh', 1, ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![glossary_id, r#"[{"source":"quantum","target":"量子","note":"","level":"","match_mode":"","context":""}]"#],
    )?;
    Ok(())
}

fn add_tag(root: &Path, tag_id: &str, name: &str, document_id: &str) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO tags(tag_id, name, color, created_at, updated_at)
         VALUES(?1, ?2, '#ff8800', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![tag_id, name],
    )?;
    db.execute(
        "INSERT INTO item_tags(item_id, tag_id, added_at) VALUES(?1, ?2, '2026-10-01T00:00:00Z')",
        params![document_id, tag_id],
    )?;
    Ok(())
}

fn add_note(root: &Path, note_id: &str, document_id: &str, body: &str, page: i64) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at)
         VALUES(?1, 'note', ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![note_id, document_id],
    )?;
    db.execute(
        "INSERT INTO item_notes(item_id, file_id, pane, page, quote_exact, body)
         VALUES(?1, ?2, 'translated', ?3, 'quoted text', ?4)",
        params![note_id, document_id, page, body],
    )?;
    Ok(())
}

fn add_highlight(root: &Path, item_id: &str, document_id: &str) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO library_items(item_id, item_type, parent_item_id, created_at, updated_at)
         VALUES(?1, 'annotation', ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![item_id, document_id],
    )?;
    db.execute(
        "INSERT INTO item_annotations(item_id, file_id, annotation_type, color, pane, page, rects_json, sort_y, quote_exact)
         VALUES(?1, ?2, 'highlight', 'yellow', 'translated', 1, '[{\"x\":0.1,\"y\":0.2,\"w\":0.5,\"h\":0.03}]', 0.2, 'highlighted words')",
        params![item_id, document_id],
    )?;
    Ok(())
}

fn add_conversation(root: &Path, conversation_id: &str, document_id: Option<&str>) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO ask_conversations(conversation_id, kind, status, title, document_id, created_at, updated_at)
         VALUES(?1, 'main', 'open', 'Chat about the book', ?2, '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![conversation_id, document_id],
    )?;
    Ok(())
}

fn add_message(root: &Path, message_id: &str, conversation_id: &str, seq: i64, role: &str, text: &str, order_key: &str) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO ask_conversation_messages(message_id, conversation_id, seq, role, text, created_at, status, order_key)
         VALUES(?1, ?2, ?3, ?4, ?5, '2026-10-01T00:00:00Z', 'complete', ?6)",
        params![message_id, conversation_id, seq, role, text, order_key],
    )?;
    Ok(())
}

fn add_memory(root: &Path, memory_id: &str, document_id: &str, text: &str) -> Result<()> {
    let db = conn(root)?;
    db.execute(
        "INSERT INTO ask_memories(memory_id, scope, document_id, category, text, status, origin, created_at, updated_at)
         VALUES(?1, 'book', ?2, 'preference', ?3, 'active', 'user', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z')",
        params![memory_id, document_id, text],
    )?;
    Ok(())
}

fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 3 {
        bail!("usage: interop-check <command> <args...>");
    }
    let root_of = |name: &str| -> Result<PathBuf> {
        let root = PathBuf::from(name);
        fs::create_dir_all(&root)?;
        Ok(fs::canonicalize(root)?)
    };
    match args[1].as_str() {
        "init" => {
            let root = root_of(&args[2])?;
            let db = Db::new(root.join("db").join("jobs.db"), root.clone());
            db.init()?;
            println!("ok");
        }
        "add-book" => {
            let root = root_of(&args[2])?;
            add_book(&root, &args[3], &args[4], &args[5], &args[6])?;
            println!("ok");
        }
        "add-glossary" => {
            let root = root_of(&args[2])?;
            add_glossary(&root, &args[3])?;
            println!("ok");
        }
        "add-tag" => {
            let root = root_of(&args[2])?;
            add_tag(&root, &args[3], &args[4], &args[5])?;
            println!("ok");
        }
        "add-note" => {
            let root = root_of(&args[2])?;
            add_note(&root, &args[3], &args[4], &args[5], args[6].parse()?)?;
            println!("ok");
        }
        "add-highlight" => {
            let root = root_of(&args[2])?;
            add_highlight(&root, &args[3], &args[4])?;
            println!("ok");
        }
        "add-conversation" => {
            let root = root_of(&args[2])?;
            let document = args.get(4).map(String::as_str).filter(|id| !id.is_empty());
            add_conversation(&root, &args[3], document)?;
            println!("ok");
        }
        "add-message" => {
            let root = root_of(&args[2])?;
            add_message(&root, &args[3], &args[4], args[5].parse()?, &args[6], &args[7], &args[8])?;
            println!("ok");
        }
        "add-memory" => {
            let root = root_of(&args[2])?;
            add_memory(&root, &args[3], &args[4], &args[5])?;
            println!("ok");
        }
        "edit-title" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute(
                "UPDATE item_references SET title = ?1 WHERE item_id = ?2",
                params![args[4], args[3]],
            )?;
            db.execute(
                "UPDATE library_items SET updated_at = '2026-10-02T00:00:00Z' WHERE item_id = ?1",
                params![args[3]],
            )?;
            println!("ok");
        }
        "edit-status" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute(
                "UPDATE item_files SET reading_status = ?1, updated_at = '2026-10-02T00:00:00Z' WHERE file_id = ?2",
                params![args[4], args[3]],
            )?;
            println!("ok");
        }
        "edit-note" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute("UPDATE item_notes SET body = ?1 WHERE item_id = ?2", params![args[4], args[3]])?;
            db.execute(
                "UPDATE library_items SET updated_at = '2026-10-02T00:00:00Z' WHERE item_id = ?1",
                params![args[3]],
            )?;
            println!("ok");
        }
        "trash-note" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute(
                "UPDATE library_items SET deleted_at = '2026-10-02T00:00:00Z', updated_at = '2026-10-02T00:00:00Z' WHERE item_id = ?1",
                params![args[3]],
            )?;
            println!("ok");
        }
        "delete-note" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute("DELETE FROM library_items WHERE item_id = ?1", params![args[3]])?;
            println!("ok");
        }
        "delete-conversation" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            db.execute("DELETE FROM ask_conversations WHERE conversation_id = ?1", params![args[3]])?;
            println!("ok");
        }
        "delete-doc" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            let document_id = &args[3];
            let job_ids: Vec<String> = {
                let mut stmt = db.prepare("SELECT job_id FROM jobs WHERE document_id = ?1")?;
                let rows = stmt.query_map(params![document_id], |row| row.get(0))?;
                rows.collect::<std::result::Result<_, _>>()?
            };
            for job_id in &job_ids {
                db.execute("DELETE FROM jobs WHERE job_id = ?1", params![job_id])?;
            }
            db.execute("DELETE FROM library_items WHERE item_id = ?1", params![document_id])?;
            println!("ok");
        }
        "sync" => {
            let root = root_of(&args[2])?;
            let folder = fs::canonicalize(&args[3])?;
            let name = &args[4];
            let db = Db::new(root.join("db").join("jobs.db"), root.clone());
            db.init()?;
            let engine = SyncEngine::new(db, &root, &folder, name)?;
            let report = engine.run_cycle().context("run_cycle")?;
            println!("{}", serde_json::to_string(&report)?);
        }
        "sync-eager" => {
            let root = root_of(&args[2])?;
            let folder = fs::canonicalize(&args[3])?;
            let name = &args[4];
            let db = Db::new(root.join("db").join("jobs.db"), root.clone());
            db.init()?;
            let policy = retainpdf_data::sync::MaintenancePolicy {
                every: chrono::Duration::zero(),
                compact_after_segments: 4,
                retire_grace: chrono::Duration::zero(),
                repack_below: 0.5,
                refresh_states: chrono::Duration::zero(),
                keep_deleted: chrono::Duration::days(90),
            };
            let engine = SyncEngine::new(db, &root, &folder, name)?.with_policy(policy);
            let report = engine.run_cycle().context("run_cycle")?;
            println!("{}", serde_json::to_string(&report)?);
        }
        "sync-webdav" => {
            let root = root_of(&args[2])?;
            let url = &args[3];
            let username = &args[4];
            let password = &args[5];
            let name = &args[6];
            let db = Db::new(root.join("db").join("jobs.db"), root.clone());
            db.init()?;
            let config = retainpdf_data::sync::WebDavConfig {
                url: url.clone(),
                username: username.clone(),
                password: password.clone(),
            };
            let backend = retainpdf_data::sync::WebDavBackend::new(&config, &root.join("sync-work"))?;
            let engine = SyncEngine::with_backend(db, &root, Box::new(backend), name)?;
            let report = engine.run_cycle().context("run_cycle")?;
            println!("{}", serde_json::to_string(&report)?);
        }
        "dump" => {
            let root = root_of(&args[2])?;
            let db = conn(&root)?;
            let mut out = serde_json::Map::new();
            for (table, order) in [
                ("library_items", "item_id"),
                ("item_references", "item_id"),
                ("item_creators", "item_id, position"),
                ("item_files", "file_id"),
                ("item_tags", "item_id, tag_id"),
                ("item_relations", "subject_item_id, relation, object_item_id"),
                ("tags", "tag_id"),
                ("uploads", "upload_id"),
                ("jobs", "job_id"),
                ("job_stage_history", "job_id, seq"),
                ("job_artifact_entries", "job_id, artifact_key"),
                ("pipeline_attempts", "job_id, attempt"),
                ("pipeline_stages", "job_id, attempt, stage_key"),
                ("pipeline_units", "job_id, attempt, stage_key, unit_key"),
                ("glossaries", "glossary_id"),
                ("collections", "collection_id"),
                ("collection_items", "collection_id, item_id"),
                ("item_notes", "item_id"),
                ("item_annotations", "item_id"),
                ("ask_conversations", "conversation_id"),
                ("ask_conversation_messages", "conversation_id, seq"),
                ("ask_memories", "memory_id"),
            ] {
                let mut stmt = db.prepare(&format!("SELECT * FROM {table} ORDER BY {order}"))?;
                let names: Vec<String> = stmt.column_names().iter().map(|s| s.to_string()).collect();
                let rows = stmt.query_map([], |row| {
                    let mut map = serde_json::Map::new();
                    for (index, name) in names.iter().enumerate() {
                        let value: rusqlite::types::Value = row.get(index)?;
                        let json = match value {
                            rusqlite::types::Value::Null => serde_json::Value::Null,
                            rusqlite::types::Value::Integer(v) => serde_json::Value::from(v),
                            rusqlite::types::Value::Real(v) => serde_json::Value::from(v),
                            rusqlite::types::Value::Text(v) => serde_json::Value::String(v),
                            rusqlite::types::Value::Blob(v) => serde_json::Value::String(format!("blob:{}", v.len())),
                        };
                        map.insert(name.clone(), json);
                    }
                    Ok(serde_json::Value::Object(map))
                })?;
                let rows: Vec<serde_json::Value> = rows.collect::<std::result::Result<_, _>>()?;
                out.insert(table.to_string(), serde_json::Value::Array(rows));
            }
            println!("{}", serde_json::to_string(&out)?);
        }
        other => bail!("unknown command {other}"),
    }
    Ok(())
}
