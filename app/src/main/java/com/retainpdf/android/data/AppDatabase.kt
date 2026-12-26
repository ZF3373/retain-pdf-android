package com.retainpdf.android.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.sync.SyncDb
import com.retainpdf.android.data.db.AndroidSql
import com.retainpdf.android.data.db.Migrations
import com.retainpdf.android.data.db.Schema
import com.retainpdf.android.data.db.SyncSchema
import java.io.File

/**
 * 应用数据库:数据目录 filesDir/data,库文件 data/db/jobs.db(与电脑版布局一致)。
 * WAL 模式;单连接 + 锁(同步引擎与 UI 写入都经它)。
 */
class AppDatabase private constructor(context: Context) {
    val dataRoot: File = File(context.filesDir, "data").apply { mkdirs() }
    val dbFile: File = File(dataRoot, "db/jobs.db")
    private val lock = Any()
    private val database: SQLiteDatabase
    private val sql: Sql
    val syncDb: SyncDb

    init {
        dbFile.parentFile?.mkdirs()
        database = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        database.rawQuery("PRAGMA journal_mode=WAL", null).use { it.moveToFirst() }
        database.execSQL("PRAGMA foreign_keys=ON")
        database.rawQuery("PRAGMA busy_timeout=5000", null).use { it.moveToFirst() }
        sql = LockedSql(AndroidSql(database), lock)
        for (statement in Schema.CREATE_STATEMENTS + SyncSchema.CREATE_STATEMENTS + SyncSchema.triggerStatements()) {
            sql.exec(statement)
        }
        Migrations.run(sql)
        syncDb = SyncDb(sql)
    }

    fun <T> use(block: (Sql) -> T): T = synchronized(lock) { block(sql) }

    fun close() {
        synchronized(lock) { database.close() }
    }

    private class LockedSql(private val inner: Sql, private val lock: Any) : Sql {
        override fun exec(sql: String, args: List<Any?>) = synchronized(lock) { inner.exec(sql, args) }
        override fun query(sql: String, args: List<Any?>) = synchronized(lock) { inner.query(sql, args) }
        override fun <T> transaction(block: () -> T): T = synchronized(lock) { inner.transaction(block) }
    }

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: AppDatabase(context.applicationContext).also { instance = it }
            }
    }
}
