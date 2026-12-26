package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.db.Sql
import org.json.JSONObject

/** 本机记录的实体版本更新:导出或应用之后调用。 */
data class SyncEntityUpdate(
    val kind: String,
    val key: String,
    val clock: String,
    val deleted: Boolean,
    val digest: String,
    val baseJson: String,
    val clocksJson: String,
    val files: List<Pair<String, String>>,
)

sealed class ApplyOutcome {
    object Applied : ApplyOutcome()
    data class MissingParent(val reason: String) : ApplyOutcome()
}

/**
 * 同步的数据库一侧,与电脑版 database/retainpdf-db/src/db/sync.rs 一致。
 * 根表按主键 upsert,子表先删后插;外键检查推迟到提交。
 */
class SyncDb(private val sql: Sql) {
    private data class TableInfo(val columns: List<String>, val primaryKey: List<String>)

    private val tableInfoCache = HashMap<String, TableInfo>()

    fun stateGet(key: String): String? =
        sql.query("SELECT value FROM sync_state WHERE key = ?", listOf(key))
            .rows.firstOrNull()?.firstOrNull()?.toString()

    fun stateSet(key: String, value: String) {
        sql.exec(
            "INSERT INTO sync_state(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(key, value),
        )
    }

    fun forgetFolder() {
        sql.transaction {
            for (table in listOf(
                "sync_entities", "sync_entity_files", "sync_cursors", "sync_pending",
                "sync_blobs", "sync_own_records", "sync_retired_packs",
            )) {
                sql.exec("DELETE FROM $table")
            }
            sql.exec(
                "DELETE FROM sync_state WHERE key IN ('segment', 'seeded', 'device_written', 'maintained_at', 'states_read_at') OR key LIKE 'base:%'",
            )
        }
    }

    fun blobLocations(sha256: String): List<BlobLocation> =
        sql.query(
            """
            SELECT b.device, b.segment, b.offset, b.length,
                   EXISTS(SELECT 1 FROM sync_retired_packs r WHERE r.device = b.device AND r.segment = b.segment) AS retired
            FROM sync_blobs b WHERE b.sha256 = ?
            ORDER BY retired, b.segment DESC, b.device
            """.trimIndent(),
            listOf(sha256),
        ).rows.map { row ->
            BlobLocation(
                row[0] as String,
                (row[1] as Number).toLong(),
                (row[2] as Number).toLong(),
                (row[3] as Number).toLong(),
                (row[4] as Number).toLong() != 0L,
            )
        }

    fun blobAvailable(sha256: String): Boolean = blobLocations(sha256).any { !it.retired }

    fun recordBlobs(device: String, segment: Long, index: List<Triple<String, Long, Long>>) {
        sql.transaction {
            for ((sha, offset, length) in index) {
                sql.exec(
                    "INSERT OR IGNORE INTO sync_blobs(sha256, device, segment, offset, length) VALUES(?, ?, ?, ?, ?)",
                    listOf(sha, device, segment, offset, length),
                )
            }
        }
    }

    fun forgetPack(device: String, segment: Long) {
        sql.exec("DELETE FROM sync_blobs WHERE device = ? AND segment = ?", listOf(device, segment))
    }

    fun devicePacks(device: String): Map<Long, List<Triple<String, Long, Long>>> {
        val out = linkedMapOf<Long, MutableList<Triple<String, Long, Long>>>()
        sql.query(
            "SELECT segment, sha256, offset, length FROM sync_blobs WHERE device = ? ORDER BY segment, offset",
            listOf(device),
        ).rows.forEach { row ->
            val segment = (row[0] as Number).toLong()
            out.getOrPut(segment) { mutableListOf() } += Triple(
                row[1] as String,
                (row[2] as Number).toLong(),
                (row[3] as Number).toLong(),
            )
        }
        return out
    }

    fun setRetiredPacks(device: String, packs: List<Pair<Long, String>>) {
        sql.transaction {
            sql.exec("DELETE FROM sync_retired_packs WHERE device = ?", listOf(device))
            for ((segment, since) in packs) {
                sql.exec(
                    "INSERT OR REPLACE INTO sync_retired_packs(device, segment, since) VALUES(?, ?, ?)",
                    listOf(device, segment, since),
                )
            }
        }
    }

    fun retiredPacks(device: String): List<Pair<Long, String>> =
        sql.query(
            "SELECT segment, since FROM sync_retired_packs WHERE device = ? ORDER BY segment",
            listOf(device),
        ).rows.map { (it[0] as Number).toLong() to it[1] as String }

