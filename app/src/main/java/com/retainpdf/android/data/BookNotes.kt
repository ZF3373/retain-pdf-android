package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql

internal class BookNotes(private val sql: Sql) {
    fun list(documentId: String? = null, noteId: String? = null): List<FavoriteRow> {
        val file = if (documentId == null) "" else "AND n.file_id = ?"
        val item = if (noteId == null) "" else "AND n.item_id = ?"
        return sql.query(
            """SELECT n.item_id, n.file_id, n.page, n.quote_exact, n.body, i.created_at, r.title, n.pane, n.important
               FROM item_notes n
               JOIN library_items i ON i.item_id = n.item_id
               JOIN item_files f ON f.file_id = n.file_id
               JOIN library_items book ON book.item_id = f.item_id
               LEFT JOIN item_references r ON r.item_id = f.item_id
               WHERE i.item_type = 'note' AND i.deleted_at IS NULL AND book.deleted_at IS NULL
                 $file $item ORDER BY i.created_at DESC, n.item_id""",
            listOfNotNull(documentId, noteId),
        ).rows.map { row ->
            FavoriteRow(
                row[0] as String, row[1] as String, (row[2] as Number).toInt() - 1,
                BookPane.fromValue(row[7]), row[3] as String, row[4] as String, row[5] as String,
                row[6] as? String, (row[8] as Number).toInt() == 1,
            )
        }
    }

    // 同步可能在打开对话框后改写笔记。只对用户看到的那一条执行修改，书名变化不影响笔记。
    private fun change(before: FavoriteRow, write: () -> Unit): Boolean = sql.transaction {
        val current = list(before.documentId, before.favoriteId).singleOrNull()
        if (current?.copy(bookTitle = before.bookTitle) != before) return@transaction false
        write()
        true
    }

    fun edit(before: FavoriteRow, body: String, important: Boolean, now: String): Boolean {
        require(body.isNotBlank() || before.quoteText.isNotBlank())
        return change(before) {
            if (body != before.note || important != before.important) {
                sql.exec("UPDATE item_notes SET body = ?, important = ? WHERE item_id = ?",
                    listOf(body, if (important) 1 else 0, before.favoriteId))
                sql.exec("UPDATE library_items SET updated_at = ? WHERE item_id = ?", listOf(now, before.favoriteId))
            }
        }
    }

    fun trash(before: FavoriteRow, now: String): Boolean = change(before) {
        sql.exec("UPDATE library_items SET deleted_at = ?, updated_at = ? WHERE item_id = ?",
            listOf(now, now, before.favoriteId))
    }
}
