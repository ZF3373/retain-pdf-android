package com.retainpdf.android.core.sync

import com.retainpdf.android.core.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 一个实体带哪些文件,以及把收到的文件放回数据目录。与电脑版 sync/files.rs 一致。
 * 路径一律相对数据目录、用 `/` 分隔;收到的路径不能越界。
 */
object SyncFiles {
    const val DATA_ROOT_TOKEN = "{{data_root}}"

    val SYNCED_ROOTS = setOf("jobs", "uploads", "documents", "assets", "agent-calculations", "operations")

    private val JOB_EXCLUDED_PREFIXES = listOf(
        "artifacts/render_prewarm/", "artifacts/render_prepare/", "rendered/typst/", "rendered/docx/",
        "phone/",
    )
    private const val JOB_KEPT_IN_EXCLUDED = "artifacts/render_prewarm/render_source_prewarm_manifest.json"

    /** 书目录里不带的东西:本机能重建的缓存(合并阅读、页预览)。封面、缩略图照旧带上。 */
    private val DOCUMENT_EXCLUDED_PREFIXES = listOf("merged/", "pages/")

    private val PATH_COLUMNS = listOf(
        "uploads" to "stored_path",
        "job_artifact_entries" to "relative_path",
    )

    fun excludedInJob(relative: String): Boolean {
        if (relative == JOB_KEPT_IN_EXCLUDED) return false
        if (JOB_EXCLUDED_PREFIXES.any { relative.startsWith(it) }) return true
        val name = relative.substringAfterLast('/')
        if (name.startsWith(".") && (name.contains(".tmp") || name.endsWith(".lock"))) return true
        if (name.endsWith(".docx") || name.endsWith(".tmp") || name.endsWith(".part")) return true
        if (relative.startsWith("rendered/") && relative.count { it == '/' } == 1 && name.endsWith(".zip")) return true
        return false
    }

    fun excludedInDocument(relative: String): Boolean {
        if (DOCUMENT_EXCLUDED_PREFIXES.any { relative.startsWith(it) }) return true
        val name = relative.substringAfterLast('/')
        return (name.startsWith(".") && (name.contains(".tmp") || name.endsWith(".lock"))) ||
            name.endsWith(".tmp") || name.endsWith(".part")
    }

    /** 收到的文件清单里只该留在本机的(旧版本设备把书的缓存、手机版的工作目录一起发来):不写进本机,也不按清单删。 */
    fun localOnlyFile(kind: String, key: String, path: String): Boolean = when (kind) {
        "document" -> {
            val prefix = "documents/$key/"
            path.startsWith(prefix) && excludedInDocument(path.removePrefix(prefix))
        }
        "job" -> path.startsWith("jobs/$key/phone/")
        else -> false
    }

