package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.ChatTranscript.ChatItem
import com.dsh.remote.gateway.ChatTranscript.Kind
import com.dsh.remote.gateway.ChatTranscript.ToolInfo
import com.dsh.remote.gateway.ChatTranscript.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「工作步骤收起时机 / 收起后显示的回复」两项设置的渲染行为验证。
 *
 * 用真实会话结构（一轮 = user + 多步工具 + 多条助手回复 + 最终回答）验证：
 * - foldedReplies=final 是否真的只保留最后一条助手回复；
 * - collapseTiming 决定当前轮默认展开还是收起时，group 的 turn 是否可靠。
 */
class CollapseSettingBehaviorTest {

    private fun conversation(): List<ChatItem> = listOf(
        ChatItem(Kind.User, 1, "u1", text = "帮我查文件", turn = 1),
        ChatItem(Kind.Thinking, 2, "th1", text = "先看看目录", turn = 1),
        ChatItem(
            Kind.Tool, 3, "t1", turn = 1,
            tool = ToolInfo("c1", "bash", """{"command":"ls"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 4, "a1", text = "目录里有这些文件", turn = 1),
        ChatItem(
            Kind.Tool, 5, "t2", turn = 1,
            tool = ToolInfo("c2", "read", """{"file_path":"a.txt"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 6, "a2", text = "最终结论：文件正常", turn = 1),
    )

    @Test
    fun `final folded replies keeps only the last assistant reply per turn`() {
        val items = conversation()
        val all = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "all")
        val final = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "final")
        assertEquals(2, all.count { it is DshChatModel.FlowEntry.AssistantRow })
        val kept = final.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>()
        assertEquals(1, kept.size)
        assertEquals("a2", kept.single().item.key)
    }

