package com.dsh.remote.ui.screens.chat

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 远程屏幕缩放与镜头边缘跟随数学模型（RustDesk / Windows App 风格）：
 * - 画面按原始宽高比等比缩放完整显示，绝不拉伸变形；
 * - 画面之外的空余区域由黑色背景补齐，整个手机屏仍然被铺满（黑边填充）；
 * - 当 zoom > 1f 时画面放大，移动鼠标指针靠近视口边缘（默认 16% 安全区）时，
 *   镜头自动跟随鼠标平移，保证指针始终处于视野安全区且画面不越界留白；
 * - 双指捏合以双指质心为锚点缩放，平移量按同一矩阵反算，保证手指下的远端像素不漂移。
 *
 * 标准模式（物理主屏）与 BOT 模式（虚拟屏）共用此数学模型。
 */
internal object VirtualScreenCameraMath {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 4f
    const val DEFAULT_EDGE_MARGIN_FRACTION = 0.16f

    data class ViewportMetrics(
        val drawWidth: Float,
        val drawHeight: Float,
        val left: Float,
        val top: Float,
        val maxPanX: Float,
        val maxPanY: Float,
    )

    fun computeMetrics(
        viewportW: Float,
        viewportH: Float,
        screenW: Int,
        screenH: Int,
        zoom: Float,
        panX: Float,
        panY: Float,
    ): ViewportMetrics {
        val vw = viewportW.coerceAtLeast(1f)
        val vh = viewportH.coerceAtLeast(1f)
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val z = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        // 等比适配：宽度和高度用同一缩放系数，保证画面不变形。
        // 未覆盖的空余部分由外层黑色背景补齐（黑边填充），整个手机屏依旧铺满。
        val baseScale = minOf(vw / sw, vh / sh)
        val drawW = sw * baseScale * z
        val drawH = sh * baseScale * z
        val maxPanX = ((drawW - vw) / 2f).coerceAtLeast(0f)
        val maxPanY = ((drawH - vh) / 2f).coerceAtLeast(0f)
        val clampedX = panX.coerceIn(-maxPanX, maxPanX)
        val clampedY = panY.coerceIn(-maxPanY, maxPanY)
        val left = (vw - drawW) / 2f + clampedX
        val top = (vh - drawH) / 2f + clampedY
        return ViewportMetrics(
            drawWidth = drawW,
            drawHeight = drawH,
            left = left,
            top = top,
            maxPanX = maxPanX,
            maxPanY = maxPanY,
        )
    }

    fun clampPan(
        viewportW: Float,
        viewportH: Float,
        screenW: Int,
        screenH: Int,
        zoom: Float,
        panX: Float,
        panY: Float,
    ): Pair<Float, Float> {
        val m = computeMetrics(viewportW, viewportH, screenW, screenH, zoom, panX, panY)
        return panX.coerceIn(-m.maxPanX, m.maxPanX) to panY.coerceIn(-m.maxPanY, m.maxPanY)
    }

    fun cursorToViewport(
        metrics: ViewportMetrics,
        screenW: Int,
        screenH: Int,
        cursorX: Float,
        cursorY: Float,
    ): Offset {
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val vx = metrics.left + (cursorX / sw) * metrics.drawWidth
        val vy = metrics.top + (cursorY / sh) * metrics.drawHeight
        return Offset(vx, vy)
    }

    /** 视口坐标 → 远端屏幕坐标（触控模式直触用），结果钳制在远端屏幕范围内。 */
    fun viewportToCursor(
        metrics: ViewportMetrics,
        screenW: Int,
        screenH: Int,
        viewportX: Float,
        viewportY: Float,
    ): Offset {
        val sw = screenW.coerceAtLeast(1).toFloat()
        val sh = screenH.coerceAtLeast(1).toFloat()
        val drawW = metrics.drawWidth.coerceAtLeast(1f)
        val drawH = metrics.drawHeight.coerceAtLeast(1f)
        val rx = ((viewportX - metrics.left) / drawW) * sw
        val ry = ((viewportY - metrics.top) / drawH) * sh
        return Offset(
            rx.coerceIn(0f, (sw - 1f).coerceAtLeast(0f)),
            ry.coerceIn(0f, (sh - 1f).coerceAtLeast(0f)),
        )
    }

    /** 视口坐标是否落在远端画面内（黑边区域不触发触控）。 */
    fun isInsideContent(metrics: ViewportMetrics, viewportX: Float, viewportY: Float): Boolean {
        val right = metrics.left + metrics.drawWidth
        val bottom = metrics.top + metrics.drawHeight
        return viewportX >= metrics.left && viewportX <= right &&
            viewportY >= metrics.top && viewportY <= bottom
    }

    /**
     * 当画面放大（zoom > 1）且鼠标指针进入视口边缘安全区时，平滑推镜头跟随鼠标。
     */
    fun followCursorEdgePan(
        viewportW: Float,
        viewportH: Float,
        screenW: Int,
        screenH: Int,
        zoom: Float,
        panX: Float,
        panY: Float,
        cursorX: Float,
        cursorY: Float,
        marginFraction: Float = DEFAULT_EDGE_MARGIN_FRACTION,
    ): Pair<Float, Float> {
        val m = computeMetrics(viewportW, viewportH, screenW, screenH, zoom, panX, panY)
        if (m.maxPanX <= 0f && m.maxPanY <= 0f) return 0f to 0f

        val vw = viewportW.coerceAtLeast(1f)
        val vh = viewportH.coerceAtLeast(1f)
        val marginX = (vw * marginFraction).coerceIn(24f, vw * 0.35f)
        val marginY = (vh * marginFraction).coerceIn(24f, vh * 0.35f)
        val pos = cursorToViewport(m, screenW, screenH, cursorX, cursorY)

        var nextPanX = panX.coerceIn(-m.maxPanX, m.maxPanX)
        var nextPanY = panY.coerceIn(-m.maxPanY, m.maxPanY)

        if (m.maxPanX > 0f) {
            if (pos.x < marginX) {
                nextPanX += (marginX - pos.x)
            } else if (pos.x > vw - marginX) {
                nextPanX -= (pos.x - (vw - marginX))
            }
            nextPanX = nextPanX.coerceIn(-m.maxPanX, m.maxPanX)
        }
        if (m.maxPanY > 0f) {
            if (pos.y < marginY) {
                nextPanY += (marginY - pos.y)
            } else if (pos.y > vh - marginY) {
                nextPanY -= (pos.y - (vh - marginY))
            }
            nextPanY = nextPanY.coerceIn(-m.maxPanY, m.maxPanY)
        }
        return nextPanX to nextPanY
    }
}

