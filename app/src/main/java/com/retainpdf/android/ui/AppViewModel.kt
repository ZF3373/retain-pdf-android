package com.retainpdf.android.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AiSettings
import com.retainpdf.android.core.ai.AiModelList
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.CollectionRow
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.FavoriteRow
import com.retainpdf.android.data.GlossaryRow
import com.retainpdf.android.data.Library
import com.retainpdf.android.data.MessageRow
import com.retainpdf.android.sync.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    private val _chatMessages = MutableStateFlow<List<MessageRow>>(emptyList())
    val chatMessages: StateFlow<List<MessageRow>> = _chatMessages
    private val _chatStreaming = MutableStateFlow<String?>(null)
    val chatStreaming: StateFlow<String?> = _chatStreaming
    private val _chatBusy = MutableStateFlow(false)
    val chatBusy: StateFlow<Boolean> = _chatBusy
    private val _aiTesting = MutableStateFlow(false)
    val aiTesting: StateFlow<Boolean> = _aiTesting
    private val _aiFetchingModels = MutableStateFlow(false)
    val aiFetchingModels: StateFlow<Boolean> = _aiFetchingModels
    private val _aiModelList = MutableStateFlow<AiModelList?>(null)
    val aiModelList: StateFlow<AiModelList?> = _aiModelList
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
            try {
                val context = getApplication<Application>()
                val temp = File(context.cacheDir, "import-${System.currentTimeMillis()}.pdf")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                } ?: throw IllegalStateException("无法读取所选文件")
                val pageCount = try {
                    com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
                    com.tom_roush.pdfbox.pdmodel.PDDocument.load(temp).use { it.numberOfPages }
                } catch (e: Exception) {
                    0
                }
                val documentId = library.importPdf(temp, filename, pageCount)
                temp.delete()
                reload()
                _toast.value = "已导入《${library.book(documentId)?.title ?: filename}》,开启同步后其它设备可见"
            } catch (e: Exception) {
                _toast.value = "导入失败: ${e.message}"
            } finally {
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

    fun addFavorite(documentId: String, pageIdx: Int, quote: String, note: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.addFavorite(documentId, pageIdx, quote, note)
            reload()
            _toast.value = "已收藏第 ${pageIdx + 1} 页的选段"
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

    fun messages(conversationId: String): List<MessageRow> = library.messages(conversationId)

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
    fun fetchAiModels(provider: String, baseUrl: String, protocol: String, apiKey: String?) {
        if (_aiFetchingModels.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _aiFetchingModels.value = true
            try {
                val result = ai.listModels(provider, baseUrl, protocol, apiKey)
                _aiModelList.value = result
                if (!result.ok) _toast.value = result.summary
            } catch (e: Exception) {
                _toast.value = "拉取模型失败: ${e.message}"
            } finally {
                _aiFetchingModels.value = false
            }
        }
    }

    fun dismissAiModels() {
        _aiModelList.value = null
    }

    fun loadChat(conversationId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _chatMessages.value = library.messages(conversationId)
        }
    }

    /** 开新对话:全局或按书;返回对话编号。 */
    fun newConversation(documentId: String?, title: String, onOpen: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val id = ai.ensureMainConversation(documentId, title)
            _conversations.value = library.conversations()
            onOpen(id)
        }
    }

    fun askAi(conversationId: String, bookTitle: String?, question: String) {
        if (_chatBusy.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _chatBusy.value = true
            _chatStreaming.value = ""
            try {
                _chatMessages.value = library.messages(conversationId)
                ai.ask(conversationId, bookTitle, question) { delta ->
                    _chatStreaming.value = (_chatStreaming.value ?: "") + delta
                }
            } catch (e: Exception) {
                _toast.value = "AI 回答失败: ${e.message}"
            } finally {
                _chatStreaming.value = null
                _chatBusy.value = false
                _chatMessages.value = library.messages(conversationId)
                _conversations.value = library.conversations()
            }
        }
    }

    fun deleteConversation(conversationId: String) {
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

    suspend fun sourcePdf(documentId: String): File? = withContext(Dispatchers.IO) {
        library.book(documentId)?.let { library.sourcePdf(it) }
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
