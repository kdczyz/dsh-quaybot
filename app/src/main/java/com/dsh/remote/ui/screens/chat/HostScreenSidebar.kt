package com.dsh.remote.ui.screens.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.net.Uri
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.dsh.remote.device.QuayAccessibilityService
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.gateway.HostScreenCursorPos
import com.dsh.remote.gateway.HostScreenCursorShape
import com.dsh.remote.gateway.HostScreenStats
import com.dsh.remote.gateway.HostScreenStreamState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.dsh.remote.ui.screens.LocalSidebarMoving
import com.dsh.remote.ui.screens.LocalSidebarPresence
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

private fun Context.findHostActivity(): Activity? {
    var cur: Context? = this
    while (cur is ContextWrapper) {
        if (cur is Activity) return cur
        cur = cur.baseContext
    }
    return null
}

/**
 * 边桌模式（ChatMode.HARNESS）右侧栏顶部卡片，紧贴「主机信息」上方。
 * 集成：物理主屏实时显示（MediaCodec -> TextureView）、一键横屏、接管控制（触控 / 虚拟指针）。
 */
@Composable
internal fun HostScreenSidebarCard(
    hostInfo: BotModeModels.HostScreenInfo?,
    streamState: HostScreenStreamState,
    hostKey: String,
    isUsageTabActive: Boolean,
    hostHome: String = "",
    streamRequested: Boolean = false,
    cursorPosFlow: StateFlow<HostScreenCursorPos> = rememberEmptyCursorPosFlow(),
    cursorShapeFlow: StateFlow<HostScreenCursorShape> = rememberEmptyCursorShapeFlow(),
    statsFlow: StateFlow<HostScreenStats> = rememberEmptyStatsFlow(),
    toggleBusy: Boolean = false,
    actionError: String? = null,
    onToggleEnabled: (Boolean) -> Unit = {},
    onRefreshState: () -> Unit,
    onOpenStream: () -> Unit,
    onCloseStream: () -> Unit,
    onSetStreamPaused: (Boolean) -> Unit = {},
    onAttachSurface: (Surface?) -> Unit,
    onDetachSurface: (Surface) -> Unit = { s -> },
    onTakeover: (force: Boolean) -> Unit,
    onRelease: () -> Unit,
    onDismissConflict: () -> Unit,
    onSendInput: (JsonObject, Boolean) -> Unit,
    onOpenHomeFiles: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val sidebarMotion = LocalSidebarMoving.current
    val sidebarPresence = LocalSidebarPresence.current
    val haptic = LocalHapticFeedback.current
    var fullscreenOpen by remember { mutableStateOf(false) }
    var fullscreenInitialLandscape by remember { mutableStateOf(false) }
    val pipActive = HostScreenPipController.isInPip
    val inAppFloating = HostScreenPipController.inAppFloatingVisible

    val enabled = hostInfo?.enabled == true
    val needVideo = enabled && (
        fullscreenOpen || pipActive || inAppFloating ||
            (sidebarPresence.rightVisible && !sidebarMotion.moving && isUsageTabActive)
    )
    val latestEnabled by rememberUpdatedState(enabled)
    val latestFullscreenOpen by rememberUpdatedState(fullscreenOpen)

    /** 切换应用内悬浮窗：与 App 同时可用；浮窗只读，不接管屏幕，离开 App 时自动切入原生 PiP。 */
    fun toggleFloating() {
        if (!enabled) return
        if (HostScreenPipController.inAppFloatingVisible) {
            HostScreenPipController.closeInApp()
            if (streamState.takenOver) onRelease()
            onSetStreamPaused(true)
        } else {
            HostScreenPipController.openInApp()
            onOpenStream()
            onSetStreamPaused(false)
            if (streamState.takenOver) onRelease()
        }
    }

    // 浮窗内点击「放大」按钮时，由侧边栏宿主打开全屏标准模式（全屏自动接管）。
    var handledFullscreenRequest by remember { mutableIntStateOf(HostScreenPipController.fullscreenRequest) }
    LaunchedEffect(HostScreenPipController.fullscreenRequest) {
        val req = HostScreenPipController.fullscreenRequest
        if (req != handledFullscreenRequest) {
            handledFullscreenRequest = req
            if (enabled) {
                HostScreenPipController.closeInApp()
                fullscreenInitialLandscape = false
                fullscreenOpen = true
            }
        }
    }

    LaunchedEffect(sidebarPresence, sidebarMotion, isUsageTabActive) {
        if (!isUsageTabActive) return@LaunchedEffect
        snapshotFlow { sidebarPresence.rightVisible && !sidebarMotion.moving }
            .collect { ready ->
                if (ready) onRefreshState()
            }
    }

    // 开启侧边栏不再自动建立远程屏幕连接，仅在用户主动打开画面/横屏/浮窗/全屏时按需连接；
    // 关闭侧边栏或后台超时后由 ViewModel 自动断开释放资源。
    LaunchedEffect(enabled, streamRequested, needVideo, fullscreenOpen, pipActive, inAppFloating, streamState.connected) {
        if (!enabled) {
            onCloseStream()
            return@LaunchedEffect
        }
        val activeRequest = streamRequested || fullscreenOpen || pipActive || inAppFloating
        if (activeRequest) {
            if (!streamState.connected && (needVideo || fullscreenOpen || pipActive || inAppFloating)) {
                onOpenStream()
            }
            if (streamState.connected) {
                onSetStreamPaused(!needVideo)
            }
        } else if (streamState.connected) {
            onSetStreamPaused(!needVideo)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (!latestFullscreenOpen && !HostScreenPipController.isInPip && !HostScreenPipController.inAppFloatingVisible) {
                if (latestEnabled) {
                    onSetStreamPaused(true)
                } else {
                    onCloseStream()
                }
            }
        }
    }

    val codecPillText = when {
        !enabled -> "未启用"
        streamState.codecName.isNotBlank() ->
            "${streamState.codecName.uppercase()} ${if (streamState.isHardware) "HW" else "SW"}"
        streamState.connected -> "协商中"
        else -> "待连接"
    }
    val pillColor = when {
        !enabled -> TextGray
        streamState.takenOver -> Color(0xFF10B981)
        streamState.connected -> LinkBlue
        else -> TextGray
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(0.65.dp, BorderLight.copy(alpha = 0.65f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(LinkBlue.copy(alpha = 0.12f)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DesktopWindows,
                        contentDescription = null,
                        tint = LinkBlue,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "物理主屏幕",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillColor.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = codecPillText,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = pillColor,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(6.dp))
                // 远程电源开关：随时远程开启或关闭物理主屏幕共享
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(
                            if (enabled) Color(0x2610B981) else ChipBg.copy(alpha = 0.85f),
                        )
                        .clickable(enabled = !toggleBusy) { onToggleEnabled(!enabled) },
                ) {
                    Icon(
                        imageVector = Icons.Filled.PowerSettingsNew,
                        contentDescription = if (enabled) "关闭远程主屏" else "开启远程主屏",
                        tint = if (enabled) Color(0xFF10B981) else TextGray,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // 16:9 实时屏幕显示预览区 + 本地指针绘制层
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF07090F))
                    .border(0.75.dp, BorderLight.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable(enabled = enabled) {
                        if (HostScreenPipController.inAppFloatingVisible) {
                            HostScreenPipController.closeInApp()
                        }
                        onOpenStream()
                        fullscreenInitialLandscape = false
                        fullscreenOpen = true
                    },
            ) {
                val floatingShowing = inAppFloating || pipActive
                if (!fullscreenOpen && !floatingShowing) {
                    // 提前挂载 TextureView，确保点击「开启屏幕」时 Surface 已就绪，零等待首帧关键帧
                    HostScreenTextureSurface(
                        onAttachSurface = onAttachSurface,
                        onDetachSurface = onDetachSurface,
                        bufferWidth = if (streamState.codecName.equals("dsh1", true)) streamState.width else 0,
                        bufferHeight = if (streamState.codecName.equals("dsh1", true)) streamState.height else 0,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!enabled) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF07090F))
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = "物理主屏幕未开启",
                            color = TextWhite.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (toggleBusy) LinkBlue.copy(alpha = 0.45f) else LinkBlue)
                                .clickable(enabled = !toggleBusy) { onToggleEnabled(true) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (toggleBusy) "正在开启…" else "开启屏幕",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else if (floatingShowing) {
                    // 浮窗打开后侧边栏不再显示屏幕内容，只在悬浮窗显示。
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PictureInPicture,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "屏幕正在悬浮窗显示",
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else if (!streamRequested && !streamState.connected) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF07090F))
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = "物理主屏幕已就绪",
                            color = TextWhite.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(LinkBlue)
                                .clickable { onOpenStream() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "打开画面",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    HostLocalCursorOverlay(
                        cursorPosFlow = cursorPosFlow,
                        cursorShapeFlow = cursorShapeFlow,
                        scaleFactor = 0.55f,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (streamState.holderLabel.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (streamState.takenOver) Color(0xCC1E9E5A) else Color(0xB30F172A),
                                )
                                .padding(horizontal = 7.dp, vertical = 2.5.dp),
                        ) {
                            Text(
                                text = if (streamState.takenOver) "已接管" else "${streamState.holderLabel} 控制中",
                                color = Color.White,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            val errMsg = actionError ?: streamState.errorMessage
            if (!errMsg.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = errMsg,
                    color = Color(0xFFF59E0B),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))

            // 顶部快捷操作条：远程文件 / 横屏 / 手机悬浮窗（点击上方预览画面仍可进入全屏）
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                HostScreenChipButton(
                    icon = Icons.Filled.FolderOpen,
                    label = "文件",
                    active = false,
                    enabled = true,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenHomeFiles()
                    },
                    modifier = Modifier.weight(1f),
                )
                HostScreenChipButton(
                    icon = Icons.Filled.ScreenRotation,
                    label = "横屏",
                    active = false,
                    enabled = enabled,
                    onClick = {
                        if (HostScreenPipController.inAppFloatingVisible) {
                            HostScreenPipController.closeInApp()
                        }
                        onOpenStream()
                        fullscreenInitialLandscape = true
                        fullscreenOpen = true
                    },
                    modifier = Modifier.weight(1f),
                )
                HostScreenChipButton(
                    icon = Icons.Filled.PictureInPicture,
                    label = "浮窗",
                    active = inAppFloating || pipActive,
                    enabled = enabled,
                    onClick = { toggleFloating() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (fullscreenOpen) {
        HostScreenFullscreenDialog(
            hostKey = hostKey,
            hostPlatform = hostInfo?.platform.orEmpty(),
            hostHome = hostHome,
            streamState = streamState,
            cursorPosFlow = cursorPosFlow,
            statsFlow = statsFlow,
            initialLandscape = fullscreenInitialLandscape,
            onOpenStream = onOpenStream,
            onAttachSurface = onAttachSurface,
            onDetachSurface = onDetachSurface,
            onTakeover = onTakeover,
            onRelease = onRelease,
            onDismissConflict = onDismissConflict,
            onSendInput = onSendInput,
            onDismiss = { fullscreenOpen = false },
        )
    }

}

@Composable
private fun HostScreenChipButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean,
    activeColor: Color = LinkBlue,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = when {
        !enabled -> ChipBg.copy(alpha = 0.35f)
        active -> activeColor
        else -> ChipBg.copy(alpha = if (DshTheme.isLight) 0.9f else 0.72f)
    }
    val fg = when {
        !enabled -> TextGray.copy(alpha = 0.45f)
        active -> Color.White
        else -> TextWhite
    }
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
    ) {
        Icon(icon, contentDescription = label, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
internal fun HostScreenTextureSurface(
    onAttachSurface: (Surface?) -> Unit,
    onDetachSurface: (Surface) -> Unit,
    modifier: Modifier = Modifier,
    transformMatrix: android.graphics.Matrix? = null,
    bufferWidth: Int = 0,
    bufferHeight: Int = 0,
) {
    val latestAttach by rememberUpdatedState(onAttachSurface)
    val latestDetach by rememberUpdatedState(onDetachSurface)
    var activeSurface by remember { mutableStateOf<Surface?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeSurface?.let {
                latestDetach(it)
                runCatching { it.release() }
            }
            activeSurface = null
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        if (bufferWidth > 0 && bufferHeight > 0) {
                            runCatching { st.setDefaultBufferSize(bufferWidth, bufferHeight) }
                        }
                        val s = Surface(st)
                        activeSurface = s
                        latestAttach(s)
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        transformMatrix?.let { setTransform(it) }
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        activeSurface?.let {
                            latestDetach(it)
                            runCatching { it.release() }
                        }
                        activeSurface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        update = { tv ->
            if (bufferWidth > 0 && bufferHeight > 0) {
                tv.surfaceTexture?.let { runCatching { it.setDefaultBufferSize(bufferWidth, bufferHeight) } }
            }
            if (transformMatrix != null) {
                tv.setTransform(transformMatrix)
            }
        },
        modifier = modifier,
    )
}

/** 标准模式远程屏幕控制栏的 4 个核心操作，横竖屏顺序严格镜像对应。 */
internal enum class HostScreenDockAction(val label: String) {
    ALL_WINDOWS("所有窗口"),
    SHOW_DESKTOP("显示桌面"),
    KEYBOARD("键盘"),
    ACTIONS("操作");

    companion object {
        /** 竖屏底部横排（左 → 右）：所有窗口 · 显示桌面 · 键盘 · 操作 */
        val PORTRAIT_ORDER = listOf(ALL_WINDOWS, SHOW_DESKTOP, KEYBOARD, ACTIONS)

        /** 横屏右侧竖排（上 → 下）：操作 · 键盘 · 显示桌面 · 所有窗口 */
        val LANDSCAPE_ORDER = listOf(ACTIONS, KEYBOARD, SHOW_DESKTOP, ALL_WINDOWS)
    }
}

private data class HostFullscreenParams(
    val hostKey: String,
    val hostPlatform: String,
    val hostHome: String,
    val streamState: HostScreenStreamState,
    val cursorPosFlow: StateFlow<HostScreenCursorPos>,
    val statsFlow: StateFlow<HostScreenStats>,
    val initialLandscape: Boolean,
    val onOpenStream: () -> Unit,
    val onAttachSurface: (Surface?) -> Unit,
    val onDetachSurface: (Surface) -> Unit,
    val onTakeover: (force: Boolean) -> Unit,
    val onRelease: () -> Unit,
    val onDismissConflict: () -> Unit,
    val onSendInput: (JsonObject, Boolean) -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
private fun HostScreenFullscreenDialog(
    hostKey: String,
    hostPlatform: String,
    hostHome: String,
    streamState: HostScreenStreamState,
    cursorPosFlow: StateFlow<HostScreenCursorPos>,
    statsFlow: StateFlow<HostScreenStats>,
    initialLandscape: Boolean,
    onOpenStream: () -> Unit,
    onAttachSurface: (Surface?) -> Unit,
    onDetachSurface: (Surface) -> Unit,
    onTakeover: (force: Boolean) -> Unit,
    onRelease: () -> Unit,
    onDismissConflict: () -> Unit,
    onSendInput: (JsonObject, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val latestParams = HostFullscreenParams(
        hostKey = hostKey,
        hostPlatform = hostPlatform,
        hostHome = hostHome,
        streamState = streamState,
        cursorPosFlow = cursorPosFlow,
        statsFlow = statsFlow,
        initialLandscape = initialLandscape,
        onOpenStream = onOpenStream,
        onAttachSurface = onAttachSurface,
        onDetachSurface = onDetachSurface,
        onTakeover = onTakeover,
        onRelease = onRelease,
        onDismissConflict = onDismissConflict,
        onSendInput = onSendInput,
        onDismiss = onDismiss,
    )
    val overlayController = LocalFullscreenOverlayController.current
    if (overlayController != null) {
        val paramsState = remember { mutableStateOf(latestParams) }
        SideEffect { paramsState.value = latestParams }
        DisposableEffect(overlayController) {
            overlayController.content = {
                HostScreenFullscreenHost(params = paramsState.value, useDialogFallback = false)
            }
            onDispose {
                overlayController.content = null
            }
        }
    } else {
        HostScreenFullscreenHost(params = latestParams, useDialogFallback = true)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostScreenFullscreenHost(
    params: HostFullscreenParams,
    useDialogFallback: Boolean,
) {
    val hostKey = params.hostKey
    val hostPlatform = params.hostPlatform
    val hostHome = params.hostHome
    val streamState = params.streamState
    val cursorPosFlow = params.cursorPosFlow
    val statsFlow = params.statsFlow
    var showDebugHud by remember { mutableStateOf(false) }
    val initialLandscape = params.initialLandscape
    val onOpenStream = params.onOpenStream
    val onAttachSurface = params.onAttachSurface
    val onDetachSurface = params.onDetachSurface
    val onTakeover = params.onTakeover
    val onRelease = params.onRelease
    val onDismissConflict = params.onDismissConflict
    val onSendInput = params.onSendInput
    val onDismiss = params.onDismiss

    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    var isLandscape by remember { mutableStateOf(initialLandscape) }
    var inputMode by remember(hostKey) {
        mutableStateOf(VirtualScreenInputModeStore.load(context, "host:$hostKey"))
    }
    val resolvedOs = remember(hostPlatform, hostHome, streamState.backend) {
        RemoteHostShortcuts.detectOs(hostPlatform, hostHome, streamState.backend)
    }
    val shortcuts = remember(resolvedOs) {
        RemoteHostShortcuts.forOs(resolvedOs)
    }
    var actionsPanelOpen by remember { mutableStateOf(false) }

    val screenW = streamState.width.coerceAtLeast(2)
    val screenH = streamState.height.coerceAtLeast(2)

    val gestureState = remember(hostKey) {
        val initPos = cursorPosFlow.value
        RemoteScreenInteractionState(
            initialScreenW = screenW,
            initialScreenH = screenH,
            initialCursorX = initPos.x * screenW,
            initialCursorY = initPos.y * screenH,
        )
    }
    var syncedResolution by remember(hostKey) { mutableStateOf(0 to 0) }
    var hintToast by remember { mutableStateOf<String?>(null) }
    var keyboardMode by remember { mutableStateOf(false) }
    var keyboardShowTick by remember { mutableIntStateOf(0) }
    var armedModifiers by remember { mutableStateOf(emptySet<RemoteModifier>()) }
    var imeAnchor by remember { mutableStateOf<ImeAnchorEditText?>(null) }
    var directSynced by remember { mutableStateOf("") }
    val imeVisible = WindowInsets.isImeVisible
    val softKeyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val latestOnSendInput = rememberUpdatedState(onSendInput)
    val inputSession = remember {
        RemoteScreenInputSession(RemoteScreenKind.HOST) { json, coalesce ->
            latestOnSendInput.value(json, coalesce)
        }
    }

    fun releasePendingDrag() {
        gestureState.forceReleaseDrag { event ->
            inputSession.pointer(event, screenW, screenH)
        }
    }

    fun sendKey(combo: String) {
        inputSession.key(combo)
    }

    fun sendDirectText(text: String) {
        inputSession.text(text)
    }

    /** 特殊键芯片统一入口：修饰键一次性生效，点任意主键后自动清空。 */
    fun tapRemoteKey(rawKey: String) {
        inputSession.key(RemoteModifierState(armedModifiers).combo(rawKey))
        armedModifiers = emptySet()
    }

    fun triggerAllWindows() {
        if (!streamState.connected) return
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        releasePendingDrag()
        if (!streamState.takenOver) onTakeover(true)
        sendKey(shortcuts.showAllWindowsCombo)
    }

    fun triggerShowDesktop() {
        if (!streamState.connected) return
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        releasePendingDrag()
        if (!streamState.takenOver) onTakeover(true)
        sendKey(shortcuts.showDesktopCombo)
    }

    fun toggleKeyboard() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        releasePendingDrag()
        val keyboardUp = keyboardMode && imeVisible
        if (keyboardUp) {
            keyboardMode = false
            softKeyboard?.hide()
        } else {
            actionsPanelOpen = false
            keyboardMode = true
            keyboardShowTick++
        }
    }

    fun toggleRotation() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        releasePendingDrag()
        actionsPanelOpen = false
        isLandscape = !isLandscape
    }

    val handleExitFullscreen = {
        if (actionsPanelOpen) {
            actionsPanelOpen = false
        } else {
            releasePendingDrag()
            keyboardMode = false
            armedModifiers = emptySet()
            softKeyboard?.hide()
            onDismiss()
        }
    }

    val forceExitFullscreen = {
        actionsPanelOpen = false
        releasePendingDrag()
        keyboardMode = false
        armedModifiers = emptySet()
        softKeyboard?.hide()
        onDismiss()
    }

    DisposableEffect(activity) {
        val original = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            activity?.requestedOrientation = original
        }
    }
    LaunchedEffect(isLandscape, activity) {
        if (activity != null) {
            activity.requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }
    LaunchedEffect(Unit) {
        onOpenStream()
    }

    // 标准模式移除手动「接管/交还」：全屏展开即自动接管，退出全屏即交还。
    // 若连接建立较晚或控制权被其他端抢占，则自动重新申请（强制抢占）。
    LaunchedEffect(streamState.connected, streamState.takenOver, streamState.conflictHolderLabel) {
        if (streamState.connected && !streamState.takenOver) {
            onTakeover(true)
        }
    }
    LaunchedEffect(streamState.connected, streamState.takenOver) {
        if (!streamState.connected || !streamState.takenOver) {
            gestureState.clearDragState()
        }
    }
    DisposableEffect(hostKey) {
        onDispose {
            releasePendingDrag()
            onRelease()
        }
    }

    LaunchedEffect(screenW, screenH) {
        gestureState.updateScreen(screenW, screenH)
    }

    // 远端真实分辨率就绪后对齐光标像素坐标；触控模式下跟随服务端光标（直接在协程收集，不触发重组）
    LaunchedEffect(cursorPosFlow, screenW, screenH, inputMode) {
        val res = screenW to screenH
        if (syncedResolution != res) {
            syncedResolution = res
            val initPos = cursorPosFlow.value
            gestureState.setCursor(initPos.x * screenW, initPos.y * screenH, notify = false)
        }
        cursorPosFlow.collect { pos ->
            if (inputMode == VirtualScreenInputMode.TOUCH &&
                gestureState.pointerVisual == PointerVisualState.IDLE
            ) {
                gestureState.setCursor(pos.x * screenW, pos.y * screenH, notify = false)
            }
        }
    }

    LaunchedEffect(hintToast) {
        if (hintToast != null) {
            delay(2400)
            hintToast = null
        }
    }

    LaunchedEffect(keyboardMode, keyboardShowTick) {
        if (keyboardMode && keyboardShowTick > 0) {
            if (!streamState.takenOver) onTakeover(true)
            directSynced = ""
            armedModifiers = emptySet()
            imeAnchor?.replaceTextSilently("")
            val anchor = imeAnchor
            if (anchor != null) {
                focusManager.clearFocus(force = true)
                anchor.clearFocus()
                delay(80)
                anchor.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(anchor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    fun selectInputMode(mode: VirtualScreenInputMode) {
        if (inputMode == mode) return
        releasePendingDrag()
        inputMode = mode
        VirtualScreenInputModeStore.save(context, "host:$hostKey", mode)
        // 切入虚拟指针模式时对齐服务端真实光标位置，避免指针跳回旧坐标。
        if (mode == VirtualScreenInputMode.POINTER) {
            val cur = cursorPosFlow.value
            gestureState.setCursor(cur.x * screenW, cur.y * screenH, notify = false)
        }
        gestureState.pointerVisual = PointerVisualState.IDLE
        gestureState.touchPoint = null
        gestureState.resetTapHistory()
        hintToast = if (mode == VirtualScreenInputMode.TOUCH) {
            "已切换「触控模式」：点按左键 · 滑动拖拽 · 长按/双指点右键 · 双指滚动"
        } else {
            "已切换「虚拟指针」：滑动移指针 · 点按左键 · 长按/双指点右键 · 双击滑拖拽"
        }
    }

    val fullscreenContent: @Composable () -> Unit = {
        val hostView = LocalView.current

        if (!useDialogFallback) {
            BackHandler(enabled = true) { handleExitFullscreen() }
        }

        // 1:1 复刻 Bot 模式沉浸式铺满：隐藏状态栏/导航栏 + 挖孔区域延伸，彻底消除白边与灰边
        DisposableEffect(hostView, activity, useDialogFallback) {
            var targetWindow: android.view.Window? = null
            var prevCutoutMode: Int? = null
            var prevDecorBg: android.graphics.drawable.Drawable? = null
            var prevLightStatus: Boolean? = null
            var prevLightNav: Boolean? = null
            var prevStatusColor: Int? = null
            var prevNavColor: Int? = null
            var prevNavContrast: Boolean? = null
            var prevStatusContrast: Boolean? = null

            val applyImmersive = {
                val w = if (useDialogFallback) {
                    runCatching {
                        generateSequence(hostView.parent) { it.parent }
                            .filterIsInstance<DialogWindowProvider>()
                            .firstOrNull()?.window
                    }.getOrNull()
                } else {
                    activity?.window
                }
                if (w != null) {
                    if (targetWindow == null) {
                        targetWindow = w
                        prevDecorBg = w.decorView.background
                        @Suppress("DEPRECATION")
                        prevStatusColor = w.statusBarColor
                        @Suppress("DEPRECATION")
                        prevNavColor = w.navigationBarColor
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                            prevCutoutMode = w.attributes.layoutInDisplayCutoutMode
                        }
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                            prevNavContrast = w.isNavigationBarContrastEnforced
                            prevStatusContrast = w.isStatusBarContrastEnforced
                        }
                        val ctrl = WindowInsetsControllerCompat(w, w.decorView)
                        prevLightStatus = ctrl.isAppearanceLightStatusBars
                        prevLightNav = ctrl.isAppearanceLightNavigationBars
                    }
                    WindowCompat.setDecorFitsSystemWindows(w, false)
                    if (useDialogFallback) {
                        w.setLayout(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT,
                        )
                        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                        w.setDimAmount(0f)
                        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
                    }
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                        w.attributes = w.attributes.apply {
                            layoutInDisplayCutoutMode =
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                                } else {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                                }
                        }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        w.isNavigationBarContrastEnforced = false
                        w.isStatusBarContrastEnforced = false
                    }
                    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                    @Suppress("DEPRECATION")
                    w.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    w.navigationBarColor = android.graphics.Color.TRANSPARENT
                    w.decorView.setBackgroundColor(android.graphics.Color.BLACK)
                    WindowInsetsControllerCompat(w, w.decorView).apply {
                        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                        hide(WindowInsetsCompat.Type.systemBars())
                    }
                }
            }

            hostView.post(applyImmersive)
            onDispose {
                targetWindow?.let { w ->
                    if (useDialogFallback) {
                        w.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P && prevCutoutMode != null) {
                        w.attributes = w.attributes.apply {
                            layoutInDisplayCutoutMode = prevCutoutMode!!
                        }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        prevNavContrast?.let { w.isNavigationBarContrastEnforced = it }
                        prevStatusContrast?.let { w.isStatusBarContrastEnforced = it }
                    }
                    w.decorView.background = prevDecorBg
                    @Suppress("DEPRECATION")
                    if (prevStatusColor != null) w.statusBarColor = prevStatusColor!!
                    @Suppress("DEPRECATION")
                    if (prevNavColor != null) w.navigationBarColor = prevNavColor!!
                    WindowInsetsControllerCompat(w, w.decorView).apply {
                        prevLightStatus?.let { isAppearanceLightStatusBars = it }
                        prevLightNav?.let { isAppearanceLightNavigationBars = it }
                        show(WindowInsetsCompat.Type.systemBars())
                    }
                }
            }
        }

        // 横竖屏旋转后再次强制全屏沉浸，避免 OEM 恢复系统栏留白
        LaunchedEffect(isLandscape, configuration.orientation) {
            val w = activity?.window ?: return@LaunchedEffect
            hostView.post {
                WindowCompat.setDecorFitsSystemWindows(w, false)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    w.attributes = w.attributes.apply {
                        layoutInDisplayCutoutMode =
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                            } else {
                                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                            }
                    }
                }
                w.decorView.setBackgroundColor(android.graphics.Color.BLACK)
                WindowInsetsControllerCompat(w, w.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        }

        val cutoutInsets = WindowInsets.displayCutout
        val statusBarTopPx = WindowInsets.statusBars.getTop(density)
        // 沉浸模式下 navigationBars 可能为 0，叠加 ignoringVisibility 确保底栏始终避开系统手势条/虚拟键。
        val navBarBottomPx = maxOf(
            WindowInsets.navigationBars.getBottom(density),
            WindowInsets.navigationBarsIgnoringVisibility.getBottom(density),
        )
        val safeCutoutLeftPx = cutoutInsets.getLeft(density, layoutDirection)
        val safeCutoutTopPx = cutoutInsets.getTop(density)
        val safeCutoutRightPx = cutoutInsets.getRight(density, layoutDirection)
        val safeCutoutBottomPx = cutoutInsets.getBottom(density)

        val backdropColor = Color(0xFF040507)
        val dockBgColor = Color(0xFF0E1117)
        val dockBorderColor = Color.White.copy(alpha = 0.09f)
        val hudCapsuleColor = Color(0xB3111622)
        val hudCapsuleBorder = BorderStroke(0.65.dp, Color.White.copy(alpha = 0.14f))
        val codecTag = when {
            streamState.fallbackLabel.isNotBlank() -> streamState.fallbackLabel
            streamState.codecName.isNotBlank() -> "${streamState.codecName.uppercase()} ${if (streamState.isHardware) "HW" else "SW"}"
            streamState.connected -> "协商中"
            else -> "待连接"
        }
        val statusDotColor = when {
            streamState.takenOver -> Color(0xFF34D399)
            streamState.connected -> Color(0xFF60A5FA)
            else -> Color(0xFF94A3B8)
        }
        val keyboardUp = keyboardMode && imeVisible
        val showZoomReset by remember(gestureState) {
            derivedStateOf { gestureState.zoom > 1.04f }
        }

        Surface(
            color = backdropColor,
            modifier = Modifier.fillMaxSize(),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backdropColor),
            ) {
                val cutoutBoundingRects = remember(
                    configuration.orientation,
                    constraints.maxWidth,
                    constraints.maxHeight,
                    safeCutoutLeftPx,
                    safeCutoutTopPx,
                    safeCutoutRightPx,
                    safeCutoutBottomPx,
                ) {
                    val rootInsets = ViewCompat.getRootWindowInsets(activity?.window?.decorView ?: hostView)
                    rootInsets?.displayCutout?.boundingRects.orEmpty().map { r ->
                        ScreenCutout(left = r.left, top = r.top, right = r.right, bottom = r.bottom)
                    }
                }
                val hudGapPx = with(density) { 8.dp.roundToPx() }
                val hudInsetsPx = CutoutAvoidance.resolveFullscreenHudInsetsPx(
                    screenWidth = constraints.maxWidth,
                    screenHeight = constraints.maxHeight,
                    safeInsetLeft = safeCutoutLeftPx,
                    safeInsetTop = safeCutoutTopPx,
                    safeInsetRight = safeCutoutRightPx,
                    safeInsetBottom = maxOf(safeCutoutBottomPx, navBarBottomPx),
                    statusBarTop = statusBarTopPx,
                    boundingRects = cutoutBoundingRects,
                    gapPx = hudGapPx,
                )
                val hudTopDp = with(density) { hudInsetsPx.top.toDp() }
                val hudStartDp = with(density) { hudInsetsPx.start.toDp() }
                val hudEndDp = with(density) { hudInsetsPx.end.toDp() }
                val hudBottomDp = with(density) { hudInsetsPx.bottom.toDp() }

                val videoPane: @Composable (Modifier) -> Unit = { paneModifier ->
                    BoxWithConstraints(
                        modifier = paneModifier
                            .background(backdropColor)
                            .clip(androidx.compose.ui.graphics.RectangleShape),
                    ) {
                        val paneW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                        val paneH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

                        LaunchedEffect(paneW, paneH) {
                            gestureState.updateViewport(paneW, paneH)
                        }

                        // 全屏主交互画布：缩放/平移完全在 GPU graphicsLayer 与 Canvas draw 阶段读取，
                        // 避免捏合缩放期间重组整个全屏页面与 TextureView.setTransform 引发卡顿。
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .remoteScreenGestures(
                                    state = gestureState,
                                    inputMode = inputMode,
                                    takenOver = streamState.takenOver,
                                    connected = streamState.connected,
                                    screenRunning = streamState.connected,
                                    config = RemoteScreenGestureConfig.forHostOs(
                                        os = resolvedOs,
                                        readOnlyHint = "",
                                    ),
                                    onInput = { event ->
                                        inputSession.pointer(event, screenW, screenH)
                                    },
                                    onHint = { hintToast = it },
                                ),
                        ) {
                            HostScreenZoomableViewport(
                                gestureState = gestureState,
                                viewportW = paneW,
                                viewportH = paneH,
                                screenW = screenW,
                                screenH = screenH,
                                isDsh1 = streamState.codecName.equals("dsh1", true),
                                inputMode = inputMode,
                                takenOver = streamState.takenOver,
                                onAttachSurface = onAttachSurface,
                                onDetachSurface = onDetachSurface,
                            )
                        }

                        // —— 极简悬浮状态条（不遮挡主体画面，提供退出、连接状态与快速旋转） ——
                        if (isLandscape) {
                            Surface(
                                shape = CircleShape,
                                color = hudCapsuleColor,
                                border = hudCapsuleBorder,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(top = maxOf(10.dp, hudTopDp), start = maxOf(10.dp, hudStartDp)),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
                                ) {
                                    HudIconButton(Icons.Rounded.Close, "退出全屏", onClick = forceExitFullscreen)
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(statusDotColor),
                                    )
                                    HudIconButton(
                                        icon = Icons.Rounded.ScreenRotation,
                                        description = "切换竖屏",
                                        active = false,
                                        onClick = ::toggleRotation,
                                    )
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopCenter)
                                    .padding(
                                        top = maxOf(10.dp, hudTopDp),
                                        start = maxOf(12.dp, hudStartDp),
                                        end = maxOf(12.dp, hudEndDp),
                                    ),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = hudCapsuleColor,
                                    border = hudCapsuleBorder,
                                    modifier = Modifier
                                        .height(38.dp)
                                        .widthIn(max = 228.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 4.dp, end = 12.dp),
                                    ) {
                                        HudIconButton(Icons.Rounded.Close, "退出全屏", onClick = forceExitFullscreen)
                                        Spacer(Modifier.width(4.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(statusDotColor),
                                        )
                                        Spacer(Modifier.width(7.dp))
                                        Text(
                                            text = "物理主屏 · ${resolvedOs.displayName}",
                                            color = Color(0xFFF1F5F9),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                Surface(
                                    shape = CircleShape,
                                    color = hudCapsuleColor,
                                    border = hudCapsuleBorder,
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        HudIconButton(
                                            icon = Icons.Rounded.ScreenRotation,
                                            description = "切换横屏",
                                            active = false,
                                            onClick = ::toggleRotation,
                                        )
                                    }
                                }
                            }
                        }

                        if (showDebugHud) {
                            HostScreenDebugHud(
                                statsFlow = statsFlow,
                                codecTag = codecTag,
                                resolution = "${screenW}×${screenH}",
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(
                                        top = if (isLandscape) maxOf(10.dp, hudTopDp) else maxOf(10.dp, hudTopDp) + 46.dp,
                                        end = if (isLandscape) 10.dp else maxOf(12.dp, hudEndDp),
                                    ),
                            )
                        }

                        // 缩放大于 1.04x 时在画面右下角显示轻盈复位胶囊
                        if (showZoomReset && !keyboardMode) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = hudCapsuleColor,
                                border = hudCapsuleBorder,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 12.dp, bottom = 12.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { gestureState.resetZoom() },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = null,
                                        tint = Color(0xFF93C5FD),
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = String.format("%.1fx · 复位", gestureState.zoom),
                                        color = Color(0xFFF1F5F9),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // 隐藏直连输入 EditText
                        AndroidView(
                            factory = { ctx ->
                                ImeAnchorEditText(ctx).apply {
                                    onCommittedText = { newText ->
                                        if (keyboardMode && streamState.connected) {
                                            val old = directSynced
                                            for (op in diffDirectInput(old, newText)) {
                                                when (op) {
                                                    is DirectInputOp.Key -> sendKey(op.combo)
                                                    is DirectInputOp.Text -> sendDirectText(op.text)
                                                }
                                            }
                                            val trimmed = trimDirectField(newText)
                                            if (trimmed != null) {
                                                directSynced = trimmed
                                                replaceTextSilently(trimmed)
                                            } else {
                                                directSynced = newText
                                            }
                                        }
                                    }
                                    onBackspaceAtStart = {
                                        if (keyboardMode && streamState.connected) {
                                            sendKey("BackSpace")
                                        }
                                    }
                                    onRemoteCombo = { combo ->
                                        if (keyboardMode && streamState.connected) {
                                            sendKey(combo)
                                        }
                                    }
                                }.also { imeAnchor = it }
                            },
                            modifier = Modifier.size(1.dp).align(Alignment.BottomStart),
                        )

                        // 键盘模式下悬在软键盘上方的一行常用功能键
                        AnimatedVisibility(
                            visible = keyboardMode,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .imePadding()
                                .padding(
                                    start = if (isLandscape) hudStartDp else 8.dp,
                                    end = 8.dp,
                                    bottom = 8.dp,
                                ),
                        ) {
                            RemoteKeyToolbar(
                                armedModifiers = armedModifiers,
                                onToggleModifier = { modifierKey ->
                                    armedModifiers = RemoteModifierState(armedModifiers).toggled(modifierKey).active
                                },
                                onKey = { tapRemoteKey(it) },
                                onCollapse = {
                                    keyboardMode = false
                                    softKeyboard?.hide()
                                },
                            )
                        }

                        AnimatedVisibility(
                            visible = !hintToast.isNullOrBlank(),
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(
                                    bottom = if (keyboardMode) 58.dp else 14.dp,
                                    start = maxOf(16.dp, hudStartDp),
                                    end = 16.dp,
                                ),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xE0141923),
                                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
                            ) {
                                Text(
                                    text = hintToast.orEmpty(),
                                    color = Color(0xFFF1F5F9),
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                )
                            }
                        }

                        // —— 「操作」面板挂在视频区内：竖屏停靠在底栏正上方，横屏贴靠右侧栏左侧，绝不遮挡 4 个核心按钮 ——
                        HostScreenActionsOverlay(
                            visible = actionsPanelOpen,
                            isLandscape = isLandscape,
                            inputMode = inputMode,
                            resolvedOs = resolvedOs,
                            codecTag = codecTag,
                            resolution = "${screenW}×${screenH}",
                            takenOver = streamState.takenOver,
                            connected = streamState.connected,
                            showDebugHud = showDebugHud,
                            zoom = gestureState.zoom,
                            showZoomReset = showZoomReset,
                            onDismiss = { actionsPanelOpen = false },
                            onSelectInputMode = {
                                actionsPanelOpen = false
                                selectInputMode(it)
                            },
                            onToggleRotation = ::toggleRotation,
                            onResetZoom = {
                                actionsPanelOpen = false
                                gestureState.resetZoom()
                            },
                            onToggleDebugHud = {
                                showDebugHud = !showDebugHud
                            },
                            onExitFullscreen = forceExitFullscreen,
                        )
                    }
                }

                // —— 核心控制栏：竖屏底部横排（所有窗口/显示桌面/键盘/操作），横屏右侧竖排（操作/键盘/显示桌面/所有窗口） ——
                if (isLandscape) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        videoPane(Modifier.weight(1f).fillMaxHeight())
                        HostScreenControlDock(
                            isLandscape = true,
                            backgroundColor = dockBgColor,
                            dividerColor = dockBorderColor,
                            enabled = streamState.connected,
                            keyboardActive = keyboardUp,
                            actionsActive = actionsPanelOpen,
                            endInsetDp = maxOf(0.dp, hudEndDp - 4.dp),
                            topInsetDp = maxOf(8.dp, hudTopDp),
                            bottomInsetDp = maxOf(8.dp, hudBottomDp),
                            onAllWindows = ::triggerAllWindows,
                            onShowDesktop = ::triggerShowDesktop,
                            onKeyboard = ::toggleKeyboard,
                            onActions = {
                                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                releasePendingDrag()
                                actionsPanelOpen = !actionsPanelOpen
                            },
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        videoPane(Modifier.weight(1f).fillMaxWidth())
                        if (!keyboardUp) {
                            HostScreenControlDock(
                                isLandscape = false,
                                backgroundColor = dockBgColor,
                                dividerColor = dockBorderColor,
                                enabled = streamState.connected,
                                keyboardActive = keyboardUp,
                                actionsActive = actionsPanelOpen,
                                endInsetDp = 0.dp,
                                topInsetDp = 0.dp,
                                bottomInsetDp = maxOf(16.dp, hudBottomDp),
                                onAllWindows = ::triggerAllWindows,
                                onShowDesktop = ::triggerShowDesktop,
                                onKeyboard = ::toggleKeyboard,
                                onActions = {
                                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    releasePendingDrag()
                                    actionsPanelOpen = !actionsPanelOpen
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (useDialogFallback) {
        Dialog(
            onDismissRequest = handleExitFullscreen,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            fullscreenContent()
        }
    } else {
        fullscreenContent()
    }
}

/**
 * 标准模式全屏控制栏（参考横竖屏布局重构美化）：
 * - 竖屏：底部横排 `所有窗口 · 显示桌面 · 键盘 · 操作`
 * - 横屏：右侧竖排 `操作 · 键盘 · 显示桌面 · 所有窗口`
 * - 统一深石板底色 + 0.5dp 发丝分隔线 + 单行文本保证 + ≥48dp 触控热区。
 */
@Composable
private fun HostScreenControlDock(
    isLandscape: Boolean,
    backgroundColor: Color,
    dividerColor: Color,
    enabled: Boolean,
    keyboardActive: Boolean,
    actionsActive: Boolean,
    endInsetDp: androidx.compose.ui.unit.Dp,
    topInsetDp: androidx.compose.ui.unit.Dp,
    bottomInsetDp: androidx.compose.ui.unit.Dp,
    onAllWindows: () -> Unit,
    onShowDesktop: () -> Unit,
    onKeyboard: () -> Unit,
    onActions: () -> Unit,
) {
    val actions = if (isLandscape) HostScreenDockAction.LANDSCAPE_ORDER else HostScreenDockAction.PORTRAIT_ORDER

    @Composable
    fun renderItem(action: HostScreenDockAction, itemModifier: Modifier) {
        when (action) {
            HostScreenDockAction.ALL_WINDOWS -> HostScreenDockItem(
                icon = Icons.Rounded.SpaceDashboard,
                label = action.label,
                active = false,
                enabled = enabled,
                onClick = onAllWindows,
                modifier = itemModifier,
            )
            HostScreenDockAction.SHOW_DESKTOP -> HostScreenDockItem(
                icon = Icons.Rounded.DesktopWindows,
                label = action.label,
                active = false,
                enabled = enabled,
                onClick = onShowDesktop,
                modifier = itemModifier,
            )
            HostScreenDockAction.KEYBOARD -> HostScreenDockItem(
                icon = if (keyboardActive) Icons.Rounded.KeyboardHide else Icons.Rounded.Keyboard,
                label = action.label,
                active = keyboardActive,
                enabled = enabled,
                onClick = onKeyboard,
                modifier = itemModifier,
            )
            HostScreenDockAction.ACTIONS -> HostScreenDockItem(
                icon = Icons.Rounded.Tune,
                label = action.label,
                active = actionsActive,
                enabled = true,
                onClick = onActions,
                modifier = itemModifier,
            )
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .background(backgroundColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(0.6.dp)
                    .background(dividerColor),
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxHeight()
                    .width(78.dp + endInsetDp)
                    .padding(top = topInsetDp, bottom = bottomInsetDp, end = endInsetDp),
            ) {
                actions.forEach { action ->
                    renderItem(
                        action = action,
                        itemModifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(backgroundColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.6.dp)
                    .background(dividerColor),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 8.dp,
                        end = 8.dp,
                        top = 6.dp,
                        bottom = bottomInsetDp,
                    ),
            ) {
                actions.forEach { action ->
                    renderItem(
                        action = action,
                        itemModifier = Modifier
                            .weight(1f)
                            .heightIn(min = 66.dp)
                            .padding(horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HostScreenDockItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = Color(0xFF4D6BFE)
    val iconBg = when {
        active -> accent
        else -> Color.White.copy(alpha = if (enabled) 0.055f else 0.025f)
    }
    val iconTint = when {
        !enabled -> Color(0xFF5A6577)
        active -> Color.White
        else -> Color(0xFFE2E8F0)
    }
    val textColor = when {
        !enabled -> Color(0xFF5A6577)
        active -> Color(0xFFFFFFFF)
        else -> Color(0xFFC5CEE0)
    }
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.16f)),
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 44.dp, height = 32.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(iconBg),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 美化后的标准模式「操作」浮层：
 * - 挂在视频区内部，竖屏停靠在底部 4 按钮上方，横屏贴靠右侧 4 按钮左侧，绝不遮挡控制栏；
 * - 使用不透明深色表面，避免底层内容透影干扰。
 */
@Composable
private fun HostScreenActionsOverlay(
    visible: Boolean,
    isLandscape: Boolean,
    inputMode: VirtualScreenInputMode,
    resolvedOs: RemoteHostOs,
    codecTag: String,
    resolution: String,
    takenOver: Boolean,
    connected: Boolean,
    showDebugHud: Boolean,
    zoom: Float,
    showZoomReset: Boolean,
    onDismiss: () -> Unit,
    onSelectInputMode: (VirtualScreenInputMode) -> Unit,
    onToggleRotation: () -> Unit,
    onResetZoom: () -> Unit,
    onToggleDebugHud: () -> Unit,
    onExitFullscreen: () -> Unit,
) {
    val sheetBg = Color(0xFF131720)
    val sheetBorder = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.12f))
    val cardBg = Color.White.copy(alpha = 0.055f)
    val labelMuted = Color(0xFF94A3B8)
    val textPrimary = Color(0xFFF1F5F9)
    val accent = Color(0xFF4D6BFE)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = if (isLandscape) {
                fadeIn() + slideInHorizontally { it / 2 }
            } else {
                fadeIn() + slideInVertically { it / 2 }
            },
            exit = if (isLandscape) {
                fadeOut() + slideOutHorizontally { it / 2 }
            } else {
                fadeOut() + slideOutVertically { it / 2 }
            },
            modifier = if (isLandscape) {
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp, top = 12.dp, bottom = 12.dp)
            } else {
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            },
        ) {
            Surface(
                shape = if (isLandscape) {
                    RoundedCornerShape(20.dp)
                } else {
                    RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
                },
                color = sheetBg,
                border = sheetBorder,
                shadowElevation = 18.dp,
                modifier = (if (isLandscape) {
                    Modifier.width(300.dp)
                } else {
                    Modifier.fillMaxWidth()
                }).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(
                            start = 18.dp,
                            end = 18.dp,
                            top = if (isLandscape) 14.dp else 10.dp,
                            bottom = 14.dp,
                        ),
                ) {
                    if (!isLandscape) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(bottom = 12.dp)
                                .size(width = 36.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.22f)),
                        )
                    }

                    // 标题行
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "屏幕操作",
                            color = textPrimary,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 2.5.dp),
                        ) {
                            Text(
                                text = resolvedOs.displayName,
                                color = Color(0xFF93C5FD),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        HudIconButton(
                            icon = Icons.Rounded.Close,
                            description = "收起面板",
                            onClick = onDismiss,
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    // 操作模式
                    Text("操作模式", color = labelMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(cardBg)
                            .padding(4.dp),
                    ) {
                        listOf(
                            Triple(VirtualScreenInputMode.TOUCH, "触控模式", Icons.Rounded.TouchApp),
                            Triple(VirtualScreenInputMode.POINTER, "虚拟指针", Icons.Rounded.Mouse),
                        ).forEach { (value, label, icon) ->
                            val picked = inputMode == value
                            Row(
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (picked) accent else Color.Transparent)
                                    .clickable { onSelectInputMode(value) }
                                    .padding(horizontal = 8.dp),
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (picked) Color.White else Color(0xFFB8C2D4),
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = label,
                                    color = if (picked) Color.White else Color(0xFFCBD5E1),
                                    fontSize = 12.sp,
                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (inputMode == VirtualScreenInputMode.TOUCH) {
                            "点按左键 · 双击 · 滑动拖拽 · 长按/双指点右键 · 双指滚动/缩放"
                        } else {
                            "滑动移指针 · 点按左键 · 长按/双指点右键 · 双击滑或长按滑拖拽"
                        },
                        color = labelMuted,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                    )

                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.08f)))
                    Spacer(Modifier.height(10.dp))

                    // 显示与连接控制行
                    HostScreenActionRow(
                        icon = Icons.Rounded.ScreenRotation,
                        title = if (isLandscape) "切换竖屏" else "切换横屏",
                        trailing = null,
                        onClick = onToggleRotation,
                    )
                    if (showZoomReset) {
                        HostScreenActionRow(
                            icon = Icons.Rounded.RestartAlt,
                            title = "复位画面缩放",
                            trailing = String.format("%.1fx", zoom),
                            onClick = onResetZoom,
                        )
                    }
                    HostScreenActionRow(
                        icon = Icons.Rounded.Speed,
                        title = "性能统计浮层",
                        trailing = if (showDebugHud) "已开启" else "已关闭",
                        trailingColor = if (showDebugHud) Color(0xFF60A5FA) else labelMuted,
                        onClick = onToggleDebugHud,
                    )

                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardBg)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        takenOver -> Color(0xFF34D399)
                                        connected -> Color(0xFF60A5FA)
                                        else -> Color(0xFF94A3B8)
                                    },
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (takenOver) "已接管" else if (connected) "已连接" else "待连接",
                            color = textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "$codecTag · $resolution",
                            color = labelMuted,
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    HostScreenActionRow(
                        icon = Icons.AutoMirrored.Rounded.ExitToApp,
                        title = "退出全屏",
                        iconTint = Color(0xFFF87171),
                        titleColor = Color(0xFFFCA5A5),
                        trailing = null,
                        onClick = onExitFullscreen,
                    )
                }
            }
        }
    }
}

@Composable
private fun HostScreenActionRow(
    icon: ImageVector,
    title: String,
    trailing: String?,
    onClick: () -> Unit,
    iconTint: Color = Color(0xFFCBD5E1),
    titleColor: Color = Color(0xFFE2E8F0),
    trailingColor: Color = Color(0xFF94A3B8),
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            color = titleColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                color = trailingColor,
                fontSize = 11.5.sp,
                maxLines = 1,
            )
        }
    }
}

