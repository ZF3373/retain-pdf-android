package com.retainpdf.android

import com.retainpdf.android.data.AnnotationBackup
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkRecordings
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnotationBackupTest {
    private val base = Files.createTempDirectory("retain-annotation-backup").toFile()
    private val folder = java.io.File(base, "shared").apply { mkdirs() }
    private val a = TestDevice(base, "a", folder)
    private val b = TestDevice(base, "b", folder)
    private val id = "d".repeat(64)
    private val job = "20261001000000-aaaaaa"
    private val source = InkPage(id, BookPane.SOURCE, "", 0)
    private val photo = InkStroke(2, 0, 0f, listOf(InkPoint(.1f, .2f), InkPoint(.4f, .6f)), byteArrayOf(4, 5, 6))
    private val pen = InkStroke(1, 0xFFFF0000.toInt(), .003f, listOf(InkPoint(.2f, .1f, .7f), InkPoint(.3f, .9f)))
    private val audio = ByteArray(540_123) { it.toByte() }

    init {
        a.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        b.addBook(id, job, "20261001000000-bbbbbb", "succeeded")
        addAnnotation(a)
    }

    @After
    fun close() {
        a.close()
        b.close()
        base.deleteRecursively()
    }

    @Test
    fun roundTripPreviewImportAndDuplicateImportAreSafe() {
        val bytes = export(a)
        val preview = AnnotationBackup.preview(JdbcSql(b.connection), ByteArrayInputStream(bytes), id)
        assertEquals(1, preview.strokes)
        assertEquals(1, preview.photos)
        assertEquals(1, preview.recordings)
        assertEquals(0, preview.duplicates)
        assertEquals(0, preview.conflicts)

        val result = AnnotationBackup.import(JdbcSql(b.connection), ByteArrayInputStream(bytes), id)
        assertEquals(1, result.insertedStrokes)
        assertEquals(1, result.insertedPhotos)
        assertEquals(1, result.insertedRecordings)
        assertEquals(3L, b.count("SELECT count(*) FROM local_ink_audio"))
        val restored = InkStore(JdbcSql(b.connection)).load(source)
        assertEquals(pen, restored.first())
        assertArrayEquals(photo.photo, restored.last().photo)
        assertEquals(photo.points, restored.last().points)
        val clips = InkRecordings(JdbcSql(b.connection))
        val sound = ByteArrayOutputStream()
        clips.writeTo(clips.list(source).single().id, sound)
        assertArrayEquals(audio, sound.toByteArray())

        val repeated = AnnotationBackup.import(JdbcSql(b.connection), ByteArrayInputStream(bytes), id)
        assertEquals(0, repeated.insertedStrokes)
        assertEquals(0, repeated.insertedPhotos)
        assertEquals(0, repeated.insertedRecordings)
        assertEquals(3, repeated.skippedDuplicates)
        assertEquals(3, AnnotationBackup.preview(JdbcSql(b.connection), bytes.inputStream(), id).duplicates)
        assertEquals(2L, b.count("SELECT count(*) FROM local_ink_strokes"))
        assertEquals(1L, b.count("SELECT count(*) FROM local_ink_recordings"))
    }

    @Test
    fun conflictIsPreviewedAndExistingDataIsPreserved() {
        val bytes = export(a)
        val green = pen.copy(seq = 2, color = 0xFF00FF00.toInt())
        InkStore(JdbcSql(b.connection)).save(source, InkEdit(listOf(green), false))
        val preview = AnnotationBackup.preview(JdbcSql(b.connection), ByteArrayInputStream(bytes), id)
        assertEquals(1, preview.conflicts)
        val result = AnnotationBackup.import(JdbcSql(b.connection), ByteArrayInputStream(bytes), id)
        assertEquals(1, result.skippedConflicts)
        assertEquals(0L, b.count("SELECT count(*) FROM local_ink_photos"))
        assertEquals(listOf(pen, green), InkStore(JdbcSql(b.connection)).load(source))
    }

    @Test
    fun corruptOrWrongBookBackupDoesNotWriteAnything() {
        val bytes = export(a)
        assertThrows(IllegalArgumentException::class.java) {
            AnnotationBackup.import(JdbcSql(b.connection), ByteArrayInputStream("broken".toByteArray()), id)
        }
        assertEquals(0L, b.count("SELECT count(*) FROM local_ink_strokes"))
        assertThrows(IllegalArgumentException::class.java) {
            AnnotationBackup.import(JdbcSql(b.connection), ByteArrayInputStream(bytes), "e".repeat(64))
        }
        assertEquals(0L, b.count("SELECT count(*) FROM local_ink_strokes"))
    }

    @Test
    fun wholeLibraryChecksBookJobAndActualPageRanges() {
        val second = "e".repeat(64)
        val otherJob = "20261002000000-aaaaaa"
        val otherUpload = "20261002000000-bbbbbb"
        a.addBook(second, otherJob, otherUpload, "succeeded")
        val store = InkStore(JdbcSql(a.connection))
        val anotherBook = source.copy(documentId = second)
        val translated = InkPage(id, BookPane.TRANSLATED, job, 4)
        val wrongJob = translated.copy(jobId = otherJob, index = 0)
        val outOfRange = source.copy(index = 3)
        for (page in listOf(anotherBook, translated, wrongJob, outOfRange)) store.save(page, InkEdit(listOf(pen), false))

        val bytes = export(a, null)
        val sql = JdbcSql(b.connection)
        val target = AnnotationBackup.Target(translatedPages = { if (it == job) 5 else 1 })
        val preview = AnnotationBackup.preview(sql, bytes.inputStream(), target)
        assertEquals(2, preview.books)
        assertEquals(7, preview.total)
        assertEquals(3, preview.unavailable)
        assertEquals(4, preview.additions)
        assertEquals(0L, b.count("SELECT count(*) FROM local_ink_strokes"))
        assertThrows(AnnotationBackup.BackupException::class.java) {
            AnnotationBackup.import(sql, bytes.inputStream(), id)
        }
        assertEquals(0L, b.count("SELECT count(*) FROM local_ink_strokes"))
        b.addBook(second, otherJob, otherUpload, "succeeded")
        val plan = AnnotationBackup.preview(sql, bytes.inputStream(), target)
        val result = AnnotationBackup.import(sql, bytes.inputStream(), target, plan)
        assertEquals(2, result.skippedConflicts)
        assertEquals(listOf(pen), InkStore(sql).load(anotherBook))
        assertEquals(listOf(pen), InkStore(sql).load(translated))
        assertTrue(InkStore(sql).load(wrongJob).isEmpty() && InkStore(sql).load(outOfRange).isEmpty())
        val again = AnnotationBackup.preview(sql, bytes.inputStream(), target)
        assertEquals(5, again.duplicates)
        assertEquals(0, again.additions)
    }

    @Test
    fun modifiedPhotoAndAudioAreConflictsNotDuplicates() {
        val sql = JdbcSql(b.connection)
        val bytes = export(a)
        AnnotationBackup.import(sql, bytes.inputStream(), id)
        b.exec("UPDATE local_ink_photos SET image=?", byteArrayOf(9))
        b.exec("UPDATE local_ink_audio SET data=? WHERE part=2", byteArrayOf(9))
        val preview = AnnotationBackup.preview(sql, bytes.inputStream(), id)
        assertEquals(1, preview.duplicates)
        assertEquals(2, preview.conflicts)
        assertEquals(2, AnnotationBackup.import(sql, bytes.inputStream(), id).skippedConflicts)
        assertArrayEquals(byteArrayOf(9), InkStore(sql).load(source).last().photo)
        assertEquals(1L, b.count("SELECT length(data) FROM local_ink_audio WHERE part=2"))
    }

    @Test
    fun truncatedModifiedOrTrailingDataRollsBackEveryTable() {
        val sql = JdbcSql(b.connection)
        val prior = source.copy(index = 2)
        InkStore(sql).save(prior, InkEdit(listOf(pen), false))
        val bytes = export(a)
        val modified = bytes.copyOf().also { it[it.lastIndex - 50] = (it[it.lastIndex - 50] + 1).toByte() }
        for (bad in listOf(bytes.copyOf(bytes.size - 1), modified, bytes + 1.toByte())) {
            assertThrows(AnnotationBackup.BackupException::class.java) { AnnotationBackup.preview(sql, bad.inputStream(), id) }
            assertThrows(AnnotationBackup.BackupException::class.java) { AnnotationBackup.import(sql, bad.inputStream(), id) }
            assertEquals(listOf(pen), InkStore(sql).load(prior))
            assertTrue(InkStore(sql).load(source).isEmpty())
            for (table in listOf("photos", "recordings", "audio")) assertEquals(0L, b.count("SELECT count(*) FROM local_ink_$table"))
        }
    }

    @Test
    fun cancellationDuringAudioWriteLeavesNoPartialRecords() {
        val sql = JdbcSql(b.connection)
        val bytes = export(a)
        val preview = AnnotationBackup.preview(sql, bytes.inputStream(), id)
        val target = AnnotationBackup.Target(id, checkActive = {
            if (b.count("SELECT count(*) FROM local_ink_audio") > 0) throw CancellationException()
        })
        assertThrows(CancellationException::class.java) { AnnotationBackup.import(sql, bytes.inputStream(), target, preview) }
        for (table in listOf("strokes", "photos", "recordings", "audio")) {
            assertEquals(0L, b.count("SELECT count(*) FROM local_ink_$table"))
        }
    }

    @Test
    fun changedBackupOrDestinationRequiresNewConfirmation() {
        val sql = JdbcSql(b.connection)
        val bytes = export(a)
        val target = AnnotationBackup.Target(id)
        val preview = AnnotationBackup.preview(sql, bytes.inputStream(), target)
        a.exec("UPDATE local_ink_strokes SET color=123 WHERE seq=1")
        val changed = export(a)
        assertThrows(AnnotationBackup.BackupException::class.java) {
            AnnotationBackup.import(sql, changed.inputStream(), target, preview)
        }
        assertTrue(InkStore(sql).load(source).isEmpty())
        InkStore(sql).save(source, InkEdit(listOf(pen), false))
        assertThrows(AnnotationBackup.BackupException::class.java) {
            AnnotationBackup.import(sql, bytes.inputStream(), target, preview)
        }
        assertEquals(listOf(pen), InkStore(sql).load(source))
        assertTrue(InkRecordings(sql).list(source).isEmpty())
    }

    private fun export(device: TestDevice, document: String? = id): ByteArray = ByteArrayOutputStream().also {
        AnnotationBackup.write(JdbcSql(device.connection), document, it)
    }.toByteArray()

    private fun addAnnotation(device: TestDevice) {
        val sql = JdbcSql(device.connection)
        InkStore(sql).save(source, InkEdit(listOf(pen, photo), false))
        InkRecordings(sql).save(source, 456L, audio.inputStream())
    }
}
