package com.retainpdf.android.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.retainpdf.android.data.BookPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class RenderedPage(val bitmap: Bitmap, val widthPt: Int)

/** 单个渲染器只能同时打开一页。文件的打开、渲染和关闭都在 IO 线程完成。 */
internal class PdfDocumentHolder(val file: File) : AutoCloseable {
    private val descriptor: ParcelFileDescriptor
    private val renderer: PdfRenderer
    val pageCount: Int
    val aspectRatio: Float

    init {
        descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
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

    suspend fun render(pageIndex: Int, widthPx: Int): RenderedPage = withContext(Dispatchers.IO) {
        synchronized(renderer) {
            ensureActive()
            renderer.openPage(pageIndex).use { page ->
                val size = renderSize(page.width, page.height, widthPx)
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                RenderedPage(bitmap, page.width)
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
internal fun renderSize(width: Int, height: Int, viewportWidth: Int): IntSize {
    require(width > 0 && height > 0)
    val scale = minOf(
        viewportWidth * 1.25 / width,
        4096.0 / maxOf(width, height),
        sqrt(4_000_000.0 / (width.toDouble() * height)),
    )
    return IntSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

/** 按页配对共用滚动容器，较短的一栏留空，任意一边都能连续拖动。 */
@Composable
internal fun PdfPages(
    source: PdfDocumentHolder?,
    translated: PdfDocumentHolder?,
    state: LazyListState,
    ink: ReaderInk,
    modifier: Modifier = Modifier,
    onPageReady: ((BookPane, Int) -> Unit)? = null,
) {
    val total = maxOf(source?.pageCount ?: 0, translated?.pageCount ?: 0)
    val skin = LocalRetainColors.current
    BoxWithConstraints(modifier.background(if (ink.enabled) InkCanvasColor else skin.bg)) {
        val viewportHeight = maxHeight
        val gap = 8.dp
        val columns = if (source != null && translated != null) 2 else 1
        val width = ((constraints.maxWidth - with(LocalDensity.current) { gap.roundToPx() } * (columns + 1)) / columns).coerceAtLeast(1)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            items(total) { page ->
                // 最后一页即使比视窗短，也能滚动到顶并成为当前页。
                Row(
                    Modifier.fillMaxWidth().then(
                        if (page == total - 1) Modifier.heightIn(min = (viewportHeight - gap * 2).coerceAtLeast(0.dp))
                        else Modifier,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    if (source != null) {
                        PdfPage(source, BookPane.SOURCE, page, width, ink, Modifier.weight(1f), onPageReady)
                    }
                    if (translated != null) {
                        PdfPage(translated, BookPane.TRANSLATED, page, width, ink, Modifier.weight(1f), onPageReady)
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(
    holder: PdfDocumentHolder, pane: BookPane, page: Int, width: Int, ink: ReaderInk, modifier: Modifier,
    onPageReady: ((BookPane, Int) -> Unit)?,
) {
    val skin = LocalRetainColors.current
    val label = pane.label
    if (page >= holder.pageCount) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
            Text("${label}共 ${holder.pageCount} 页", color = skin.muted)
        }
        return
    }
    var bitmap by remember(holder, page, width) { mutableStateOf<RenderedPage?>(null) }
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
                ZoomablePage(image, "${label}第 ${page + 1} 页", ink, sheet)
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ZoomablePage(image: RenderedPage, description: String, ink: ReaderInk, sheet: ReaderInk.InkSheet) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun transformPage(zoom: Float, pan: Offset) {
        scale = (scale * zoom).coerceIn(1f, 5f)
        val limitX = size.width * (scale - 1f) / 2
        val limitY = size.height * (scale - 1f) / 2
        offset = Offset(
            (offset.x + pan.x).coerceIn(-limitX, limitX),
            (offset.y + pan.y).coerceIn(-limitY, limitY),
        )
    }
    val transform = rememberTransformableState { zoom, pan, _ -> transformPage(zoom, pan) }
    // 笔迹和 PDF 共用图层，Compose 会将触点逆变换到同一页内坐标系。
    Box(
        modifier = Modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale > 1f) 1f else 2f
                    offset = Offset.Zero
                })
            }
            .transformable(state = transform, canPan = { scale > 1f })
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    ) {
        Image(image.bitmap.asImageBitmap(), description, Modifier.fillMaxSize())
        if (ink.enabled) Box(Modifier.fillMaxSize().background(Color(0x0EFFCE72)))
        InkOverlay(ink, sheet, image.widthPt, scale, ::transformPage)
    }
}