    @Test
    fun `final folded replies keeps completed turn process groups (collapsed to summary, not deleted)`() {
        // 文档语义：已结束轮次的过程组不删除，而是由 collapsesToSummary 收成一行摘要。
        val items = conversation()
        val final = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "final")
        val groups = final.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertTrue("completed turn process groups must survive (rendered as one-line summary) in final mode", groups.isNotEmpty())
        assertTrue("the kept group should be closed so collapse applies", groups.any { it.closed })
    }

    @Test
    fun `collapse timing controls process expansion independently of reply preference`() {
        fun expanded(view: String, folded: String, timing: String, closed: Boolean, latest: Boolean, running: Boolean) =
            DshChatModel.TranscriptViewMode.processGroupDefaultExpanded(
                view = view, foldedReplies = folded, collapseTiming = timing, groupClosed = closed,
                isLatestTurn = latest, running = running,
            )
        // 展示部分档运行中也不整组展开：始终按最新 3 行窗口展示，点标题才展开全部
        assertFalse(expanded("partial", "final", "completion", closed = false, latest = true, running = true))
        assertFalse(expanded("partial", "final", "completion", closed = true, latest = true, running = false))
        assertFalse(expanded("partial", "final", "next-input", closed = true, latest = true, running = false))
        assertFalse(expanded("partial", "all", "next-input", closed = true, latest = true, running = false))
        // 全部展示档才默认展开
        assertTrue(expanded("all", "final", "completion", closed = false, latest = true, running = true))
    }

    @Test
    fun `final mode keeps the final answer and does not drop the process group`() {
        // 复现截图：正在处理的一轮里，已完成的工具步骤应保留（收成摘要行），最终回答必须保留。
        val items = conversation()
        val final = DshChatModel.buildFlowEntries(items, sessionRunning = true, transcriptView = "partial", foldedReplies = "final")
        val groups = final.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertTrue("process groups must survive so they can collapse to summary", groups.isNotEmpty())
        val replies = final.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>()
        assertTrue("final answer must survive", replies.any { it.item.key == "a2" })
    }

    @Test
    fun `completion mode clears manual expansion only when collapse is enabled`() {
        fun fn(
            folded: String,
            timing: String,
            closed: Boolean,
            latest: Boolean,
            running: Boolean,
            followedByFormalText: Boolean = false,
        ) =
            DshChatModel.TranscriptViewMode.shouldClearManualExpansionOnClose(
                folded, timing, closed, latest, running, followedByFormalText,
            )
        // 回答已结束（running=false）才清
        assertTrue(fn("final", "completion", true, true, false))
        // 回答仍在流式：不清，继续展示流程
        assertEquals(false, fn("final", "completion", true, true, true))
        // 正式文本已经出现：它之前的旧流程立即清掉手动展开态
        assertTrue(fn("final", "completion", true, true, true, followedByFormalText = true))
        assertEquals(false, fn("final", "completion", false, true, false))
        // next-input：最新轮不清，等不再是最新轮才清（下条消息进来）
        assertEquals(false, fn("final", "next-input", true, true, false))
        assertEquals(false, fn("final", "next-input", true, true, true))
        assertTrue(fn("final", "next-input", true, false, true))
        // 但正式文本是显式收尾点，next-input 下也必须立即收起旧流程
        assertTrue(fn("final", "next-input", true, true, true, followedByFormalText = true))
        // 全部回复只保留所有 Assistant 文本；流程仍按 completion 收起并清掉旧手动展开态
        assertTrue(fn("all", "completion", true, true, false))
    }

    @Test
    fun `every formal reply immediately folds earlier completed tool calls into one row`() {
        val items = listOf(
            ChatItem(Kind.User, 1, "u1", text = "开始构建", turn = 1),
            ChatItem(Kind.Thinking, 2, "th1", text = "先构建", turn = 1),
            ChatItem(
                Kind.Tool, 3, "t1", turn = 1,
                tool = ToolInfo("c1", "bash", """{"command":"./gradlew assembleRelease"}"""),
                toolStatus = ToolStatus.SUCCEEDED,
            ),
            ChatItem(Kind.Assistant, 4, "a1", text = "构建完成，正在核验产物", turn = 1),
            ChatItem(
                Kind.Tool, 5, "t2", turn = 1,
                tool = ToolInfo("c2", "job_output", """{"job_id":"build"}"""),
                toolStatus = ToolStatus.RUNNING,
            ),
        )
        val entries = DshChatModel.buildFlowEntries(
            items, sessionRunning = true, transcriptView = "partial",
            foldedReplies = "all", collapseTiming = "next-input",
        )
        val groups = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertEquals(2, groups.size)
        val oldGroup = groups[0]
        val liveGroup = groups[1]
        assertTrue("formal reply closes the process group before it", oldGroup.closed)
        assertTrue("formal reply marks the preceding process group for one-line collapse", oldGroup.followedByFormalText)
        assertFalse("the process group after the latest reply is still live", liveGroup.closed)
        assertFalse(liveGroup.followedByFormalText)

        val mode = DshChatModel.TranscriptViewMode
        assertTrue(
            "the old group collapses immediately even while the turn is still running",
            mode.collapsesToSummary(
                view = "partial", foldedReplies = "all", collapseTiming = "next-input",
                groupClosed = oldGroup.closed, isLatestTurn = true, running = true,
                expanded = false, followedByFormalText = oldGroup.followedByFormalText,
            ),
        )
        assertFalse(
            "the live group keeps its latest-three-row window",
            mode.collapsesToSummary(
                view = "partial", foldedReplies = "all", collapseTiming = "next-input",
                groupClosed = liveGroup.closed, isLatestTurn = true, running = true,
                expanded = false, followedByFormalText = liveGroup.followedByFormalText,
            ),
        )
        // 正式文本本身保留在流程里，没有被折叠或合并掉。
        assertEquals(
            "a1",
            entries.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>().single().item.key,
        )
    }

    @Test
    fun `reply visibility preference does not disable process folding`() {
        val collapsed = DshChatModel.TranscriptViewMode.collapsesToSummary(
            view = "hidden",
            foldedReplies = "all",
            collapseTiming = "completion",
            groupClosed = true,
            isLatestTurn = true,
            running = false,
            expanded = false,
        )
        assertTrue("all replies only controls assistant visibility; the process still folds", collapsed)
    }

    @Test
    fun `partial mode keeps a three-row window while running and hidden mode stays one line`() {
        assertFalse(
            DshChatModel.TranscriptViewMode.collapsesToSummary(
                view = "partial", foldedReplies = "all", collapseTiming = "completion",
                groupClosed = false, isLatestTurn = true, running = true, expanded = false,
            ),
        )
        assertTrue(
            DshChatModel.TranscriptViewMode.collapsesToSummary(
                view = "hidden", foldedReplies = "all", collapseTiming = "completion",
                groupClosed = false, isLatestTurn = true, running = true, expanded = false,
            ),
        )
        assertEquals(
            3,
            DshChatModel.TranscriptViewMode.liveWindow((1..9).toList(), "partial").size,
        )
        assertTrue(DshChatModel.TranscriptViewMode.liveWindow((1..9).toList(), "hidden").isEmpty())
    }

    @Test
    fun `next input timing keeps every latest reply until a new turn arrives`() {
        val current = DshChatModel.buildFlowEntries(
            conversation(), sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "next-input",
        )
        assertEquals(2, current.count { it is DshChatModel.FlowEntry.AssistantRow })

        val withNextTurn = conversation() + ChatItem(Kind.User, 7, "u2", text = "下一条", turn = 2)
        val folded = DshChatModel.buildFlowEntries(
            withNextTurn, sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "next-input",
        )
        val oldTurnReplies = folded.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>()
            .filter { it.item.turn == 1 }
        assertEquals(1, oldTurnReplies.size)
        assertEquals("a2", oldTurnReplies.single().item.key)
    }

    @Test
    fun `notice retry and compaction rows advance the shared latest turn`() {
        val rows = listOf(
            DshChatModel.FlowEntry.NoticeRow(ChatItem(Kind.Notice, 7, "n2", text = "失败", turn = 2)),
            DshChatModel.FlowEntry.RetryRow(ChatItem(Kind.Retry, 8, "r3", turn = 3)),
            DshChatModel.FlowEntry.CompactionRow(ChatItem(Kind.Compaction, 9, "c4", turn = 4)),
        )
        assertEquals(4, DshChatModel.latestFlowTurn(rows))

        val entries = DshChatModel.buildFlowEntries(
            conversation() + ChatItem(Kind.Notice, 7, "n2", text = "新轮次通知", turn = 2),
            sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "next-input",
        )
        val oldReplies = entries.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>()
            .filter { it.item.turn == 1 }
        assertEquals(1, oldReplies.size)
        assertEquals("a2", oldReplies.single().item.key)
    }

    /**
     * 截图结构：一轮问答里助手边做边说，工具记录被中间回复切成三段，
     * 最终回答是 a3。收成「仅最终回答」时这三段必须并成一条。
     */
    private fun multiGroupConversation(): List<ChatItem> = listOf(
        ChatItem(Kind.User, 1, "u1", text = "改一下登录", turn = 1),
        ChatItem(Kind.Thinking, 2, "th1", text = "先看现有实现", turn = 1),
        ChatItem(
            Kind.Tool, 3, "g1t1", turn = 1,
            tool = ToolInfo("c1", "bash", """{"command":"ls"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(
            Kind.Tool, 4, "g1t2", turn = 1,
            tool = ToolInfo("c2", "read", """{"file_path":"a.kt"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 5, "a1", text = "找到入口了", turn = 1),
        ChatItem(
            Kind.Tool, 6, "g2t1", turn = 1,
            tool = ToolInfo("c3", "edit", """{"file_path":"a.kt"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 7, "a2", text = "改好了，跑一下测试", turn = 1),
        ChatItem(Kind.Thinking, 8, "th3", text = "确认参数校验", turn = 1),
        ChatItem(Kind.Assistant, 9, "a3", text = "完成", turn = 1),
    )

    @Test
    fun `final mode merges every process group of a turn into one summary row`() {
        // 复现截图：一轮里被中间回复隔开的多个过程组，在「仅最终回答」下必须并为一条。
        val entries = DshChatModel.buildFlowEntries(
            multiGroupConversation(), sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "completion",
        )
        val groups = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertEquals("only one process row per turn", 1, groups.size)
        val merged = groups.single()
        assertEquals(1, merged.turn)
        assertTrue("merged row must be closed so it renders as a summary line", merged.closed)
        assertEquals("merged row carries every tool call of the turn", 3, DshChatModel.toolCallCount(merged.members))
        assertEquals(" · 3 次工具调用", DshChatModel.toolCallSummarySuffix(merged.members))
        // 合并后仍按时间顺序铺开全部步骤
        assertEquals(
            listOf("g1t1", "g1t2", "g2t1"),
            merged.members.filterIsInstance<DshChatModel.GroupMember.Tool>().map { it.item.key },
        )
        // 组排在用户消息之后、最终回答之前
        assertEquals(DshChatModel.FlowEntry.UserRow::class.java, entries[0].javaClass)
        assertEquals(DshChatModel.FlowEntry.ProcessGroup::class.java, entries[1].javaClass)
        val reply = entries[2] as DshChatModel.FlowEntry.AssistantRow
        assertEquals("a3", reply.item.key)
        assertEquals(3, entries.size)
    }

    @Test
    fun `all replies keep one process group per burst`() {
        // 「全部回复」不做合并：每条中间回复之间本来就隔着一段流程，分开读更清楚。
        val entries = DshChatModel.buildFlowEntries(
            multiGroupConversation(), sessionRunning = false, transcriptView = "partial",
            foldedReplies = "all", collapseTiming = "completion",
        )
        assertEquals(3, entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>().size)
    }

    @Test
    fun `merge never crosses turn boundaries`() {
        val turn2 = multiGroupConversation().map { it.copy(turn = 2, seq = it.seq + 100, key = "${it.key}#2") }
        val entries = DshChatModel.buildFlowEntries(
            multiGroupConversation() + turn2, sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "completion",
        )
        val groups = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertEquals(2, groups.size)
        assertEquals(setOf(1, 2), groups.map { it.turn }.toSet())
        assertTrue(
            "each merged row keeps only its own turn's calls",
            groups.all { DshChatModel.toolCallCount(it.members) == 3 },
        )
    }

    @Test
    fun `running latest turn still shows live steps instead of one merged row`() {
        // 回答还在产出：中间回复与实时步骤都要看，此时不合并。
        val entries = DshChatModel.buildFlowEntries(
            multiGroupConversation(), sessionRunning = true, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "completion",
        )
        assertEquals(3, entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>().size)
        assertEquals(3, entries.count { it is DshChatModel.FlowEntry.AssistantRow })
    }

    @Test
    fun `deliverables anchor points to the first entry of each turn in newest-first order`() {
        // 展示序（新→旧）：该轮第一次出现的是最终回答（idx 最小，视觉最底部），
        // 产物卡挂在这条之后，视觉上落到回答下方，而不是夹在过程步骤之间。
        val turnsNewToOld = listOf(2, 2, 2, 1, 1, 1)  // turn2 的 [最终回答, 过程, User]，turn1 类似
        val anchor = DshChatModel.deliverablesAnchorByTurn(turnsNewToOld)
        assertEquals(0, anchor[2])  // turn2 最终回答 idx0
        assertEquals(3, anchor[1])  // turn1 最终回答 idx3
    }

    @Test
    fun `process group carries a positive turn so collapse timing can target latest turn`() {
        val items = conversation()
        val entries = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "all")
        val groups = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>()
        assertTrue("expected at least one process group", groups.isNotEmpty())
        // collapseTiming=next-input 的 defaultOpen 判定是 entry.turn > 0 && turn == latestTurn。
        // 只要 group.turn > 0，这项设置就能命中最新轮。
        assertTrue("group turn must be positive for next-input to work", groups.all { it.turn > 0 })
    }
}
