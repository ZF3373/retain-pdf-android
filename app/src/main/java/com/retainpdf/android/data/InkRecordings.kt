package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import java.io.InputStream
import java.io.OutputStream

internal data class InkClip(val id: Long, val created: Long, val duration: Long)

internal class InkRecordings(private val sql: Sql) {
    fun list(page: InkPage): List<InkClip> = sql.query(
        """SELECT id, created, duration FROM local_ink_recordings
            WHERE document_id=? AND pane=? AND job_id=? AND page=? ORDER BY created DESC""",
        listOf(page.documentId, page.pane.value, page.jobId, page.index),
    ).rows.map { row ->
        InkClip((row[0] as Number).toLong(), (row[1] as Number).toLong(), (row[2] as Number).toLong())
    }

    // 分块读写，避免录音超过 Android SQLite 单行窗口。
    fun save(page: InkPage, duration: Long, input: InputStream) = sql.transaction {
        sql.exec("""INSERT INTO local_ink_recordings(document_id, pane, job_id, page, created, duration)
            VALUES(?, ?, ?, ?, ?, ?)""",
            listOf(page.documentId, page.pane.value, page.jobId, page.index, System.currentTimeMillis(), duration))
        val id = sql.query("SELECT last_insert_rowid()").rows.single().single()
        val buffer = ByteArray(256 * 1024)
        var part = 0
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            sql.exec("INSERT INTO local_ink_audio VALUES(?, ?, ?)", listOf(id, part++, buffer.copyOf(length)))
        }
        require(part > 0)
    }

    fun writeTo(id: Long, output: OutputStream) {
        var part = 0
        while (true) {
            val row = sql.query("SELECT data FROM local_ink_audio WHERE recording=? AND part=?",
                listOf(id, part++)).rows.firstOrNull() ?: break
            output.write(row[0] as ByteArray)
        }
    }

    fun delete(id: Long) = sql.exec("DELETE FROM local_ink_recordings WHERE id=?", listOf(id))
}
