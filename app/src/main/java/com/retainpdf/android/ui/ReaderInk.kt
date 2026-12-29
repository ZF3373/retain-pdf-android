package com.retainpdf.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.viewModelScope
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.InkEdit
import com.retainpdf.android.data.InkPage
import com.retainpdf.android.data.InkPoint
import com.retainpdf.android.data.InkStore
import com.retainpdf.android.data.InkStroke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 快速退出再打开同一页时，加载必须排在已提交的笔画之后。
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal val inkIo = Dispatchers.IO.limitedParallelism(1)

internal class ReaderInk(
    private val vm: AppViewModel,
    private val documentId: String,
    private val translationJob: String?,
    val tools: InkTools,
) {
    val enabled get() = tools.enabled
    var selection by mutableStateOf<InkSelection?>(null)
    var photo by mutableStateOf<PendingPhoto?>(null)
    // 仅在首指按住纸面期间有效。页面先处理缩放和平移，返回未用掉的纵向位移（屏幕像素）。
    var touchTransform: ((Float, Offset) -> Float)? = null

    fun clearTemporary() {
        selection = null
        photo = null
    }

    // 旋屏、切换栏位和翻页都会重建画布。只在本次阅读中保留最近操作的几页，
    // 避免整本书的笔迹和撤销栈一直占用内存。
    private val recent = mutableStateListOf<InkSheet>()
    // Pointer input can activate a page that is mounted beside the list's
    // first visible item. Keep this observable so the toolbar follows the
    // page that actually received the last gesture instead of a stale target.
    private var active by mutableStateOf<InkSheet?>(null)

    fun sheet(pane: BookPane, index: Int): InkSheet {
        val job = if (pane == BookPane.TRANSLATED) translationJob.orEmpty() else ""
        val page = InkPage(documentId, pane, job, index)
        return recent.firstOrNull { it.page == page } ?: InkSheet(page)
    }

    /**
     * Return the sheet controlled by the toolbar. The list can keep several
     * pages composed while the reader switches between source, translation,
     * and side-by-side modes, so layout visibility alone is ambiguous. The
     * reader's current page and mode identify the intended sheet.
     */
    fun target(page: Int, mode: ReaderMode, visible: IntRange): InkSheet? {
        val paneAllowed = when (mode) {
            ReaderMode.SOURCE -> setOf(BookPane.SOURCE)
            ReaderMode.TRANSLATED -> setOf(BookPane.TRANSLATED)
            ReaderMode.SIDE_BY_SIDE -> setOf(BookPane.SOURCE, BookPane.TRANSLATED)
        }
        fun InkSheet.available() = attached && history != null && this.page.pane in paneAllowed && this.page.index in visible
        return active?.takeIf { it.available() }
            ?: recent.lastOrNull { it.available() && it.page.index == page }
            ?: recent.lastOrNull { it.available() }
    }

    inner class InkSheet(val page: InkPage) {
        var attached by mutableStateOf(false)
        var history by mutableStateOf<InkHistory?>(null)
            private set

        /** 画布重新挂载时恢复为当前可操作页，确保已有笔迹能立即撤销或重做。 */
        fun attach() {
            select()
            attached = true
        }

        suspend fun load() {
            if (history != null) return
            try {
                val saved = withContext(inkIo) { vm.db.use { InkStore(it).load(page) } }
                history = InkHistory(saved, restore = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.toast("${page.pane.label}第 ${page.index + 1} 页笔迹读取失败，已暂停本页书写")
            }
        }

        fun select() {
            if (recent.lastOrNull() === this) return
            recent.remove(this)
            if (recent.size >= 8) recent.removeAt(0)
            recent.add(this)
        }

        fun activate() {
            active = this
            select()
        }

        fun commit(edit: InkEdit) {
            selection = null
            active = this
            history?.add(edit)?.let(::save)
        }

        fun undo() {
            selection = null
            active = this
            history?.undo()?.let(::save)
        }

        fun redo() {
            selection = null
            active = this
            history?.redo()?.let(::save)
        }

        // 页面离开组合后也要完成保存。失败后停止提交依赖该笔画的操作，再从数据库恢复。
        private var failed = false

        private fun save(edit: InkEdit) {
            select()
            vm.viewModelScope.launch(inkIo) {
                if (failed) return@launch
                try {
                    vm.db.use { InkStore(it).save(page, edit) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                    withContext(Dispatchers.Main) {
                        history = null
                        vm.toast("笔迹保存失败，已恢复到上次保存的内容")
                        load()
                    }
                    failed = false
                }
            }
        }
    }
}

internal class InkHistory(initial: List<InkStroke>, restore: Boolean = false) {
    var strokes by mutableStateOf(initial)
        private set
    private val past = ArrayDeque<InkEdit>()
    private val future = ArrayDeque<InkEdit>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    val nextSeq get() = (strokes.lastOrNull()?.seq ?: 0) + 1

    init {
        // 冷启动只知道仍在纸上的笔画，不能恢复上次会话的擦除和重做。
        if (restore) {
            initial.takeLast(64).forEach { past.addLast(InkEdit(listOf(it), erase = false)) }
            canUndo = past.isNotEmpty()
        }
    }

    fun add(edit: InkEdit): InkEdit {
        future.clear()
        if (past.size >= 64) past.removeFirst()
        past.addLast(edit)
        return applyEdit(edit)
    }

    fun undo(): InkEdit? {
        val edit = past.removeLastOrNull() ?: return null
        future.addLast(edit)
        return applyEdit(edit.reversed())
    }

    fun redo(): InkEdit? {
        val edit = future.removeLastOrNull() ?: return null
        past.addLast(edit)
        return applyEdit(edit)
    }

    private fun applyEdit(edit: InkEdit): InkEdit {
        strokes = edit.applyTo(strokes)
        canUndo = past.isNotEmpty()
        canRedo = future.isNotEmpty()
        return edit
    }
}

internal fun InkPoint.offset(size: IntSize) = Offset(x * size.width, y * size.height)

internal fun Offset.inkPoint(size: IntSize, pressure: Float): InkPoint =
    InkPoint((x / size.width).coerceIn(0f, 1f), (y / size.height).coerceIn(0f, 1f), pressure)

// 用页面像素计算距离，避免竖版和横版页面上橡皮擦的命中区域变成椭圆。
private fun Offset.distanceSquaredTo(a: Offset, b: Offset): Float {
    val line = b - a
    val lengthSquared = line.getDistanceSquared()
    if (lengthSquared == 0f) return (this - a).getDistanceSquared()
    val t = (((x - a.x) * line.x + (y - a.y) * line.y) / lengthSquared).coerceIn(0f, 1f)
    return (this - (a + line * t)).getDistanceSquared()
}

private fun side(a: Offset, b: Offset, point: Offset) =
    (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x)

/** 检查两次采样之间的整段橡皮路径，快速划过一样能擦掉细线和孤立的点。 */
internal fun InkStroke.hit(from: Offset, to: Offset, size: IntSize, radius: Float): Boolean {
    if (photo != null) return false
    var a = points.first().offset(size)
    for (point in points) {
        val b = point.offset(size)
        val reach = radius + width * size.width * point.pressure / 2f
        val squared = reach * reach
        if (a.distanceSquaredTo(from, to) <= squared || b.distanceSquaredTo(from, to) <= squared ||
            from.distanceSquaredTo(a, b) <= squared || to.distanceSquaredTo(a, b) <= squared ||
            (side(from, to, a) * side(from, to, b) < 0f && side(a, b, from) * side(a, b, to) < 0f)
        ) return true
        a = b
    }
    return false
}
