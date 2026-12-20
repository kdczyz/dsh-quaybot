package com.dsh.remote.ui.screens.chat

import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp

/**
 * BOT 模式「应用内悬浮窗 + 系统原生画中画」桥接，与标准模式 [HostScreenPipController] 对称：
 * - 应用内浮窗复用 [InAppFloatingWindow]，外观/拖拽/捏合缩放/轻点控制层与标准模式完全一致；
 * - 离开 App 时自动切入 Android 原生 PiP，回到 App 后恢复应用内浮窗；
 * - 浮窗只读，不发送任何屏幕控制事件。
 */
internal object BotScreenPipController {
    /** 当前承载浮窗的 BOT id；非 null 即表示应用内浮窗（或系统 PiP）处于打开状态。 */
    var activeBotId by mutableStateOf<String?>(null)

    val inAppFloatingVisible: Boolean get() = activeBotId != null
    var isInPip by mutableStateOf(false)

    /** 应用内悬浮窗的位置（px，相对根容器）；-1 表示尚未初始化。 */
    var floatingX by mutableFloatStateOf(-1f)
    var floatingY by mutableFloatStateOf(-1f)
    /** 应用内悬浮窗宽度（px）；-1 表示使用默认尺寸。高度按远端屏幕比例推导。 */
    var floatingWidth by mutableFloatStateOf(-1f)

    /** 浮窗内点击「放大」时递增；由 BOT 侧边栏接收并打开全屏虚拟屏幕。 */
    var fullscreenRequest by mutableIntStateOf(0)
    var fullscreenBotId: String? = null

    /** 最近一帧虚拟屏画面与分辨率，由侧边栏取流协程写入。 */
    var frameBitmap by mutableStateOf<ImageBitmap?>(null)
    var screenWidth by mutableIntStateOf(1280)
    var screenHeight by mutableIntStateOf(720)

    private var lastBotId: String? = null

    /** 由 MainActivity 注册：进入原生 PiP；返回是否成功。 */
    var enterPip: ((screenW: Int, screenH: Int, sourceRect: Rect?) -> Boolean)? = null

    fun enter(screenW: Int, screenH: Int, sourceRect: Rect? = null): Boolean {
        val fn = enterPip ?: return false
        return runCatching { fn(screenW, screenH, sourceRect) }.getOrDefault(false)
    }

    fun openInApp(botId: String) {
        if (lastBotId != null && lastBotId != botId) {
            floatingX = -1f
            floatingY = -1f
            floatingWidth = -1f
        }
        lastBotId = botId
        frameBitmap = null
        activeBotId = botId
    }

    fun closeInApp() {
        activeBotId = null
        frameBitmap = null
    }

    fun updateFrame(bitmap: ImageBitmap, width: Int, height: Int) {
        screenWidth = width.coerceAtLeast(2)
        screenHeight = height.coerceAtLeast(2)
        frameBitmap = bitmap
    }

    fun clearFrame() {
        frameBitmap = null
    }

    fun requestFullscreen(botId: String?) {
        fullscreenBotId = botId
        fullscreenRequest += 1
    }
}

/** 应用内 BOT 虚拟屏悬浮窗：与标准模式浮窗共用同一套样式与手势。 */
@Composable
internal fun BotScreenInAppFloatingContent() {
    val screenW = BotScreenPipController.screenWidth.coerceAtLeast(2)
    val screenH = BotScreenPipController.screenHeight.coerceAtLeast(2)
    InAppFloatingWindow(
        screenWidth = screenW,
        screenHeight = screenH,
        floatingX = BotScreenPipController.floatingX,
        floatingY = BotScreenPipController.floatingY,
        floatingWidth = BotScreenPipController.floatingWidth,
        onFloatingXChange = { BotScreenPipController.floatingX = it },
        onFloatingYChange = { BotScreenPipController.floatingY = it },
        onFloatingWidthChange = { BotScreenPipController.floatingWidth = it },
        onClose = { BotScreenPipController.closeInApp() },
        onExpand = {
            val botId = BotScreenPipController.activeBotId
            BotScreenPipController.closeInApp()
            BotScreenPipController.requestFullscreen(botId)
        },
    ) {
        BotScreenFloatingSurface(modifier = Modifier.fillMaxSize())
    }
}

/** Android 原生画中画窗口内容：只读展示 BOT 虚拟屏，不发送屏幕控制。 */
@Composable
internal fun BotScreenPipContent() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        BotScreenFloatingSurface(modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun BotScreenFloatingSurface(modifier: Modifier = Modifier) {
    val bitmap = BotScreenPipController.frameBitmap
    Box(
        modifier = modifier.background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "BOT 虚拟屏幕浮窗",
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = "正在获取画面…",
                color = Color(0xFFB4BDCB),
                fontSize = 11.sp,
            )
        }
    }
}
