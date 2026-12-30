package com.retainpdf.android.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.retainpdf.android.data.Library
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

internal enum class ImportOutcome(val label: String) {
    ADDED("成功"), DUPLICATE("重复"), FAILED("失败"),
}

internal data class LocalPdfResult(
    val uri: Uri, val name: String, val outcome: ImportOutcome, val error: String? = null,
)

internal sealed interface LocalImport {
    data class Running(val current: Int, val total: Int) : LocalImport
    data class Complete(val files: List<LocalPdfResult>) : LocalImport {
        val failures = files.filter { it.outcome == ImportOutcome.FAILED }
    }
}

private fun Context.pdfName(uri: Uri): String {
    // 有些文件提供程序允许读取流，但不支持查询名称。
    val displayName = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    val name = displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "document"
    return if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"
}

/** 每次只占用一份临时文件。名称和错误用于本次报告，不记录文件路径或异常原文。 */
internal fun Context.importLocalPdf(library: Library, uri: Uri): LocalPdfResult {
    val name = pdfName(uri)
    fun failed(reason: String) = LocalPdfResult(uri, name, ImportOutcome.FAILED, reason)
    var pending: File? = null
    try {
        val temp = File.createTempFile("import-", ".pdf", cacheDir)
        pending = temp
        contentResolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { input.copyTo(it) }
        } ?: return failed("无法读取文件，请重新选择")
        val pages = try {
            PdfDocumentHolder(temp).use { it.pageCount }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return failed("PDF 无法打开，请检查文件是否损坏或需要密码")
        }
        val (_, added) = library.importLocalPdf(temp, name, pages)
        return LocalPdfResult(uri, name, if (added) ImportOutcome.ADDED else ImportOutcome.DUPLICATE)
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        return failed("没有读取权限，请重新选择")
    } catch (_: IOException) {
        return failed("读写失败，请检查文件和可用空间")
    } catch (_: Exception) {
        return failed("无法导入，请重试")
    } finally {
        pending?.delete()
    }
}
