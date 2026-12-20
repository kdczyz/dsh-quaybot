package com.dsh.remote.ui.screens.chat

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import com.dsh.remote.R
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.ConnectionKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class LiquidCapsuleMetrics(
    val pillLeft: Float,
    val pillRight: Float,
    val pillTop: Float,
    val pillBottom: Float,
    val pillCorner: Float,
    val leftCircleX: Float,
    val rightCircleX: Float,
    val circleCenterY: Float,
    val circleRadius: Float,
    val bridgeStrength: Float,
    val sideIconAlpha: Float,
    val sideIconScale: Float,
    val panelContentAlpha: Float,
    val borderAlpha: Float,
)

/** 左侧边栏内容页：会话/BOT 列表、内嵌设置、以及 BOT 模式预留的添加连接器页。 */
private enum class SidebarPage { LIST, SETTINGS, ADD_CONNECTOR }

private fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * 计算锚定底部、向上及向两侧水滴融合展开/收起时的几何参数（纯函数，便于单元测试）。
 * - 水平方向在 [0.00, 0.66] 内将中间胶囊向左右扩展并融合两侧圆形按钮
 * - 垂直方向在 [0.08, 1.00] 内紧贴底边向上伸展至目标高度
 */
internal fun computeLiquidCapsuleMetrics(
    width: Float,
    baseHeight: Float,
    expandedHeight: Float,
    gap: Float,
    cornerExpanded: Float,
    progress: Float,
): LiquidCapsuleMetrics {
    val p = progress.coerceIn(0f, 1f)
    val safeW = max(width, baseHeight * 2.2f)
    val r = baseHeight * 0.5f
    val restLeft = (2f * r + gap).coerceAtMost(safeW * 0.42f)
    val restRight = (safeW - restLeft).coerceAtLeast(restLeft + 8f)

    val wProg = smoothstep(0.0f, 0.66f, p)
    val hProg = smoothstep(0.08f, 1.0f, p)

    val pillLeft = lerpF(restLeft, 0f, wProg)
    val pillRight = lerpF(restRight, safeW, wProg)
    val currentH = lerpF(baseHeight, max(baseHeight, expandedHeight), hProg)
    // 融合完成前保持与圆形同半径，完全合并后平滑收紧为卡片圆角 22dp，避免底角外凸
    val pillCorner = lerpF(r, cornerExpanded, smoothstep(0.58f, 1.0f, p))

    val pullT = (wProg / 0.85f).coerceIn(0f, 1f)
    val pullIn = sin(PI * pullT).toFloat() * (gap * 0.45f)
    val leftCircleX = r + pullIn
    val rightCircleX = safeW - leftCircleX
    val circleCenterY = currentH - r

    val bridgeActive = wProg > 0.015f && pillLeft > leftCircleX - r * 0.35f
    val bridgeStrength = if (!bridgeActive) 0f else {
        val bt = ((wProg - 0.015f) / 0.52f).coerceIn(0f, 1f)
        1f - (1f - bt) * (1f - bt)
    }

    val iconFade = smoothstep(0.0f, 0.32f, p)
    val panelAlpha = smoothstep(0.26f, 0.88f, p)
    val borderAlpha = smoothstep(0.42f, 0.95f, p) * 0.85f

    return LiquidCapsuleMetrics(
        pillLeft = pillLeft,
        pillRight = pillRight,
        pillTop = 0f,
        pillBottom = currentH,
        pillCorner = pillCorner,
        leftCircleX = leftCircleX,
        rightCircleX = rightCircleX,
        circleCenterY = circleCenterY,
        circleRadius = r,
        bridgeStrength = bridgeStrength,
        sideIconAlpha = 1f - iconFade,
        sideIconScale = lerpF(1f, 0.45f, iconFade),
        panelContentAlpha = panelAlpha,
        borderAlpha = borderAlpha,
    )
}

/** 构造包含中间胶囊、两侧圆形按钮以及水滴融合凹腰桥接的单一闭合矢量轮廓。 */
private fun buildLiquidDockPath(m: LiquidCapsuleMetrics, width: Float): Path {
    val result = Path()
    val r = m.circleRadius
    val capsulePath = Path().apply {
        addRoundRect(
            RoundRect(
                left = m.pillLeft,
                top = m.pillTop,
                right = m.pillRight,
                bottom = m.pillBottom,
                cornerRadius = CornerRadius(m.pillCorner, m.pillCorner),
            )
        )
    }
    result.op(result, capsulePath, PathOperation.Union)

    // 左侧与右侧圆形按钮（尚未完全被吞并前加入并集）
    if (m.pillLeft > 1.5f || m.pillCorner > r) {
        val leftCircle = Path().apply {
            addOval(Rect(Offset(m.leftCircleX - r, m.circleCenterY - r), Size(2f * r, 2f * r)))
        }
        val rightCircle = Path().apply {
            addOval(Rect(Offset(m.rightCircleX - r, m.circleCenterY - r), Size(2f * r, 2f * r)))
        }
        result.op(result, leftCircle, PathOperation.Union)
        result.op(result, rightCircle, PathOperation.Union)
    }

    // 两侧水滴融合凹腰桥接（Metaball concave meniscus）
    if (m.bridgeStrength > 0.005f) {
        val leftBridge = buildSideBridgePath(
            isLeft = true,
            circleX = m.leftCircleX,
            circleY = m.circleCenterY,
            r = r,
            pillLeft = m.pillLeft,
            pillRight = m.pillRight,
            pillTop = m.pillTop,
            pillBottom = m.pillBottom,
            pillCorner = m.pillCorner,
            strength = m.bridgeStrength,
            totalWidth = width,
        )
        val rightBridge = buildSideBridgePath(
            isLeft = false,
            circleX = m.rightCircleX,
            circleY = m.circleCenterY,
            r = r,
            pillLeft = m.pillLeft,
            pillRight = m.pillRight,
            pillTop = m.pillTop,
            pillBottom = m.pillBottom,
            pillCorner = m.pillCorner,
            strength = m.bridgeStrength,
            totalWidth = width,
        )
        result.op(result, leftBridge, PathOperation.Union)
        result.op(result, rightBridge, PathOperation.Union)
    }
    return result
}

private fun buildSideBridgePath(
    isLeft: Boolean,
    circleX: Float,
    circleY: Float,
    r: Float,
    pillLeft: Float,
    pillRight: Float,
    pillTop: Float,
    pillBottom: Float,
    pillCorner: Float,
    strength: Float,
    totalWidth: Float,
): Path {
    val cy = circleY
    val theta = lerpF(0.32f, 1.30f, smoothstep(0.0f, 0.35f, strength))
    val dxCircle = r * cos(theta)
    val dyCircle = r * sin(theta)

    // 先按左侧坐标计算，再镜像到右侧，确保绝对对称
    val cX = if (isLeft) circleX else totalWidth - circleX
    val pEdge = if (isLeft) pillLeft else totalWidth - pillRight
    val pFar = if (isLeft) pillRight else totalWidth - pillLeft

    val aX = cX + dxCircle
    val aTopY = cy - dyCircle
    val aBotY = cy + dyCircle

    val bX = max(aX + 2f, min(pEdge + min(pillCorner * 0.72f, (pFar - pEdge) * 0.25f), pFar - 2f))
    val bTopTarget = max(pillTop + pillCorner * 0.45f, cy - r * 1.25f)
    val bTopY = lerpF(cy - dyCircle, min(cy - r * 0.96f, bTopTarget), strength)
    val bBotY = pillBottom - min(r * 0.04f, (pillBottom - pillTop) * 0.025f)

    val midX = (aX + bX) * 0.5f
    val waistHalf = r * lerpF(0.14f, 0.98f, strength)
    val waistTopY = cy - waistHalf
    val waistBotY = cy + waistHalf

    fun mx(x: Float) = if (isLeft) x else totalWidth - x

    return Path().apply {
        moveTo(mx(aX), aTopY)
        cubicTo(
            mx(lerpF(aX, midX, 0.55f)), lerpF(aTopY, waistTopY, 0.85f),
            mx(lerpF(midX, bX, 0.45f)), lerpF(waistTopY, bTopY, 0.35f),
            mx(bX), bTopY,
        )
        lineTo(mx(bX), bBotY)
        cubicTo(
            mx(lerpF(midX, bX, 0.45f)), lerpF(waistBotY, bBotY, 0.35f),
            mx(lerpF(aX, midX, 0.55f)), lerpF(aBotY, waistBotY, 0.85f),
            mx(aX), aBotY,
        )
        close()
    }
}

/** 过滤侧边栏可见文件夹下的匹配会话（按标题或工作目录模糊匹配）。 */
internal fun filterSidebarFolders(
    folders: List<ReplicaFolder>,
    rawQuery: String,
): List<ReplicaFolder> {
    val q = rawQuery.trim().lowercase()
    if (q.isEmpty()) return folders
    return folders.mapNotNull { folder ->
        val pool = if (folder.id == "archived") folder.sessions
        else folder.sessions.filter { !it.archived }
        val matched = pool.filter { s ->
            s.title.lowercase().contains(q) || s.cwd.lowercase().contains(q)
        }
        if (matched.isEmpty()) null else folder.copy(sessions = matched, expanded = true)
    }
}

// ---- BOT 列表下拉刷新 ----
/** BOT 列表下拉刷新手势状态：offsetPx 为当前下拉位移，thresholdPx 为触发刷新的阈值。 */
internal class BotPullRefreshState(
    val thresholdPx: Float,
) {
    var offsetPx by mutableFloatStateOf(0f)
    var refreshingByGesture by mutableStateOf(false)
}

/** 记住一个下拉刷新状态（threshold 固定 72dp，随密度换算）。 */
@Composable
internal fun rememberBotPullRefresh(
    enabled: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
): BotPullRefreshState {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    val state = remember { BotPullRefreshState(thresholdPx) }
    state.refreshingByGesture = refreshing
    return state
}

/**
 * 把下拉刷新手势挂到 BOT 列表容器：仅在列表已滚动到顶时才拦截下拉，
 * 下拉距离阻尼递减，松手越过阈值触发 [onRefresh] 并回弹。
 */
internal fun Modifier.botPullRefresh(
    state: BotPullRefreshState,
    listState: LazyListState,
    onRefresh: () -> Unit,
): Modifier = this.pointerInput(state, listState, onRefresh) {
    detectVerticalDragGestures(
        onDragStart = {},
        onVerticalDrag = { change, dragAmount ->
            val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 0
            if (atTop && dragAmount > 0f && !state.refreshingByGesture) {
                change.consume()
                // 阻尼：越往下拉增量越小，上限约 1.6 倍阈值
                val headroom = (state.thresholdPx * 1.6f - state.offsetPx).coerceAtLeast(0f)
                state.offsetPx += (dragAmount * 0.5f).coerceAtMost(headroom)
            }
        },
        onDragEnd = {
            val triggered = state.offsetPx >= state.thresholdPx
            state.offsetPx = 0f
            if (triggered) onRefresh()
        },
        onDragCancel = { state.offsetPx = 0f },
    )
}

