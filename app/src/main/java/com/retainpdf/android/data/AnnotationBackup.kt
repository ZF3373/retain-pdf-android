package com.retainpdf.android.data

import com.retainpdf.android.core.db.Sql
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** 独立的 .rpdfink 文件。按页写入，插图随定位笔画保存，录音始终逐块读写。 */
internal object AnnotationBackup {
    private const val MAGIC = "RetainPDF.Ink"
    private const val FORMAT = 1
    private const val MAX_POINTS_BYTES = 1024 * 1024
    private const val MAX_PHOTO_BYTES = 900_000
    private const val MAX_PART_BYTES = 256 * 1024

    data class Preview(
        val books: Int,
        val strokes: Int,
        val photos: Int,
        val recordings: Int,
        val audioBytes: Long,
        val duplicates: Int,
        val conflicts: Int,
        val unavailable: Int,
        internal val fingerprint: String,
    ) {
        val total get() = strokes + photos + recordings
        val additions get() = total - duplicates - conflicts
    }

    data class ImportResult(
        val insertedStrokes: Int,
        val insertedPhotos: Int,
        val insertedRecordings: Int,
        val skippedDuplicates: Int,
        val skippedConflicts: Int,
    )

    class BackupException(message: String) : IllegalArgumentException(message)

    private fun valid(condition: Boolean) {
        if (!condition) throw BackupException("批注备份不完整或内容无效")
    }

    private fun InkPage.args() = listOf(documentId, pane.value, jobId, index)

    private data class Stroke(val color: Int, val width: Double, val points: ByteArray, val photo: ByteArray?) {
        fun validate() {
            valid(points.size in 12..MAX_POINTS_BYTES && points.size % 12 == 0)
            val buffer = ByteBuffer.wrap(points)
            if (photo == null) {
                valid(width > 0 && width <= 1 && width.toFloat() > 0)
            } else {
                // PendingPhoto.place 用 0 笔宽和两个对角点定位，不能作为普通墨迹恢复。
                valid(photo.size in 1..MAX_PHOTO_BYTES && width == 0.0 && points.size == 24)
                valid(buffer.getFloat(0) < buffer.getFloat(12) && buffer.getFloat(4) < buffer.getFloat(16))
            }
            while (buffer.hasRemaining()) {
                valid(buffer.float in 0f..1f && buffer.float in 0f..1f)
                val pressure = buffer.float
                valid(pressure > 0f && pressure <= 10f)
            }
        }

        fun matches(other: Stroke) = color == other.color && width == other.width &&
            points.contentEquals(other.points) && photo.contentEquals(other.photo)
    }

    private fun Sql.stroke(key: List<Any>): Stroke? = query(
        """SELECT color,width,points,image FROM local_ink_strokes
           LEFT JOIN local_ink_photos USING(document_id,pane,job_id,page,seq)
           WHERE document_id=? AND pane=? AND job_id=? AND page=? AND seq=?""", key,
    ).rows.singleOrNull()?.let {
        Stroke((it[0] as Number).toInt(), (it[1] as Number).toDouble(), it[2] as ByteArray, it[3] as? ByteArray)
    }

    private fun Sql.partCount(id: Long) = (query("SELECT count(*) FROM local_ink_audio WHERE recording=?",
        listOf(id)).rows.single().single() as Number).toInt()

    private fun Sql.part(id: Long, part: Int) = query("SELECT data FROM local_ink_audio WHERE recording=? AND part=?",
        listOf(id, part)).rows.singleOrNull()?.single() as? ByteArray

    private fun page(id: String, pane: String, job: String, index: Int): InkPage {
        valid(id.isNotBlank() && index >= 0)
        val side = BookPane.entries.singleOrNull { it.value == pane } ?: throw BackupException("未知的批注栏位")
        valid(if (side == BookPane.SOURCE) job.isEmpty() else job.isNotBlank())
        return InkPage(id, side, job, index)
    }

