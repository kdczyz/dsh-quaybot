package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话栏「倒置列表 + 回到底部箭头 + 窗口化」的纯逻辑单测：
 * - 倒置语义下的「停在最新端」判定（isInvertedListAtLatest）与箭头显隐、autoFollow 同口径；
 * - 窗口切点（chatMessageWindowStart）决定进会话只拍平最新多少条；
 * - 流式稳定前缀切点（streamingStablePrefix）决定每帧只重排哪一段；
 * - 箭头偏移（chatJumpArrowBottomPx）必须永远落在整摞输入栏上方，并随键盘/输入栏长高同步上抬。
 */
class ChatScrollBottomTest {

    // ---- 倒置列表：是否停在最新端 ----

    @Test
    fun initialInvertedStateIsAtLatest() {
        // LazyListState 初值 (0, 0)：索引 0 = 最新一条，偏移 0 = 它贴住视口底边
        assertTrue(isInvertedListAtLatest(firstVisibleIndex = 0, firstVisibleOffsetPx = 0, thresholdPx = 56))
    }

    @Test
    fun smallOffsetInsideToleranceStillCountsAsLatest() {
        // 流式吐字会让同一行在容差内轻微位移，不能因此闪出箭头
        assertTrue(isInvertedListAtLatest(firstVisibleIndex = 0, firstVisibleOffsetPx = 40, thresholdPx = 56))
    }

    @Test
    fun scrolledPastTheNewestRowIsNotLatest() {
        assertFalse(isInvertedListAtLatest(firstVisibleIndex = 0, firstVisibleOffsetPx = 57, thresholdPx = 56))
        // 索引 0 已经整条滚出视口（上翻历史）：一定不在最新端
        assertFalse(isInvertedListAtLatest(firstVisibleIndex = 1, firstVisibleOffsetPx = 0, thresholdPx = 56))
        assertFalse(isInvertedListAtLatest(firstVisibleIndex = 6, firstVisibleOffsetPx = 12, thresholdPx = 56))
    }

    // ---- 正向列表（Codex / Antigravity）：是否停在底部最新端 ----

    @Test
    fun forwardListAtBottomOrEmptyCountsAsLatest() {
        assertTrue(isForwardListAtLatest(0, -1, 0, 1000, canScrollForward = false, thresholdPx = 56))
        assertTrue(isForwardListAtLatest(10, 9, 980, 1000, canScrollForward = false, thresholdPx = 56))
        assertTrue(isForwardListAtLatest(10, 9, 1040, 1000, canScrollForward = true, thresholdPx = 56))
    }

    @Test
    fun forwardListScrolledUpIsNotLatest() {
        assertFalse(isForwardListAtLatest(10, 9, 1057, 1000, canScrollForward = true, thresholdPx = 56))
        assertFalse(isForwardListAtLatest(10, 6, 900, 1000, canScrollForward = true, thresholdPx = 56))
    }

    // ---- 窗口化：进会话只拍平最新一段 ----

    @Test
    fun windowKeepsTheNewestSlice() {
        assertEquals(120, chatMessageWindowStart(total = 200, windowSize = 80))
        // 窗口退化到 0 时至少保留最新一条，绝不把列表切成空的
        assertEquals(199, chatMessageWindowStart(total = 200, windowSize = 0))
    }

    @Test
    fun shortConversationNeedsNoWindow() {
        assertEquals(0, chatMessageWindowStart(total = 50, windowSize = 80))
        assertEquals(0, chatMessageWindowStart(total = 80, windowSize = 80))
    }

    @Test
    fun emptyConversationWindowStartsAtZero() {
        assertEquals(0, chatMessageWindowStart(total = 0, windowSize = 80))
    }

    @Test
    fun windowStepOnlyGrows() {
        // 滑到最旧端时窗口按步长增长，但不会越过总条目数
        val start = chatMessageWindowStart(total = 200, windowSize = ChatMessageWindowInitial + ChatMessageWindowStep)
        assertEquals(40, start)
    }

    // ---- 流式稳定前缀 ----

    @Test
    fun stablePrefixEndsAtLastBlankLine() {
        assertEquals(4, streamingStablePrefix("ab\n\ncd"))
        assertEquals(0, streamingStablePrefix("单段文字\n只有换行"))
        assertEquals(0, streamingStablePrefix(""))
    }