/**
 * 摄像头挖孔避让数学（纯函数，便于单测）。
 */
internal data class ScreenCutout(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    val isPresent: Boolean get() = left > 0 || top > 0 || right > 0 || bottom > 0
    val widthPx: Int get() = (right - left).coerceAtLeast(0)
    val heightPx: Int get() = (bottom - top).coerceAtLeast(0)
}

internal object CutoutAvoidance {

    enum class HudSide { LEFT, CENTER, RIGHT }

    fun chooseHudSide(screenWidth: Int, cutout: ScreenCutout): HudSide {
        val w = screenWidth.coerceAtLeast(1)
        if (!cutout.isPresent || cutout.widthPx <= 0) return HudSide.CENTER
        val cutoutCenter = (cutout.left + cutout.right) / 2f
        val leftThird = w / 3f
        val rightThird = w * 2f / 3f
        return when {
            cutoutCenter < leftThird -> HudSide.RIGHT
            cutoutCenter > rightThird -> HudSide.LEFT
            else -> HudSide.CENTER
        }
    }

    fun topOffsetPx(screenWidth: Int, cutout: ScreenCutout, cutoutTopInset: Int = 0): Int {
        val side = chooseHudSide(screenWidth, cutout)
        if (side != HudSide.CENTER || !cutout.isPresent) return 0
        val target = cutout.bottom + GAP_PX
        return (target - cutoutTopInset).coerceAtLeast(0)
    }

    fun horizontalAvoidPx(screenWidth: Int, cutout: ScreenCutout): Pair<Int, Int> {
        val side = chooseHudSide(screenWidth, cutout)
        if (!cutout.isPresent || cutout.widthPx <= 0) return 0 to 0
        val avoid = cutout.widthPx + GAP_PX
        return when (side) {
            HudSide.RIGHT -> avoid to 0
            HudSide.LEFT -> 0 to avoid
            HudSide.CENTER -> 0 to 0
        }
    }

    data class FullscreenHudInsetsPx(
        val start: Int,
        val top: Int,
        val end: Int,
        val bottom: Int,
    )

    fun resolveFullscreenHudInsetsPx(
        screenWidth: Int,
        screenHeight: Int,
        safeInsetLeft: Int,
        safeInsetTop: Int,
        safeInsetRight: Int,
        safeInsetBottom: Int,
        statusBarTop: Int = 0,
        boundingRects: List<ScreenCutout> = emptyList(),
        gapPx: Int = GAP_PX,
    ): FullscreenHudInsetsPx {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        var maxTop = maxOf(safeInsetTop.coerceAtLeast(0), statusBarTop.coerceAtLeast(0))
        var maxLeft = safeInsetLeft.coerceAtLeast(0)
        var maxRight = safeInsetRight.coerceAtLeast(0)
        var maxBottom = safeInsetBottom.coerceAtLeast(0)
        for (rect in boundingRects) {
            if (!rect.isPresent) continue
            if (rect.top <= h / 4 && rect.bottom > 0 && rect.bottom <= h / 3) {
                maxTop = maxOf(maxTop, rect.bottom)
            }
            if (rect.left <= w / 4 && rect.right > 0 && rect.right <= w / 3) {
                maxLeft = maxOf(maxLeft, rect.right)
            }
            if (rect.right >= w * 3 / 4 && rect.left < w && (w - rect.left) <= w / 3) {
                maxRight = maxOf(maxRight, (w - rect.left).coerceAtLeast(0))
            }
            if (rect.bottom >= h * 3 / 4 && rect.top < h && (h - rect.top) <= h / 3) {
                maxBottom = maxOf(maxBottom, (h - rect.top).coerceAtLeast(0))
            }
        }
        val g = gapPx.coerceAtLeast(0)
        return FullscreenHudInsetsPx(
            start = if (maxLeft > 0) maxLeft + g else g,
            top = if (maxTop > 0) maxTop + g else g,
            end = if (maxRight > 0) maxRight + g else g,
            bottom = if (maxBottom > 0) maxBottom + g else g,
        )
    }

    private const val GAP_PX = 8
}

internal class FullscreenOverlayController {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
}

internal val LocalFullscreenOverlayController = staticCompositionLocalOf<FullscreenOverlayController?> { null }

internal enum class FullscreenGestureMode {
    NONE,
    IGNORED,
    MOVE_CURSOR,
    LONG_PRESS_READY,
    DRAGGING,
    TOUCH_DRAGGING,
    TOUCH_LONG_PRESS_CONSUMED,
    TWO_FINGER_DECIDING,
    TWO_FINGER_SCROLL,
    TWO_FINGER_ZOOM,
}

internal enum class VirtualScreenInputMode(val storageValue: String) {
    TOUCH("touch"),
    POINTER("pointer");

    companion object {
        fun fromStorage(raw: String?): VirtualScreenInputMode =
            entries.firstOrNull { it.storageValue == raw } ?: TOUCH
    }
}

internal object VirtualScreenInputModeStore {
    private const val PREFS = "dsh_virtual_screen_input_mode"
    private const val KEY_PREFIX = "bot_"

    internal fun prefsKey(botId: String): String = "$KEY_PREFIX$botId"

    fun load(context: Context, botId: String): VirtualScreenInputMode {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return VirtualScreenInputMode.fromStorage(sp.getString(prefsKey(botId), null))
    }

    fun save(context: Context, botId: String, mode: VirtualScreenInputMode) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(prefsKey(botId), mode.storageValue).apply()
    }
}

internal object RemoteHostOsStore {
    private const val PREFS = "dsh_remote_screen_host_os"
    private const val KEY_PREFIX = "host_"

    internal fun prefsKey(hostKey: String): String = "$KEY_PREFIX$hostKey"

    fun load(context: Context, hostKey: String): RemoteHostOs {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return RemoteHostOs.fromStorage(sp.getString(prefsKey(hostKey), null))
    }

