package com.dsh.remote.ui.md

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Markdown 块级解析单测：重点验证流式（streaming）下表格可边收边渲染。
 */
class MdBlocksTest {

    @Test
    fun `standalone image lines parse as Image only when slot is enabled`() {
        val md = "说明\n\n![图标](/w/icon.png)\n\n<img src=\"" + "/w/b.png" + "\">"
        val off = MdBlocks.parse(md)
        assertTrue(off.none { it.kind == MdBlocks.Kind.Image })
        val on = MdBlocks.parse(md, withImages = true)
        val images = on.filter { it.kind == MdBlocks.Kind.Image }
        assertEquals(listOf("/w/icon.png", "/w/b.png"), images.map { it.text })
        assertEquals(listOf("图标", ""), images.map { it.summary })
        assertTrue("图片行两侧的正文段落仍保留", on.any { it.kind == MdBlocks.Kind.Paragraph && it.text.contains("说明") })
    }

    @Test
    fun `standalone image helper skips fenced code blocks`() {
        val md = "```md\n![示例](/w/fake.png)\n```\n![真图](/w/real.png)"
        assertEquals(listOf("真图" to "/w/real.png"), MdBlocks.standaloneImageLines(md).map { it.first to it.second })
        assertEquals("alt" to "/w/a.png", MdBlocks.standaloneImageLine("![alt](/w/a.png \"title\")"))
        assertEquals(null, MdBlocks.standaloneImageLine("文字里提到 ![alt](/w/a.png) 不算独立行"))
    }

    @Test
    fun `complete table parses header body and alignment`() {
        val md = """
            | 项目 | 配置 |
            |:---|---:|
            | 主机类型 | KVM 虚拟机 |
            | 架构 | ARM64 |
        """.trimIndent()
        val blocks = MdBlocks.parse(md)
        val table = blocks.filterIsInstance<MdBlocks.Block>().first { it.kind == MdBlocks.Kind.Table }
        assertEquals(listOf("项目", "配置"), table.header)
        assertEquals(2, table.body.size)
        assertEquals("主机类型", table.body[0][0])
        assertEquals(MdBlocks.Align.End, table.aligns[1])
    }

    @Test
    fun `streaming table renders before delimiter row arrives`() {
        // 流式只收到表头 + 第一行数据（分隔行 |---| 还没到）
        val partial = "| 项目 | 配置 |\n| 主机类型 | KVM 虚拟机"
        val blocks = MdBlocks.parse(partial, streaming = true)
        val table = blocks.firstOrNull { it.kind == MdBlocks.Kind.Table }
        assertTrue("流式应识别为表格", table != null)
        assertEquals(listOf("项目", "配置"), table!!.header)
        assertEquals("主机类型", table.body[0][0])
    }

    @Test
    fun `streaming single header line still becomes table`() {
        val blocks = MdBlocks.parse("| 项目 | 配置 |", streaming = true)
        val table = blocks.firstOrNull { it.kind == MdBlocks.Kind.Table }
        assertTrue("仅表头也应渲染为表格", table != null)
        assertEquals(2, table!!.header.size)
        assertTrue(table.body.isEmpty())
    }

    @Test
    fun `non streaming pipe line stays paragraph`() {
        // 非流式且无分隔行 → 不当表格（避免误判）
        val blocks = MdBlocks.parse("| 只是一行竖线文本 |")
        assertTrue(blocks.none { it.kind == MdBlocks.Kind.Table })
    }

    @Test
    fun `unclosed code fence renders as code block while streaming`() {
        val partial = "```bash\nls -la"
        val blocks = MdBlocks.parse(partial, streaming = true)
        val code = blocks.firstOrNull { it.kind == MdBlocks.Kind.Code }
        assertTrue("未闭合围栏应仍按代码块渲染", code != null)
        assertEquals("bash", code!!.lang)
        assertTrue(code.text.contains("ls -la"))
    }

    @Test
    fun `headings and lists parse`() {
        val md = "## 标题\n- 一\n- 二\n\n1. 甲\n2. 乙"
        val blocks = MdBlocks.parse(md)
        assertTrue(blocks.any { it.kind == MdBlocks.Kind.Heading && it.level == 2 && it.text == "标题" })
        val bullets = blocks.first { it.kind == MdBlocks.Kind.BulletList }
        assertEquals(listOf("一", "二"), bullets.items)
        val ordered = blocks.first { it.kind == MdBlocks.Kind.OrderedList }
        assertEquals(listOf("甲", "乙"), ordered.items)
    }
}
