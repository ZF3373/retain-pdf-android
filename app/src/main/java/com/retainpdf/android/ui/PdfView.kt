package com.retainpdf.android.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class PdfDocumentHolder(file: File) : AutoCloseable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = PdfRenderer(descriptor)
    val pageCount: Int get() = renderer.pageCount
    private val lock = Any()

    fun render(pageIndex: Int, widthPx: Int): Bitmap = synchronized(lock) {
        renderer.openPage(pageIndex).use { page ->
            val ratio = page.height.toFloat() / page.width.toFloat()
            val height = (widthPx * ratio).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        }
    }

    override fun close() {
        synchronized(lock) {
            renderer.close()
            descriptor.close()
        }
    }
}

/** 单个 PDF 的视图:垂直滚动支持。 */
@Composable
fun PdfPane(
    file: File?,
    modifier: Modifier = Modifier,
    emptyText: String = "没有文件",
    listState: LazyListState? = null,
) {
    val context = LocalContext.current
    val scrollState = listState ?: rememberLazyListState()
    var holder by remember(file) { mutableStateOf<PdfDocumentHolder?>(null) }
    var error by remember(file) { mutableStateOf<String?>(null) }
    DisposableEffect(file) {
        if (file != null) {
            try {
                holder = PdfDocumentHolder(file)
            } catch (e: Exception) {
                error = e.message ?: "无法打开 PDF"
            }
        }
        onDispose {
            holder?.close()
            holder = null
        }
    }
    val skin = LocalRetainColors.current
    Box(modifier.background(skin.bg).fillMaxSize()) {
        val current = holder
        when {
            file == null -> Text(emptyText, Modifier.align(Alignment.Center), color = skin.muted)
            error != null -> Text("打开失败: $error", Modifier.align(Alignment.Center).padding(16.dp), color = skin.danger)
            current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = skin.accent)
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = scrollState,
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                ) {
                    items(current.renderer.pageCount) { page ->
                        PdfPage(current, page, Modifier.fillMaxWidth().padding(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(holder: PdfDocumentHolder, pageIndex: Int, modifier: Modifier) {
    var bitmap by remember(holder, pageIndex) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(holder, pageIndex) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { holder.render(pageIndex, 1600) }.getOrNull()
        }
    }
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    Box(
        modifier
            .verticalScroll(rememberScrollState())
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 5f)
                    if (newScale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                    scale = newScale
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image == null) {
            CircularProgressIndicator(color = LocalRetainColors.current.accent)
        } else {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = "第 ${pageIndex + 1} 页",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .shadow(4.dp, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                    .background(LocalRetainColors.current.readerPage)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    },
            )
        }
    }
}
