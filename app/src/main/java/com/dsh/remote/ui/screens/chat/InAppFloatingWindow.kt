package com.dsh.remote.ui.screens.chat

import android.view.MotionEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 应用内可拖动/可缩放悬浮窗（浏览器 PiP 风格），标准模式与 BOT 模式共用同一套浮窗外观：
 * - 只负责显示画面，不发送触控/键鼠，不能控制远端屏幕；
 * - 单指拖动移动窗口，双指捏合缩放窗口大小（保持远端宽高比）；
 * - 点击画面切换控制层：显示「放大」和「X 关闭」按钮，再次点击隐藏，隐藏时无任何按钮/标题；
 * - 位置与宽度由调用方的 controller 持久化。
 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
internal fun InAppFloatingWindow(
    screenWidth: Int,
    screenHeight: Int,
    floatingX: Float,
    floatingY: Float,
    floatingWidth: Float,
    onFloatingXChange: (Float) -> Unit,
    onFloatingYChange: (Float) -> Unit,
    onFloatingWidthChange: (Float) -> Unit,
    onClose: () -> Unit,
    onExpand: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var entered by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    val gestureTracker = remember { FloatingWindowGestureTracker() }
    LaunchedEffect(Unit) { entered = true }
    val appearScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.78f,
        animationSpec = tween(220),
        label = "hostFloatScale",
    )
    val appearAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(180),
        label = "hostFloatAlpha",
    )

    val latestX by rememberUpdatedState(floatingX)
    val latestY by rememberUpdatedState(floatingY)
    val latestWidth by rememberUpdatedState(floatingWidth)
    val latestOnXChange by rememberUpdatedState(onFloatingXChange)
    val latestOnYChange by rememberUpdatedState(onFloatingYChange)
    val latestOnWidthChange by rememberUpdatedState(onFloatingWidthChange)
    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnExpand by rememberUpdatedState(onExpand)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val maxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val margin = with(density) { 10.dp.toPx() }
        val minW = min(maxW * 0.28f, with(density) { 120.dp.toPx() }).coerceAtLeast(with(density) { 96.dp.toPx() })
        val defaultW = min(maxW * 0.52f, with(density) { 250.dp.toPx() }).coerceAtLeast(minW)
        val maxWAllowed = (maxW * 0.94f).coerceAtLeast(minW)

        var w = floatingWidth.takeIf { it > 0f } ?: defaultW
        w = w.coerceIn(minW, maxWAllowed)
        var h = w * screenHeight / screenWidth.toFloat()
        val maxHAllowed = maxH * 0.82f
        if (h > maxHAllowed) {
            h = maxHAllowed
            w = h * screenWidth / screenHeight.toFloat()
        }

        val minX = margin
        val maxX = (maxW - w - margin).coerceAtLeast(minX)
        val minY = margin
        val maxY = (maxH - h - margin).coerceAtLeast(minY)

        LaunchedEffect(maxW, maxH, w, h) {
            if (latestX < 0f || latestY < 0f) {
                latestOnXChange(maxX)
                latestOnYChange((maxH * 0.16f).coerceIn(minY, maxY))
            } else {
                latestOnXChange(latestX.coerceIn(minX, maxX))
                latestOnYChange(latestY.coerceIn(minY, maxY))
            }
            if (latestWidth < 0f) {
                latestOnWidthChange(w)
            }
        }
        val x = floatingX.takeIf { it >= 0f }?.coerceIn(minX, maxX) ?: maxX
        val y = floatingY.takeIf { it >= 0f }?.coerceIn(minY, maxY) ?: (maxH * 0.16f)

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color.Black,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            shadowElevation = 12.dp,
            modifier = Modifier
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                .graphicsLayer {
                    scaleX = appearScale
                    scaleY = appearScale
                    alpha = appearAlpha
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black),
            ) {
                content()

                // 整窗手势层：单指拖动移动窗口、双指捏合缩放窗口、轻点切换控制层。
                // 不向远端发送任何输入事件（浮窗只读）。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInteropFilter { event ->
                            // 使用 MotionEvent 的屏幕原始坐标（rawX/rawY）计算位移与双指指距，
                            // 完全脱离窗口自身位置/尺寸变化引起的本地坐标反馈，避免拖拽/缩放抖动。
                            val t = gestureTracker
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    t.downRawX = event.rawX
                                    t.downRawY = event.rawY
                                    t.lastRawX = event.rawX
                                    t.lastRawY = event.rawY
                                    t.downTimeMs = System.currentTimeMillis()
                                    t.prevSpan = 0f
                                    t.moved = false
                                    t.wasMulti = false
                                }
                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    t.prevSpan = 0f
                                    t.moved = true
                                    t.wasMulti = true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (event.pointerCount >= 2) {
                                        val raw0x = event.rawX
                                        val raw0y = event.rawY
                                        val raw1x = raw0x + (event.getX(1) - event.getX(0))
                                        val raw1y = raw0y + (event.getY(1) - event.getY(0))
                                        val span = hypot(
                                            (raw1x - raw0x).toDouble(),
                                            (raw1y - raw0y).toDouble(),
                                        ).toFloat()
                                        if (t.prevSpan > 1f && span > 1f) {
                                            val factor = (span / t.prevSpan).coerceIn(0.85f, 1.18f)
                                            val curW = latestWidth
                                                .takeIf { it > 0f } ?: defaultW
                                            var newW = (curW * factor).coerceIn(minW, maxWAllowed)
                                            var newH = newW * screenHeight / screenWidth.toFloat()
                                            if (newH > maxHAllowed) {
                                                newH = maxHAllowed
                                                newW = newH * screenWidth / screenHeight.toFloat()
                                            }
                                            latestOnWidthChange(newW)
                                            val newMaxX = (maxW - newW - margin).coerceAtLeast(margin)
                                            val newMaxY = (maxH - newH - margin).coerceAtLeast(margin)
                                            latestOnXChange(
                                                (latestX.takeIf { it >= 0f } ?: x)
                                                    .coerceIn(margin, newMaxX),
                                            )
                                            latestOnYChange(
                                                (latestY.takeIf { it >= 0f } ?: y)
                                                    .coerceIn(margin, newMaxY),
                                            )
                                        }
                                        t.prevSpan = span
                                        t.moved = true
                                        t.wasMulti = true
                                    } else {
                                        val rx = event.rawX
                                        val ry = event.rawY
                                        if (t.wasMulti) {
                                            // 双指抬起一根后重置单指基准，避免坐标跳变
                                            t.lastRawX = rx
                                            t.lastRawY = ry
                                            t.wasMulti = false
                                            t.prevSpan = 0f
                                        } else {
                                            val dx = rx - t.lastRawX
                                            val dy = ry - t.lastRawY
                                            t.lastRawX = rx
                                            t.lastRawY = ry
                                            val slop = with(density) { 8.dp.toPx() }
                                            if (hypot(
                                                    (rx - t.downRawX).toDouble(),
                                                    (ry - t.downRawY).toDouble(),
                                                ) > slop
                                            ) {
                                                t.moved = true
                                            }
                                            if (t.moved) {
                                                val curX = latestX.takeIf { it >= 0f } ?: x
                                                val curY = latestY.takeIf { it >= 0f } ?: y
                                                var curW = latestWidth.takeIf { it > 0f } ?: defaultW
                                                var curH = curW * screenHeight / screenWidth.toFloat()
                                                if (curH > maxHAllowed) {
                                                    curH = maxHAllowed
                                                    curW = curH * screenWidth / screenHeight.toFloat()
                                                }
                                                val dragMaxX = (maxW - curW - margin).coerceAtLeast(margin)
                                                val dragMaxY = (maxH - curH - margin).coerceAtLeast(margin)
                                                latestOnXChange((curX + dx).coerceIn(margin, dragMaxX))
                                                latestOnYChange((curY + dy).coerceIn(margin, dragMaxY))
                                            }
                                        }
                                    }
                                }
                                MotionEvent.ACTION_POINTER_UP -> {
                                    t.prevSpan = 0f
                                    t.wasMulti = true
                                }
                                MotionEvent.ACTION_UP -> {
                                    if (!t.moved &&
                                        System.currentTimeMillis() - t.downTimeMs < 320L
                                    ) {
                                        controlsVisible = !controlsVisible
                                    }
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    t.prevSpan = 0f
                                    t.wasMulti = false
                                }
                            }
                            true
                        },
                )

                // 控制层：默认隐藏；点击画面显示「放大 + 关闭」，再次点击隐藏。
                if (controlsVisible) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // 顶部关闭按钮
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(0x99000000))
                                .clickable { latestOnClose() },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭悬浮窗",
                                tint = Color.White,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        // 中央放大按钮：收起浮窗并打开全屏（全屏自动接管）
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color(0x99000000))
                                .clickable { latestOnExpand() },
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Fullscreen,
                                contentDescription = "放大到全屏",
                                tint = Color.White,
                                modifier = Modifier.size(23.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private class FloatingWindowGestureTracker {
    var downRawX = 0f
    var downRawY = 0f
    var lastRawX = 0f
    var lastRawY = 0f
    var downTimeMs = 0L
    var prevSpan = 0f
    var moved = false
    var wasMulti = false
}