private val EMPTY_CURSOR_POS_FLOW = MutableStateFlow(HostScreenCursorPos())
private val EMPTY_CURSOR_SHAPE_FLOW = MutableStateFlow(HostScreenCursorShape())
private val EMPTY_STATS_FLOW = MutableStateFlow(HostScreenStats())

@Composable
private fun rememberEmptyCursorPosFlow(): StateFlow<HostScreenCursorPos> = EMPTY_CURSOR_POS_FLOW

@Composable
private fun rememberEmptyCursorShapeFlow(): StateFlow<HostScreenCursorShape> = EMPTY_CURSOR_SHAPE_FLOW

@Composable
private fun rememberEmptyStatsFlow(): StateFlow<HostScreenStats> = EMPTY_STATS_FLOW

/**
 * 零重组缩放/平移画布：
 * `gestureState.metrics()` 仅在 `graphicsLayer`（RenderThread）与 `Canvas` draw 阶段读取，
 * 捏合缩放与拖动时不会触发外层全屏 HUD 或 AndroidView 的重组与 Matrix 分配。
 */
@Composable
private fun HostScreenZoomableViewport(
    gestureState: RemoteScreenInteractionState,
    viewportW: Float,
    viewportH: Float,
    screenW: Int,
    screenH: Int,
    isDsh1: Boolean,
    inputMode: VirtualScreenInputMode,
    takenOver: Boolean,
    onAttachSurface: (Surface?) -> Unit,
    onDetachSurface: (Surface) -> Unit,
) {
    val vw = viewportW.coerceAtLeast(1f)
    val vh = viewportH.coerceAtLeast(1f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val m = gestureState.metrics()
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = m.drawWidth / vw
                scaleY = m.drawHeight / vh
                translationX = m.left
                translationY = m.top
            },
    ) {
        HostScreenTextureSurface(
            onAttachSurface = onAttachSurface,
            onDetachSurface = onDetachSurface,
            bufferWidth = if (isDsh1) screenW else 0,
            bufferHeight = if (isDsh1) screenH else 0,
            modifier = Modifier.fillMaxSize(),
        )
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val m = gestureState.metrics()
        if (inputMode == VirtualScreenInputMode.POINTER) {
            val pt = VirtualScreenCameraMath.cursorToViewport(
                m, screenW, screenH, gestureState.cursorX, gestureState.cursorY,
            )
            drawClassicMouseCursor(
                tip = pt,
                scale = if (takenOver) 1.05f else 0.85f,
                visualState = gestureState.pointerVisual,
            )
        } else {
            gestureState.touchPoint?.let { tip ->
                drawTouchIndicator(tip = tip, visualState = gestureState.pointerVisual)
            }
        }
    }
}

