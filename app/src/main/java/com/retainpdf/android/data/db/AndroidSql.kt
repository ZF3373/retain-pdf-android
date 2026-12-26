package com.retainpdf.android.data.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteConstraintException
import com.retainpdf.android.core.db.ConstraintException
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.db.SqlResult

class AndroidSql(private val db: SQLiteDatabase) : Sql {
    override fun exec(sql: String, args: List<Any?>) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.toTypedArray())
    }

    override fun query(sql: String, args: List<Any?>): SqlResult {
        // 查询参数都是 TEXT 键或 LIMIT 数字;rawQuery 的字符串绑定经 SQLite 类型亲和即可。
        val cursor = db.rawQuery(sql, args.map { it?.toString() }.toTypedArray())
        return cursor.use { read(it) }
    }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            try {
                db.endTransaction()
            } catch (e: SQLiteConstraintException) {
                if (e.message?.contains("FOREIGN KEY") == true) {
                    throw ForeignKeyException(e.message ?: "foreign key")
                }
                throw ConstraintException(e.message ?: "constraint")
            }
        }
    }

    private fun read(cursor: Cursor): SqlResult {
        val columns = cursor.columnNames.toList()
        val rows = mutableListOf<List<Any?>>()
        while (cursor.moveToNext()) {
            val row = ArrayList<Any?>(columns.size)
            for (index in columns.indices) {
                row += when (cursor.getType(index)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                    Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                    Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(index)
                    else -> null
                }
            }
            rows += row
        }
        return SqlResult(columns, rows)
    }
}
