package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import java.nio.ByteBuffer

internal data class InkPage(val documentId: String, val pane: BookPane, val jobId: String, val index: Int)

/** x、y 分别相对页宽和页高，笔宽相对页宽。 */
internal data class InkPoint(val x: Float, val y: Float, val pressure: Float = 1f)

// 插图的两个点为左上角、右下角。独立保存压缩数据，普通笔迹沿用原格式。
internal data class InkStroke(
    val seq: Int, val color: Int, val width: Float, val points: List<InkPoint>, val photo: ByteArray? = null,
)

/** 一次落笔增加一条线，或一次橡皮擦手势移除若干条线。 */
internal data class InkEdit(val strokes: List<InkStroke>, val erase: Boolean) {
    fun reversed() = copy(erase = !erase)

    fun applyTo(current: List<InkStroke>): List<InkStroke> {
        if (!erase) return (current + strokes).sortedBy { it.seq }
        val ids = strokes.mapTo(HashSet()) { it.seq }
        return current.filterNot { it.seq in ids }
    }
}

internal class InkStore(private val sql: Sql) {
    private fun InkPage.args() = listOf(documentId, pane.value, jobId, index)

    fun load(page: InkPage): List<InkStroke> = sql.query(
        """SELECT seq, color, width, points, image FROM local_ink_strokes
           LEFT JOIN local_ink_photos USING(document_id, pane, job_id, page, seq)
           WHERE document_id=? AND pane=? AND job_id=? AND page=? ORDER BY seq""",
        page.args(),
    ).rows.map { row ->
        val buffer = ByteBuffer.wrap(row[3] as ByteArray)
        require(buffer.remaining() > 0 && buffer.remaining() % POINT_BYTES == 0)
        val points = List(buffer.remaining() / POINT_BYTES) { InkPoint(buffer.float, buffer.float, buffer.float) }
        InkStroke((row[0] as Number).toInt(), (row[1] as Number).toInt(), (row[2] as Number).toFloat(), points, row[4] as? ByteArray)
    }

    fun save(page: InkPage, edit: InkEdit) = sql.transaction {
        for (stroke in edit.strokes) {
            val key = page.args() + stroke.seq
            if (edit.erase) {
                sql.exec(
                    "DELETE FROM local_ink_strokes WHERE document_id=? AND pane=? AND job_id=? AND page=? AND seq=?",
                    key,
                )
            } else {
                val buffer = ByteBuffer.allocate(stroke.points.size * POINT_BYTES)
                for (point in stroke.points) buffer.putFloat(point.x).putFloat(point.y).putFloat(point.pressure)
                sql.exec(
                    """INSERT INTO local_ink_strokes(document_id, pane, job_id, page, seq, color, width, points)
                       VALUES(?, ?, ?, ?, ?, ?, ?, ?)""",
                    key + listOf(stroke.color, stroke.width.toDouble(), buffer.array()),
                )
                if (stroke.photo != null) {
                    sql.exec("INSERT INTO local_ink_photos VALUES(?, ?, ?, ?, ?, ?)", key + stroke.photo)
                }
            }
        }
    }

    private companion object {
        const val POINT_BYTES = 3 * Float.SIZE_BYTES
    }
}