    fun neededBlobs(): Set<String> {
        val out = sortedSetOf<String>()
        sql.query("SELECT DISTINCT sha256 FROM sync_entity_files").rows.forEach { out += it[0] as String }
        sql.query("SELECT record_json FROM sync_pending").rows.forEach { row ->
            try {
                val value = JSONObject(row[0] as String)
                value.optJSONArray("files")?.let { arr ->
                    for (index in 0 until arr.length()) {
                        arr.getJSONObject(index).optString("sha256", "").takeIf { it.isNotEmpty() }?.let { out += it }
                    }
                }
            } catch (e: Exception) {
            }
        }
        return out
    }

    fun pathsWithSha(sha256: String): List<String> =
        sql.query("SELECT DISTINCT path FROM sync_entity_files WHERE sha256 = ?", listOf(sha256))
            .rows.map { it[0] as String }

    fun noteOwnRecords(entities: List<Pair<String, String>>, segment: Long) {
        sql.transaction {
            for ((kind, key) in entities) {
                sql.exec(
                    "INSERT INTO sync_own_records(kind, entity_key, segment) VALUES(?, ?, ?) ON CONFLICT(kind, entity_key) DO UPDATE SET segment = excluded.segment",
                    listOf(kind, key, segment),
                )
            }
        }
    }

    fun ownRecords(): List<Triple<String, String, Long>> =
        sql.query("SELECT kind, entity_key, segment FROM sync_own_records ORDER BY segment")
            .rows.map { Triple(it[0] as String, it[1] as String, (it[2] as Number).toLong()) }

    fun clearOwnRecords() {
        sql.exec("DELETE FROM sync_own_records")
    }

    fun pendingSummary(limit: Int): Pair<Int, List<SyncPending>> {
        val total = (sql.query("SELECT COUNT(*) FROM sync_pending").rows[0][0] as Number).toInt()
        val items = sql.query(
            "SELECT kind, entity_key, clock, '', reason, attempts FROM sync_pending ORDER BY clock LIMIT ?",
            listOf(limit.toLong()),
        ).rows.map { row ->
            SyncPending(
                row[0] as String, row[1] as String, row[2] as String, row[3] as String,
                row[4] as String, (row[5] as Number).toLong(),
            )
        }
        return total to items
    }

    fun seed(kinds: List<String>): Int {
        var total = 0
        sql.transaction {
            for (kind in kinds) {
                val spec = EntitySpec.spec(kind) ?: throw IllegalArgumentException("unknown sync kind: $kind")
                val root = spec[0]
                val key = root.keyColumns.joinToString(" || '|' || ") { "\"$it\"" }
                sql.exec(
                    "INSERT OR IGNORE INTO sync_dirty(kind, entity_key, changed_at) SELECT '$kind', $key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now') FROM \"${root.name}\"",
                )
                total += 1
            }
        }
        return total
    }

    fun dirty(limit: Int): List<SyncDirty> =
        sql.query(
            "SELECT kind, entity_key, changed_at FROM sync_dirty ORDER BY changed_at, kind, entity_key LIMIT ?",
            listOf(limit.toLong()),
        ).rows.map { SyncDirty(it[0] as String, it[1] as String, it[2] as String) }

    fun clearDirty(dirty: SyncDirty) {
        sql.exec(
            "DELETE FROM sync_dirty WHERE kind = ? AND entity_key = ? AND changed_at = ?",
            listOf(dirty.kind, dirty.key, dirty.changedAt),
        )
    }

    fun dirtySince(kind: String, key: String): String? =
        sql.query(
            "SELECT changed_at FROM sync_dirty WHERE kind = ? AND entity_key = ?",
            listOf(kind, key),
        ).rows.firstOrNull()?.get(0)?.toString()

    /** 读出一个实体的全部行;根行不存在为 null。 */
    fun readEntity(kind: String, key: String): SyncRows? {
        val spec = EntitySpec.spec(kind) ?: throw IllegalArgumentException("unknown sync kind: $kind")
        val parts = EntitySpec.splitKey(kind, key) ?: throw IllegalArgumentException("invalid $kind key: $key")
        return sql.transaction {
            val out = linkedMapOf<String, List<JSONObject>>()
            for ((index, table) in spec.withIndex()) {
                val rows = readRows(table.name, table.keyColumns, parts.take(table.keyColumns.size))
                if (index == 0 && rows.isEmpty()) return@transaction null
                out[table.name] = rows
            }
            out
        }
    }

