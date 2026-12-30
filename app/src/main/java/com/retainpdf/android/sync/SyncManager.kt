package com.retainpdf.android.sync

import android.content.Context
import android.net.Uri
import com.retainpdf.android.core.sync.GitHubBackend
import com.retainpdf.android.core.sync.PaperSource
import com.retainpdf.android.core.sync.PaperSyncException
import com.retainpdf.android.core.sync.SafBackend
import com.retainpdf.android.core.sync.SyncBackend
import com.retainpdf.android.core.sync.SyncEngine
import com.retainpdf.android.core.sync.SyncPeer
import com.retainpdf.android.core.sync.SyncReport
import com.retainpdf.android.core.sync.SyncStore
import com.retainpdf.android.core.sync.WebDavBackend
import com.retainpdf.android.core.sync.WebDavConfig
import com.retainpdf.android.core.sync.githubEndpoint
import com.retainpdf.android.core.sync.syncTarget
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.GitHubAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** 同步设置(存 sync_state,跟数据目录走;WebDAV 密码只写不读)。 */
data class SyncSettings(
    val enabled: Boolean = false,
    val transport: String = "folder",
    val folderUri: String? = null,
    val webdavUrl: String? = null,
    val webdavUsername: String? = null,
    val webdavHasPassword: Boolean = false,
    val deviceName: String = "",
    val intervalSeconds: Long = 60,
)

data class SyncStatus(
    val settings: SyncSettings = SyncSettings(),
    val running: Boolean = false,
    val lastRun: JSONObject? = null,
    val lastError: String? = null,
    val peers: List<SyncPeer> = emptyList(),
    val pendingTotal: Int = 0,
    val pendingReasons: List<String> = emptyList(),
    val deviceId: String = "",
)

/**
 * 同步服务:设置、后台每 60 秒一轮、立即同步。
 * 同一时间只跑一轮(Mutex);结果记进 sync_state 的 last_run。
 */
