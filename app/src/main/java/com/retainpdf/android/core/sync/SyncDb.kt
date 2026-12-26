package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import com.retainpdf.android.core.db.ConstraintException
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
    /** 写完标成待发送(本机自己算出来、别的设备还没有的内容)。 */
    val announce: Boolean = false,
)

sealed class ApplyOutcome {
    object Applied : ApplyOutcome()
    data class MissingParent(val reason: String) : ApplyOutcome()
    object ChangedLocally : ApplyOutcome()
    data class Refused(val reason: String) : ApplyOutcome()
}

/** 上级删了、跟着没了的内容。 */
data class SyncOrphan(
    val kind: String,
    val key: String,
    val clock: String,
    val baseJson: String,
    val clocksJson: String,
)

/**
 * 同步的数据库一侧,与电脑版 database/retainpdf-db/src/db/sync.rs 一致。
 * 根表按主键 upsert,子表先删后插(item_files、笔记、高亮按主键覆盖);外键检查推迟到提交。
 * 可缺的外键置空并记进 sync_missing_refs;消息按 order_key 在本机排;同一本书只开一个主对话。
 */
class SyncDb(private val sql: Sql) {
    private data class TableInfo(val columns: List<String>, val primaryKey: List<String>)

    private val tableInfoCache = HashMap<String, TableInfo>()