    fun save(context: Context, hostKey: String, os: RemoteHostOs) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(prefsKey(hostKey), os.storageValue).apply()
    }
}

/**
 * 判断单指移动是否超过拖拽阈值：按「相对按下点的欧氏位移」计算，
 * 避免高 DPI 屏幕上点击/长按时的微小原地抖动累加后误触成拖拽。
 */
internal fun isBeyondDragSlop(start: Offset, current: Offset, slopPx: Float): Boolean =
    (current - start).getDistance() > slopPx.coerceAtLeast(1f)

/**
 * 生成一次点击的有序事件序列：
 * - 始终先发送 `Move(x, y)` 确保 Windows / macOS / Linux 远端指针与悬停焦点已落到目标点；
 * - Linux X11 下（`splitIntoDownUp = true`）拆分为 `Down → Up`（双击为两组），
 *   通过输入泵 12ms 间隔给 GTK3 / XFCE / Qt / Electron 真实的按键按住与双击间隔，
 *   避免 XTest 0ms press/release 导致右键无响应或双击图标打不开。
 */
internal fun pointerClickSequence(
    button: RemoteMouseButton,
    x: Float,
    y: Float,
    double: Boolean = false,
    splitIntoDownUp: Boolean = false,
): List<RemotePointerEvent> {
    if (!splitIntoDownUp) {
        return listOf(
            RemotePointerEvent.Move(x, y),
            RemotePointerEvent.Click(button = button, x = x, y = y, double = double),
        )
    }
    return buildList {
        add(RemotePointerEvent.Move(x, y))
        val times = if (double) 2 else 1
        repeat(times) {
            add(RemotePointerEvent.Down(button = button, x = x, y = y))
            add(RemotePointerEvent.Up(button = button, x = x, y = y))
        }
    }
}

/**
 * 生成拖拽起点的有序事件序列：
 * 先将指针准确移至按下点再 `Down`，若当前点已偏移再补发一帧 `Move`。
 */
internal fun pointerDragStartSequence(
    button: RemoteMouseButton,
    downX: Float,
    downY: Float,
    currentX: Float,
    currentY: Float,
): List<RemotePointerEvent> = buildList {
    add(RemotePointerEvent.Move(downX, downY))
    add(RemotePointerEvent.Down(button = button, x = downX, y = downY))
    if (currentX != downX || currentY != downY) {
        add(RemotePointerEvent.Move(currentX, currentY))
    }
}

/** 虚拟指针移动灵敏度：沿用原有缩放自适应曲线，整体降为 0.5 倍速度。 */
internal fun virtualPointerSensitivity(zoom: Float): Float {
    val base = (1.45f / sqrt(zoom.coerceAtLeast(0.01f))).coerceIn(0.65f, 1.55f)
    return base * 0.5f
}

internal enum class TwoFingerGestureKind {
    PENDING,
    ZOOM,
    SCROLL,
}

internal fun decideTwoFingerGesture(
    touchMode: Boolean,
    takenOver: Boolean,
    spanDiff: Float,
    spanRatio: Float,
    verticalMove: Float,
): TwoFingerGestureKind {
    val zoomIntent = if (touchMode) {
        spanDiff > 24f && spanDiff > verticalMove * 1.5f
    } else {
        spanDiff > 22f || spanRatio > 0.08f
    }
    return when {
        !takenOver -> TwoFingerGestureKind.ZOOM
        zoomIntent -> TwoFingerGestureKind.ZOOM
        verticalMove > (if (touchMode) 16f else 18f) -> TwoFingerGestureKind.SCROLL
        else -> TwoFingerGestureKind.PENDING
    }
}

internal enum class PointerVisualState {
    IDLE,
    LEFT_CLICK,
    RIGHT_CLICK,
    LONG_PRESS_READY,
    DRAGGING,
}

/**
 * 单个全屏远程屏幕的交互状态。标准模式与 BOT 模式共用同一份状态机：
 * 画面尺寸、视口尺寸、缩放/平移、远端像素光标与触点反馈都集中在这里。
 */
