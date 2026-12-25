package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.ChatTranscript.ChatItem
import com.dsh.remote.gateway.ChatTranscript.Kind
import com.dsh.remote.gateway.ChatTranscript.ToolInfo
import com.dsh.remote.gateway.ChatTranscript.ToolStatus
import com.dsh.remote.gateway.DshDeliverables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话尾部产物区 + 「结束时收起工作过程」的纯策略：
 *
 * - 产物挂哪一轮：[DshChatModel.artifactsTailTurn]（跨轮次持续存在，不被新一轮抢走）；
 * - 过程组收起成一行：[DshChatModel.TranscriptViewMode.collapsesToSummary]；
 * - 运行中长轨迹的防卡顿窗口：[DshChatModel.TranscriptViewMode.liveWindow]。
 */
class SessionArtifactsTailTest {

    private fun assistant(key: String, text: String, turn: Int, seq: Int = 1) =
        ChatItem(Kind.Assistant, seq, key, text = text, turn = turn)

    private fun tool(key: String, name: String, turn: Int, seq: Int = 1, status: ToolStatus = ToolStatus.SUCCEEDED) =
        ChatItem(
            Kind.Tool, seq, key, turn = turn,
            tool = ToolInfo("c-$key", name, """{"command":"ls"}"""),
            toolStatus = status,
        )

    private fun thinking(key: String, turn: Int, seq: Int = 1) =
        ChatItem(Kind.Thinking, seq, key, text = "想一想", turn = turn)

    private fun deliverables(turn: Int, presented: List<String> = listOf("/w/report.md"), produced: List<String> = emptyList()) =
        DshDeliverables.TurnDeliverables(
            turn = turn,
            presentedFiles = presented.mapIndexed { index, path ->
                DshDeliverables.PresentedFile(path = path, seq = index + 1, index = index)
            },
            producedPaths = produced,
        )

    private fun changes(vararg paths: String) = DshDeliverables.ChangesSummary(
        turn = 1,
        seq = 1,
        total = paths.size,
        added = paths.size,
        deleted = 0,
        files = paths.map { DshDeliverables.ChangedFile(path = it, display = it, added = 1, deleted = 0) },
    )

    // ---- 产物挂哪一轮 ----

    @Test
    fun `tail keeps the newest turn that actually produced something`() {
        val turn = DshChatModel.artifactsTailTurn(listOf(1, 2, 3)) { it != 3 }
        assertEquals(2, turn)
    }

    @Test
    fun `tail stays on the previous turn while the new turn has produced nothing yet`() {
        // 第 4 轮已经开始（候选里出现 4），但它还没交付任何东西：
        // 第 3 轮的产物必须继续挂在底部 —— 这正是「后续不消失」。
        val turn = DshChatModel.artifactsTailTurn(listOf(1, 2, 3, 4)) { it <= 3 }
        assertEquals(3, turn)
    }

    @Test
    fun `tail moves to the new turn once it delivers`() {
        val turn = DshChatModel.artifactsTailTurn(listOf(1, 2, 3, 4)) { true }
        assertEquals(4, turn)
    }

    @Test
    fun `tail ignores turns that are not real turns`() {
        assertNull(DshChatModel.artifactsTailTurn(emptyList()) { true })
        assertNull(DshChatModel.artifactsTailTurn(listOf(0, -1)) { true })
        assertEquals(5, DshChatModel.artifactsTailTurn(listOf(0, -1, 5)) { true })
    }

    @Test
    fun `a turn counts as having artifacts when it presented, changed or produced anything`() {
        assertTrue(hasRenderableArtifacts(deliverables(1), null))
        assertTrue(hasRenderableArtifacts(null, changes("src/a.kt")))
        // 只有图片也算：交付卡不画它，但下方引用图卡片会画
        assertTrue(hasRenderableArtifacts(deliverables(1, presented = listOf("/w/a.png")), null))
        assertTrue(hasRenderableArtifacts(deliverables(1, presented = emptyList(), produced = listOf("/w/b.png")), null))
        assertFalse(hasRenderableArtifacts(null, null))
        assertFalse(hasRenderableArtifacts(deliverables(1, presented = emptyList()), changes()))
    }

    // ---- 会话结束收起工作过程 ----

    @Test
    fun `formal reply collapses old groups while the live partial group keeps its three rows`() {
        val mode = DshChatModel.TranscriptViewMode
        // 不展示档：运行中/结束/默认收起都只留一行摘要，点开才显示轨迹
        assertTrue(mode.collapsesToSummary("hidden", "final", "completion", groupClosed = true, isLatestTurn = true, running = false, expanded = false))
        assertTrue(mode.collapsesToSummary("hidden", "final", "completion", groupClosed = false, isLatestTurn = true, running = true, expanded = false))
        assertTrue(mode.collapsesToSummary("hidden", "all", "next-input", groupClosed = true, isLatestTurn = false, running = false, expanded = false))
        assertFalse(mode.collapsesToSummary("hidden", "final", "completion", groupClosed = false, isLatestTurn = true, running = true, expanded = true))

        // 展示部分档：正在执行的组保留最新 3 行；闭合的旧组遇到正式文本就折成一行
        assertFalse(mode.collapsesToSummary("partial", "final", "completion", groupClosed = false, isLatestTurn = true, running = true, expanded = false))
        assertTrue(mode.collapsesToSummary("partial", "final", "completion", groupClosed = true, isLatestTurn = true, running = false, expanded = false))
        assertTrue(
            mode.collapsesToSummary(
                "partial", "final", "completion", groupClosed = true, isLatestTurn = true,
                running = true, expanded = false, followedByFormalText = true,
            ),
        )
        assertFalse(mode.collapsesToSummary("partial", "all", "next-input", groupClosed = true, isLatestTurn = true, running = true, expanded = false))
        assertTrue(
            mode.collapsesToSummary(
                "partial", "all", "next-input", groupClosed = true, isLatestTurn = true,
                running = true, expanded = false, followedByFormalText = true,
            ),
        )
        assertFalse(mode.collapsesToSummary("partial", "final", "completion", groupClosed = true, isLatestTurn = true, running = false, expanded = true))
        assertEquals(3, mode.liveWindow((1..9).toList(), "partial").size)
        assertEquals(emptyList<Int>(), mode.liveWindow((1..9).toList(), "hidden"))
    }

