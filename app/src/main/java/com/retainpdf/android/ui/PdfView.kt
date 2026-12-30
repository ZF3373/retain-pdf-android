package com.retainpdf.android.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.StructStat
import android.view.ViewConfiguration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookHighlight
import com.retainpdf.android.data.BookPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class RenderedPage(val bitmap: Bitmap, val widthPt: Int)

/** 单个渲染器只能同时打开一页。文件的打开、渲染和关闭都在 IO 线程完成。 */
internal class PdfDocumentHolder(val file: File) : AutoCloseable {
    private val descriptor: ParcelFileDescriptor
    private val openedFile: StructStat?
    private val renderer: PdfRenderer
    val pageCount: Int
    val aspectRatio: Float

    init {
        descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        openedFile = try { Os.fstat(descriptor.fileDescriptor) } catch (_: ErrnoException) { null }
        renderer = try {
            PdfRenderer(descriptor)
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
        try {
            pageCount = renderer.pageCount
            require(pageCount > 0) { "PDF 没有可读页面" }
            aspectRatio = renderer.openPage(0).use { it.width.toFloat() / it.height }
        } catch (e: Exception) {
            try {
                renderer.close()
            } finally {
                descriptor.close()
            }
            throw e
        }
    }

    // 同步用临时文件替换同名 PDF，渲染器仍持有原文件。无法核实时只保留列表摘录。
    fun matchesDiskFile(): Boolean {
        val opened = openedFile ?: return false
        val disk = try { Os.stat(file.absolutePath) } catch (_: ErrnoException) { return false }
        return opened.st_dev == disk.st_dev && opened.st_ino == disk.st_ino &&
            opened.st_size == disk.st_size && opened.st_mtime == disk.st_mtime &&
            (android.os.Build.VERSION.SDK_INT < 27 ||
                (opened.st_mtim == disk.st_mtim && opened.st_ctim == disk.st_ctim))
    }

    suspend fun render(pageIndex: Int, widthPx: Int, thumbnail: Boolean = false): RenderedPage = withContext(Dispatchers.IO) {
        synchronized(renderer) {
            ensureActive()
            renderer.openPage(pageIndex).use { page ->
                val size = renderSize(page.width, page.height, widthPx, if (thumbnail) 384 else 4096)
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                RenderedPage(bitmap, page.width)
            }
        }
    }

    suspend fun renderSelection(selection: PdfSelection): Bitmap = withContext(Dispatchers.IO) {
        synchronized(renderer) {
            ensureActive()
            renderer.openPage(selection.page).use { page ->
                val area = selection.rect.pageBounds(page.width.toFloat(), page.height.toFloat())
                val size = regionSize(area.width, area.height)
                val matrix = Matrix().apply {
                    setRectToRect(RectF(area.left, area.top, area.right, area.bottom),
                        RectF(0f, 0f, size.width.toFloat(), size.height.toFloat()), Matrix.ScaleToFit.FILL)
                }
                // 直接从 PDF 渲染，不包含屏幕上的笔迹、插图和其它窗口。
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
    }

    override fun close() = synchronized(renderer) {
        try {
            renderer.close()
        } finally {
            // PdfRenderer 不拥有调用方传入的 ParcelFileDescriptor。
            descriptor.close()
        }
    }
}

// 长图页同样受像素总量和单边上限约束，避免按固定宽度分配超大位图。
internal fun renderSize(width: Int, height: Int, viewportWidth: Int, maxSide: Int = 4096): IntSize {
    require(width > 0 && height > 0)
    val scale = minOf(
        viewportWidth * 1.25 / width,
        maxSide.toDouble() / maxOf(width, height),
        sqrt(4_000_000.0 / (width.toDouble() * height)),
    )
    return IntSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

// 只跟踪交给列表的距离，不把页内平移或抬起一指时的中心点跳变计入速度。
private class InkDrag(start: Long) {
    private val tracker = VelocityTracker().apply { addPosition(start, Offset.Zero) }
    private var distance = 0f
    private var lastMove = start
    val deltas = Channel<Float>(Channel.UNLIMITED)
    var velocity = 0f
        private set

    fun move(time: Long, delta: Float) {
        distance += delta
        tracker.addPosition(time, Offset(0f, distance))
        if (delta != 0f) {
            lastMove = time
            deltas.trySend(delta)
        }
    }

    fun release(time: Long, config: ViewConfiguration, slop: Float) {
        // 按住再松手，或一指离开后另一指停留，都应停在当前位置。
        if (time - lastMove > 60L || abs(distance) < slop) return
        val speed = tracker.calculateVelocity().y
        val limit = config.scaledMaximumFlingVelocity.toFloat()
        if (abs(speed) >= config.scaledMinimumFlingVelocity) velocity = speed.coerceIn(-limit, limit)
    }
}

// 单指书写已经消费了按下事件，LazyColumn 无法中途接手。用列表坐标跟踪双指，
// 即使两指跨栏、跨页或起手页滚出视窗，仍是同一次滚动。
private fun Modifier.inkNavigation(
    ink: ReaderInk, state: LazyListState, fling: FlingBehavior, config: ViewConfiguration,
): Modifier {
    if (!ink.enabled || ink.tools.stylusOnly) return this
    return pointerInput(ink, state, fling, config) {
        coroutineScope {
            var motion: Job? = null
            awaitEachGesture {
                var penInGesture = false
                var stopping = false
                var scroll: InkDrag? = null
                var pendingZoom = 1f
                var zooming = false
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (scroll == null && motion?.isActive == true && event.changes.any { it.pressed && !it.previousPressed }) {
                            // 轻触停止惯性，避免在停下的位置留下墨点。笔尖仍可以直接书写。
                            motion?.cancel()
                            stopping = true
                        }
                        if (event.changes.any { it.type.pen }) penInGesture = true
                        if (penInGesture) continue
                        val time = event.changes.first().uptimeMillis
                        if (scroll == null) {
                            if (event.changes.count { it.pressed && it.type.touchLike } < 2) {
                                if (stopping) event.changes.forEach { it.consume() }
                                continue
                            }
                            val drag = InkDrag(time)
                            scroll = drag
                            motion = launch {
                                state.scroll(MutatePriority.UserInput) {
                                    for (delta in drag.deltas) scrollBy(delta)
                                }
                                if (drag.velocity != 0f) state.scroll {
                                    with(fling) { performFling(drag.velocity) }
                                }
                            }
                        }
                        if (event.changes.count { it.pressed && it.previousPressed } >= 2) {
                            // 平行滑动时忽略指距微小变化，捏合超过阈值后补回初始缩放量。
                            pendingZoom *= event.calculateZoom()
                            if (abs(1f - pendingZoom) * event.calculateCentroidSize() > viewConfiguration.touchSlop) {
                                zooming = true
                            }
                            val pan = event.calculatePan()
                            val remaining = ink.touchTransform?.invoke(if (zooming) pendingZoom else 1f, pan) ?: pan.y
                            if (zooming) pendingZoom = 1f
                            scroll.move(time, -remaining)
                        }
                        if (!zooming && event.changes.none { it.pressed }) {
                            scroll.release(time, config, viewConfiguration.touchSlop)
                        }
                        // 一根手指先离开时，剩下的手指也不能重新落笔。
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally {
                    scroll?.deltas?.close()
                }
            }
        }
    }
}

private fun Modifier.followPage(state: LazyListState, page: Int, alignment: Float): Modifier {
    return layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        layout(child.width, child.height) {
            val info = state.layoutInfo
            val row = info.visibleItemsInfo.firstOrNull { it.index == page }
            val top = if (row == null) 0 else pairedPageTop(
                child.height, row.size, info.viewportStartOffset - row.offset, info.viewportEndOffset - row.offset, alignment,
            )
            child.placeRelative(0, top)
        }
    }
}

/** 点到短页边缘时，长页的对应位置可能在视窗外，此时把两处一起带回视窗。 */
private suspend fun LazyListState.revealPair(page: Int, viewport: PageViewport, tap: PageViewport.Tap, pair: ParagraphPair?) {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index == page } ?: return
    if (pair != null) viewport.reveal(pair, info.viewportSize.height.toFloat() / row.size)
    fun position(pane: BookPane, y: Float?) = row.offset +
        (viewport.screenY(y ?: tap.point.y) + viewport.alignment(pane)) * row.size
    val first = minOf(position(BookPane.SOURCE, pair?.source?.box?.top),
        position(BookPane.TRANSLATED, pair?.translated?.box?.top))
    val last = maxOf(position(BookPane.SOURCE, pair?.source?.box?.bottom),
        position(BookPane.TRANSLATED, pair?.translated?.box?.bottom))
    val margin = info.viewportSize.height * 0.04f
    if (first < info.viewportStartOffset + margin || last > info.viewportEndOffset - margin) {
        val target = (first + last) / 2f
        animateScrollBy(target - (info.viewportStartOffset + info.viewportEndOffset) / 2f)
    }
}

/** 同一行的两份 PDF 共用一个视口，笔迹及选区仍归各自文件和页码。 */
@Composable
internal fun PdfPages(
    source: PdfDocumentHolder?,
    translated: PdfDocumentHolder?,
    state: LazyListState,
    ink: ReaderInk,
    highlights: ReaderHighlights?,
    search: ReaderSearch,
    jumpId: Int,
    selecting: Boolean,
    onSelection: (PdfSelection) -> Unit,
    onLink: (ReaderPosition) -> Unit,
    onParagraph: (ParagraphTarget, ParagraphAction) -> Unit,
    modifier: Modifier = Modifier,
    onPageReady: ((BookPane, Int) -> Unit)? = null,
) {
    val total = maxOf(source?.pageCount ?: 0, translated?.pageCount ?: 0)
    val skin = LocalRetainColors.current
    val navigate by rememberUpdatedState(onLink)
    var focused by remember(source, translated, state) { mutableStateOf<PageViewport?>(null) }
    var container by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BoxWithConstraints(modifier.onGloballyPositioned { container = it }
        .background(skin.bg)) {
        val viewportHeight = maxHeight
        val gap = 8.dp
        val columns = if (source != null && translated != null) 2 else 1
        val width = ((constraints.maxWidth - with(LocalDensity.current) { gap.roundToPx() } * (columns + 1)) / columns).coerceAtLeast(1)
        val fling = ScrollableDefaults.flingBehavior()
        LazyColumn(
            modifier = Modifier.fillMaxSize().inkNavigation(ink, state, fling, ViewConfiguration.get(LocalContext.current)),
            flingBehavior = fling,
            userScrollEnabled = !selecting,
            state = state,
            contentPadding = PaddingValues(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            items(total) { page ->
                val viewport = remember(source, translated, page, jumpId) { PageViewport() }
                DisposableEffect(viewport) {
                    onDispose { if (focused === viewport) focused = null }
                }
                val link = state.takeIf { page < (source?.pageCount ?: 0) && page < (translated?.pageCount ?: 0) }
                var paragraphs by remember(viewport) { mutableStateOf<ParagraphMap?>(null) }
                val links = remember(viewport) { mutableMapOf<BookPane, List<PdfLink>>() }
                LaunchedEffect(viewport.tap, selecting, ink.enabled, state) {
                    val tap = viewport.tap ?: return@LaunchedEffect
                    if (selecting || ink.enabled) {
                        viewport.clearFocus()
                        return@LaunchedEffect
                    }
                    // 仅首次点按该页时读取内部链接。若没有命中，对照栏继续执行段落匹配。
                    val holder = if (tap.pane == BookPane.SOURCE) source else translated
                    val targets = links[tap.pane] ?: try {
                        holder?.readLinks(page).orEmpty().also { links[tap.pane] = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { emptyList() }
                    if (viewport.tap !== tap) return@LaunchedEffect
                    if (state.isScrollInProgress) {
                        viewport.clearFocus()
                        return@LaunchedEffect
                    }
                    val target = targets.firstOrNull { tap.point in it }
                    if (target != null) {
                        viewport.clearFocus()
                        navigate(target.target)
                        return@LaunchedEffect
                    }
                    if (link == null || source == null || translated == null) {
                        viewport.clearFocus()
                        return@LaunchedEffect
                    }
                    if (focused !== viewport) focused?.clearFocus()
                    focused = viewport
                    val map = paragraphs ?: try {
                        paragraphMap(source.file, translated.file, page).also { paragraphs = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { null }
                    if (viewport.tap !== tap) return@LaunchedEffect
                    if (state.isScrollInProgress) {
                        viewport.clearFocus()
                        return@LaunchedEffect
                    }
                    val pair = map?.at(tap.pane, tap.point)
                    try {
                        link.revealPair(page, viewport, tap, pair)
                        delay(if (pair == null) 3500L else 7000L)
                    } finally {
                        if (viewport.tap === tap && viewport.menu == null) viewport.clearFocus()
                    }
                }
                val left = viewport.alignment(BookPane.SOURCE)
                val right = viewport.alignment(BookPane.TRANSLATED)
                // 临时移动的页面不能覆盖相邻行。最后一页即使比视窗短，也能滚动到顶。
                val clip = if (left != 0f || right != 0f) Modifier.clipToBounds() else Modifier
                Row(
                    Modifier.fillMaxWidth().then(clip).then(
                        if (page == total - 1) Modifier.heightIn(min = (viewportHeight - gap * 2).coerceAtLeast(0.dp))
                        else Modifier,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    val column = Modifier.weight(1f)
                    fun slot(holder: PdfDocumentHolder, alignment: Float) = when {
                        link != null || page >= holder.pageCount -> column.followPage(state, page, alignment)
                        else -> column
                    }
                    if (source != null) {
                        PdfPage(source, BookPane.SOURCE, page, width, ink, slot(source, left), onPageReady,
                            selecting, onSelection, viewport, link, highlights, search)
                    }
                    if (translated != null) {
                        PdfPage(translated, BookPane.TRANSLATED, page, width, ink, slot(translated, right), onPageReady,
                            selecting, onSelection, viewport, link, highlights, search)
                    }
                }
            }
        }
        val viewport = focused
        val menu = viewport?.menu
        if (menu == null && viewport?.highlight != null && !selecting && !ink.enabled) {
            Text("再点高亮文字打开菜单", color = skin.ink,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                    .background(skin.paper.copy(alpha = 0.95f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 6.dp))
        }
        if (viewport != null && menu != null && !selecting && !ink.enabled) {
            ParagraphMenu(menu, container?.localToRoot(Offset.Zero) ?: Offset.Zero,
                onDismiss = viewport::clearFocus,
                onAction = { target, action ->
                    viewport.clearFocus()
                    onParagraph(target, action)
                })
        }
    }
}

@Composable
private fun PdfPage(
    holder: PdfDocumentHolder, pane: BookPane, page: Int, width: Int, ink: ReaderInk, modifier: Modifier,
    onPageReady: ((BookPane, Int) -> Unit)?,
    selecting: Boolean, onSelection: (PdfSelection) -> Unit,
    viewport: PageViewport, link: LazyListState?, highlights: ReaderHighlights?, search: ReaderSearch,
) {
    val skin = LocalRetainColors.current
    val label = pane.label
    if (page >= holder.pageCount) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
            Text("${label}共 ${holder.pageCount} 页，本页无对应内容", color = skin.muted)
        }
        return
    }
    // 栏宽改变时继续展示当前页，避免在新位图就绪前按首页比例把长页压扁并跳到后续页。
    var bitmap by remember(holder, page) { mutableStateOf<RenderedPage?>(null) }
    var failed by remember(holder, page, width) { mutableStateOf(false) }
    LaunchedEffect(holder, page, width) {
        try {
            bitmap = holder.render(page, width)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val image = bitmap
    val ratio = if (image == null) holder.aspectRatio else image.bitmap.width.toFloat() / image.bitmap.height
    val ready = if (onPageReady != null && (image != null || failed)) {
        Modifier.onGloballyPositioned { onPageReady(pane, page) }
    } else Modifier
    Box(
        modifier.aspectRatio(ratio).then(ready).shadow(3.dp).background(skin.readerPage).clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        when {
            failed -> Text("${label}第 ${page + 1} 页渲染失败", color = skin.danger)
            image == null -> CircularProgressIndicator(color = skin.accent)
            else -> {
                val sheet = remember(ink, pane, page) { ink.sheet(pane, page) }
                ZoomablePage(image, "${label}第 ${page + 1} 页", ink, sheet, selecting, onSelection, viewport, link,
                    highlights?.page(pane, page).orEmpty(), search)
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ZoomablePage(
    image: RenderedPage, description: String, ink: ReaderInk, sheet: ReaderInk.InkSheet,
    selecting: Boolean, onSelection: (PdfSelection) -> Unit,
    viewport: PageViewport, link: LazyListState?, highlights: List<BookHighlight>, search: ReaderSearch,
) {
    var pageSize by remember { mutableStateOf(IntSize.Zero) }
    var pageLayout by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val scale = viewport.scale
    fun transformPage(zoom: Float, pan: Offset): Float = viewport.transform(zoom, pan, pageSize)
    val transform = rememberTransformableState { zoom, pan, _ ->
        val remainder = transformPage(zoom, pan)
        if (link != null && zoom == 1f && abs(remainder) > 0.01f) link.dispatchRawDelta(-remainder)
    }
    // 笔迹和 PDF 共用图层，Compose 会将触点逆变换到同一页内坐标系。
    Box(
        modifier = Modifier.fillMaxSize()
            .onSizeChanged { pageSize = it }
            .onGloballyPositioned { pageLayout = it }
            .pointerInput(viewport, link, selecting, ink.enabled) {
                if (selecting) return@pointerInput
                fun relative(at: Offset) = Offset(at.x / size.width, at.y / size.height)
                detectTapGestures(
                    onDoubleTap = { viewport.toggleZoom(if (link != null) relative(it) else Offset(0.5f, 0.5f)) },
                    onTap = if (ink.enabled) null else { at ->
                        val anchor = pageLayout?.takeIf { it.isAttached }?.localToRoot(at) ?: at
                        viewport.press(sheet.page.pane, sheet.page.index, viewport.pagePoint(relative(at)), anchor)
                    },
                )
            }
            .transformable(state = transform, canPan = { scale > 1f }, enabled = !selecting)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = viewport.shift.x * size.width
                translationY = viewport.shift.y * size.height
            },
    ) {
        val matches = search.page(sheet.page.pane, sheet.page.index)
        // 在原页面节点附加匹配状态，避免铺满页面的标记层遮挡其无障碍信息。
        Image(image.bitmap.asImageBitmap(), description + matches?.description.orEmpty(), Modifier.fillMaxSize())
        HighlightOverlay(highlights)
        if (matches != null) SearchOverlay(matches)
        if (link != null && !ink.enabled && !selecting) viewport.tap?.let { tap ->
            val paragraph = viewport.highlight?.get(sheet.page.pane)
            Canvas(Modifier.fillMaxSize()) {
                val unit = 1.dp.toPx() / scale
                if (paragraph != null) {
                    for (line in paragraph.lines) {
                        val rect = line.box.pageBounds(size.width, size.height)
                        val band = Rect(rect.left - unit * 2, rect.top - rect.height * 0.16f,
                            rect.right + unit * 2, rect.bottom + rect.height * 0.22f)
                        drawRoundRect(Color(0x65FFCC33), band.topLeft, band.size,
                            androidx.compose.ui.geometry.CornerRadius(unit * 2))
                    }
                    return@Canvas
                }
                val point = tap.point
                val center = Offset(point.x * size.width, point.y * size.height)
                drawLine(InkBlue.copy(alpha = 0.14f), Offset(0f, center.y), Offset(size.width, center.y), 18 * unit)
                drawCircle(InkBlue, 10 * unit, center, style = Stroke(1.6f * unit))
            }
        }
        if (ink.enabled) Box(Modifier.fillMaxSize().background(Color(0x0EFFCE72)))
        InkOverlay(ink, sheet, image.widthPt, scale, ::transformPage)
        if (!ink.enabled) SelectionOverlay(selecting, scale) { rect ->
            onSelection(PdfSelection(sheet.page.pane, sheet.page.index, rect))
        }
    }
}

@Composable
private fun SelectionOverlay(selecting: Boolean, scale: Float, onSelect: (Rect) -> Unit) {
    var draft by remember { mutableStateOf<Rect?>(null) }
    val submit by rememberUpdatedState(onSelect)
    val zoom by rememberUpdatedState(scale)
    val feedback = LocalHapticFeedback.current
    Canvas(Modifier.fillMaxSize().pointerInput(selecting) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // 阅读时在长按成立前不消费事件，让列表滚动、双击和捏合照常工作。
            if (selecting) down.consume()
            else {
                if (awaitLongPressOrCancellation(down.id) == null) return@awaitEachGesture
                feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            val origin = down.position
            val minSize = 6.dp.toPx() / zoom
            draft = selectionBounds(origin, origin, size)
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    change.consume()
                    val rect = selectionBounds(origin, change.position, size)
                    draft = rect
                    if (!change.pressed) {
                        if (rect.width * size.width >= minSize && rect.height * size.height >= minSize) submit(rect)
                        break
                    }
                }
            } finally {
                draft = null
            }
        }
    }) {
        draft?.let {
            selectionBox(it, scale)
            val bounds = it.pageBounds(size.width, size.height)
            drawCircle(InkBlue, 3.dp.toPx() / scale, bounds.topLeft)
            drawCircle(InkBlue, 3.dp.toPx() / scale, bounds.bottomRight)
        }
    }
}
