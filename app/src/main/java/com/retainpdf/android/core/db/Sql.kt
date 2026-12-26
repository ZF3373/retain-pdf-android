package com.retainpdf.android.core.db

/** 一次查询的结果:列名 + 行(值为 null/Long/Double/String/ByteArray)。 */
data class SqlResult(val columns: List<String>, val rows: List<List<Any?>>) {
    fun maps(): List<Map<String, Any?>> = rows.map { row -> columns.zip(row).toMap() }
}

/** 提交时仍有缺失的父行(外键)。 */
class ForeignKeyException(message: String) : Exception(message)

/** 除外键以外的约束(取值、唯一):这一条写不进本机的表。 */
class ConstraintException(message: String) : Exception(message)

/**
 * 最小 SQL 接口:安卓上包 SQLiteDatabase,JVM 测试里包 SQLite JDBC。
 * 同步引擎只通过它访问数据库,两端行为一致。
 */
interface Sql {
    fun exec(sql: String, args: List<Any?> = emptyList())
    fun query(sql: String, args: List<Any?> = emptyList()): SqlResult
    /** 一个事务;提交时外键缺失抛 ForeignKeyException(已回滚)。 */
    fun <T> transaction(block: () -> T): T
}
