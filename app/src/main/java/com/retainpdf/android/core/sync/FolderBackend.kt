package com.retainpdf.android.core.sync

import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * 本机目录后端:先写临时名再改名,网盘客户端看不到写了一半的文件。
 * 与电脑版 folder.rs 一致。
 */
class FolderBackend(private val root: File) : SyncBackend {
    override fun describe(): String = root.absolutePath

    /**
     * Resolve only paths relative to the selected sync root.  All callers normally
     * pass engine-generated paths, but validating here also protects a local folder
     * when it contains malformed or malicious sync metadata.
     */
    private fun path(relative: String): File {
        require(isSafeRelativePath(relative)) { "invalid sync path: $relative" }
        return if (relative.isEmpty()) root else relative.split('/').fold(root) { acc, part -> File(acc, part) }
    }

    private fun isSafeRelativePath(relative: String): Boolean {
        if (relative.isEmpty() || relative.startsWith('/') || relative.startsWith('\\')) return relative.isEmpty()
        if (relative.length >= 2 && relative[0].isLetter() && relative[1] == ':') return false
        return relative.split('/').all { part ->
            part.isNotEmpty() && part != "." && part != ".." && !part.contains('\\') && !part.contains(':')
        }
    }

    override fun read(path: String): Fetched = try {
        Fetched.Bytes(path(path).readBytes())
    } catch (e: java.io.FileNotFoundException) {
        Fetched.Missing
    } catch (e: IOException) {
        if (!path(path).exists()) Fetched.Missing else throw e
    }

    override fun exists(path: String): Boolean = path(path).exists()

    override fun writeAtomic(path: String, bytes: ByteArray) {
        val target = path(path)
        target.parentFile?.mkdirs()
        val temp = tempPath(target)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) throw IOException("failed to rename into ${target.absolutePath}")
            }
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    override fun upload(path: String, source: File) {
        val target = path(path)
        target.parentFile?.mkdirs()
        val temp = tempPath(target)
        try {
            source.copyTo(temp, overwrite = true)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) throw IOException("failed to rename into ${target.absolutePath}")
            }
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    override fun list(dir: String): List<String> = path(dir).listFiles()?.map { it.name } ?: emptyList()

    override fun localCopy(path: String): File? = path(path).takeIf { it.isFile }

    override fun remove(path: String) {
        val file = path(path)
        if (file.exists() && !file.delete()) throw IOException("failed to remove ${file.absolutePath}")
    }

    companion object {
        private val random = SecureRandom()

        fun randomHex16(): String {
            val bytes = ByteArray(8)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun tempPath(target: File): File =
            File(target.parentFile, ".${target.name}.tmp-${randomHex16()}")
    }
}
