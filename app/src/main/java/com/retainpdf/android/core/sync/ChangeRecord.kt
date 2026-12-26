package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject

/** 改动记录里的一个文件:相对数据目录的路径、内容指纹、大小。 */
data class SyncFileEntry(val path: String, val sha256: String, val size: Long) {
    fun toJson(): JSONObject = JSONObject().put("path", path).put("sha256", sha256).put("size", size)

    companion object {
        fun fromJson(obj: JSONObject): SyncFileEntry = SyncFileEntry(
            obj.getString("path"),
            obj.getString("sha256"),
            obj.optLong("size", 0),
        )
    }
}

/** 一个实体的全部行:表名 -> 行(列名 -> 值)。 */
typealias SyncRows = Map<String, List<JSONObject>>

/**
 * 一条改动记录(同步文件夹里改动记录段的一行),与电脑版 ChangeRecord 一致。
 * clocks:根表的列是 `<表>.<列>`,子表整表是 `<表>`,文件清单是 `$files`;缺的按 clock 算。
 */
data class ChangeRecord(
    val kind: String,
    val key: String,
    val clock: String,
    val device: String,
    val deleted: Boolean,
    val rows: SyncRows?,
    val files: List<SyncFileEntry>,
    val clocks: Map<String, String>,
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("kind", kind)
        obj.put("key", key)
        obj.put("clock", clock)
        obj.put("device", device)
        if (deleted) obj.put("deleted", true)
        if (rows != null) obj.put("rows", rowsToJson(rows))
        if (files.isNotEmpty()) {
            obj.put("files", JSONArray().apply { files.forEach { put(it.toJson()) } })
        }
        if (clocks.isNotEmpty()) {
            obj.put("clocks", JSONObject().apply { clocks.forEach { (k, v) -> put(k, v) } })
        }
        return obj
    }

    /** 序列化成一行的 JSON(写段用;与解析互逆)。 */
    fun toJsonLine(): String = toJson().toString()

    companion object {
        fun rowsToJson(rows: SyncRows): JSONObject {
            val obj = JSONObject()
            for ((table, tableRows) in rows) {
                obj.put(table, JSONArray().apply { tableRows.forEach { put(it) } })
            }
            return obj
        }

        fun rowsFromJson(obj: JSONObject): SyncRows {
            val out = linkedMapOf<String, List<JSONObject>>()
            for (table in obj.keys()) {
                val arr = obj.getJSONArray(table)
                out[table] = (0 until arr.length()).map { arr.getJSONObject(it) }
            }
            return out
        }

        fun fromJson(obj: JSONObject): ChangeRecord {
            val files = mutableListOf<SyncFileEntry>()
            obj.optJSONArray("files")?.let { arr ->
                for (index in 0 until arr.length()) files += SyncFileEntry.fromJson(arr.getJSONObject(index))
            }
            val clocks = linkedMapOf<String, String>()
            obj.optJSONObject("clocks")?.let { cl ->
                for (field in cl.keys()) clocks[field] = cl.getString(field)
            }
            return ChangeRecord(
                kind = obj.getString("kind"),
                key = obj.getString("key"),
                clock = obj.getString("clock"),
                device = obj.getString("device"),
                deleted = obj.optBoolean("deleted", false),
                rows = obj.optJSONObject("rows")?.let { rowsFromJson(it) },
                files = files,
                clocks = clocks,
            )
        }
    }
}

/** 实体状态(上次导出或应用后的样子)。 */
data class SyncEntityState(
    val clock: String,
    val deleted: Boolean,
    val digest: String,
    val baseJson: String,
    val clocksJson: String,
    val files: List<Pair<String, String>>,
)

data class SyncDirty(val kind: String, val key: String, val changedAt: String)

data class SyncPending(
    val kind: String,
    val key: String,
    val clock: String,
    val recordJson: String,
    val reason: String,
    val attempts: Long,
    val parentKind: String? = null,
    val parentKey: String? = null,
)

data class BlobLocation(
    val device: String,
    val segment: Long,
    val offset: Long,
    val length: Long,
    val retired: Boolean,
)

data class DeviceState(val base: Long = 0, val retired: List<Pair<Long, String>> = emptyList())

fun digestOf(rows: SyncRows?, files: List<SyncFileEntry>): String {
    val rowsJson = rows?.let { ChangeRecord.rowsToJson(it) } ?: JSONObject.NULL
    val filesJson = JSONArray().apply { files.forEach { put(it.toJson()) } }
    val pair = JSONArray().put(rowsJson).put(filesJson)
    return Json.sha256Hex(Json.canonical(pair))
}

/** 没有它就写不进本机的上级:(种类, 编号)。 */
typealias SyncParent = Pair<String, String>

fun parentOf(kind: String, rows: SyncRows): SyncParent? {
    fun cell(table: String, column: String): String? =
        (rows[table]?.firstOrNull()?.opt(column) as? String)?.takeIf { it.isNotEmpty() }
    return when (kind) {
        "book_note" -> cell("item_notes", "file_id")?.let { "document" to it }
        "book_highlight" -> cell("item_annotations", "file_id")?.let { "document" to it }
        "ask_memory" -> cell("ask_memories", "document_id")?.let { "document" to it }
        "ask_message" -> cell("ask_conversation_messages", "conversation_id")?.let { "ask_conversation" to it }
        "ask_conversation" -> cell("ask_conversations", "parent_id")?.let { "ask_conversation" to it }
        else -> null
    }
}

/** 以前当成书发出去过的笔记、高亮条目:当过时改动忽略。 */
fun isLeakedMark(record: ChangeRecord): Boolean {
    if (record.kind != "document") return false
    val itemType = record.rows?.get("library_items")?.firstOrNull()?.opt("item_type") as? String
    return itemType == "note" || itemType == "annotation"
}

/** 一条记录(可能是等待区里并好的)里的内容。 */
fun contentOf(record: ChangeRecord): Version? {
    val rows = record.rows ?: return null
    return SyncMerge.newVersion(record.kind, rows, record.files, record.clocks, if (record.deleted) "" else record.clock)
}

/** 同一个实体的两条记录并成一条:等待区里只留一条,哪台设备的改动都不丢。 */
fun joinRecords(older: ChangeRecord, newer: ChangeRecord): Pair<ChangeRecord, Version?> {
    val kind = newer.kind
    val tombstone = listOf(older, newer).filter { it.deleted }.map { it.clock }.maxOrNull()
    fun outlives(record: ChangeRecord): Boolean =
        EntitySpec.keepsDeletedContent(kind) || (!record.deleted && (tombstone == null || record.clock > tombstone))
    val parts = listOf(older, newer).filter { outlives(it) }.mapNotNull { contentOf(it) }
    var conflict: Version? = null
    val content = when {
        parts.size >= 2 -> {
            val joined = SyncMerge.join(kind, parts[0], parts[1])
            conflict = joined.conflict
            joined.version
        }
        else -> parts.firstOrNull()
    }
    val dead = tombstone?.takeIf { content == null || content.clock <= it }
    val latest = if (newer.clock >= older.clock) newer else older
    val record = ChangeRecord(
        kind = newer.kind,
        key = newer.key,
        clock = dead ?: content?.clock ?: latest.clock,
        device = latest.device,
        deleted = dead != null,
        rows = content?.rows,
        files = content?.files ?: emptyList(),
        clocks = content?.clocks ?: emptyMap(),
    )
    return record to conflict
}
