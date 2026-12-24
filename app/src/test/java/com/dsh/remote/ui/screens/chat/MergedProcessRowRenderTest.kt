package com.dsh.remote.ui.screens.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.dsh.remote.gateway.ChatTranscript.ChatItem
import com.dsh.remote.gateway.ChatTranscript.Kind
import com.dsh.remote.gateway.ChatTranscript.ToolInfo
import com.dsh.remote.gateway.ChatTranscript.ToolStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * 渲染层验收：截图里那一屏「修改了文件 · N 次工具调用」必须在「仅最终回答」下只剩一条。
 *
 * 只测模型不够——真正的问题出在列表把多组分别铺成多行，所以这里直接渲染过程组。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MergedProcessRowRenderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun turnWithThreeBursts(): List<ChatItem> = listOf(
        ChatItem(Kind.User, 1, "u1", text = "改一下登录", turn = 1),
        ChatItem(
            Kind.Tool, 2, "t1", turn = 1,
            tool = ToolInfo("c1", "edit", """{"file_path":"a.kt"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 3, "a1", text = "改好了", turn = 1),
        ChatItem(
            Kind.Tool, 4, "t2", turn = 1,
            tool = ToolInfo("c2", "bash", """{"command":"pytest"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 5, "a2", text = "测试通过", turn = 1),
        ChatItem(
            Kind.Tool, 6, "t3", turn = 1,
            tool = ToolInfo("c3", "read", """{"file_path":"b.kt"}"""),
            toolStatus = ToolStatus.SUCCEEDED,
        ),
        ChatItem(Kind.Assistant, 7, "a3", text = "完成", turn = 1),
    )

    @Test
    fun `final mode renders a single collapsed summary row for the whole turn`() {
        val entries = DshChatModel.buildFlowEntries(
            turnWithThreeBursts(), sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "completion",
        )
        val group = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>().single()

        composeRule.setContent {
            MaterialTheme {
                DshProcessGroupRow(
                    group = group,
                    expanded = false,
                    onToggle = {},
                    expandedTools = mutableStateMapOf(),
                    light = true,
                    view = "partial",
                    collapseToSummary = true,
                )
            }
        }

        // 整轮 3 次调用收在一条摘要行上
        composeRule.onNodeWithText("· 3 次工具调用", substring = true).assertExists()
        composeRule.onAllNodesWithText("次工具调用", substring = true).assertCountEquals(1)
        // 收起态不铺步骤行：工具卡标题不该出现
        composeRule.onAllNodesWithText("编辑", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("运行命令", substring = true).assertCountEquals(0)
    }

    @Test
    fun `expanding the merged summary lays out every step at once`() {
        val entries = DshChatModel.buildFlowEntries(
            turnWithThreeBursts(), sessionRunning = false, transcriptView = "partial",
            foldedReplies = "final", collapseTiming = "completion",
        )
        val group = entries.filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>().single()

        composeRule.setContent {
            MaterialTheme {
                DshProcessGroupRow(
                    group = group,
                    expanded = true,
                    onToggle = {},
                    expandedTools = mutableStateMapOf("c1" to true, "c2" to true, "c3" to true),
                    light = true,
                    view = "partial",
                    collapseToSummary = false,
                )
            }
        }

        // 三组步骤在同一行里按时间顺序铺开，摘要计数让位给步骤列表：
        // 标题汇总三类动作，三条步骤各自带自己的目标
        composeRule.onNodeWithText("修改了文件，执行了命令，已读取文件", substring = true).assertExists()
        composeRule.onAllNodesWithText("a.kt", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("pytest", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("b.kt", substring = true).assertCountEquals(1)
    }

    @Test
    fun `three display modes keep context injections hidden and honor the step window`() {
        val items = buildList {
            add(ChatItem(Kind.Context, 1, "ctx1", turn = 1, text = "<runtime-context>hidden</runtime-context>"))
            for (i in 1..5) {
                add(
                    ChatItem(
                        Kind.Tool, i + 1, "t$i", turn = 1,
                        tool = ToolInfo("c$i", "bash", """{"command":"cmd$i"}"""),
                        toolStatus = ToolStatus.SUCCEEDED,
                    ),
                )
            }
        }
        val group = DshChatModel.buildFlowEntries(
            items, sessionRunning = false, transcriptView = "partial",
            foldedReplies = "all", collapseTiming = "completion",
        ).filterIsInstance<DshChatModel.FlowEntry.ProcessGroup>().single()
        val expanded = mutableStateOf(false)
        val view = mutableStateOf("partial")

        composeRule.setContent {
            MaterialTheme {
                DshProcessGroupRow(
                    group = group,
                    expanded = expanded.value,
                    onToggle = { expanded.value = !expanded.value },
                    expandedTools = mutableStateMapOf(),
                    light = true,
                    view = view.value,
                    collapseToSummary = view.value == "hidden" && !expanded.value,
                )
            }
        }

        // 展示部分：折叠态只铺最新 3 步，自动上下文注入不出现。
        composeRule.onAllNodesWithText("hidden", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("cmd1", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("cmd2", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("cmd3", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("cmd5", substring = true).assertCountEquals(1)
        composeRule.onNodeWithText("5步 · 还有2步", substring = true).assertExists()

        // 不展示：折叠为一行摘要；点击展开后铺出全部 5 步。
        composeRule.runOnIdle {
            view.value = "hidden"
            expanded.value = false
        }
        composeRule.onAllNodesWithText("cmd5", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("· 5 次工具调用", substring = true).assertExists()

        composeRule.runOnIdle { expanded.value = true }
        composeRule.onAllNodesWithText("cmd1", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("cmd5", substring = true).assertCountEquals(1)

        // 全部展示：即使把展开态置回 false，也完整铺开。
        composeRule.runOnIdle {
            view.value = "all"
            expanded.value = false
        }
        composeRule.onAllNodesWithText("cmd1", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("cmd5", substring = true).assertCountEquals(1)
    }
}