    fun entityState(kind: String, key: String): SyncEntityState? {
        val row = sql.query(
            "SELECT clock, deleted, digest, base_json, clocks_json FROM sync_entities WHERE kind = ? AND entity_key = ?",
            listOf(kind, key),
        ).rows.firstOrNull() ?: return null
        val files = sql.query(
            "SELECT path, sha256 FROM sync_entity_files WHERE kind = ? AND entity_key = ? ORDER BY path",
            listOf(kind, key),
        ).rows.map { it[0] as String to it[1] as String }
        return SyncEntityState(
            clock = row[0] as String,
            deleted = (row[1] as Number).toLong() != 0L,
            digest = row[2] as String,
            baseJson = row[3] as String,
            clocksJson = row[4] as String,
            files = files,
        )
    }

    fun recordEntity(update: SyncEntityUpdate) {
        sql.transaction { recordEntityInner(update) }
    }

    private fun recordEntityInner(update: SyncEntityUpdate) {
        sql.exec(
            """
            INSERT INTO sync_entities(kind, entity_key, clock, deleted, digest, base_json, clocks_json)
            VALUES(?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(kind, entity_key) DO UPDATE SET
                clock = excluded.clock, deleted = excluded.deleted, digest = excluded.digest,
                base_json = excluded.base_json, clocks_json = excluded.clocks_json
            """.trimIndent(),
            listOf(
                update.kind, update.key, update.clock, if (update.deleted) 1L else 0L,
                update.digest, update.baseJson, update.clocksJson,
            ),
        )
        sql.exec(
            "DELETE FROM sync_entity_files WHERE kind = ? AND entity_key = ?",
            listOf(update.kind, update.key),
        )
        for ((path, sha) in update.files) {
            sql.exec(
                "INSERT OR REPLACE INTO sync_entity_files(kind, entity_key, path, sha256) VALUES(?, ?, ?, ?)",
                listOf(update.kind, update.key, path, sha),
            )
        }
    }

    /** 写入别的设备发来的一个实体(rows 为 null 表示删除),并记下版本。 */
    fun applyEntity(update: SyncEntityUpdate, rows: SyncRows?): ApplyOutcome {
        val spec = EntitySpec.spec(update.kind) ?: throw IllegalArgumentException("unknown sync kind: ${update.kind}")
        val parts = EntitySpec.splitKey(update.kind, update.key)
            ?: throw IllegalArgumentException("invalid ${update.kind} key: ${update.key}")
        try {
            sql.transaction {
                sql.exec("PRAGMA defer_foreign_keys = ON")
                sql.exec("INSERT OR IGNORE INTO sync_apply_guard(singleton) VALUES(1)")
                val root = spec[0]
                if (rows == null) {
                    if (update.kind == "job") {
                        sql.exec("DELETE FROM favorites WHERE job_id = ?", listOf(parts[0]))
                    }
                    for (table in spec.drop(1).reversed()) {
                        sql.exec(
                            "DELETE FROM \"${table.name}\" WHERE ${whereClause(table.keyColumns)}",
                            parts.take(table.keyColumns.size),
                        )
                    }
                    sql.exec("DELETE FROM \"${root.name}\" WHERE ${whereClause(root.keyColumns)}", parts)
                } else {
                    val rootRows = rows[root.name] ?: emptyList()
                    if (rootRows.size != 1) {
                        throw IllegalArgumentException("${update.kind} ${update.key}: expected one ${root.name} row")
                    }
                    insertRow(root.name, tableInfo(root.name), rootRows[0], upsert = true)
                    for (table in spec.drop(1)) {
                        sql.exec(
                            "DELETE FROM \"${table.name}\" WHERE ${whereClause(table.keyColumns)}",
                            parts.take(table.keyColumns.size),
                        )
                    }
                    for (table in spec.drop(1)) {
                        val info = tableInfo(table.name)
                        for (row in rows[table.name] ?: emptyList()) {
                            insertRow(table.name, info, row, upsert = false)
                        }
                    }
                }
                sql.exec("DELETE FROM sync_apply_guard")
                recordEntityInner(update)
            }
            return ApplyOutcome.Applied
        } catch (e: ForeignKeyException) {
            return ApplyOutcome.MissingParent(e.message ?: "foreign key")
        }
    }

    fun fileShared(path: String, kind: String, key: String): Boolean {
        val count = sql.query(
            "SELECT COUNT(*) FROM sync_entity_files WHERE path = ? AND NOT (kind = ? AND entity_key = ?)",
            listOf(path, kind, key),
        ).rows[0][0] as Number
        return count.toLong() > 0
    }

    fun cursor(deviceId: String): Long =
        (sql.query("SELECT segment FROM sync_cursors WHERE device_id = ?", listOf(deviceId))
            .rows.firstOrNull()?.get(0) as? Number)?.toLong()?.coerceAtLeast(0) ?: 0

    fun setCursor(deviceId: String, segment: Long) {
        sql.exec(
            "INSERT INTO sync_cursors(device_id, segment) VALUES(?, ?) ON CONFLICT(device_id) DO UPDATE SET segment = excluded.segment",
            listOf(deviceId, segment),
        )
    }

