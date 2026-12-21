package com.dsh.remote.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 侧边栏松手落位判定：双条件（速度 400px/s / 50% 位置阈值）+ 两次滑动规则。 */
class SidebarSettleTest {

    private val width = 1000f
    private val screenWidth = 1220f
    private fun target(
        current: Float,
        velocity: Float = 0f,
        start: Float = 0f,
        lock: Int = 0,
        allowFullscreen: Boolean = false,
    ) = resolveSidebarTargetPx(
        currentPx = current,
        velocityPx = velocity,
        startPx = start,
        sideLock = lock,
        sidebarWidthPx = width,
        rightSidebarWidthPx = width,
        screenWidthPx = screenWidth,
        allowFullscreen = allowFullscreen,
    )

    @Test
    fun slow_drag_from_closed_uses_half_width_threshold() {
        assertEquals(0f, target(current = 400f, lock = 1), 0f)
        assertEquals(width, target(current = 600f, lock = 1), 0f)
        assertEquals(0f, target(current = -400f, lock = -1), 0f)
        assertEquals(-width, target(current = -600f, lock = -1), 0f)
    }

    @Test
    fun fling_opens_even_with_short_distance() {
        assertEquals(width, target(current = 100f, velocity = 500f, lock = 1), 0f)
        assertEquals(-width, target(current = -100f, velocity = -500f, lock = -1), 0f)
    }

    @Test
    fun fling_velocity_threshold_boundary_is_exclusive() {
        // 400px/s 恰好等于阈值时不按甩动处理，回到 50% 位置判定
        assertEquals(0f, target(current = 100f, velocity = 400f, lock = 1), 0f)
    }

    @Test
    fun slow_drag_from_open_left_uses_nearest_anchor() {
        assertEquals(width, target(current = 600f, start = width), 0f)
        assertEquals(0f, target(current = 400f, start = width), 0f)
    }

    @Test
    fun fling_from_open_left_closes_only_to_center() {
        assertEquals(0f, target(current = 800f, velocity = -500f, start = width), 0f)
        // 已经贴边继续向外甩：没有更外侧锚点，保持展开
        assertEquals(width, target(current = width, velocity = 500f, start = width), 0f)
    }

    @Test
    fun two_swipe_rule_never_crosses_to_other_sidebar() {
        // 从中间页向右拖（左栏方向锁 +1），反向甩动也只能回到中间页，不能直接开右栏
        assertEquals(0f, target(current = 50f, velocity = -800f, start = 0f, lock = 1), 0f)
        // 从中间页向左拖（右栏方向锁 -1），反向甩动也只能回到中间页
        assertEquals(0f, target(current = -50f, velocity = 800f, start = 0f, lock = -1), 0f)
        // 从右栏起手同样只能回中间页或留在右栏
        assertEquals(0f, target(current = -200f, velocity = 800f, start = -width), 0f)
        assertEquals(-width, target(current = -800f, velocity = -500f, start = -width), 0f)
    }

    @Test
    fun sidebar_reveal_fraction_is_mutually_exclusive_between_left_and_right() {
        // 居中收起：左右都为 0
        assertEquals(0f, resolveSidebarRevealFraction(0f, width, isRightSide = false), 0f)
        assertEquals(0f, resolveSidebarRevealFraction(0f, width, isRightSide = true), 0f)
        // 打开左侧栏（正向偏移）：仅左栏展开，右栏恒为 0（绝不叠在左栏上）
        assertEquals(0.5f, resolveSidebarRevealFraction(500f, width, isRightSide = false), 1e-4f)
        assertEquals(0f, resolveSidebarRevealFraction(500f, width, isRightSide = true), 0f)
        assertEquals(1f, resolveSidebarRevealFraction(width, width, isRightSide = false), 0f)
        assertEquals(0f, resolveSidebarRevealFraction(width, width, isRightSide = true), 0f)
        // 打开右侧栏（负向偏移）：仅右栏展开，左栏恒为 0
        assertEquals(0f, resolveSidebarRevealFraction(-500f, width, isRightSide = false), 0f)
        assertEquals(0.5f, resolveSidebarRevealFraction(-500f, width, isRightSide = true), 1e-4f)
        assertEquals(0f, resolveSidebarRevealFraction(-width, width, isRightSide = false), 0f)
        assertEquals(1f, resolveSidebarRevealFraction(-width, width, isRightSide = true), 0f)
    }

