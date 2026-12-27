package com.retainpdf.android

import com.retainpdf.android.core.db.SerializedSql
import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.core.db.SqlResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 事务按线程记账的 Sql(模拟 Android SQLiteDatabase):同线程可嵌套,
 * 别的线程在外层事务未结束时开事务报
 * "cannot start a transaction within a transaction"(真机 HarmonyOS 上观察到的行为)。
 * SerializedSql 必须排掉跨线程交错。
 */
class SerializedSqlTest {
    private class ThreadAffineSql(private val connection: Connection) : Sql {
        @Volatile var owner: Thread? = null
        private val depth = ThreadLocal<Int>()
        override fun exec(sql: String, args: List<Any?>) {
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
                statement.execute()
            }
        }

        override fun query(sql: String, args: List<Any?>): SqlResult {
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
                statement.executeQuery().use { result ->
                    val meta = result.metaData
                    val columns = (1..meta.columnCount).map { meta.getColumnName(it) }
                    val rows = mutableListOf<List<Any?>>()
                    while (result.next()) {
                        rows += (1..meta.columnCount).map { result.getObject(it) }
                    }
                    return SqlResult(columns, rows)
                }
            }
        }

        override fun <T> transaction(block: () -> T): T {
            val current = Thread.currentThread()
            val held = depth.get() ?: 0
            if (held == 0) {
                check(owner == null) { "cannot start a transaction within a transaction" }
                owner = current
                connection.autoCommit = false
            }
            depth.set(held + 1)
            try {
                val result = block()
                check(owner === current) {
                    "cannot commit - transaction started on another thread"
                }
                if (held == 0) connection.commit()
                return result
            } catch (e: Exception) {
                if (held == 0) runCatching { connection.rollback() }
                throw e
            } finally {
                depth.set(held)
                if (held == 0) {
                    owner = null
                    connection.autoCommit = true
                }
            }
        }
    }

    private lateinit var base: File
    private lateinit var connection: Connection
    private lateinit var serialized: SerializedSql

    @Before
    fun setUp() {
        base = Files.createTempDirectory("retain-serial").toFile()
        connection = DriverManager.getConnection("jdbc:sqlite:${File(base, "t.db").absolutePath}")
        val inner = ThreadAffineSql(connection)
        inner.exec("CREATE TABLE t(id INTEGER PRIMARY KEY, v TEXT)")
        serialized = SerializedSql(inner)
    }

    @After
    fun tearDown() {
        serialized.close()
        runCatching { connection.close() }
        base.deleteRecursively()
    }

    @Test
    fun concurrentTransactionsFromPoolThreadsAllCommit() {
        val pool = Executors.newFixedThreadPool(8)
        val rounds = 60
        val done = CountDownLatch(rounds)
        val failures = AtomicInteger(0)
        repeat(rounds) { index ->
            pool.execute {
                try {
                    serialized.transaction {
                        serialized.exec("INSERT INTO t(v) VALUES(?)", listOf("row-$index"))
                        // 事务里再嵌套一层(引擎里 readEntity 等会在外层事务内再开)
                        serialized.transaction {
                            serialized.query("SELECT COUNT(*) FROM t").rows[0][0]
                        }
                        Thread.sleep(1)
                    }
                } catch (e: Exception) {
                    failures.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue("并发事务没跑完", done.await(60, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(0, failures.get())
        val count = serialized.query("SELECT COUNT(*) FROM t").rows[0][0] as Number
        assertEquals(rounds.toLong(), count.toLong())
    }

    @Test
    fun rollbackInsideSerializedTransactionWorks() {
        val error = runCatching {
            serialized.transaction {
                serialized.exec("INSERT INTO t(v) VALUES('x')")
                error("boom")
            }
        }.exceptionOrNull()
        assertEquals("boom", error?.message)
        val count = serialized.query("SELECT COUNT(*) FROM t").rows[0][0] as Number
        assertEquals(0L, count.toLong())
        // 失败之后还能继续用。
        serialized.transaction { serialized.exec("INSERT INTO t(v) VALUES('y')") }
        assertEquals(1L, (serialized.query("SELECT COUNT(*) FROM t").rows[0][0] as Number).toLong())
    }
}
