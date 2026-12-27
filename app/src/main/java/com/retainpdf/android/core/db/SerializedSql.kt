package com.retainpdf.android.core.db

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/**
 * 把一个 Sql 的所有操作固定到一个专用线程上按序执行。
 * Android 的 SQLiteDatabase 事务按调用线程记账,协程在 Dispatchers.IO 线程池里
 * 会换线程,事务交错就报 "cannot start a transaction within a transaction"。
 * 单线程队列从根上排掉交错;已在库线程上的调用(事务块内部)直接执行,避免排队自等。
 */
class SerializedSql(private val inner: Sql) : Sql {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "retainpdf-db").apply { isDaemon = true }
    }
    @Volatile private var worker: Thread? = null

    private fun <T> onDbThread(block: () -> T): T {
        if (Thread.currentThread() === worker) return block()
        val future = FutureTask {
            worker = Thread.currentThread()
            block()
        }
        executor.execute(future)
        return try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    override fun exec(sql: String, args: List<Any?>) = onDbThread { inner.exec(sql, args) }
    override fun query(sql: String, args: List<Any?>): SqlResult = onDbThread { inner.query(sql, args) }
    override fun <T> transaction(block: () -> T): T = onDbThread { inner.transaction(block) }

    fun close() {
        executor.shutdown()
    }
}