    @Test
    fun closing_one_sidebar_allows_immediate_swipe_to_opposite_sidebar() {
        // 左栏已触发关闭（showLeft=false），即使动画还剩 +30px 尾巴，向左划立刻按中间页起手锁定右栏（-1）
        val startRight = resolveSwipeStartState(
            showLeft = false,
            showRight = false,
            currentOffsetPx = 30f,
            swipeDirection = -1,
        )
        assertEquals(0f, startRight.startOffsetPx, 0f)
        assertEquals(-1, startRight.sideLock)
        // 带残余 +30px 向左快速甩动，直接打开右栏，而不是被吸回 0
        assertEquals(
            -width,
            target(current = 30f, velocity = -800f, start = startRight.startOffsetPx, lock = startRight.sideLock),
            0f,
        )

        // 右栏已触发关闭（showRight=false），即使动画还剩 -30px 尾巴，向右划立刻锁定左栏（+1）并能直接甩开
        val startLeft = resolveSwipeStartState(
            showLeft = false,
            showRight = false,
            currentOffsetPx = -30f,
            swipeDirection = 1,
        )
        assertEquals(0f, startLeft.startOffsetPx, 0f)
        assertEquals(1, startLeft.sideLock)
        assertEquals(
            width,
            target(current = -30f, velocity = 800f, start = startLeft.startOffsetPx, lock = startLeft.sideLock),
            0f,
        )

        // 左栏仍明确处于打开态时起手：仍锁死在左栏侧，单次不松手不会误滑穿到右栏
        val fromOpenLeft = resolveSwipeStartState(
            showLeft = true,
            showRight = false,
            currentOffsetPx = width,
            swipeDirection = -1,
        )
        assertEquals(1, fromOpenLeft.sideLock)
        assertEquals(
            0f,
            target(current = 200f, velocity = -800f, start = fromOpenLeft.startOffsetPx, lock = fromOpenLeft.sideLock),
            0f,
        )
    }

    @Test
    fun second_drag_from_open_sidebar_expands_to_fullscreen_on_both_sides() {
        // 首次从中间页展开：allowFullscreen=false，再怎么甩也只停在常规 82%（不误进全屏）
        val fromClosedLeft = resolveSwipeStartState(showLeft = false, showRight = false, currentOffsetPx = 0f, swipeDirection = 1)
        assertEquals(false, fromClosedLeft.allowFullscreen)
        assertEquals(width, target(current = 600f, velocity = 1200f, start = 0f, lock = 1, allowFullscreen = false), 0f)
        assertEquals(-width, target(current = -600f, velocity = -1200f, start = 0f, lock = -1, allowFullscreen = false), 0f)

        // 左栏已展开后再次拖拽：allowFullscreen=true
        val fromOpenLeft = resolveSwipeStartState(showLeft = true, showRight = false, currentOffsetPx = width, swipeDirection = 1)
        assertEquals(true, fromOpenLeft.allowFullscreen)
        // 向右甩直接进全屏
        assertEquals(screenWidth, target(current = width + 20f, velocity = 600f, start = width, lock = 1, allowFullscreen = true), 0f)
        // 慢拖过 45% 阈值进全屏，未过回常规 82%
        val fsThreshold = resolveSidebarFullscreenThresholdPx(width, screenWidth)
        assertEquals(screenWidth, target(current = fsThreshold + 5f, velocity = 0f, start = width, lock = 1, allowFullscreen = true), 0f)
        assertEquals(width, target(current = fsThreshold - 10f, velocity = 0f, start = width, lock = 1, allowFullscreen = true), 0f)
        // 从左栏全屏向左轻甩先退回常规 82%，甩过 82% 直接关回 0
        assertEquals(width, target(current = screenWidth - 40f, velocity = -600f, start = screenWidth, lock = 1, allowFullscreen = true), 0f)
        assertEquals(0f, target(current = width - 80f, velocity = -600f, start = screenWidth, lock = 1, allowFullscreen = true), 0f)

        // 右栏完全对称
        val fromOpenRight = resolveSwipeStartState(showLeft = false, showRight = true, currentOffsetPx = -width, swipeDirection = -1)
        assertEquals(true, fromOpenRight.allowFullscreen)
        assertEquals(-screenWidth, target(current = -width - 20f, velocity = -600f, start = -width, lock = -1, allowFullscreen = true), 0f)
        assertEquals(-screenWidth, target(current = -fsThreshold - 5f, velocity = 0f, start = -width, lock = -1, allowFullscreen = true), 0f)
        assertEquals(-width, target(current = -fsThreshold + 10f, velocity = 0f, start = -width, lock = -1, allowFullscreen = true), 0f)
        assertEquals(-width, target(current = -screenWidth + 40f, velocity = 600f, start = -screenWidth, lock = -1, allowFullscreen = true), 0f)
        assertEquals(0f, target(current = -width + 80f, velocity = 600f, start = -screenWidth, lock = -1, allowFullscreen = true), 0f)

        // 全屏宽度插值函数：常规区间恒为 0，进入全屏区间线性 0..1，且左右互斥
        assertEquals(0f, resolveSidebarFullscreenFraction(width, width, screenWidth, isRightSide = false), 0f)
        assertEquals(0.5f, resolveSidebarFullscreenFraction(width + (screenWidth - width) * 0.5f, width, screenWidth, isRightSide = false), 1e-4f)
        assertEquals(1f, resolveSidebarFullscreenFraction(screenWidth, width, screenWidth, isRightSide = false), 0f)
        assertEquals(0f, resolveSidebarFullscreenFraction(screenWidth, width, screenWidth, isRightSide = true), 0f)
        assertEquals(1f, resolveSidebarFullscreenFraction(-screenWidth, width, screenWidth, isRightSide = true), 0f)
        assertEquals(0f, resolveSidebarFullscreenFraction(-screenWidth, width, screenWidth, isRightSide = false), 0f)
    }

