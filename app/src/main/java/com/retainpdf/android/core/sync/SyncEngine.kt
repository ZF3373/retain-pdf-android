package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import com.retainpdf.android.data.db.Schema
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 一轮同步的结果,字段与电脑版 SyncReport 对应。 */
data class SyncReport(
    val deviceId: String = "",
    var exported: Int = 0,
    var blobsUploaded: Int = 0,
    var applied: Int = 0,
    var deleted: Int = 0,
    var stale: Int = 0,
    var rejected: Int = 0,
    var parked: Int = 0,
    var pending: Int = 0,
    var filesWritten: Int = 0,
    var filesRemoved: Int = 0,
    var folderChanged: Boolean = false,
    var deviceRenewed: Boolean = false,
    var maintained: Boolean = false,
    var segmentsCompacted: Int = 0,
    var packsRetired: Int = 0,
    var packsDeleted: Int = 0,
    var bytesFreed: Long = 0,
    var bytesRepacked: Long = 0,
    var maintenanceError: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("device_id", deviceId)
        .put("exported", exported)
        .put("blobs_uploaded", blobsUploaded)
        .put("applied", applied)
        .put("deleted", deleted)
        .put("stale", stale)
        .put("rejected", rejected)
        .put("parked", parked)
        .put("pending", pending)
        .put("files_written", filesWritten)
        .put("files_removed", filesRemoved)
        .put("folder_changed", folderChanged)
        .put("device_renewed", deviceRenewed)
        .put("maintained", maintained)
        .put("segments_compacted", segmentsCompacted)
        .put("packs_retired", packsRetired)
        .put("packs_deleted", packsDeleted)
        .put("bytes_freed", bytesFreed)
        .put("bytes_repacked", bytesRepacked)
        .put("maintenance_error", maintenanceError ?: JSONObject.NULL)
}

data class SyncPeer(val deviceId: String, val name: String, val segmentsRead: Long)

/** 整理的节奏,与电脑版默认一致。 */
data class MaintenancePolicy(
    val everyMs: Long = 24L * 3600 * 1000,
    val compactAfterSegments: Long = 64,
    val retireGraceMs: Long = 7L * 24 * 3600 * 1000,
    val repackBelow: Double = 0.5,
    val refreshStatesMs: Long = 10L * 60 * 1000,
    val keepDeletedMs: Long = 90L * 24 * 3600 * 1000,
)

/**
 * 一轮同步,与电脑版 engine.rs 一致(格式 7):
 * 加入(第一次开、换文件夹、有了新种类)先收别的设备的内容再发;逐字段比时钟合并;
 * 删除也是一条带时钟的记录;笔记、对话等删掉的内容也留着原文照样合并。
 */