    /** 可缺的外键:(表, 主键列, [(列, 指向的表, 指向的列)])。与电脑版 local_view.rs 的 soft_refs 一致。 */
    private val softRefTables: List<Triple<String, String, List<Triple<String, String, String>>>> = listOf(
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
                "sync_blobs", "sync_own_records", "sync_retired_packs", "sync_missing_refs",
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
        val total = (sql.query("SELECT COUNT(*) FROM sync_pending p WHERE NOT ($DEAD_PARENT)").rows[0][0] as Number).toInt()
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
                val key = root.keyColumns.joinToString(" || '|' || ") { "r.\"$it\"" }
                sql.exec(
                    "INSERT OR IGNORE INTO sync_dirty(kind, entity_key, changed_at) SELECT '$kind', $key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now') FROM \"${root.name}\" r WHERE ${EntitySpec.rootFilter(kind)}",
                )
                total += 1
            }
        }
        return total
    }

    /** 本机有、同步记账里没有(也不在等待区)的这一种的编号。 */
    fun unrecorded(kind: String): List<String> {
        val spec = EntitySpec.spec(kind) ?: throw IllegalArgumentException("unknown sync kind: $kind")
        val root = spec[0]
        val key = root.keyColumns.joinToString(" || '|' || ") { "r.\"$it\"" }
        return sql.query(
            """
            SELECT $key AS k FROM "${root.name}" r WHERE ${EntitySpec.rootFilter(kind)}
               AND NOT EXISTS (SELECT 1 FROM sync_entities e WHERE e.kind = ? AND e.entity_key = $key)
               AND NOT EXISTS (SELECT 1 FROM sync_pending p WHERE p.kind = ? AND p.entity_key = $key)
             ORDER BY k
            """.trimIndent(),
            listOf(kind, kind),
        ).rows.map { it[0] as String }
    }

    /** 加入同步文件夹收尾:记过账、还没发过的都标成待发送,记下登记版本。 */
    fun finishJoining(seededJson: String, clock: String?) {
        sql.transaction {
            if (clock != null) {
                sql.exec(
                    "UPDATE sync_entities SET clock = ? WHERE deleted = 0 AND digest = '' AND clock < ?",
                    listOf(clock, clock),
                )
            }
            sql.exec(
                """
                INSERT OR IGNORE INTO sync_dirty(kind, entity_key, changed_at)
                SELECT kind, entity_key, strftime('%Y-%m-%dT%H:%M:%fZ', 'now') FROM sync_entities
                WHERE deleted = 0 AND digest = ''
                """.trimIndent(),
            )
            stateSet("seeded", seededJson)
            sql.exec("DELETE FROM sync_state WHERE key = 'rejoin_after_restore'")
        }
    }

    fun dropDirty(kind: String, key: String) {
        sql.exec("DELETE FROM sync_dirty WHERE kind = ? AND entity_key = ?", listOf(kind, key))
    }

    fun markDirty(kind: String, key: String) {
        sql.exec(
            """
            INSERT INTO sync_dirty(kind, entity_key, changed_at) VALUES(?, ?, strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
            ON CONFLICT(kind, entity_key) DO UPDATE SET changed_at = excluded.changed_at
            """.trimIndent(),
            listOf(kind, key),
        )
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
                if (index == 0) {
                    val known = sql.query(
                        "SELECT COUNT(*) FROM \"${table.name}\" WHERE ${whereClause(table.keyColumns)} AND ${EntitySpec.rootFilter(kind)}",
                        parts,
                    ).rows[0][0] as Number
                    if (known.toLong() == 0L) return@transaction null
                }
                out[table.name] = rows
            }
            restoreMissingRefs(out)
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
        val upgraded = rows?.let { current ->
            when (update.kind) {
                "job" -> SyncMerge.upgradeLegacyJob(current)
                "document", "collection_member" ->
                    SyncMerge.upgradeLegacyRecord(update.kind, current, emptyMap())?.first ?: current
                else -> current
            }
        }
        try {
            sql.transaction {
                sql.exec("PRAGMA defer_foreign_keys = ON")
                val changedMeanwhile = sql.query(
                    "SELECT EXISTS(SELECT 1 FROM sync_dirty WHERE kind = ? AND entity_key = ?)",
                    listOf(update.kind, update.key),
                ).rows[0][0] as Number
                if (changedMeanwhile.toLong() != 0L) return@transaction ApplyOutcome.ChangedLocally
                sql.exec("INSERT OR IGNORE INTO sync_apply_guard(singleton) VALUES(1)")
                val root = spec[0]
                val settled = mutableListOf<SyncParent>()
                if (upgraded == null) {
                    beforeDelete(update.kind, update.key)
                    val ofAnotherKind = sql.query(
                        "SELECT COUNT(*) FROM \"${root.name}\" WHERE ${whereClause(root.keyColumns)} AND NOT (${EntitySpec.rootFilter(update.kind)})",
                        parts,
                    ).rows[0][0] as Number
                    if (ofAnotherKind.toLong() == 0L) {
                        for (table in spec.drop(1).reversed()) {
                            sql.exec(
                                "DELETE FROM \"${table.name}\" WHERE ${whereClause(table.keyColumns)}",
                                parts.take(table.keyColumns.size),
                            )
                        }
                        sql.exec("DELETE FROM \"${root.name}\" WHERE ${whereClause(root.keyColumns)}", parts)
                    }
                } else {
                    val rootRows = upgraded[root.name] ?: emptyList()
                    if (rootRows.size != 1) {
                        throw IllegalArgumentException("${update.kind} ${update.key}: expected one ${root.name} row")
                    }
                    writeRow(root.name, rootRows[0], upsert = true, settled = settled)
                    for (table in spec.drop(1)) {
                        if (table.name in EntitySpec.UPSERT_CHILD_TABLES) continue
                        sql.exec(
                            "DELETE FROM \"${table.name}\" WHERE ${whereClause(table.keyColumns)}",
                            parts.take(table.keyColumns.size),
                        )
                    }
                    for (table in spec.drop(1)) {
                        val info = tableInfo(table.name)
                        val incoming = upgraded[table.name] ?: emptyList()
                        val upsert = table.name in EntitySpec.UPSERT_CHILD_TABLES
                        if (upsert) {
                            removeRowsNotIn(table.name, info, table.keyColumns, parts.take(table.keyColumns.size), incoming)
                        }
                        for (row in incoming) {
                            if (table.name == "item_notes") {
                                (row.opt("body") as? String)?.let { keepReplacedBody(update.key, it) }
                            }
                            writeRow(table.name, row, upsert = upsert, settled = settled)
                        }
                    }
                }
                sql.exec("DELETE FROM sync_apply_guard")
                recordEntityInner(update)
                if (update.announce) markDirty(update.kind, update.key)
                for ((kind, key) in settled) markDirty(kind, key)
                ApplyOutcome.Applied as ApplyOutcome
            }.let { return it }
        } catch (e: ForeignKeyException) {
            return ApplyOutcome.MissingParent(e.message ?: "foreign key")
        } catch (e: ConstraintException) {
            return ApplyOutcome.Refused(e.message ?: "constraint")
        }
    }

    /** 写别的设备发来的一行:可缺的外键置空并记住;主对话、消息写进本机时另算的。 */
    private fun writeRow(table: String, row: JSONObject, upsert: Boolean, settled: MutableList<SyncParent>) {
        val softRefs = softRefTables.firstOrNull { it.first == table }
        val info = tableInfo(table)
        if (softRefs == null) {
            insertRow(table, info, row, upsert)
            return
        }
        val pk = softRefs.second
        val id = row.opt(pk) as? String ?: ""
        val copy = JSONObject(row.toString())
        val missing = mutableListOf<Pair<String, String>>()
        for ((column, targetTable, targetColumn) in softRefs.third) {
            val target = copy.opt(column) as? String ?: continue
            if (!rowExists(targetTable, targetColumn, target)) {
                copy.put(column, JSONObject.NULL)
                missing += column to target
            }
        }
        val isMain = table == "ask_conversations" && copy.opt("kind") == "main"
        val wasOpen = isMain && conversationStatus(id) == "open"
        if (isMain && copy.opt("status") == "open") {
            if (missing.any { it.first == "document_id" }) {
                copy.put("status", "archived")
                missing += "status" to "open"
            } else if (!settleOpenMain(id, copy.opt("document_id") as? String, settled)) {
                copy.put("status", "archived")
            }
        }
        val messageBefore = if (table == "ask_conversation_messages") messageBefore(id) else null
        insertRow(table, info, copy, upsert)
        sql.exec("DELETE FROM sync_missing_refs WHERE table_name = ? AND row_id = ?", listOf(table, id))
        for ((column, target) in missing) rememberRef(table, id, column, target)
        if (isMain) {
            when {
                copy.opt("status") == "open" -> clearArchivedElsewhere(id)
                wasOpen -> noteArchivedElsewhere(id)
            }
        }
        if (table == "ask_conversation_messages") {
            val nowSuperseded = copy.opt("superseded_at").let { it != null && it != JSONObject.NULL }
            if (messageBefore == null) {
                placeMessage(copy.opt("conversation_id") as? String ?: "", id)
            } else if (nowSuperseded && messageBefore.supersededAt == null) {
                voidCompactionsFrom(messageBefore.conversationId, messageBefore.seq)
            }
        }
    }

    private fun rowExists(table: String, column: String, id: String): Boolean =
        (sql.query("SELECT EXISTS(SELECT 1 FROM \"$table\" WHERE \"$column\" = ?)", listOf(id)).rows[0][0] as Number).toLong() != 0L

    private fun rememberRef(table: String, rowId: String, column: String, target: String) {
        sql.exec(
            "INSERT OR REPLACE INTO sync_missing_refs(table_name, row_id, column_name, target) VALUES(?, ?, ?, ?)",
            listOf(table, rowId, column, target),
        )
    }

    /** 读出来要发的行:本机因为缺目标而置空的列,换回原来指向谁。 */
    private fun restoreMissingRefs(rows: SyncRows) {
        for ((table, pk, _) in softRefTables) {
            val list = rows[table] ?: continue
            for (row in list) {
                val id = row.opt(pk) as? String ?: continue
                val remembered = sql.query(
                    "SELECT column_name, target FROM sync_missing_refs WHERE table_name = ? AND row_id = ?",
                    listOf(table, id),
                ).rows
                for (ref in remembered) {
                    val column = ref[0] as String
                    val target = ref[1] as String
                    val standsIn = if (column == "status") {
                        row.opt("status") == "archived"
                    } else {
                        row.has(column) && row.isNull(column)
                    }
                    if (standsIn) row.put(column, target)
                }
            }
        }
    }

    private fun conversationStatus(id: String): String? =
        sql.query("SELECT status FROM ask_conversations WHERE conversation_id = ?", listOf(id))
            .rows.firstOrNull()?.get(0) as? String

    /** 主对话要在本机以打开的样子写入:同一本书已经有别的开着的,编号小的留下。 */
    private fun settleOpenMain(id: String, documentId: String?, settled: MutableList<SyncParent>): Boolean {
        val other = sql.query(
            "SELECT conversation_id FROM ask_conversations WHERE kind = 'main' AND status = 'open' AND document_id IS ? AND conversation_id <> ?",
            listOf(documentId, id),
        ).rows.firstOrNull()?.get(0) as? String ?: return true
        val wins = id < other
        if (wins) {
            sql.exec("UPDATE ask_conversations SET status = 'archived' WHERE conversation_id = ?", listOf(other))
            noteArchivedElsewhere(other)
        }
        settled += "ask_conversation" to if (wins) other else id
        return wins
    }

    private fun archivedElsewhereKey(conversationId: String): String = "ask_archived_elsewhere:$conversationId"

    private fun noteArchivedElsewhere(conversationId: String) {
        stateSet(archivedElsewhereKey(conversationId), SyncEngine.isoNow())
    }

    private fun clearArchivedElsewhere(conversationId: String) {
        sql.exec("DELETE FROM sync_state WHERE key = ?", listOf(archivedElsewhereKey(conversationId)))
    }

    /** 删一本书之前:它开着的主对话先归档,记住原来开着,书回来了还打开。 */
    private fun beforeDelete(kind: String, key: String) {
        if (kind != "document") return
        val mains = sql.query(
            """
            SELECT conversation_id FROM ask_conversations WHERE kind = 'main' AND status = 'open'
               AND document_id IN (SELECT file_id FROM item_files WHERE item_id = ?)
            """.trimIndent(),
            listOf(key),
        ).rows.map { it[0] as String }
        for (id in mains) {
            sql.exec("UPDATE ask_conversations SET status = 'archived' WHERE conversation_id = ?", listOf(id))
            rememberRef("ask_conversations", id, "status", "open")
            noteArchivedElsewhere(id)
        }
    }

    private data class MessageBefore(val conversationId: String, val seq: Long, val supersededAt: String?)

    private fun messageBefore(messageId: String): MessageBefore? {
        val row = sql.query(
            "SELECT conversation_id, seq, superseded_at FROM ask_conversation_messages WHERE message_id = ?",
            listOf(messageId),
        ).rows.firstOrNull() ?: return null
        return MessageBefore(row[0] as String, (row[1] as Number).toLong(), row[2] as? String)
    }

    private val MESSAGE_SHIFT = 1L shl 40

    /** 刚写进来、排在最后的一条消息挪到 order_key 该在的位置,后面的顺延。 */
    private fun placeMessage(conversationId: String, messageId: String) {
        val position = sql.query(
            """
            SELECT MIN(m.seq) FROM ask_conversation_messages m
            JOIN ask_conversation_messages incoming ON incoming.message_id = ?
            WHERE m.conversation_id = ? AND m.message_id <> ?
              AND (COALESCE(m.order_key, ''), m.message_id) > (COALESCE(incoming.order_key, ''), incoming.message_id)
            """.trimIndent(),
            listOf(messageId, conversationId, messageId),
        ).rows.firstOrNull()?.get(0) as? Number ?: return
        val at = position.toLong()
        sql.exec(
            "UPDATE ask_conversation_messages SET seq = seq + ? WHERE conversation_id = ? AND seq >= ?",
            listOf(MESSAGE_SHIFT, conversationId, at),
        )
        sql.exec("UPDATE ask_conversation_messages SET seq = ? WHERE message_id = ?", listOf(at, messageId))
        sql.exec(
            "UPDATE ask_conversation_messages SET seq = seq - ? + 1 WHERE conversation_id = ? AND seq > ?",
            listOf(MESSAGE_SHIFT, conversationId, MESSAGE_SHIFT),
        )
        voidCompactionsFrom(conversationId, at)
    }

    /** 盖住第 seq 条的压缩摘要作废(本机没有摘要表时什么都不做)。 */
    private fun voidCompactionsFrom(conversationId: String, seq: Long) {
        val has = sql.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'ask_compactions'").rows.isNotEmpty()
        if (!has) return
        sql.exec(
            "UPDATE ask_compactions SET superseded_at = ? WHERE conversation_id = ? AND covers_to_seq >= ? AND superseded_at IS NULL",
            listOf(SyncEngine.isoNow(), conversationId, seq),
        )
    }

    /** 笔记的正文要换掉了:大幅改动或隔了一会儿的,把现在的留一份(只在本机)。 */
    private fun keepReplacedBody(noteId: String, newBody: String) {
        val old = sql.query("SELECT body FROM item_notes WHERE item_id = ?", listOf(noteId))
            .rows.firstOrNull()?.get(0) as? String ?: return
        if (old == newBody) return
        val latest = sql.query(
            "SELECT body, replaced_at FROM item_note_versions WHERE item_id = ? ORDER BY seq DESC LIMIT 1",
            listOf(noteId),
        ).rows.firstOrNull()
        if (latest != null) {
            val latestBody = latest[0] as String
            val age = try {
                (System.currentTimeMillis() - java.time.OffsetDateTime.parse(latest[1] as String).toInstant().toEpochMilli()) / 1000
            } catch (e: Exception) {
                -1
            }
            val recent = age in 0 until 600
            if (latestBody == old || (recent && !isLargeLoss(old, newBody))) return
        }
        sql.exec(
            "INSERT INTO item_note_versions(item_id, body, replaced_at) VALUES(?, ?, ?)",
            listOf(noteId, old, SyncEngine.isoNow()),
        )
        sql.exec(
            """
            DELETE FROM item_note_versions WHERE item_id = ?
               AND seq NOT IN (SELECT seq FROM item_note_versions WHERE item_id = ? ORDER BY seq DESC LIMIT 50)
            """.trimIndent(),
            listOf(noteId, noteId),
        )
    }

    private fun isLargeLoss(old: String, new: String): Boolean {
        val sameStart = old.zip(new).takeWhile { (a, b) -> a == b }.count()
        val rest = minOf(old.length, new.length) - sameStart
        val sameEnd = old.reversed().zip(new.reversed()).take(rest).takeWhile { (a, b) -> a == b }.count()
        val lost = old.length - sameStart - sameEnd
        return lost >= 200 || (lost >= 20 && lost * 2 >= old.length)
    }

    /** 按主键覆盖的子表:删掉本机这个实体下、对方已经没有的行。 */
    private fun removeRowsNotIn(
        table: String,
        info: TableInfo,
        keyColumns: List<String>,
        key: List<String>,
        incoming: List<JSONObject>,
    ) {
        if (info.primaryKey.isEmpty()) throw IllegalArgumentException("$table has no primary key to upsert by")
        fun primaryKey(row: JSONObject): List<Any?> = info.primaryKey.map { column ->
            row.opt(column).takeIf { it != null && it != JSONObject.NULL }
        }
        val wanted = incoming.map { primaryKey(it) }
        for (row in readRows(table, keyColumns, key)) {
            val pk = primaryKey(row)
            if (wanted.any { it.size == pk.size && it.zip(pk).all { (a, b) -> Json.equal(a, b) } }) continue
            sql.exec(
                "DELETE FROM \"$table\" WHERE ${whereClause(info.primaryKey)}",
                pk.map { Json.toSql(it) },
            )
        }
    }

    /** 上级在不在本机。 */
    fun parentExists(parent: SyncParent): Boolean = when (parent.first) {
        "document" -> rowExists("item_files", "file_id", parent.second)
        else -> rowExists("ask_conversations", "conversation_id", parent.second)
    }

    /** 这个对话(或它的副对话)里,本机有没有正在答的一条。 */
    fun isAnswering(conversationId: String): Boolean =
        (sql.query(
            """
            SELECT EXISTS(SELECT 1 FROM ask_conversation_messages m JOIN ask_conversations c ON c.conversation_id = m.conversation_id
                 WHERE m.status = 'streaming' AND (c.conversation_id = ? OR c.parent_id = ?))
            """.trimIndent(),
            listOf(conversationId, conversationId),
        ).rows[0][0] as Number).toLong() != 0L

    /** 记过账、没删、本机也没有改动要发的这一种的编号。 */
    fun settledKeys(kind: String): List<String> =
        sql.query(
            """
            SELECT entity_key FROM sync_entities e WHERE kind = ? AND deleted = 0 AND digest <> ''
               AND NOT EXISTS (SELECT 1 FROM sync_dirty d WHERE d.kind = e.kind AND d.entity_key = e.entity_key)
             ORDER BY entity_key
            """.trimIndent(),
            listOf(kind),
        ).rows.map { it[0] as String }

    /** 跟着上级没了的内容(本机自己的改动还没处理的除外)。还没发出去过的不留。 */
    fun orphans(): List<SyncOrphan> {
        val out = mutableListOf<SyncOrphan>()
        for (kind in listOf("ask_conversation", "ask_message", "ask_memory", "book_note", "book_highlight")) {
            val root = EntitySpec.spec(kind)!![0]
            val gone = """
                kind = '$kind' AND deleted = 0
                 AND NOT EXISTS (SELECT 1 FROM "${root.name}" r WHERE r."${root.keyColumns[0]}" = sync_entities.entity_key)
                 AND NOT EXISTS (SELECT 1 FROM sync_dirty d WHERE d.kind = sync_entities.kind AND d.entity_key = sync_entities.entity_key)
            """.trimIndent()
            sql.exec("DELETE FROM sync_entities WHERE digest = '' AND $gone")
            sql.query("SELECT entity_key, clock, base_json, clocks_json FROM sync_entities WHERE $gone").rows.forEach {
                out += SyncOrphan(kind, it[0] as String, it[1] as String, it[2] as String, it[3] as String)
            }
        }
        return out
    }

    /** 从「本机有的」挪到等待区,等上级回来。 */
    fun bury(orphan: SyncOrphan, recordJson: String, reason: String, parent: SyncParent?) {
        sql.transaction {
            park(orphan.kind, orphan.key, orphan.clock, recordJson, reason, parent)
            for (table in listOf("sync_entities", "sync_entity_files")) {
                sql.exec("DELETE FROM $table WHERE kind = ? AND entity_key = ?", listOf(orphan.kind, orphan.key))
            }
        }
    }

    /** 目标到了的外键补上;行已经没了的记录清掉。 */
    fun resolveMissingRefs() {
        sql.transaction {
            val any = (sql.query("SELECT EXISTS(SELECT 1 FROM sync_missing_refs)").rows[0][0] as Number).toLong() != 0L
            if (!any) return@transaction
            sql.exec("INSERT OR IGNORE INTO sync_apply_guard(singleton) VALUES(1)")
            val settled = mutableListOf<SyncParent>()
            for ((table, pk, refs) in softRefTables) {
                sql.exec("DELETE FROM sync_missing_refs WHERE table_name = '$table' AND row_id NOT IN (SELECT $pk FROM $table)")
                for ((column, targetTable, targetColumn) in refs) {
                    val found = sql.query(
                        """
                        SELECT r.row_id, r.target FROM sync_missing_refs r
                         WHERE r.table_name = '$table' AND r.column_name = '$column'
                           AND EXISTS (SELECT 1 FROM $targetTable t WHERE t.$targetColumn = r.target)
                        """.trimIndent(),
                    ).rows
                    for (row in found) {
                        val rowId = row[0] as String
                        val target = row[1] as String
                        if (table == "ask_conversations" && column == "document_id") {
                            reattachConversation(rowId, target, settled)
                        } else {
                            sql.exec(
                                "UPDATE $table SET $column = ? WHERE $pk = ? AND $column IS NULL",
                                listOf(target, rowId),
                            )
                        }
                        sql.exec(
                            "DELETE FROM sync_missing_refs WHERE table_name = ? AND row_id = ? AND column_name = ?",
                            listOf(table, rowId, column),
                        )
                    }
                }
            }
            sql.exec("DELETE FROM sync_apply_guard")
            for ((kind, key) in settled) markDirty(kind, key)
        }
    }

    /** 对话的书到了:挂回去;因为缺书先归档的主对话再打开。 */
    private fun reattachConversation(id: String, documentId: String, settled: MutableList<SyncParent>) {
        val reopen = (sql.query(
            """
            SELECT EXISTS(SELECT 1 FROM sync_missing_refs r JOIN ask_conversations c ON c.conversation_id = r.row_id
                 WHERE r.table_name = 'ask_conversations' AND r.row_id = ? AND r.column_name = 'status'
                   AND c.kind = 'main' AND c.status = 'archived')
            """.trimIndent(),
            listOf(id),
        ).rows[0][0] as Number).toLong() != 0L
        val open = reopen && settleOpenMain(id, documentId, settled)
        sql.exec(
            """
            UPDATE OR IGNORE ask_conversations SET document_id = ?, status = CASE WHEN ? THEN 'open' ELSE status END
             WHERE conversation_id = ? AND document_id IS NULL
            """.trimIndent(),
            listOf(documentId, if (open) 1L else 0L, id),
        )
        if (open) clearArchivedElsewhere(id)
        sql.exec(
            "DELETE FROM sync_missing_refs WHERE table_name = 'ask_conversations' AND row_id = ? AND column_name = 'status'",
            listOf(id),
        )
    }

    /** 删了很久的内容清掉:等待区里上级早删了的、为了合并留着的原文。 */
    fun pruneDead(before: String): Int {
        require(before.all { it in '0'..'9' }) { "bad cutoff" }
        return sql.transaction {
            val longDead = DEAD_PARENT.replace("e.deleted = 1", "e.deleted = 1 AND e.clock < '$before'")
            sql.exec(
                """
                DELETE FROM sync_own_records WHERE EXISTS (
                     SELECT 1 FROM sync_pending p WHERE p.kind = sync_own_records.kind
                       AND p.entity_key = sync_own_records.entity_key AND ($longDead))
                """.trimIndent(),
            )
            val pruned = (sql.query("SELECT COUNT(*) FROM sync_pending p WHERE $longDead").rows[0][0] as Number).toInt()
            sql.exec("DELETE FROM sync_pending WHERE rowid IN (SELECT p.rowid FROM sync_pending p WHERE $longDead)")
            sql.exec(
                "UPDATE sync_entities SET base_json = '', clocks_json = '{}' WHERE deleted = 1 AND clock < ? AND base_json <> ''",
                listOf(before),
            )
            pruned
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

    fun park(kind: String, key: String, clock: String, recordJson: String, reason: String, parent: SyncParent? = null) {
        sql.exec(
            """
            INSERT INTO sync_pending(kind, entity_key, clock, record_json, reason, attempts, parent_kind, parent_key)
            VALUES(?, ?, ?, ?, ?, 1, ?, ?)
            ON CONFLICT(kind, entity_key) DO UPDATE SET
                clock = excluded.clock, record_json = excluded.record_json,
                reason = excluded.reason, attempts = sync_pending.attempts + 1,
                parent_kind = excluded.parent_kind, parent_key = excluded.parent_key
            """.trimIndent(),
            listOf(kind, key, clock, recordJson, reason, parent?.first, parent?.second),
        )
    }

    fun unpark(kind: String, key: String, clock: String) {
        sql.exec(
            "DELETE FROM sync_pending WHERE kind = ? AND entity_key = ? AND clock <= ?",
            listOf(kind, key, clock),
        )
    }

    fun pendingRecords(): List<SyncPending> =
        sql.query("SELECT kind, entity_key, clock, record_json, reason, attempts, parent_kind, parent_key FROM sync_pending ORDER BY clock")
            .rows.map { row ->
                SyncPending(
                    row[0] as String, row[1] as String, row[2] as String,
                    row[3] as String, row[4] as String, (row[5] as Number).toLong(),
                    row[6] as? String, row[7] as? String,
                )
            }

    fun pendingRecord(kind: String, key: String): String? =
        sql.query("SELECT record_json FROM sync_pending WHERE kind = ? AND entity_key = ?", listOf(kind, key))
            .rows.firstOrNull()?.get(0) as? String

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
        val upgraded = upgradeLegacyRow(table, row)
        val columns = info.columns.filter { upgraded.has(it) && it !in localOnly }
        if (columns.isEmpty()) throw IllegalArgumentException("sync row for $table has no known columns")
        val placeholder = requiredLocalColumn(table, upgraded)
        val names = columns.joinToString(", ") { "\"$it\"" }
            .let { if (placeholder != null) "$it, \"${placeholder.first}\"" else it }
        val marks = (columns.indices.map { "?" } + listOfNotNull(placeholder?.let { "?" })).joinToString(", ")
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
        val values = columns.map { Json.toSql(upgraded.get(it)) } + listOfNotNull(placeholder?.second)
        sql.exec(statement, values)
    }

    /** 新行必填、又只在本机算的列:消息的 seq 先占最后一位,writeRow 再排。 */
    private fun requiredLocalColumn(table: String, row: JSONObject): Pair<String, Long>? {
        if (table != "ask_conversation_messages") return null
        if (row.has("seq") && !row.isNull("seq")) return null
        val conversationId = row.opt("conversation_id") as? String ?: ""
        val last = (sql.query(
            "SELECT COALESCE(MAX(seq), 0) FROM ask_conversation_messages WHERE conversation_id = ?",
            listOf(conversationId),
        ).rows[0][0] as Number).toLong()
        return "seq" to last + 1
    }

    /** 旧版本设备发来的行:v32 的 status_json("succeeded")换成 status(succeeded)。 */
    private fun upgradeLegacyRow(table: String, row: JSONObject): JSONObject {
        if (table != "jobs") return row
        val quotedWorkflow = (row.opt("workflow") as? String)?.startsWith("\"") == true
        if (!row.has("status_json") && !quotedWorkflow) return row
        val copy = JSONObject(row.toString())
        if (copy.has("status_json")) {
            val status = copy.get("status_json")
            if (!copy.has("status")) {
                copy.put("status", if (status is String) status.trim('"') else status)
            }
            copy.remove("status_json")
        }
        (copy.opt("workflow") as? String)?.let { copy.put("workflow", it.trim('"')) }
        return copy
    }

    companion object {
        /** 等待区的一条(表别名 p):不等上级,或者上级已经在本机。 */
        const val PARENT_IS_HERE = """p.parent_kind IS NULL
            OR (p.parent_kind = 'document' AND EXISTS (SELECT 1 FROM item_files f WHERE f.file_id = p.parent_key))
            OR (p.parent_kind = 'ask_conversation'
                AND EXISTS (SELECT 1 FROM ask_conversations c WHERE c.conversation_id = p.parent_key))"""

        /** 等待区的一条:上级(或上级的上级)已经删了。内容留着,但不算「还在等」。 */
        const val DEAD_PARENT = """p.parent_kind IS NOT NULL AND (
            EXISTS (SELECT 1 FROM sync_entities e WHERE e.kind = p.parent_kind AND e.entity_key = p.parent_key AND e.deleted = 1)
            OR EXISTS (SELECT 1 FROM sync_pending q JOIN sync_entities e ON e.kind = q.parent_kind AND e.entity_key = q.parent_key
                       WHERE q.kind = p.parent_kind AND q.entity_key = p.parent_key AND e.deleted = 1))"""
    }
}
