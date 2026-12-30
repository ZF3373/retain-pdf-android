package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** 同步格式 7 的页面相对坐标，原点在可见页面左上角。 */
internal data class HighlightRect(val x: Float, val y: Float, val w: Float, val h: Float)

internal data class BookHighlight(
    val id: String,
    val pane: BookPane,
    val page: Int,
    val quote: String,
    val rects: List<HighlightRect>,
    val translationIssue: TranslationIssue?,
) {
    val unknownVersion get() = translationIssue != null
    val removable get() = pane == BookPane.SOURCE && id.startsWith(TABLET_HIGHLIGHT)
}

private const val TABLET_HIGHLIGHT = "hl-android-"
private const val MAX_RECTS_JSON = 131072

internal fun decodeHighlightRects(json: String): List<HighlightRect> {
    if (json.length > MAX_RECTS_JSON) return emptyList()
    val values = try {
        JSONArray(json)
    } catch (_: JSONException) {
        return emptyList()
    }
    fun JSONObject.number(key: String) = (opt(key) as? Number)?.toFloat() ?: Float.NaN
    return buildList {
        for (index in 0 until values.length()) {
            val obj = values.optJSONObject(index) ?: continue
            val x = obj.number("x")
            val y = obj.number("y")
            val w = obj.number("w")
            val h = obj.number("h")
            // 只容忍浮点舍入的微小越界。不能把 PDF 点或损坏的数据当成整页矩形。
            if (x !in 0f..<1f || y !in 0f..<1f || !(x + w > x && y + h > y) ||
                x + w > 1.000001f || y + h > 1.000001f) continue
            add(HighlightRect(x, y, minOf(w, 1f - x), minOf(h, 1f - y)))
        }
    }
}

internal class BookHighlights(private val sql: Sql) {
    fun addSource(
        documentId: String, page: Int, quote: String, rects: List<HighlightRect>, suffix: String, now: String,
    ): Boolean {
        require(page in 0 until Int.MAX_VALUE && quote.isNotBlank() && rects.isNotEmpty())
        val id = TABLET_HIGHLIGHT + suffix
        val json = JSONArray().apply {
            for (r in rects) put(JSONObject().put("x", r.x).put("y", r.y).put("w", r.w).put("h", r.h))
        }.toString()
        require(decodeHighlightRects(json).size == rects.size)
        return sql.transaction {
            // 重复点击不叠色，也不把已同步的同一处标注复制成平板标注。
            val existing = sql.query(
                """SELECT a.rects_json FROM item_annotations a JOIN library_items i ON i.item_id=a.item_id
                   WHERE a.file_id=? AND a.pane='source' AND a.page=? AND i.deleted_at IS NULL
                     AND length(a.rects_json) <= $MAX_RECTS_JSON""", listOf(documentId, page + 1),
            ).rows
            if (existing.any { decodeHighlightRects(it[0] as String) == rects }) return@transaction false
            val parent = sql.query(
                """SELECT f.item_id FROM item_files f JOIN library_items book ON book.item_id=f.item_id
                   WHERE f.file_id=? AND book.deleted_at IS NULL""", listOf(documentId),
            ).rows.single().single()
            sql.exec("""INSERT INTO library_items(item_id,item_type,parent_item_id,created_at,updated_at)
                VALUES(?,'annotation',?,?,?)""", listOf(id, parent, now, now))
            sql.exec("""INSERT INTO item_annotations(item_id,file_id,annotation_type,color,pane,page,rects_json,sort_y,quote_exact)
                VALUES(?,?,'highlight','yellow','source',?,?,?,?)""",
                listOf(id, documentId, page + 1, json, rects.minOf { it.y }.toDouble(), quote.trim()))
            true
        }
    }

    fun removeSource(documentId: String, mark: BookHighlight, now: String) {
        require(mark.removable)
        sql.exec("""UPDATE library_items SET deleted_at=?, updated_at=?
            WHERE item_type='annotation' AND item_id=? AND deleted_at IS NULL
              AND EXISTS (SELECT 1 FROM item_annotations WHERE item_id=? AND file_id=? AND pane='source')""",
            listOf(now, now, mark.id, mark.id, documentId))
    }

    private fun translationIssue(documentId: String, root: File, opened: TranslationPdf?): TranslationIssue? {
        if (opened == null) return TranslationIssue.UNKNOWN_VERSION
        opened.issue?.let { return it }
        if (opened != sql.translationPdf(root, opened.jobId)) return TranslationIssue.FILE_CHANGED
        // 版本表没有 job_id。仅在唯一成功的译文任务就是打开的任务时接受无版本的旧标注。
        val single = sql.query(
            """SELECT job_id FROM jobs WHERE document_id=? AND status='succeeded' AND workflow<>'ocr' LIMIT 2""",
            listOf(documentId),
        ).rows.singleOrNull()?.first()
        return if (single == opened.jobId) null else TranslationIssue.UNKNOWN_VERSION
    }

    /** 同步后在同一个数据库快照内核对任务、产物和标记。行框解析放在事务外。 */
    fun list(documentId: String, root: File, opened: TranslationPdf?, fullQuotes: Boolean = false): List<BookHighlight> {
        val (issue, rows) = sql.transaction {
            translationIssue(documentId, root, opened) to highlightRows(documentId, fullQuotes)
        }
        return rows.mapNotNull { row ->
            val pane = BookPane.entries.find { it.value == row[1] } ?: return@mapNotNull null
            val blocked = when {
                pane == BookPane.SOURCE -> null
                issue != null -> issue
                row[5] != null || row[7] != null || (row[6] != null && row[6] != opened?.jobId) ->
                    TranslationIssue.UNKNOWN_VERSION
                else -> null
            }
            BookHighlight(row[0] as String, pane, (row[2] as Number).toInt() - 1,
                (row[3] as? String).orEmpty().trim(),
                if (blocked != null) emptyList() else decodeHighlightRects(row[4] as? String ?: "[]"), blocked)
        }
    }

    private fun highlightRows(documentId: String, fullQuotes: Boolean): List<List<Any?>> {
        val quote = if (fullQuotes) "a.quote_exact" else "substr(a.quote_exact,1,512)"
        // 同步时尚未抵达的外键会被置空，原值保存在 sync_missing_refs，不能误当成无版本。
        return sql.query(
            """SELECT a.item_id, a.pane, a.page, $quote,
                      CASE WHEN length(a.rects_json) <= $MAX_RECTS_JSON THEN a.rects_json END,
                      COALESCE(a.translation_version_id, m.target), f.active_job_id, f.chosen_version_id
               FROM item_annotations a
               JOIN library_items i ON i.item_id=a.item_id
               JOIN item_files f ON f.file_id=a.file_id
               JOIN library_items book ON book.item_id=f.item_id
               LEFT JOIN sync_missing_refs m ON m.table_name='item_annotations' AND m.row_id=a.item_id
                    AND m.column_name='translation_version_id'
               WHERE a.file_id=? AND book.deleted_at IS NULL AND i.deleted_at IS NULL
                 AND (i.parent_item_id IS NULL OR i.parent_item_id=f.item_id)
                 AND i.item_type='annotation' AND a.annotation_type='highlight' AND a.color='yellow'
                 AND a.page BETWEEN 1 AND 2147483647
               ORDER BY a.page, a.pane, a.sort_y, a.item_id""",
            listOf(documentId),
        ).rows
    }
}
