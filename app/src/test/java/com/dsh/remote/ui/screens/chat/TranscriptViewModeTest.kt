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
 * 「Agent 轨迹展示」三档规则：
 * 不展示（折叠为一行）/ 展示部分（最新 3 行）/ 全部展示（全部不折叠）。
 * 不展示与展示部分都可点开查看全部轨迹；思考行单行向左匀速滚动。
 */
class TranscriptViewModeTest {

    @Test
    fun `normalize keeps the three modes and maps retired ones`() {
        val mode = DshChatModel.TranscriptViewMode
        assertEquals("hidden", mode.normalize("hidden"))
        assertEquals("partial", mode.normalize("partial"))
        assertEquals("all", mode.normalize("all"))
        // 旧四档及别名统一收敛到展示部分
        listOf("compact", "standard", "detailed", "verbose", "normal", "expanded").forEach {
            assertEquals("partial", mode.normalize(it))
        }
        assertEquals("partial", mode.normalize(""))
        assertEquals("partial", mode.normalize(null))
        assertEquals("partial", mode.normalize("weird"))
    }

    @Test
    fun `the option list is hidden partial and all`() {
        assertEquals(
            listOf("hidden", "partial", "all"),
            DshChatModel.TranscriptViewMode.ALL_MODES,
        )
    }

    @Test
    fun `collapsed step window is zero hidden three partial and unbounded all`() {
        val mode = DshChatModel.TranscriptViewMode
        assertEquals(0, mode.collapsedStepLimit("hidden"))
        assertEquals(3, mode.collapsedStepLimit("partial"))
        assertEquals(Int.MAX_VALUE, mode.collapsedStepLimit("all"))
        assertEquals(3, mode.collapsedStepLimit("compact"))
    }

    @Test
    fun `thinking rows are always shown and no mode auto expands tool detail`() {
        val mode = DshChatModel.TranscriptViewMode
        mode.ALL_MODES.forEach {
            assertTrue(mode.showsThinkingRows(it))
            assertFalse(mode.autoExpandsToolDetail(it))
            assertFalse("every mode keeps the process group so it can be expanded", mode.hidesToolCalls(it))
        }
    }

    @Test
    fun `every mode carries a concrete render hint`() {
        val mode = DshChatModel.TranscriptViewMode
        mode.ALL_MODES.forEach { view ->
            assertTrue("mode $view hint missing", mode.hint(view).isNotBlank())
        }
        assertTrue(mode.hint("hidden").contains("一行"))
        assertTrue(mode.hint("hidden").contains("展开"))
        assertTrue(mode.hint("partial").contains("3 行"))
        assertTrue(mode.hint("partial").contains("展开"))
        assertTrue(mode.hint("all").contains("不折叠"))
    }

    @Test
    fun `automatic context injections are filtered out of process groups`() {
        val items = listOf(
            ChatItem(
                Kind.Tool, 1, "t1", turn = 1,
                tool = ToolInfo("c1", "bash", """{"command":"ls -la"}"""),
                toolStatus = ToolStatus.RUNNING,
            ),
            ChatItem(Kind.Context, 2, "ctx1", turn = 1, text = "注入的上下文"),
            ChatItem(Kind.Context, 3, "ctx2", turn = 1, text = "time-context"),
        )
        DshChatModel.TranscriptViewMode.ALL_MODES.forEach { view ->
            val group = DshChatModel.buildFlowEntries(items, sessionRunning = true, transcriptView = view)
                .single() as DshChatModel.FlowEntry.ProcessGroup
            assertEquals("view $view must hide automatic context injections", 1, group.members.size)
            assertTrue(group.members.single() is DshChatModel.GroupMember.Tool)
        }
        val contextOnly = listOf(
            ChatItem(Kind.Context, 4, "ctx3", turn = 1, text = "runtime-context"),
            ChatItem(Kind.Context, 5, "ctx4", turn = 1, text = "skill-catalog"),
        )
        assertTrue(DshChatModel.buildFlowEntries(contextOnly, sessionRunning = true, transcriptView = "partial").isEmpty())
    }

    @Test
    fun `single line marquee flattens thinking without losing readable content`() {
        val text = """
            **检查**配置
            ```kotlin
            val answer = 42
            ```
        """.trimIndent()
        val flat = flattenReasoningForMarquee(text)
        assertEquals("检查配置 val answer = 42", flat)
        assertFalse(flat.contains("\n"))
    }

    @Test
    fun `marquee text capping keeps short text intact and bounds long thinking tail`() {
        assertEquals("短思考内容", capMarqueeReasoningText("短思考内容", maxChars = 64))
        val longText = "a".repeat(2000) + "最新结论"
        val capped = capMarqueeReasoningText(longText, maxChars = 80)
        assertTrue(capped.length <= 80)
        assertTrue(capped.startsWith("…"))
        assertTrue(capped.endsWith("最新结论"))
    }

    @Test
    fun `all mode never collapses while hidden collapses immediately and partial closes with formal text`() {
        val mode = DshChatModel.TranscriptViewMode
        assertFalse(mode.collapsesToSummary("all", "all", "completion", true, true, false, false))
        assertTrue(mode.collapsesToSummary("partial", "all", "completion", true, true, false, false))
        assertFalse(mode.collapsesToSummary("partial", "all", "completion", false, true, true, false))
        assertTrue(
            mode.collapsesToSummary(
                "partial", "all", "completion", true, true, true, false,
                followedByFormalText = true,
            ),
        )
        assertFalse(
            mode.collapsesToSummary(
                "partial", "all", "completion", true, true, true, true,
                followedByFormalText = true,
            ),
        )
        assertFalse(
            mode.collapsesToSummary(
                "partial", "all", "next-input", true, true, true, false,
            ),
        )
        assertTrue(
            mode.collapsesToSummary(
                "partial", "all", "next-input", true, true, true, false,
                followedByFormalText = true,
            ),
        )
        assertTrue(mode.collapsesToSummary("hidden", "all", "completion", true, true, false, false))
        assertTrue(mode.collapsesToSummary("hidden", "all", "completion", false, true, true, false))
        assertFalse(mode.collapsesToSummary("hidden", "all", "completion", false, true, true, true))

        assertTrue(mode.processGroupDefaultExpanded("all", "all", "completion", true, false, false))
        assertFalse(mode.processGroupDefaultExpanded("hidden", "all", "completion", true, true, false))
        assertFalse(mode.processGroupDefaultExpanded("partial", "all", "completion", false, true, true))
        assertEquals(3, mode.liveWindow((1..9).toList(), "partial").size)
        assertEquals(emptyList<Int>(), mode.liveWindow((1..9).toList(), "hidden"))
    }

    @Test
    fun `collapsed window always tracks the latest steps`() {
        val mode = DshChatModel.TranscriptViewMode
        val steps = (1..6).toList()
        assertEquals(emptyList<Int>(), mode.latestWindow(steps, "hidden"))
        assertEquals(listOf(4, 5, 6), mode.latestWindow(steps, "partial"))
        assertEquals(steps, mode.latestWindow(steps, "all"))
        assertEquals(listOf(1, 2), mode.latestWindow(listOf(1, 2), "partial"))
    }
}
