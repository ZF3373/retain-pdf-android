package com.retainpdf.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AiSettings
import com.retainpdf.android.core.ai.AiModelList
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.CollectionRow
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.FavoriteRow
import com.retainpdf.android.data.GlossaryRow
import com.retainpdf.android.data.Library
import com.retainpdf.android.data.MessageRow
import com.retainpdf.android.sync.SyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class StreamingReply(val conversationId: String, val text: String = "", val questionSaved: Boolean = false)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val db = AppDatabase.get(app)
    val library = Library(db)
    val sync = SyncManager.get(app)
    val ai = AiChat(db)

    private val _books = MutableStateFlow<List<BookRow>>(emptyList())
    val books: StateFlow<List<BookRow>> = _books
    private val _collections = MutableStateFlow<List<CollectionRow>>(emptyList())
    val collections: StateFlow<List<CollectionRow>> = _collections
    private val _favorites = MutableStateFlow<List<FavoriteRow>>(emptyList())
    val favorites: StateFlow<List<FavoriteRow>> = _favorites
    private val _glossaries = MutableStateFlow<List<GlossaryRow>>(emptyList())
    val glossaries: StateFlow<List<GlossaryRow>> = _glossaries
    private val _conversations = MutableStateFlow<List<ConversationRow>>(emptyList())
    val conversations: StateFlow<List<ConversationRow>> = _conversations
    private val _aiSettings = MutableStateFlow(ai.settings())
    val aiSettings: StateFlow<AiSettings> = _aiSettings
    private val _reply = MutableStateFlow<StreamingReply?>(null)
    internal val reply: StateFlow<StreamingReply?> = _reply
    private var aiJob: Job? = null
    private val _aiTesting = MutableStateFlow(false)
    val aiTesting: StateFlow<Boolean> = _aiTesting
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing

    var searchQuery: String? = null
        private set
    var statusFilter: String? = null
        private set
    var collectionFilter: String? = null
        private set

    init {
        reload()
        viewModelScope.launch {
            sync.status.collect { status ->
                if (status.lastRun != null && !status.running) reload()
            }
        }
    }

    fun reload() {
        viewModelScope.launch(Dispatchers.IO) {
            _books.value = library.books(searchQuery, statusFilter, collectionFilter)
            _collections.value = library.collections()
            _favorites.value = library.favorites()
            _glossaries.value = library.glossaries()
            _conversations.value = library.conversations()
        }
    }

    fun toast(message: String) {
        _toast.value = message
    }

    fun clearToast() {
        _toast.value = null
    }

    fun updateSearch(query: String?) {
        searchQuery = query?.takeIf { it.isNotBlank() }
        reload()
    }

    fun updateStatusFilter(status: String?) {
        statusFilter = status
        reload()
    }

    fun updateCollectionFilter(collectionId: String?) {
        collectionFilter = collectionId
        reload()
    }

    fun importPdf(uri: Uri, filename: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _importing.value = true
            var pending: File? = null
            try {
                val context = getApplication<Application>()
                val temp = File.createTempFile("import-", ".pdf", context.cacheDir)
                pending = temp
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                } ?: throw IllegalStateException("无法读取所选文件")
                val pageCount = PdfDocumentHolder(temp).use { it.pageCount }
                val documentId = library.importPdf(temp, filename, pageCount)
                reload()
                _toast.value = "已导入《${library.book(documentId)?.title ?: filename}》,开启同步后其它设备可见"
            } catch (e: Exception) {
                _toast.value = "导入失败: ${e.message}"
            } finally {
                pending?.delete()
                _importing.value = false
            }
        }
    }

    fun deleteBook(documentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.deleteBook(documentId)
            reload()
            _toast.value = "已删除,同步后其它设备也会删除"
        }
    }

    fun updateTitle(documentId: String, title: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.updateTitle(documentId, title)
            reload()
        }
    }

    fun updateReadingStatus(documentId: String, status: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.updateReadingStatus(documentId, status)
            reload()
        }
    }

    fun touchOpened(documentId: String) {
        viewModelScope.launch(Dispatchers.IO) { library.touchOpened(documentId) }
    }

    fun createCollection(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.createCollection(name)
            reload()
        }
    }

    fun renameCollection(id: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.renameCollection(id, name)
            reload()
        }
    }

    fun deleteCollection(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.deleteCollection(id)
            if (collectionFilter == id) collectionFilter = null
            reload()
        }
    }

    fun setMembership(collectionId: String, documentId: String, member: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            library.setMembership(collectionId, documentId, member)
            reload()
        }
    }

    fun addFavorite(documentId: String, pageIdx: Int, pane: BookPane, quote: String, note: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                library.addFavorite(documentId, pageIdx, pane, quote, note)
                reload()
                _toast.value = "已收藏${pane.label}第 ${pageIdx + 1} 页的选段"
            } catch (e: Exception) {
                _toast.value = "收藏失败，${e.message}"
            }
        }
    }

    fun updateFavoriteNote(id: String, note: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.updateFavoriteNote(id, note)
            reload()
        }
    }

    fun deleteFavorite(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.deleteFavorite(id)
            reload()
        }
    }

    fun saveGlossary(id: String?, name: String, sourceLang: String, targetLang: String, enabled: Boolean, entries: List<com.retainpdf.android.data.GlossaryEntry>) {
        viewModelScope.launch(Dispatchers.IO) {
            library.saveGlossary(id, name, sourceLang, targetLang, enabled, entries)
            reload()
            _toast.value = "术语表已保存"
        }
    }

    fun deleteGlossary(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.deleteGlossary(id)
            reload()
        }
    }

    suspend fun messages(conversationId: String): List<MessageRow> =
        withContext(Dispatchers.IO) { library.messages(conversationId) }

    fun refreshAiSettings() {
        _aiSettings.value = ai.settings()
    }

    fun saveAiSettings(provider: String, baseUrl: String, model: String, protocol: String, apiKey: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            ai.saveSettings(provider, baseUrl, model, protocol, apiKey)
            refreshAiSettings()
            _toast.value = "AI 接口已保存(Key 只存本机,不参与同步)"
        }
    }

    fun testAiConnection(provider: String, baseUrl: String, model: String, protocol: String, apiKey: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            _aiTesting.value = true
            try {
                ai.saveSettings(provider, baseUrl, model, protocol, apiKey)
                refreshAiSettings()
                val latency = ai.probe()
                _toast.value = "AI 接口连接成功(${latency}ms)"
            } catch (e: Exception) {
                _toast.value = "AI 接口检测失败: ${e.message}"
            } finally {
                _aiTesting.value = false
            }
        }
    }

    /** 一键拉取模型:不动已存设置,用表单当前值 + 新填或已存的 Key。 */
    suspend fun fetchAiModels(provider: String, baseUrl: String, protocol: String, apiKey: String?): AiModelList =
        withContext(Dispatchers.IO) {
            try {
                ai.listModels(provider, baseUrl, protocol, apiKey)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                AiModelList(false, "接口地址或 API Key 格式不正确，请检查后再试。")
            } catch (_: Exception) {
                AiModelList(false, "拉取模型失败，请检查接口配置和网络连接。")
            }
        }

    /** 开新对话:全局或按书;返回对话编号。 */
    fun newConversation(documentId: String?, title: String, onOpen: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val id = ai.ensureMainConversation(documentId, title)
            _conversations.value = library.conversations()
            withContext(Dispatchers.Main) { onOpen(id) }
        }
    }

    fun askAi(conversationId: String, bookTitle: String?, question: String): Boolean {
        // 先占用发送状态，避免快速连点时启动两个请求。流式文本只属于发起请求的对话。
        val request = StreamingReply(conversationId)
        if (!_reply.compareAndSet(null, request)) return false
        aiJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val saved = request.copy(questionSaved = true)
                val text = StringBuilder()
                ai.ask(conversationId, bookTitle, question, onQuestionSaved = { _reply.value = saved }) { delta ->
                    _reply.value = saved.copy(text = text.append(delta).toString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toast.value = "AI 回答失败: ${e.message}"
            } finally {
                _reply.value = null
                aiJob = null
                _conversations.value = library.conversations()
            }
        }
        return true
    }

    /** 停止当前流式回答，保留已经发送的问题，方便用户修改后继续问。 */
    fun stopAi() {
        if (_reply.value == null) return
        aiJob?.cancel()
        _toast.value = "已停止生成"
    }

    fun deleteConversation(conversationId: String) {
        if (_reply.value?.conversationId == conversationId) {
            toast("请等当前回答完成后再删除对话")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            ai.deleteConversation(conversationId)
            _conversations.value = library.conversations()
            _toast.value = "对话已删除,同步后其它设备也会删除"
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            val report = sync.runOnce()
            if (report != null) {
                _toast.value = "同步完成: 发出 ${report.exported},收到 ${report.applied}" +
                    if (report.pending > 0) ",等待 ${report.pending}" else ""
                reload()
            } else {
                _toast.value = sync.status.value.lastError ?: "同步未执行"
            }
        }
    }

    suspend fun translatedPdf(documentId: String): Pair<String, File>? = withContext(Dispatchers.IO) {
        val jobs = library.translatedJobs(documentId)
        for (job in jobs) {
            val file = library.translatedPdf(job.jobId)
            if (file != null) return@withContext job.jobId to file
        }
        null
    }
}
