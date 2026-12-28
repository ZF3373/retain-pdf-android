package com.retainpdf.android

import com.retainpdf.android.ui.MdBlock
import com.retainpdf.android.ui.parseMarkdownBlocks
import com.retainpdf.android.ui.parseMarkdownInline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun headingsBoldItalicAndCodeAreParsed() {
        val blocks = parseMarkdownBlocks("# 标题\n\n**加粗** *斜体* `code` ~~删除~~")
        assertEquals(listOf(MdBlock.Heading(1, parseMarkdownInline("标题")), MdBlock.Paragraph(listOf(parseMarkdownInline("**加粗** *斜体* `code` ~~删除~~")))), blocks)
        val spans = parseMarkdownInline("**加粗** *斜体* `code` ~~删除~~")
        assertEquals(listOf(
            com.retainpdf.android.ui.MdSpan("加粗", bold = true),
            com.retainpdf.android.ui.MdSpan(" "),
            com.retainpdf.android.ui.MdSpan("斜体", italic = true),
            com.retainpdf.android.ui.MdSpan(" "),
            com.retainpdf.android.ui.MdSpan("code", code = true),
            com.retainpdf.android.ui.MdSpan(" "),
            com.retainpdf.android.ui.MdSpan("删除", strike = true),
        ), spans)
    }

    @Test fun listsQuotesAndFences() {
        val blocks = parseMarkdownBlocks("- 项目\n- 第二项\n\n> 引用\n\n```python\nprint(1)\nprint(2)\n```")
        val list = blocks[0] as MdBlock.ListBlock
        assertEquals(false, list.ordered)
        assertEquals(2, list.items.size)
        assertEquals(parseMarkdownInline("项目"), list.items[0].spans)
        assertEquals(MdBlock.Quote(listOf(parseMarkdownInline("引用"))), blocks[1])
        assertEquals(MdBlock.Code("python", listOf("print(1)", "print(2)")), blocks[2])
    }

    @Test fun orderedListAndTask() {
        val blocks = parseMarkdownBlocks("1. 第一\n2. 第二\n- [x] 完成\n- [ ] 待办")
        val first = blocks[0] as MdBlock.ListBlock
        assertTrue(first.ordered)
        assertEquals(listOf("第一", "第二"), first.items.map { it.spans.joinToString("") { span -> span.text } })
        val tasks = blocks[1] as MdBlock.ListBlock
        assertEquals(listOf(true, false), tasks.items.map { it.task })
    }

    @Test fun tableAndLink() {
        val blocks = parseMarkdownBlocks("| A | B |\n| --- | ---: |\n| 1 | 2 |")
        val table = blocks.single() as MdBlock.Table
        assertEquals(2, table.header.size)
        assertEquals(listOf(0, 1), table.align)
        assertEquals(1, table.rows.size)
        val link = parseMarkdownInline("[文本](https://example.com)")
        assertEquals(listOf(com.retainpdf.android.ui.MdSpan("文本", link = "https://example.com")), link)
    }

    @Test fun streamingHalfSyntaxStaysVisible() {
        val spans = parseMarkdownInline("**只写了一半")
        assertEquals(1, spans.size)
        assertTrue(spans[0].text.contains("**"))
        val blocks = parseMarkdownBlocks("段落\n```kotlin\nval x =")
        assertEquals(MdBlock.Code("kotlin", listOf("val x =")), blocks[1])
    }

    @Test(timeout = 2000) fun streamingHeadingPrefixesStayReadableUntilComplete() {
        for (level in 1..6) {
            val prefix = "#".repeat(level)
            val literal = MdBlock.Paragraph(listOf(parseMarkdownInline(prefix)))
            assertEquals(listOf(literal), parseMarkdownBlocks(prefix))
            assertEquals(listOf(literal), parseMarkdownBlocks("$prefix "))
            val heading = MdBlock.Heading(level, parseMarkdownInline("标题"))
            assertEquals(listOf(heading), parseMarkdownBlocks("$prefix 标题"))
        }
        val lines = listOf("引言", "#标签", "#include <stdio.h>", "####### 普通文本")
        assertEquals(
            listOf(MdBlock.Paragraph(lines.map(::parseMarkdownInline)), MdBlock.Heading(2, parseMarkdownInline("下一节"))),
            parseMarkdownBlocks(lines.joinToString("\n") + "\n## 下一节 ##"),
        )
    }

    @Test fun bareUrlAndNestedBold() {
        assertEquals(
            listOf(com.retainpdf.android.ui.MdSpan("https://example.com/docs", link = "https://example.com/docs")),
            parseMarkdownInline("https://example.com/docs"),
        )
        assertEquals(
            listOf(com.retainpdf.android.ui.MdSpan("文本", bold = true, italic = true)),
            parseMarkdownInline("***文本***"),
        )
    }
}
