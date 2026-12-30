package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** 每个字段的时钟(含 `@`、`^` 的附加键)。 */
typealias Clocks = Map<String, String>

/** 一个实体的一份内容,与电脑版 merge.rs 的 Version 一致。 */
data class Version(
    val rows: SyncRows,
    val files: List<SyncFileEntry>,
    val clocks: Map<String, String>,
    val clock: String,
)

/** 合并的结果。 */
data class Joined(
    val version: Version,
    /** 有字段用了对方的(哪怕值一样,时钟新了)。 */
    val changed: Boolean,
    /** 有字段本机的更新、值也不一样。 */
    val ahead: Boolean,
    /** 两边同时改过正文:没留在原处的那一份。 */
    val conflict: Version?,
)

/**
 * 两份内容怎么并成一份,以及一个字段第一次有时钟时该是多少。只算,不碰库和磁盘。
 * 与电脑版 sync/merge.rs 一致:根表逐列、一对一子表逐列、其余子表整张、文件清单一个字段,
 * 逐个字段留时钟新的;笔记正文两台设备同时改的两份都留。
 */
object SyncMerge {
    const val FILES_FIELD = "\$files"
    private const val BODY = "item_notes.body"
    private const val TRASHED = "library_items.deleted_at"
    private const val TRASHED_SAW_BODY = "library_items.deleted_at^body"
    const val CONFLICT_COPY_NOTICE = "（同步冲突副本：这条笔记在两台设备上同时改过，这是没有留在原处的那一份）\n\n"

    /** 比任何真的改动都早的时钟。 */
    private fun baseline(rank: Int, device: String): String = "%013d-%06d-%s".format(Locale.ROOT, rank, 0, device)

    private const val BASELINE_CEILING = "0000000000002"

    private fun deviceOf(clock: String): String = clock.split('-', limit = 3).getOrElse(2) { "" }

    private fun seenBodyKey(clock: String): String = "$BODY@${deviceOf(clock)}"

    private fun isExtra(key: String): Boolean = key.contains('@') || key.contains('^')

    fun value(row: JSONObject?, column: String): Any? {
        val raw = row?.opt(column) ?: return null
        return if (raw == JSONObject.NULL) null else raw
    }

    private fun text(row: JSONObject?, column: String): String? = value(row, column) as? String

