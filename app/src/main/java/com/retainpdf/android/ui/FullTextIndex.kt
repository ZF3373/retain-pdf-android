package com.retainpdf.android.ui

import com.retainpdf.android.core.db.Sql
import com.retainpdf.android.data.BookPane
import com.retainpdf.android.data.FullTextCache
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.StringWriter
import kotlin.coroutines.CoroutineContext

// 页码在索引、问题和预览中均从 1 开始。只在进入阅读器时转为 0 起。
internal data class IndexedPassage(val page: Int, val text: String)
internal data class IndexCoverage(val pages: Int, val missing: List<Int>) {
    fun notice(): String {
        if (missing.isEmpty()) return "已索引 $pages 页"
        val ranges = mutableListOf<String>()
        var start = missing.first()
        var end = start
        fun finish() { ranges += if (start == end) "$start" else "$start–$end" }
        for (page in missing.drop(1)) {
            if (page != end + 1) {
                finish()
                start = page
            }
            end = page
        }
        finish()
        return "共 $pages 页 · 第 ${ranges.joinToString("、")} 页未提取到文字，扫描件需先做 OCR。"
    }
}

/** 用相邻两个字母或数字作 FTS 候选词。中文无需分词，标点、大小写和断词由阅读器的匹配器复核。 */
private fun String.grams(): Sequence<String> = sequence {
    var previous = -1
    for (c in this@grams) {
        val code = if (c.isLetterOrDigit()) c.uppercaseChar().lowercaseChar().code else -1
        if (previous >= 0 && code >= 0) yield("g" + ((previous.toLong() shl 16) + code).toString(36))
        previous = code
    }
}

internal class FullTextIndex(private val sql: Sql) {
    fun create() {
        sql.exec("CREATE VIRTUAL TABLE pages USING fts4(grams, body, notindexed=body, tokenize=simple)")
        // 跨书搜索经常读取缺页清单，避免为此逐页遍历全文。
        sql.exec("CREATE TABLE coverage(page INTEGER PRIMARY KEY, missing INTEGER NOT NULL)")
    }

    fun add(page: Int, text: String) {
        val body = text.replace("\u0000", "").trim()
        val grams = body.unwrapPdfWords().grams().distinct().joinToString(" ")
        sql.exec("INSERT INTO pages(docid,grams,body) VALUES(?,?,?)", listOf(page, grams, body))
        sql.exec("INSERT INTO coverage VALUES(?,?)", listOf(page, if (body.isEmpty()) 1 else 0))
    }

    fun coverage(): IndexCoverage {
        val pages = (sql.query("SELECT count(*) FROM coverage").rows.single()[0] as Number).toInt()
        val missing = sql.query("SELECT page FROM coverage WHERE missing=1 ORDER BY page").rows
        return IndexCoverage(pages, missing.map { (it[0] as Number).toInt() })
    }

    private fun candidates(range: IntRange, match: String, job: CoroutineContext): Sequence<IndexedPassage> = sequence {
        val condition = if (match.isBlank()) "" else " AND grams MATCH ?"
        var next = range.first
        while (next <= range.last) {
            job.ensureActive()
            val rows = sql.query(
                "SELECT docid,body FROM pages WHERE docid BETWEEN ? AND ?$condition ORDER BY docid LIMIT 16",
                listOfNotNull(next, range.last, match.ifBlank { null }),
            ).rows
            for (row in rows) {
                job.ensureActive()
                val page = (row[0] as Number).toInt()
                yield(IndexedPassage(page, row[1] as String))
                next = page + 1
            }
            if (rows.size < 16) break
        }
    }

    fun search(query: String, limit: Int, job: CoroutineContext): List<IndexedPassage> {
        if (query.trim().length < 2 || limit <= 0) return emptyList()
        val match = query.grams().distinct().take(10).joinToString(" ")
        return candidates(1..Int.MAX_VALUE, match, job).mapNotNull { hit ->
            matchingSnippet(hit.text, query)?.let { IndexedPassage(hit.page, it) }
        }.take(limit).toList()
    }

    fun retrieve(prompt: String, range: IntRange, job: CoroutineContext): List<IndexedPassage> {
        val terms = questionTerms(prompt)
        if (terms.isEmpty()) return emptyList()
        val match = terms.mapNotNull { it.grams().firstOrNull() }.distinct().joinToString(" OR ")
        return rankPassages(candidates(range, match, job), terms)
    }
}

/** 不用每页重开一次 PDF。PDFBox 跳过没有内容流的页，补齐这些页才能准确报告缺失。 */
private fun indexPdf(file: File, index: FullTextIndex, job: CoroutineContext, progress: (Int, Int) -> Unit) {
    PDDocument.load(file).use { doc ->
        val count = doc.numberOfPages
        check(count > 0)
        var saved = 0
        fun save(text: String) {
            job.ensureActive()
            index.add(++saved, text)
            progress(saved, count)
        }
        val buffer = StringWriter()
        val stripper = object : PDFTextStripper() {
            private var glyphs = 0
            override fun processTextPosition(text: TextPosition) {
                job.ensureActive()
                if (++glyphs <= 36_000) super.processTextPosition(text)
            }

            override fun processPage(page: PDPage) {
                job.ensureActive()
                while (saved + 1 < currentPageNo) save("")
                glyphs = 0
                buffer.buffer.setLength(0)
                val text = try {
                    super.processPage(page)
                    if (glyphs > 36_000 || buffer.buffer.length > 100_000) "" else buffer.toString()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { "" }
                save(text)
            }
        }
        stripper.sortByPosition = true
        stripper.paragraphEnd = "\n\n"
        stripper.writeText(doc, buffer)
        while (saved < count) save("")
        check(saved == count)
    }
}

internal suspend fun <T : Any> FullTextCache.indexed(
    id: String, pane: BookPane, pdf: File, progress: (Int, Int) -> Unit, query: (FullTextIndex, String, CoroutineContext) -> T,
): T {
    val job = currentCoroutineContext()
    return read(id, pane, pdf, build = { sql ->
        job.ensureActive()
        val index = FullTextIndex(sql)
        index.create()
        indexPdf(pdf, index, job, progress)
        job.ensureActive()
    }) { sql, version ->
        job.ensureActive()
        query(FullTextIndex(sql), version, job)
    }
}