    @Test
    fun stablePrefixTakesTheLastParagraphBoundary() {
        val text = "第一段\n\n第二段\n\n正在写的第三段"
        assertEquals("第一段\n\n第二段\n\n", text.substring(0, streamingStablePrefix(text)))
    }

    // ---- 箭头偏移 ----

    @Test
    fun arrowSitsAboveTheWholeInputStack() {
        val offset = chatJumpArrowBottomPx(
            bottomInsetPx = 0,
            barPaddingPx = 16,
            stackHeightPx = 120,
            gapPx = 10,
        )
        // 输入卡片顶边距页面底边 16 + 120 = 136，箭头底边还要再高 10
        assertEquals(-146, offset)
        assertTrue(-offset > 136)
    }

    @Test
    fun arrowRisesWithKeyboardAndWithTallerInputStack() {
        val idle = chatJumpArrowBottomPx(0, 16, 120, 10)
        val keyboard = chatJumpArrowBottomPx(800, 16, 120, 10)
        val slashMenu = chatJumpArrowBottomPx(0, 16, 260, 10)
        // 键盘弹起时输入栏整体上抬多少，箭头就上抬多少
        assertEquals(idle - 800, keyboard)
        // 斜杠菜单弹出把整摞输入栏撑高多少，箭头就再上抬多少（始终压在菜单上方）
        assertEquals(idle - 140, slashMenu)
    }

    // ---- 倒置列表的物理上下边距与键盘视口 ----

    @Test
    fun reverseListKeepsVisualTopAndBottomPadding() {
        val padding = transcriptPhysicalPadding(PaddingValues(top = 200.dp, bottom = 84.dp))
        // 倒置只改变消息顺序，不改变物理边缘：最早消息上方仍是 200dp，最新下方仍是 84dp。
        assertEquals(200.dp, padding.calculateTopPadding())
        assertEquals(84.dp, padding.calculateBottomPadding())
    }

    @Test
    fun topContentStartsBelowTheWholeTopVeil() {
        // BOT 模式保留顶部形象预留（88 + 88 + 24 = 200dp）；标准模式形象已移除（88 + 24 = 112dp）。
        assertEquals(200.dp, chatContentTopPadding(isBotMode = true))
        assertEquals(112.dp, chatContentTopPadding(isBotMode = false))
        // 顶部雾化带压缩到原高度的一半（156dp → 78dp）后，最早消息仍必须完整落在雾化带下方。
        assertEquals(78.dp, ChatTopFadeHeightDp)
        assertTrue(chatContentTopPadding(isBotMode = false) > ChatTopFadeHeightDp)
    }

    @Test
    fun transcriptBottomPaddingTracksTheInputBar() {
        // 输入栏动画每帧长高，底部留白必须同帧同步，会话内容才随输入框一起上移不被盖住。
        val collapsed = chatBottomContentPaddingPx(0, 100, 120, 16)
        val expanded = chatBottomContentPaddingPx(0, 100, 240, 16)
        assertEquals(expanded - collapsed, 120)
        assertEquals(236, collapsed)
    }

    @Test
    fun keyboardLiftsTranscriptByTheSameDistanceAsTheInputBar() {
        // 输入栏底部偏移从 -100 变为 -800（上移 700px），列表底部留白也必须 +700px。
        val idle = chatBottomContentPaddingPx(100, 100, 120, 16)
        val keyboard = chatBottomContentPaddingPx(800, 100, 120, 16)
        assertEquals(idle + 700, keyboard)
    }

    @Test
    fun sidebarAndSmallImeDoNotDoubleCountTheNavigationBar() {
        // 键盘比导航栏矮（尚未覆盖）时取导航栏高度，不重复叠加。
        assertEquals(
            chatBottomContentPaddingPx(100, 100, 120, 16),
            chatBottomContentPaddingPx(80, 100, 120, 16),
        )
        // 侧边栏激活时忽略键盘高度：侧栏搜索框弹键盘不会误抬主会话页。
        assertEquals(
            chatBottomContentPaddingPx(100, 100, 120, 16),
            chatBottomContentPaddingPx(800, 100, 120, 16, ignoreIme = true),
        )
    }
}