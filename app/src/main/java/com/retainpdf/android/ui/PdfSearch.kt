package com.retainpdf.android.ui

import com.retainpdf.android.data.BookPane
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.StringWriter

internal data class PdfSearchHit(val pane: BookPane, val page: Int, val snippet: String)

private val spaces = Regex("\\s+")

internal fun matchingSnippet(text: String, query: String): String? {
    val line = text.replace(spaces, " ").trim()
    val needle = query.replace(spaces, " ").trim()
    if (needle.length < 2) return null
    val at = line.indexOf(needle, ignoreCase = true)
    if (at < 0) return null
    return line.substring((at - 48).coerceAtLeast(0), (at + needle.length + 96).coerceAtMost(line.length))
}

/** 每个文件只遍历一次页树，按页释放提取的文本，换词或收起侧栏后停止。 */
internal suspend fun searchPdf(pane: BookPane, file: File, query: String): List<PdfSearchHit> =
    withContext(Dispatchers.IO) {
        val hits = mutableListOf<PdfSearchHit>()
        PDDocument.load(file).use { document ->
            val buffer = StringWriter()
            val stripper = object : PDFTextStripper() {
                override fun processPage(page: PDPage) {
                    ensureActive()
                    if (hits.size >= 200) return
                    buffer.buffer.setLength(0)
                    super.processPage(page)
                    matchingSnippet(buffer.toString(), query)?.let {
                        hits.add(PdfSearchHit(pane, currentPageNo - 1, it))
                    }
                }
            }
            stripper.writeText(document, buffer)
        }
        hits
    }
