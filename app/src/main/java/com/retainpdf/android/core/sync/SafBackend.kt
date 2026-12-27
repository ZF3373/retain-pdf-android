package com.retainpdf.android.core.sync

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 安卓 SAF(存储访问框架)目录后端:用户通过系统文件夹选择器授权网盘客户端
 * 暴露的目录(坚果云「文件同步」、FolderSync 落地的本地目录、Dropbox/OneDrive
 * 的 DocumentsProvider 等)。先写临时名再改名,与电脑版一致。
 *
 * 同步引擎跑在后台线程;这里全部是阻塞调用。
 */
class SafBackend(private val context: Context, treeUri: Uri) : SyncBackend {
    private val root: DocumentFile = DocumentFile.fromTreeUri(context, treeUri)
        ?: throw IOException("无法访问所选文件夹")
    private val cacheDir = File(context.cacheDir, "saf-sync-${FolderBackend.randomHex16()}")
    private val dirCache = HashMap<String, DocumentFile?>()

    override fun describe(): String = root.uri.toString()

    private fun resolve(path: String, createDirs: Boolean): DocumentFile? {
        if (path.isEmpty()) return root
        var current: DocumentFile? = root
        val parts = path.split('/')
        for ((index, part) in parts.withIndex()) {
            val isLast = index == parts.size - 1
            val parent = current ?: return null
            val cacheKey = parts.subList(0, index + 1).joinToString("/")
            val cached = dirCache[cacheKey]
            val found = if (cached != null && cached.exists()) {
                cached
            } else {
                val child = parent.findFile(part)
                if (child == null && createDirs && !isLast) {
                    parent.createDirectory(part)
                } else {
                    child
                }
            }
            if (!isLast && found != null) dirCache[cacheKey] = found
            current = found
            if (current == null) return null
        }
        return current
    }

    override fun read(path: String): Fetched {
        val file = resolve(path, createDirs = false) ?: return Fetched.Missing
        if (!file.isFile) return Fetched.Missing
        return try {
            context.contentResolver.openInputStream(file.uri)?.use { Fetched.Bytes(it.readBytes()) }
                ?: Fetched.Missing
        } catch (e: FileNotFoundException) {
            Fetched.Missing
        }
    }

    override fun exists(path: String): Boolean = resolve(path, createDirs = false)?.exists() == true

    private fun parentOf(path: String): DocumentFile {
        val parentPath = path.substringBeforeLast('/', "")
        return resolve(parentPath, createDirs = true)
            ?: throw IOException("无法创建目录 $parentPath")
    }

    override fun writeAtomic(path: String, bytes: ByteArray) {
        val parent = parentOf(path)
        val name = path.substringAfterLast('/')
        val tempName = ".$name.tmp-${FolderBackend.randomHex16()}"
        val temp = parent.createFile("application/octet-stream", tempName)
            ?: throw IOException("无法创建 $path")
        try {
            context.contentResolver.openOutputStream(temp.uri, "w")?.use { it.write(bytes) }
                ?: throw IOException("无法写入 $path")
            renameInto(parent, temp, name)
        } catch (e: Exception) {
            runCatching { temp.delete() }
            throw e
        }
    }

    private fun renameInto(parent: DocumentFile, temp: DocumentFile, name: String) {
        val existing = parent.findFile(name)
        if (existing != null && existing.uri != temp.uri) {
            if (!existing.delete()) throw IOException("无法替换 $name")
        }
        val renamed = try {
            DocumentsContract.renameDocument(context.contentResolver, temp.uri, name)
        } catch (e: Exception) {
            null
        }
        if (renamed == null) {
            // Provider 不支持改名:复制内容到目标名再删临时文件。
            val target = parent.createFile("application/octet-stream", name)
                ?: throw IOException("无法写入 $name")
            try {
                val input = context.contentResolver.openInputStream(temp.uri)
                    ?: throw IOException("无法读取临时文件 $name")
                val output = context.contentResolver.openOutputStream(target.uri, "w")
                    ?: throw IOException("无法写入 $name")
                input.use { source -> output.use { destination -> source.copyTo(destination) } }
            } catch (e: Exception) {
                runCatching { target.delete() }
                throw e
            }
            temp.delete()
        }
    }

    override fun upload(path: String, source: File) {
        val parent = parentOf(path)
        val name = path.substringAfterLast('/')
        val tempName = ".$name.tmp-${FolderBackend.randomHex16()}"
        val temp = parent.createFile("application/octet-stream", tempName)
            ?: throw IOException("无法创建 $path")
        try {
            context.contentResolver.openOutputStream(temp.uri, "w")?.use { output ->
                source.inputStream().use { it.copyTo(output) }
            } ?: throw IOException("无法写入 $path")
            renameInto(parent, temp, name)
        } catch (e: Exception) {
            runCatching { temp.delete() }
            throw e
        }
    }

    override fun list(dir: String): List<String> {
        val file = resolve(dir, createDirs = false) ?: return emptyList()
        if (!file.isDirectory) return emptyList()
        return file.listFiles().mapNotNull { it.name }
    }

    /** SAF 没有本地路径:整份下载到缓存(一轮内复用)。 */
    override fun localCopy(path: String): File? {
        val file = resolve(path, createDirs = false) ?: return null
        if (!file.isFile) return null
        val local = File(cacheDir, path.replace('/', '_'))
        if (local.exists() && local.length() == file.length()) return local
        local.parentFile?.mkdirs()
        return try {
            context.contentResolver.openInputStream(file.uri)?.use { input ->
                local.outputStream().use { input.copyTo(it) }
            } ?: return null
            local
        } catch (e: Exception) {
            local.delete()
            null
        }
    }

    override fun remove(path: String) {
        val file = resolve(path, createDirs = false) ?: return
        if (file.exists() && !file.delete()) throw IOException("无法删除 $path")
    }

    override fun endCycle() {
        cacheDir.deleteRecursively()
        dirCache.clear()
    }
}