    @Test
    fun `summary suffix counts tool calls only`() {
        val members = listOf(
            DshChatModel.GroupMember.Thinking(thinking("th", 1), "想一想", "想一想"),
            DshChatModel.GroupMember.Tool(tool("t1", "bash", 1)),
            DshChatModel.GroupMember.Tool(tool("t2", "read", 1)),
        )
        assertEquals(2, DshChatModel.toolCallCount(members))
        assertEquals(" · 2 次工具调用", DshChatModel.toolCallSummarySuffix(members))
        assertEquals("", DshChatModel.toolCallSummarySuffix(listOf(DshChatModel.GroupMember.Thinking(thinking("th", 1), "x", "x"))))
    }

    // ---- 运行中长轨迹的窗口 ----

    @Test
    fun `running long groups only lay out the tail window`() {
        val mode = DshChatModel.TranscriptViewMode
        val steps = (1..40).toList()
        assertEquals(12, mode.liveWindow(steps, "all").size)
        assertEquals(listOf(29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40), mode.liveWindow(steps, "all"))
        // 展示部分档窗口更小：3；不展示档折叠为一行：0
        assertEquals(3, mode.liveWindow(steps, "partial").size)
        assertEquals(0, mode.liveWindow(steps, "hidden").size)
        // 短轨迹原样返回
        assertEquals(2, mode.liveWindow(listOf(1, 2), "all").size)
    }

    @Test
    fun `very long running groups are not expanded by default`() {
        val mode = DshChatModel.TranscriptViewMode
        assertFalse(mode.processGroupDefaultExpanded("partial", "final", "completion", groupClosed = false, isLatestTurn = true, running = true, memberCount = 5))
        assertFalse(mode.processGroupDefaultExpanded("partial", "final", "completion", groupClosed = false, isLatestTurn = true, running = true, memberCount = 40))
        assertFalse(mode.processGroupDefaultExpanded("partial", "final", "next-input", groupClosed = false, isLatestTurn = true, running = false, memberCount = 40))
        // 总开关=全部回复：结束后的组默认不展开（按档位铺步骤窗口，不收成摘要）
        assertFalse(mode.processGroupDefaultExpanded("partial", "all", "completion", groupClosed = true, isLatestTurn = true, running = false, memberCount = 5))
        // 未结束仍然展开看实时流程
        assertFalse(mode.processGroupDefaultExpanded("partial", "all", "completion", groupClosed = false, isLatestTurn = true, running = true, memberCount = 5))
    }

    // ---- 尾部引用图 ----

    @Test
    fun `image answers are detected without running the regex`() {
        assertTrue(looksLikeImageAnswer("看这张 ![图](/w/a.png)"))
        assertTrue(looksLikeImageAnswer("<IMG src=\"/w/a.png\">"))
        assertFalse(looksLikeImageAnswer("普通文本，没有任何图片标记"))
    }

    @Test
    fun `referenced image memo merges assistant text and deliverables and dedupes`() {
        val memo = ReferencedImageMemo()
        val items = listOf(
            assistant("a1", "![图1](/w/a.png)", turn = 2, seq = 1),
            assistant("a2", "![图1](/w/a.png) 和 ![图2](/w/b.png)", turn = 2, seq = 2),
            assistant("a3", "![别的轮次](/w/c.png)", turn = 1, seq = 3),
        )
        val refs = memo.refsForTurn(items, turn = 2, deliverables = deliverables(2, presented = listOf("/w/d.png")), changesSummary = null)
        // 同一 source 去重（a.png 出现两次只留一个），只算 tail 那一轮，交付物里的图片也并进来
        assertEquals(listOf("/w/a.png", "/w/b.png", "/w/d.png"), refs.map { it.source })
        // 同一批条目再算一次结果一致（走缓存分支）
        val again = memo.refsForTurn(items, turn = 2, deliverables = deliverables(2, presented = listOf("/w/d.png")), changesSummary = null)
        assertEquals(refs.map { it.source }, again.map { it.source })
        // 别的轮次没有混进来
        assertTrue(refs.none { it.source == "/w/c.png" })
    }

    @Test
    fun `tail refs drop images rendered inline in the reply body`() {
        val memo = ReferencedImageMemo("sess-a")
        val items = listOf(
            assistant(
                "a1",
                "处理完成：\n\n![示意图](/w/icon.png)\n\n路径在 `/w/code.png`，另一个链接 [图](/w/link.png)",
                turn = 2,
                seq = 1,
            ),
        )
        val refs = memo.tailRefsForTurn(
            items,
            turn = 2,
            deliverables = deliverables(2, presented = listOf("/w/d.png")),
            changesSummary = null,
        )
        val sources = refs.map { it.source }
        assertFalse("独占一行的图片已内联渲染，不应再进尾部", sources.contains("/w/icon.png"))
        assertTrue("路径引用仍留在尾部", sources.contains("/w/code.png"))
        assertTrue("图片链接仍在尾部", sources.contains("/w/link.png"))
        assertTrue("交付物图片仍在尾部", sources.contains("/w/d.png"))
    }
}
