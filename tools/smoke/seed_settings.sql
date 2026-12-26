INSERT INTO sync_state(key,value) VALUES('transport','webdav') ON CONFLICT(key) DO UPDATE SET value=excluded.value;
INSERT INTO sync_state(key,value) VALUES('webdav_url','http://10.0.2.2:8765/') ON CONFLICT(key) DO UPDATE SET value=excluded.value;
INSERT INTO sync_state(key,value) VALUES('device_name','Android 平板') ON CONFLICT(key) DO UPDATE SET value=excluded.value;
INSERT INTO sync_state(key,value) VALUES('enabled','1') ON CONFLICT(key) DO UPDATE SET value=excluded.value;
SELECT key,value FROM sync_state;
