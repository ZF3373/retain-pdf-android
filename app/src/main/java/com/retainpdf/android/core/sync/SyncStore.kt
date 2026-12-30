package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

private fun SyncBackend.listDeviceIds() =
    list("devices").filter { EntitySpec.isDeviceId(it) }.distinct().sorted()

internal class SyncFormatException(message: String) : IllegalStateException(message)

/** 只读检查，供连接测试与正式同步共用。缺少格式文件时由正式同步负责初始化。 */
internal fun SyncBackend.readSyncFormat(): Pair<String, Long>? {
    val bytes = when (val fetched = read("format.json")) {
        is Fetched.Bytes -> fetched.bytes
        Fetched.Missing -> return null
        Fetched.Pending -> throw SyncFormatException("同步文件夹还在从网盘下载,稍后再试")
    }
    val value = try {
        JSONObject(bytes.decodeToString())
    } catch (_: org.json.JSONException) {
        throw SyncFormatException("${describe()} 里的 format.json 无法识别")
    }
    if (value.optString("format") != SyncStore.SYNC_FORMAT) {
        throw SyncFormatException("${describe()} 不是 RetainPDF 的同步文件夹")
    }
    val version = value.optLong("version", 0)
    // 早期安卓版曾写入格式 8。只有没有设备数据的目录才能在正式同步时降回 7。
    if (version > SyncStore.SYNC_FORMAT_VERSION && !(version == 8L && listDeviceIds().isEmpty())) {
        throw SyncFormatException("同步文件夹的格式($version)比这个版本新,请先更新 RetainPDF")
    }
    if (version < SyncStore.OLDEST_READABLE_VERSION) {
        throw SyncFormatException("同步文件夹是旧的测试格式($version),请换一个空文件夹")
    }
    val folderId = (value.opt("folder_id") as? String)?.takeIf { it.isNotBlank() }
        ?: throw SyncFormatException("${describe()} 的 format.json 缺少 folder_id")
    return folderId to version
}

/**
 * 同步文件夹的通用读写:格式说明、设备说明、改动记录段、文件包。
 * 布局与格式与电脑版 store.rs 一致:
 * ```
 * format.json
 * devices/<设备号>/device.json
 * devices/<设备号>/state.json
 * devices/<设备号>/changes/<段号>.jsonl
 * devices/<设备号>/packs/<段号>.pack
 * ```
 */
class SyncStore(private val backend: SyncBackend, private val workDir: File) {
    sealed class Segment {
        data class Complete(val records: List<ChangeRecord>, val packs: List<Pair<Long, List<Triple<String, Long, Long>>>>) : Segment()
        object Missing : Segment()
        object Incomplete : Segment()
    }

    fun describe(): String = backend.describe()

    fun endCycle() {
        backend.endCycle()
        workDir.delete()
    }

    /** 第一次用时写下格式说明;已有的检查格式与版本。返回(folder_id, 版本)。 */
    fun ensureVersion(): Pair<String, Long> {
        val existing = backend.readSyncFormat()
        if (existing != null && existing.second <= SYNC_FORMAT_VERSION) return existing
        val folderId = existing?.first ?: FolderBackend.randomHex16()
        upgradeFormat(folderId)
        return folderId to SYNC_FORMAT_VERSION
    }

    fun upgradeFormat(folderId: String) {
        backend.writeAtomic(
            "format.json",
            JSONObject().put("format", SYNC_FORMAT).put("version", SYNC_FORMAT_VERSION).put("folder_id", folderId)
                .toString(2).toByteArray(Charsets.UTF_8),
        )
    }

    fun deviceState(device: String): DeviceState {
        val bytes = when (val fetched = backend.read("devices/$device/state.json")) {
            is Fetched.Bytes -> fetched.bytes
            is Fetched.Missing -> return DeviceState()
            is Fetched.Pending -> throw IllegalStateException("$device 的整理状态还在从网盘下载")
        }
        val value = JSONObject(String(bytes, Charsets.UTF_8))
        val retired = mutableListOf<Pair<Long, String>>()
        value.optJSONArray("retired")?.let { arr ->
            for (index in 0 until arr.length()) {
                val entry = arr.getJSONObject(index)
                retired += entry.getLong("segment") to entry.optString("since", "")
            }
        }
        return DeviceState(value.optLong("base", 0), retired)
    }

