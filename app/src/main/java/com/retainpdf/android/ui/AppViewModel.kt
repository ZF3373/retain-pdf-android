package com.retainpdf.android.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.retainpdf.android.data.AppDatabase
import com.retainpdf.android.data.AiChat
import com.retainpdf.android.data.AiAnswerSaved
import com.retainpdf.android.data.AddTermResult
import com.retainpdf.android.data.AiSettings
import com.retainpdf.android.core.ai.AiModelList
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.BookEdit
import com.retainpdf.android.data.BookHighlight
import com.retainpdf.android.data.BookHighlights
import com.retainpdf.android.data.BookNotes
import com.retainpdf.android.data.HighlightRect
import com.retainpdf.android.data.BookRow
import com.retainpdf.android.data.CollectionRow
import com.retainpdf.android.data.ConversationRow
import com.retainpdf.android.data.FavoriteRow
import com.retainpdf.android.data.GlossaryRow
import com.retainpdf.android.data.GlossaryEntry
import com.retainpdf.android.data.Library
import com.retainpdf.android.data.MessageRow
import com.retainpdf.android.data.readingExcerpts
import com.retainpdf.android.data.writeReadingMarkdown
import com.retainpdf.android.data.TranslationPdf
import com.retainpdf.android.sync.SyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class StreamingReply(
    val conversationId: String, val text: String = "", val questionSaved: Boolean = false,
    val requestId: Any = Any(),
)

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
    private val _highlightRevision = MutableStateFlow(0L)
    internal val highlightRevision: StateFlow<Long> = _highlightRevision
    val favorites: StateFlow<List<FavoriteRow>> = _favorites
    internal var exportingMarkdown by mutableStateOf(false)
        private set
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
    private val _localImport = MutableStateFlow<LocalImport?>(null)
    internal val localImport: StateFlow<LocalImport?> = _localImport

    // 连续两次筛选可能得到同一份书单（尤其是空列表），筛选控件仍需刷新。
    var searchQuery by mutableStateOf<String?>(null)
        private set
    var statusFilter by mutableStateOf<String?>(null)
        private set
    var collectionFilter by mutableStateOf<String?>(null)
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

    /** 外部“打开方式”保持单文件提示，不打断正在查看的批量报告。 */
    fun importPdf(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = getApplication<Application>().importLocalPdf(library, uri)
            if (file.outcome == ImportOutcome.ADDED) reload()
            toast(when (file.outcome) {
                ImportOutcome.ADDED -> "已导入《${file.name}》"
                ImportOutcome.DUPLICATE -> "书架已有《${file.name}》的相同内容"
                ImportOutcome.FAILED -> "导入失败，${file.error}"
            })
        }
    }

    internal fun importPdfs(uris: List<Uri>) {
        if (uris.isEmpty() || _localImport.value != null) return
        runImport(uris, emptyList())
    }

    internal fun retryFailedImports() {
        val report = _localImport.value as? LocalImport.Complete ?: return
        if (report.failures.isEmpty()) return
        runImport(report.failures.map { it.uri }, report.files.filter { it.outcome != ImportOutcome.FAILED })
    }

    private fun runImport(uris: List<Uri>, retained: List<LocalPdfResult>) {
        _localImport.value = LocalImport.Running(1, uris.size)
        viewModelScope.launch {
            val context = getApplication<Application>()
            val results = uris.mapIndexed { index, uri ->
                _localImport.value = LocalImport.Running(index + 1, uris.size)
                withContext(Dispatchers.IO) { context.importLocalPdf(library, uri) }
            }
            if (results.any { it.outcome == ImportOutcome.ADDED }) reload()
            _localImport.value = LocalImport.Complete(retained + results)
        }
    }

    internal fun dismissImport() {
        if (_localImport.value is LocalImport.Complete) _localImport.value = null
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

    internal fun editBooks(ids: Set<String>, edit: BookEdit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                library.editBooks(ids, edit)
                if (ids.size > 1) toast("已处理 ${ids.size} 本书")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("未能保存，请检查书籍和合集是否仍在书库中")
            }
            reload()
        }
    }

    fun updateReadingStatus(documentId: String, status: String) =
        editBooks(setOf(documentId), BookEdit.Status(status))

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

    fun setMembership(collectionId: String, documentId: String, member: Boolean) =
        editBooks(setOf(documentId), BookEdit.Membership(collectionId, member))

    internal fun addSourceHighlight(documentId: String, page: Int, quote: String, lines: List<androidx.compose.ui.geometry.Rect>) {
        changeHighlight {
            val rects = lines.map { HighlightRect(it.left, it.top, it.width, it.height) }
            if (it.addSource(documentId, page, quote, rects, library.buildId(), library.nowIso()))
                "已高亮原文第 ${page + 1} 页" else "这段文字已高亮"
        }
    }

    internal fun removeSourceHighlight(documentId: String, mark: BookHighlight) {
        changeHighlight {
            it.removeSource(documentId, mark, library.nowIso())
            "已移除高亮"
        }
    }

    private fun changeHighlight(block: (BookHighlights) -> String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val message = db.use { block(BookHighlights(it)) }
                _highlightRevision.update { it + 1 }
                toast(message)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("高亮未能保存，请重试")
            }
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

    internal fun exportMarkdown(documentId: String, destination: Uri) {
        if (exportingMarkdown) return
        exportingMarkdown = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // 文件选择期间可能发生同步。按原书 ID 重新读取，避免导出过期列表或截短的预览。
                    val (title, entries) = db.use { sql ->
                        val book = checkNotNull(library.book(documentId))
                        val favorites = BookNotes(sql).list(documentId)
                        val highlights = BookHighlights(sql).list(documentId, db.dataRoot, null, fullQuotes = true)
                        book.title.ifBlank { book.sourceFilename } to readingExcerpts(favorites, highlights)
                    }
                    check(entries.isNotEmpty())
                    val resolver = getApplication<Application>().contentResolver
                    checkNotNull(resolver.openOutputStream(destination, "wt")).bufferedWriter(Charsets.UTF_8).use {
                        it.writeReadingMarkdown(title, entries)
                    }
                }
                toast("Markdown 已保存")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("导出失败，请检查本书摘录和保存位置后重试")
            } finally {
                exportingMarkdown = false
            }
        }
    }

    internal suspend fun editFavorite(target: FavoriteRow, body: String, important: Boolean) =
        changeFavorite { edit(target, body, important, library.nowIso()) }

    internal suspend fun deleteFavorite(target: FavoriteRow) =
        changeFavorite { trash(target, library.nowIso()) }

    private suspend fun changeFavorite(write: BookNotes.() -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val changed = db.use { BookNotes(it).write() }
            _favorites.value = library.favorites()
            changed
        }

    fun saveGlossary(id: String?, name: String, sourceLang: String, targetLang: String, enabled: Boolean, entries: List<GlossaryEntry>) {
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

    internal suspend fun addGlossaryEntry(glossaryId: String, entry: GlossaryEntry) =
        withContext(Dispatchers.IO) {
            val result = library.addGlossaryEntry(glossaryId, entry)
            _glossaries.value = library.glossaries()
            if (result == AddTermResult.ADDED) toast("术语已加入术语表")
            result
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
        viewModelScope.launch {
            onOpen(mainConversation(documentId, title))
        }
    }

    internal suspend fun mainConversation(documentId: String?, title: String): String = withContext(Dispatchers.IO) {
        val id = ai.ensureMainConversation(documentId, title)
        _conversations.value = library.conversations()
        id
    }

    internal fun askAi(
        conversationId: String, documentId: String?, question: String, imagePng: ByteArray? = null,
        includePaper: Boolean = false, reader: ReaderPaper? = null,
        reviewed: ReviewedQuestion? = null,
    ): Boolean {
        val preview = reviewed?.preview
        require(preview == null || (preview.documentId == documentId && preview.question() == question))
        // 先占用发送状态，避免快速连点时启动两个请求。流式文本只属于发起请求的对话。
        val request = StreamingReply(conversationId)
        if (!_reply.compareAndSet(null, request)) return false
        fun publish(next: StreamingReply) {
            _reply.update { if (it?.requestId === request.requestId) next else it }
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val saved = request.copy(questionSaved = true)
                val text = StringBuilder()
                withContext(Dispatchers.IO) {
                    val answer = ai.ask(conversationId, documentId, question, imagePng,
                        readPages = if (includePaper && documentId != null) ({ paperPages(documentId, reader) }) else null,
                        reviewedContext = reviewed?.let { requestData ->
                            suspend {
                                check(requestData.preview.isCurrent(this@AppViewModel, requestData.pdf)) {
                                    "文件已变化，请重新打开文档。"
                                }
                                requestData.preview.context()
                            }
                        },
                        onQuestionSaved = { publish(saved) },
                    ) { delta ->
                        publish(saved.copy(text = text.append(delta).toString()))
                    }
                    if (reviewed != null) saveReviewedAnswer(conversationId, reviewed, answer)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toast.value = "AI 回答失败: ${e.message}"
            } finally {
                // 已停止的请求不能覆盖紧接着发送的下一轮，即使两次都在同一对话。
                if (_reply.value?.requestId === request.requestId) {
                    aiJob = null
                    _reply.value = null
                    _conversations.value = withContext(Dispatchers.IO) { library.conversations() }
                }
            }
        }
        aiJob = job
        job.start()
        return true
    }

    /** 回答已经提交。缓存或笔记写入失败时，不能再创建一个失败回答或撤销成功的问题。 */
    private suspend fun saveReviewedAnswer(id: String, request: ReviewedQuestion, answer: AiAnswerSaved) {
        val preview = request.preview
        val snapshot = preview.snapshot(id, answer)
        val cached = runCatching { db.citations.save(snapshot) }.isSuccess
        var notice = if (cached) "" else "本机摘录缓存失败，无法核对引用。"
        if (request.saveNote) {
            notice += try {
                when {
                    !isReadingNote(answer.text) -> "回答未包含完整的五部分，未保存笔记。"
                    !preview.isCurrent(this, request.pdf) -> "文件已变化，未保存笔记。"
                    else -> {
                        val pages = preview.passages.map { it.page }.distinct().sorted()
                        library.addFavorite(preview.documentId, preview.passages.first().page - 1, preview.pane,
                            "精读笔记 · ${preview.pane.label}第 ${pages.joinToString("、")} 页", answer.text)
                        reload()
                        "已保存精读笔记"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "笔记保存失败，回答已保留在对话中。"
            }
        }
        if (notice.isNotEmpty()) toast(notice)
    }

    /** 停止当前流式回答，保留已经发送的问题，方便用户修改后继续问。 */
    fun stopAi() {
        if (_reply.value == null) return
        aiJob?.cancel()
        aiJob = null
        _reply.value = null
        viewModelScope.launch(Dispatchers.IO) { _conversations.value = library.conversations() }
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

    internal suspend fun translatedPdf(documentId: String): TranslationPdf? = withContext(Dispatchers.IO) {
        val jobs = library.translatedJobs(documentId)
        for (job in jobs) {
            library.translationOutput(job.jobId)?.let { return@withContext it }
        }
        null
    }
}
