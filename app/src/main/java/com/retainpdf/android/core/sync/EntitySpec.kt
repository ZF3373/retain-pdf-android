package com.retainpdf.android.core.sync

/** 同步实体:根表 + 子表,与电脑版 db/sync.rs 的 entity_spec 一致。 */
object EntitySpec {
    data class Table(val name: String, val keyColumns: List<String>)

    val KINDS: List<String> = listOf(
        "upload", "document", "collection", "collection_member", "favorite",
        "job", "glossary", "asset", "conversation", "calculation", "operation",
    )

    val SEED_VERSIONS: Map<String, Int> = linkedMapOf(
        "upload" to 1, "document" to 2, "collection" to 1, "collection_member" to 1,
        "favorite" to 1, "job" to 1, "glossary" to 1, "asset" to 1,
        "conversation" to 1, "calculation" to 1, "operation" to 1,
    )

    private val SPECS: Map<String, List<Table>> = mapOf(
        "upload" to listOf(Table("uploads", listOf("upload_id"))),
        "document" to listOf(
            Table("documents", listOf("document_id")),
            Table("document_title_state", listOf("document_id")),
            Table("document_metadata_suggestions", listOf("document_id")),
        ),
        "collection" to listOf(Table("collections", listOf("collection_id"))),
        "collection_member" to listOf(Table("collection_documents", listOf("collection_id", "document_id"))),
        "favorite" to listOf(Table("favorites", listOf("favorite_id"))),
        "job" to listOf(
            Table("jobs", listOf("job_id")),
            Table("artifacts", listOf("job_id")),
            Table("job_artifact_entries", listOf("job_id")),
            Table("pipeline_attempts", listOf("job_id")),
            Table("pipeline_stages", listOf("job_id")),
            Table("pipeline_units", listOf("job_id")),
            Table("pipeline_dispatches", listOf("job_id")),
            Table("events", listOf("job_id")),
        ),
        "glossary" to listOf(Table("glossaries", listOf("glossary_id"))),
        "asset" to listOf(Table("assets", listOf("asset_id"))),
        "conversation" to listOf(
            Table("ai_conversations", listOf("conversation_id")),
            Table("ai_messages", listOf("conversation_id")),
        ),
        "calculation" to listOf(
            Table("agent_calculation_runs", listOf("calculation_id")),
            Table("agent_calculation_artifacts", listOf("calculation_id")),
        ),
        "operation" to listOf(
            Table("document_operations", listOf("operation_id")),
            Table("document_operation_attempts", listOf("operation_id")),
            Table("document_operation_events", listOf("operation_id")),
            Table("document_versions", listOf("operation_id")),
        ),
    )

    fun spec(kind: String): List<Table>? = SPECS[kind]

    fun localOnlyColumns(table: String): Set<String> = when (table) {
        "ai_conversations" -> setOf(
            "agent_runtime_id", "agent_session_cursor", "agent_session_revision", "agent_session_updated_at",
        )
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
