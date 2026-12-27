package com.retainpdf.android

import com.retainpdf.android.core.sync.Fetched
import com.retainpdf.android.core.sync.SyncStore
import com.retainpdf.android.core.sync.WebDavBackend
import com.retainpdf.android.core.sync.WebDavConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 坚果云拒绝点开头的隐藏文件名:临时名去掉点重试,再不行退回直接 PUT。 */
class WebDavNoHiddenTest {
    private lateinit var base: File
    private lateinit var davRoot: File
    private lateinit var dav: MiniWebDavServer
    private lateinit var url: String

    @Before
    fun setUp() {
        base = Files.createTempDirectory("retain-nohidden").toFile()
        davRoot = File(base, "dav-root").apply { mkdirs() }
        dav = MiniWebDavServer(davRoot, "u", "p", noHiddenFiles = true)
        url = dav.start()
    }

    @After
    fun tearDown() {
        runCatching { dav.stop() }
        base.deleteRecursively()
    }

    private fun backend(): WebDavBackend =
        WebDavBackend.create(WebDavConfig(url, "u", "p"), File(base, "cache"))

    @Test
    fun atomicWriteFallsBackWhenHiddenNamesAreRejected() {
        val backend = backend()
        val bytes = "{\"format\":1}".toByteArray()
        backend.writeAtomic("format.json", bytes)
        val stored = File(davRoot, "retainpdf/format.json")
        assertTrue(stored.isFile)
        assertEquals("{\"format\":1}", stored.readText())

        // 同一后端第二次写(升级 format.json 的场景)也成功,且覆盖旧内容。
        backend.writeAtomic("format.json", "{\"format\":2}".toByteArray())
        assertEquals("{\"format\":2}", stored.readText())

        // 深层路径同样能写。
        backend.writeAtomic("devices/abcd/changes/00000001.jsonl", "x".toByteArray())
        assertEquals("x", File(davRoot, "retainpdf/devices/abcd/changes/00000001.jsonl").readText())

        // 不留任何临时文件。
        val leftovers = davRoot.walkTopDown().filter { it.isFile && it.name.contains(".tmp-") }.toList()
        assertTrue("残留临时文件: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun fullCycleWorksWithoutHiddenNames() {
        val backend = backend()
        val store = SyncStore(backend, File(base, "work"))
        val (folderId, version) = store.ensureVersion()
        assertTrue(folderId.isNotEmpty())
        assertEquals(7L, version)

        store.writeDevice("dev0001", "tablet")
        val lines = listOf("{\"kind\":\"x\"}")
        val (segment, _) = store.writeSegmentLines("dev0001", 0, lines, emptyList(), emptyList())
        assertEquals(1L, segment)
        val read = store.readSegmentLines("dev0001", segment)
        assertEquals(lines, read)

        // 再开一个后端(模拟下一轮)还能读到。
        val second = SyncStore(backend(), File(base, "work2"))
        val (sameId, _) = second.ensureVersion()
        assertEquals(folderId, sameId)
        assertEquals(lines, second.readSegmentLines("dev0001", segment))
        val fetched = backend.read("devices/dev0001/device.json")
        assertTrue(fetched is Fetched.Bytes)
    }

    @Test
    fun normalServerStillUsesHiddenTempNames() {
        val plain = MiniWebDavServer(File(base, "plain-root").apply { mkdirs() }, null, null)
        val plainUrl = plain.start()
        try {
            val backend = WebDavBackend.create(WebDavConfig(plainUrl, "", ""), File(base, "cache2"))
            backend.writeAtomic("format.json", "ok".toByteArray())
            assertEquals("ok", File(base, "plain-root/retainpdf/format.json").readText())
        } finally {
            runCatching { plain.stop() }
        }
    }
}