class SyncEngine(
    private val db: SyncDb,
    dataRoot: File,
    backend: SyncBackend,
    private val deviceName: String,
    private val policy: MaintenancePolicy = MaintenancePolicy(),
) {
    private val dataRoot: File = dataRoot.absoluteFile
    private val store = SyncStore(backend, File(dataRoot, "sync-work"))

    private sealed class Considered {
        data class Applied(val deleted: Boolean, val written: Int, val removed: Int) : Considered()
        object Stale : Considered()
        object Rejected : Considered()
        data class Parked(val reason: String, val parent: SyncParent?) : Considered()
    }

    /** 一个实体合并后要落到本机的样子。 */
    private data class Target(
        val content: Version?,
        val deleted: Boolean,
        val clock: String,
        val unsent: Boolean,
    )

    /** 本机这一份。 */
    private data class Local(
        val content: Version? = null,
        val tombstone: String? = null,
        val unsent: Boolean = false,
        val adopted: Boolean = false,
        val files: List<Pair<String, String>> = emptyList(),
    )

    /** 加入一个可能已经有内容的同步文件夹:先收再发。 */
    private data class Joining(val kinds: Set<String>, val restored: Boolean) {
        fun keepsOwn(): Boolean = !restored
    }

    private class Batch {
        val items = mutableListOf<Pair<SyncDirty, ChangeRecord>>()
        val blobs = mutableListOf<Pair<File, String>>()
        val shas = mutableSetOf<String>()
        var bytes = 0L
    }

    fun probe(): Long = store.probe()

    fun deviceId(): String {
        db.stateGet(STATE_DEVICE)?.let { return it }
        val id = FolderBackend.randomHex16()
        db.stateSet(STATE_DEVICE, id)
        return id
    }

    fun peers(): List<SyncPeer> {
        val me = db.stateGet(STATE_DEVICE) ?: ""
        return store.devices().filter { it.first != me }.map { (id, name) ->
            SyncPeer(id, name, db.cursor(id))
        }
    }

    /** 跑一轮同步。第一次跑时把本机现有的书库全部放进去。 */
    fun runCycle(onSynced: (() -> Unit)? = null): SyncReport = try {
        runCycleInternal().also { onSynced?.invoke() }
    } finally {
        // Keep backend caches and sync-work bounded even when setup or import fails
        // before the normal end-of-cycle path is reached.
        store.endCycle()
    }

    private fun runCycleInternal(): SyncReport {
        val (folderId, initialVersion) = store.ensureVersion()
        var formatVersion = initialVersion
        // 新格式的行旧版本读不了:发任何东西之前先把文件夹升上去。
        if (formatVersion < SyncStore.SYNC_FORMAT_VERSION) {
            store.upgradeFormat(folderId)
            formatVersion = SyncStore.SYNC_FORMAT_VERSION
        }
        var folderChanged = false
        when (val known = db.stateGet(STATE_FOLDER_ID)) {
            null -> db.stateSet(STATE_FOLDER_ID, folderId)
            folderId -> {}
            else -> {
                db.forgetFolder()
                db.stateSet(STATE_FOLDER_ID, folderId)
                folderChanged = true
            }
        }
        var deviceRenewed = false
        val fingerprint = fingerprint()
        val knownFingerprint = db.stateGet(STATE_FINGERPRINT)
        if (knownFingerprint != null && knownFingerprint != fingerprint) {
            val old = db.stateGet(STATE_DEVICE)
            val written = db.stateGet(STATE_SEGMENT)?.toLongOrNull() ?: 0
            if (old != null) db.setCursor(old, written)
            val fresh = FolderBackend.randomHex16()
            db.stateSet(STATE_DEVICE, fresh)
            db.stateSet(STATE_SEGMENT, "0")
            db.clearOwnRecords()
            deviceRenewed = true
        }
        db.stateSet(STATE_FINGERPRINT, fingerprint)
        val device = deviceId()
        val written = "$device|$deviceName"
        if (db.stateGet(STATE_DEVICE_WRITTEN) != written) {
            store.writeDevice(device, deviceName)
            db.stateSet(STATE_DEVICE_WRITTEN, written)
        }
        val joining = joining()
        val report = SyncReport(deviceId = device, folderChanged = folderChanged, deviceRenewed = deviceRenewed)
        val hlc = Hlc.fromEncoded(db.stateGet(STATE_CLOCK))
        var own = DeviceState()
        var failure: Exception? = null
        try {
            val states = deviceStates()
            reapplyAfterUpgrade()
            db.resolveMissingRefs()
            if (joining != null) {
                import(device, states, hlc, report, joining)
                finishJoining(device, joining, hlc)
            }
            export(device, hlc, report)
            if (joining != null) {
                retryPending(hlc, report, null)
            } else {
                import(device, states, hlc, report, null)
            }
            db.resolveMissingRefs()
            own = states[device] ?: DeviceState()
        } catch (e: Exception) {
            failure = e
        }
        db.stateSet(STATE_CLOCK, hlc.encode())
        if (failure == null) {
            try {
                maintain(device, own, folderId, formatVersion, report)
            } catch (e: Exception) {
                report.maintenanceError = e.message ?: e.toString()
            }
        }
        failure?.let { throw it }
        report.pending = db.pendingSummary(0).first
        return report
    }

    private fun fingerprint(): String = "${dataRoot.absolutePath}|android"

    private fun deviceStates(): Map<String, DeviceState> {
        val now = System.currentTimeMillis()
        val lastRead = db.stateGet(STATE_STATES_READ_AT)?.let { Hlc.isoMs(it) }
        val due = lastRead == null || now - lastRead >= policy.refreshStatesMs
        val out = linkedMapOf<String, DeviceState>()
        for (device in store.deviceIds()) {
            val state = if (due) {
                val state = store.deviceState(device)
                rememberState(device, state)
                state
            } else {
                DeviceState(
                    base = db.stateGet("$STATE_BASE_PREFIX$device")?.toLongOrNull() ?: 0,
                    retired = db.retiredPacks(device),
                )
            }
            out[device] = state
        }
        if (due) db.stateSet(STATE_STATES_READ_AT, isoNow())
        return out
    }

    private fun rememberState(device: String, state: DeviceState) {
        db.setRetiredPacks(device, state.retired)
        db.stateSet("$STATE_BASE_PREFIX$device", state.base.toString())
    }

    private fun seeded(): MutableMap<String, Int> = when (val raw = db.stateGet(STATE_SEEDED)) {
        null -> linkedMapOf()
        "1" -> linkedMapOf(
            "upload" to 1, "document" to 1, "collection" to 1,
            "collection_member" to 1, "favorite" to 1, "job" to 1,
        )
        else -> try {
            val obj = JSONObject(raw)
            val map = linkedMapOf<String, Int>()
            for (key in obj.keys()) map[key] = obj.getInt(key)
            map
        } catch (e: Exception) {
            linkedMapOf()
        }
    }

    /** 要不要按「加入」来:有从没登记过的种类,或者刚恢复过备份。登记版本旧了的照旧重新登记。 */
    private fun joining(): Joining? {
        if (db.stateGet(STATE_REJOIN_AFTER_RESTORE) != null) {
            return Joining(EntitySpec.KINDS.toSet(), restored = true)
        }
        val seeded = seeded()
        val outdated = EntitySpec.SEED_VERSIONS.filter { (kind, version) ->
            seeded[kind]?.let { it < version } == true
        }.keys.toList()
        if (outdated.isNotEmpty()) {
            db.seed(outdated)
            for ((kind, version) in EntitySpec.SEED_VERSIONS) if (kind in outdated) seeded[kind] = version
            db.stateSet(STATE_SEEDED, JSONObject(seeded as Map<*, *>).toString())
        }
        val kinds = EntitySpec.SEED_VERSIONS.keys.filter { it !in seeded }.toSet()
        return if (kinds.isNotEmpty()) Joining(kinds, restored = false) else null
    }

    /** 别的设备的内容收完了:本机有、同步文件夹里没有的,配好时钟记上账、标成待发送。 */
    private fun finishJoining(device: String, joining: Joining, hlc: Hlc) {
        for (kind in joining.kinds) {
            for (key in db.unrecorded(kind)) {
                if (!EntitySpec.isValidKey(key)) continue
                val rows = localRows(kind, key) ?: continue
                if (inProgress(kind, rows)) continue
                val found = firstFound(device, kind, key, rows, joining.restored)
                hlc.observe(found.clock)
                recordState(kind, key, found, deleted = false, clock = found.clock, unsent = true)
            }
        }
        val seeded = seeded()
        for ((kind, version) in EntitySpec.SEED_VERSIONS) if (kind in joining.kinds) seeded[kind] = version
        val clock = if (joining.keepsOwn()) hlc.tick(Hlc.nowMs(), device) else null
        db.finishJoining(JSONObject(seeded as Map<*, *>).toString(), clock)
    }

    private fun firstFound(device: String, kind: String, key: String, rows: SyncRows, restored: Boolean): Version {
        val (files, complete) = manifest(kind, key, rows, emptyList())
        val nowMs = Hlc.nowMs()
        val fallbackMs = db.dirtySince(kind, key)?.let { Hlc.isoMs(it) } ?: nowMs
        val origin = if (restored) {
            SyncMerge.Origin.Restored(device)
        } else {
            SyncMerge.Origin.Found(device, fallbackMs, nowMs)
        }
        return SyncMerge.firstVersion(kind, rows, files, complete, origin)
    }

    /** 记下一个实体的内容和时钟,不动业务表。 */
    private fun recordState(kind: String, key: String, content: Version?, deleted: Boolean, clock: String, unsent: Boolean) {
        db.recordEntity(updateOf(kind, key, content, deleted, clock, unsent))
    }

    /** 升级以后表里多了列:以前收到过、那时没有地方放的,现在写进去(在发之前做)。 */
    private fun reapplyAfterUpgrade() {
        val version = Schema.SCHEMA_VERSION.toString()
        val last = db.stateGet(STATE_SCHEMA)
        if (last == version) return
        if (last != null) {
            for (kind in EntitySpec.KINDS.filter { EntitySpec.keepsDeletedContent(it) }) {
                for (key in db.settledKeys(kind)) {
                    val state = db.entityState(kind, key) ?: continue
                    val rows = localRows(kind, key) ?: continue
                    val known = recordedContent(kind, state) ?: continue
                    val local = SyncMerge.fields(kind, rows, emptyList())
                    val same = SyncMerge.fields(kind, known.rows, emptyList()).all { (field, value) ->
                        !local.containsKey(field) || Json.equal(local[field], value)
                    }
                    if (same) continue
                    val update = updateOf(kind, key, known, deleted = false, clock = state.clock, unsent = false)
                    db.applyEntity(update, localized(known.rows))
                }
            }
        }
        db.stateSet(STATE_SCHEMA, version)
    }

    private fun updateOf(kind: String, key: String, content: Version?, deleted: Boolean, clock: String, unsent: Boolean, announce: Boolean = false): SyncEntityUpdate {
        val digest = if (content == null || deleted || unsent) "" else digestOf(content.rows, content.files)
        val baseJson = content?.rows?.let { Json.canonical(ChangeRecord.rowsToJson(it)) } ?: ""
        val clocksJson = content?.clocks?.let { JSONObject(it as Map<*, *>).toString() } ?: "{}"
        val files = if (content == null || deleted) emptyList() else content.files.map { it.path to it.sha256 }
        return SyncEntityUpdate(kind, key, clock, deleted, digest, baseJson, clocksJson, files, announce)
    }

    // ---------------------------------------------------------------- 可移植路径

    private fun portable(rows: SyncRows): SyncRows {
        val rootTexts = listOf(dataRoot.absolutePath, dataRoot.path)
        val out = linkedMapOf<String, List<JSONObject>>()
        for ((table, tableRows) in rows) {
            out[table] = tableRows.map { row ->
                val copy = JSONObject(row.toString())
                for (key in copy.keys().asSequence().toList()) {
                    mapStrings(copy, key) { text ->
                        for (rootText in rootTexts) {
                            if (text == rootText) return@mapStrings SyncFiles.DATA_ROOT_TOKEN
                            if (text.contains("$rootText/")) {
                                return@mapStrings text.replace("$rootText/", "${SyncFiles.DATA_ROOT_TOKEN}/")
                            }
                            val backslash = rootText.replace('/', '\\')
                            if (text == backslash) return@mapStrings SyncFiles.DATA_ROOT_TOKEN
                            if (text.contains("$backslash\\")) {
                                return@mapStrings text.replace("$backslash\\", "${SyncFiles.DATA_ROOT_TOKEN}/")
                            }
                        }
                        null
                    }
                }
                if (table == "jobs") copy.put("pid", JSONObject.NULL)
                copy
            }
        }
        return out
    }

    private fun mapStrings(obj: JSONObject, key: String, f: (String) -> String?) {
        when (val value = obj.get(key)) {
            is String -> f(value)?.let { obj.put(key, it) }
            is JSONObject -> for (inner in value.keys().asSequence().toList()) mapStrings(value, inner, f)
            is JSONArray -> for (index in 0 until value.length()) {
                when (val item = value.get(index)) {
                    is String -> f(item)?.let { value.put(index, it) }
                    is JSONObject -> for (inner in item.keys().asSequence().toList()) mapStrings(item, inner, f)
                    is JSONArray -> replaceArrayStrings(item, f)
                }
            }
        }
    }

    private fun replaceArrayStrings(arr: JSONArray, f: (String) -> String?) {
        for (index in 0 until arr.length()) {
            when (val item = arr.get(index)) {
                is String -> f(item)?.let { arr.put(index, it) }
                is JSONObject -> for (inner in item.keys().asSequence().toList()) mapStrings(item, inner, f)
                is JSONArray -> replaceArrayStrings(item, f)
            }
        }
    }

    private fun localized(rows: SyncRows): SyncRows {
        val rootText = dataRoot.absolutePath
        val out = linkedMapOf<String, List<JSONObject>>()
        for ((table, tableRows) in rows) {
            out[table] = tableRows.map { row ->
                val copy = JSONObject(row.toString())
                for (key in copy.keys().asSequence().toList()) {
                    mapStrings(copy, key) { text ->
                        if (text.contains(SyncFiles.DATA_ROOT_TOKEN)) {
                            text.replace(SyncFiles.DATA_ROOT_TOKEN, rootText)
                        } else {
                            null
                        }
                    }
                }
                copy
            }
        }
        return out
    }

    private fun localRows(kind: String, key: String): SyncRows? = db.readEntity(kind, key)?.let { portable(it) }

    /** 本机表里现在的内容,加上记账里有、这个版本的表里没有的列:接着合并、再发出去时都不能丢。 */
    private fun localContent(kind: String, key: String, state: SyncEntityState): SyncRows? {
        val rows = localRows(kind, key) ?: return null
        if (!EntitySpec.keepsDeletedContent(kind)) return rows
        val known = try {
            ChangeRecord.rowsFromJson(JSONObject(state.baseJson))
        } catch (e: Exception) {
            return rows
        }
        val out = rows.mapValues { (_, list) -> list.map { JSONObject(it.toString()) } }
        for ((table, list) in out) {
            val row = list.firstOrNull() ?: continue
            val knownRow = known[table]?.firstOrNull() ?: continue
            for (column in knownRow.keys()) {
                if (!row.has(column)) row.put(column, knownRow.get(column))
            }
        }
        return out
    }

    /**
     * 这个实体现在有哪些文件;库里指着的都在磁盘上时第二项为 true。
     * 清单里有、磁盘上没有的:库里还指着的是丢了,留在清单里(能取回就取回);程序删掉的照旧去掉。
     */
    private fun manifest(kind: String, key: String, rows: SyncRows, known: List<Pair<String, String>>): Pair<List<SyncFileEntry>, Boolean> {
        val files = mutableListOf<SyncFileEntry>()
        for (path in SyncFiles.entityFiles(dataRoot, kind, key, rows)) {
            SyncFiles.fileHash(db, dataRoot, path)?.let { files += it }
        }
        val missing = SyncFiles.missingReferences(dataRoot, kind, key, rows)
        if (missing.isEmpty()) return files to true
        for ((path, sha) in known) {
            if (files.any { it.path == path } || !missing.covers(path) || SyncFiles.localOnlyFile(kind, key, path)) continue
            val checked = SyncFiles.checkedRelative(path) ?: continue
            val file = File(dataRoot, checked)
            if (!file.exists()) fetch(sha, file)
            val entry = SyncFiles.fileHash(db, dataRoot, file)?.takeIf { it.sha256 == sha }
            files += entry ?: SyncFileEntry(path, sha, db.blobLocations(sha).firstOrNull()?.length ?: 0)
        }
        files.sortBy { it.path }
        return files to missing.onlyRebuildable()
    }

    // ---------------------------------------------------------------- 导出

    private fun export(device: String, hlc: Hlc, report: SyncReport) {
        while (true) {
            val dirty = db.dirty(SEGMENT_RECORDS * 4)
            if (dirty.isEmpty()) return
            val batch = Batch()
            var progressed = false
            for (item in dirty) {
                val record = exportRecord(device, hlc, item)
                if (record == null) {
                    db.clearDirty(item)
                    progressed = true
                    continue
                }
                val fresh = mutableListOf<Pair<File, String>>()
                var freshBytes = 0L
                for (file in record.files) {
                    if (file.sha256 in batch.shas || fresh.any { it.second == file.sha256 } || db.blobAvailable(file.sha256)) {
                        continue
                    }
                    val checked = SyncFiles.checkedRelative(file.path)
                        ?: throw IllegalStateException("refusing sync path ${file.path}")
                    val path = File(dataRoot, checked)
                    if (!path.isFile) continue
                    fresh += path to file.sha256
                    freshBytes += file.size
                }
                if (batch.items.isNotEmpty() && batch.bytes + freshBytes > PACK_BYTES) {
                    flush(device, batch, report)
                    progressed = true
                }
                for ((path, sha) in fresh) {
                    batch.shas += sha
                    batch.blobs += path to sha
                }
                batch.bytes += freshBytes
                batch.items += item to record
                if (batch.items.size >= SEGMENT_RECORDS || batch.bytes >= PACK_BYTES) {
                    flush(device, batch, report)
                    progressed = true
                }
            }
            if (batch.items.isNotEmpty()) {
                flush(device, batch, report)
                progressed = true
            }
            if (!progressed) return
        }
    }

    private fun exportRecord(device: String, hlc: Hlc, item: SyncDirty): ChangeRecord? {
        if (EntitySpec.spec(item.kind) == null || !EntitySpec.isValidKey(item.key)) return null
        val state = db.entityState(item.kind, item.key)
        val live = state?.takeIf { !it.deleted }
        val rows = if (live != null) localContent(item.kind, item.key, live) else localRows(item.kind, item.key)
        if (rows == null) {
            // 消息只跟着对话删;别的设备在那之后又接着聊的话,整个对话连同以前的消息一起回来。
            if (item.kind == "ask_message" || state == null || state.deleted) return null
            val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
            return ChangeRecord(item.kind, item.key, clock, device, true, null, emptyList(), emptyMap())
        }
        if (inProgress(item.kind, rows)) return null
        val (files, complete) = manifest(item.kind, item.key, rows, live?.files ?: emptyList())
        // 对话用过一次就算新的,哪怕这一行一个字没变:它得比别处在这之前的删除新。
        val used = item.kind == "ask_conversation"
        if (!used && live != null && live.digest == digestOf(rows, files)) return null
        val version: Version = if (live != null) {
            val base: SyncRows = try {
                ChangeRecord.rowsFromJson(JSONObject(live.baseJson))
            } catch (e: Exception) {
                emptyMap()
            }
            val known = parseClocks(live.clocksJson).toMutableMap()
            val untouched = SyncMerge.untouchedNewColumns(item.kind, rows, base, device)
            val before = SyncMerge.fields(item.kind, base, emptyList())
            val sameManifest = SyncMerge.sameFiles(files, entriesOf(live.files))
            val changed = SyncMerge.fields(item.kind, rows, files).filter { (field, value) ->
                if (field in untouched) return@filter false
                val same = if (field == SyncMerge.FILES_FIELD) sameManifest else before.containsKey(field) && Json.equal(before[field], value)
                !same || SyncMerge.clockOf(known, field) == null
            }.keys.toSet()
            known.putAll(untouched)
            when {
                changed.isEmpty() && live.digest.isNotEmpty() && !used -> return null
                changed.isEmpty() && live.digest.isEmpty() ->
                    SyncMerge.newVersion(item.kind, rows, files, known, live.clock)
                else -> {
                    val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
                    val clocks = known.toMutableMap()
                    for (field in changed) clocks[field] = clock
                    SyncMerge.noteEdited(SyncMerge.newVersion(item.kind, rows, files, clocks, clock), changed)
                }
            }
        } else if (state != null) {
            // 删了又建回来:整条都是新的。
            val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
            val fresh = SyncMerge.newVersion(item.kind, rows, files, emptyMap(), clock)
            SyncMerge.noteEdited(fresh, fresh.clocks.keys.filter { !it.contains('@') && !it.contains('^') }.toSet())
        } else {
            val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
            SyncMerge.firstVersion(item.kind, rows, files, complete, SyncMerge.Origin.New(clock))
        }
        return ChangeRecord(item.kind, item.key, version.clock, device, false, version.rows, version.files, version.clocks)
    }

    private fun flush(device: String, batch: Batch, report: SyncReport) {
        if (batch.items.isEmpty()) return
        val records = batch.items.map { it.second }
        val last = db.stateGet(STATE_SEGMENT)?.toLongOrNull() ?: 0
        val (segment, index) = store.writeSegment(device, last, records, batch.blobs)
        db.stateSet(STATE_SEGMENT, segment.toString())
        db.recordBlobs(device, segment, index)
        db.noteOwnRecords(records.map { it.kind to it.key }, segment)
        report.blobsUploaded += index.size
        val items = batch.items.toList()
        batch.items.clear()
        batch.blobs.clear()
        batch.shas.clear()
        batch.bytes = 0
        for ((item, record) in items) {
            val content = if (record.rows != null) contentOf(record) else lastContent(record.kind, record.key)
            recordState(record.kind, record.key, content, record.deleted, record.clock, unsent = false)
            db.clearDirty(item)
            report.exported += 1
        }
    }

    /** 删了还要接着合并的种类,记账里最后的内容。 */
    private fun lastContent(kind: String, key: String): Version? {
        if (!EntitySpec.keepsDeletedContent(kind)) return null
        return db.entityState(kind, key)?.let { recordedContent(kind, it) }
    }

    private fun recordedContent(kind: String, state: SyncEntityState): Version? {
        val rows = try {
            ChangeRecord.rowsFromJson(JSONObject(state.baseJson))
        } catch (e: Exception) {
            return null
        }
        return SyncMerge.newVersion(kind, rows, entriesOf(state.files), parseClocks(state.clocksJson), "")
    }

    // ---------------------------------------------------------------- 导入

    private fun retryPending(hlc: Hlc, report: SyncReport, joining: Joining?) {
        while (true) {
            buryOrphans()
            val before = report.applied + report.stale + report.rejected
            for (pending in db.pendingRecords()) {
                val record = try {
                    ChangeRecord.fromJson(JSONObject(pending.recordJson))
                } catch (e: Exception) {
                    db.unpark(pending.kind, pending.key, pending.clock)
                    continue
                }
                considerAndCount(record, hlc, report, fresh = false, joining = joining)
            }
            if (report.applied + report.stale + report.rejected == before) return
        }
    }

    private fun import(device: String, states: Map<String, DeviceState>, hlc: Hlc, report: SyncReport, joining: Joining?) {
        retryPending(hlc, report, joining)
        for ((other, state) in states) {
            if (other == device) continue
            var segment = db.cursor(other)
            if (state.base > segment + 1) {
                segment = state.base - 1
                db.setCursor(other, segment)
            }
            while (true) {
                when (val read = store.readSegment(other, segment + 1)) {
                    is SyncStore.Segment.Complete -> {
                        for ((packSegment, index) in read.packs) {
                            db.recordBlobs(other, packSegment, index)
                        }
                        for (record in read.records) {
                            if (record.device != other) {
                                throw IllegalStateException("change record from ${record.device} found in $other's folder")
                            }
                            considerAndCount(record, hlc, report, fresh = true, joining = joining)
                        }
                        segment += 1
                        db.setCursor(other, segment)
                    }
                    else -> break
                }
            }
        }
        retryPending(hlc, report, joining)
    }

    /** 上级删了、跟着没了的内容挪进等待区。 */
    private fun buryOrphans() {
        for (orphan in db.orphans()) {
            val rows = try {
                ChangeRecord.rowsFromJson(JSONObject(orphan.baseJson))
            } catch (e: Exception) {
                emptyMap()
            }
            val parent = parentOf(orphan.kind, rows)
            val record = ChangeRecord(
                kind = orphan.kind,
                key = orphan.key,
                clock = orphan.clock,
                device = orphan.clock.split('-', limit = 3).getOrElse(2) { "" },
                deleted = false,
                rows = rows,
                files = emptyList(),
                clocks = parseClocks(orphan.clocksJson),
            )
            db.bury(orphan, record.toJsonLine(), waitingFor(parent), parent)
        }
    }

    private fun considerAndCount(record: ChangeRecord, hlc: Hlc, report: SyncReport, fresh: Boolean, joining: Joining?) {
        // 旧版本设备发来的先按现在的表结构改写,逐字段合并才比得上本机的字段。
        var current = record.rows?.let { rows ->
            SyncMerge.upgradeLegacyRecord(record.kind, rows, record.clocks)
        }?.let { (rows, clocks) -> record.copy(rows = rows, clocks = clocks) } ?: record
        var considered = screen(current)
        if (considered == null) {
            hlc.observe(current.clock)
            // 同一实体已经有一条等着的:先并成一条,哪台设备的改动都不丢。
            if (fresh) {
                val waiting = db.pendingRecord(current.kind, current.key)?.let { json ->
                    try {
                        ChangeRecord.fromJson(JSONObject(json))
                    } catch (e: Exception) {
                        null
                    }
                }?.takeIf { screen(it) == null }
                if (waiting != null) {
                    val (joined, conflict) = joinRecords(waiting, current)
                    current = joined
                    keepConflictCopy(current.key, conflict)
                }
            }
            considered = consider(current, joining)
        }
        when (considered) {
            is Considered.Applied -> {
                report.applied += 1
                if (considered.deleted) report.deleted += 1
                report.filesWritten += considered.written
                report.filesRemoved += considered.removed
                db.unpark(current.kind, current.key, current.clock)
            }
            is Considered.Rejected -> {
                report.rejected += 1
                db.unpark(current.kind, current.key, current.clock)
            }
            is Considered.Stale -> {
                report.stale += 1
                db.unpark(current.kind, current.key, current.clock)
            }
            is Considered.Parked -> {
                if (fresh) report.parked += 1
                db.park(current.kind, current.key, current.clock, current.toJsonLine(), considered.reason, considered.parent)
            }
        }
    }

    /** 不看本机内容就能定的:过时的种类、不认识的种类、格式不对的。null:往下看。 */
    private fun screen(record: ChangeRecord): Considered? {
        if (record.kind in EntitySpec.RETIRED_KINDS || isLeakedMark(record)) {
            return Considered.Stale
        }
        if (EntitySpec.spec(record.kind) == null && EntitySpec.isKindName(record.kind) && EntitySpec.isValidKey(record.key)) {
            return Considered.Parked("${record.kind} needs a newer version of the app", null)
        }
        if (EntitySpec.spec(record.kind) == null ||
            !EntitySpec.isValidKey(record.key) ||
            Hlc.parse(record.clock) == null ||
            record.clocks.values.any { Hlc.parse(it) == null || it > record.clock } ||
            record.files.any { SyncFiles.checkedRelative(it.path) == null || !EntitySpec.isSha256(it.sha256) } ||
            (!record.deleted && record.rows == null)
        ) {
            return Considered.Rejected
        }
        record.rows?.let { rows ->
            if (SyncFiles.pathOutsideDataRoot(rows) != null) return Considered.Rejected
        }
        return null
    }

    /** 本机这一份:记过账的照账,从没记过账、正在加入的配上时钟。 */
    private fun local(record: ChangeRecord, joining: Joining?): Local {
        val kind = record.kind
        val state = db.entityState(kind, record.key)
            ?: run {
                val active = joining?.takeIf { kind in it.kinds } ?: return Local()
                val rows = localRows(kind, record.key) ?: return Local()
                val found = firstFound(deviceId(), kind, record.key, rows, active.restored)
                return Local(
                    files = found.files.map { it.path to it.sha256 },
                    content = found,
                    unsent = true,
                    adopted = true,
                )
            }
        if (state.deleted) {
            val content = if (EntitySpec.keepsDeletedContent(kind)) recordedContent(kind, state) else null
            return Local(content = content, tombstone = state.clock, files = state.files)
        }
        val rows = localContent(kind, record.key, state)
        val content = rows?.let {
            val recorded = try {
                ChangeRecord.rowsFromJson(JSONObject(state.baseJson))
            } catch (e: Exception) {
                emptyMap()
            }
            val clocks = parseClocks(state.clocksJson).toMutableMap()
            clocks.putAll(SyncMerge.untouchedNewColumns(kind, it, recorded, deviceId()))
            SyncMerge.newVersion(kind, it, entriesOf(state.files), clocks, state.clock)
        }
        return Local(content = content, unsent = state.digest.isEmpty(), files = state.files)
    }

    private fun consider(record: ChangeRecord, joining: Joining?): Considered {
        val kind = record.kind
        db.readEntity(kind, record.key)?.let { rows ->
            if (inProgress(kind, rows)) {
                return Considered.Parked("$kind is still running on this device", null)
            }
        }
        if (record.deleted && kind == "ask_conversation" && db.isAnswering(record.key)) {
            return Considered.Parked("an answer is still being written on this device", null)
        }
        val local = local(record, joining)
        if (db.dirtySince(kind, record.key) != null) {
            if (!local.adopted) {
                return Considered.Parked("local changes not sent yet", null)
            }
            db.dropDirty(kind, record.key)
        }
        var own = local.content
        val incoming = contentOf(record)
        if (own != null && local.unsent && incoming != null) {
            own = SyncMerge.agreeWhereEqual(kind, own, incoming)
        }
        var changed = local.content == null
        var ahead = false
        var conflict: Version? = null
        val content = when {
            own != null && incoming != null -> {
                val joined = SyncMerge.join(kind, own, incoming)
                changed = joined.changed
                ahead = joined.ahead
                conflict = joined.conflict
                joined.version
            }
            own != null -> {
                changed = false
                own
            }
            else -> incoming
        }
        // 正在加入、本机原来就有的:别处的删除不算。
        val keepsOwn = local.unsent && joining?.keepsOwn() == true
        val tombstone = listOfNotNull(
            record.clock.takeIf { record.deleted && !keepsOwn },
            local.tombstone,
        ).maxOrNull()
        val alive = content != null && (tombstone == null || content.clock > tombstone)
        keepConflictCopy(record.key, conflict?.takeIf { alive })
        val target = if (tombstone != null && !alive) {
            val kept = content?.takeIf { EntitySpec.keepsDeletedContent(kind) }
            if (local.tombstone != null) {
                if (changed || local.tombstone != tombstone) {
                    recordState(kind, record.key, kept, deleted = true, clock = tombstone, unsent = false)
                }
                return Considered.Stale
            }
            Target(kept, deleted = true, clock = tombstone, unsent = false)
        } else {
            if (content == null) return Considered.Stale
            if (!changed && local.tombstone == null) {
                if (local.adopted) {
                    recordState(kind, record.key, content, deleted = false, clock = content.clock, unsent = ahead || keepsOwn)
                }
                return Considered.Stale
            }
            Target(content, deleted = false, clock = content.clock, unsent = local.unsent && (ahead || keepsOwn))
        }
        if (!target.deleted) {
            val parent = target.content?.let { parentOf(kind, it.rows) }
            if (parent != null && !db.parentExists(parent)) {
                return Considered.Parked(waitingFor(parent), parent)
            }
        }
        return apply(record, local.files, target)
    }

    /** 两边同时改过的正文里没留在原处的那份,另存成一条笔记(已经有了就不动)。 */
    private fun keepConflictCopy(original: String, loser: Version?) {
        val (key, copy) = loser?.let { SyncMerge.conflictCopy(original, it) } ?: return
        val kind = "book_note"
        if (db.entityState(kind, key) != null || db.pendingRecord(kind, key) != null) return
        val parent = parentOf(kind, copy.rows) ?: return
        if (!db.parentExists(parent)) return
        val update = updateOf(kind, key, copy, deleted = false, clock = copy.clock, unsent = true, announce = true)
        db.applyEntity(update, localized(copy.rows))
    }

    private fun apply(record: ChangeRecord, known: List<Pair<String, String>>, target: Target): Considered {
        val wanted = (target.content?.files ?: emptyList())
            .filter { !SyncFiles.localOnlyFile(record.kind, record.key, it.path) }
        fun knownHere(file: SyncFileEntry): Boolean = known.any { it.first == file.path && it.second == file.sha256 }
        val missing = wanted.filter {
            !SyncFiles.hasContent(db, dataRoot, it) && !knownHere(it) && db.blobLocations(it.sha256).isEmpty()
        }
        if (missing.isNotEmpty()) {
            return Considered.Parked("waiting for ${missing.size} file(s), e.g. ${missing[0].path}", null)
        }
        var written = 0
        for (file in wanted) {
            if (SyncFiles.hasContent(db, dataRoot, file)) continue
            val checked = SyncFiles.checkedRelative(file.path) ?: return Considered.Rejected
            val targetPath = File(dataRoot, checked)
            if (fetch(file.sha256, targetPath)) {
                written += 1
            } else if (!knownHere(file)) {
                return Considered.Parked("waiting for 1 file(s) to download, e.g. ${file.path}", null)
            }
        }
        val files = wanted.map { file ->
            val checked = SyncFiles.checkedRelative(file.path)
            val hashed = checked?.let { SyncFiles.fileHash(db, dataRoot, File(dataRoot, it)) }
            hashed ?: file
        }
        val content = target.content?.copy(files = files)
        val localized = content?.rows?.takeIf { !target.deleted }?.let { localized(it) }
        val update = updateOf(record.kind, record.key, content, target.deleted, target.clock, target.unsent)
        when (val outcome = db.applyEntity(update, localized)) {
            is ApplyOutcome.Applied -> {}
            is ApplyOutcome.MissingParent ->
                return Considered.Parked("waiting for a related item: ${outcome.reason}", null)
            is ApplyOutcome.ChangedLocally ->
                return Considered.Parked("local changes not sent yet", null)
            is ApplyOutcome.Refused ->
                return Considered.Parked("this version of the app cannot store it: ${outcome.reason}", null)
        }
        if (target.deleted && (record.kind == "document" || record.kind == "ask_conversation")) {
            buryOrphans()
        }
        val keep = files.map { it.path }.toSet()
        var removed = 0
        for ((oldPath, _) in known) {
            if (oldPath in keep || SyncFiles.localOnlyFile(record.kind, record.key, oldPath) ||
                db.fileShared(oldPath, record.kind, record.key)
            ) {
                continue
            }
            SyncFiles.removeFile(dataRoot, oldPath)
            removed += 1
        }
        if (target.deleted) {
            val dir = when (record.kind) {
                "job" -> File(File(dataRoot, "jobs"), record.key)
                "document" -> File(File(dataRoot, "documents"), record.key)
                "upload" -> File(File(dataRoot, "uploads"), record.key)
                else -> null
            }
            if (dir != null && dir.isDirectory) dir.deleteRecursively()
        }
        return Considered.Applied(target.deleted, written, removed)
    }

    private fun fetch(sha256: String, target: File): Boolean {
        for (location in db.blobLocations(sha256)) {
            if (store.fetchBlob(location, sha256, target)) return true
            if (location.retired && !store.packExists(location.device, location.segment)) {
                db.forgetPack(location.device, location.segment)
            }
        }
        return false
    }

    // ---------------------------------------------------------------- 整理(maintain.rs)

    private fun maintain(device: String, initialState: DeviceState, folderId: String, formatVersion: Long, report: SyncReport) {
        val now = System.currentTimeMillis()
        db.stateGet(STATE_MAINTAINED_AT)?.let { last ->
            if (now - Hlc.isoMs(last) < policy.everyMs) return
        }
        db.stateSet(STATE_MAINTAINED_AT, isoNow())
        val cutoff = (now - policy.keepDeletedMs).coerceAtLeast(0)
        db.pruneDead("%013d".format(Locale.ROOT, cutoff))
        var state = initialState
        var upgraded = formatVersion >= SyncStore.SYNC_FORMAT_VERSION
        fun upgrade() {
            if (!upgraded) {
                store.upgradeFormat(folderId)
                upgraded = true
            }
        }
        var changed = false
        val deletions = dueDeletions(device, state, now)
        val (retire, rescue) = chooseRetirements(device, state)
        val last = ownLastSegment()
        val base = maxOf(state.base, 1)
        val compact = last >= base && last - base + 1 >= policy.compactAfterSegments
        if (deletions.isNotEmpty() || retire.isNotEmpty() || compact) upgrade()
        val rescueAll = rescue.toMutableList()
        val deletable = mutableListOf<Long>()
        for ((segment, neededHere) in deletions) {
            if (neededHere != null) {
                rescueAll += neededHere
                deletable += segment
            }
        }
        if (rescueAll.isNotEmpty()) {
            report.bytesRepacked += repack(device, rescueAll)
        }
        for (segment in retire) {
            state = state.copy(retired = state.retired + (segment to isoNow()))
            report.packsRetired += 1
            changed = true
        }
        if (changed) {
            store.writeDeviceState(device, state)
            rememberState(device, state)
        }
        val packs = db.devicePacks(device)
        for (segment in deletable) {
            report.bytesFreed += packs[segment]?.sumOf { it.third } ?: 0
            store.removePack(device, segment)
            db.forgetPack(device, segment)
            report.packsDeleted += 1
        }
        val before = state.retired.size
        val known = db.devicePacks(device).keys
        state = state.copy(retired = state.retired.filter { (segment, since) ->
            segment in known || now - Hlc.isoMs(since) < KEEP_RETIRED_NOTICE_MS
        })
        if (state.retired.size != before) changed = true
        var obsolete: LongRange? = null
        if (compact) {
            val newBase = compact(device, state) { state = it }
            report.segmentsCompacted = (newBase - base).toInt()
            obsolete = base until newBase
            changed = true
        }
        if (changed) {
            store.writeDeviceState(device, state)
            rememberState(device, state)
        }
        obsolete?.forEach { store.removeSegment(device, it) }
        report.maintained = true
    }

    private fun ownLastSegment(): Long = db.stateGet(STATE_SEGMENT)?.toLongOrNull() ?: 0

    private fun localBlob(sha256: String): File? {
        for (relative in db.pathsWithSha(sha256)) {
            val checked = SyncFiles.checkedRelative(relative) ?: continue
            val path = File(dataRoot, checked)
            if (SyncFiles.fileHash(db, dataRoot, path)?.sha256 == sha256) return path
        }
        return null
    }

    private fun elsewhere(sha256: String, except: Set<Pair<String, Long>>): Boolean =
        db.blobLocations(sha256).any { !it.retired && (it.device to it.segment) !in except }

    private fun dueDeletions(device: String, state: DeviceState, now: Long): List<Pair<Long, List<Pair<File, String>>?>> {
        val packs = db.devicePacks(device)
        val needed = db.neededBlobs()
        val retired = state.retired.map { device to it.first }.toSet()
        val out = mutableListOf<Pair<Long, List<Pair<File, String>>?>>()
        for ((segment, since) in state.retired) {
            val index = packs[segment] ?: continue
            val due = now - Hlc.isoMs(since) >= policy.retireGraceMs
            if (!due) continue
            val rescue = mutableListOf<Pair<File, String>>()
            var blocked = false
            for ((sha, _, _) in index) {
                if (sha !in needed || elsewhere(sha, retired)) continue
                val local = localBlob(sha)
                if (local != null) rescue += local to sha else blocked = true
            }
            out += segment to if (!blocked) rescue else null
        }
        return out
    }

    private fun chooseRetirements(device: String, state: DeviceState): Pair<List<Long>, List<Pair<File, String>>> {
        val packs = db.devicePacks(device)
        val needed = db.neededBlobs()
        val gone = state.retired.map { device to it.first }.toMutableSet()
        val last = ownLastSegment()
        val retire = mutableListOf<Long>()
        val rescue = mutableListOf<Pair<File, String>>()
        for ((segment, index) in packs) {
            if ((device to segment) in gone || segment > last) continue
            val total = index.sumOf { it.third }
            val live = mutableListOf<String>()
            var liveBytes = 0L
            for ((sha, _, length) in index) {
                val except = gone + (device to segment)
                if (sha in needed && !elsewhere(sha, except)) {
                    live += sha
                    liveBytes += length
                }
            }
            when {
                live.isEmpty() -> retire += segment
                total > 0 && liveBytes.toDouble() < total.toDouble() * policy.repackBelow -> {
                    val copies = mutableListOf<Pair<File, String>>()
                    for (sha in live) {
                        val local = localBlob(sha)
                        if (local == null) break
                        copies += local to sha
                    }
                    if (copies.size != live.size) continue
                    rescue += copies
                    retire += segment
                }
                else -> continue
            }
            gone += device to segment
        }
        return retire to rescue
    }

    private fun repack(device: String, blobs: List<Pair<File, String>>): Long {
        val seen = mutableSetOf<String>()
        val batch = mutableListOf<Pair<File, String>>()
        var batchBytes = 0L
        var uploaded = 0L
        fun flush() {
            if (batch.isEmpty()) return
            val last = ownLastSegment()
            val (segment, index) = store.writeSegmentLines(device, last, emptyList(), batch.toList(), emptyList())
            db.stateSet(STATE_SEGMENT, segment.toString())
            db.recordBlobs(device, segment, index)
            uploaded += index.sumOf { it.third }
            batch.clear()
        }
        for ((path, sha) in blobs) {
            if (!seen.add(sha)) continue
            val size = path.length()
            if (batch.isNotEmpty() && batchBytes + size > PACK_BYTES) {
                flush()
                batchBytes = 0
            }
            batch += path to sha
            batchBytes += size
        }
        flush()
        return uploaded
    }

    private fun compact(device: String, initialState: DeviceState, setState: (DeviceState) -> Unit): Long {
        var state = initialState
        val last = ownLastSegment()
        val latest = linkedMapOf<Pair<String, String>, Long>()
        for ((kind, key, segment) in db.ownRecords()) {
            if (segment <= last) latest[kind to key] = segment
        }
        if (latest.isEmpty()) {
            for (segment in maxOf(state.base, 1)..last) {
                val read = store.readSegment(device, segment)
                if (read is SyncStore.Segment.Complete) {
                    for (record in read.records) latest[record.kind to record.key] = segment
                }
            }
        }
        val wanted = latest.values.toSortedSet()
        val lines = mutableListOf<String>()
        val kept = mutableListOf<Pair<String, String>>()
        for (segment in wanted) {
            val segmentLines = store.readSegmentLines(device, segment)
                ?: throw IllegalStateException("own segment $segment is missing or incomplete; not compacting")
            for (line in segmentLines) {
                val value = JSONObject(line)
                val kind = value.optString("kind", "")
                val key = value.optString("key", "")
                if (latest[kind to key] == segment) {
                    lines += line
                    kept += kind to key
                }
            }
        }
        val retired = state.retired.map { it.first }.toSet()
        val carried = db.devicePacks(device).entries
            .filter { it.key <= last && it.key !in retired && it.value.isNotEmpty() }
            .map { it.key to it.value }
        var first: Long? = null
        val chunks = lines.chunked(SEGMENT_RECORDS).ifEmpty { listOf(emptyList()) }
        var offset = 0
        for ((index, chunk) in chunks.withIndex()) {
            val after = ownLastSegment()
            val carry = if (index == 0) carried else emptyList()
            val (segment, _) = store.writeSegmentLines(device, after, chunk, emptyList(), carry)
            db.stateSet(STATE_SEGMENT, segment.toString())
            db.noteOwnRecords(kept.subList(offset, offset + chunk.size), segment)
            offset += chunk.size
            if (first == null) first = segment
        }
        state = state.copy(base = first ?: throw IllegalStateException("no segment written"))
        setState(state)
        return state.base
    }

    companion object {
        const val STATE_DEVICE = "device_id"
        const val STATE_CLOCK = "clock"
        const val STATE_SEGMENT = "segment"
        const val STATE_SEEDED = "seeded"
        const val STATE_FOLDER_ID = "folder_id"
        const val STATE_FINGERPRINT = "fingerprint"
        const val STATE_STATES_READ_AT = "states_read_at"
        const val STATE_BASE_PREFIX = "base:"
        const val STATE_DEVICE_WRITTEN = "device_written"
        const val STATE_MAINTAINED_AT = "maintained_at"
        const val STATE_SCHEMA = "schema_version"
        const val STATE_REJOIN_AFTER_RESTORE = "rejoin_after_restore"
        const val SEGMENT_RECORDS = 200
        const val PACK_BYTES = 32L shl 20
        const val FILES_FIELD = "\$files"
        const val KEEP_RETIRED_NOTICE_MS = 180L * 24 * 3600 * 1000

        fun isoNow(): String = java.time.Instant.now().toString()

        fun parseClocks(json: String): Map<String, String> = try {
            val obj = JSONObject(json)
            val out = linkedMapOf<String, String>()
            for (key in obj.keys()) out[key] = obj.getString(key)
            out
        } catch (e: Exception) {
            emptyMap()
        }

        /** 还没结束的:任务在排队或运行、正在答的消息。不发,结束后会再发。 */
        fun inProgress(kind: String, rows: SyncRows): Boolean {
            fun root(table: String, column: String): String =
                rows[table]?.firstOrNull()?.opt(column)?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
            return when (kind) {
                "job" -> {
                    var status = root("jobs", "status")
                    if (status.isEmpty()) status = root("jobs", "status_json").trim('"')
                    status !in setOf("succeeded", "failed", "canceled")
                }
                "ask_message" -> root("ask_conversation_messages", "status") == "streaming"
                else -> false
            }
        }

        /** 实体的字段:(字段名, 值)。 */
        fun fields(kind: String, rows: SyncRows, files: List<SyncFileEntry>): Map<String, Any?> =
            SyncMerge.fields(kind, rows, files)

        fun entriesOf(files: List<Pair<String, String>>): List<SyncFileEntry> =
            files.map { SyncFileEntry(it.first, it.second, 0) }

        fun waitingFor(parent: SyncParent?): String = when (parent) {
            null -> "waiting for a related item"
            else -> "waiting for its ${parent.first} ${parent.second}"
        }
    }
}
