package com.retainpdf.android

import com.retainpdf.android.core.sync.Fetched
import com.retainpdf.android.core.sync.GitHubBackend
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.core.sync.SyncStore
import com.retainpdf.android.fixtures.GitHubFixture
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale

class GitHubBackendTest {
    private val remote = GitHubFixture()
    private val base = Files.createTempDirectory("github-sync").toFile()
    private val target = PaperSource(remote.repository, "", "")
    private val work = File(base, "work")
    private val folder = "RetainPDF-Sync/"
    private val pack = SyncStore.packPath("a".repeat(16), 1)
    private val devices = mutableListOf<TestDevice>()
    private val doc = "d".repeat(64)

    private fun backend(source: PaperSource = target) = GitHubBackend(source, remote.token, work, remote.api)
    private fun device(name: String) = TestDevice(base, name, work).also { devices += it }
    private fun TestDevice.engineOnGitHub() = SyncEngine(db, root, backend(), root.name)

    @After fun close() {
        devices.forEach { it.close() }
        remote.close()
        assertTrue(base.deleteRecursively())
    }

    @Test fun twoDevicesExchangeBooksNotesAndEditsWithoutRedundantCommits() {
        val a = device("tablet")
        val b = device("phone")
        val first = a.engineOnGitHub()
        val second = b.engineOnGitHub()
        remote.files["other/library.pdf"] = "untouched".encodeToByteArray()
        a.addBook(doc, "job-1", "upload-1", "succeeded")
        a.addNote("note-1", doc, "from tablet")
        a.addHighlight("mark-1", doc)
        a.addConversation("ask-1", doc)
        a.addMessage("msg-1", "ask-1", 1, "user", "test question", "1")
        assertTrue(first.runCycle().blobsUploaded > 0)
        val meta = JSONObject(remote.files.getValue(folder + "format.json").decodeToString())
        assertEquals(7, meta.getInt("version"))
        assertTrue(remote.files.keys.any { it.startsWith(folder) && it.endsWith(".pack") })
        assertTrue(remote.files.keys.any { it.startsWith(folder) && it.endsWith(".jsonl") })
        val received = second.runCycle()
        assertEquals(0, received.pending)
        assertEquals(0, received.rejected)
        assertEquals("from tablet", b.text("SELECT body FROM item_notes"))
        assertEquals("test question", b.text("SELECT text FROM ask_conversation_messages"))
        assertEquals(1L, b.count("SELECT count(*) FROM item_annotations"))
        assertEquals("%PDF source", File(b.root, "uploads/upload-1/book.pdf").readText())
        assertEquals("%PDF translated", File(b.root, "jobs/job-1/rendered/book-translated.pdf").readText())
        assertTrue(work.listFiles().isNullOrEmpty())
        b.exec("UPDATE item_notes SET body='reply'")
        b.exec("UPDATE item_files SET reading_status='done'")
        assertTrue(second.runCycle().exported > 0)
        first.runCycle()
        assertEquals("reply", a.text("SELECT body FROM item_notes"))
        assertEquals("done", a.text("SELECT reading_status FROM item_files"))
        assertEquals("phone", first.peers().single().name)
        val writes = remote.commits
        second.runCycle()
        assertEquals(writes, remote.commits)
        assertEquals("untouched", remote.files.getValue("other/library.pdf").decodeToString())
        assertFalse(remote.files.values.any { it.decodeToString().contains(remote.token) })
    }

