package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import org.json.JSONArray
import org.json.JSONObject

/** 编辑原词或译文时保留桌面端的类型、匹配规则、语境和其他未在平板上展示的字段。 */
data class GlossaryEntry(
    val source: String,
    val target: String,
    val note: String,
    private val original: String? = null,
) {
    internal fun toJson(): JSONObject {
        val entry = original?.let { JSONObject(it) } ?: JSONObject()
            .put("level", "preferred").put("match_mode", "exact").put("context", "")
        return entry.put("source", source).put("target", target).put("note", note)
    }

    companion object {
        /** 不支持的结构整表只读，不能把解析到一半的内容当成完整词表写回。 */
        fun decode(json: String): List<GlossaryEntry>? = try {
            val array = JSONArray(json)
            List(array.length()) { index ->
                val entry = array.getJSONObject(index)
                val source = entry.getString("source")
                require(source.isNotBlank())
                GlossaryEntry(source, entry.optString("target", ""), entry.optString("note", ""), entry.toString())
            }
        } catch (_: Exception) {
            null
        }

        fun encode(entries: List<GlossaryEntry>): String =
            JSONArray().apply { entries.forEach { put(it.toJson()) } }.toString()
    }
}

internal enum class AddTermResult { ADDED, DUPLICATE, UNAVAILABLE }

/** 同步可能先于保存完成。锁内读取最新数组，只追加新对象，保留旧词条的缺省字段和桌面规则。 */
internal fun Sql.appendGlossaryEntry(id: String, entry: GlossaryEntry, now: String): AddTermResult = transaction {
    require(entry.source.isNotBlank() && entry.target.isNotBlank() && entry.note.isNotBlank())
    val raw = query("SELECT entries_json FROM glossaries WHERE glossary_id = ?", listOf(id))
        .rows.singleOrNull()?.firstOrNull() as? String ?: return@transaction AddTermResult.UNAVAILABLE
    val entries = GlossaryEntry.decode(raw) ?: return@transaction AddTermResult.UNAVAILABLE
    if (entries.any { it.source.trim() == entry.source.trim() }) return@transaction AddTermResult.DUPLICATE
    val json = JSONArray(raw).put(entry.toJson())
    exec("UPDATE glossaries SET entries_json = ?, updated_at = ? WHERE glossary_id = ?",
        listOf(json.toString(), now, id))
    AddTermResult.ADDED
}