class SyncManager internal constructor(
    private val context: Context,
    private val githubApi: HttpUrl = githubEndpoint,
) {
    private val db = AppDatabase.get(context)
    private val github = GitHubAccount(context, forSync = true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runMutex = Mutex()
    private var loopJob: Job? = null
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status

    init {
        refreshStatus()
        if (settings().enabled) startLoop()
    }

    fun settings(): SyncSettings {
        val state = db.syncDb
        return SyncSettings(
            enabled = state.stateGet("enabled") == "1",
            transport = state.stateGet("transport") ?: "folder",
            folderUri = state.stateGet("folder"),
            webdavUrl = state.stateGet("webdav_url"),
            webdavUsername = state.stateGet("webdav_username"),
            webdavHasPassword = !state.stateGet("webdav_password").isNullOrEmpty(),
            deviceName = state.stateGet("device_name") ?: defaultDeviceName(),
        )
    }

    fun refreshStatus() {
        val settings = settings()
        val lastRun = db.syncDb.stateGet("last_run")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val pending = db.syncDb.pendingSummary(20)
        _status.value = _status.value.copy(
            settings = settings,
            lastRun = lastRun,
            pendingTotal = pending.first,
            pendingReasons = pending.second.map { "${kindLabel(it.kind)}: ${it.reason}" },
            deviceId = db.syncDb.stateGet("device_id") ?: "",
            peers = runCatching { peersFromState() }.getOrDefault(emptyList()),
        )
    }

    private fun peersFromState(): List<SyncPeer> {
        val raw = db.syncDb.stateGet("peers") ?: return emptyList()
        val arr = org.json.JSONArray(raw)
        return (0 until arr.length()).map { index ->
            val obj = arr.getJSONObject(index)
            SyncPeer(obj.getString("device_id"), obj.optString("name", ""), obj.optLong("segments_read", 0))
        }
    }

    private fun defaultDeviceName(): String = android.os.Build.MODEL ?: "Android 平板"

    /** 改设置。开启时必须已配好同步位置;校验全过才写。 */
    fun updateSettings(
        enabled: Boolean? = null,
        transport: String? = null,
        folderUri: String? = null,
        webdavUrl: String? = null,
        webdavUsername: String? = null,
        webdavPassword: String? = null,
        deviceName: String? = null,
    ): String? {
        val current = settings()
        val nextTransport = transport ?: current.transport
        if (nextTransport !in setOf("folder", "webdav", "github")) return "请选择同步方式"
        val nextFolder = folderUri ?: current.folderUri
        val nextUrl = (webdavUrl ?: current.webdavUrl)?.trim()
        val nextEnabled = enabled ?: current.enabled
        if (deviceName != null && deviceName.length > 64) return "设备名最多 64 个字"
        if (nextEnabled) {
            when (nextTransport) {
                "folder" -> if (nextFolder.isNullOrEmpty()) return "请先选择同步文件夹"
                "github" -> if (github.source() == null) return "请先验证并保存 GitHub 网盘设置"
                "webdav" -> {
                    if (nextUrl.isNullOrEmpty()) return "请填写 WebDAV 地址"
                    val error = checkWebdavUrl(nextUrl)
                    if (error != null) return error
                }
            }
        }
        val state = db.syncDb
        db.use {
            state.stateSet("enabled", if (nextEnabled) "1" else "0")
            state.stateSet("transport", nextTransport)
            if (folderUri != null) state.stateSet("folder", folderUri)
            if (webdavUrl != null) state.stateSet("webdav_url", webdavUrl.trim())
            if (webdavUsername != null) state.stateSet("webdav_username", webdavUsername.trim())
            if (webdavPassword != null && webdavPassword.isNotEmpty()) state.stateSet("webdav_password", webdavPassword)
            if (deviceName != null && deviceName.isNotBlank()) state.stateSet("device_name", deviceName.trim())
        }
        if (nextEnabled) startLoop() else stopLoop()
        refreshStatus()
        if (nextEnabled) scope.launch { runOnce() }
        return null
    }

    private fun checkWebdavUrl(url: String): String? {
        val parsed = try {
            java.net.URI(url)
        } catch (e: Exception) {
            return "WebDAV 地址不对,应当像 https://dav.jianguoyun.com/dav/RetainPDF"
        }
        if (parsed.scheme !in setOf("http", "https")) return "WebDAV 地址要以 http:// 或 https:// 开头"
        if (parsed.host.isNullOrEmpty()) return "WebDAV 地址缺少主机名"
        if (!parsed.userInfo.isNullOrEmpty()) return "账号密码请填在输入框里,不要写进地址"
        return null
    }

    internal fun githubSource() = github.source()

    private fun gitHubBackend(source: PaperSource, credential: String) =
        GitHubBackend(source, credential, File(db.dataRoot, "sync-work"), githubApi)

    /** 复用与同步相同的互斥锁，避免运行中的书库突然换到另一个仓库。 */
    internal suspend fun configureGitHub(
        source: PaperSource, token: String, deviceName: String, enable: Boolean,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        runMutex.withLock {
            try {
                if (deviceName.length > 64) return@withLock false to "设备名最多 64 个字"
                val target = source.syncTarget()
                val credential = token.trim().ifEmpty { github.tokenFor(target) }
                val backend = gitHubBackend(target, credential)
                val latency = probe(backend)
                if (!enable) return@withLock true to "读写测试通过（${latency}ms），未修改分支"
                ensureActive()
                github.save(target, credential)
                val error = updateSettings(enabled = true, transport = "github", deviceName = deviceName)
                if (error != null) return@withLock false to error
                true to "GitHub 网盘已开启"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false to ((e as? PaperSyncException)?.message ?: "无法验证 GitHub 网盘，请检查网络、仓库和分支")
            }
        }
    }

    internal suspend fun clearGitHub() = withContext(Dispatchers.IO) {
        runMutex.withLock {
            if (settings().transport == "github") updateSettings(enabled = false)
            github.clear()
        }
    }

    private fun backend(settings: SyncSettings): SyncBackend? {
        return when (settings.transport) {
            "github" -> {
                val source = github.source() ?: throw PaperSyncException("请重新保存 GitHub 网盘设置")
                gitHubBackend(source, github.tokenFor(source))
            }
            "webdav" -> {
                val url = settings.webdavUrl ?: return null
                WebDavBackend.create(
                    WebDavConfig(url, settings.webdavUsername ?: "", db.syncDb.stateGet("webdav_password") ?: ""),
                    File(db.dataRoot, "sync-work"),
                )
            }
            "folder" -> {
                val uri = settings.folderUri ?: return null
                SafBackend(context, Uri.parse(uri))
            }
            else -> null
        }
    }

    private fun probe(backend: SyncBackend): Long {
        val store = SyncStore(backend, File(db.dataRoot, "sync-work"))
        return try {
            store.probe()
        } finally {
            store.endCycle()
        }
    }

    /** 测试连接:读写删探针,不保存设置。 */
    suspend fun testConnection(
        transport: String, folderUri: String?, webdavUrl: String?, webdavUsername: String?, webdavPassword: String?,
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val backend: SyncBackend = when (transport) {
                "webdav" -> {
                    val url = webdavUrl?.trim() ?: settings().webdavUrl ?: return@withContext false to "请填写 WebDAV 地址"
                    checkWebdavUrl(url)?.let { return@withContext false to it }
                    val password = if (!webdavPassword.isNullOrEmpty()) webdavPassword
                    else db.syncDb.stateGet("webdav_password") ?: ""
                    WebDavBackend.forProbe(
                        WebDavConfig(url, webdavUsername ?: settings().webdavUsername ?: "", password),
                        File(db.dataRoot, "sync-work"),
                    )
                }
                "folder" -> {
                    val uri = folderUri ?: settings().folderUri ?: return@withContext false to "请先选择同步文件夹"
                    SafBackend(context, Uri.parse(uri))
                }
                else -> return@withContext false to "请选择同步方式"
            }
            true to "连接正常(${probe(backend)}ms)"
        } catch (e: Exception) {
            false to (e.message ?: e.toString())
        }
    }

    /** 立即同步一轮(已在跑就等它跑完再跑)。 */
    suspend fun runOnce(): SyncReport? = withContext(Dispatchers.IO) {
        runMutex.withLock {
            val settings = settings()
            if (!settings.enabled) {
                _status.value = _status.value.copy(lastError = "同步没有开启")
                return@withLock null
            }
            _status.value = _status.value.copy(running = true, lastError = null)
            val startedAt = Instant.now().toString()
            try {
                val backend = backend(settings) ?: run {
                    _status.value = _status.value.copy(running = false, lastError = "同步已开启,但还没有填写同步位置")
                    return@withLock null
                }
                val engine = SyncEngine(db.syncDb, db.dataRoot, backend, settings.deviceName)
                var peers = emptyList<SyncPeer>()
                val report = engine.runCycle { peers = engine.peers() }
                val lastRun = report.toJson()
                    .put("started_at", startedAt)
                    .put("finished_at", Instant.now().toString())
                    .put("ok", true)
                db.syncDb.stateSet("last_run", lastRun.toString())
                db.syncDb.stateSet(
                    "peers",
                    org.json.JSONArray().apply {
                        peers.forEach { peer ->
                            put(
                                JSONObject().put("device_id", peer.deviceId).put("name", peer.name)
                                    .put("segments_read", peer.segmentsRead),
                            )
                        }
                    }.toString(),
                )
                _status.value = _status.value.copy(
                    running = false, lastRun = lastRun, lastError = null, peers = peers,
                    pendingTotal = report.pending, deviceId = report.deviceId,
                )
                refreshStatus()
                report
            } catch (e: CancellationException) {
                // 取消是生命周期信号，不能把它记成同步失败后吞掉，否则退出页面时任务会继续占用资源。
                throw e
            } catch (e: Exception) {
                val lastRun = JSONObject()
                    .put("started_at", startedAt)
                    .put("finished_at", Instant.now().toString())
                    .put("ok", false)
                    .put("error", e.message ?: e.toString())
                db.syncDb.stateSet("last_run", lastRun.toString())
                _status.value = _status.value.copy(running = false, lastRun = lastRun, lastError = e.message ?: e.toString())
                null
            }
        }
    }

    fun startLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            while (isActive) {
                delay(60_000)
                if (settings().enabled) runOnce()
            }
        }
    }

    fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
    }

    companion object {
        @Volatile
        @Suppress("StaticFieldLeak") // The constructor always receives context.applicationContext.
        private var instance: SyncManager? = null

        fun get(context: Context): SyncManager =
            instance ?: synchronized(this) {
                instance ?: SyncManager(context.applicationContext).also { instance = it }
            }

        fun kindLabel(kind: String): String = when (kind) {
            "upload" -> "上传"
            "document" -> "书"
            "collection" -> "合集"
            "collection_member" -> "合集成员"
            "favorite" -> "收藏"
            "job" -> "任务"
            "glossary" -> "术语表"
            "asset" -> "截图"
            "conversation" -> "AI 对话"
            "calculation" -> "AI 计算"
            "operation" -> "AI 改文档"
            else -> kind
        }
    }
}