    @Test fun formatSevenUsesAsciiPathsAndClocksAcrossDeviceLocales() {
        val tablet = device("tablet")
        val phone = device("phone")
        tablet.addBook(doc, "job", "upload", "succeeded")
        val original = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
            val engine = tablet.engineOnGitHub()
            val sent = engine.runCycle()
            assertNull(sent.maintenanceError)
            val dir = "${folder}devices/${sent.deviceId}/"
            assertTrue(remote.files.containsKey(dir + "packs/00000001.pack"))
            val lines = remote.files.getValue(dir + "changes/00000001.jsonl").decodeToString()
            val clock = Regex("[0-9]{13}-[0-9]{6}-${sent.deviceId}")
            for (line in lines.lineSequence().filter { it.isNotBlank() }) {
                val record = JSONObject(line)
                if (!record.has("kind")) continue
                assertTrue(clock.matches(record.getString("clock")))
                val fields = record.getJSONObject("clocks")
                for (key in fields.keys()) assertTrue(clock.matches(fields.getString(key)))
            }
            tablet.exec("UPDATE item_files SET reading_status='done'")
            assertEquals(1, engine.runCycle().exported)
            Locale.setDefault(Locale.Category.FORMAT, Locale.US)
            val received = phone.engineOnGitHub().runCycle()
            assertEquals(0, received.rejected + received.pending)
            assertEquals("done", phone.text("SELECT reading_status FROM item_files"))
            assertEquals("%PDF source", File(phone.root, "uploads/upload/book.pdf").readText())
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original)
        }
    }

    @Test fun interruptedSegmentDoesNotAdvanceLocalProgressAndCanRetry() {
        val device = device("tablet")
        val engine = device.engineOnGitHub()
        device.addBook(doc, "job", "upload", "succeeded")
        remote.conflictSuffix = ".jsonl"
        val err = assertThrows(PaperSyncException::class.java) { engine.runCycle() }
        assertTrue(err.message!!.contains("冲突"))
        assertTrue(remote.files.keys.any { it.endsWith(".pack") })
        assertFalse(remote.files.keys.any { it.endsWith(".jsonl") })
        assertFalse(device.db.dirty(1).isEmpty())
        remote.conflictSuffix = null
        assertTrue(engine.runCycle().exported > 0)
        assertTrue(device.db.dirty(1).isEmpty())
        assertEquals(1, remote.files.keys.count { it.endsWith(".jsonl") })
    }

    @Test fun probeDoesNotCommitAndEnforcesWriteAccess() {
        val store = SyncStore(backend(), work)
        store.probe()
        assertEquals(0, remote.commits)
        assertTrue(remote.files.isEmpty())
        remote.denyWrite = true
        val e = assertThrows(PaperSyncException::class.java) { store.probe() }
        assertTrue(e.message!!.contains("读写"))
        assertFalse(e.message!!.contains(remote.token))
        store.endCycle()
    }

    @Test fun probeRejectsUnusableFormatBeforeWritingAnything() {
        val path = folder + "format.json"
        val invalid = listOf(
            "broken" to "无法识别",
            """{"format":"other","version":7,"folder_id":"x"}""" to "不是 RetainPDF",
            """{"format":"retain-pdf-sync","version":7}""" to "folder_id",
            """{"format":"retain-pdf-sync","version":7,"folder_id":" "}""" to "folder_id",
            """{"format":"retain-pdf-sync","version":1,"folder_id":"x"}""" to "旧的测试格式",
            """{"format":"retain-pdf-sync","version":9,"folder_id":"x"}""" to "比这个版本新",
            """{"format":"retain-pdf-sync","version":8,"folder_id":"x"}""" to "比这个版本新",
        )
        remote.files[folder + pack] = byteArrayOf(1)
        remote.denyWrite = true // 先检验目录，错误不能被写权限提示掩盖。
        for ((json, hint) in invalid) {
            remote.files[path] = json.encodeToByteArray()
            val store = SyncStore(backend(), work)
            try {
                val e = assertThrows(PaperSyncException::class.java) { store.probe() }
                assertTrue("expected $hint, got ${e.message}", e.message!!.contains(hint))
            } finally {
                store.endCycle()
            }
        }
        assertEquals(0, remote.commits)
    }

    @Test fun probeReadsCompatibleFormatsWithoutInitializingOrMigratingThem() {
        val path = folder + "format.json"
        for (version in listOf(2, 7, 8)) {
            val json = """{"format":"retain-pdf-sync","version":$version,"folder_id":"abc"}"""
            remote.files[path] = json.encodeToByteArray()
            val store = SyncStore(backend(), work)
            try {
                store.probe()
                assertEquals(json, remote.files.getValue(path).decodeToString())
                assertEquals(0, remote.commits)
            } finally {
                store.endCycle()
            }
        }
    }

    @Test fun rejectsPublicRepoUnrelatedFolderMissingBranchOrTruncatedTreeBeforeWriting() {
        remote.privateRepo = false
        fun failWrite(source: PaperSource = target) = assertThrows(PaperSyncException::class.java) {
            backend(source).writeAtomic("format.json", byteArrayOf())
        }
        assertTrue(failWrite().message!!.contains("私有"))
        remote.privateRepo = true
        failWrite(target.copy(branch = "missing"))
        remote.files[folder + "my-paper.pdf"] = byteArrayOf(1)
        assertTrue(failWrite().message!!.contains("空目录"))
        remote.truncated = true
        assertTrue(failWrite().message!!.contains("截断"))
        assertEquals(0, remote.commits)
    }

    @Test fun invalidHostPathsAndOversizePackFailLocally() {
        assertThrows(IllegalArgumentException::class.java) {
            GitHubBackend(target, remote.token, work, "https://example.org/".toHttpUrl())
        }
        for (path in listOf(".github/workflows", "foo/../bar", "book//copy", "dir/.git")) {
            assertThrows(PaperSyncException::class.java) { backend(target.copy(folder = path)) }
        }
        val storage = backend()
        assertThrows(IllegalArgumentException::class.java) { storage.writeAtomic("../other.pdf", byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { storage.remove("format.json") }
        val huge = File(base, "large")
        RandomAccessFile(huge, "rw").use { it.setLength(100L * 1024 * 1024 + 1) }
        assertThrows(PaperSyncException::class.java) { storage.upload(pack, huge) }
        assertEquals(0, remote.requests)
    }

    @Test fun nestedFolderBinaryUploadIntegrityCacheAndCleanup() {
        val nested = target.copy(folder = "/论文 #1/备份/", branch = remote.branch)
        val storage = backend(nested)
        val source = File(base, "sample")
        val data = ByteArray(256 * 1024 + 1) { (it * 7).toByte() }
        source.writeBytes(data)
        storage.writeAtomic("format.json", "{}".encodeToByteArray())
        storage.upload(pack, source)
        storage.endCycle()
        val path = "论文 #1/备份/$pack"
        assertArrayEquals(data, remote.files[path])
        assertTrue(storage.read("missing") is Fetched.Missing)
        val local = storage.localCopy(pack)!!
        assertArrayEquals(data, local.readBytes())
        assertEquals(local, storage.localCopy(pack))
        assertEquals(1, remote.downloads)
        storage.endCycle()
        assertFalse(local.exists())
        remote.corrupt = path
        assertThrows(PaperSyncException::class.java) { storage.localCopy(pack) }
        assertTrue(work.listFiles().isNullOrEmpty())
        remote.corrupt = null
        storage.remove(pack)
        assertFalse(storage.exists(pack))
        assertFalse(remote.files.containsKey(path))
        assertTrue(remote.files.containsKey("论文 #1/备份/format.json"))
        storage.endCycle()
    }

    @Test fun staleSnapshotCannotOverwriteOrDeleteNewerData() {
        remote.files[folder + "format.json"] = "{}".encodeToByteArray()
        remote.files[folder + pack] = byteArrayOf(1)
        val storage = backend()
        assertTrue(storage.exists(pack))
        remote.files[folder + pack] = byteArrayOf(2)
        assertThrows(PaperSyncException::class.java) { storage.writeAtomic(pack, byteArrayOf(3)) }
        assertThrows(PaperSyncException::class.java) { storage.remove(pack) }
        assertArrayEquals(byteArrayOf(2), remote.files[folder + pack])
        assertEquals(0, remote.commits)
    }
}
