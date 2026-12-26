SELECT 'DOC', document_id, title, reading_status FROM documents;
SELECT 'STATE', key, substr(value,1,300) FROM sync_state WHERE key IN ('last_run','device_id','enabled','transport','webdav_url');
SELECT 'PENDING', COUNT(*) FROM sync_pending;
