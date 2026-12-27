package com.retainpdf.android.core.sync

/** 同步实体:根表 + 子表,与电脑版 db/sync.rs 的 entity_spec 一致(格式 7,数据库 v52)。 */
object EntitySpec {
    data class Table(val name: String, val keyColumns: List<String>)

    val KINDS: List<String> = listOf(
        "upload", "document", "collection", "collection_member", "job", "glossary", "tag",
        "book_note", "book_highlight", "ask_conversation", "ask_message", "ask_memory",
    )

    /** 以前同步过、后来删掉的种类:收到当过时的改动忽略,不当成新种类存着等升级。 */
    val RETIRED_KINDS: Set<String> = setOf("favorite", "asset", "conversation", "calculation", "operation")

    val SEED_VERSIONS: Map<String, Int> = linkedMapOf(
        "upload" to 1, "document" to 4, "collection" to 1, "collection_member" to 2,
        "job" to 2, "glossary" to 1, "tag" to 1,
        "book_note" to 1, "book_highlight" to 1,
        "ask_conversation" to 1, "ask_message" to 1, "ask_memory" to 1,
    )

    private val SPECS: Map<String, List<Table>> = mapOf(
        "upload" to listOf(Table("uploads", listOf("upload_id"))),
        "document" to listOf(
            Table("library_items", listOf("item_id")),
            Table("item_references", listOf("item_id")),
            Table("item_creators", listOf("item_id")),
            Table("item_files", listOf("item_id")),
            Table("item_title_suggestions", listOf("item_id")),
            Table("item_tags", listOf("item_id")),
            Table("item_relations", listOf("subject_item_id")),
        ),
        "collection" to listOf(Table("collections", listOf("collection_id"))),
        "collection_member" to listOf(Table("collection_items", listOf("collection_id", "item_id"))),
        "tag" to listOf(Table("tags", listOf("tag_id"))),
        "job" to listOf(
            Table("jobs", listOf("job_id")),
            Table("artifacts", listOf("job_id")),
            Table("job_artifact_entries", listOf("job_id")),
            Table("pipeline_attempts", listOf("job_id")),
            Table("pipeline_stages", listOf("job_id")),
            Table("pipeline_units", listOf("job_id")),
            Table("pipeline_dispatches", listOf("job_id")),
            Table("events", listOf("job_id")),
            Table("job_stage_history", listOf("job_id")),
        ),
        "glossary" to listOf(Table("glossaries", listOf("glossary_id"))),
        "book_note" to listOf(
            Table("library_items", listOf("item_id")),
            Table("item_notes", listOf("item_id")),
        ),
        "book_highlight" to listOf(
            Table("library_items", listOf("item_id")),
            Table("item_annotations", listOf("item_id")),
        ),
        "ask_conversation" to listOf(Table("ask_conversations", listOf("conversation_id"))),
        "ask_message" to listOf(Table("ask_conversation_messages", listOf("message_id"))),
        "ask_memory" to listOf(Table("ask_memories", listOf("memory_id"))),
    )

    fun spec(kind: String): List<Table>? = SPECS[kind]

    /** 根表里哪些行才是这一种(同一张主表上有几种实体时)。 */
    fun rootFilter(kind: String): String = when (kind) {
        "document" -> "item_type NOT IN ('note', 'annotation')"
        "book_note" -> "item_type = 'note'"
        "book_highlight" -> "item_type = 'annotation'"
        else -> "1"
    }

    /** 一个实体最多一行、按列合并的子表(其余子表整张当一个字段)。 */
    fun mergesByColumn(table: String): Boolean =
        table == "item_files" || table == "item_notes" || table == "item_annotations"

    /** 写入别的设备发来的实体时,按主键覆盖、不先删的子表(其余子表先删后插)。 */
    val UPSERT_CHILD_TABLES: Set<String> = setOf("item_files", "item_notes", "item_annotations")

    /** 删掉的内容也留着原文、照样合并的种类。 */
    fun keepsDeletedContent(kind: String): Boolean =
        kind == "book_note" || kind == "book_highlight" ||
            kind == "ask_conversation" || kind == "ask_message" || kind == "ask_memory"

    fun localOnlyColumns(table: String): Set<String> = when (table) {
        "item_files" -> setOf("chosen_version_id")
        "ask_conversation_messages" -> setOf("seq", "session_id", "client_message_id")
        else -> emptySet()
    }

    fun splitKey(kind: String, key: String): List<String>? {
        val spec = spec(kind) ?: return null
        val parts = if (spec[0].keyColumns.size == 1) listOf(key) else key.split('|')
        if (parts.size != spec[0].keyColumns.size || parts.any { it.isEmpty() }) return null
        return parts
    }

    fun isValidKey(key: String): Boolean =
        key.isNotEmpty() && key != "." && key != ".." &&
            key.all { it.isLetterOrDigit() && it.code < 128 || it in "-_.|" }

    fun isKindName(kind: String): Boolean =
        kind.isNotEmpty() && kind.length <= 40 && kind.all { it in 'a'..'z' || it == '_' }

    fun isDeviceId(name: String): Boolean =
        name.length == 16 && name.all { it in '0'..'9' || it in 'a'..'f' }

    fun isSha256(text: String): Boolean =
        text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}
