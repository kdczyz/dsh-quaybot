package com.dsh.remote.ui.screens.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 输入栏专用卡片区契约：常驻预留 38dp，折叠恒定，展开驱动聊天让位。 */
class InputDockLayoutTest {

    @Test
    fun reservedHeightAppliesEvenWithoutCards() {
        // 无卡（dockAreaPx=0）时仍预留 38dp，聊天记录底部固定留出空位。
        assertEquals(138, inputStackHeightPx(composerPx = 100, dockAreaPx = 0, reservedPx = 38))
    }

    @Test
    fun collapsedDockHeightIsConstant() {
        // 折叠态实际高度（44）≥预留（38）→ 按实际 44 算；内容增减不改这个高度。
        val one = inputStackHeightPx(composerPx = 100, dockAreaPx = 44, reservedPx = 38)
        val many = inputStackHeightPx(composerPx = 100, dockAreaPx = 44, reservedPx = 38)
        assertEquals(one, many)
        assertEquals(144, one)
    }

    @Test
    fun expandedDockHeightDrivesChatRoom() {
        // 展开态上报更大高度（>预留）→ 取实际上报 → padding 变大 → 聊天让出空位。
        val collapsed = inputStackHeightPx(composerPx = 100, dockAreaPx = 44, reservedPx = 38)
        val expanded = inputStackHeightPx(composerPx = 100, dockAreaPx = 38 + 200, reservedPx = 38)
        assertEquals(144, collapsed)
        assertEquals(338, expanded)
        assertTrue(expanded > collapsed)
    }

    @Test
    fun bottomPaddingAddsStableStackToInsets() {
        assertEquals(
            10 + 100 + 16,
            chatBottomContentPaddingPx(
                imeBottomPx = 0, navigationBottomPx = 10,
                inputBarHeightPx = 100, barPaddingPx = 16,
            ),
        )
        // ignoreIme 时忽略键盘高度。
        assertEquals(
            10 + 100 + 16,
            chatBottomContentPaddingPx(
                imeBottomPx = 300, navigationBottomPx = 10,
                inputBarHeightPx = 100, barPaddingPx = 16, ignoreIme = true,
            ),
        )
    }

    @Test
    fun capLatestKeepsTail() {
        assertEquals(listOf(4, 5), capLatest(listOf(1, 2, 3, 4, 5), 2))
        assertEquals(listOf(1, 2), capLatest(listOf(1, 2), 5))
    }

    // ---- 展开外壳形状：折叠是胶囊，展开是圆角长方形，绝不长成圆 ----

    @Test
    fun collapsedShellIsFullCapsule() {
        // 折叠态高约 40px、宽约 800px：半径应等于高/2（完美胶囊），封顶 60dp 不生效。
        assertEquals(20f, dockShellRadiusPx(widthPx = 800f, heightPx = 40f, maxCornerPx = 60f))
        // 矮小卡片：半径同样取短边一半，仍是胶囊。
        assertEquals(18f, dockShellRadiusPx(widthPx = 120f, heightPx = 36f, maxCornerPx = 60f))
    }

    @Test
    fun expandedShellCapsRadiusInsteadOfGrowingRound() {
        // 展开态高逼近宽度（截图：约 590×520）：旧口径半径会到 260 → 整圆、裁字；
        // 新口径封顶 20dp → 圆角长方形，两侧文字完整。
        assertEquals(20f, dockShellRadiusPx(widthPx = 590f, heightPx = 520f, maxCornerPx = 20f))
        // 高度继续增大半径也不再变。
        assertEquals(20f, dockShellRadiusPx(widthPx = 590f, heightPx = 900f, maxCornerPx = 20f))
    }

    @Test
    fun shellRadiusNeverExceedsHalfOfShortSide() {
        // 极窄/极矮时仍受短边约束，不会出现半径 > 半边导致的畸形轮廓。
        val r = dockShellRadiusPx(widthPx = 30f, heightPx = 200f, maxCornerPx = 60f)
        assertTrue(r <= 15f)
        assertEquals(15f, r)
    }

    @Test
    fun shellRadiusIsContinuousAcrossExpansion() {
        // 高度连续变化时半径变化率不超过 0.5（=短边/2 的斜率），全程封顶、无跳变。
        var prev: Float? = null
        for (h in 20..600 step 20) {
            val r = dockShellRadiusPx(widthPx = 600f, heightPx = h.toFloat(), maxCornerPx = 20f)
            assertTrue(r <= 20f) // 始终封顶，绝不随高度涨成圆
            assertTrue(r > 0f)
            prev?.let { assertTrue(r - it <= 10f + 0.0001f) } // 步长 20 → 半径最多 +10
            prev = r
        }
    }

    // ---- 四类胶囊状态机与排队撤回 ----

    @Test
    fun activeDockKindsFollowPriorityOrder() {
        assertEquals(emptyList<DockKind>(), resolveActiveDockKinds(false, false, false, false))
        assertEquals(listOf(DockKind.PLAN), resolveActiveDockKinds(false, false, true, false))
        assertEquals(
            listOf(DockKind.PROCESS, DockKind.QUEUE, DockKind.PLAN, DockKind.GOAL),
            resolveActiveDockKinds(true, true, true, true),
        )
    }

    @Test
    fun expandedDockTogglesAndSwitchesCleanly() {
        val active = listOf(DockKind.PROCESS, DockKind.QUEUE, DockKind.PLAN)
        // 折叠态点击 → 展开对应项
        assertEquals(DockKind.PROCESS, resolveNextExpandedDock(null, DockKind.PROCESS, active))
        // 点击已展开项 → 收起
        assertEquals(null, resolveNextExpandedDock(DockKind.PROCESS, DockKind.PROCESS, active))
        // 展开中点击其他项 → 平滑切换到该项
        assertEquals(DockKind.QUEUE, resolveNextExpandedDock(DockKind.PROCESS, DockKind.QUEUE, active))
        // 点击非活跃项 → 收起
        assertEquals(null, resolveNextExpandedDock(DockKind.PROCESS, DockKind.GOAL, active))
    }

    @Test
    fun pruneExpandedDockOnlyCollapsesWhenExpandedKindDisappears() {
        // 正在看 QUEUE，PROCESS 结束 → 仍保留 QUEUE 展开，不误关
        assertEquals(DockKind.QUEUE, pruneExpandedDock(DockKind.QUEUE, listOf(DockKind.QUEUE)))
        // 正在看 PROCESS，PROCESS 结束 → 自动收起
        assertEquals(null, pruneExpandedDock(DockKind.PROCESS, listOf(DockKind.QUEUE, DockKind.PLAN)))
        // 已折叠保持折叠
        assertEquals(null, pruneExpandedDock(null, listOf(DockKind.GOAL)))
    }

    @Test
    fun mergeRecalledQueueTextPreservesExistingDraft() {
        assertEquals("重新编辑的内容", mergeRecalledQueueText("", "重新编辑的内容"))
        assertEquals("重新编辑的内容", mergeRecalledQueueText("   ", "  重新编辑的内容  "))
        assertEquals("现有草稿\n撤回的内容", mergeRecalledQueueText("现有草稿  ", "撤回的内容"))
        assertEquals("现有草稿", mergeRecalledQueueText("现有草稿", "   "))
    }
}
