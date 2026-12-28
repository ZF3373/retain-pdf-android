package com.retainpdf.android

import com.retainpdf.android.ui.MdBlock
import com.retainpdf.android.ui.parseMarkdownBlocks
import com.retainpdf.android.ui.parseMarkdownInline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test fun mathIsAtomicAmidMarkdownAndInsideLists() {
        val inline = parseMarkdownInline("**设 \\(a_i*b*c\\)**，则 \$x^2\$，\\[y=0\\]。")
        assertEquals(listOf("a_i*b*c", "x^2", "y=0"), inline.mapNotNull { it.math })
        assertTrue(inline.first { it.math != null }.bold)
        assertTrue(inline.single { it.display }.text == """\[y=0\]""")
        val list = parseMarkdownBlocks("""- 求和 \(\sum_{i=1}^n \alpha_i\)""").single() as MdBlock.ListBlock
        assertEquals("""\sum_{i=1}^n \alpha_i""", list.items.single().spans.last().math)
    }

    @Test fun displayMathRetainsLineBreaksAndAlignedOperators() {
        val tex = "\\begin{aligned}\nx &= 1 \\\\\n- 2 &= y\n\\end{aligned}"
        for ((left, right) in listOf("\\[" to "\\]", "$$" to "$$")) {
            val source = "由此 $left\n$tex\n$right 证毕"
            val line = (parseMarkdownBlocks(source).single() as MdBlock.Paragraph).lines.single()
            assertEquals(source, line.joinToString("") { it.text })
            assertEquals(tex, line.single { it.display }.math!!.trim())
        }
    }

    @Test fun mathFencesRequireAClosingFenceAndKeepOriginalSource() {
        for (lang in listOf("latex", "TeX", "math")) {
            val prefix = "```$lang\n\\frac{1}{2}"
            fun span(src: String) = (parseMarkdownBlocks(src).single() as MdBlock.Paragraph).lines.single().single()
            assertEquals(prefix, span(prefix).text)
            assertTrue(span(prefix).math == null)
            val complete = "$prefix\n```"
            assertEquals("\\frac{1}{2}", span(complete).math)
            assertEquals(complete, span(complete).text)
        }
    }

    @Test fun codePricesEscapesAndStreamingPrefixesStayLiteral() {
        val code = "```python\ns = '$$'\n```"
        assertTrue(parseMarkdownBlocks(code).single() is MdBlock.Code)
        for (raw in listOf("`\\(x\\)`", "`\$x\$`", "\\\$5 和 \\\$8", "约 $15 到 $30", "$12.00$", "USD $10 / $20",
            "\\(x*y*z", "\$x*y*z", "$$\\begin{matrix} a \\\\ b", "\\[a_1")) {
            assertTrue(raw, parseMarkdownInline(raw).none { it.math != null })
        }
        assertEquals("x", parseMarkdownInline("$10 到 $20, \$x\$").single { it.math != null }.math)
    }

    @Test fun latexCommandsArePreservedInFormulaAnswers() {
        val formula = """\(\frac{\alpha}{\sqrt{x}} = \beta\)"""
        assertEquals(formula, parseMarkdownInline(formula).single().text)
        assertEquals("*x*", parseMarkdownInline("""\*x\*""").single().text)
    }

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
        val formulas = parseMarkdownBlocks("| A | B |\n| --- | --- |\n| 1 | \\(a | b\\) |").single() as MdBlock.Table
        assertEquals("a | b", formulas.rows.single().last().single().math)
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
