package com.dsh.remote.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 判定「已贴底」的像素容差：末项底边距视口底边在这个范围内就算在底部。
 * 会话栏的自动跟随（RemoteMessageList.autoFollow）与「回到底部」箭头的显隐共用这一个口径 ——
 * 两者语义必须一致：箭头出现 = 自动跟随已关闭，箭头消失 = 正在跟随最新内容。
 */
internal val ChatBottomThresholdDp = 56.dp

/** 「回到底部」箭头与输入栏之间的呼吸位。 */
internal val ChatJumpArrowGapDp = 10.dp

/**
 * 「回到底部」箭头相对会话页底边的纵向偏移（负值，直接喂给 `Modifier.offset { IntOffset(0, it) }`）。
 *
 * 箭头必须压在整个输入栏（斜杠菜单 + 队列/待办 dock + 输入卡片）正上方：
 * - [bottomInsetPx]：键盘或导航栏占掉的高度（输入栏本身也按这个值上抬）
 * - [barPaddingPx]：输入栏容器的底部内边距（卡片底边到页面底边的固定 16dp）
 * - [stackHeightPx]：整摞输入栏的内容高度
 * 纯函数，便于单测守住「箭头永远在输入框上方、且随输入栏长高/键盘弹起同步上抬」这条不变量。
 */
internal fun chatJumpArrowBottomPx(
    bottomInsetPx: Int,
    barPaddingPx: Int,
    stackHeightPx: Int,
    gapPx: Int,
): Int = -(bottomInsetPx + barPaddingPx + stackHeightPx + gapPx)

internal fun isForwardListAtLatest(
    totalItemsCount: Int,
    lastVisibleIndex: Int,
    lastVisibleEndPx: Int,
    contentEndPx: Int,
    canScrollForward: Boolean,
    thresholdPx: Int,
): Boolean {
    if (totalItemsCount <= 0 || !canScrollForward) return true
    if (lastVisibleIndex < 0) return true
    if (lastVisibleIndex < totalItemsCount - 1) return false
    return lastVisibleEndPx - contentEndPx <= thresholdPx
}

private fun isListAtLatest(
    listState: LazyListState,
    reverseLayout: Boolean,
    thresholdPx: Int,
): Boolean {
    if (reverseLayout) {
        return isInvertedListAtLatest(
            firstVisibleIndex = listState.firstVisibleItemIndex,
            firstVisibleOffsetPx = listState.firstVisibleItemScrollOffset,
            thresholdPx = thresholdPx,
        )
    }
    val layoutInfo = listState.layoutInfo
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    val contentEndPx = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    return isForwardListAtLatest(
        totalItemsCount = layoutInfo.totalItemsCount,
        lastVisibleIndex = lastVisible?.index ?: -1,
        lastVisibleEndPx = lastVisible?.let { it.offset + it.size } ?: 0,
        contentEndPx = contentEndPx,
        canScrollForward = listState.canScrollForward,
        thresholdPx = thresholdPx,
    )
}

internal suspend fun scrollToForwardLatest(
    listState: LazyListState,
    animate: Boolean = true,
) {
    val total = listState.layoutInfo.totalItemsCount
    if (total <= 0) return
    val lastIndex = total - 1
    if (animate) {
        listState.animateScrollToItem(lastIndex)
    } else {
        listState.scrollToItem(lastIndex)
    }
    val layoutInfo = listState.layoutInfo
    val lastItem = layoutInfo.visibleItemsInfo.lastOrNull { it.index == lastIndex } ?: return
    val contentEnd = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val overflow = (lastItem.offset + lastItem.size) - contentEnd
    if (overflow > 0) {
        if (animate) {
            listState.animateScrollBy(overflow.toFloat())
        } else {
            listState.scrollBy(overflow.toFloat())
        }
    }
}

/**
 * 会话栏右下/居中的「回到底部」悬浮箭头（贴在被调方用 offset 摆到输入栏正上方）。
 *
 * 行为：
 * - 支持倒置列表（DSH，`reverseLayout = true`，索引 0 = 最新）与正向列表（Codex / Antigravity，`reverseLayout = false`，末项 = 最新）；
 * - 用户上滑离开底部（超出 [ChatBottomThresholdDp] 容差）时淡入 + 缩放进场，落回底部自动淡出；
 * - 点击后平滑滚动回最新消息底部（正向列表遇到长回复溢出时自动补齐剩余像素）；
 * - 只订阅 `listState.layoutInfo`（snapshotFlow），流式吐字期间不触发本组件外的任何重组。
 *
 * 隐藏时机：停在最新端（空列表返回 true）；侧边栏拉开时主页面整体右移，
 * 箭头跟着一起移出屏幕，不需要额外做显隐。
 */
@Composable
internal fun ChatJumpToLatestButton(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    reverseLayout: Boolean = true,
) {
    val density = LocalDensity.current
    val thresholdPx = remember(density) { with(density) { ChatBottomThresholdDp.roundToPx() } }
    var atBottom by remember(listState, reverseLayout) { mutableStateOf(true) }
    LaunchedEffect(listState, reverseLayout, thresholdPx) {
        // 离开底部要滞后 120ms 再亮箭头：自动跟随新消息的那 200ms 滚动动画里，视口必然经过
        // “不在底部”的几个中间帧，不压这一下箭头会在每条新消息时闪一下（这里重查一次当前布局，
        // 只有真的还停在中间才亮）。
        snapshotFlow {
            isListAtLatest(
                listState = listState,
                reverseLayout = reverseLayout,
                thresholdPx = thresholdPx,
            )
        }.collect { atLatest ->
            if (atLatest) {
                atBottom = true
            } else {
                delay(120)
                if (!isListAtLatest(
                        listState = listState,
                        reverseLayout = reverseLayout,
                        thresholdPx = thresholdPx,
                    )
                ) atBottom = false
            }
        }
    }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    AnimatedVisibility(
        visible = !atBottom,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 140)) +
            scaleIn(tween(durationMillis = 180), initialScale = 0.82f),
        exit = fadeOut(tween(durationMillis = 120)) +
            scaleOut(tween(durationMillis = 140), targetScale = 0.88f),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .shadow(
                    elevation = if (DshTheme.isLight) 6.dp else 9.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.16f),
                    spotColor = Color.Black.copy(alpha = 0.26f),
                )
                .clip(CircleShape)
                .background(SurfaceWhite)
                .border(width = 1.dp, color = BorderLight, shape = CircleShape)
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch {
                        if (reverseLayout) {
                            scrollToLatest(listState, animate = true)
                        } else {
                            scrollToForwardLatest(listState, animate = true)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = "回到底部，查看最新内容",
                tint = LinkBlue,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}