@Stable
internal class RemoteScreenInteractionState(
    initialScreenW: Int,
    initialScreenH: Int,
    initialCursorX: Float,
    initialCursorY: Float,
) {
    var viewportW by mutableFloatStateOf(1f)
    var viewportH by mutableFloatStateOf(1f)
    var screenW by mutableIntStateOf(initialScreenW.coerceAtLeast(1))
    var screenH by mutableIntStateOf(initialScreenH.coerceAtLeast(1))
    var zoom by mutableFloatStateOf(VirtualScreenCameraMath.MIN_ZOOM)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)
    var cursorX by mutableFloatStateOf(initialCursorX.coerceIn(0f, (initialScreenW - 1).coerceAtLeast(0).toFloat()))
    var cursorY by mutableFloatStateOf(initialCursorY.coerceIn(0f, (initialScreenH - 1).coerceAtLeast(0).toFloat()))
    var pointerVisual by mutableStateOf(PointerVisualState.IDLE)
    var touchPoint by mutableStateOf<Offset?>(null)
    var lastTapUpMs by mutableLongStateOf(0L)
    var lastTapPos by mutableStateOf<Offset?>(null)
    /** 当前已在远端按住、尚未发送 Up 的鼠标按键；保证任何异常/退出/切换都能 1:1 配对释放。 */
    var activeDragButton by mutableStateOf<RemoteMouseButton?>(null)
    private var activeDragX = 0f
    private var activeDragY = 0f
    /** 每次新手势/拖拽释放递增，确保 Linux 延迟兜底 Up 不会误打断后续新手势。 */
    var gestureEpoch by mutableLongStateOf(0L)
    var onCursorChange: ((Float, Float) -> Unit)? = null

    fun nextGestureEpoch(): Long {
        gestureEpoch += 1L
        return gestureEpoch
    }

    fun beginDrag(button: RemoteMouseButton, x: Float, y: Float) {
        activeDragButton = button
        activeDragX = x.coerceIn(0f, (screenW - 1).coerceAtLeast(0).toFloat())
        activeDragY = y.coerceIn(0f, (screenH - 1).coerceAtLeast(0).toFloat())
    }

    fun updateDrag(x: Float, y: Float) {
        activeDragX = x.coerceIn(0f, (screenW - 1).coerceAtLeast(0).toFloat())
        activeDragY = y.coerceIn(0f, (screenH - 1).coerceAtLeast(0).toFloat())
    }

    /** 断连或失去控制权时仅重置本地拖拽状态（不再向已断开通道补发）。 */
    fun clearDragState() {
        activeDragButton = null
        pointerVisual = PointerVisualState.IDLE
        touchPoint = null
    }

    /** 强制释放仍在按住的鼠标按键（幂等，保证 Down/Up 严格 1:1 配对）。 */
    fun forceReleaseDrag(onInput: (RemotePointerEvent) -> Unit) {
        val button = activeDragButton ?: return
        activeDragButton = null
        val rx = activeDragX
        val ry = activeDragY
        pointerVisual = PointerVisualState.IDLE
        touchPoint = null
        onInput(RemotePointerEvent.Up(button, rx, ry))
    }

    fun resetTapHistory() {
        lastTapUpMs = 0L
        lastTapPos = null
    }

    fun metrics(): VirtualScreenCameraMath.ViewportMetrics = VirtualScreenCameraMath.computeMetrics(
        viewportW, viewportH, screenW, screenH, zoom, panX, panY,
    )

    fun updateViewport(width: Float, height: Float) {
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        if (viewportW != w || viewportH != h) {
            viewportW = w
            viewportH = h
            clampPan()
        }
    }

    fun updateScreen(width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        if (screenW != w || screenH != h) {
            screenW = w
            screenH = h
            cursorX = cursorX.coerceIn(0f, (w - 1).coerceAtLeast(0).toFloat())
            cursorY = cursorY.coerceIn(0f, (h - 1).coerceAtLeast(0).toFloat())
            clampPan()
        }
    }

    fun setCursor(x: Float, y: Float, notify: Boolean = true) {
        val nx = x.coerceIn(0f, (screenW - 1).coerceAtLeast(0).toFloat())
        val ny = y.coerceIn(0f, (screenH - 1).coerceAtLeast(0).toFloat())
        if (cursorX != nx || cursorY != ny) {
            cursorX = nx
            cursorY = ny
            if (notify) onCursorChange?.invoke(nx, ny)
        }
    }

    fun clampPan() {
        val (cx, cy) = VirtualScreenCameraMath.clampPan(
            viewportW, viewportH, screenW, screenH, zoom, panX, panY,
        )
        if (cx != panX) panX = cx
        if (cy != panY) panY = cy
    }

    fun resetZoom() {
        zoom = VirtualScreenCameraMath.MIN_ZOOM
        panX = 0f
        panY = 0f
    }
}

internal data class RemoteScreenGestureConfig(
    val readOnlyHint: String = "当前为只读观看，点击「接管」即可操作",
    val touchLongPressMs: Long = 420L,
    val pointerLongPressMs: Long = 320L,
    val tapMaxMs: Long = 320L,
    val dragSlopPx: Float = 14f,
    val moveThrottleMs: Long = 16L,
    val scrollThrottleMs: Long = 50L,
    val scrollThresholdPx: Float = 24f,
    val scrollStepUnit: Int = 2,
    val doubleTapWindowMs: Long = 260L,
    val doubleTapDistanceMultiplier: Float = 2.6f,
    /** 为 true 时点击拆分为 `Move → Down → Up`，提升 Linux X11/GTK3/XFCE 右键与双击可靠性。 */
    val splitClickIntoDownUp: Boolean = false,
    /** 为 true 时拖拽松开后额外延后补发一次幂等 `Up`（新手势开始时自动取消）。 */
    val sendBackupDragRelease: Boolean = false,
    val backupDragReleaseDelayMs: Long = 65L,
) {
    companion object {
        fun forHostOs(os: RemoteHostOs, readOnlyHint: String = ""): RemoteScreenGestureConfig =
            if (os == RemoteHostOs.LINUX) {
                // 服务端 X11 守护进程已采用独立 inputDpy 线程安全原子 click（含真实 16ms 按压与 45ms 双击间隔），
                // 客户端走原子 Click（splitClickIntoDownUp=false）避免普通点击拆包卡键，同时保留拖拽兜底 Up 与平滑滚动。
                RemoteScreenGestureConfig(
                    readOnlyHint = readOnlyHint,
                    touchLongPressMs = 420L,
                    pointerLongPressMs = 320L,
                    dragSlopPx = 18f,
                    moveThrottleMs = 20L,
                    scrollThrottleMs = 55L,
                    scrollThresholdPx = 28f,
                    scrollStepUnit = 1,
                    splitClickIntoDownUp = false,
                    sendBackupDragRelease = true,
                    backupDragReleaseDelayMs = 65L,
                )
            } else {
                RemoteScreenGestureConfig(readOnlyHint = readOnlyHint)
            }
    }
}

/**
 * 两种模式共用的全屏手势层（RustDesk 移动端交互映射）：
 * - 触控模式：点按=左键，同位置快速双击=双击，长按=右键，按下滑动=左键拖拽，双指上下滑=滚轮，捏合=缩放；
 * - 虚拟指针模式：整屏触控板，滑动=相对移动（缩放自适应灵敏度），点按=左键，长按=右键，
 *   长按后滑动=左键拖拽，双指=滚轮/缩放；
 * - 未接管时只允许双指缩放与放大后的平移浏览，不发送任何输入事件；
 * - 所有 Click / Down / Wheel 之前都会先发送同坐标 Move，确保 Windows / macOS / Linux 光标焦点就绪；
 * - 通过 [RemoteScreenInteractionState.activeDragButton] 严格保证每次 Down 必然配对且仅配对一次 Up。
 */