    fun writeDeviceState(device: String, state: DeviceState) {
        val retired = JSONArray().apply {
            state.retired.forEach { (segment, since) ->
                put(JSONObject().put("segment", segment).put("since", since))
            }
        }
        backend.writeAtomic(
            "devices/$device/state.json",
            JSONObject().put("base", state.base).put("retired", retired).toString(2).toByteArray(Charsets.UTF_8),
        )
    }

    fun removeSegment(device: String, segment: Long) = backend.remove(segmentPath(device, segment))

    fun removePack(device: String, segment: Long) = backend.remove(packPath(device, segment))

    fun packExists(device: String, segment: Long): Boolean = backend.exists(packPath(device, segment))

    fun devices(): List<Pair<String, String>> = deviceIds().map { device ->
        val name = when (val fetched = backend.read("devices/$device/device.json")) {
            is Fetched.Bytes -> try {
                JSONObject(String(fetched.bytes, Charsets.UTF_8)).optString("name", "")
            } catch (e: Exception) {
                ""
            }
            else -> ""
        }
        device to name
    }

    fun deviceIds(): List<String> = backend.listDeviceIds()

    fun writeDevice(device: String, name: String) {
        backend.writeAtomic(
            "devices/$device/device.json",
            JSONObject().put("device_id", device).put("name", name).put("format", SYNC_FORMAT_VERSION)
                .toString(2).toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * 写本机的下一段:先把新文件打成包传上去,再写改动记录段。段号已被占用就往后找。
     * 返回(段号, 包索引)。
     */
    fun writeSegment(
        device: String,
        after: Long,
        records: List<ChangeRecord>,
        blobs: List<Pair<File, String>>,
    ): Pair<Long, List<Triple<String, Long, Long>>> =
        writeSegmentLines(device, after, records.map { it.toJsonLine() }, blobs, emptyList())

    fun writeSegmentLines(
        device: String,
        after: Long,
        lines: List<String>,
        blobs: List<Pair<File, String>>,
        carried: List<Pair<Long, List<Triple<String, Long, Long>>>>,
    ): Pair<Long, List<Triple<String, Long, Long>>> {
        var segment = after + 1
        while (backend.exists(segmentPath(device, segment))) segment += 1
        val index = mutableListOf<Triple<String, Long, Long>>()
        if (blobs.isNotEmpty()) {
            workDir.mkdirs()
            val local = File(workDir, "pack-${FolderBackend.randomHex16()}")
            try {
                RandomAccessFile(local, "rw").use { pack ->
                    var offset = 0L
                    val buffer = ByteArray(1 shl 20)
                    for ((source, sha256) in blobs) {
                        source.inputStream().use { input ->
                            val hasher = MessageDigest.getInstance("SHA-256")
                            var length = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                hasher.update(buffer, 0, read)
                                pack.write(buffer, 0, read)
                                length += read
                            }
                            val actual = hasher.digest().joinToString("") { "%02x".format(it) }
                            if (actual != sha256) throw IllegalStateException("${source.absolutePath} 在打包时被改动了")
                            index += Triple(sha256, offset, length)
                            offset += length
                        }
                    }
                    pack.fd.sync()
                }
                backend.upload(packPath(device, segment), local)
            } finally {
                local.delete()
            }
        }
        val bytes = StringBuilder()
        for (line in lines) bytes.append(line).append('\n')
        for ((packSegment, entries) in carried) {
            bytes.append(JSONObject().put("pack", packIndexJson(entries)).put("pack_segment", packSegment).toString()).append('\n')
        }
        if (index.isNotEmpty()) {
            bytes.append(JSONObject().put("pack", packIndexJson(index)).toString()).append('\n')
        }
        bytes.append(JSONObject().put("segment_end", lines.size).toString()).append('\n')
        backend.writeAtomic(segmentPath(device, segment), bytes.toString().toByteArray(Charsets.UTF_8))
        return segment to index
    }

    /** 读一段里的改动记录,原样的每一行(整理时抄本机自己的记录用)。不完整为 null。 */
    fun readSegmentLines(device: String, segment: Long): List<String>? {
        val bytes = when (val fetched = backend.read(segmentPath(device, segment))) {
            is Fetched.Bytes -> fetched.bytes
            else -> return null
        }
        val lines = mutableListOf<String>()
        var ended = false
        for (line in String(bytes, Charsets.UTF_8).lineSequence()) {
            if (line.isBlank()) continue
            val value = try {
                JSONObject(line)
            } catch (e: Exception) {
                return null
            }
            if (value.has("segment_end")) {
                ended = true
            } else if (!value.has("pack")) {
                lines += line
            }
        }
        return if (ended) lines else null
    }

    fun readSegment(device: String, segment: Long): Segment {
        val bytes = when (val fetched = backend.read(segmentPath(device, segment))) {
            is Fetched.Bytes -> fetched.bytes
            is Fetched.Missing -> return Segment.Missing
            is Fetched.Pending -> return Segment.Incomplete
        }
        val records = mutableListOf<ChangeRecord>()
        val packs = mutableListOf<Pair<Long, List<Triple<String, Long, Long>>>>()
        var ended: Long? = null
        for (line in String(bytes, Charsets.UTF_8).lineSequence()) {
            if (line.isBlank()) continue
            if (ended != null) return Segment.Incomplete
            val value = try {
                JSONObject(line)
            } catch (e: Exception) {
                return Segment.Incomplete
            }
            if (value.has("segment_end")) {
                ended = value.getLong("segment_end")
                continue
            }
            if (value.has("pack")) {
                val entries = parsePackIndex(value.getJSONArray("pack"))
                    ?: throw IllegalStateException("invalid pack index in $device/$segment")
                val of = if (value.has("pack_segment")) value.getLong("pack_segment") else segment
                packs += of to entries
                continue
            }
            val record = try {
                ChangeRecord.fromJson(value)
            } catch (e: Exception) {
                throw IllegalStateException("invalid change record in $device/$segment", e)
            }
            records += record
        }
        return if (ended != null && ended == records.size.toLong()) {
            Segment.Complete(records, packs)
        } else {
            Segment.Incomplete
        }
    }

    /** 从包里取出一个文件放到 target(先写临时名,核对指纹再改名)。取不到为 false。 */
    fun fetchBlob(location: BlobLocation, sha256: String, target: File): Boolean {
        val local = backend.localCopy(packPath(location.device, location.segment)) ?: return false
        target.parentFile?.mkdirs()
        val temp = FolderBackend.tempPath(target)
        try {
            RandomAccessFile(local, "r").use { pack ->
                if (pack.length() < location.offset + location.length) return false
                pack.seek(location.offset)
                temp.outputStream().use { output ->
                    val hasher = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(1 shl 20)
                    var remaining = location.length
                    while (remaining > 0) {
                        val read = pack.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read <= 0) break
                        hasher.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        remaining -= read
                    }
                    output.flush()
                    val actual = hasher.digest().joinToString("") { "%02x".format(it) }
                    if (actual != sha256) return false
                }
            }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) return false
            }
            return true
        } catch (e: Exception) {
            return false
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** 连通性测试:能读、能写、能删。返回往返耗时(毫秒)。 */
    fun probe(): Long {
        val started = System.nanoTime()
        val name = ".probe-${FolderBackend.randomHex16()}"
        backend.writeProbe(name, "ok".toByteArray(Charsets.UTF_8))
        val read = backend.read(name)
        if (read !is Fetched.Bytes || !read.bytes.contentEquals("ok".toByteArray(Charsets.UTF_8))) {
            throw IllegalStateException("写进去的测试文件读不回来")
        }
        backend.remove(name)
        return (System.nanoTime() - started) / 1_000_000
    }

    companion object {
        const val SYNC_FORMAT = "retain-pdf-sync"
        /** 对齐电脑版最新已发布版 v2026.12.26(格式 7);格式 8 尚未发布,不抢跑。 */
        const val SYNC_FORMAT_VERSION = 7L
        const val OLDEST_READABLE_VERSION = 2L

        fun segmentPath(device: String, segment: Long): String =
            "devices/$device/changes/%08d.jsonl".format(Locale.ROOT, segment)

        fun packPath(device: String, segment: Long): String =
            "devices/$device/packs/%08d.pack".format(Locale.ROOT, segment)

        fun packIndexJson(entries: List<Triple<String, Long, Long>>): JSONArray =
            JSONArray().apply {
                entries.forEach { (sha, offset, length) -> put(JSONArray().put(sha).put(offset).put(length)) }
            }

        fun parsePackIndex(arr: JSONArray): List<Triple<String, Long, Long>>? {
            val out = mutableListOf<Triple<String, Long, Long>>()
            for (index in 0 until arr.length()) {
                val entry = arr.optJSONArray(index) ?: return null
                if (entry.length() != 3) return null
                val sha = entry.optString(0, "")
                if (!EntitySpec.isSha256(sha)) return null
                out += Triple(sha, entry.getLong(1), entry.getLong(2))
            }
            return out
        }
    }
}