/** 独立叶子 Composable：光标位置高频变化仅触发本层重绘，绝不带动侧边栏与 TextureView 重组。 */
@Composable
private fun HostLocalCursorOverlay(
    cursorPosFlow: StateFlow<HostScreenCursorPos>,
    cursorShapeFlow: StateFlow<HostScreenCursorShape>,
    scaleFactor: Float,
    modifier: Modifier = Modifier,
) {
    val pos by cursorPosFlow.collectAsState()
    val shape by cursorShapeFlow.collectAsState()
    Canvas(modifier = modifier) {
        if (pos.visible) {
            drawHostLocalCursor(
                normX = pos.x,
                normY = pos.y,
                cursorBitmap = shape.bitmap,
                hotspotX = shape.hotspotX,
                hotspotY = shape.hotspotY,
                scaleFactor = scaleFactor,
            )
        }
    }
}

/** 轻量性能调试浮层（默认关闭，从更多菜单切换）。 */
@Composable
private fun HostScreenDebugHud(
    statsFlow: StateFlow<HostScreenStats>,
    codecTag: String,
    resolution: String,
    modifier: Modifier = Modifier,
) {
    val s by statsFlow.collectAsState()
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xBB0F172A),
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(
                text = "${s.fallbackLabel.ifBlank { codecTag }} · $resolution",
                color = Color.White,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
            )
            if (s.actualCodecName.isNotBlank()) {
                Text(
                    text = s.actualCodecName,
                    color = Color(0xFF94A3B8),
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Text(
                text = "rx ${s.rxFps} / ren ${s.renderFps} fps · dec ${s.avgDecodeMs}ms · q ${s.queueDepth}",
                color = Color(0xFF93C5FD),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = "drop ${s.droppedRender} · kf ${s.keyframeRequests} · trunc ${s.truncatedDrops}" +
                    if (s.awaitingRecovery) " · WAIT_KF" else "",
                color = if (s.awaitingRecovery || s.truncatedDrops > 0) Color(0xFFFBBF24) else Color(0xFFCBD5E1),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

private fun DrawScope.drawHostLocalCursor(
    normX: Float,
    normY: Float,
    cursorBitmap: android.graphics.Bitmap?,
    hotspotX: Int,
    hotspotY: Int,
    scaleFactor: Float,
) {
    val px = normX.coerceIn(0f, 1f) * size.width
    val py = normY.coerceIn(0f, 1f) * size.height
    if (cursorBitmap != null && !cursorBitmap.isRecycled) {
        val dstW = (cursorBitmap.width * scaleFactor).roundToInt().coerceAtLeast(8)
        val dstH = (cursorBitmap.height * scaleFactor).roundToInt().coerceAtLeast(8)
        val offX = (px - hotspotX * scaleFactor).roundToInt()
        val offY = (py - hotspotY * scaleFactor).roundToInt()
        drawImage(
            image = cursorBitmap.asImageBitmap(),
            dstOffset = IntOffset(offX, offY),
            dstSize = IntSize(dstW, dstH),
        )
        return
    }
    val s = 18f * scaleFactor
    val path = Path().apply {
        moveTo(px, py)
        lineTo(px + s * 0.72f, py + s * 0.56f)
        lineTo(px + s * 0.39f, py + s * 0.61f)
        lineTo(px + s * 0.56f, py + s * 0.94f)
        lineTo(px + s * 0.39f, py + s)
        lineTo(px + s * 0.22f, py + s * 0.67f)
        lineTo(px, py + s * 0.83f)
        close()
    }
    drawPath(path, color = Color.White)
    drawPath(path, color = Color(0xFF0F172A), style = Stroke(width = 2f * scaleFactor))
}
