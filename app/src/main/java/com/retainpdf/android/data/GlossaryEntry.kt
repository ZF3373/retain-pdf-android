package com.retainpdf.android.data

import org.json.JSONArray
import org.json.JSONObject

/** 编辑原词或译文时保留桌面端的类型、匹配规则、语境和其他未在平板上展示的字段。 */
data class GlossaryEntry(
    val source: String,
    val target: String,
    val note: String,
    private val original: String? = null,
) {
    private fun toJson(): JSONObject {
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