    @Test
    fun page_progress_follows_absolute_sidebar_offset_for_dim_and_corner_radius() {
        assertEquals(0f, resolveSidebarPageFraction(0f, width), 0f)
        assertEquals(0.5f, resolveSidebarPageFraction(500f, width), 1e-4f)
        assertEquals(0.5f, resolveSidebarPageFraction(-500f, width), 1e-4f)
        assertEquals(1f, resolveSidebarPageFraction(width + 200f, width), 0f)
        assertEquals(1f, resolveSidebarPageFraction(-width - 200f, width), 0f)
        assertEquals(0f, resolveSidebarPageFraction(500f, 0f), 0f)
    }

    @Test
    fun max_fling_velocity_is_capped_by_screen_width_and_system_limit() {
        // 高刷屏系统上限 24000px/s，按 1080px * 5 收敛到 5400px/s
        assertEquals(5400f, resolveSidebarMaxFlingVelocityPx(1080f, 24000f), 0f)
        // 若系统上限更低，则遵守系统上限
        assertEquals(3200f, resolveSidebarMaxFlingVelocityPx(1080f, 3200f), 0f)
        // 极窄屏至少保留 1800px/s，确保轻甩仍可响应
        assertEquals(1800f, resolveSidebarMaxFlingVelocityPx(300f, 24000f), 0f)
        // 系统上限非法时退回屏幕比例上限
        assertEquals(5400f, resolveSidebarMaxFlingVelocityPx(1080f, 0f), 0f)
        assertEquals(5400f, resolveSidebarMaxFlingVelocityPx(1080f, Float.NaN), 0f)
    }

    @Test
    fun realign_offset_matches_settled_anchor_and_fullscreen_state() {
        assertEquals(
            0f,
            resolveSidebarRealignOffsetPx(
                showLeft = false,
                showRight = false,
                isFullscreen = false,
                sidebarWidthPx = width,
                rightSidebarWidthPx = width,
                screenWidthPx = screenWidth,
            ),
            0f,
        )
        assertEquals(
            width,
            resolveSidebarRealignOffsetPx(
                showLeft = true,
                showRight = false,
                isFullscreen = false,
                sidebarWidthPx = width,
                rightSidebarWidthPx = width,
                screenWidthPx = screenWidth,
            ),
            0f,
        )
        assertEquals(
            screenWidth,
            resolveSidebarRealignOffsetPx(
                showLeft = true,
                showRight = false,
                isFullscreen = true,
                sidebarWidthPx = width,
                rightSidebarWidthPx = width,
                screenWidthPx = screenWidth,
            ),
            0f,
        )
        assertEquals(
            -width,
            resolveSidebarRealignOffsetPx(
                showLeft = false,
                showRight = true,
                isFullscreen = false,
                sidebarWidthPx = width,
                rightSidebarWidthPx = width,
                screenWidthPx = screenWidth,
            ),
            0f,
        )
        assertEquals(
            -screenWidth,
            resolveSidebarRealignOffsetPx(
                showLeft = false,
                showRight = true,
                isFullscreen = true,
                sidebarWidthPx = width,
                rightSidebarWidthPx = width,
                screenWidthPx = screenWidth,
            ),
            0f,
        )
    }

    @Test
    fun spring_step_clamped_dt_prevents_single_frame_teleport_and_settles_smoothly() {
        // 即使首帧被卡顿 250ms，按 32ms 步长积分后仍处于平滑展开途中，不会直接跳到终点
        val afterStall = stepCriticallyDampedSpring(
            current = 30f,
            velocity = 3000f,
            target = 885.6f,
            stiffness = 700f,
            dtSec = 0.032f,
            minPx = 30f,
            maxPx = 885.6f,
        )
        assertFalse(afterStall.finished)
        assertTrue("首帧推进应明显小于终点", afterStall.value in 100f..400f)

        // 连续 60Hz 帧推进最终收敛到目标值
        var state = afterStall
        repeat(60) {
            if (!state.finished) {
                state = stepCriticallyDampedSpring(
                    current = state.value,
                    velocity = state.velocity,
                    target = 885.6f,
                    stiffness = 700f,
                    dtSec = 1f / 60f,
                    minPx = 30f,
                    maxPx = 885.6f,
                )
            }
        }
        assertTrue(state.finished)
        assertEquals(885.6f, state.value, 0.01f)
    }

    @Test
    fun spring_step_does_not_terminate_on_non_target_bound() {
        // 目标是正向 885.6f，但初始有小幅反向速度 -300px/s：应钳在 minPx 并继续向目标推进，不能提前结束
        val step = stepCriticallyDampedSpring(
            current = 30f,
            velocity = -300f,
            target = 885.6f,
            stiffness = 700f,
            dtSec = 0.016f,
            minPx = 30f,
            maxPx = 885.6f,
        )
        assertFalse(step.finished)
        assertTrue(step.value >= 30f)
    }
}
