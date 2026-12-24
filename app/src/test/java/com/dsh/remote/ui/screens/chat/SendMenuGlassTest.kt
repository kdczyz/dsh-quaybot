package com.dsh.remote.ui.screens.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.dsh.remote.gateway.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * 发送菜单玻璃卡片回归：
 * - 运行中 + 有草稿 → 点发送按钮展开「插话 / 排队 / 分叉发送 / 中断会话」四项；
 * - 每一项把草稿交给对应的发送模式 / 中断回调；
 * - 空闲或有附件上传中时，发送按钮不进入菜单态（节点不存在）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class SendMenuGlassTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun composeRunningComposer(
        onMode: (String, String?) -> Unit = { _, _ -> },
        onFork: (String) -> Unit = {},
        onCancel: () -> Unit = {},
    ) {
        composeRule.setContent {
            ReplicaInputBar(
                input = "补充说明",
                onInputChange = {},
                onSend = {},
                onSendWithMode = onMode,
                onSendFork = onFork,
                onCancel = onCancel,
                isRunning = true,
                promptMode = "steer",
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun runningDraftOpensFourItemMenu() {
        composeRunningComposer()
        composeRule.onNodeWithContentDescription("展开发送选项").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("插话").assertIsDisplayed()
        composeRule.onNodeWithText("排队").assertIsDisplayed()
        composeRule.onNodeWithText("分叉发送").assertIsDisplayed()
        composeRule.onNodeWithText("中断会话").assertIsDisplayed()
    }

    @Test
    fun steerAndQueueItemsSendWithMode() {
        var sent = ""
        var mode: String? = null
        composeRunningComposer(onMode = { text, m ->
            sent = text
            mode = m
        })
        composeRule.onNodeWithContentDescription("展开发送选项").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("插话").performClick()
        composeRule.waitForIdle()
        assertEquals("补充说明", sent)
        assertEquals("steer", mode)

        sent = ""
        mode = null
        composeRule.onNodeWithContentDescription("展开发送选项").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("排队").performClick()
        composeRule.waitForIdle()
        assertEquals("补充说明", sent)
        assertEquals("queue", mode)
    }

    @Test
    fun forkAndStopItemsInvokeCallbacks() {
        var forkText = ""
        var cancelled = false
        composeRunningComposer(
            onFork = { forkText = it },
            onCancel = { cancelled = true },
        )
        composeRule.onNodeWithContentDescription("展开发送选项").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("分叉发送").performClick()
        composeRule.waitForIdle()
        assertEquals("补充说明", forkText)

        composeRule.onNodeWithContentDescription("展开发送选项").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("中断会话").performClick()
        composeRule.waitForIdle()
        assertTrue(cancelled)
    }

    @Test
    fun idleComposerDoesNotShowMenuButton() {
        composeRule.setContent {
            ReplicaInputBar(
                input = "",
                onInputChange = {},
                onSend = {},
                isRunning = false,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("展开发送选项").assertDoesNotExist()
        composeRule.onNodeWithText("插话").assertDoesNotExist()
    }

    @Test
    fun openingMenuKeepsInputFocusAndPickingItemReleasesIt() {
        composeRunningComposer()
        // 先聚焦输入框（模拟键盘已打开、光标在草稿里）
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()

        // 点发送按钮展开卡片：输入框保持焦点（软键盘不收起）
        composeRule.onNodeWithContentDescription("展开发送选项").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("插话").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()

        // 点卡片里的菜单项之后才释放焦点（随之收起键盘）
        composeRule.onNodeWithText("排队").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun runningDraftKeepsDirectStopButtonClickable() {
        var cancelled = 0
        composeRunningComposer(onCancel = { cancelled++ })
        // 运行中即使输入框有草稿，直达停止按钮仍应常驻可见可点击，不必先点开四选菜单
        composeRule.onNodeWithContentDescription("停止").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, cancelled)
    }

    @Test
    fun singleQueuedItemOffersDirectSteerInCollapsedAndExpandedDock() {
        var steeredId = ""
        composeRule.setContent {
            ReplicaInputBar(
                input = "",
                onInputChange = {},
                onSend = {},
                isRunning = true,
                queuedItems = listOf(
                    LiveSession.QueuedMessageItem(
                        id = "q-item-1",
                        text = "请先检查日志",
                        placement = "queued",
                        editable = true,
                    ),
                ),
                onSteerQueuedItem = { steeredId = it },
            )
        }
        composeRule.waitForIdle()

        // 只有 1 条排队消息时，折叠态胶囊右侧即可一键插话
        composeRule.onNodeWithText("插话").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("q-item-1", steeredId)

        // 展开队列面板后，行内同样提供单条插话按钮
        steeredId = ""
        composeRule.onNodeWithText("请先检查日志").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("插话")[0].performClick()
        composeRule.waitForIdle()
        assertEquals("q-item-1", steeredId)
    }

    @Test
    fun secondarySlotAndSendMenuToggleHelpersMatchContract() {
        assertEquals(
            ComposerSecondarySlot.STOP,
            resolveComposerSecondarySlot(isRunning = true, expanded = true, runningWithDraft = true),
        )
        assertEquals(
            ComposerSecondarySlot.MIC,
            resolveComposerSecondarySlot(isRunning = false, expanded = false, runningWithDraft = false),
        )
        assertEquals(
            ComposerSecondarySlot.NONE,
            resolveComposerSecondarySlot(isRunning = true, expanded = false, runningWithDraft = false),
        )
        assertEquals(false, resolveSendMenuToggle(menuExpanded = true, menuMounted = true))
        assertNull(resolveSendMenuToggle(menuExpanded = false, menuMounted = true))
        assertEquals(true, resolveSendMenuToggle(menuExpanded = false, menuMounted = false))
    }
}