    private fun DataOutputStream.blob(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.blob(limit: Int, optional: Boolean = false): ByteArray {
        val size = readInt()
        valid(size in (if (optional) 0 else 1)..limit)
        return ByteArray(size).also { readFully(it) }
    }

    /** 在复制外部文件之前先读固定文件头，避免误选大型 PDF 时占满缓存。 */
    fun checkHeader(input: DataInputStream) {
        if (input.readUnsignedShort() != MAGIC.length || MAGIC.any { input.read() != it.code } || input.readInt() != FORMAT) {
            throw BackupException("请选择支持的 RetainPDF 批注备份（.rpdfink）")
        }
    }

    // 文件头、页数、各页的归属和两组记录、末尾 32 字节 SHA-256。长度按字节，整数为大端。
    fun write(sql: Sql, documentId: String?, output: OutputStream, checkActive: () -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = DigestOutputStream(output.buffered(), digest)
        val out = DataOutputStream(stream)
        sql.transaction {
            val filter = if (documentId == null) "" else "AND document_id=?"
            val pages = sql.query(
                """SELECT p.document_id,p.pane,p.job_id,p.page FROM (
                     SELECT document_id,pane,job_id,page FROM local_ink_strokes
                     UNION SELECT document_id,pane,job_id,page FROM local_ink_recordings
                   ) p JOIN library_items i ON i.item_id=p.document_id AND i.deleted_at IS NULL
                   $filter ORDER BY 1,2,3,4""", listOfNotNull(documentId),
            ).rows
            if (pages.isEmpty()) throw BackupException("没有可备份的本地批注")
            out.writeUTF(MAGIC)
            out.writeInt(FORMAT)
            out.writeInt(pages.size)
            for (row in pages) {
                checkActive()
                val page = page(row[0] as String, row[1] as String, row[2] as String, (row[3] as Number).toInt())
                out.writeUTF(page.documentId)
                out.writeUTF(page.pane.value)
                out.writeUTF(page.jobId)
                out.writeInt(page.index)
                val filter = "WHERE document_id=? AND pane=? AND job_id=? AND page=?"
                val keys = sql.query("SELECT seq FROM local_ink_strokes $filter ORDER BY seq", page.args()).rows
                out.writeInt(keys.size)
                for (key in keys) {
                    checkActive()
                    val seq = (key[0] as Number).toInt()
                    valid(seq in 1 until Int.MAX_VALUE)
                    val item = checkNotNull(sql.stroke(page.args() + seq))
                    item.validate()
                    out.writeInt(seq)
                    out.writeInt(item.color)
                    out.writeDouble(item.width)
                    out.blob(item.points)
                    out.blob(item.photo ?: byteArrayOf())
                }
                val clips = sql.query("SELECT id,created,duration FROM local_ink_recordings $filter ORDER BY created", page.args()).rows
                out.writeInt(clips.size)
                var previous = -1L
                for (clip in clips) {
                    val id = (clip[0] as Number).toLong()
                    val created = (clip[1] as Number).toLong()
                    val duration = (clip[2] as Number).toLong()
                    val parts = sql.partCount(id)
                    valid(created > previous && duration >= 0 && parts > 0)
                    previous = created
                    out.writeLong(created)
                    out.writeLong(duration)
                    out.writeInt(parts)
                    repeat(parts) { index ->
                        checkActive()
                        val bytes = checkNotNull(sql.part(id, index))
                        valid(bytes.size in 1..MAX_PART_BYTES)
                        out.blob(bytes)
                    }
                }
            }
        }
        stream.on(false)
        out.write(digest.digest())
        out.flush()
    }

    /** 译文可能比原文多页或少页，必须按目标设备上该任务的实际 PDF 核对。 */
    class Target(
        val documentId: String? = null,
        val translatedPages: (String) -> Int? = { null },
        val checkActive: () -> Unit = {},
    )

    fun preview(sql: Sql, input: InputStream, expectedDocumentId: String? = null) =
        preview(sql, input, Target(expectedDocumentId))

    fun preview(sql: Sql, input: InputStream, target: Target): Preview =
        sql.transaction { Reader(sql, target, false).read(input) }

    fun import(sql: Sql, input: InputStream, expectedDocumentId: String? = null) =
        import(sql, input, Target(expectedDocumentId), null)

    fun import(sql: Sql, input: InputStream, target: Target, expected: Preview?): ImportResult = sql.transaction {
        val reader = Reader(sql, target, true)
        val result = reader.read(input)
        // 文件、目标页或同序号内容在预览后发生变化时，撤销本次全部写入。
        if (expected != null && expected != result) throw BackupException("备份或本机批注已变化，请重新预览")
        target.checkActive()
        ImportResult(reader.newStrokes, reader.newPhotos, reader.newRecordings, result.duplicates, result.conflicts)
    }

    private enum class Match { NEW, SAME, CONFLICT, UNAVAILABLE }

    private class Reader(val sql: Sql, val target: Target, val restore: Boolean) {
        private var strokes = 0
        private var photos = 0
        private var recordings = 0
        private var audioBytes = 0L
        private var duplicates = 0
        private var conflicts = 0
        private var unavailable = 0
        private val decisions = MessageDigest.getInstance("SHA-256")
        private val books = mutableMapOf<String, Int>()
        private val translations = mutableMapOf<Pair<String, String>, Int>()
        var newStrokes = 0
        var newPhotos = 0
        var newRecordings = 0

        private fun count(match: Match) {
            decisions.update(match.ordinal.toByte())
            when (match) {
                Match.NEW -> Unit
                Match.SAME -> duplicates++
                Match.CONFLICT -> conflicts++
                Match.UNAVAILABLE -> {
                    conflicts++
                    unavailable++
                }
            }
        }

        private fun available(page: InkPage): Boolean {
            val id = page.documentId
            if (target.documentId != null && target.documentId != id) throw BackupException("备份不属于当前书籍")
            val sourcePages = books.getOrPut(id) {
                val row = sql.query(
                    """SELECT f.page_count FROM item_files f JOIN library_items i ON i.item_id=f.item_id
                       WHERE f.file_id=? AND i.item_id=? AND i.item_type='reference' AND i.deleted_at IS NULL""",
                    listOf(id, id),
                ).rows.singleOrNull()
                (row?.single() as? Number)?.toInt() ?: -1
            }
            if (sourcePages < 0) return false
            if (page.pane == BookPane.SOURCE) return page.index < sourcePages
            val pages = translations.getOrPut(id to page.jobId) {
                val job = sql.query(
                    "SELECT 1 FROM jobs WHERE document_id=? AND job_id=? AND status='succeeded' AND workflow<>'ocr'",
                    listOf(id, page.jobId),
                ).rows
                if (job.isEmpty()) 0 else target.translatedPages(page.jobId) ?: 0
            }
            return page.index < pages
        }

        private fun readStroke(input: DataInputStream, page: InkPage, available: Boolean, previous: Int): Int {
            target.checkActive()
            val seq = input.readInt()
            valid(seq > previous && seq < Int.MAX_VALUE)
            val item = Stroke(input.readInt(), input.readDouble(), input.blob(MAX_POINTS_BYTES),
                input.blob(MAX_PHOTO_BYTES, optional = true).takeIf { it.isNotEmpty() })
            item.validate()
            if (item.photo == null) strokes++ else photos++
            val key = page.args() + seq
            val current = if (available) sql.stroke(key) else null
            val match = when {
                !available -> Match.UNAVAILABLE
                current == null -> Match.NEW
                current.matches(item) -> Match.SAME
                else -> Match.CONFLICT
            }
            count(match)
            if (restore && match == Match.NEW) {
                sql.exec("""INSERT INTO local_ink_strokes(document_id,pane,job_id,page,seq,color,width,points)
                            VALUES(?,?,?,?,?,?,?,?)""", key + listOf(item.color, item.width, item.points))
                if (item.photo != null) {
                    sql.exec("INSERT INTO local_ink_photos(document_id,pane,job_id,page,seq,image) VALUES(?,?,?,?,?,?)",
                        key + item.photo)
                    newPhotos++
                } else newStrokes++
            }
            return seq
        }

        private fun readClip(input: DataInputStream, page: InkPage, available: Boolean, previous: Long): Long {
            val created = input.readLong()
            val duration = input.readLong()
            val parts = input.readInt()
            valid(created > previous && duration >= 0 && parts > 0)
            val key = page.args() + created
            val rows = if (!available) emptyList() else sql.query(
                """SELECT id,duration FROM local_ink_recordings
                   WHERE document_id=? AND pane=? AND job_id=? AND page=? AND created=?""", key,
            ).rows
            val row = rows.singleOrNull()
            val existing = (row?.get(0) as? Number)?.toLong()
            var match = when {
                !available -> Match.UNAVAILABLE
                rows.isEmpty() -> Match.NEW
                existing != null && (row[1] as Number).toLong() == duration && sql.partCount(existing) == parts -> Match.SAME
                else -> Match.CONFLICT
            }
            val newId = if (restore && match == Match.NEW) {
                sql.exec("INSERT INTO local_ink_recordings(document_id,pane,job_id,page,created,duration) VALUES(?,?,?,?,?,?)",
                    key + duration)
                newRecordings++
                sql.query("SELECT last_insert_rowid()").rows.single().single()
            } else null
            repeat(parts) { index ->
                target.checkActive()
                val bytes = input.blob(MAX_PART_BYTES)
                audioBytes += bytes.size
                if (match == Match.SAME && !bytes.contentEquals(sql.part(checkNotNull(existing), index))) match = Match.CONFLICT
                if (newId != null) sql.exec("INSERT INTO local_ink_audio(recording,part,data) VALUES(?,?,?)",
                    listOf(newId, index, bytes))
            }
            recordings++
            count(match)
            return created
        }

        fun read(source: InputStream): Preview = try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = DigestInputStream(source.buffered(), digest)
            val input = DataInputStream(stream)
            checkHeader(input)
            val size = input.readInt()
            valid(size > 0)
            val seen = hashSetOf<InkPage>()
            repeat(size) {
                target.checkActive()
                val page = page(input.readUTF(), input.readUTF(), input.readUTF(), input.readInt())
                valid(seen.add(page))
                val available = available(page)
                val lines = input.readInt()
                valid(lines >= 0)
                var seq = 0
                repeat(lines) { seq = readStroke(input, page, available, seq) }
                val clips = input.readInt()
                valid(clips >= 0 && (lines > 0 || clips > 0))
                var created = -1L
                repeat(clips) { created = readClip(input, page, available, created) }
            }
            stream.on(false)
            val checksum = ByteArray(32).also { input.readFully(it) }
            valid(input.read() == -1 && MessageDigest.isEqual(checksum, digest.digest()))
            val fingerprint = decisions.digest(checksum).joinToString("") { "%02x".format(it) }
            Preview(books.size, strokes, photos, recordings, audioBytes, duplicates, conflicts, unavailable, fingerprint)
        } catch (_: EOFException) {
            throw BackupException("批注备份被截断，请重新选择文件")
        }
    }
}