    /** 检查收到的相对路径:无绝对路径、无 `..`,落在 SYNCED_ROOTS 下且至少两级。 */
    fun checkedRelative(path: String): String? {
        if (path.isEmpty()) return null
        if (path.startsWith("/") || path.startsWith("\\")) return null
        if (path.length >= 2 && path[0].isLetter() && path[1] == ':') return null
        val parts = path.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.contains('\\') || it.contains(':') }) return null
        if (parts.size < 2 || parts[0] !in SYNCED_ROOTS) return null
        return parts.joinToString("/")
    }

    /** 数据目录下的文件 -> 相对路径(`/` 分隔);越界为 null。 */
    fun relativeString(dataRoot: File, file: File): String? {
        val rootPath = dataRoot.absoluteFile.toPath().normalize()
        val filePath = file.absoluteFile.toPath().normalize()
        if (!filePath.startsWith(rootPath)) return null
        val relative = rootPath.relativize(filePath)
        val parts = relative.map { it.toString() }
        if (parts.isEmpty() || parts.any { it == ".." || it.isEmpty() }) return null
        return parts.joinToString("/")
    }

    /** 数据库里记的路径 -> 数据目录下的绝对路径(必须落在里面)。 */
    fun resolveStored(dataRoot: File, stored: String): File? {
        val stripped = if (stored.startsWith(DATA_ROOT_TOKEN)) {
            stored.removePrefix(DATA_ROOT_TOKEN).trimStart('/')
        } else {
            stored
        }
        val normalized = stripped.replace('\\', '/')
        if (normalized.split('/').any { it == ".." }) return null
        val file = File(stripped)
        val absolute = if (file.isAbsolute) file else File(dataRoot, stripped)
        val canonical = absolute.absoluteFile.toPath().normalize()
        return if (canonical.startsWith(dataRoot.absoluteFile.toPath().normalize())) canonical.toFile() else null
    }

    /** 可移植路径是否落在数据目录内(发出前已换成 token 或相对路径)。 */
    fun portablePathIsConfined(stored: String): Boolean {
        val rest = (if (stored.startsWith(DATA_ROOT_TOKEN)) stored.removePrefix(DATA_ROOT_TOKEN).trimStart('/') else stored)
            .replace('\\', '/')
        if (rest.length >= 2 && rest[0].isLetter() && rest[1] == ':') return false
        if (rest.startsWith("/")) return false
        return rest.split('/').all { it.isEmpty() || it == "." || (it != ".." && !it.contains(':')) }
    }

    private fun firstUnconfinedString(value: Any?): String? = when (value) {
        is String -> if ((value.contains('/') || value.contains('\\')) && !portablePathIsConfined(value)) value else null
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { firstUnconfinedString(value.get(it)) }
        is JSONObject -> value.keys().asSequence().firstNotNullOfOrNull { firstUnconfinedString(value.get(it)) }
        else -> null
    }

    /** 收到的行里有没有指向数据目录以外的文件路径;有就返回「表.列: 路径」。 */
    fun pathOutsideDataRoot(rows: SyncRows): String? {
        for ((table, column) in PATH_COLUMNS) {
            for (row in rows[table] ?: emptyList()) {
                val stored = row.opt(column) as? String ?: continue
                if (!portablePathIsConfined(stored)) return "$table.$column: $stored"
            }
        }
        for (row in rows["artifacts"] ?: emptyList()) {
            val raw = row.opt("artifacts_json") as? String ?: continue
            val parsed = try {
                JSONObject(raw)
            } catch (e: Exception) {
                try {
                    JSONArray(raw)
                } catch (e2: Exception) {
                    return "artifacts.artifacts_json: not JSON"
                }
            }
            firstUnconfinedString(parsed)?.let { return "artifacts.artifacts_json: $it" }
        }
        return null
    }

    private fun walk(dir: File, out: MutableList<File>) {
        val entries = dir.listFiles() ?: return
        for (entry in entries.sortedBy { it.name }) {
            if (entry.isDirectory) walk(entry, out) else if (entry.isFile) out += entry
        }
    }

    private fun storedPaths(dataRoot: File, rows: SyncRows, table: String, column: String): List<File> =
        (rows[table] ?: emptyList()).mapNotNull { row ->
            (row.opt(column) as? String)?.let { resolveStored(dataRoot, it) }
        }

    /** 一个实体现在在磁盘上的文件(绝对路径,排好序、去重)。 */
    fun entityFiles(dataRoot: File, kind: String, key: String, rows: SyncRows): List<File> {
        val out = mutableListOf<File>()
        when (kind) {
            "upload" -> {
                val stored = rows["uploads"]?.firstOrNull()?.opt("stored_path") as? String
                stored?.let { resolveStored(dataRoot, it) }?.takeIf { it.isFile }?.let { out += it }
            }
            "document" -> {
                val dir = File(File(dataRoot, "documents"), key)
                val found = mutableListOf<File>()
                walk(dir, found)
                out += found.filter { path ->
                    relativeString(dir, path)?.let { !excludedInDocument(it) } ?: true
                }
            }
            "job" -> {
                val jobDir = File(File(dataRoot, "jobs"), key)
                val found = mutableListOf<File>()
                walk(jobDir, found)
                val registeredDirs = mutableListOf<File>()
                for (entry in rows["job_artifact_entries"] ?: emptyList()) {
                    if ((entry.opt("ready") as? Number)?.toLong() != 1L) continue
                    val path = (entry.opt("relative_path") as? String)?.let { resolveStored(dataRoot, it) } ?: continue
                    if (path.isFile) {
                        out += path
                    } else if (path.isDirectory && path != jobDir && !path.toPath().startsWith(jobDir.toPath())) {
                        registeredDirs += path
                    }
                }
                for (dir in registeredDirs) walk(dir, found)
                for (path in found) {
                    val relative = relativeString(jobDir, path)
                    if (relative != null && excludedInJob(relative)) continue
                    out += path
                }
            }
        }
        return out.filter { path ->
            relativeString(dataRoot, path)?.let { checkedRelative(it) != null } == true
        }.distinctBy { it.absolutePath }.sortedBy { it.absolutePath }
    }

    /** 库里还指着、磁盘上却没有的(相对数据目录);needed:其中有没有本机重建不出来的。 */
    data class MissingReferences(val paths: List<String>, val needed: Boolean) {
        fun isEmpty(): Boolean = paths.isEmpty()
        fun onlyRebuildable(): Boolean = !needed
        fun covers(path: String): Boolean = paths.any { path == it || path.startsWith("$it/") }
    }

    /** 产物清单里程序会自己清掉的几样:不在磁盘上不算丢。 */
    private val PRUNED_ARTIFACT_FIELDS = setOf("provider_zip", "provider_bundle_zip", "provider_raw_dir", "previous_output_pdf")

    private fun artifactPaths(value: Any?, out: MutableList<String>) {
        when (value) {
            is String -> if (value.contains('/') && !value.contains("://")) out += value
            is JSONArray -> for (index in 0 until value.length()) artifactPaths(value.get(index), out)
            is JSONObject -> for (key in value.keys()) {
                if (key in PRUNED_ARTIFACT_FIELDS) continue
                artifactPaths(value.get(key), out)
            }
        }
    }

    fun missingReferences(dataRoot: File, kind: String, key: String, rows: SyncRows): MissingReferences {
        val paths = mutableListOf<String>()
        var needed = false
        val stored = mutableListOf<Pair<String, Boolean>>()
        when (kind) {
            "upload" -> {
                (rows["uploads"]?.firstOrNull()?.opt("stored_path") as? String)?.let { stored += it to true }
                stored += "uploads/$key" to true
            }
            "document" -> stored += "documents/$key" to false
            "job" -> {
                stored += "jobs/$key" to true
                for (entry in rows["job_artifact_entries"] ?: emptyList()) {
                    if ((entry.opt("ready") as? Number)?.toLong() == 1L) {
                        (entry.opt("relative_path") as? String)?.let { stored += it to true }
                    }
                }
                for (row in rows["artifacts"] ?: emptyList()) {
                    val parsed = try {
                        JSONObject(row.optString("artifacts_json", "null"))
                    } catch (e: Exception) {
                        null
                    }
                    val found = mutableListOf<String>()
                    artifactPaths(parsed, found)
                    stored += found.map { it to false }
                }
            }
        }
        for ((path, isNeeded) in stored) {
            val absolute = resolveStored(dataRoot, path)?.takeIf { !it.exists() } ?: continue
            relativeString(dataRoot, absolute)?.let {
                paths += it
                needed = needed || isNeeded
            }
        }
        return MissingReferences(paths, needed)
    }

    fun sha256File(file: File): String {
        val hasher = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                hasher.update(buffer, 0, read)
            }
        }
        return hasher.digest().joinToString("") { "%02x".format(it) }
    }

    /** 文件的指纹(大小与修改时间没变就用缓存)。 */
    fun fileHash(db: SyncDb, dataRoot: File, path: File): SyncFileEntry? {
        val relative = relativeString(dataRoot, path) ?: return null
        if (!path.isFile) return null
        val size = path.length()
        val mtime = path.lastModified() * 1_000_000
        val sha = db.cachedHash(relative, size, mtime) ?: run {
            val computed = sha256File(path)
            db.cacheHash(relative, size, mtime, computed)
            computed
        }
        return SyncFileEntry(relative, sha, size)
    }

    fun hasContent(db: SyncDb, dataRoot: File, entry: SyncFileEntry): Boolean {
        val relative = checkedRelative(entry.path) ?: return false
        val path = File(dataRoot, relative)
        return fileHash(db, dataRoot, path)?.sha256 == entry.sha256
    }

    /** 删掉文件后,顺手删掉因此变空的上级目录(到 SYNCED_ROOTS 那一层为止)。 */
    fun removeFile(dataRoot: File, relative: String) {
        val checked = checkedRelative(relative) ?: throw IllegalArgumentException("refusing sync path $relative")
        val path = File(dataRoot, checked)
        if (path.exists() && !path.delete()) throw IllegalStateException("failed to remove ${path.absolutePath}")
        var dir = path.parentFile
        while (dir != null) {
            val rel = relativeString(dataRoot, dir)
            val depth = rel?.count { it == '/' }?.plus(1) ?: 0
            if (depth < 2) break
            val children = dir.list()
            if (children == null || children.isNotEmpty() || !dir.delete()) break
            dir = dir.parentFile
        }
    }
}