    fun park(kind: String, key: String, clock: String, recordJson: String, reason: String) {
        sql.exec(
            """
            INSERT INTO sync_pending(kind, entity_key, clock, record_json, reason, attempts)
            VALUES(?, ?, ?, ?, ?, 1)
            ON CONFLICT(kind, entity_key) DO UPDATE SET
                clock = excluded.clock, record_json = excluded.record_json,
                reason = excluded.reason, attempts = sync_pending.attempts + 1
            WHERE excluded.clock >= sync_pending.clock
            """.trimIndent(),
            listOf(kind, key, clock, recordJson, reason),
        )
    }

    fun unpark(kind: String, key: String, clock: String) {
        sql.exec(
            "DELETE FROM sync_pending WHERE kind = ? AND entity_key = ? AND clock <= ?",
            listOf(kind, key, clock),
        )
    }

    fun pendingRecords(): List<SyncPending> =
        sql.query("SELECT kind, entity_key, clock, record_json, reason, attempts FROM sync_pending ORDER BY clock")
            .rows.map { row ->
                SyncPending(
                    row[0] as String, row[1] as String, row[2] as String,
                    row[3] as String, row[4] as String, (row[5] as Number).toLong(),
                )
            }

    fun cachedHash(path: String, size: Long, mtimeNs: Long): String? =
        sql.query(
            "SELECT sha256 FROM sync_file_cache WHERE path = ? AND size = ? AND mtime_ns = ?",
            listOf(path, size, mtimeNs),
        ).rows.firstOrNull()?.get(0)?.toString()

    fun cacheHash(path: String, size: Long, mtimeNs: Long, sha256: String) {
        sql.exec(
            "INSERT OR REPLACE INTO sync_file_cache(path, size, mtime_ns, sha256) VALUES(?, ?, ?, ?)",
            listOf(path, size, mtimeNs, sha256),
        )
    }

    private fun whereClause(columns: List<String>): String =
        columns.joinToString(" AND ") { "\"$it\" = ?" }

    private fun tableInfo(table: String): TableInfo {
        tableInfoCache[table]?.let { return it }
        val result = sql.query("PRAGMA table_info(\"$table\")")
        if (result.rows.isEmpty()) throw IllegalStateException("sync table missing: $table")
        val columns = mutableListOf<String>()
        val pk = mutableListOf<Pair<Long, String>>()
        for (row in result.rows) {
            val name = row[1] as String
            val pkIndex = (row[5] as Number).toLong()
            columns += name
            if (pkIndex > 0) pk += pkIndex to name
        }
        val info = TableInfo(columns, pk.sortedBy { it.first }.map { it.second })
        tableInfoCache[table] = info
        return info
    }

    private fun readRows(table: String, keyColumns: List<String>, key: List<String>): List<JSONObject> {
        val info = tableInfo(table)
        val order = if (info.primaryKey.isEmpty()) "rowid" else info.primaryKey.joinToString(", ") { "\"$it\"" }
        val result = sql.query(
            "SELECT * FROM \"$table\" WHERE ${whereClause(keyColumns)} ORDER BY $order",
            key,
        )
        val localOnly = EntitySpec.localOnlyColumns(table)
        return result.rows.map { row ->
            val obj = JSONObject()
            result.columns.forEachIndexed { index, name ->
                if (name !in localOnly) obj.put(name, Json.fromSql(row[index]))
            }
            obj
        }
    }

    private fun insertRow(table: String, info: TableInfo, row: JSONObject, upsert: Boolean) {
        val localOnly = EntitySpec.localOnlyColumns(table)
        val columns = info.columns.filter { row.has(it) && it !in localOnly }
        if (columns.isEmpty()) throw IllegalArgumentException("sync row for $table has no known columns")
        val names = columns.joinToString(", ") { "\"$it\"" }
        val marks = columns.joinToString(", ") { "?" }
        var statement = "INSERT INTO \"$table\" ($names) VALUES ($marks)"
        if (upsert && info.primaryKey.isNotEmpty()) {
            val updates = columns.filter { it !in info.primaryKey }
                .joinToString(", ") { "\"$it\" = excluded.\"$it\"" }
            val conflict = info.primaryKey.joinToString(", ") { "\"$it\"" }
            statement += if (updates.isEmpty()) {
                " ON CONFLICT($conflict) DO NOTHING"
            } else {
                " ON CONFLICT($conflict) DO UPDATE SET $updates"
            }
        }
        val values = columns.map { Json.toSql(row.get(it)) }
        sql.exec(statement, values)
    }
}
