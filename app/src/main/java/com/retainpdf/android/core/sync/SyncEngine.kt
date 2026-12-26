package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
)

/**
 * 一轮同步:导出本机改动 → 读别的设备的改动 → 重试等待区。
 * 合并规则与电脑版 engine.rs 一致:逐字段比时钟,新的胜出;删除也是一条带时钟的记录。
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
        data class Parked(val reason: String) : Considered()
    }

    private data class Target(
        val rows: SyncRows?,
        val files: List<SyncFileEntry>,
        val clocks: Map<String, String>,
        val clock: String,
    )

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
    fun runCycle(): SyncReport {
        val (folderId, formatVersion) = store.ensureVersion()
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
        seed()
        val report = SyncReport(deviceId = device, folderChanged = folderChanged, deviceRenewed = deviceRenewed)
        val hlc = Hlc.fromEncoded(db.stateGet(STATE_CLOCK))
        var own = DeviceState()
        var failure: Exception? = null
        try {
            val states = deviceStates()
            export(device, hlc, report)
            import(device, states, hlc, report)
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
        store.endCycle()
        failure?.let { throw it }
        report.pending = db.pendingSummary(Int.MAX_VALUE).first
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

    private fun seed() {
        val seeded: MutableMap<String, Int> = when (val raw = db.stateGet(STATE_SEEDED)) {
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
        val due = EntitySpec.SEED_VERSIONS.filter { (kind, version) -> (seeded[kind] ?: 0) < version }.keys.toList()
        if (due.isEmpty()) return
        db.seed(due)
        EntitySpec.SEED_VERSIONS.forEach { (kind, version) -> seeded[kind] = version }
        db.stateSet(STATE_SEEDED, JSONObject(seeded as Map<*, *>).toString())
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

    private fun localFiles(kind: String, key: String, rows: SyncRows): List<SyncFileEntry> =
        SyncFiles.entityFiles(dataRoot, kind, key, rows).mapNotNull { SyncFiles.fileHash(db, dataRoot, it) }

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
                    fresh += File(dataRoot, checked) to file.sha256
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
        val rows = localRows(item.kind, item.key)
        if (rows == null) {
            if (state == null || state.deleted) return null
            val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
            return ChangeRecord(item.kind, item.key, clock, device, true, null, emptyList(), emptyMap())
        }
        if (inProgress(item.kind, rows)) return null
        val files = localFiles(item.kind, item.key, rows)
        val digest = digestOf(rows, files)
        val live = state?.takeIf { !it.deleted }
        if (live != null && live.digest == digest) return null
        val baseFields: Map<String, Any?>
        val clocks: MutableMap<String, String>
        if (live != null) {
            val base: SyncRows = try {
                ChangeRecord.rowsFromJson(JSONObject(live.baseJson))
            } catch (e: Exception) {
                emptyMap()
            }
            var baseFiles = live.files.mapNotNull { ref ->
                files.firstOrNull { it.path == ref.first && it.sha256 == ref.second }
            }
            if (baseFiles.size != live.files.size) baseFiles = emptyList()
            baseFields = fields(item.kind, base, baseFiles)
            clocks = parseClocks(live.clocksJson).toMutableMap()
        } else {
            baseFields = emptyMap()
            clocks = mutableMapOf()
        }
        val clock = hlc.tick(Hlc.isoMs(item.changedAt), device)
        for ((field, value) in fields(item.kind, rows, files)) {
            val baseValue = baseFields[field]
            val same = baseFields.containsKey(field) && Json.equal(baseValue, value)
            if (!same || field !in clocks) clocks[field] = clock
        }
        return ChangeRecord(item.kind, item.key, clock, device, false, rows, files, clocks)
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
            val refs = record.files.map { it.path to it.sha256 }
            val digest = if (record.rows != null) digestOf(record.rows, record.files) else ""
            val baseJson = record.rows?.let { Json.canonical(ChangeRecord.rowsToJson(it)) } ?: ""
            db.recordEntity(
                SyncEntityUpdate(
                    record.kind, record.key, record.clock, record.deleted, digest, baseJson,
                    JSONObject(record.clocks as Map<*, *>).toString(), refs,
                ),
            )
            db.clearDirty(item)
            report.exported += 1
        }
    }

    // ---------------------------------------------------------------- 导入

    private fun retryPending(hlc: Hlc, report: SyncReport) {
        while (true) {
            val before = report.applied + report.stale + report.rejected
            for (pending in db.pendingRecords()) {
                val record = try {
                    ChangeRecord.fromJson(JSONObject(pending.recordJson))
                } catch (e: Exception) {
                    db.unpark(pending.kind, pending.key, pending.clock)
                    continue
                }
                considerAndCount(record, hlc, report, fresh = false)
            }
            if (report.applied + report.stale + report.rejected == before) return
        }
    }

    private fun import(device: String, states: Map<String, DeviceState>, hlc: Hlc, report: SyncReport) {
        retryPending(hlc, report)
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
                            considerAndCount(record, hlc, report, fresh = true)
                        }
                        segment += 1
                        db.setCursor(other, segment)
                    }
                    else -> break
                }
            }
        }
        retryPending(hlc, report)
    }

    private fun considerAndCount(record: ChangeRecord, hlc: Hlc, report: SyncReport, fresh: Boolean) {
        when (val outcome = consider(record, hlc)) {
            is Considered.Applied -> {
                report.applied += 1
                if (outcome.deleted) report.deleted += 1
                report.filesWritten += outcome.written
                report.filesRemoved += outcome.removed
                db.unpark(record.kind, record.key, record.clock)
            }
            is Considered.Rejected -> {
                report.rejected += 1
                db.unpark(record.kind, record.key, record.clock)
            }
            is Considered.Stale -> {
                report.stale += 1
                db.unpark(record.kind, record.key, record.clock)
            }
            is Considered.Parked -> {
                if (fresh) report.parked += 1
                db.park(record.kind, record.key, record.clock, record.toJsonLine(), outcome.reason)
            }
        }
    }

    private fun consider(record: ChangeRecord, hlc: Hlc): Considered {
        if (EntitySpec.spec(record.kind) == null && EntitySpec.isKindName(record.kind) && EntitySpec.isValidKey(record.key)) {
            return Considered.Parked("${record.kind} needs a newer version of the app")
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
            SyncFiles.pathOutsideDataRoot(rows)?.let { return Considered.Rejected }
        }
        hlc.observe(record.clock)
        if (db.dirtySince(record.kind, record.key) != null) {
            return Considered.Parked("local changes not sent yet")
        }
        val state = db.entityState(record.kind, record.key)
        db.readEntity(record.kind, record.key)?.let { rows ->
            if (inProgress(record.kind, rows)) {
                return Considered.Parked("${record.kind} is still running on this device")
            }
        }
        val target = if (record.deleted) {
            if (state != null && state.clock >= record.clock) return Considered.Stale
            Target(null, emptyList(), emptyMap(), record.clock)
        } else {
            merge(record, state) ?: return Considered.Stale
        }
        return apply(record, state, target)
    }

    private fun merge(record: ChangeRecord, state: SyncEntityState?): Target? {
        val remoteRows = record.rows ?: return null
        fun clockOf(field: String): String = record.clocks[field] ?: record.clock
        val local: SyncRows? = when {
            state != null && state.deleted -> {
                if (state.clock >= record.clock) return null
                null
            }
            state != null -> localRows(record.kind, record.key)
            else -> null
        }
        if (local == null) {
            val clocks = fields(record.kind, remoteRows, record.files).keys.associateWith { clockOf(it) }
            return Target(remoteRows, record.files, clocks, record.clock)
        }
        val liveState = state ?: return null
        val clocks = parseClocks(liveState.clocksJson).toMutableMap()
        var files = liveState.files.map { SyncFileEntry(it.first, it.second, 0) }
        val rows = local.mapValues { (_, value) -> value.map { JSONObject(it.toString()) } }.toMutableMap()
        val spec = EntitySpec.spec(record.kind) ?: return null
        val root = spec[0].name
        var changed = false
        for ((field, value) in fields(record.kind, remoteRows, record.files)) {
            val remoteClock = clockOf(field)
            val localClock = clocks[field]
            if (localClock != null && localClock >= remoteClock) continue
            changed = true
            clocks[field] = remoteClock
            when {
                field == FILES_FIELD -> files = record.files
                field.startsWith("$root.") -> {
                    val column = field.removePrefix("$root.")
                    rows[root]?.firstOrNull()?.put(column, value ?: JSONObject.NULL)
                }
                else -> rows[field] = remoteRows[field] ?: emptyList()
            }
        }
        if (!changed) return null
        val clock = maxOf(clocks.values.maxOrNull() ?: "", liveState.clock)
        return Target(rows, files, clocks, clock)
    }

    private fun apply(record: ChangeRecord, state: SyncEntityState?, target: Target): Considered {
        val missing = target.files.filter { !SyncFiles.hasContent(db, dataRoot, it) && db.blobLocations(it.sha256).isEmpty() }
        if (missing.isNotEmpty()) {
            return Considered.Parked("waiting for ${missing.size} file(s), e.g. ${missing[0].path}")
        }
        var written = 0
        for (file in target.files) {
            if (SyncFiles.hasContent(db, dataRoot, file)) continue
            val checked = SyncFiles.checkedRelative(file.path)
                ?: return Considered.Rejected
            val targetPath = File(dataRoot, checked)
            if (!fetch(file.sha256, targetPath)) {
                return Considered.Parked("waiting for 1 file(s) to download, e.g. ${file.path}")
            }
            written += 1
        }
        val files = target.files.mapNotNull { file ->
            val checked = SyncFiles.checkedRelative(file.path) ?: return@mapNotNull null
            SyncFiles.fileHash(db, dataRoot, File(dataRoot, checked))
        }
        val localized = target.rows?.let { localized(it) }
        val refs = files.map { it.path to it.sha256 }
        val digest = if (target.rows != null) digestOf(target.rows, files) else ""
        val baseJson = target.rows?.let { Json.canonical(ChangeRecord.rowsToJson(it)) } ?: ""
        val outcome = db.applyEntity(
            SyncEntityUpdate(
                record.kind, record.key, target.clock, target.rows == null, digest, baseJson,
                JSONObject(target.clocks as Map<*, *>).toString(), refs,
            ),
            localized,
        )
        if (outcome is ApplyOutcome.MissingParent) {
            return Considered.Parked("waiting for a related item: ${outcome.reason}")
        }
        val keep = files.map { it.path }.toSet()
        var removed = 0
        for ((oldPath, _) in state?.files ?: emptyList()) {
            if (oldPath in keep || db.fileShared(oldPath, record.kind, record.key)) continue
            SyncFiles.removeFile(dataRoot, oldPath)
            removed += 1
        }
        if (target.rows == null) {
            val dir = when (record.kind) {
                "job" -> File(File(dataRoot, "jobs"), record.key)
                "document" -> File(File(dataRoot, "documents"), record.key)
                "upload" -> File(File(dataRoot, "uploads"), record.key)
                "calculation" -> File(File(dataRoot, "agent-calculations"), record.key)
                "operation" -> File(File(dataRoot, "operations"), record.key)
                else -> null
            }
            if (dir != null && dir.isDirectory) dir.deleteRecursively()
        }
        return Considered.Applied(target.rows == null, written, removed)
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

        /** 还没结束的:任务在排队或运行、AI 计算没算完、AI 改文档还没出结果。不发。 */
        fun inProgress(kind: String, rows: SyncRows): Boolean {
            fun root(table: String, column: String): String =
                rows[table]?.firstOrNull()?.opt(column)?.takeIf { it != JSONObject.NULL }?.toString() ?: ""
            return when (kind) {
                "job" -> root("jobs", "status_json") !in setOf("\"succeeded\"", "\"failed\"", "\"canceled\"")
                "calculation" -> root("agent_calculation_runs", "status") !in setOf("completed", "failed")
                "operation" -> root("document_operations", "status") !in
                    setOf("result_ready", "committed", "failed", "cancelled")
                else -> false
            }
        }

        /** 实体的字段:(字段名, 值)。根表逐列,子表整表,外加文件清单。 */
        fun fields(kind: String, rows: SyncRows, files: List<SyncFileEntry>): Map<String, Any?> {
            val out = linkedMapOf<String, Any?>()
            val spec = EntitySpec.spec(kind) ?: return out
            val root = spec[0].name
            rows[root]?.firstOrNull()?.let { row ->
                for (column in row.keys()) out["$root.$column"] = row.get(column)
            }
            for (table in spec.drop(1)) {
                out[table.name] = JSONArray().apply {
                    (rows[table.name] ?: emptyList()).forEach { put(it) }
                }
            }
            out[FILES_FIELD] = JSONArray().apply { files.forEach { put(it.toJson()) } }
            return out
        }
    }
}