/** BOT 列表顶部下拉刷新进度指示：随下拉距离显现，越过阈值后转为旋转进度。 */
@Composable
internal fun BotPullRefreshIndicator(
    offsetPx: Float,
    thresholdPx: Float,
    refreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    val progress = (offsetPx / thresholdPx).coerceIn(0f, 1f)
    val visible = refreshing || offsetPx > 0.5f
    val alpha = if (visible) 1f else 0f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(40.dp)
            .graphicsLayer { this.alpha = alpha },
    ) {
        if (refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = LinkBlue)
        } else if (visible) {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = LinkBlue,
                trackColor = BorderLight.copy(alpha = 0.5f),
            )
        }
    }
}

/** 普通模式下每个工作区文件夹默认最多显示的会话数，其余较旧会话折叠。 */
internal const val SIDEBAR_MAX_VISIBLE_SESSIONS = 5

/** 一个文件夹最终展示的会话与折叠数量。 */
internal data class FolderSessionsView(
    val visible: List<ReplicaSession>,
    val foldedCount: Int,
)

/**
 * 计算文件夹会话展示：
 * - limitEnabled=false（bot 模式 / 搜索中 / 特殊组）或 showAll=true：全部展示；
 * - 否则只展示前 [SIDEBAR_MAX_VISIBLE_SESSIONS] 条（调用方已按最新活动排序），
 *   foldedCount 为剩余较旧会话数。
 */
internal fun folderSessionsView(
    ordered: List<ReplicaSession>,
    limitEnabled: Boolean,
    showAll: Boolean,
): FolderSessionsView {
    if (!limitEnabled || showAll || ordered.size <= SIDEBAR_MAX_VISIBLE_SESSIONS) {
        return FolderSessionsView(ordered, 0)
    }
    return FolderSessionsView(
        ordered.take(SIDEBAR_MAX_VISIBLE_SESSIONS),
        ordered.size - SIDEBAR_MAX_VISIBLE_SESSIONS,
    )
}

/**
 * 左侧边栏：
 * - 顶部：左侧搜索圆按钮 + 右侧新建圆按钮
 * - 中部：会话分组列表（点击左上角搜索按钮才调出搜索框）
 * - 底部：`[ ⚙ 设置 ]  [ 锚定底部、水滴融合向上及两侧展开的主机胶囊 ]  [ 新建 ]`
 *   展开后的设备面板底行：左侧标准/BOT 模式切换，右侧无文字圆形添加设备按钮
 */
internal fun formatRelativeTimeZh(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "刚刚"
        diffSec < 3600L -> "${diffSec / 60L}分钟前"
        diffSec < 86400L -> "${diffSec / 3600L}小时前"
        diffSec < 86400L * 30L -> "${diffSec / 86400L}天前"
        else -> {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = timestampMs }
            val m = cal.get(java.util.Calendar.MONTH) + 1
            val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
            "${m}月${d}日"
        }
    }
}

/**
 * 左侧边栏：顶栏（搜索圆钮 + 新建圆钮）→ 会话/BOT 列表 → 底部液态融合胶囊 Dock
 * （展开后的设备面板底行：左侧标准/BOT 模式切换，右侧无文字圆形添加设备按钮）。
 * 搜索框不再常驻：点击左上角搜索按钮才展开，收起时清空查询。
 */