@Composable
internal fun Modifier.remoteScreenGestures(
    state: RemoteScreenInteractionState,
    inputMode: VirtualScreenInputMode,
    takenOver: Boolean,
    connected: Boolean,
    screenRunning: Boolean = true,
    config: RemoteScreenGestureConfig = RemoteScreenGestureConfig(),
    onInput: (RemotePointerEvent) -> Unit,
    onHint: (String) -> Unit = {},
): Modifier {
    val latestTakenOver by rememberUpdatedState(takenOver)
    val latestConnected by rememberUpdatedState(connected)
    val latestRunning by rememberUpdatedState(screenRunning)
    val latestConfig by rememberUpdatedState(config)
    val latestOnInput by rememberUpdatedState(onInput)
    val latestOnHint by rememberUpdatedState(onHint)
    val scope = rememberCoroutineScope()
    val view = LocalView.current

    return this.pointerInput(state, inputMode) {
        val touchMode = inputMode == VirtualScreenInputMode.TOUCH
        awaitEachGesture {
            val firstDown = awaitFirstDown(requireUnconsumed = false)
            state.nextGestureEpoch()
            val activePointerId = firstDown.id
            val downPos = firstDown.position
            val downTimeMs = System.currentTimeMillis()
            val cfg = latestConfig
            val effectiveDragSlopPx = maxOf(
                cfg.dragSlopPx,
                (viewConfiguration.touchSlop * if (cfg.splitClickIntoDownUp) 1.0f else 0.75f)
                    .coerceIn(14f, 38f),
            )
            val canControl = latestTakenOver && latestConnected && latestRunning
            var mode = FullscreenGestureMode.NONE
            var longPressJob: Job? = null
            var movedBeyondSlop = false
            var lastSendMs = 0L
            var lastUpPos: Offset? = null
            var maxPointers = 1

            // 兜底：若上一轮手势因极端情况遗留未松开的按键，在新手势开始前立即补发 Up。
            if (canControl && state.activeDragButton != null) {
                state.forceReleaseDrag(latestOnInput)
            }

            val downMetrics = state.metrics()
            val downInsideContent = VirtualScreenCameraMath.isInsideContent(downMetrics, downPos.x, downPos.y)
            val downRemote = if (touchMode && downInsideContent) {
                VirtualScreenCameraMath.viewportToCursor(
                    downMetrics, state.screenW, state.screenH, downPos.x, downPos.y,
                )
            } else {
                Offset(state.cursorX, state.cursorY)
            }
            // 虚拟指针模式下支持「双击按住并滑动」快速拖拽（Precision Touchpad 真实触控板体验）。
            val pointerDoubleTapDragArmed = !touchMode &&
                canControl &&
                (downTimeMs - state.lastTapUpMs) in 1L..cfg.doubleTapWindowMs
            var remoteX = downRemote.x
            var remoteY = downRemote.y
            var twoFingerStartMs = 0L
            var twoFingerMovedPx = 0f

            if (touchMode && downInsideContent && canControl) {
                state.setCursor(downRemote.x, downRemote.y)
                state.touchPoint = downPos
                state.pointerVisual = PointerVisualState.IDLE
            }

            var initSpan = 0f
            var prevSpan = 0f
            var initCentroid = Offset.Zero
            var prevCentroid = Offset.Zero
            var scrollAccum = 0f

            fun cancelLongPress() {
                longPressJob?.cancel()
                longPressJob = null
            }

            fun remotePointAt(pos: Offset): Offset {
                val m = state.metrics()
                return VirtualScreenCameraMath.viewportToCursor(m, state.screenW, state.screenH, pos.x, pos.y)
            }

            fun haptic(constant: Int = HapticFeedbackConstants.VIRTUAL_KEY) {
                view.performHapticFeedback(constant)
            }

            fun emitClick(button: RemoteMouseButton, x: Float, y: Float, double: Boolean = false) {
                pointerClickSequence(
                    button = button,
                    x = x,
                    y = y,
                    double = double,
                    splitIntoDownUp = cfg.splitClickIntoDownUp,
                ).forEach { latestOnInput(it) }
            }

            fun scheduleBackupRelease(button: RemoteMouseButton, x: Float, y: Float) {
                if (!cfg.sendBackupDragRelease) return
                val releaseEpoch = state.nextGestureEpoch()
                scope.launch {
                    delay(cfg.backupDragReleaseDelayMs)
                    if (state.gestureEpoch == releaseEpoch &&
                        state.activeDragButton == null &&
                        latestTakenOver && latestConnected && latestRunning
                    ) {
                        latestOnInput(RemotePointerEvent.Up(button, x, y))
                    }
                }
            }

            fun emitDragStart(downX: Float, downY: Float, currentX: Float, currentY: Float) {
                state.beginDrag(RemoteMouseButton.LEFT, downX, downY)
                pointerDragStartSequence(
                    button = RemoteMouseButton.LEFT,
                    downX = downX,
                    downY = downY,
                    currentX = currentX,
                    currentY = currentY,
                ).forEach { latestOnInput(it) }
                state.updateDrag(currentX, currentY)
            }

            fun releaseActiveDrag(flushMove: Boolean = false, scheduleBackup: Boolean = false) {
                if (mode == FullscreenGestureMode.DRAGGING) {
                    val cx = state.cursorX
                    val cy = state.cursorY
                    state.updateDrag(cx, cy)
                    if (flushMove) latestOnInput(RemotePointerEvent.Move(cx, cy))
                    val releasedBtn = state.activeDragButton
                    state.forceReleaseDrag(latestOnInput)
                    if (scheduleBackup && releasedBtn != null) {
                        scheduleBackupRelease(releasedBtn, cx, cy)
                    }
                    mode = FullscreenGestureMode.NONE
                } else if (mode == FullscreenGestureMode.TOUCH_DRAGGING) {
                    state.updateDrag(remoteX, remoteY)
                    if (flushMove) latestOnInput(RemotePointerEvent.Move(remoteX, remoteY))
                    val releasedBtn = state.activeDragButton
                    state.forceReleaseDrag(latestOnInput)
                    if (scheduleBackup && releasedBtn != null) {
                        scheduleBackupRelease(releasedBtn, remoteX, remoteY)
                    }
                    mode = FullscreenGestureMode.NONE
                } else if (state.activeDragButton != null) {
                    val releasedBtn = state.activeDragButton
                    state.forceReleaseDrag(latestOnInput)
                    if (scheduleBackup && releasedBtn != null) {
                        scheduleBackupRelease(releasedBtn, remoteX, remoteY)
                    }
                }
            }

            // 整个手势包在 try/finally 中：系统取消触摸、组合销毁、切屏或指针中断时也必须补发 mouseup，
            // 否则远端会停在「按住拖拽」状态。
            try {
                if (canControl) {
                    longPressJob = scope.launch {
                        delay(if (touchMode) cfg.touchLongPressMs else cfg.pointerLongPressMs)
                        if (!isActive || mode != FullscreenGestureMode.NONE || movedBeyondSlop) return@launch
                        if (touchMode) {
                            if (!downInsideContent) return@launch
                            mode = FullscreenGestureMode.TOUCH_LONG_PRESS_CONSUMED
                            state.resetTapHistory()
                            state.pointerVisual = PointerVisualState.RIGHT_CLICK
                            state.touchPoint = downPos
                            haptic(HapticFeedbackConstants.LONG_PRESS)
                            state.setCursor(downRemote.x, downRemote.y)
                            emitClick(RemoteMouseButton.RIGHT, downRemote.x, downRemote.y)
                        } else {
                            mode = FullscreenGestureMode.LONG_PRESS_READY
                            state.resetTapHistory()
                            state.pointerVisual = PointerVisualState.LONG_PRESS_READY
                            haptic(HapticFeedbackConstants.LONG_PRESS)
                        }
                    }
                }

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size > maxPointers) maxPointers = pressed.size
                        if (pressed.isEmpty()) {
                            lastUpPos = event.changes.firstOrNull { it.id == activePointerId }?.position
                                ?: event.changes.firstOrNull()?.position
                            break
                        }

                        if (pressed.size >= 2) {
                            cancelLongPress()
                            state.resetTapHistory()
                            releaseActiveDrag(flushMove = false, scheduleBackup = true)
                            val p0 = pressed[0].position
                            val p1 = pressed[1].position
                            val curSpan = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                            val curCentroid = Offset((p0.x + p1.x) / 2f, (p0.y + p1.y) / 2f)

                            if (mode != FullscreenGestureMode.TWO_FINGER_DECIDING &&
                                mode != FullscreenGestureMode.TWO_FINGER_SCROLL &&
                                mode != FullscreenGestureMode.TWO_FINGER_ZOOM
                            ) {
                                mode = FullscreenGestureMode.TWO_FINGER_DECIDING
                                initSpan = curSpan
                                prevSpan = curSpan
                                initCentroid = curCentroid
                                prevCentroid = curCentroid
                                scrollAccum = 0f
                                twoFingerStartMs = System.currentTimeMillis()
                                twoFingerMovedPx = 0f
                            } else {
                                twoFingerMovedPx += (curCentroid - prevCentroid).getDistance() + abs(curSpan - prevSpan)
                                if (mode == FullscreenGestureMode.TWO_FINGER_DECIDING) {
                                    val spanDiff = abs(curSpan - initSpan)
                                    val spanRatio = if (initSpan > 1f) abs(curSpan / initSpan - 1f) else 0f
                                    val dyFromInit = abs(curCentroid.y - initCentroid.y)
                                    when (
                                        decideTwoFingerGesture(
                                            touchMode = touchMode,
                                            takenOver = canControl,
                                            spanDiff = spanDiff,
                                            spanRatio = spanRatio,
                                            verticalMove = dyFromInit,
                                        )
                                    ) {
                                        TwoFingerGestureKind.ZOOM ->
                                            mode = FullscreenGestureMode.TWO_FINGER_ZOOM
                                        TwoFingerGestureKind.SCROLL ->
                                            mode = FullscreenGestureMode.TWO_FINGER_SCROLL
                                        TwoFingerGestureKind.PENDING -> Unit
                                    }
                                }

                                when (mode) {
                                    FullscreenGestureMode.TWO_FINGER_ZOOM -> {
                                        val factor = if (prevSpan > 1f) (curSpan / prevSpan) else 1f
                                        val prevZoom = state.zoom
                                        val newZoom = (prevZoom * factor).coerceIn(
                                            VirtualScreenCameraMath.MIN_ZOOM,
                                            VirtualScreenCameraMath.MAX_ZOOM,
                                        )
                                        val scaleRatio = if (prevZoom > 0.001f) newZoom / prevZoom else 1f
                                        val centerOffsetX = curCentroid.x - state.viewportW / 2f
                                        val centerOffsetY = curCentroid.y - state.viewportH / 2f
                                        val panDelta = curCentroid - prevCentroid
                                        val rawPanX = state.panX * scaleRatio +
                                            centerOffsetX * (1f - scaleRatio) + panDelta.x
                                        val rawPanY = state.panY * scaleRatio +
                                            centerOffsetY * (1f - scaleRatio) + panDelta.y
                                        val (clampedX, clampedY) = VirtualScreenCameraMath.clampPan(
                                            state.viewportW, state.viewportH, state.screenW, state.screenH,
                                            newZoom, rawPanX, rawPanY,
                                        )
                                        state.zoom = newZoom
                                        state.panX = clampedX
                                        state.panY = clampedY
                                    }
                                    FullscreenGestureMode.TWO_FINGER_SCROLL -> {
                                        val dy = curCentroid.y - prevCentroid.y
                                        scrollAccum += dy
                                        val now = System.currentTimeMillis()
                                        if (abs(scrollAccum) >= cfg.scrollThresholdPx &&
                                            now - lastSendMs >= cfg.scrollThrottleMs
                                        ) {
                                            // 双指上滑 (dy < 0) 查看下方内容 → 滚轮向下 (deltaY > 0)
                                            val magnitude = ((abs(scrollAccum) / cfg.scrollThresholdPx).toInt().coerceIn(1, 3)) *
                                                cfg.scrollStepUnit.coerceAtLeast(1)
                                            val deltaY = if (scrollAccum < 0f) magnitude else -magnitude
                                            scrollAccum = 0f
                                            lastSendMs = now
                                            val scrollPos = if (touchMode) {
                                                remotePointAt(curCentroid)
                                            } else {
                                                Offset(state.cursorX, state.cursorY)
                                            }
                                            latestOnInput(RemotePointerEvent.Move(scrollPos.x, scrollPos.y))
                                            latestOnInput(RemotePointerEvent.Wheel(scrollPos.x, scrollPos.y, deltaY))
                                        }
                                    }
                                    else -> {}
                                }
                                prevSpan = curSpan
                                prevCentroid = curCentroid
                            }
                            pressed.forEach { it.consume() }
                            continue
                        }

                        // 双指刚抬起一根时，剩余单指不再触发点击/漂移。
                        if (mode == FullscreenGestureMode.TWO_FINGER_DECIDING ||
                            mode == FullscreenGestureMode.TWO_FINGER_SCROLL ||
                            mode == FullscreenGestureMode.TWO_FINGER_ZOOM
                        ) {
                            pressed.first().consume()
                            continue
                        }

                        val ch = pressed.firstOrNull { it.id == activePointerId } ?: pressed.first()
                        val delta = ch.position - ch.previousPosition
                        if (delta == Offset.Zero) continue
                        if (!movedBeyondSlop && isBeyondDragSlop(downPos, ch.position, effectiveDragSlopPx)) {
                            movedBeyondSlop = true
                        }

                        if (!canControl) {
                            if (state.zoom > 1.01f && movedBeyondSlop) {
                                cancelLongPress()
                                val (cx, cy) = VirtualScreenCameraMath.clampPan(
                                    state.viewportW, state.viewportH, state.screenW, state.screenH,
                                    state.zoom, state.panX + delta.x, state.panY + delta.y,
                                )
                                state.panX = cx
                                state.panY = cy
                            }
                            ch.consume()
                            continue
                        }

                        if (touchMode) {
                            when (mode) {
                                FullscreenGestureMode.NONE -> {
                                    if (movedBeyondSlop) {
                                        cancelLongPress()
                                        state.resetTapHistory()
                                        if (downInsideContent) {
                                            mode = FullscreenGestureMode.TOUCH_DRAGGING
                                            state.pointerVisual = PointerVisualState.DRAGGING
                                            state.touchPoint = ch.position
                                            haptic()
                                            val now = System.currentTimeMillis()
                                            lastSendMs = now
                                            val curRemote = remotePointAt(ch.position)
                                            remoteX = curRemote.x
                                            remoteY = curRemote.y
                                            state.setCursor(remoteX, remoteY)
                                            emitDragStart(
                                                downX = downRemote.x,
                                                downY = downRemote.y,
                                                currentX = remoteX,
                                                currentY = remoteY,
                                            )
                                        } else {
                                            mode = FullscreenGestureMode.IGNORED
                                        }
                                    }
                                }
                                FullscreenGestureMode.TOUCH_DRAGGING -> {
                                    val curRemote = remotePointAt(ch.position)
                                    remoteX = curRemote.x
                                    remoteY = curRemote.y
                                    state.setCursor(remoteX, remoteY)
                                    state.updateDrag(remoteX, remoteY)
                                    state.touchPoint = ch.position
                                    val now = System.currentTimeMillis()
                                    if (now - lastSendMs >= cfg.moveThrottleMs) {
                                        lastSendMs = now
                                        latestOnInput(RemotePointerEvent.Move(remoteX, remoteY))
                                    }
                                }
                                else -> {}
                            }
                        } else {
                            if (mode == FullscreenGestureMode.NONE && movedBeyondSlop) {
                                cancelLongPress()
                                state.resetTapHistory()
                                if (pointerDoubleTapDragArmed) {
                                    mode = FullscreenGestureMode.DRAGGING
                                    state.pointerVisual = PointerVisualState.DRAGGING
                                    haptic()
                                    emitDragStart(
                                        downX = state.cursorX,
                                        downY = state.cursorY,
                                        currentX = state.cursorX,
                                        currentY = state.cursorY,
                                    )
                                } else {
                                    mode = FullscreenGestureMode.MOVE_CURSOR
                                }
                            } else if (mode == FullscreenGestureMode.LONG_PRESS_READY &&
                                isBeyondDragSlop(downPos, ch.position, effectiveDragSlopPx)
                            ) {
                                cancelLongPress()
                                state.resetTapHistory()
                                mode = FullscreenGestureMode.DRAGGING
                                state.pointerVisual = PointerVisualState.DRAGGING
                                haptic()
                                emitDragStart(
                                    downX = state.cursorX,
                                    downY = state.cursorY,
                                    currentX = state.cursorX,
                                    currentY = state.cursorY,
                                )
                            }

                            if (mode == FullscreenGestureMode.MOVE_CURSOR ||
                                mode == FullscreenGestureMode.DRAGGING
                            ) {
                                val m = state.metrics()
                                val resolutionScale = (state.screenW / m.drawWidth.coerceAtLeast(1f))
                                    .coerceIn(0.75f, 2.2f)
                                val sens = virtualPointerSensitivity(state.zoom) * resolutionScale
                                val nx = (state.cursorX + delta.x * sens).coerceIn(
                                    0f, (state.screenW - 1).coerceAtLeast(1).toFloat(),
                                )
                                val ny = (state.cursorY + delta.y * sens).coerceIn(
                                    0f, (state.screenH - 1).coerceAtLeast(1).toFloat(),
                                )
                                state.setCursor(nx, ny)
                                if (mode == FullscreenGestureMode.DRAGGING) {
                                    state.updateDrag(nx, ny)
                                }
                                if (state.zoom > 1.01f) {
                                    val (nextPanX, nextPanY) = VirtualScreenCameraMath.followCursorEdgePan(
                                        viewportW = state.viewportW,
                                        viewportH = state.viewportH,
                                        screenW = state.screenW,
                                        screenH = state.screenH,
                                        zoom = state.zoom,
                                        panX = state.panX,
                                        panY = state.panY,
                                        cursorX = nx,
                                        cursorY = ny,
                                    )
                                    state.panX = nextPanX
                                    state.panY = nextPanY
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastSendMs >= cfg.moveThrottleMs) {
                                    lastSendMs = now
                                    latestOnInput(RemotePointerEvent.Move(nx, ny))
                                }
                            }
                        }
                        ch.consume()
                    }
                } finally {
                    cancelLongPress()
                }

                if (!canControl) {
                    val elapsed = System.currentTimeMillis() - downTimeMs
                    if (maxPointers == 1 && !movedBeyondSlop &&
                        elapsed < cfg.tapMaxMs && latestRunning && cfg.readOnlyHint.isNotBlank()
                    ) {
                        latestOnHint(cfg.readOnlyHint)
                    }
                    firstDown.consume()
                    return@awaitEachGesture
                }

                val elapsed = System.currentTimeMillis() - downTimeMs
                // 双指轻点（未触发缩放/滚动）→ 真实触控板右键单击（触控模式与虚拟指针模式均适用）
                if (mode == FullscreenGestureMode.TWO_FINGER_DECIDING &&
                    maxPointers == 2 &&
                    twoFingerStartMs > 0L &&
                    (System.currentTimeMillis() - twoFingerStartMs) < cfg.tapMaxMs &&
                    twoFingerMovedPx < effectiveDragSlopPx * 2.2f
                ) {
                    state.resetTapHistory()
                    haptic(HapticFeedbackConstants.LONG_PRESS)
                    val target = if (touchMode) {
                        val m = state.metrics()
                        if (VirtualScreenCameraMath.isInsideContent(m, initCentroid.x, initCentroid.y)) {
                            remotePointAt(initCentroid)
                        } else {
                            null
                        }
                    } else {
                        Offset(state.cursorX, state.cursorY)
                    }
                    if (target != null) {
                        state.pointerVisual = PointerVisualState.RIGHT_CLICK
                        if (touchMode) {
                            state.touchPoint = initCentroid
                            state.setCursor(target.x, target.y)
                        }
                        emitClick(RemoteMouseButton.RIGHT, target.x, target.y)
                        if (!touchMode) {
                            scope.launch {
                                delay(260)
                                if (state.pointerVisual == PointerVisualState.RIGHT_CLICK) {
                                    state.pointerVisual = PointerVisualState.IDLE
                                }
                            }
                        }
                    }
                } else if (touchMode) {
                    when (mode) {
                        FullscreenGestureMode.TOUCH_DRAGGING -> {
                            val endPos = lastUpPos
                            if (endPos != null) {
                                val curRemote = remotePointAt(endPos)
                                remoteX = curRemote.x
                                remoteY = curRemote.y
                                state.setCursor(remoteX, remoteY)
                            }
                            releaseActiveDrag(flushMove = true, scheduleBackup = true)
                            state.resetTapHistory()
                        }
                        FullscreenGestureMode.NONE -> {
                            if (downInsideContent && maxPointers == 1 && !movedBeyondSlop &&
                                elapsed < cfg.touchLongPressMs
                            ) {
                                val now = System.currentTimeMillis()
                                val prevPos = state.lastTapPos
                                val nearPrevTap = prevPos == null ||
                                    (downPos - prevPos).getDistance() <= effectiveDragSlopPx * cfg.doubleTapDistanceMultiplier
                                val isDouble = nearPrevTap && (now - state.lastTapUpMs < cfg.doubleTapWindowMs)
                                if (isDouble) {
                                    state.resetTapHistory()
                                } else {
                                    state.lastTapUpMs = now
                                    state.lastTapPos = downPos
                                }
                                haptic()
                                state.pointerVisual = PointerVisualState.LEFT_CLICK
                                state.touchPoint = downPos
                                state.setCursor(downRemote.x, downRemote.y)
                                emitClick(RemoteMouseButton.LEFT, downRemote.x, downRemote.y, isDouble)
                            } else if (downInsideContent && maxPointers == 1 && !movedBeyondSlop &&
                                elapsed >= cfg.touchLongPressMs
                            ) {
                                // 长按计时器被主线程繁忙错过时兜底：仍按右键处理。
                                state.resetTapHistory()
                                haptic(HapticFeedbackConstants.LONG_PRESS)
                                state.pointerVisual = PointerVisualState.RIGHT_CLICK
                                state.touchPoint = downPos
                                state.setCursor(downRemote.x, downRemote.y)
                                emitClick(RemoteMouseButton.RIGHT, downRemote.x, downRemote.y)
                            }
                        }
                        else -> {}
                    }
                } else {
                    val cx = state.cursorX
                    val cy = state.cursorY
                    when (mode) {
                        FullscreenGestureMode.DRAGGING -> {
                            releaseActiveDrag(flushMove = true, scheduleBackup = true)
                            state.resetTapHistory()
                        }
                        FullscreenGestureMode.LONG_PRESS_READY -> {
                            state.resetTapHistory()
                            state.pointerVisual = PointerVisualState.RIGHT_CLICK
                            emitClick(RemoteMouseButton.RIGHT, cx, cy)
                            scope.launch {
                                delay(260)
                                if (state.pointerVisual == PointerVisualState.RIGHT_CLICK) {
                                    state.pointerVisual = PointerVisualState.IDLE
                                }
                            }
                        }
                        FullscreenGestureMode.MOVE_CURSOR -> {
                            latestOnInput(RemotePointerEvent.Move(cx, cy))
                        }
                        FullscreenGestureMode.NONE -> {
                            if (maxPointers == 1 && !movedBeyondSlop && elapsed < cfg.pointerLongPressMs) {
                                val now = System.currentTimeMillis()
                                val isDouble = now - state.lastTapUpMs < cfg.doubleTapWindowMs
                                if (isDouble) {
                                    state.resetTapHistory()
                                } else {
                                    state.lastTapUpMs = now
                                    state.lastTapPos = downPos
                                }
                                haptic()
                                state.pointerVisual = PointerVisualState.LEFT_CLICK
                                emitClick(RemoteMouseButton.LEFT, cx, cy, isDouble)
                                scope.launch {
                                    delay(220)
                                    if (state.pointerVisual == PointerVisualState.LEFT_CLICK) {
                                        state.pointerVisual = PointerVisualState.IDLE
                                    }
                                }
                            }
                        }
                        else -> {
                            state.pointerVisual = PointerVisualState.IDLE
                        }
                    }
                }
                firstDown.consume()
            } finally {
                cancelLongPress()
                // 正常松手路径已通过 forceReleaseDrag 清空 activeDragButton；
                // 异常取消（系统返回手势、旋转、切换模式、关闭全屏等）在这里兜底补发唯一一次 Up。
                if (state.activeDragButton != null) {
                    state.forceReleaseDrag(latestOnInput)
                }
                if (touchMode) {
                    // 触控模式松手/取消后不保留任何指针/触点状态，只保留纯手势操作。
                    state.touchPoint = null
                    state.pointerVisual = PointerVisualState.IDLE
                }
            }
        }
    }
}
