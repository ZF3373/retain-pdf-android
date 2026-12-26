package com.retainpdf.android.core.sync

import java.io.File

/** 后端读一个文件的结果。 */
sealed class Fetched {
    data class Bytes(val bytes: ByteArray) : Fetched()
    object Missing : Fetched()
    object Pending : Fetched()
}

/**
 * 「存文件」这一层:本机目录(网盘客户端同步的文件夹)或 WebDAV。
 * 路径相对同步文件夹的根,`/` 分隔、只有 ASCII。与电脑版 store.rs 的 Backend 一致。
 */
interface SyncBackend {
    fun describe(): String
    fun read(path: String): Fetched
    fun exists(path: String): Boolean
    fun writeAtomic(path: String, bytes: ByteArray)
    fun upload(path: String, source: File)
    fun list(dir: String): List<String>
    fun localCopy(path: String): File?
    fun remove(path: String)
    fun writeProbe(path: String, bytes: ByteArray) = writeAtomic(path, bytes)
    fun endCycle() {}
}
