package com.retainpdf.android

import com.retainpdf.android.core.db.ConstraintException
import com.retainpdf.android.core.db.ForeignKeyException
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.db.SqlResult
import java.sql.Connection
import java.sql.SQLException

/** JVM 测试用:SQLite JDBC 实现的 Sql。外键检查在提交时进行(与安卓一致)。 */
class JdbcSql(private val connection: Connection) : Sql {
    override fun exec(sql: String, args: List<Any?>) {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, args)
            statement.execute()
        }
    }

    override fun query(sql: String, args: List<Any?>): SqlResult {
        connection.prepareStatement(sql).use { statement ->
            bind(statement, args)
            statement.executeQuery().use { result ->
                val meta = result.metaData
                val columns = (1..meta.columnCount).map { meta.getColumnName(it) }
                val rows = mutableListOf<List<Any?>>()
                while (result.next()) {
                    val row = ArrayList<Any?>(columns.size)
                    for (index in 1..meta.columnCount) {
                        val value = result.getObject(index)
                        row += when (value) {
                            is Int -> value.toLong()
                            is Short -> value.toLong()
                            is Byte -> value.toLong()
                            else -> value
                        }
                    }
                    rows += row
                }
                return SqlResult(columns, rows)
            }
        }
    }

    override fun <T> transaction(block: () -> T): T {
        val previous = connection.autoCommit
        connection.autoCommit = false
        try {
            val result = block()
            try {
                connection.commit()
            } catch (e: SQLException) {
                runCatching { connection.rollback() }
                if (e.message?.contains("FOREIGN KEY") == true) {
                    throw ForeignKeyException(e.message ?: "foreign key")
                }
                if (e.errorCode == 19 || e.sqlState == "23000") {
                    throw ConstraintException(e.message ?: "constraint")
                }
                throw e
            }
            return result
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            throw e
        } finally {
            connection.autoCommit = previous
        }
    }

    private fun bind(statement: java.sql.PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { index, arg ->
            val position = index + 1
            when (arg) {
                null -> statement.setObject(position, null)
                is Long -> statement.setLong(position, arg)
                is Int -> statement.setLong(position, arg.toLong())
                is Double -> statement.setDouble(position, arg)
                is String -> statement.setString(position, arg)
                is ByteArray -> statement.setBytes(position, arg)
                else -> statement.setObject(position, arg)
            }
        }
    }
}
