package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql

internal sealed interface BookEdit {
    data class Status(val value: String) : BookEdit {
        init { require(value in setOf("unread", "reading", "done")) }
    }
    data class Membership(val collectionId: String, val member: Boolean) : BookEdit
}

/** 单本和多选共用格式 7 业务表、触发器和事务。选择后被同步删除的书或合集不能留下部分修改。 */
internal fun Sql.editBooks(ids: Set<String>, edit: BookEdit, now: String) {
    require(ids.isNotEmpty())
    transaction {
        if (edit is BookEdit.Membership) {
            check(query("SELECT 1 FROM collections WHERE collection_id = ?", listOf(edit.collectionId)).rows.isNotEmpty())
        }
        for (id in ids) {
            check(query(
                """SELECT 1 FROM library_items i JOIN item_files f ON f.item_id = i.item_id
                   WHERE i.item_id = ? AND i.deleted_at IS NULL AND i.item_type NOT IN ('note', 'annotation')""",
                listOf(id),
            ).rows.isNotEmpty())
            when (edit) {
                is BookEdit.Status -> exec(
                    "UPDATE item_files SET reading_status = ?, updated_at = ? WHERE item_id = ? AND reading_status <> ?",
                    listOf(edit.value, now, id, edit.value),
                )
                is BookEdit.Membership -> if (edit.member) {
                    exec(
                        "INSERT OR IGNORE INTO collection_items(collection_id, item_id, added_at) VALUES(?, ?, ?)",
                        listOf(edit.collectionId, id, now),
                    )
                } else {
                    exec("DELETE FROM collection_items WHERE collection_id = ? AND item_id = ?", listOf(edit.collectionId, id))
                }
            }
        }
    }
}