    /** 实体的字段:(字段名, 值)。 */
    fun fields(kind: String, rows: SyncRows, files: List<SyncFileEntry>): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val spec = EntitySpec.spec(kind) ?: return out
        for ((index, table) in spec.withIndex()) {
            val list = rows[table.name] ?: emptyList()
            if (index == 0 || (EntitySpec.mergesByColumn(table.name) && list.size == 1)) {
                list.firstOrNull()?.let { row ->
                    for (column in row.keys()) out["${table.name}.$column"] = value(row, column)
                }
            } else {
                out[table.name] = JSONArray().apply { list.forEach { put(it) } }
            }
        }
        out[FILES_FIELD] = JSONArray().apply { files.forEach { put(it.toJson()) } }
        return out
    }

    /** 一个字段的时钟;旧版本只给一对一的子表整张一个时钟。 */
    fun clockOf(clocks: Clocks, field: String): String? {
        clocks[field]?.let { return it }
        val table = field.substringBefore('.', "")
        if (table.isEmpty() || !EntitySpec.mergesByColumn(table)) return null
        return clocks[table]
    }

    /** 清单里的文件一样(大小不看)。 */
    fun sameFiles(a: List<SyncFileEntry>, b: List<SyncFileEntry>): Boolean {
        val of = { list: List<SyncFileEntry> -> list.map { it.path to it.sha256 }.toSet() }
        return of(a) == of(b)
    }

    /** `clocks` 里没有的字段按 `clock` 算;补齐整张子表的时钟,`clock` 不小于任何字段的。 */
    fun newVersion(kind: String, rows: SyncRows, files: List<SyncFileEntry>, clocks: Clocks, clock: String): Version {
        val complete = sortedMapOf<String, String>()
        for ((key, value) in clocks) if (isExtra(key)) complete[key] = value
        for (field in fields(kind, rows, files).keys) {
            complete[field] = clockOf(clocks, field) ?: clock
        }
        return settle(Version(rows, files, complete, clock))
    }

    private fun settle(version: Version): Version {
        val clocks = version.clocks.toMutableMap()
        val tables = mutableMapOf<String, String>()
        for ((field, clock) in clocks) {
            if (isExtra(field)) continue
            val table = field.substringBefore('.', "")
            if (table.isEmpty() || !EntitySpec.mergesByColumn(table)) continue
            val latest = tables[table] ?: ""
            if (clock > latest) tables[table] = clock
        }
        clocks.putAll(tables)
        var clock = version.clock
        val latest = clocks.values.maxOrNull()
        if (latest != null && latest > clock) clock = latest
        return version.copy(clocks = clocks, clock = clock)
    }

    private fun bodyOf(version: Version): Pair<String, String>? {
        val body = text(version.rows["item_notes"]?.firstOrNull(), "body") ?: return null
        val clock = version.clocks[BODY] ?: return null
        return body to clock
    }

    private fun trashed(version: Version): Boolean =
        value(version.rows["library_items"]?.firstOrNull(), "deleted_at") != null

    private fun hasSeenBody(version: Version, clock: String): Boolean =
        (version.clocks[seenBodyKey(clock)] ?: "") >= clock

    /** 本机改过以后:正文、删除带上附加的键。 */
    fun noteEdited(version: Version, changed: Set<String>): Version {
        val clocks = version.clocks.toMutableMap()
        if (BODY in changed) {
            clocks[BODY]?.let { clocks[seenBodyKey(it)] = it }
        }
        if (TRASHED in changed) {
            val body = clocks[BODY]
            if (body != null && trashed(version)) clocks[TRASHED_SAW_BODY] = body else clocks.remove(TRASHED_SAW_BODY)
        }
        return settle(version.copy(clocks = clocks))
    }

    /** 从没发出去过的内容:和对方一样的字段用对方的时钟。 */
    fun agreeWhereEqual(kind: String, ours: Version, other: Version): Version {
        val clocks = ours.clocks.toMutableMap()
        val theirs = fields(kind, other.rows, other.files)
        for ((field, value) in fields(kind, ours.rows, ours.files)) {
            val equal = if (field == FILES_FIELD) {
                sameFiles(ours.files, other.files)
            } else {
                theirs.containsKey(field) && Json.equal(theirs[field], value)
            }
            if (!equal) continue
            val clock = other.clocks[field] ?: continue
            clocks[field] = clock
            if (field == BODY) {
                clocks.keys.removeAll { it.startsWith("$BODY@") }
                for ((key, seen) in other.clocks) if (key.startsWith("$BODY@")) clocks[key] = seen
            }
        }
        return settle(ours.copy(clocks = clocks, clock = ""))
    }

    private fun seenBodies(clocks: Clocks): Map<String, String> =
        clocks.filterKeys { it.startsWith("$BODY@") }

    /** 把 `theirs` 并进 `ours`。 */
    fun join(kind: String, ours: Version, theirs: Version): Joined {
        val spec = EntitySpec.spec(kind) ?: return Joined(ours, changed = false, ahead = false, conflict = null)
        val conflict = concurrentBody(kind, ours, theirs)
        var rows = ours.rows.mapValues { (_, list) -> list.map { JSONObject(it.toString()) } }.toMutableMap()
        var files = ours.files
        val clocks = ours.clocks.toMutableMap()
        var changed = false
        var ahead = false
        val whole = mutableSetOf<String>()
        for (table in spec.drop(1).filter { EntitySpec.mergesByColumn(it.name) }) {
            val a = ours.rows[table.name] ?: emptyList()
            val b = theirs.rows[table.name] ?: emptyList()
            val sameRow = a.size == 1 && b.size == 1 &&
                listOf("file_id", "item_id").all { id -> Json.equal(value(a[0], id), value(b[0], id)) }
            if (sameRow) continue
            whole += table.name
            val ca = clocks[table.name]
            val cb = theirs.clocks[table.name]
            if (cb != null && (ca == null || cb > ca)) {
                rows[table.name] = b
                clocks.keys.removeAll { key -> key == table.name || key.substringBefore('.', "") == table.name }
                for ((key, clock) in theirs.clocks) {
                    if (key == table.name || (!isExtra(key) && key.substringBefore('.', "") == table.name)) {
                        clocks[key] = clock
                    }
                }
                changed = true
            } else if (!Json.equal(
                    JSONArray().apply { a.forEach { put(it) } },
                    JSONArray().apply { b.forEach { put(it) } },
                )
            ) {
                ahead = true
            }
        }
        val mine = fields(kind, ours.rows, ours.files)
        for ((field, value) in fields(kind, theirs.rows, theirs.files)) {
            val table = field.substringBefore('.', field)
            if (table in whole) continue
            val theirClock = theirs.clocks[field] ?: theirs.clock
            val localClock = clocks[field]
            val own = mine[field]
            val take = when {
                localClock != null && mine.containsKey(field) && localClock == theirClock ->
                    EntitySpec.keepsDeletedContent(kind) && !Json.equal(own, value) &&
                        Json.canonical(value) > Json.canonical(own)
                localClock != null && mine.containsKey(field) -> {
                    val newer = theirClock > localClock
                    val same = if (field == FILES_FIELD) sameFiles(files, theirs.files) else Json.equal(own, value)
                    if (!newer && !same) ahead = true
                    newer
                }
                else -> true
            }
            if (!take) continue
            changed = true
            if (field == TRASHED) {
                val saw = theirs.clocks[TRASHED_SAW_BODY]
                if (saw != null) clocks[TRASHED_SAW_BODY] = saw else clocks.remove(TRASHED_SAW_BODY)
            }
            clocks[field] = theirClock
            when {
                field == FILES_FIELD -> files = theirs.files
                field.contains('.') -> {
                    val column = field.substringAfter('.')
                    rows[table]?.firstOrNull()?.put(column, value ?: JSONObject.NULL)
                }
                else -> rows[field] = theirs.rows[field] ?: emptyList()
            }
        }
        for ((key, clock) in seenBodies(theirs.clocks)) {
            if ((clocks[key] ?: "") < clock) {
                clocks[key] = clock
                changed = true
            }
        }
        var clock = ours.clock
        if (theirs.clock > clock) {
            clock = theirs.clock
            changed = true
        }
        var version = settle(Version(rows, files, clocks, clock))
        version = keepEditedNote(kind, version)
        return Joined(version, changed, ahead, conflict)
    }

    /** 删的时候没看到现在这份正文:笔记留着。 */
    private fun keepEditedNote(kind: String, version: Version): Version {
        if (kind != "book_note" || !trashed(version)) return version
        val saw = version.clocks[TRASHED_SAW_BODY] ?: version.clocks[TRASHED] ?: ""
        val body = version.clocks[BODY]
        if (body != null && body > saw) {
            val rows = version.rows.toMutableMap()
            val root = rows["library_items"]?.map { JSONObject(it.toString()) }?.toMutableList() ?: return version
            root.firstOrNull()?.put("deleted_at", JSONObject.NULL)
            rows["library_items"] = root
            return version.copy(rows = rows)
        }
        return version
    }

    /** 两边同时改了正文(谁也没看过谁的):时钟旧的那份。 */
    private fun concurrentBody(kind: String, ours: Version, theirs: Version): Version? {
        if (kind != "book_note") return null
        val a = bodyOf(ours) ?: return null
        val b = bodyOf(theirs) ?: return null
        if (a.first == b.first || hasSeenBody(theirs, a.second) || hasSeenBody(ours, b.second)) return null
        val loser = if (a.second < b.second) ours else theirs
        val clock = bodyOf(loser)?.second ?: return null
        return if (!trashed(loser) && clock > BASELINE_CEILING) loser else null
    }

    /** 没留在原处的那份正文做成另一条笔记:(编号, 内容)。由原编号和正文决定,各设备算出同一条。 */
    fun conflictCopy(original: String, loser: Version): Pair<String, Version>? {
        val (bodyText, clock) = bodyOf(loser) ?: return null
        val hash = Json.sha256Hex(original.toByteArray(Charsets.UTF_8) + byteArrayOf(0) + bodyText.toByteArray(Charsets.UTF_8))
        val key = "$original-c${hash.substring(0, 16)}"
        val body = if (bodyText.startsWith(CONFLICT_COPY_NOTICE)) bodyText else CONFLICT_COPY_NOTICE + bodyText
        val rows = loser.rows.mapValues { (_, list) -> list.map { JSONObject(it.toString()) } }.toMutableMap()
        rows["library_items"]?.firstOrNull()?.let {
            it.put("item_id", key)
            it.put("deleted_at", JSONObject.NULL)
        } ?: return null
        rows["item_notes"]?.firstOrNull()?.let {
            it.put("item_id", key)
            it.put("body", body)
        } ?: return null
        val copy = newVersion("book_note", rows, emptyList(), mapOf(seenBodyKey(clock) to clock), clock)
        return key to copy
    }

    /** 本机一样从没记过账的东西,每个字段的时钟从哪来。 */
    sealed class Origin {
        /** 刚在本机新建的:用这次改动的时钟。 */
        data class New(val clock: String) : Origin()

        /** 加入同步之前就有的:用内容里记着的改动时间,不晚于 nowMs。 */
        data class Found(val device: String, val fallbackMs: Long, val nowMs: Long) : Origin()

        /** 从备份恢复出来的:什么都比它新。 */
        data class Restored(val device: String) : Origin()
    }

    /** 第一次给一份内容配时钟。等于默认值的字段不算改动,压不过别处改过的值。 */
    fun firstVersion(
        kind: String,
        rows: SyncRows,
        files: List<SyncFileEntry>,
        filesComplete: Boolean,
        origin: Origin,
    ): Version {
        val device = when (origin) {
            is Origin.New -> deviceOf(origin.clock)
            is Origin.Found -> origin.device
            is Origin.Restored -> origin.device
        }
        val clocks = mutableMapOf<String, String>()
        for ((field, value) in fields(kind, rows, files)) {
            val untouched = isDefault(kind, field, value, rows) || (field == FILES_FIELD && !filesComplete)
            val clock = when {
                origin is Origin.Restored -> baseline(0, device)
                untouched -> baseline(1, device)
                origin is Origin.New -> origin.clock
                origin is Origin.Found -> {
                    val ms = (changedMs(kind, field, rows) ?: origin.fallbackMs).coerceAtMost(origin.nowMs)
                    "%013d-%06d-%s".format(Locale.ROOT, maxOf(ms, 2), 0, device)
                }
                else -> error("unreachable")
            }
            clocks[field] = clock
        }
        var latest = clocks.values.maxOrNull() ?: ""
        if (origin is Origin.New) latest = origin.clock
        val version = newVersion(kind, rows, files, clocks, latest)
        return noteEdited(version, setOf(BODY, TRASHED))
    }

    /** 升级以后表里多出来、记账里还没有的列,值还是默认的:时钟配成最早的。 */
    fun untouchedNewColumns(kind: String, rows: SyncRows, recorded: SyncRows, device: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for ((field, value) in fields(kind, rows, emptyList())) {
            if (!field.contains('.')) continue
            val table = field.substringBefore('.')
            val column = field.substringAfter('.')
            val known = recorded[table]?.firstOrNull()?.has(column) ?: true
            if (!known && isDefault(kind, field, value, rows)) out[field] = baseline(1, device)
        }
        return out
    }

    private fun isDefault(kind: String, field: String, value: Any?, rows: SyncRows): Boolean {
        val empty = when (value) {
            null, JSONObject.NULL -> true
            is String -> value.isEmpty()
            is JSONArray -> value.length() == 0
            else -> false
        }
        if (empty) return true
        return when {
            kind == "document" && field == "item_files.reading_status" -> value == "unread"
            kind == "book_note" && field == "item_notes.important" -> (value as? Number)?.toLong() == 0L
            kind == "book_highlight" && field == "item_annotations.important" -> (value as? Number)?.toLong() == 0L
            kind == "document" && field == "item_references" -> {
                val row = rows["item_references"]?.firstOrNull() ?: return true
                row.keys().asSequence().all { column ->
                    val cell = value(row, column)
                    when (column) {
                        "item_id", "title", "title_source", "title_suggestion_id" -> true
                        "title_locked" -> (cell as? Number)?.toLong() == 0L
                        "csl_type" -> cell == "document"
                        "extra_csl_json" -> cell == "{}"
                        else -> cell == null || cell == ""
                    }
                }
            }
            kind == "document" && field == "item_title_suggestions" -> true
            else -> false
        }
    }

    private val ANY_TIMES = listOf("updated_at", "deleted_at", "superseded_at", "uploaded_at", "added_at", "created_at")

    /** 内容里记着的、这个字段最后一次改的时间。 */
    private fun changedMs(kind: String, field: String, rows: SyncRows): Long? {
        val table = field.substringBefore('.', field)
        fun latest(tableName: String, columns: List<String>): Long? =
            rows[tableName]?.mapNotNull { row -> rowMs(row, columns) }?.maxOrNull()
        val root = EntitySpec.spec(kind)?.firstOrNull()?.name ?: return null
        return when {
            kind == "document" && field in setOf(
                "item_files.file_id", "item_files.item_id", "item_files.source_filename",
                "item_files.page_count", "item_files.bytes", "item_files.added_at",
            ) -> latest("item_files", listOf("added_at"))
            kind == "document" && field == FILES_FIELD -> latest("item_files", listOf("added_at"))
            kind == "ask_message" && field != "ask_conversation_messages.superseded_at" -> latest(root, listOf("created_at"))
            else -> latest(table, ANY_TIMES) ?: latest(root, ANY_TIMES)
        }
    }

    private fun rowMs(row: JSONObject, columns: List<String>): Long? =
        columns.mapNotNull { column ->
            val text = value(row, column) as? String ?: return@mapNotNull null
            try {
                java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli().coerceAtLeast(0)
            } catch (e: Exception) {
                null
            }
        }.maxOrNull()

    // ---------------------------------------------------------------- 旧格式改写(upgrade_legacy_sync_record)

    /** v36 以前的书每个字段的同步时钟换成现在的字段:取旧来源里最新的。 */
    private val LEGACY_DOCUMENT_CLOCKS: List<Pair<String, List<String>>> = listOf(
        "library_items.item_id" to listOf("documents.document_id"),
        "library_items.created_at" to listOf("documents.added_at"),
        "library_items.updated_at" to listOf("documents.updated_at"),
        "library_items.owner_user_id" to listOf("documents.owner_user_id"),
        "item_references" to listOf("documents.title", "documents.year", "documents.doi", "document_title_state"),
        "item_creators" to listOf("documents.authors_json"),
        "item_files" to listOf(
            "documents.source_filename", "documents.page_count", "documents.bytes", "documents.active_job_id",
            "documents.reading_status", "documents.added_at", "documents.last_opened_at",
        ),
        "item_title_suggestions" to listOf("document_metadata_suggestions"),
    )

    /** 一条同步记录按现在的表结构改写;本来就是现在的样子返回 null。 */
    fun upgradeLegacyRecord(kind: String, rows: SyncRows, clocks: Clocks): Pair<SyncRows, Clocks>? = when (kind) {
        "collection_member" -> upgradeLegacyMember(rows, clocks)
        "document" -> upgradeLegacyDocument(rows, clocks)
        else -> null
    }

    private fun pick(row: JSONObject, pairs: List<Pair<String, String>>): JSONObject {
        val out = JSONObject()
        for ((from, to) in pairs) if (row.has(from)) out.put(to, row.get(from))
        return out
    }

    private fun upgradeLegacyDocument(rows: SyncRows, clocks: Clocks): Pair<SyncRows, Clocks>? {
        val document = rows["documents"]?.firstOrNull() ?: return null
        val id = document.get("document_id")
        val item = pick(document, listOf("added_at" to "created_at", "updated_at" to "updated_at", "owner_user_id" to "owner_user_id"))
        item.put("item_id", id)
        item.put("item_type", "reference")
        val reference = pick(document, listOf("title" to "title", "year" to "year", "doi" to "doi"))
        reference.put("item_id", id)
        rows["document_title_state"]?.firstOrNull()?.let { state ->
            for ((from, to) in listOf("source" to "title_source", "suggestion_id" to "title_suggestion_id")) {
                if (state.has(from)) reference.put(to, state.get(from))
            }
            val locked = (value(state, "locked") as? Number)?.toLong() != 0L && value(state, "locked") != null ||
                value(state, "locked") == true
            reference.put("title_locked", if (locked) 1 else 0)
        }
        val authors = try {
            JSONArray((value(document, "authors_json") as? String) ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }
        val creators = (0 until authors.length()).map { position ->
            val author = authors.get(position)
            val literal = if (author is String) author else author.toString()
            JSONObject().put("item_id", id).put("position", position).put("role", "author").put("literal", literal)
        }
        val file = pick(
            document,
            listOf(
                "document_id" to "file_id", "source_filename" to "source_filename", "page_count" to "page_count",
                "bytes" to "bytes", "active_job_id" to "active_job_id", "reading_status" to "reading_status",
                "added_at" to "added_at", "last_opened_at" to "last_opened_at", "updated_at" to "updated_at",
            ),
        )
        file.put("item_id", id)
        val suggestions = (rows["document_metadata_suggestions"] ?: emptyList()).map { row ->
            val copy = JSONObject(row.toString())
            copy.remove("document_id")
            copy.put("item_id", id)
            copy
        }
        val out = linkedMapOf<String, List<JSONObject>>(
            "library_items" to listOf(item),
            "item_references" to listOf(reference),
            "item_creators" to creators,
            "item_files" to listOf(file),
            "item_title_suggestions" to suggestions,
        )
        val newClocks = mutableMapOf<String, String>()
        for ((field, sources) in LEGACY_DOCUMENT_CLOCKS) {
            sources.mapNotNull { clocks[it] }.maxOrNull()?.let { newClocks[field] = it }
        }
        for ((field, clock) in clocks) {
            if (!field.startsWith("documents.") && !field.startsWith("document_")) newClocks[field] = clock
        }
        return out to newClocks
    }

    private fun upgradeLegacyMember(rows: SyncRows, clocks: Clocks): Pair<SyncRows, Clocks>? {
        val old = rows["collection_documents"] ?: return null
        val members = old.map { row ->
            val copy = JSONObject()
            for (column in row.keys()) {
                val name = if (column == "document_id") "item_id" else column
                copy.put(name, row.get(column))
            }
            copy
        }
        val newClocks = clocks.mapKeys { (field, _) ->
            when {
                field == "collection_documents.document_id" -> "collection_items.item_id"
                field.startsWith("collection_documents.") -> "collection_items.${field.removePrefix("collection_documents.")}"
                else -> field
            }
        }
        return linkedMapOf<String, List<JSONObject>>("collection_items" to members) to newClocks
    }

    /** 旧版本设备发来的任务行:runtime_json 拆成几列 + job_stage_history(v33)。 */
    fun upgradeLegacyJob(rows: SyncRows): SyncRows {
        val job = rows["jobs"]?.firstOrNull() ?: return rows
        val quotedWorkflow = (job.opt("workflow") as? String)?.startsWith("\"") == true
        if (!job.has("runtime_json") && !job.has("status_json") && !quotedWorkflow) return rows
        val out = rows.mapValues { (_, list) -> list.map { JSONObject(it.toString()) } }.toMutableMap()
        val upgradedJob = out["jobs"]!!.first()
        if (upgradedJob.has("status_json")) {
            val status = upgradedJob.get("status_json")
            if (!upgradedJob.has("status")) {
                upgradedJob.put("status", if (status is String) status.trim('"') else status)
            }
            upgradedJob.remove("status_json")
        }
        (upgradedJob.opt("workflow") as? String)?.let { upgradedJob.put("workflow", it.trim('"')) }
        val runtime = try {
            JSONObject(upgradedJob.optString("runtime_json", "null"))
        } catch (e: Exception) {
            JSONObject()
        }
        val jobId = upgradedJob.opt("job_id") ?: JSONObject.NULL
        upgradedJob.remove("runtime_json")
        fun field(name: String): Any = if (runtime.has(name)) runtime.get(name) else JSONObject.NULL
        upgradedJob.put("stage_entered_at", field("stage_started_at"))
        upgradedJob.put("last_error_at", field("last_error_at"))
        upgradedJob.put("retry_count", if (runtime.has("retry_count")) runtime.get("retry_count") else 0)
        upgradedJob.put("last_retry_at", field("last_retry_at"))
        if (!out.containsKey("job_stage_history")) {
            val history = mutableListOf<JSONObject>()
            val entries = runtime.optJSONArray("stage_history")
            if (entries != null) {
                for (seq in 0 until entries.length()) {
                    val entry = entries.optJSONObject(seq) ?: continue
                    if (entry.opt("stage") !is String) continue
                    val row = JSONObject().put("job_id", jobId).put("seq", seq)
                    for (key in listOf(
                        "stage", "detail", "enter_at", "exit_at", "duration_ms", "terminal_status",
                        "progress_current", "progress_total",
                    )) {
                        row.put(key, if (entry.has(key)) entry.get(key) else JSONObject.NULL)
                    }
                    history += row
                }
            }
            out["job_stage_history"] = history
        }
        return out
    }
}
