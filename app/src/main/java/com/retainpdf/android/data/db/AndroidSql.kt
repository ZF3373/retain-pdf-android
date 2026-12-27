package com.retainpdf.android.data.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteConstraintException
import com.retainpdf.android.core.db.ConstraintException
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.db.SqlResult

class AndroidSql(private val db: SQLiteDatabase) : Sql {
    private var inTransaction = false
    private var rollbackCause: Throwable? = null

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
        // SerializedSql 串行调用。内层共用外层保存点，即使内层异常被捕获也不能报告提交成功。
        if (inTransaction) {
            try {
                return block()
            } catch (e: Throwable) {
                rollbackCause = e
                throw e
            }
        }
        val name = "retainpdf_tx"
        db.execSQL("SAVEPOINT $name")
        inTransaction = true
        try {
            val result = block()
            rollbackCause?.let { throw it }
            // 延迟外键在最外层 RELEASE 时才检查。失败后保存点仍在，必须和写入失败一样回滚，
            // 否则后续同步都嵌在未提交的事务中，进程退出后书架和同步进度会一起丢失。
            db.execSQL("RELEASE $name")
            return result
        } catch (e: Throwable) {
            try {
                // 前导分号避免旧 Android 将 ROLLBACK TO 当作整个框架事务的 ROLLBACK。
                // ROLLBACK TO 保留目标保存点，随后只释放本层，不提交调用方的外层事务。
                db.execSQL(";ROLLBACK TO $name")
                db.execSQL("RELEASE $name")
            } catch (cleanup: Exception) {
                // 清理失败时不能让同步引擎按普通缺失父记录继续处理下一条。
                e.addSuppressed(cleanup)
                throw IllegalStateException("数据库事务回滚失败", e)
            }
            if (e is SQLiteConstraintException) {
                val message = e.message ?: "constraint"
                if (message.contains("FOREIGN KEY", ignoreCase = true)) throw ForeignKeyException(message)
                throw ConstraintException(message)
            }
            throw e
        } finally {
            inTransaction = false
            rollbackCause = null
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
