package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.dsh.remote.ui.GatewayViewModel

/**
 * 远程屏幕通用视口：
 * - [viewOnly] = false：全屏标准模式，启用触控/虚拟指针手势并自动接管；
 * - [viewOnly] = true：应用内浮窗 / 原生 PiP，只负责显示画面，不发送任何屏幕控制事件。
 */
@Composable
internal fun HostScreenRemoteSurface(
    vm: GatewayViewModel,
    modifier: Modifier = Modifier,
    viewOnly: Boolean = false,
) {
    val context = LocalContext.current
    val streamState = vm.hostScreenStreamState
    val screenW = streamState.width.coerceAtLeast(2)
    val screenH = streamState.height.coerceAtLeast(2)
    val hostKey = vm.activeLive?.entryId
        ?: vm.activeCodexEntry?.id
        ?: vm.activeAntigravityEntry?.id
        ?: vm.activeHermesEntry?.id
        ?: "host"
    val inputMode = remember(hostKey) {
        VirtualScreenInputModeStore.load(context, "host:$hostKey")
    }
    val gestureState = remember {
        val initPos = vm.hostScreenCursorPos.value
        RemoteScreenInteractionState(
            initialScreenW = screenW,
            initialScreenH = screenH,
            initialCursorX = initPos.x * screenW,
            initialCursorY = initPos.y * screenH,
        )
    }
    LaunchedEffect(screenW, screenH) {
        gestureState.updateScreen(screenW, screenH)
    }
    if (!viewOnly) {
        LaunchedEffect(streamState.connected, streamState.takenOver) {
            if (streamState.connected && !streamState.takenOver) {
                vm.takeoverHostScreen(true)
            }
        }
        LaunchedEffect(vm, screenW, screenH, inputMode) {
            vm.hostScreenCursorPos.collect { pos ->
                if (inputMode == VirtualScreenInputMode.TOUCH &&
                    gestureState.pointerVisual == PointerVisualState.IDLE
                ) {
                    gestureState.setCursor(pos.x * screenW, pos.y * screenH, notify = false)
                }
            }
        }
    }
    val inputSession = remember(vm) {
        RemoteScreenInputSession(RemoteScreenKind.HOST) { json, coalesce ->
            vm.sendHostScreenInput(json, coalesce)
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val viewportW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        LaunchedEffect(viewportW, viewportH) {
            gestureState.updateViewport(viewportW, viewportH)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HostScreenTextureSurface(
                onAttachSurface = { vm.attachHostScreenSurface(it) },
                onDetachSurface = { vm.detachHostScreenSurface(it) },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = gestureState.zoom
                        scaleY = gestureState.zoom
                        translationX = gestureState.panX
                        translationY = gestureState.panY
                        transformOrigin = TransformOrigin.Center
                    },
            )

            if (!viewOnly) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val metrics = gestureState.metrics()
                    if (inputMode == VirtualScreenInputMode.POINTER) {
                        val pt = VirtualScreenCameraMath.cursorToViewport(
                            metrics, screenW, screenH, gestureState.cursorX, gestureState.cursorY,
                        )
                        drawClassicMouseCursor(
                            tip = pt,
                            scale = 1.05f,
                            visualState = gestureState.pointerVisual,
                        )
                    } else {
                        gestureState.touchPoint?.let { tip ->
                            drawTouchIndicator(tip = tip, visualState = gestureState.pointerVisual)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .remoteScreenGestures(
                            state = gestureState,
                            inputMode = inputMode,
                            takenOver = true,
                            connected = streamState.connected,
                            screenRunning = true,
                            config = RemoteScreenGestureConfig(readOnlyHint = ""),
                            onInput = { event ->
                                inputSession.pointer(event, screenW, screenH)
                            },
                        ),
                )
            }
        }
    }
}

/** Android 原生画中画窗口内容：只读展示，不接管、不发送屏幕控制。 */
@Composable
internal fun HostScreenPipContent(vm: GatewayViewModel) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        HostScreenRemoteSurface(vm = vm, modifier = Modifier.fillMaxSize(), viewOnly = true)
    }
}

/**
 * 应用内可拖动/可缩放悬浮窗（浏览器 PiP 风格）：
 * 与 BOT 模式共用 [InAppFloatingWindow] 的同一套外观与手势。
 */
@Composable
internal fun HostScreenInAppFloatingContent(vm: GatewayViewModel) {
    val streamState = vm.hostScreenStreamState
    val screenW = streamState.width.coerceAtLeast(2)
    val screenH = streamState.height.coerceAtLeast(2)
    InAppFloatingWindow(
        screenWidth = screenW,
        screenHeight = screenH,
        floatingX = HostScreenPipController.floatingX,
        floatingY = HostScreenPipController.floatingY,
        floatingWidth = HostScreenPipController.floatingWidth,
        onFloatingXChange = { HostScreenPipController.floatingX = it },
        onFloatingYChange = { HostScreenPipController.floatingY = it },
        onFloatingWidthChange = { HostScreenPipController.floatingWidth = it },
        onClose = {
            HostScreenPipController.closeInApp()
            vm.releaseHostScreen()
            vm.setHostScreenStreamPaused(true)
        },
        onExpand = {
            HostScreenPipController.closeInApp()
            HostScreenPipController.requestFullscreen()
        },
    ) {
        HostScreenRemoteSurface(vm = vm, modifier = Modifier.fillMaxSize(), viewOnly = true)
    }
}
