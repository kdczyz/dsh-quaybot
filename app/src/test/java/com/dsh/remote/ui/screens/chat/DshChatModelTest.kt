package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.ChatTranscript.ChatItem
import com.dsh.remote.gateway.ChatTranscript.Kind
import com.dsh.remote.gateway.ChatTranscript.ToolInfo
import com.dsh.remote.gateway.ChatTranscript.ToolStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DshChatModelTest {

    @Test
    fun `closed process group composes official DSH Chinese titles`() {
        val bashOnly = listOf(
            ChatItem(Kind.Tool, 1, "t1", turn = 1, tool = ToolInfo("c1", "bash", """{"command":"ls"}"""), toolStatus = ToolStatus.SUCCEEDED),
        )
        val entries1 = DshChatModel.buildFlowEntries(bashOnly, sessionRunning = false)
        assertEquals(1, entries1.size)
        val g1 = entries1[0] as DshChatModel.FlowEntry.ProcessGroup
        assertTrue(g1.closed)
        assertEquals("执行了命令", g1.title)

        val bashAndEdit = listOf(
            ChatItem(Kind.Tool, 1, "t1", turn = 1, tool = ToolInfo("c1", "bash", "{}"), toolStatus = ToolStatus.SUCCEEDED),
            ChatItem(Kind.Tool, 2, "t2", turn = 1, tool = ToolInfo("c2", "edit", "{}"), toolStatus = ToolStatus.SUCCEEDED),
        )
        val g2 = DshChatModel.buildFlowEntries(bashAndEdit, sessionRunning = false)[0] as DshChatModel.FlowEntry.ProcessGroup
        assertEquals("执行了命令并修改了文件", g2.title)

        val readAndSearch = listOf(
            ChatItem(Kind.Tool, 1, "t1", turn = 1, tool = ToolInfo("c1", "read", "{}"), toolStatus = ToolStatus.SUCCEEDED),
            ChatItem(Kind.Tool, 2, "t2", turn = 1, tool = ToolInfo("c2", "grep", "{}"), toolStatus = ToolStatus.SUCCEEDED),
        )
        val g3 = DshChatModel.buildFlowEntries(readAndSearch, sessionRunning = false)[0] as DshChatModel.FlowEntry.ProcessGroup
        assertEquals("已读取文件并搜索代码", g3.title)
    }

    @Test
    fun `assistant reply splits consecutive process groups`() {
        val items = listOf(
            ChatItem(Kind.User, 1, "u1", text = "帮我查一下", turn = 1),
            ChatItem(Kind.Thinking, 2, "th1", text = "先看看目录", turn = 1),
            ChatItem(Kind.Tool, 3, "t1", turn = 1, tool = ToolInfo("c1", "bash", """{"description":"列目录"}"""), toolStatus = ToolStatus.SUCCEEDED),
            ChatItem(Kind.Assistant, 4, "a1", text = "我看到代码了，下面修改：", turn = 1),
            ChatItem(Kind.Tool, 5, "t2", turn = 1, tool = ToolInfo("c2", "web_search", """{"queries":["deepseek harness"]}"""), toolStatus = ToolStatus.RUNNING),
        )
        val entries = DshChatModel.buildFlowEntries(items, sessionRunning = true, transcriptView = "partial")
        assertEquals(4, entries.size)
        assertTrue(entries[0] is DshChatModel.FlowEntry.UserRow)
        val firstGroup = entries[1] as DshChatModel.FlowEntry.ProcessGroup
        assertTrue(firstGroup.closed)
        assertTrue("a formal reply after the group starts its one-line collapse", firstGroup.followedByFormalText)
        assertEquals("执行了命令", firstGroup.title)
        assertTrue(entries[2] is DshChatModel.FlowEntry.AssistantRow)
        val liveGroup = entries[3] as DshChatModel.FlowEntry.ProcessGroup
        assertFalse(liveGroup.closed)
        assertFalse("the group after the latest reply is still the live trajectory", liveGroup.followedByFormalText)
        assertEquals("正在搜索网页", liveGroup.title)
        assertEquals("deepseek harness", liveGroup.detail)
    }

    @Test
    fun `web search and fetch cards parse real DSH meta`() {
        val meta = Json.parseToJsonElement(
            """{"truncated":false,"answer":"DSH 是插件化 Agent 框架","sources":[{"url":"https://github.com/deepseek-ai/deepseek-harness","title":"DeepSeek Harness","snippet":"Everything is a plugin","publishedAt":"2026-11-01"}]}"""
        ).jsonObject
        val item = ChatItem(
            Kind.Tool, 1, "tw1",
            tool = ToolInfo("cw1", "web_search", """{"queries":["deepseek-harness"]}"""),
            toolStatus = ToolStatus.SUCCEEDED,
            toolMeta = meta,
        )
        val card = DshChatModel.webSearchCard(item)
        assertNotNull(card)
        assertEquals(listOf("deepseek-harness"), card!!.queries)
        assertEquals("DSH 是插件化 Agent 框架", card.answer)
        assertEquals(1, card.sources.size)
        assertEquals("DeepSeek Harness", card.sources[0].title)
    }

    @Test
    fun `reasoning text strips signature tag`() {
        val raw = "<signature>abc123==</signature>\n\n先检查配置"
        assertEquals("先检查配置", ChatTranscript.reasoningText(raw))
        assertEquals("", ChatTranscript.reasoningText("<signature>partial"))
    }

    @Test
    fun `uniqueKeysFor disambiguates duplicates and blank keys while keeping first stable`() {
        val keys = uniqueKeysFor(listOf("a", "a", "", "b", "", "a")) { it }
        assertEquals(listOf("a", "a#1", "blank#2", "b", "blank#4", "a#2"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `trajectory ledger groups turns computes tool duration and filters by kind and query`() {
        fun ev(seq: Int, time: Long, type: String, body: String) = ChatTranscript.Event(
            seq = seq,
            type = type,
            time = time,
            data = Json.parseToJsonElement(body).jsonObject,
        )
        val events = listOf(
            ev(1, 1000L, "turn/start", """{"turn":1}"""),
            ev(2, 1010L, "user/message", """{"turn":1,"source":{"kind":"user"},"content":[{"type":"text","text":"查一下文件"}]}"""),
            ev(3, 1100L, "step/start", """{"turn":1,"step":1}"""),
            ev(4, 1600L, "assistant/message", """{"turn":1,"step":1,"usage":{"inputTokens":120,"outputTokens":45,"reasoningTokens":10},"message":{"content":[{"type":"reasoning","text":"先列目录"},{"type":"tool-call","id":"c1","name":"bash","arguments":"{}"}]}}"""),
            ev(5, 1610L, "tool/call", """{"turn":1,"step":1,"callId":"c1","name":"bash","arguments":"{\"command\":\"ls\"}"}"""),
            ev(6, 1950L, "tool/result", """{"turn":1,"step":1,"message":{"toolCallId":"c1","isError":false,"content":[{"type":"text","text":"README.md"}]}}"""),
            ev(7, 2000L, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
        )
        val ledger = TrajectoryModel.build(events, emptyList())
        assertEquals(1, ledger.turns.size)
        assertEquals(1, ledger.callCount)
        assertEquals(0, ledger.errorCount)
        val turn = ledger.turns.first()
        assertEquals(3, turn.records.size)
        val modelRec = turn.records.first { it.kind == TrajectoryModel.RecordKind.MODEL }
        assertEquals(500L, modelRec.durationMs)
        assertEquals(120, modelRec.inputTokens)
        assertEquals(45, modelRec.outputTokens)
        assertEquals(10, modelRec.thinkTokens)
        val toolRec = turn.records.first { it.kind == TrajectoryModel.RecordKind.TOOL }
        assertEquals(340L, toolRec.durationMs)
        assertTrue(toolRec.matchesQuery("README"))
        assertTrue(toolRec.matchesFilter(TrajectoryModel.RecordFilter.TOOL))
        assertFalse(toolRec.matchesFilter(TrajectoryModel.RecordFilter.MODEL))
    }

    @Test
    fun `final folded replies hides intermediate assistant bubbles in completed turn`() {
        val items = listOf(
            ChatTranscript.ChatItem(ChatTranscript.Kind.User, seq = 1, key = "u1", text = "hi", turn = 1),
            ChatTranscript.ChatItem(ChatTranscript.Kind.Assistant, seq = 2, key = "a1", text = "先检查一下", turn = 1),
            ChatTranscript.ChatItem(
                ChatTranscript.Kind.Tool, seq = 3, key = "t1", turn = 1,
                tool = ChatTranscript.ToolInfo("c1", "read", "{}"),
                toolStatus = ChatTranscript.ToolStatus.SUCCEEDED,
            ),
            ChatTranscript.ChatItem(ChatTranscript.Kind.Assistant, seq = 4, key = "a2", text = "检查完毕，这是最终结论", turn = 1),
        )
        val allEntries = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "all")
        val finalOnlyEntries = DshChatModel.buildFlowEntries(items, sessionRunning = false, transcriptView = "partial", foldedReplies = "final")
        assertEquals(2, allEntries.count { it is DshChatModel.FlowEntry.AssistantRow })
        val kept = finalOnlyEntries.filterIsInstance<DshChatModel.FlowEntry.AssistantRow>()
        assertEquals(1, kept.size)
        assertEquals("a2", kept.single().item.key)
    }

    @Test
    fun `buildFlowEntries reuses cached historical prefix while streaming active turn`() {
        val turn1User = ChatItem(Kind.User, seq = 1, key = "u1", text = "第一轮问题", turn = 1)
        val turn1Tool = ChatItem(
            Kind.Tool, seq = 2, key = "t1", turn = 1,
            tool = ToolInfo("c1", "bash", """{"command":"pwd"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        )
        val turn1Reply = ChatItem(Kind.Assistant, seq = 3, key = "a1", text = "第一轮回答", turn = 1)
        val turn2User = ChatItem(Kind.User, seq = 4, key = "u2", text = "第二轮流式问题", turn = 2)

        val frame1 = listOf(
            turn1User, turn1Tool, turn1Reply, turn2User,
            ChatItem(Kind.Assistant, seq = -1, key = "d:att1", text = "正在", streaming = true, turn = 2),
        )
        val frame2 = listOf(
            turn1User, turn1Tool, turn1Reply, turn2User,
            ChatItem(Kind.Assistant, seq = -1, key = "d:att1", text = "正在流式回复中…", streaming = true, turn = 2),
        )

        val entries1 = DshChatModel.buildFlowEntries(frame1, sessionRunning = true)
        val entries2 = DshChatModel.buildFlowEntries(frame2, sessionRunning = true)

        assertEquals(5, entries1.size)
        assertEquals(5, entries2.size)
        // 第一轮的历史条目引用在流式逐帧更新期间应当直接命中缓存复用
        assertTrue(entries1[0] === entries2[0])
        assertTrue(entries1[1] === entries2[1])
        assertTrue(entries1[2] === entries2[2])
        assertTrue((entries2[1] as DshChatModel.FlowEntry.ProcessGroup).followedByFormalText)
        assertEquals("正在流式回复中…", (entries2[4] as DshChatModel.FlowEntry.AssistantRow).item.text)
    }

    @Test
    fun `raw item window keeps newest logical rows and whole boundary process group`() {
        val items = buildList {
            add(ChatItem(Kind.User, 1, "u1", text = "old", turn = 1))
            repeat(100) { n ->
                add(ChatItem(Kind.Tool, 10 + n, "t$n", turn = 1, tool = ToolInfo("c$n", "read", "{}")))
            }
            add(ChatItem(Kind.Assistant, 200, "a1", text = "old reply", turn = 1))
            add(ChatItem(Kind.User, 201, "u2", text = "new", turn = 2))
            add(ChatItem(Kind.Thinking, 202, "th2", text = "thinking", turn = 2))
            add(ChatItem(Kind.Tool, 203, "t-new", turn = 2, tool = ToolInfo("new", "bash", "{}")))
        }

        // 最新三行 = u2 + 当前过程组 + a1；更早的百步过程组完全在窗外。
        assertEquals(101, DshChatModel.flowItemWindowStart(items, maxFlowEntries = 3))
        // 最新两行落在同一个新过程组里时，从 u2 开始；不把过程组裁成半组。
        assertEquals(102, DshChatModel.flowItemWindowStart(items, maxFlowEntries = 2))
        assertEquals(0, DshChatModel.flowItemWindowStart(items, maxFlowEntries = 20))
    }

    // ---- 轻量错误判定：工具行/过程组每帧都要判，不能构造完整卡片 ----

    @Test
    fun `toolHasError reads only status enum and lightweight meta fields`() {
        // FAILED / DENIED 直接判错，无需 tool 信息
        assertTrue(DshChatModel.toolHasError(ChatItem(Kind.Tool, 1, "t1", toolStatus = ToolStatus.FAILED)))
        assertTrue(DshChatModel.toolHasError(ChatItem(Kind.Tool, 2, "t2", toolStatus = ToolStatus.DENIED)))
        // 成功态无错误
        assertFalse(
            DshChatModel.toolHasError(
                ChatItem(Kind.Tool, 3, "t3", tool = ToolInfo("c3", "bash", "{}"), toolStatus = ToolStatus.SUCCEEDED),
            ),
        )
    }

    @Test
    fun `toolHasError detects nonzero exit code and http error from meta`() {
        val badExit = Json.parseToJsonElement("""{"exitCode":2}""").jsonObject
        assertTrue(
            DshChatModel.toolHasError(
                ChatItem(Kind.Tool, 4, "t4", tool = ToolInfo("c4", "bash", "{}"), toolStatus = ToolStatus.SUCCEEDED, toolMeta = badExit),
            ),
        )
        val http500 = Json.parseToJsonElement("""{"statusCode":500}""").jsonObject
        assertTrue(
            DshChatModel.toolHasError(
                ChatItem(Kind.Tool, 5, "t5", tool = ToolInfo("c5", "web_fetch", "{}"), toolStatus = ToolStatus.SUCCEEDED, toolMeta = http500),
            ),
        )
        val http200 = Json.parseToJsonElement("""{"statusCode":200}""").jsonObject
        assertFalse(
            DshChatModel.toolHasError(
                ChatItem(Kind.Tool, 6, "t6", tool = ToolInfo("c6", "web_fetch", "{}"), toolStatus = ToolStatus.SUCCEEDED, toolMeta = http200),
            ),
        )
    }
}
