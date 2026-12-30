package com.retainpdf.android.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Build
import android.system.Os
import com.retainpdf.android.core.Json
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.sync.SyncFiles
import com.retainpdf.android.data.db.AndroidSql
import java.io.File

/** 同步会替换同名文件。Android 8.0 的 stat 只有秒级精度，改用内容摘要。 */
internal fun File.pdfVersion(): String {
    if (Build.VERSION.SDK_INT < 27) return SyncFiles.sha256File(this)
    val s = Os.stat(absolutePath)
    return "${s.st_dev}:${s.st_ino}:${s.st_size}:${s.st_mtime}:${s.st_mtim.tv_nsec}:${s.st_ctime}:${s.st_ctim.tv_nsec}"
}

/** 每本书的两个栏位独立建库，缓存丢失可重建。调用方始终在 IO 线程，绝不持有书库锁。 */
internal class FullTextCache(cacheDir: File) {
    private val dir = File(cacheDir, "fulltext")
    private fun path(id: String, pane: BookPane) = File(dir, "${Json.sha256Hex(id)}-${pane.value}.db")

    @Synchronized
    fun remove(id: String) {
        for (pane in BookPane.entries) path(id, pane).delete()
    }

    @Synchronized
    fun clear(): Boolean {
        val files = dir.listFiles() ?: return !dir.exists()
        return files.map { it.delete() || !it.exists() }.all { it }
    }

    @Synchronized
    fun <T : Any> read(
        id: String, pane: BookPane, pdf: File,
        build: (Sql) -> Unit, query: (Sql, String) -> T,
    ): T {
        val target = path(id, pane)
        val version = pdf.pdfVersion()
        fun load(): T? = SQLiteDatabase.openDatabase(target.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val sql = AndroidSql(db)
            if (sql.query("SELECT version FROM metadata").rows.singleOrNull()?.firstOrNull() != version) null
            else query(sql, version).also { check(pdf.pdfVersion() == version) }
        }
        if (target.isFile) {
            try {
                load()?.let { return it }
            } catch (_: SQLiteException) {
                // 缓存损坏或旧版结构不匹配时，重新从原 PDF 生成一次。
            }
            check(target.delete() || !target.exists())
        }
        dir.mkdirs()
        val temp = File.createTempFile("building-", ".tmp", dir)
        try {
            SQLiteDatabase.openOrCreateDatabase(temp, null).use { db ->
                val sql = AndroidSql(db)
                db.beginTransaction()
                try {
                    sql.exec("CREATE TABLE metadata(version TEXT NOT NULL)")
                    sql.exec("INSERT INTO metadata VALUES (?)", listOf(version))
                    build(sql)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            check(pdf.pdfVersion() == version && temp.renameTo(target))
        } finally {
            SQLiteDatabase.deleteDatabase(temp)
        }
        return checkNotNull(load())
    }
}
