package com.retainpdf.android.data.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteConstraintException
import com.retainpdf.android.core.db.ConstraintException
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.db.SqlResult

class AndroidSql(private val db: SQLiteDatabase) : Sql {
    private var depth = 0
    private var failed = false

    override fun exec(sql: String, args: List<Any?>) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.toTypedArray())
    }

    override fun query(sql: String, args: List<Any?>): SqlResult {
        // 查询参数都是 TEXT 键或 LIMIT 数字;rawQuery 的字符串绑定经 SQLite 类型亲和即可。
        val cursor = db.rawQuery(sql, args.map { it?.toString() }.toTypedArray())
        return cursor.use { read(it) }
    }

    override fun <T> transaction(block: () -> T): T {
        // 不用框架的 beginTransaction:老系统(HarmonyOS 4.2)上它在库已有事务时
        // 直接报 "cannot start a transaction within a transaction"。
        // 这里自己管深度,外层用 SAVEPOINT(事务内外都能开),内层直接执行。
        if (depth > 0) {
            depth += 1
            try {
                return block()
            } catch (e: Exception) {
                failed = true
                throw e
            } finally {
                depth -= 1
            }
        }
        val name = "retainpdf_tx"
        // 库里已有别的事务(理论不该有,老系统上兜底):只 rollback 到保存点,不释放外层。
        val insideForeign = db.inTransaction()
        db.execSQL("SAVEPOINT $name")
        depth = 1
        failed = false
        var ok = false
        try {
            val result = block()
            ok = true
            return result
        } catch (e: SQLiteConstraintException) {
            if (e.message?.contains("FOREIGN KEY") == true) {
                throw ForeignKeyException(e.message ?: "foreign key")
            }
            throw ConstraintException(e.message ?: "constraint")
        } finally {
            depth = 0
            try {
                if (ok && !failed) {
                    db.execSQL("RELEASE $name")
                } else {
                    db.execSQL("ROLLBACK TO $name")
                    if (!insideForeign) db.execSQL("RELEASE $name")
                }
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