@Composable
internal fun ReplicaLeftSidebar(
    modifier: Modifier = Modifier,
    selectedMode: ChatMode,
    onModeToggle: () -> Unit,
    onSelectMode: (ChatMode) -> Unit = { _ -> onModeToggle() },
    botModeState: com.dsh.remote.gateway.BotModeModels.BotModeSnapshot? = null,
    botModeLoading: Boolean = false,
    botModeError: String? = null,
    botPluginInstall: com.dsh.remote.gateway.BotModeModels.BotPluginInstall =
        com.dsh.remote.gateway.BotModeModels.BotPluginInstall(),
    activeBotId: String? = null,
    activeRoomId: String? = null,
    botModelCatalog: com.dsh.remote.gateway.BotModeModels.BotModelCatalog? = null,
    botAvatarCatalog: com.dsh.remote.gateway.BotModeModels.BotAvatarCatalogInfo? = null,
    botAvatarSyncing: Boolean = false,
    onSelectBot: (String) -> Unit = {},
    onSaveBot: (String?, com.dsh.remote.gateway.BotModeModels.BotDraft) -> Unit = { _, _ -> },
    onSaveBotAvatar: (String, com.dsh.remote.gateway.BotModeModels.BotAvatarConfig) -> Unit = { _, _ -> },
    onRandomizeBotAvatar: (String) -> Unit = {},
    onDeleteBot: (String) -> Unit = {},
    onStopBot: (String) -> Unit = {},
    onArchiveBotChat: (String) -> Unit = {},
    onDeleteBotChat: (String) -> Unit = {},
    onRefreshBotMode: () -> Unit = {},
    onInstallBotPlugin: () -> Unit = {},
    onUpdateBotPlugin: () -> Unit = {},
    onSelectRoom: (String) -> Unit = {},
    onSaveRoom: (String?, com.dsh.remote.gateway.BotModeModels.BotRoomDraft) -> Unit = { _, _ -> },
    onDeleteRoom: (String) -> Unit = {},
    onNewSession: () -> Unit,
    onCloseSidebar: () -> Unit,
    folders: List<ReplicaFolder>,
    currentSessionId: String,
    switchingSessionId: String? = null,
    /** 会话列表正在加载（刚连上主机 / BOT 切回标准重拉）：此时铺扫光骨架行，而不是空白列表。 */
    sessionListLoading: Boolean = false,
    onFolderToggle: (String) -> Unit,
    accountPanelExpanded: Boolean,
    onAccountToggle: () -> Unit,
    onAccountCollapse: () -> Unit = { if (accountPanelExpanded) onAccountToggle() },
    accounts: List<ReplicaAccount>,
    selectedAccount: Int,
    /** 已登录的 QuayRemote 账号头像/名称/状态（显示在最下方展开按钮上）。 */
    accountAvatarUrl: String? = null,
    accountDisplayName: String = "",
    accountSignedIn: Boolean = false,
    onAccountSelect: (Int) -> Unit,
    onAccountEdit: (Int) -> Unit = {},
    onAccountShowQr: (Int) -> Unit = {},
    /** 展开面板顶栏：打开 QuayRemote 中转账号登录 / 云端设备弹窗。 */
    onAccountLogin: () -> Unit = {},
    /** 展开面板顶栏：退出 QuayRemote 中转账号。 */
    onAccountSignOut: () -> Unit = {},
    onAddConnection: () -> Unit,
    onSettingsClick: () -> Unit,
    settingsOpen: Boolean = false,
    onCloseSettings: () -> Unit = {},
    settingsContent: (@Composable (onClose: () -> Unit) -> Unit)? = null,
    onSessionClick: (String) -> Unit,
    onSessionPinToggle: (String) -> Unit,
    onSessionRename: (String, String) -> Unit,
    onSessionFork: (String) -> Unit,
    onSessionArchive: (String) -> Unit,
    agentPresets: List<com.dsh.remote.gateway.LiveSession.AgentPresetItem> = emptyList(),
    activePresetId: String = "standard",
    onSelectAgentPreset: (String) -> Unit = {},
    onNewSessionInWorkspace: (cwd: String, workspaceId: String) -> Unit = { _, _ -> },
    hostDirectoryListing: com.dsh.remote.gateway.LiveSession.HostDirectoryListing? = null,
    hostDirectoryLoading: Boolean = false,
    hostDirectoryError: String? = null,
    onBrowseHostDirectory: (String?) -> Unit = {},
    onCreateHostDirectory: (parentPath: String, name: String) -> Unit = { _, _ -> },
    onCreateWorkspace: (String) -> Unit = {},
    onRenameWorkspace: (workspaceId: String, title: String) -> Unit = { _, _ -> },
    onDeleteWorkspace: (workspaceId: String) -> Unit = {},
    onArchiveWorkspace: (workspaceId: String, workspaceTitle: String, sessionIds: List<String>) -> Unit = { _, _, _ -> },
    /** 预设目录同步状态（来自网关 `agentPresets/list` 的常驻同步）。 */
    presetSyncing: Boolean = false,
    presetSyncedAtMillis: Long? = null,
    presetSyncError: String? = null,
    presetSwitchingId: String? = null,
    onRefreshAgentPresets: () -> Unit = {},
) {
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    // 普通模式下每个工作区已点「展开全部会话」的文件夹 id 集合；切文件夹/搜索不影响。
    var foldersShowAll by remember { mutableStateOf<Set<String>>(emptySet()) }
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchOpen) {
        if (searchOpen) runCatching { searchFocusRequester.requestFocus() }
        else searchQuery = ""
    }

    var actionCardSession by remember { mutableStateOf<ReplicaSession?>(null) }
    var renameSession by remember { mutableStateOf<ReplicaSession?>(null) }
    var renameText by remember { mutableStateOf("") }

    var actionCardFolder by remember { mutableStateOf<ReplicaFolder?>(null) }
    var renameFolderTarget by remember { mutableStateOf<ReplicaFolder?>(null) }
    var renameFolderText by remember { mutableStateOf("") }
    var deleteFolderTarget by remember { mutableStateOf<ReplicaFolder?>(null) }

    var showCreateWorkspaceDialog by remember { mutableStateOf(false) }
    var showCreatePicker by remember { mutableStateOf(false) }
    var showBotEditor by remember { mutableStateOf(false) }
    var editingBot by remember { mutableStateOf<com.dsh.remote.gateway.BotModeModels.BotInfo?>(null) }
    var actionCardBot by remember { mutableStateOf<com.dsh.remote.gateway.BotModeModels.BotInfo?>(null) }
    var customizingAvatarBotId by remember { mutableStateOf<String?>(null) }
    var showRoomEditor by remember { mutableStateOf(false) }
    var editingRoom by remember { mutableStateOf<com.dsh.remote.gateway.BotModeModels.BotRoomInfo?>(null) }
    var actionCardRoom by remember { mutableStateOf<com.dsh.remote.gateway.BotModeModels.BotRoomInfo?>(null) }
    var addConnectorOpen by remember { mutableStateOf(false) }

    val clipboard = LocalClipboardManager.current

    // 相对时间每 30 秒轻微滴答一次，确保“刚刚 -> 1分钟前”自然更新。
    // 用 State 对象而非直接读取：ReplicaLeftSidebar 本体不读 .value，tick 时不会重组整个侧栏，
    // 只有 SessionRow 里那个极小的 RelativeTimeText 叶子节点会更新（会话多时避免整列表重排）。
    val timeTickState = remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            timeTickState.value = System.currentTimeMillis()
        }
    }

    val isBotMode = selectedMode == ChatMode.BOT
    val haptic = LocalHapticFeedback.current

    // 顶部 BOT 段用内置 bot 形象替代 SVG 机器人图标：优先当前 BOT / 群聊当前发言者的形象，
    // 否则给一个确定性的内置形象。remember 只在身份变化时重算，不随流式刷新抖动。
    val headerBotAvatarPrefs = remember(botModeState, activeBotId, activeRoomId) {
        val bots = botModeState?.bots.orEmpty()
        val room = botModeState?.rooms?.firstOrNull { it.id == activeRoomId }
        val speakerId = room?.currentSpeakerId
        val chosen = when {
            activeBotId != null -> bots.firstOrNull { it.id == activeBotId }
            speakerId != null -> bots.firstOrNull { it.id == speakerId }
            else -> bots.firstOrNull()
        }
        chosen?.effectiveAvatarPrefs() ?: BotAvatarPrefs()
    }

    val displayedFolders = remember(folders, searchQuery) {
        if (searchQuery.isNotBlank()) filterSidebarFolders(folders, searchQuery)
        else folders
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (accountPanelExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "capsuleChevron",
    )
    val expandProgress by animateFloatAsState(
        targetValue = if (accountPanelExpanded) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = CubicBezierEasing(0.28f, 0.0f, 0.16f, 1.0f)),
        label = "liquidCapsuleProgress",
    )

    val showingSettings = settingsOpen && settingsContent != null
    LaunchedEffect(isBotMode, showingSettings) {
        if (!isBotMode || showingSettings) addConnectorOpen = false
    }
    if (showingSettings && !accountPanelExpanded && LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler { onCloseSettings() }
    }
    if (addConnectorOpen && !showingSettings && !accountPanelExpanded && LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler { addConnectorOpen = false }
    }

    val sidebarPage = when {
        showingSettings -> SidebarPage.SETTINGS
        addConnectorOpen && isBotMode -> SidebarPage.ADD_CONNECTOR
        else -> SidebarPage.LIST
    }

    Box(
        modifier = modifier
            .fillMaxWidth(0.82f)
            .fillMaxHeight(),
    ) {
        // 主内容区：在“会话选择列表”与“内嵌设置界面”之间做平滑滑动+淡入淡出过渡动画
        AnimatedContent(
            targetState = sidebarPage,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { sidebarOverlayContentTransform(targetState != SidebarPage.LIST) },
            label = "leftSidebarSettingsSwitch",
        ) { page ->
            when {
                page == SidebarPage.SETTINGS && settingsContent != null -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        settingsContent(onCloseSettings)
                    }
                }
                page == SidebarPage.ADD_CONNECTOR -> {
                    AddConnectorPage(onBack = { addConnectorOpen = false })
                }
                else -> {
                // 会话列表区（底部预留 62dp 给底部悬浮胶囊行）
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 22.dp),
                ) {
                    // 顶部一行：左侧搜索圆钮 + 右侧新建圆钮；模式切换已移至底部设备面板
                    SidebarTopHeaderBar(
                        isBotMode = isBotMode,
                        searchOpen = searchOpen,
                        onToggleSearch = { searchOpen = !searchOpen },
                        onCreateBot = { showCreatePicker = true },
                        onCreateWorkspace = { showCreateWorkspaceDialog = true },
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // 搜索框不再常驻：点击顶栏搜索按钮才从上方推入，收起时清空查询
                    AnimatedVisibility(
                        visible = searchOpen,
                        enter = expandVertically(
                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                            expandFrom = Alignment.Top,
                        ) + fadeIn(tween(180)),
                        exit = shrinkVertically(
                            animationSpec = tween(180, easing = FastOutSlowInEasing),
                            shrinkTowards = Alignment.Top,
                        ) + fadeOut(tween(140)),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = SurfaceWhite,
                            border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.42f)),
                            shadowElevation = if (DshTheme.isLight) 1.dp else 0.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            ) {
                                SidebarSvgIcon(
                                    resId = R.drawable.ic_sb_search,
                                    contentDescription = null,
                                    tint = LinkBlue,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    cursorBrush = SolidColor(LinkBlue),
                                    textStyle = TextStyle(color = TextWhite, fontSize = 13.sp),
                                    decorationBox = { inner ->
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                text = if (selectedMode == ChatMode.BOT) "搜索 BOT 名称或角色…" else "搜索会话标题或工作目录…",
                                                color = TextGray,
                                                fontSize = 12.5.sp,
                                                maxLines = 1,
                                            )
                                        }
                                        inner()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(searchFocusRequester),
                                )
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(BubbleGray.copy(alpha = 0.75f))
                                        .clickable { searchOpen = false },
                                ) {
                                    SidebarSvgIcon(
                                        resId = R.drawable.ic_sb_close,
                                        contentDescription = "关闭搜索",
                                        tint = TextGray,
                                        modifier = Modifier.size(12.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (isBotMode) {
                        // BOT 模式列表区：左侧会话列表切换为不同的 BOT（按 Section 分组）以及群聊
                        val allBots = botModeState?.visibleBots.orEmpty()
                        val filteredBots = remember(allBots, searchQuery) {
                            val q = searchQuery.trim().lowercase()
                            if (q.isBlank()) allBots
                            else allBots.filter {
                                it.name.lowercase().contains(q) ||
                                    it.role.lowercase().contains(q) ||
                                    it.lastReply.lowercase().contains(q)
                            }
                        }
                        val allRooms = botModeState?.rooms.orEmpty()
                        val filteredRooms = remember(allRooms, searchQuery) {
                            val q = searchQuery.trim().lowercase()
                            if (q.isBlank()) allRooms
                            else allRooms.filter { room ->
                                room.name.lowercase().contains(q) ||
                                    room.purpose.lowercase().contains(q) ||
                                    room.members.any { it.name.lowercase().contains(q) }
                            }
                        }
                        val sections = botModeState?.sections.orEmpty()

                        // BOT 列表：无分组标题、无「BOT 团队 / 群聊 / 新建群 / 暂无群聊」标签、无刷新按钮。
                        // 刷新改为在顶部下拉触发，覆盖加载/错误/空态/列表所有状态。
                        val botListState = rememberLazyListState()
                        BotPullRefreshBox(
                            refreshing = botModeLoading,
                            onRefresh = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onRefreshBotMode()
                            },
                            modifier = Modifier.weight(1f),
                        ) { pullProgress ->
                            when {
                                botModeLoading && botModeState == null -> {
                                    // 进入 BOT 模式拉列表：形状照抄 BOT 列表（头像方块 + 名字条 + 右端状态条），
                                    // 每个占位块各自扫一条光，比一个转圈更能说明「正在长出列表」。
                                    SidebarSkeletonRows(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                        rowCount = 8,
                                    )
                                }
                                botModeState?.supported == false || !botModeError.isNullOrBlank() -> {
                                    val pluginMissing = botModeState?.supported == false
                                    val botPluginPackage = com.dsh.remote.gateway.BotModeModels.PLUGIN_PACKAGE
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = SurfaceWhite.copy(alpha = 0.7f),
                                        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.6f)),
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp)) {
                                            Text(
                                                text = when {
                                                    botPluginInstall.done -> "BOT 插件已安装"
                                                    pluginMissing -> "网关未启用 BOT 模式"
                                                    else -> "加载 BOT 失败"
                                                },
                                                color = TextWhite,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = when {
                                                    botPluginInstall.done ->
                                                        "插件已装到网关宿主机，正在重新连接 BOT 服务。"
                                                    pluginMissing -> botModeError ?: botModeState?.error ?: "当前 DSH 网关未安装或未启用 $botPluginPackage 插件"
                                                    else -> botModeError ?: botModeState?.error ?: "请检查网关 $botPluginPackage 插件状态"
                                                },
                                                color = TextGray,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                            )
                                            if (pluginMissing) {
                                                Spacer(Modifier.height(10.dp))
                                                Text(
                                                    text = "一键安装会通过 npm（pnpm）在网关宿主机下载并启用最新版插件，无需登录服务器或开放新端口。",
                                                    color = TextGray,
                                                    fontSize = 11.5.sp,
                                                    lineHeight = 16.sp,
                                                )
                                                Spacer(Modifier.height(8.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = if (botPluginInstall.busy) {
                                                        LinkBlue.copy(alpha = 0.55f)
                                                    } else {
                                                        LinkBlue
                                                    },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .clickable(enabled = !botPluginInstall.busy) {
                                                            if (botPluginInstall.done) onRefreshBotMode() else onInstallBotPlugin()
                                                        },
                                                ) {
                                                    Row(
                                                        horizontalArrangement = Arrangement.Center,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                                    ) {
                                                        if (botPluginInstall.busy) {
                                                            CircularProgressIndicator(
                                                                modifier = Modifier.size(13.dp),
                                                                strokeWidth = 1.8.dp,
                                                                color = Color.White,
                                                            )
                                                            Spacer(Modifier.width(7.dp))
                                                        } else {
                                                            SidebarSvgIcon(
                                                                resId = if (botPluginInstall.done) R.drawable.ic_sb_check else R.drawable.ic_sb_plus,
                                                                contentDescription = null,
                                                                tint = Color.White,
                                                                modifier = Modifier.size(14.dp),
                                                            )
                                                            Spacer(Modifier.width(5.dp))
                                                        }
                                                        Text(
                                                            text = botPluginInstall.buttonLabel,
                                                            color = Color.White,
                                                            fontSize = 12.5.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                                val progress = botPluginInstall.message
                                                if (botPluginInstall.busy && !progress.isNullOrBlank()) {
                                                    Spacer(Modifier.height(7.dp))
                                                    Text(progress, color = LinkBlue, fontSize = 11.5.sp, lineHeight = 16.sp)
                                                }
                                                val installError = botPluginInstall.error
                                                if (!botPluginInstall.busy && !installError.isNullOrBlank()) {
                                                    Spacer(Modifier.height(7.dp))
                                                    Text(
                                                        text = installError,
                                                        color = Color(0xFFEF4444),
                                                        fontSize = 11.5.sp,
                                                        lineHeight = 16.sp,
                                                    )
                                                }
                                                if (botPluginInstall.done) {
                                                    val okText = botPluginInstall.message
                                                    if (!okText.isNullOrBlank()) {
                                                        Spacer(Modifier.height(7.dp))
                                                        Text(
                                                            text = okText,
                                                            color = Color(0xFF22C55E),
                                                            fontSize = 11.5.sp,
                                                            lineHeight = 16.sp,
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.height(8.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                TextButton(onClick = onRefreshBotMode) {
                                                    Text("重试连接", color = LinkBlue)
                                                }
                                                if (!pluginMissing && !botPluginInstall.done) {
                                                    TextButton(
                                                        onClick = onUpdateBotPlugin,
                                                        enabled = !botPluginInstall.busy,
                                                    ) {
                                                        Text(
                                                            if (botPluginInstall.busy) "更新中…" else "更新插件到最新版",
                                                            color = if (botPluginInstall.busy) TextGray else LinkBlue,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                filteredBots.isEmpty() && filteredRooms.isEmpty() -> {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = SurfaceWhite.copy(alpha = 0.7f),
                                        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.6f)),
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier.padding(16.dp),
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .size(46.dp)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(LinkBlue.copy(alpha = 0.12f)),
                                            ) {
                                                SidebarSvgIcon(
                                                    resId = R.drawable.ic_sb_bot,
                                                    contentDescription = null,
                                                    tint = LinkBlue,
                                                    modifier = Modifier.size(24.dp),
                                                )
                                            }
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                text = if (searchQuery.isNotBlank()) "未找到匹配的 BOT" else "还没有 BOT",
                                                color = TextWhite,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = "点击右上角「+」新建 BOT 或创建 BOT 团队。",
                                                color = TextGray,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp,
                                            )
                                            if (!searchOpen) {
                                                Spacer(Modifier.height(8.dp))
                                                TextButton(onClick = { showCreatePicker = true }) {
                                                    Text("新建", color = LinkBlue, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    // BOT 列表扁平展示：所有分组标题（常规/群聊等）与区块标签均已移除，
                                    // BOT 与群聊条目直接平铺，仅靠图标与名称区分。
                                    val displayBots = remember(sections, filteredBots) {
                                        val uniqueBots = filteredBots.distinctBy { it.id }
                                        val uniqueSections = sections.distinctBy { it.id }
                                        val ordered = uniqueSections.flatMap { sec ->
                                            uniqueBots.filter { it.sectionId == sec.id }
                                        }
                                        val known = uniqueSections.map { it.id }.toSet()
                                        ordered + uniqueBots.filter { it.sectionId !in known }
                                    }
                                    LazyColumn(
                                        state = botListState,
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        contentPadding = PaddingValues(top = 6.dp, bottom = 92.dp),
                                    ) {
                                        items(displayBots, key = { it.id }) { bot ->
                                            BotSidebarRow(
                                                bot = bot,
                                                isActive = activeRoomId == null && bot.id == activeBotId,
                                                onClick = {
                                                    searchOpen = false
                                                    onSelectBot(bot.id)
                                                },
                                                onLongClick = { actionCardBot = bot },
                                            )
                                        }
                                        // 群聊、BOT 均无分组标题/新建入口/空态标签：条目直接平铺，靠图标与名称区分
                                        val registryBots = botModeState?.bots.orEmpty()
                                        items(filteredRooms, key = { "room-${it.id}" }) { room ->
                                            RoomSidebarRow(
                                                room = room,
                                                allBots = registryBots,
                                                isActive = room.id == activeRoomId,
                                                onClick = {
                                                    searchOpen = false
                                                    onSelectRoom(room.id)
                                                },
                                                onLongClick = { actionCardRoom = room },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (sessionListLoading) {
                        // 会话列表还在路上（刚连上主机 / 从 BOT 切回标准正在重拉）：
                        // 先铺扫光骨架行，形状照抄真实列表（文件夹头 + 会话标题条 + 右端时间条）。
                        SidebarSkeletonRows(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                            rowCount = 8,
                        )
                    } else {
                        // 会话分组列表：按工作区/置顶/归档分组成圆角卡片，底部预留足够净空避免遮挡
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(top = 2.dp, bottom = 92.dp),
                        ) {
                            if (displayedFolders.isEmpty() && searchQuery.isNotBlank()) {
                                item(key = "search-empty") {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = SurfaceWhite,
                                        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.65f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
                                        ) {
                                            SidebarSvgIcon(
                                                resId = R.drawable.ic_sb_search,
                                                contentDescription = null,
                                                tint = TextGray.copy(alpha = 0.7f),
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "未找到包含“${searchQuery.trim()}”的会话",
                                                color = TextGray,
                                                fontSize = 12.5.sp,
                                            )
                                        }
                                    }
                                }
                            }
                            displayedFolders.forEachIndexed { folderIndex, folder ->
                                val visibleSessions = if (folder.id == "archived") folder.sessions
                                else folder.sessions.filter { !it.archived }
                                val orderedSessions = visibleSessions.sortedByDescending { it.pinned }
                                // 普通模式下，仅工作区文件夹（非置顶/归档/未分组等特殊组）限制默认可见会话数。
                                // bot 模式与搜索结果不折叠；入口已按最近活动排序，这里取前 5 条即最新 5 个。
                                val searching = searchQuery.isNotBlank()
                                val limitSessions = selectedMode == ChatMode.HARNESS &&
                                    !folder.isSpecialGroup && !searching
                                val sessionsView = folderSessionsView(
                                    ordered = orderedSessions,
                                    limitEnabled = limitSessions,
                                    showAll = folder.id in foldersShowAll,
                                )
                                item(key = "header-${folder.id}") {
                                    FolderHeader(
                                        folderId = folder.id,
                                        name = folder.name,
                                        count = orderedSessions.size,
                                        expanded = folder.expanded,
                                        isSpecialGroup = folder.isSpecialGroup,
                                        onClick = { onFolderToggle(folder.id) },
                                        onLongClick = { actionCardFolder = folder },
                                        onQuickNewSession = if (!folder.isSpecialGroup && folder.cwd.isNotBlank()) {
                                            { onNewSessionInWorkspace(folder.cwd, folder.id) }
                                        } else null,
                                    )
                                }
                                if (folder.expanded && sessionsView.visible.isNotEmpty()) {
                                    val visibleCount = sessionsView.visible.size
                                    val hasFooter = sessionsView.foldedCount > 0 || (limitSessions && folder.id in foldersShowAll && orderedSessions.size > 5)
                                    items(visibleCount, key = { idx -> sessionsView.visible[idx].id }) { idx ->
                                        val item = sessionsView.visible[idx]
                                        val isFirst = idx == 0
                                        val isLast = idx == visibleCount - 1 && !hasFooter
                                        SessionRow(
                                            item = item,
                                            isActive = item.id == currentSessionId,
                                            isSwitching = item.id == switchingSessionId,
                                            isFirstInGroup = isFirst,
                                            isLastInGroup = isLast,
                                            showTopDivider = idx > 0,
                                            nowMsState = timeTickState,
                                            onClick = {
                                                searchOpen = false
                                                onSessionClick(item.id)
                                            },
                                            onLongClick = { actionCardSession = item },
                                        )
                                    }
                                    if (hasFooter) {
                                        item(key = "more-${folder.id}") {
                                            MoreSessionsRow(
                                                expanded = folder.id in foldersShowAll,
                                                foldedCount = sessionsView.foldedCount,
                                                onClick = {
                                                    foldersShowAll = if (folder.id in foldersShowAll) {
                                                        foldersShowAll - folder.id
                                                    } else foldersShowAll + folder.id
                                                },
                                            )
                                        }
                                    }
                                }
                                if (folderIndex < displayedFolders.size - 1) {
                                    item(key = "gap-$folderIndex") {
                                        Spacer(modifier = Modifier.height(10.dp))
                                    }
                                }
                            }
                        }
                    }

                    // 底部胶囊以悬浮层叠在列表之上，安全区由各列表 contentPadding 保证
                }
                }
            }
        }

        if (accountPanelExpanded && LocalOnBackPressedDispatcherOwner.current != null) {
            BackHandler { onAccountCollapse() }
        }

        // 展开时点侧边栏任意空白/列表区域立即收起主机胶囊
        if (accountPanelExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onAccountCollapse() },
            )
        }

        // 底部平滑渐变遮罩：消除列表滚动文字与底部悬浮 Dock 之间的视觉穿透重叠
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(104.dp)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.32f to BgBlack.copy(alpha = 0.82f),
                        0.60f to BgBlack,
                        1.0f to BgBlack,
                    ),
                ),
        )

        // 锚定底部的液态水滴融合 Dock
        LiquidAccountDock(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 18.dp, end = 14.dp, bottom = 22.dp),
            progressProvider = { expandProgress },
            accountPanelExpanded = accountPanelExpanded,
            settingsOpen = showingSettings,
            chevronRotationProvider = { chevronRotation },
            accounts = accounts,
            selectedAccount = selectedAccount,
            accountAvatarUrl = accountAvatarUrl,
            accountDisplayName = accountDisplayName,
            accountSignedIn = accountSignedIn,
            isBotMode = isBotMode,
            modeSwitchBotAvatarPrefs = headerBotAvatarPrefs,
            onSelectStandard = {
                if (isBotMode) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectMode(ChatMode.HARNESS)
                }
            },
            onSelectBot = {
                if (!isBotMode) {
                    searchOpen = false
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectMode(ChatMode.BOT)
                }
            },
            onNewSession = { onNewSession() },
            connectorPageOpen = addConnectorOpen && isBotMode,
            onConnectorsClick = {
                searchOpen = false
                addConnectorOpen = true
            },
            onAccountToggle = onAccountToggle,
            onSettingsClick = {
                if (!accountPanelExpanded && expandProgress < 0.2f) {
                    onSettingsClick()
                }
            },
            onAccountSelect = onAccountSelect,
            onAccountEdit = onAccountEdit,
            onAccountShowQr = onAccountShowQr,
            onAccountLogin = onAccountLogin,
            onAddConnection = onAddConnection,
        )
    }

    // ---- 新建工作区：直接浏览电脑主机目录并可创建新文件夹 ----
    if (showCreateWorkspaceDialog) {
        val recentPairs = folders.filter { !it.isSpecialGroup && it.cwd.isNotBlank() }
            .map { it.name to it.cwd }
        HostDirectoryBrowserDialog(
            title = "新建工作区（选择电脑文件夹）",
            confirmLabel = "设为工作区",
            initialPath = null,
            recentWorkspaces = recentPairs,
            listing = hostDirectoryListing,
            loading = hostDirectoryLoading,
            error = hostDirectoryError,
            onBrowsePath = onBrowseHostDirectory,
            onCreateDirectory = onCreateHostDirectory,
            onConfirmPath = { selectedPath ->
                showCreateWorkspaceDialog = false
                onCreateWorkspace(selectedPath)
            },
            onDismiss = { showCreateWorkspaceDialog = false },
        )
    }

    // ---- 会话长按悬浮功能卡片 ----
    actionCardSession?.let { target ->
        SessionActionCardDialog(
            session = target,
            onDismiss = { actionCardSession = null },
            onTogglePin = {
                actionCardSession = null
                onSessionPinToggle(target.id)
            },
            onRename = {
                actionCardSession = null
                renameSession = target
                renameText = target.title
            },
            onFork = {
                actionCardSession = null
                onSessionFork(target.id)
            },
            onCopyId = {
                actionCardSession = null
                clipboard.setText(AnnotatedString(target.id))
            },
            onArchive = {
                actionCardSession = null
                onSessionArchive(target.id)
            },
        )
    }

    // ---- 工作区文件夹长按悬浮功能卡片 ----
    actionCardFolder?.let { folder ->
        val activeIds = folder.sessions.filter { !it.archived }.map { it.id }
        WorkspaceActionCardDialog(
            folder = folder,
            activeSessionCount = activeIds.size,
            onDismiss = { actionCardFolder = null },
            onNewSession = {
                actionCardFolder = null
                if (folder.cwd.isNotBlank()) onNewSessionInWorkspace(folder.cwd, folder.id)
            },
            onRename = {
                actionCardFolder = null
                renameFolderTarget = folder
                renameFolderText = folder.name
            },
            onArchiveAll = {
                actionCardFolder = null
                onArchiveWorkspace(folder.id, folder.name, activeIds)
            },
            onDelete = {
                actionCardFolder = null
                deleteFolderTarget = folder
            },
        )
    }

    // ---- 重命名会话弹窗 ----
    renameSession?.let { target ->
        AlertDialog(
            onDismissRequest = { renameSession = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("重命名会话", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            confirmButton = {
                TextButton(onClick = {
                    if (renameText.isNotBlank()) onSessionRename(target.id, renameText.trim())
                    renameSession = null
                }) { Text("保存", color = LinkBlue) }
            },
            dismissButton = {
                TextButton(onClick = { renameSession = null }) { Text("取消", color = TextGray) }
            },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("会话名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    // ---- 重命名工作区弹窗 ----
    renameFolderTarget?.let { folder ->
        AlertDialog(
            onDismissRequest = { renameFolderTarget = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("重命名工作区", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            confirmButton = {
                TextButton(
                    enabled = renameFolderText.isNotBlank(),
                    onClick = {
                        onRenameWorkspace(folder.id, renameFolderText.trim())
                        renameFolderTarget = null
                    },
                ) { Text("保存", color = LinkBlue) }
            },
            dismissButton = {
                TextButton(onClick = { renameFolderTarget = null }) { Text("取消", color = TextGray) }
            },
            text = {
                OutlinedTextField(
                    value = renameFolderText,
                    onValueChange = { renameFolderText = it },
                    singleLine = true,
                    label = { Text("工作区显示名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    // ---- BOT 模式右上角「+」创建卡片 ----
    if (showCreatePicker) {
        BotCreatePickerDialog(
            onDismiss = { showCreatePicker = false },
            onCreateBot = {
                showCreatePicker = false
                editingBot = null
                showBotEditor = true
            },
            onCreateTeam = {
                showCreatePicker = false
                editingRoom = null
                showRoomEditor = true
            },
        )
    }

    // ---- 新建 / 编辑 BOT 弹窗 ----
    if (showBotEditor) {
        BotEditorDialog(
            initialBot = editingBot,
            sections = botModeState?.sections.orEmpty(),
            modelCatalog = botModelCatalog,
            avatarCatalog = botAvatarCatalog,
            onSave = { botId, draft ->
                showBotEditor = false
                editingBot = null
                onSaveBot(botId, draft)
            },
            onDismiss = {
                showBotEditor = false
                editingBot = null
            },
        )
    }

    // ---- BOT 长按功能卡片 ----
    actionCardBot?.let { bot ->
        BotActionCardDialog(
            bot = bot,
            onDismiss = { actionCardBot = null },
            onEdit = {
                actionCardBot = null
                editingBot = bot
                showBotEditor = true
            },
            onCustomizeAvatar = {
                actionCardBot = null
                customizingAvatarBotId = bot.id
            },
            onRandomizeAvatar = {
                actionCardBot = null
                onRandomizeBotAvatar(bot.id)
            },
            onStop = {
                actionCardBot = null
                onStopBot(bot.id)
            },
            onCopySessionId = {
                actionCardBot = null
                clipboard.setText(AnnotatedString(bot.sessionId))
            },
            onArchiveChat = {
                actionCardBot = null
                onArchiveBotChat(bot.id)
            },
            onDeleteChat = {
                actionCardBot = null
                onDeleteBotChat(bot.id)
            },
            onDelete = {
                actionCardBot = null
                onDeleteBot(bot.id)
            },
        )
    }

    // ---- 直接编辑任意 BOT 远端形象 ----
    customizingAvatarBotId?.let { targetBotId ->
        val targetBot = botModeState?.bots?.firstOrNull { it.id == targetBotId }
        if (targetBot == null) {
            customizingAvatarBotId = null
        } else {
            BotAvatarCustomizerDialog(
                initialPrefs = targetBot.effectiveAvatarPrefs(),
                title = "Bot 形象 · ${targetBot.name}",
                subtitle = "同步至本机 BOT 配置与虚拟屏",
                syncing = botAvatarSyncing,
                remoteCatalog = botAvatarCatalog,
                resetDefaultPrefs = BotAvatarPrefs(clay = true),
                onPrefsCommit = { next -> onSaveBotAvatar(targetBot.id, next.toAvatarConfig()) },
                onRandomize = { onRandomizeBotAvatar(targetBot.id) },
                onDismiss = { customizingAvatarBotId = null },
            )
        }
    }

    // ---- 新建 / 编辑群聊弹窗 ----
    if (showRoomEditor) {
        RoomEditorDialog(
            initialRoom = editingRoom,
            bots = botModeState?.visibleBots.orEmpty(),
            onSave = { roomId, draft ->
                showRoomEditor = false
                editingRoom = null
                onSaveRoom(roomId, draft)
            },
            onDismiss = {
                showRoomEditor = false
                editingRoom = null
            },
        )
    }

    // ---- 群聊长按功能卡片 ----
    actionCardRoom?.let { room ->
        RoomActionCardDialog(
            room = room,
            onDismiss = { actionCardRoom = null },
            onEdit = {
                actionCardRoom = null
                editingRoom = room
                showRoomEditor = true
            },
            onDelete = {
                actionCardRoom = null
                onDeleteRoom(room.id)
            },
        )
    }

    // ---- 删除工作区确认弹窗 ----
    deleteFolderTarget?.let { folder ->
        AlertDialog(
            onDismissRequest = { deleteFolderTarget = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("移除工作区「${folder.name}」？", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "仅移除工作区分组，不会删除电脑磁盘上的文件夹或历史会话记录。",
                    fontSize = 13.sp,
                    color = TextGray,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteWorkspace(folder.id)
                    deleteFolderTarget = null
                }) { Text("移除", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { deleteFolderTarget = null }) { Text("取消", color = TextGray) }
            },
        )
    }
}

/**
 * BOT 模式侧栏的「添加连接器」页：先预留入口与页面结构，连接器接入能力后续在此扩展。
 * 顶部返回按钮回到 BOT 列表，底部继续为液态 Dock 留出空间。
 */
@Composable
private fun AddConnectorPage(onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 18.dp, end = 14.dp, top = 14.dp, bottom = 94.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = SurfaceWhite,
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = TextWhite,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "添加连接器",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = TextWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(SurfaceWhite)
                    .border(1.dp, BorderLight.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
            ) {
                SidebarSvgIcon(
                    resId = R.drawable.ic_sb_connector,
                    contentDescription = null,
                    tint = LinkBlue,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "连接器即将开放",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextWhite,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "添加连接器的能力正在准备中，\n后续可在这里接入外部服务。",
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = TextGray,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(18.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = LinkBlue.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.24f)),
            ) {
                Text(
                    text = "敬请期待",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = LinkBlue,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}


@Composable
private fun SidebarSvgIcon(
    @DrawableRes resId: Int,
    contentDescription: String?,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Icon(
        painter = painterResource(id = resId),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier,
    )
}

private class LiquidDockStateHolder {
    var expandedH: Float = 0f
}

@Composable
private fun LiquidAccountDock(
    modifier: Modifier = Modifier,
    progressProvider: () -> Float,
    accountPanelExpanded: Boolean,
    settingsOpen: Boolean = false,
    chevronRotationProvider: () -> Float,
    accounts: List<ReplicaAccount>,
    selectedAccount: Int,
    accountAvatarUrl: String? = null,
    accountDisplayName: String = "",
    accountSignedIn: Boolean = false,
    isBotMode: Boolean,
    modeSwitchBotAvatarPrefs: BotAvatarPrefs,
    onSelectStandard: () -> Unit,
    onSelectBot: () -> Unit,
    onNewSession: () -> Unit,
    connectorPageOpen: Boolean = false,
    onConnectorsClick: () -> Unit = {},
    onAccountToggle: () -> Unit,
    onSettingsClick: () -> Unit,
    onAccountSelect: (Int) -> Unit,
    onAccountEdit: (Int) -> Unit,
    onAccountShowQr: (Int) -> Unit,
    onAccountLogin: () -> Unit = {},
    onAddConnection: () -> Unit,
) {
    val density = LocalDensity.current
    val baseHPx = with(density) { 52.dp.toPx() }
    val gapPx = with(density) { 10.dp.toPx() }
    val corner22Px = with(density) { 22.dp.toPx() }
    val strokePx = with(density) { 1.dp.toPx() }
    val holder = remember { LiquidDockStateHolder() }

    val bgColor = if (DshTheme.isLight) SurfaceWhite else BubbleGray
    val borderColor = BorderLight

    val selected = accounts.getOrNull(selectedAccount)
    val selectedOnline = selected?.online == true

    Layout(
        modifier = modifier.drawWithContent {
            val targetH = holder.expandedH.coerceAtLeast(baseHPx)
            val m = computeLiquidCapsuleMetrics(
                width = size.width,
                baseHeight = baseHPx,
                expandedHeight = targetH,
                gap = gapPx,
                cornerExpanded = corner22Px,
                progress = progressProvider(),
            )
            clipPath(buildLiquidDockPath(m, size.width)) {
                this@drawWithContent.drawContent()
            }
        },
        content = {
            // 0. 液态水滴融合矢量背景与外描边
            Canvas(modifier = Modifier.fillMaxSize()) {
                val targetH = holder.expandedH.coerceAtLeast(baseHPx)
                val m = computeLiquidCapsuleMetrics(
                    width = size.width,
                    baseHeight = baseHPx,
                    expandedHeight = targetH,
                    gap = gapPx,
                    cornerExpanded = corner22Px,
                    progress = progressProvider(),
                )
                val path = buildLiquidDockPath(m, size.width)
                drawPath(path = path, color = bgColor)
                val effectiveBorderAlpha = if (DshTheme.isLight) max(0.85f, m.borderAlpha) else max(0.55f, m.borderAlpha)
                if (effectiveBorderAlpha > 0.01f) {
                    // 向内略缩 0.5dp 描边，避免在 clipPath 边缘被裁半像素
                    val insetM = m.copy(
                        pillLeft = m.pillLeft + strokePx * 0.5f,
                        pillTop = m.pillTop + strokePx * 0.5f,
                        pillRight = (m.pillRight - strokePx * 0.5f).coerceAtLeast(m.pillLeft + 2f),
                        pillBottom = (m.pillBottom - strokePx * 0.5f).coerceAtLeast(m.pillTop + 2f),
                        circleRadius = (m.circleRadius - strokePx * 0.5f).coerceAtLeast(1f),
                    )
                    val borderPath = buildLiquidDockPath(insetM, size.width)
                    drawPath(
                        path = borderPath,
                        color = borderColor.copy(alpha = effectiveBorderAlpha),
                        style = Stroke(width = strokePx),
                    )
                }
            }

            // 1. 左侧：设置按钮（展开融合阶段渐隐并缩放滑入水滴内；处于设置视图时高亮激活环）
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .clickable(enabled = !accountPanelExpanded) { onSettingsClick() },
            ) {
                if (settingsOpen) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = (1f - smoothstep(0.0f, 0.25f, progressProvider())).coerceIn(0f, 1f)
                            }
                            .background(LinkBlue.copy(alpha = 0.18f), CircleShape)
                            .border(1.dp, LinkBlue.copy(alpha = 0.5f), CircleShape),
                    )
                }
                SidebarSvgIcon(
                    resId = R.drawable.ic_sb_settings,
                    contentDescription = "设置",
                    tint = if (settingsOpen) LinkBlue else TextWhite,
                    modifier = Modifier
                        .size(21.dp)
                        .graphicsLayer {
                            val fade = smoothstep(0.0f, 0.30f, progressProvider())
                            alpha = 1f - fade
                            val s = lerpF(1f, 0.45f, fade)
                            scaleX = s
                            scaleY = s
                        },
                )
            }

            // 2. 右侧：标准模式为新建会话；BOT 模式为连接器入口（跳转侧栏添加连接器页）
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .clickable(enabled = !accountPanelExpanded) {
                        if (isBotMode) onConnectorsClick() else onNewSession()
                    },
            ) {
                if (isBotMode && connectorPageOpen) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = (1f - smoothstep(0.0f, 0.25f, progressProvider())).coerceIn(0f, 1f)
                            }
                            .background(LinkBlue.copy(alpha = 0.18f), CircleShape)
                            .border(1.dp, LinkBlue.copy(alpha = 0.5f), CircleShape),
                    )
                }
                SidebarSvgIcon(
                    resId = if (isBotMode) R.drawable.ic_sb_connector else R.drawable.ic_sb_compose,
                    contentDescription = if (isBotMode) "连接器" else "新建会话",
                    tint = if (isBotMode && connectorPageOpen) LinkBlue else TextWhite,
                    modifier = Modifier
                        .size(if (isBotMode) 21.dp else 20.dp)
                        .graphicsLayer {
                            val fade = smoothstep(0.0f, 0.30f, progressProvider())
                            alpha = 1f - fade
                            val s = lerpF(1f, 0.45f, fade)
                            scaleX = s
                            scaleY = s
                        },
                )
            }

            // 3. 向上弹出的设备切换面板：顶栏轻量 Remote 账号操作 + 已添加和连接的设备列表 + 添加设备。
            //    锚定在底部账号触发行上方随液滴轮廓向上展开，拦截内部非按钮点按避免误收起。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .graphicsLayer {
                        val contentAlpha = smoothstep(0.26f, 0.88f, progressProvider())
                        alpha = contentAlpha
                        scaleX = lerpF(0.90f, 1f, contentAlpha)
                    }
                    .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 0.dp),
            ) {
                // 顶栏：纯设备标题（账号操作归位到底部账号行，仅展开态露出）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 2.dp, bottom = 8.dp),
                ) {
                    SidebarSvgIcon(
                        resId = R.drawable.ic_sb_devices,
                        contentDescription = null,
                        tint = TextGray.copy(alpha = 0.85f),
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (accounts.isEmpty()) "连接设备" else "连接设备 (${accounts.size})",
                        color = TextGray,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                // —— 展开区主体：所添加和连接的设备列表 ——
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    accounts.forEachIndexed { index, account ->
                        val isCur = selectedAccount == index
                        val online = account.online
                        val statusColor = if (online) Color(0xFF10B981) else TextGray.copy(alpha = 0.7f)
                        val rowShape = RoundedCornerShape(14.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(rowShape)
                                .background(if (isCur) LinkBlue.copy(alpha = 0.10f) else ChipBg)
                                .border(
                                    width = if (isCur) 1.dp else 0.75.dp,
                                    color = if (isCur) LinkBlue.copy(alpha = 0.34f) else BorderLight.copy(alpha = 0.75f),
                                    shape = rowShape,
                                )
                                .clickable(enabled = accountPanelExpanded) { onAccountSelect(index) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            // 设备图标：统一按连接类型显示，切换设备时不再展示 BOT 头像
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(SurfaceWhite),
                            ) {
                                SidebarSvgIcon(
                                    resId = when {
                                        account.kind == ConnectionKind.LOCAL -> R.drawable.ic_sb_devices
                                        account.subtitle.contains("quaybot.cc.cd", ignoreCase = true) -> R.drawable.ic_sb_cloud
                                        account.kind == ConnectionKind.GATEWAY -> R.drawable.ic_sb_globe
                                        else -> R.drawable.ic_sb_terminal
                                    },
                                    contentDescription = null,
                                    tint = if (isCur || online) LinkBlue else TextGray,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = account.name,
                                        color = TextWhite,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (isCur) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        SidebarSvgIcon(
                                            resId = R.drawable.ic_sb_check_circle,
                                            contentDescription = "当前设备",
                                            tint = LinkBlue,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(statusColor),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = account.status,
                                        color = statusColor,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = account.subtitle.ifBlank {
                                        when (account.kind) {
                                            ConnectionKind.GATEWAY -> "QuayRemote 持久连接"
                                            ConnectionKind.LOCAL -> "本机自托管 DSH"
                                            ConnectionKind.SSH -> "旧版连接"
                                        }
                                    },
                                    color = TextGray,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = accountPanelExpanded) { onAccountEdit(index) },
                            ) {
                                SidebarSvgIcon(
                                    resId = R.drawable.ic_sb_edit,
                                    contentDescription = "编辑设备",
                                    tint = TextGray,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                    if (accounts.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(ChipBg)
                                .border(0.75.dp, BorderLight.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = "暂无已添加设备，点击下方「添加设备」或登录 Remote 账号",
                                color = TextGray,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 模式切换 + 添加设备：左侧标准/BOT 切换，右侧无文字圆形添加按钮
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SidebarModeSwitch(
                        isBotMode = isBotMode,
                        botAvatarPrefs = modeSwitchBotAvatarPrefs,
                        onSelectStandard = onSelectStandard,
                        onSelectBot = onSelectBot,
                        enabled = accountPanelExpanded,
                        modifier = Modifier.weight(1f),
                        height = 40.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    DeviceAddCircleButton(
                        enabled = accountPanelExpanded,
                        onClick = onAddConnection,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = BorderLight.copy(alpha = 0.7f))
            }

            // 4. 始终锚定在最底部的展开按钮：展示当前登录的 QuayRemote 账号 + 当前连接设备状态
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clickable { onAccountToggle() }
                    .padding(horizontal = 10.dp),
            ) {
                if (accountSignedIn) {
                    AccountAvatar(
                        avatarUrl = accountAvatarUrl,
                        displayName = accountDisplayName,
                        signedIn = true,
                        size = 30.dp,
                        fallbackBg = LinkBlue,
                        fallbackTint = Color.White,
                    )
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(ChipBg)
                            .border(0.75.dp, BorderLight, CircleShape),
                    ) {
                        SidebarSvgIcon(
                            resId = R.drawable.ic_sb_cloud_off,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    // 第一行：当前登录的 QuayRemote 账号（未登录时提示「Remote 未登录」）
                    Text(
                        text = if (accountSignedIn && accountDisplayName.isNotBlank()) accountDisplayName else "Remote 未登录",
                        color = TextWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 第二行：当前连接设备名 + 在线状态（色点 + 文字）
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selectedOnline) Color(0xFF10B981) else TextGray.copy(alpha = 0.65f),
                                ),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (selected != null) "${selected.name} · ${selected.status}" else "未添加设备",
                            color = TextGray,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // 账号入口：仅展开态显示一个图标按钮（已登录=云端，未登录=登录），无文字
                AnimatedVisibility(
                    visible = accountPanelExpanded,
                    enter = fadeIn(tween(180, delayMillis = 80)) + expandHorizontally(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        expandFrom = Alignment.End,
                    ),
                    exit = fadeOut(tween(100)) + shrinkHorizontally(
                        animationSpec = tween(160, easing = FastOutSlowInEasing),
                        shrinkTowards = Alignment.End,
                    ),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(start = 6.dp, end = 6.dp)
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (accountSignedIn) LinkBlue.copy(alpha = 0.12f) else LinkBlue)
                            .clickable(
                                enabled = accountPanelExpanded,
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                            ) { onAccountLogin() },
                    ) {
                        SidebarSvgIcon(
                            resId = if (accountSignedIn) R.drawable.ic_sb_cloud else R.drawable.ic_sb_login,
                            contentDescription = if (accountSignedIn) "云端设备与账号" else "登录 Remote",
                            tint = if (accountSignedIn) LinkBlue else Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                SidebarSvgIcon(
                    resId = R.drawable.ic_sb_chevron_up,
                    contentDescription = "展开或收起设备列表",
                    tint = TextGray,
                    modifier = Modifier
                        .size(17.dp)
                        .graphicsLayer { rotationZ = chevronRotationProvider() },
                )
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val baseH = baseHPx.roundToInt()
        val p = progressProvider().coerceIn(0f, 1f)
        val fallbackMaxUpperH = with(density) { 360.dp.roundToPx() }
        val maxUpperH = (if (constraints.hasBoundedHeight) min(constraints.maxHeight - baseH, fallbackMaxUpperH) else fallbackMaxUpperH)
            .coerceAtLeast(0)

        // 先按完整目标宽度测量上方展开内容，从而在展开第 0 帧即获得精确目标高度且文字不随宽度拉宽重排
        val upperPlaceable = measurables[3].measure(
            Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = maxUpperH),
        )
        val expandedH = (baseH + upperPlaceable.height).toFloat()
        val m = computeLiquidCapsuleMetrics(
            width = width.toFloat(),
            baseHeight = baseHPx,
            expandedHeight = expandedH,
            gap = gapPx,
            cornerExpanded = corner22Px,
            progress = p,
        )
        holder.expandedH = expandedH

        val layoutH = m.pillBottom.roundToInt().coerceAtLeast(baseH)
        val canvasPlaceable = measurables[0].measure(Constraints.fixed(width, layoutH))
        val leftIconPlaceable = measurables[1].measure(Constraints.fixed(baseH, baseH))
        val rightIconPlaceable = measurables[2].measure(Constraints.fixed(baseH, baseH))
        val triggerWidth = (m.pillRight - m.pillLeft).roundToInt().coerceAtLeast(baseH)
        val triggerPlaceable = measurables[4].measure(Constraints.fixed(triggerWidth, baseH))

        layout(width, layoutH) {
            canvasPlaceable.placeRelative(0, 0)
            if (m.sideIconAlpha > 0.01f) {
                val r = m.circleRadius
                leftIconPlaceable.placeRelative(
                    x = (m.leftCircleX - r).roundToInt(),
                    y = layoutH - baseH,
                )
                rightIconPlaceable.placeRelative(
                    x = (m.rightCircleX - r).roundToInt(),
                    y = layoutH - baseH,
                )
            }
            if (p > 0.01f) {
                upperPlaceable.placeRelative(
                    x = 0,
                    y = layoutH - baseH - upperPlaceable.height,
                )
            }
            triggerPlaceable.placeRelative(
                x = m.pillLeft.roundToInt(),
                y = layoutH - baseH,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MoreSessionsRow(
    expanded: Boolean,
    foldedCount: Int,
    onClick: () -> Unit,
) {
    val footerShape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(footerShape)
            .background(SurfaceWhite),
    ) {
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 12.dp),
            thickness = 0.5.dp,
            color = BorderLight.copy(alpha = 0.65f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            SidebarSvgIcon(
                resId = if (expanded) R.drawable.ic_sb_chevron_up else R.drawable.ic_sb_chevron_down,
                contentDescription = if (expanded) "收起较早会话" else "展开较早会话",
                tint = LinkBlue.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (expanded) "收起较早会话" else "还有 $foldedCount 个较早会话",
                color = TextGray,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderHeader(
    folderId: String,
    name: String,
    count: Int,
    expanded: Boolean,
    isSpecialGroup: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    onQuickNewSession: (() -> Unit)? = null,
) {
    val iconRes = when (folderId) {
        "pinned" -> R.drawable.ic_sb_pin
        "archived" -> R.drawable.ic_sb_archive
        else -> if (expanded) R.drawable.ic_sb_folder_open else R.drawable.ic_sb_folder
    }
    val iconTint = when (folderId) {
        "pinned" -> Color(0xFFD97706)
        "archived" -> TextGray.copy(alpha = 0.8f)
        else -> LinkBlue
    }
    val badgeBg = when (folderId) {
        "pinned" -> Color(0xFFF59E0B).copy(alpha = 0.14f)
        "archived" -> BubbleGray.copy(alpha = 0.9f)
        else -> LinkBlue.copy(alpha = 0.11f)
    }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 0f else -90f,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "folderChevron",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = if (!isSpecialGroup) onLongClick else null,
            )
            .padding(start = 4.dp, end = 2.dp, top = 6.dp, bottom = 7.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(badgeBg),
        ) {
            SidebarSvgIcon(
                resId = iconRes,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(13.5.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = name,
            color = if (folderId == "archived") TextGray else TextWhite,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onQuickNewSession != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(SurfaceWhite)
                    .border(0.75.dp, BorderLight.copy(alpha = 0.8f), CircleShape)
                    .clickable(onClick = onQuickNewSession),
            ) {
                SidebarSvgIcon(
                    resId = R.drawable.ic_sb_plus,
                    contentDescription = "在工作区新建会话",
                    tint = LinkBlue,
                    modifier = Modifier.size(12.5.dp),
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(BubbleGray.copy(alpha = 0.85f))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text(
                text = "$count",
                color = TextGray,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        SidebarSvgIcon(
            resId = R.drawable.ic_sb_chevron_down,
            contentDescription = if (expanded) "折叠" else "展开",
            tint = TextGray.copy(alpha = 0.78f),
            modifier = Modifier
                .size(15.dp)
                .graphicsLayer { rotationZ = chevronRot },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    item: ReplicaSession,
    isActive: Boolean,
    isSwitching: Boolean = false,
    isFirstInGroup: Boolean = true,
    isLastInGroup: Boolean = true,
    showTopDivider: Boolean = false,
    nowMsState: State<Long>? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(
        topStart = if (isFirstInGroup) 16.dp else 0.dp,
        topEnd = if (isFirstInGroup) 16.dp else 0.dp,
        bottomStart = if (isLastInGroup) 16.dp else 0.dp,
        bottomEnd = if (isLastInGroup) 16.dp else 0.dp,
    )
    val rowHighlightBg = when {
        isActive -> LinkBlue.copy(alpha = if (DshTheme.isLight) 0.10f else 0.16f)
        else -> Color.Transparent
    }
    val statusDotColor: Color? = when (item.statusKind) {
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.RUNNING -> Color(0xFF3B82F6)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.WAITING_INPUT -> Color(0xFFF59E0B)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.ERROR -> Color(0xFFEF4444)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.UNREAD_DONE -> Color(0xFF10B981)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.IDLE -> null
    }
    val waitingLabel = item.waitingLabel?.takeIf {
        item.statusKind == com.dsh.remote.gateway.LiveSession.SessionStatusKind.WAITING_INPUT && it.isNotBlank()
    }
    val trailingColor = when (item.statusKind) {
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.WAITING_INPUT -> Color(0xFFF59E0B)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.RUNNING -> Color(0xFF3B82F6)
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.ERROR -> Color(0xFFEF4444)
        else -> TextGray.copy(alpha = 0.78f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(SurfaceWhite),
    ) {
        if (showTopDivider && !isActive) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 14.dp),
                thickness = 0.5.dp,
                color = BorderLight.copy(alpha = 0.55f),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 5.dp,
                    end = 5.dp,
                    top = if (isFirstInGroup) 5.dp else 2.dp,
                    bottom = if (isLastInGroup) 5.dp else 2.dp,
                ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(rowHighlightBg)
                    .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                    .padding(horizontal = 9.dp, vertical = 9.5.dp),
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(17.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(LinkBlue),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                }
                Text(
                    text = item.title,
                    color = if (isActive) TextWhite else TextWhite.copy(alpha = 0.90f),
                    fontSize = 14.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isSwitching) {
                    Spacer(modifier = Modifier.width(7.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = LinkBlue,
                    )
                }
                // 时间文本下沉到叶子节点：30s tick 只更新这一小块，不重组整行/整个侧栏。
                SessionTrailingText(
                    endedAt = item.endedAt,
                    waitingLabel = waitingLabel,
                    color = trailingColor,
                    nowMsState = nowMsState,
                )
                if (item.pinned) {
                    Spacer(modifier = Modifier.width(6.dp))
                    SidebarSvgIcon(
                        resId = R.drawable.ic_sb_pin,
                        contentDescription = "已置顶",
                        tint = Color(0xFFD97706),
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

/** 会话行尾的相对时间 / 等待标签：唯一读取 30s tick State 的叶子节点。 */
@Composable
private fun SessionTrailingText(
    endedAt: Long,
    waitingLabel: String?,
    color: Color,
    nowMsState: State<Long>?,
) {
    val defaultNow = remember { mutableStateOf(System.currentTimeMillis()) }
    val text = if (!waitingLabel.isNullOrBlank()) {
        waitingLabel
    } else {
        formatRelativeTimeZh(endedAt, (nowMsState ?: defaultNow).value)
    }
    if (text.isNotBlank()) {
        Spacer(modifier = Modifier.width(7.dp))
        Text(text = text, color = color, fontSize = 12.sp, maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionActionCardDialog(
    session: ReplicaSession,
    onDismiss: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onFork: () -> Unit,
    onCopyId: () -> Unit,
    onArchive: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = session.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextWhite,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
                if (session.cwd.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = session.cwd,
                        fontSize = 11.sp,
                        color = TextGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = BorderLight.copy(alpha = 0.5f))
                Spacer(Modifier.height(6.dp))
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_pin,
                    label = if (session.pinned) "取消置顶" else "置顶会话",
                    onClick = onTogglePin,
                )
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_edit,
                    label = "重命名会话",
                    onClick = onRename,
                )
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_fork,
                    label = "分叉分支会话 (Fork)",
                    onClick = onFork,
                )
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_copy,
                    label = "复制 Session ID",
                    onClick = onCopyId,
                )
                ActionCardItem(
                    iconRes = if (session.archived) R.drawable.ic_sb_unarchive else R.drawable.ic_sb_archive,
                    label = if (session.archived) "取消归档" else "归档会话",
                    tint = if (session.archived) LinkBlue else Color(0xFFF59E0B),
                    onClick = onArchive,
                )
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceActionCardDialog(
    folder: ReplicaFolder,
    activeSessionCount: Int,
    onDismiss: () -> Unit,
    onNewSession: () -> Unit,
    onRename: () -> Unit,
    onArchiveAll: () -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SidebarSvgIcon(
                    resId = R.drawable.ic_sb_folder_open,
                    contentDescription = null,
                    tint = LinkBlue,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = folder.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
                if (folder.cwd.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = folder.cwd,
                        fontSize = 11.sp,
                        color = TextGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = BorderLight.copy(alpha = 0.5f))
                Spacer(Modifier.height(6.dp))
                if (folder.cwd.isNotBlank()) {
                    ActionCardItem(
                        iconRes = R.drawable.ic_sb_plus,
                        label = "在此工作区新建会话",
                        tint = LinkBlue,
                        onClick = onNewSession,
                    )
                }
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_edit,
                    label = "编辑工作区名称",
                    onClick = onRename,
                )
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_archive,
                    label = if (activeSessionCount > 0) "一键归档工作区会话 ($activeSessionCount)" else "一键归档工作区会话",
                    tint = Color(0xFFF59E0B),
                    onClick = onArchiveAll,
                )
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_trash,
                    label = "删除工作区",
                    tint = Color(0xFFEF4444),
                    onClick = onDelete,
                )
            }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BotSidebarRow(
    bot: com.dsh.remote.gateway.BotModeModels.BotInfo,
    isActive: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val rowShape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (isActive) BubbleGray else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp),
        ) {
            BotAvatarView(
                prefs = bot.effectiveAvatarPrefs(),
                stateKey = if (bot.running) "working" else "idle",
                animated = false,
                modifier = Modifier.size(44.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = bot.name,
            color = TextWhite,
            fontSize = 16.5.sp,
            fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun ActionCardItem(
    @DrawableRes iconRes: Int,
    label: String,
    tint: Color = TextWhite,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            SidebarSvgIcon(resId = iconRes, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}

@Composable
internal fun ActionCardItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = TextWhite,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(10.dp))
            Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomSidebarRow(
    room: com.dsh.remote.gateway.BotModeModels.BotRoomInfo,
    allBots: List<com.dsh.remote.gateway.BotModeModels.BotInfo>,
    isActive: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val avatarColor = parseBotColor(room.color)
    val groupAvatars = remember(room, allBots) { room.resolveGroupAvatars(allBots) }
    val rowShape = RoundedCornerShape(16.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (isActive) BubbleGray else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        if (groupAvatars.isNotEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(44.dp),
            ) {
                BotGroupStackedAvatar(
                    members = groupAvatars,
                    stateKey = if (room.running) "working" else "idle",
                    animated = false,
                    outlineColor = BgBlack,
                    modifier = Modifier.size(44.dp),
                )
            }
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(avatarColor.copy(alpha = 0.22f))
                    .border(1.dp, avatarColor.copy(alpha = 0.65f), RoundedCornerShape(12.dp)),
            ) {
                Text(
                    text = room.name.take(1).uppercase(),
                    color = avatarColor,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = room.name,
            color = TextWhite,
            fontSize = 16.5.sp,
            fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomActionCardDialog(
    room: com.dsh.remote.gateway.BotModeModels.BotRoomInfo,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(room.name, color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
            Text("${room.memberIds.size} 位 BOT 成员 · 模式 ${room.mode}", color = TextGray, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
                ActionCardItem(iconRes = R.drawable.ic_sb_edit, label = "编辑群聊设置", onClick = onEdit)
                ActionCardItem(
                    iconRes = R.drawable.ic_sb_trash,
                    label = "删除群聊",
                    tint = Color(0xFFEF4444),
                    onClick = onDelete,
                )
            }
    }
}

@Composable
private fun RoomEditorDialog(
    initialRoom: com.dsh.remote.gateway.BotModeModels.BotRoomInfo?,
    bots: List<com.dsh.remote.gateway.BotModeModels.BotInfo>,
    onSave: (String?, com.dsh.remote.gateway.BotModeModels.BotRoomDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialRoom) { mutableStateOf(initialRoom?.name.orEmpty()) }
    var purpose by remember(initialRoom) { mutableStateOf(initialRoom?.purpose.orEmpty()) }
    var mode by remember(initialRoom) { mutableStateOf(initialRoom?.mode ?: "auto") }
    var selectedIds by remember(initialRoom) {
        mutableStateOf(
            initialRoom?.memberIds?.toSet()
                ?: bots.take(2).map { it.id }.toSet(),
        )
    }
    var leadBotId by remember(initialRoom) {
        mutableStateOf(
            initialRoom?.leadBotId?.takeIf { it.isNotBlank() }
                ?: initialRoom?.memberIds?.firstOrNull()
                ?: bots.firstOrNull()?.id.orEmpty(),
        )
    }
    val selectedMembers = remember(bots, selectedIds) { bots.filter { it.id in selectedIds } }
    if (mode == "lead" && selectedMembers.isNotEmpty() && selectedMembers.none { it.id == leadBotId }) {
        leadBotId = selectedMembers.first().id
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        titleContentColor = TextWhite,
        textContentColor = TextWhite,
        title = {
            Text(
                text = if (initialRoom == null) "新建 BOT 群聊" else "编辑群聊「${initialRoom.name}」",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("群聊名称", fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = purpose,
                    onValueChange = { purpose = it },
                    minLines = 2,
                    label = { Text("协作目标 / 群简介（可选）", fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("发言模式", color = TextGray, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("auto" to "智能调度", "everyone" to "全员回复", "lead" to "主控协调").forEach { (m, label) ->
                        val active = mode == m
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) LinkBlue.copy(alpha = 0.18f) else ChipBg,
                            border = BorderStroke(1.dp, if (active) LinkBlue else BorderLight),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { mode = m },
                        ) {
                            Text(
                                text = label,
                                color = if (active) LinkBlue else TextWhite,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                Text("选择成员 BOT (${selectedIds.size}，至少 2 位)", color = TextGray, fontSize = 12.sp)
                bots.forEach { b ->
                    val checked = b.id in selectedIds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                selectedIds = if (checked) selectedIds - b.id else selectedIds + b.id
                            }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = checked,
                            onCheckedChange = {
                                selectedIds = if (checked) selectedIds - b.id else selectedIds + b.id
                            },
                        )
                        Text(b.name, color = TextWhite, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        if (b.role.isNotBlank()) {
                            Text(b.role, color = TextGray, fontSize = 11.sp)
                        }
                    }
                }
                if (mode == "lead" && selectedMembers.isNotEmpty()) {
                    Text("主控 BOT", color = TextGray, fontSize = 12.sp)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        selectedMembers.forEach { member ->
                            val isLead = member.id == leadBotId
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (isLead) LinkBlue.copy(alpha = 0.18f) else ChipBg,
                                border = BorderStroke(1.dp, if (isLead) LinkBlue else BorderLight),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { leadBotId = member.id },
                            ) {
                                Text(
                                    text = member.name,
                                    color = if (isLead) LinkBlue else TextWhite,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && selectedIds.size >= 2,
                onClick = {
                    val effectiveLead = if (mode == "lead") {
                        leadBotId.takeIf { it in selectedIds } ?: selectedIds.firstOrNull().orEmpty()
                    } else ""
                    onSave(
                        initialRoom?.id,
                        com.dsh.remote.gateway.BotModeModels.BotRoomDraft(
                            name = name.trim(),
                            memberIds = selectedIds.toList(),
                            mode = mode,
                            leadBotId = effectiveLead,
                            purpose = purpose.trim(),
                            notes = initialRoom?.notes.orEmpty(),
                            workDir = initialRoom?.workDir.orEmpty(),
                            color = initialRoom?.color ?: "#d97706",
                        ),
                    )
                },
            ) {
                Text("保存", color = if (name.isNotBlank() && selectedIds.size >= 2) LinkBlue else TextGray, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = TextGray) }
        },
    )
}

/**
 * 左侧边栏顶部栏：
 * - 左：搜索圆按钮（点击调出/收起搜索框，未展开时其为唯一搜索入口）
 * - 右：新建圆按钮（标准模式新建工作区 / BOT 模式新建 BOT）
 * 模式切换已移至底部设备面板，与无文字的圆形添加设备按钮同一行。
 */
@Composable
private fun SidebarTopHeaderBar(
    isBotMode: Boolean,
    searchOpen: Boolean,
    onToggleSearch: () -> Unit,
    onCreateBot: () -> Unit,
    onCreateWorkspace: () -> Unit,
) {
    // 与底部液态 Dock 的设置 / 新建会话圆钮保持同一尺寸（52dp）
    val headerH = 52.dp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .height(headerH),
    ) {
        // 左：搜索圆按钮（黑白描边样式；展开搜索时反转为实心黑白）
        HeaderCircleButton(
            size = headerH,
            iconRes = R.drawable.ic_sb_search,
            contentDescription = if (searchOpen) "关闭搜索" else "搜索会话",
            tint = if (searchOpen) SurfaceWhite else TextWhite,
            background = if (searchOpen) TextWhite else SurfaceWhite,
            border = if (searchOpen) null else BorderStroke(1.dp, BorderLight),
            onClick = onToggleSearch,
        )

        // 右：新建圆按钮（标准模式新建工作区 / BOT 模式新建 BOT）
        // 与搜索按钮保持同一套黑白配色：浅色模式白底黑图标，深色模式深色底浅色图标
        HeaderCircleButton(
            size = headerH,
            iconRes = R.drawable.ic_sb_plus,
            contentDescription = if (isBotMode) "新建 BOT" else "新建工作区",
            tint = TextWhite,
            background = SurfaceWhite,
            border = BorderStroke(1.dp, BorderLight),
            onClick = { if (isBotMode) onCreateBot() else onCreateWorkspace() },
        )
    }
}

/**
 * 标准 / BOT 双段模式切换胶囊。
 * 只负责模式切换：标准模式已选中时再次点击不展开 agent 预设选择器。
 */
@Composable
private fun SidebarModeSwitch(
    isBotMode: Boolean,
    botAvatarPrefs: BotAvatarPrefs,
    onSelectStandard: () -> Unit,
    onSelectBot: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 42.dp,
) {
    val sliderBg by animateColorAsState(
        targetValue = if (isBotMode) LinkBlue else SurfaceWhite,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "sidebarModeSliderBg",
    )

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = BubbleGray.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
        modifier = modifier.height(height),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
        ) {
            val segWidth = maxWidth / 2f
            val sliderOffset by animateDpAsState(
                targetValue = if (isBotMode) segWidth else 0.dp,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                label = "sidebarModeSliderOffset",
            )

            // 平滑左右移动的高亮滑块
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = sliderBg,
                border = if (!isBotMode) BorderStroke(0.75.dp, BorderLight.copy(alpha = 0.75f)) else null,
                shadowElevation = if (!isBotMode && DshTheme.isLight) 1.5.dp else 0.dp,
                modifier = Modifier
                    .offset(x = sliderOffset)
                    .width(segWidth)
                    .fillMaxHeight(),
            ) {}

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxSize()) {
                // 左段：标准模式（不再提供预设展开入口）
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onSelectStandard,
                        )
                        .padding(horizontal = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        SidebarSvgIcon(
                            resId = R.drawable.ic_sb_preset,
                            contentDescription = "标准模式",
                            tint = if (!isBotMode) LinkBlue else TextGray,
                            modifier = Modifier.size(13.5.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "标准",
                            color = if (!isBotMode) TextWhite else TextGray,
                            fontSize = 12.5.sp,
                            fontWeight = if (!isBotMode) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 右段：BOT 模式
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onSelectBot,
                        )
                        .padding(horizontal = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer { alpha = if (isBotMode) 1f else 0.6f },
                        ) {
                            BotAvatarView(
                                prefs = botAvatarPrefs,
                                stateKey = "idle",
                                animated = false,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "BOT",
                            color = if (isBotMode) Color.White else TextGray,
                            fontSize = 12.5.sp,
                            fontWeight = if (isBotMode) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 顶部等大圆按钮：搜索与新建共用，保证与中间胶囊等高、点击区完整。 */
@Composable
private fun HeaderCircleButton(
    size: Dp,
    @DrawableRes iconRes: Int,
    contentDescription: String,
    tint: Color,
    background: Color,
    border: BorderStroke?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = background,
        border = border,
        shadowElevation = 0.dp,
        modifier = Modifier
            .size(size)
            // 黑色投影：浅色/深色模式均保留，形成轻微悬浮立体感
            .shadow(
                elevation = 8.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.40f),
                spotColor = Color.Black.copy(alpha = 0.55f),
            )
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            SidebarSvgIcon(
                resId = iconRes,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** 设备面板右下角的圆形添加设备按钮：实心主色圆 + 重绘的白色加号，无文字。 */
@Composable
private fun DeviceAddCircleButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = LinkBlue,
        shadowElevation = if (DshTheme.isLight) 1.dp else 0.dp,
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            SidebarSvgIcon(
                resId = R.drawable.ic_sb_add_plus,
                contentDescription = "添加设备",
                tint = Color.White,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * BOT 列表下拉刷新容器：仅当手指从容器顶部区域开始并向下拖动时进入下拉态，
 * 下拉到阈值松手触发 [onRefresh]。不依赖子列表类型，加载/错误/空态/列表四种状态均可下拉。
 * [content] 收到 0..1 的下拉进度，可用于联动顶部指示。
 */
@Composable
private fun BotPullRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (pullProgress: Float) -> Unit,
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 62.dp.toPx() }
    val topZonePx = with(density) { 88.dp.toPx() }
    var pullOffset by remember { mutableStateOf(0f) }

    val animatedOffset by animateFloatAsState(
        targetValue = if (refreshing) thresholdPx else pullOffset,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "botPullOffset",
    )
    val progress = (animatedOffset / thresholdPx).coerceIn(0f, 1f)

    Box(
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.position.y > topZonePx) return@awaitEachGesture
                var lastY = down.position.y
                var decided = false
                var pulling = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: break
                    if (event.changes.all { it.changedToUp() }) {
                        if (pulling && pullOffset >= thresholdPx) onRefresh()
                        pullOffset = 0f
                        break
                    }
                    val dy = change.position.y - lastY
                    lastY = change.position.y
                    if (!decided) {
                        if (dy > 5f) { decided = true; pulling = true }
                        else if (dy < -5f) return@awaitEachGesture
                    }
                    if (decided) {
                        change.consume()
                        pullOffset = (pullOffset + dy).coerceIn(0f, thresholdPx * 1.5f)
                    }
                }
            }
        },
    ) {
        content(progress)
        // 下拉指示：随进度淡入，松手刷新后随 refreshing 保持旋转
        if (animatedOffset > 0.5f || refreshing) {
            Box(
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = SurfaceWhite.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                    shadowElevation = 2.dp,
                    modifier = Modifier.size(28.dp).graphicsLayer { alpha = if (refreshing) 1f else progress.coerceIn(0.35f, 1f) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (refreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = LinkBlue,
                            )
                        } else {
                            CircularProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = LinkBlue,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** BOT 模式右上角「+」创建卡片：创建 bot / 创建 bot 团队 两个选项。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BotCreatePickerDialog(
    onDismiss: () -> Unit,
    onCreateBot: () -> Unit,
    onCreateTeam: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = "创建",
                color = TextWhite,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "选择要创建的类型",
                color = TextGray,
                fontSize = 12.5.sp,
            )
            Spacer(Modifier.height(16.dp))
            BotCreateOption(
                iconRes = R.drawable.ic_sb_bot,
                title = "创建 bot",
                desc = "新建一个长期助手与专属虚拟屏幕",
                onClick = onCreateBot,
            )
            Spacer(Modifier.height(10.dp))
            BotCreateOption(
                iconRes = R.drawable.ic_sb_team,
                title = "创建 bot 团队",
                desc = "新建一个群聊，拉多个 BOT 协作",
                onClick = onCreateTeam,
            )
            Spacer(Modifier.height(14.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) { Text("取消", color = TextGray) }
        }
    }
}

@Composable
private fun BotCreateOption(
    @DrawableRes iconRes: Int,
    title: String,
    desc: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = BubbleGray,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(14.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = LinkBlue.copy(alpha = 0.16f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    SidebarSvgIcon(resId = iconRes, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                Text(desc, color = TextGray, fontSize = 11.5.sp)
            }
            SidebarSvgIcon(
                resId = R.drawable.ic_sb_chevron_right,
                contentDescription = null,
                tint = TextGray,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
