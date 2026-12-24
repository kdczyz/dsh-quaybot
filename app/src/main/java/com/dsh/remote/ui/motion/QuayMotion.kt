package com.dsh.remote.ui.motion

import android.animation.ValueAnimator
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 对话主界面统一动效口径。
 *
 * Spatial 用于位移 / 缩放，Effects 用于透明度与颜色。系统关闭动画时
 * [reducedMotion] 为 true，时长归零，按压不再缩放。
 */
@Immutable
data class QuayMotion(
    val spatialFastMs: Int = 180,
    val spatialStandardMs: Int = 260,
    val effectsMs: Int = 150,
    val pressScale: Float = 0.97f,
    val sendGuardMs: Long = 220L,
    val reducedMotion: Boolean = false,
) {
    fun durationMs(tokenMs: Int): Int = if (reducedMotion) 0 else tokenMs.coerceAtLeast(0)

    fun <T> spatialFast(): FiniteAnimationSpec<T> =
        if (reducedMotion) snap() else tween(spatialFastMs)

    fun <T> spatialStandard(): FiniteAnimationSpec<T> =
        if (reducedMotion) snap() else tween(spatialStandardMs)

    fun <T> effects(): FiniteAnimationSpec<T> =
        if (reducedMotion) snap() else tween(effectsMs)

    fun pressScaleOrRest(pressed: Boolean, scaleDown: Float = pressScale): Float =
        if (pressed && !reducedMotion) scaleDown else 1f
}

val LocalQuayMotion = staticCompositionLocalOf { QuayMotion() }

internal fun systemReducedMotion(): Boolean =
    runCatching { !ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false)

@Composable
fun rememberQuayMotion(): QuayMotion {
    val reduced = remember { systemReducedMotion() }
    return remember(reduced) { QuayMotion(reducedMotion = reduced) }
}

/** 发送后短窗内吞掉连点，避免按钮切到停止后第二次点击误触中断。 */
internal fun composerActionAllowed(nowMs: Long, guardUntilMs: Long): Boolean = nowMs >= guardUntilMs

internal fun composerGuardUntil(nowMs: Long, windowMs: Long): Long =
    nowMs + windowMs.coerceAtLeast(0L)
