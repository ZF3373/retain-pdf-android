package com.retainpdf.android.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.retainpdf.android.core.sync.EntitySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** 同步目录只读。首页预览可随系统缓存清理，下次显示时再生成。 */
internal class BookThumbnails(dataRoot: File, cacheDir: File) {
    private val documents = File(dataRoot, "documents")
    private val thumbs = File(cacheDir, "thumbs")

    // 滚动时只允许一个 PDF 渲染器在后台生成封面，离屏的排队任务可取消。
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(1)

    suspend fun get(documentId: String, failed: Set<File>, source: () -> File?): File? = withContext(io) {
        if (!EntitySpec.isValidKey(documentId)) return@withContext null
        try {
            val dir = File(documents, documentId)
            for (name in listOf("thumbnail.jpg", "cover.jpg")) {
                val file = File(dir, name)
                if (file !in failed && file.isFile && file.length() > 0) return@withContext file
            }
            val cached = File(thumbs, "$documentId.jpg")
            if (cached in failed) {
                // 解码失败的本地文件下次重建，避免同一次加载反复重试。
                cached.delete()
                return@withContext null
            }
            if (cached.isFile && cached.length() > 0) return@withContext cached
            val pdf = source() ?: return@withContext null
            thumbs.mkdirs()
            val temp = File.createTempFile("page-", ".tmp", thumbs)
            try {
                renderFirstPage(pdf, temp)
                // 删除书籍时会先删原文，再清缓存。不要在删除之后重新发布封面。
                synchronized(this@BookThumbnails) {
                    cached.takeIf { pdf.isFile && temp.renameTo(cached) }
                }
            } finally {
                temp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 缺页、加密文件或缓存空间不足时保留排版封面。
            null
        }
    }

    @Synchronized
    fun remove(documentId: String) {
        if (EntitySpec.isValidKey(documentId)) File(thumbs, "$documentId.jpg").delete()
    }
}

private fun renderFirstPage(pdf: File, target: File) {
    ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer ->
            renderer.openPage(0).use { page ->
                val (width, height) = thumbnailSize(page.width, page.height)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}

internal fun thumbnailSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = 640.0 / maxOf(width, height)
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}
