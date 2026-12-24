package com.dsh.remote.ui.screens.chat

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.DshDeliverables
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.ui.motion.LocalQuayMotion
import com.dsh.remote.ui.motion.composerActionAllowed
import com.dsh.remote.ui.motion.composerGuardUntil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 物理弹簧缓动曲线：起手迅捷、落点无回弹过冲（对齐 `ai.html` `--spring-ease`）。 */
private val SpringEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private const val SpringDurationMs = 260

/** 胶囊区展开/收起的阻尼曲线与时长（先快后慢、收起干脆）。 */
private val DockExpandEase = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private const val DockExpandDurationMs = 240
private const val DockCollapseDurationMs = 180

/** 胶囊区统一折叠高度（与 [DockCardReservedHeightDp] 一致，消除高度跳变）。 */
private val DockPillHeightDp: Dp = 38.dp

/**
 * 计划卡/排队卡的稳定高度口径（驱动正文 padding）：只取折叠态单行的高度，
 * 展开态的高度变化不进 padding。
 */
internal fun dockStableHeightDp(todosRowCount: Int): Dp =
    if (todosRowCount > 0) DockPillHeightDp else DockPillHeightDp

/** 输入栏上方 4 类状态胶囊。 */
internal enum class DockKind { PROCESS, QUEUE, PLAN, GOAL }

/** 按视觉优先级返回当前活跃的胶囊列表（纯函数，便于单测）。 */
internal fun resolveActiveDockKinds(
    hasProcess: Boolean,
    hasQueue: Boolean,
    hasPlan: Boolean,
    hasGoal: Boolean,
): List<DockKind> = buildList {
    if (hasProcess) add(DockKind.PROCESS)
    if (hasQueue) add(DockKind.QUEUE)
    if (hasPlan) add(DockKind.PLAN)
    if (hasGoal) add(DockKind.GOAL)
}

/** 胶囊点击后的展开状态机：点已展开项收起，点其他项平滑切换（纯函数）。 */
internal fun resolveNextExpandedDock(
    current: DockKind?,
    clicked: DockKind,
    activeKinds: List<DockKind>,
): DockKind? {
    if (clicked !in activeKinds) return null
    return if (current == clicked) null else clicked
}

/** 活跃胶囊集合变化时自愈：仅在当前展开项本身消失时收起，不影响其他胶囊。 */
internal fun pruneExpandedDock(
    current: DockKind?,
    activeKinds: List<DockKind>,
): DockKind? = if (current != null && current in activeKinds) current else null

/** 将撤回编辑的排队消息文本合并进输入框（已有草稿时换行追加，避免误丢输入）。 */
internal fun mergeRecalledQueueText(existingDraft: String, recalledText: String): String {
    val cleanRecalled = recalledText.trim()
    if (cleanRecalled.isEmpty()) return existingDraft
    return if (existingDraft.isBlank()) cleanRecalled
    else "${existingDraft.trimEnd()}\n$cleanRecalled"
}

/**
 * 胶囊卡片的按压反馈调制器：按下时轻微缩小 + 降低不透明度，松手回弹。
 */
@Composable
private fun Modifier.capsulePress(
    interactionSource: MutableInteractionSource,
    scaleDown: Float = 0.985f,
): Modifier {
    val motion = LocalQuayMotion.current
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = motion.pressScaleOrRest(pressed, scaleDown),
        animationSpec = if (motion.reducedMotion) snap() else spring(dampingRatio = 0.58f, stiffness = 540f),
        label = "capsule-press",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = if (pressed && !motion.reducedMotion) 0.92f else 1f
        transformOrigin = TransformOrigin.Center
    }
}

/**
 * Dock 外壳半径口径：短边一半，但封顶到 [maxCornerPx]。
 *
 * - 折叠态很矮（高约 38dp）：`min(宽,高)/2` 小于封顶值 → 完美胶囊。
 * - 展开态变高：`min(宽,高)/2` 超过封顶 → 半径恒定 [maxCornerPx]，呈圆角长方形，
 *   四角不再随高度膨胀成半圆/整圆，两侧文字不会被裁。
 * - `min` 在交叉点连续，展开/收起动画全程半径平滑变化，无跳变。
 */
internal fun dockShellRadiusPx(widthPx: Float, heightPx: Float, maxCornerPx: Float): Float =
    minOf(minOf(widthPx, heightPx) / 2f, maxCornerPx)

/** 展开态外壳圆角上限（dp）：超过它就用固定圆角长方形，不再长成圆。 */
private val DockMaxCornerRadius = 18.dp

/**
 * Dock 外壳 Shape：胶囊 ↔ 圆角长方形自适应（见 [dockShellRadiusPx]）。
 */
private class DockShellShape(private val maxCorner: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val maxCornerPx = with(density) { maxCorner.toPx() }
        val r = dockShellRadiusPx(size.width, size.height, maxCornerPx)
        return Outline.Rounded(
            RoundRect(
                left = 0f, top = 0f, right = size.width, bottom = size.height,
                radiusX = r, radiusY = r,
            )
        )
    }
}

/** 胶囊统一圆角：矮时胶囊、高时封顶成长方形（拉长不变成圆）。 */
private val CapsuleShape: Shape = DockShellShape(DockMaxCornerRadius)
private val DockPanelShape = RoundedCornerShape(18.dp)

private val TabularNumStyle = TextStyle(fontFeatureSettings = "tnum")

/**
 * 展开内容区：内联在胶囊/面板上方，以底边（贴头部/胶囊条的一侧）为锚点**向上生长**，
 * 收起时反向收回底边。同一 composition 内驱动状态，彻底消除 Popup 不同步与收起失效。
 */
@Composable
private fun DockExpandContent(
    expanded: Boolean,
    maxHeight: Dp = 236.dp,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = expanded,
        enter = expandVertically(
            expandFrom = Alignment.Bottom,
            animationSpec = tween(DockExpandDurationMs, easing = DockExpandEase),
        ) + fadeIn(tween(DockExpandDurationMs, easing = DockExpandEase)),
        exit = shrinkVertically(
            shrinkTowards = Alignment.Bottom,
            animationSpec = tween(DockCollapseDurationMs, easing = DockExpandEase),
        ) + fadeOut(tween(DockCollapseDurationMs, easing = DockExpandEase)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState()),
        ) {
            content()
        }
    }
}

/** 展开态标题栏右侧的明确「收起」按钮：向下箭头指回胶囊锚点，按下有按压反馈。 */
@Composable
private fun CollapsePill(onClick: () -> Unit, tint: Color) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CapsuleShape,
        color = tint.copy(alpha = 0.11f),
        modifier = Modifier
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .capsulePress(interaction, scaleDown = 0.92f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        ) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = "收起",
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text("收起", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
        }
    }
}

/** 折叠态旋转箭头：收起时朝上（暗示向上展开），展开时旋转 180° 朝下。 */
@Composable
private fun DockChevron(expanded: Boolean, tint: Color, size: Dp = 17.dp) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220, easing = DockExpandEase),
        label = "dock-chevron",
    )
    Icon(
        Icons.Filled.KeyboardArrowUp,
        contentDescription = if (expanded) "收起" else "展开",
        tint = tint,
        modifier = Modifier.size(size).graphicsLayer { rotationZ = rotation },
    )
}

/** 胶囊语义色板。 */
private data class DockPalette(
    val bg: Color,
    val border: Color,
    val divider: Color,
    val rowBg: Color,
    val primaryText: Color,
    val mutedText: Color,
    val processAccent: Color,
    val queueAccent: Color,
    val queueWarn: Color,
    val planAccent: Color,
    val goalAccent: Color,
    val doneAccent: Color,
    val danger: Color,
)

@Composable
private fun rememberDockPalette(isLight: Boolean): DockPalette = remember(isLight) {
    if (isLight) {
        DockPalette(
            bg = Color(0xFFFFFFFF),
            border = Color(0xFFE2E8F0),
            divider = Color(0xFFEDF1F7),
            rowBg = Color(0xFFF5F7FA),
            primaryText = Color(0xFF1F2937),
            mutedText = Color(0xFF6B7280),
            processAccent = Color(0xFF16A34A),
            queueAccent = Color(0xFF2563EB),
            queueWarn = Color(0xFFD97706),
            planAccent = Color(0xFF4F46E5),
            goalAccent = Color(0xFF7C3AED),
            doneAccent = Color(0xFF16A34A),
            danger = Color(0xFFDC2626),
        )
    } else {
        DockPalette(
            bg = SurfaceWhite,
            border = BorderLight,
            divider = Color.White.copy(alpha = 0.07f),
            rowBg = ChipBg,
            primaryText = Color(0xFFE5E7EB),
            mutedText = Color(0xFF9CA3AF),
            processAccent = Color(0xFF4ADE80),
            queueAccent = LinkBlue,
            queueWarn = Color(0xFFFBBF24),
            planAccent = Color(0xFF818CF8),
            goalAccent = Color(0xFFA78BFA),
            doneAccent = Color(0xFF4ADE80),
            danger = Color(0xFFEF4444),
        )
    }
}

private fun DockPalette.accentFor(
    kind: DockKind,
    todos: List<DshCards.Todo>,
    goal: DshCards.GoalState?,
): Color = when (kind) {
    DockKind.PROCESS -> processAccent
    DockKind.QUEUE -> queueAccent
    DockKind.PLAN -> if (todos.isNotEmpty() && todos.all { it.completed }) doneAccent else planAccent
    DockKind.GOAL -> when {
        goal?.isPaused == true -> mutedText
        goal?.isCompleted == true -> doneAccent
        else -> goalAccent
    }
}

private fun dockIconFor(kind: DockKind) = when (kind) {
    DockKind.PROCESS -> Icons.Filled.Terminal
    DockKind.QUEUE -> Icons.Filled.Queue
    DockKind.PLAN -> Icons.Filled.Checklist
    DockKind.GOAL -> Icons.Filled.Flag
}

private fun dockPanelTitle(
    kind: DockKind,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    planMode: DshCards.PlanModeState?,
    goal: DshCards.GoalState?,
): String = when (kind) {
    DockKind.PROCESS -> "运行中进程 · ${commands.size} 项"
    DockKind.QUEUE -> "待发送队列 · ${queuedItems.size} 条"
    DockKind.PLAN -> if (todos.isNotEmpty()) {
        "任务计划 · ${todos.count { it.completed }}/${todos.size}"
    } else {
        "计划模式 · ${planMode?.statusLabel().orEmpty().ifBlank { "已开启" }}"
    }
    DockKind.GOAL -> "目标模式 · ${goal?.statusLabel().orEmpty().ifBlank { "进行中" }}"
}

private fun dockChipLabel(
    kind: DockKind,
    totalKinds: Int,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    goal: DshCards.GoalState?,
): String = when {
    totalKinds <= 2 -> when (kind) {
        DockKind.PROCESS -> "${commands.size} 项进程"
        DockKind.QUEUE -> "队列 ${queuedItems.size} 条"
        DockKind.PLAN -> if (todos.isNotEmpty()) "计划 ${todos.count { it.completed }}/${todos.size}" else "计划模式"
        DockKind.GOAL -> if (goal?.isPaused == true) "目标 · 暂停" else "目标模式"
    }
    else -> when (kind) {
        DockKind.PROCESS -> "进程 ${commands.size}"
        DockKind.QUEUE -> "队列 ${queuedItems.size}"
        DockKind.PLAN -> if (todos.isNotEmpty()) "计划 ${todos.count { it.completed }}/${todos.size}" else "计划"
        DockKind.GOAL -> if (goal?.isPaused == true) "目标·停" else "目标"
    }
}

/**
 * 输入栏上方状态胶囊区（进程 / 排队 / 计划 / 目标模式）：
 * - **无活跃项**：不渲染内容，仅维持最小预留高度上报。
 * - **单个胶囊**：全宽单一胶囊，点击向上内联展开明细（底栏稳固不动，无重复标题栏）。
 * - **多个胶囊**：底部并排紧凑分段胶囊条（2 枚均分 / 3 枚均分 / 4 枚可横滑），
 *   点任一胶囊在上方**内联**向上展开对应面板，点其他胶囊平滑切换，再点或点「收起」收回。
 *   彻底移除旧版 Popup，修复展开抖动、收起失效与双项遮蔽问题。
 */
@Composable
private fun DockStackArea(
    runningCommands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    planMode: DshCards.PlanModeState?,
    goal: DshCards.GoalState?,
    isLight: Boolean,
    onInterruptCommand: (LiveSession.RunningCommandItem) -> Unit,
    onRecallQueuedItem: (LiveSession.QueuedMessageItem) -> Unit,
    onSteerQueuedItem: (String) -> Unit,
    onRemoveQueuedItem: (String) -> Unit,
    onSteerAllQueued: () -> Unit,
    onExecuteSlashCommand: (String) -> Unit,
    onFillInput: (String) -> Unit,
    onHeightChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeKinds = remember(
        runningCommands.isNotEmpty(),
        queuedItems.isNotEmpty(),
        todos.isNotEmpty() || planMode?.active == true,
        goal != null,
    ) {
        resolveActiveDockKinds(
            hasProcess = runningCommands.isNotEmpty(),
            hasQueue = queuedItems.isNotEmpty(),
            hasPlan = todos.isNotEmpty() || planMode?.active == true,
            hasGoal = goal != null,
        )
    }
    if (activeKinds.isEmpty()) {
        LaunchedEffect(Unit) { onHeightChange(0) }
        return
    }

    var expandedKind by remember { mutableStateOf<DockKind?>(null) }
    // 退场动画期间保留上一项类型，避免面板缩回时内容瞬间空白闪烁。
    var displayedKind by remember { mutableStateOf<DockKind?>(null) }

    LaunchedEffect(activeKinds) {
        val pruned = pruneExpandedDock(expandedKind, activeKinds)
        if (pruned != expandedKind) expandedKind = pruned
    }
    LaunchedEffect(expandedKind) {
        if (expandedKind != null) displayedKind = expandedKind
    }

    val palette = rememberDockPalette(isLight)
    val shadowColor = if (isLight) Color(0xFF0F172A).copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.25f)

    // 单胶囊模式下，单条运行中进程直接带停止按钮，不可展开。
    val singleKind = activeKinds.singleOrNull()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChange(it.height) },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (singleKind != null) {
            SingleDockCapsule(
                kind = singleKind,
                expanded = expandedKind == singleKind,
                onToggle = {
                    val canExpand = singleKind != DockKind.PROCESS || runningCommands.size > 1
                    expandedKind = if (canExpand) {
                        resolveNextExpandedDock(expandedKind, singleKind, activeKinds)
                    } else null
                },
                onCollapse = { expandedKind = null },
                commands = runningCommands,
                queuedItems = queuedItems,
                todos = todos,
                planMode = planMode,
                goal = goal,
                palette = palette,
                isLight = isLight,
                shadowColor = shadowColor,
                onInterruptCommand = onInterruptCommand,
                onRecallQueuedItem = { item ->
                    expandedKind = null
                    onRecallQueuedItem(item)
                },
                onSteerQueuedItem = onSteerQueuedItem,
                onRemoveQueuedItem = onRemoveQueuedItem,
                onSteerAllQueued = onSteerAllQueued,
                onExecuteSlashCommand = onExecuteSlashCommand,
                onFillInput = { text ->
                    expandedKind = null
                    onFillInput(text)
                },
            )
        } else {
            // 多胶囊模式：上方内联展开面板（与底部胶囊条同处一个 composition）。
            AnimatedVisibility(
                visible = expandedKind != null,
                enter = expandVertically(
                    expandFrom = Alignment.Bottom,
                    animationSpec = tween(DockExpandDurationMs, easing = DockExpandEase),
                ) + fadeIn(tween(DockExpandDurationMs, easing = DockExpandEase)),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Bottom,
                    animationSpec = tween(DockCollapseDurationMs, easing = DockExpandEase),
                ) + fadeOut(tween(DockCollapseDurationMs, easing = DockExpandEase)),
            ) {
                val shownKind = displayedKind ?: activeKinds.first()
                val shownAccent = palette.accentFor(shownKind, todos, goal)
                Surface(
                    shape = DockPanelShape,
                    color = palette.bg,
                    border = BorderStroke(0.5.dp, palette.border),
                    shadowElevation = if (isLight) 2.dp else 0.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // 单一清晰标题栏 + 右侧可选动作 + 明确「收起」按钮
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 13.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                dockIconFor(shownKind),
                                contentDescription = null,
                                tint = shownAccent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = dockPanelTitle(shownKind, runningCommands, queuedItems, todos, planMode, goal),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TabularNumStyle,
                                modifier = Modifier.weight(1f),
                            )
                            DockHeaderTrailingAction(
                                kind = shownKind,
                                queuedItems = queuedItems,
                                planMode = planMode,
                                palette = palette,
                                onSteerAllQueued = onSteerAllQueued,
                                onExecuteSlashCommand = onExecuteSlashCommand,
                            )
                            CollapsePill(onClick = { expandedKind = null }, tint = palette.mutedText)
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
                        AnimatedContent(
                            targetState = shownKind,
                            transitionSpec = {
                                (fadeIn(tween(180, easing = DockExpandEase)) +
                                    scaleIn(initialScale = 0.985f, animationSpec = tween(180, easing = DockExpandEase)))
                                    .togetherWith(fadeOut(tween(110)))
                                    .using(SizeTransform(clip = false))
                            },
                            label = "dock-panel-switch",
                        ) { k ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 228.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                DockPanelBody(
                                    kind = k,
                                    commands = runningCommands,
                                    queuedItems = queuedItems,
                                    todos = todos,
                                    planMode = planMode,
                                    goal = goal,
                                    palette = palette,
                                    isLight = isLight,
                                    onInterruptCommand = onInterruptCommand,
                                    onRecallQueuedItem = { item ->
                                        expandedKind = null
                                        onRecallQueuedItem(item)
                                    },
                                    onSteerQueuedItem = onSteerQueuedItem,
                                    onRemoveQueuedItem = onRemoveQueuedItem,
                                    onExecuteSlashCommand = onExecuteSlashCommand,
                                    onFillInput = { text ->
                                        expandedKind = null
                                        onFillInput(text)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 底部稳固的多胶囊分段条
            MultiDockPillStrip(
                activeKinds = activeKinds,
                expandedKind = expandedKind,
                commands = runningCommands,
                queuedItems = queuedItems,
                todos = todos,
                goal = goal,
                palette = palette,
                isLight = isLight,
                onClickKind = { kind ->
                    expandedKind = resolveNextExpandedDock(expandedKind, kind, activeKinds)
                },
            )
        }
    }
}

/** 单个活跃胶囊：全宽单一 Surface，向上拉长，底栏锚定不跳动、无重复标题。 */
@Composable
private fun SingleDockCapsule(
    kind: DockKind,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCollapse: () -> Unit,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    planMode: DshCards.PlanModeState?,
    goal: DshCards.GoalState?,
    palette: DockPalette,
    isLight: Boolean,
    shadowColor: Color,
    onInterruptCommand: (LiveSession.RunningCommandItem) -> Unit,
    onRecallQueuedItem: (LiveSession.QueuedMessageItem) -> Unit,
    onSteerQueuedItem: (String) -> Unit,
    onRemoveQueuedItem: (String) -> Unit,
    onSteerAllQueued: () -> Unit,
    onExecuteSlashCommand: (String) -> Unit,
    onFillInput: (String) -> Unit,
) {
    val accent = palette.accentFor(kind, todos, goal)
    val canExpand = kind != DockKind.PROCESS || commands.size > 1
    val effectiveExpanded = canExpand && expanded
    val headerInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = CapsuleShape,
        color = palette.bg,
        border = BorderStroke(0.5.dp, palette.border),
        shadowElevation = if (isLight) 1.dp else 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 展开明细区在头部上方：向上生长，收起反向收回。
            DockExpandContent(expanded = effectiveExpanded, maxHeight = 236.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    DockPanelBody(
                        kind = kind,
                        commands = commands,
                        queuedItems = queuedItems,
                        todos = todos,
                        planMode = planMode,
                        goal = goal,
                        palette = palette,
                        isLight = isLight,
                        onInterruptCommand = onInterruptCommand,
                        onRecallQueuedItem = onRecallQueuedItem,
                        onSteerQueuedItem = onSteerQueuedItem,
                        onRemoveQueuedItem = onRemoveQueuedItem,
                        onExecuteSlashCommand = onExecuteSlashCommand,
                        onFillInput = onFillInput,
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
                }
            }

            // 锚定在胶囊底部的单行头部（38dp）：折叠显示预览，展开显示标题 + 收起按钮。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DockPillHeightDp)
                    .then(
                        if (canExpand) Modifier
                            .clickable(interactionSource = headerInteraction, indication = null, onClick = onToggle)
                            .capsulePress(headerInteraction)
                        else Modifier
                    )
                    .padding(horizontal = 12.dp),
            ) {
                if (effectiveExpanded) {
                    Icon(dockIconFor(kind), null, tint = accent, modifier = Modifier.size(15.dp))
                    Text(
                        text = dockPanelTitle(kind, commands, queuedItems, todos, planMode, goal),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TabularNumStyle,
                        modifier = Modifier.weight(1f),
                    )
                    DockHeaderTrailingAction(
                        kind = kind,
                        queuedItems = queuedItems,
                        planMode = planMode,
                        palette = palette,
                        onSteerAllQueued = onSteerAllQueued,
                        onExecuteSlashCommand = onExecuteSlashCommand,
                    )
                    CollapsePill(onClick = onCollapse, tint = palette.mutedText)
                } else {
                    SingleCapsuleCollapsedContent(
                        kind = kind,
                        accent = accent,
                        commands = commands,
                        queuedItems = queuedItems,
                        todos = todos,
                        planMode = planMode,
                        goal = goal,
                        palette = palette,
                        isLight = isLight,
                        onInterruptCommand = onInterruptCommand,
                        onSteerQueuedItem = onSteerQueuedItem,
                    )
                    if (canExpand) {
                        DockChevron(expanded = false, tint = palette.mutedText)
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SingleCapsuleCollapsedContent(
    kind: DockKind,
    accent: Color,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    planMode: DshCards.PlanModeState?,
    goal: DshCards.GoalState?,
    palette: DockPalette,
    isLight: Boolean,
    onInterruptCommand: (LiveSession.RunningCommandItem) -> Unit,
    onSteerQueuedItem: (String) -> Unit,
) {
    when (kind) {
        DockKind.PROCESS -> {
            val front = commands.first()
            Icon(Icons.Filled.Terminal, null, tint = accent, modifier = Modifier.size(15.dp))
            if (commands.size > 1) {
                Surface(shape = CapsuleShape, color = accent.copy(alpha = if (isLight) 0.12f else 0.18f)) {
                    Text(
                        "${commands.size} 项进程",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        style = TabularNumStyle,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = front.label,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            InterruptCommandPill(
                stopping = front.stopping,
                isLight = isLight,
                onClick = { onInterruptCommand(front) },
            )
        }
        DockKind.QUEUE -> {
            val front = queuedItems.first()
            val (badgeLabel, badgeColor) = queueBadgeMeta(front.placement)
            Surface(shape = CapsuleShape, color = badgeColor.copy(alpha = if (isLight) 0.13f else 0.18f)) {
                Text(
                    badgeLabel,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Text(
                text = formatQueuedItemSummary(front),
                fontSize = 12.5.sp,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (front.placement == "queued") {
                val quickSteerInteraction = remember { MutableInteractionSource() }
                Surface(
                    shape = CapsuleShape,
                    color = palette.queueAccent.copy(alpha = if (isLight) 0.12f else 0.18f),
                    modifier = Modifier
                        .clickable(
                            interactionSource = quickSteerInteraction,
                            indication = null,
                            onClick = { onSteerQueuedItem(front.id) },
                        )
                        .capsulePress(quickSteerInteraction, scaleDown = 0.92f),
                ) {
                    Text(
                        "插话",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.queueAccent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            if (queuedItems.size > 1) {
                Surface(shape = CapsuleShape, color = accent.copy(alpha = if (isLight) 0.12f else 0.18f)) {
                    Text(
                        "×${queuedItems.size}",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        style = TabularNumStyle,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        DockKind.PLAN -> {
            val doneCount = todos.count { it.completed }
            val activeTodo = todos.firstOrNull { it.inProgress } ?: todos.firstOrNull { !it.completed }
            Icon(Icons.Filled.Checklist, null, tint = accent, modifier = Modifier.size(15.dp))
            Text(
                text = if (todos.isNotEmpty()) "计划 $doneCount/${todos.size}" else "计划模式",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryText,
                style = TabularNumStyle,
                maxLines = 1,
            )
            val preview = activeTodo?.content ?: planMode?.summary.orEmpty()
            if (preview.isNotBlank()) {
                Text(
                    text = preview,
                    fontSize = 12.sp,
                    color = palette.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
        DockKind.GOAL -> {
            val g = goal ?: return
            Icon(Icons.Filled.Flag, null, tint = accent, modifier = Modifier.size(15.dp))
            Surface(shape = CapsuleShape, color = accent.copy(alpha = if (isLight) 0.12f else 0.18f)) {
                Text(
                    text = if (g.isActive) "目标" else g.statusLabel(),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Text(
                text = g.objective,
                fontSize = 12.5.sp,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 展开面板标题栏右侧的小动作按钮（全部插话 / 退出计划）。 */
@Composable
private fun DockHeaderTrailingAction(
    kind: DockKind,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    planMode: DshCards.PlanModeState?,
    palette: DockPalette,
    onSteerAllQueued: () -> Unit,
    onExecuteSlashCommand: (String) -> Unit,
) {
    when {
        kind == DockKind.QUEUE && queuedItems.count { it.placement == "queued" } > 1 -> {
            val interaction = remember { MutableInteractionSource() }
            Surface(
                shape = CapsuleShape,
                color = palette.queueAccent.copy(alpha = 0.12f),
                modifier = Modifier
                    .clickable(interactionSource = interaction, indication = null, onClick = onSteerAllQueued)
                    .capsulePress(interaction, scaleDown = 0.93f),
            ) {
                Text(
                    "全部插话",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.queueAccent,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
        kind == DockKind.PLAN && planMode?.active == true -> {
            val interaction = remember { MutableInteractionSource() }
            Surface(
                shape = CapsuleShape,
                color = palette.planAccent.copy(alpha = 0.12f),
                modifier = Modifier
                    .clickable(interactionSource = interaction, indication = null) {
                        onExecuteSlashCommand("/plan off")
                    }
                    .capsulePress(interaction, scaleDown = 0.93f),
            ) {
                Text(
                    "退出计划",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.planAccent,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** 多胶囊分段条：2/3 枚等宽均分，4 枚横向顺滑滚动防裁切。 */
@Composable
private fun MultiDockPillStrip(
    activeKinds: List<DockKind>,
    expandedKind: DockKind?,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    goal: DshCards.GoalState?,
    palette: DockPalette,
    isLight: Boolean,
    onClickKind: (DockKind) -> Unit,
) {
    val useScroll = activeKinds.size >= 4
    val spacing = if (activeKinds.size <= 2) 8.dp else 6.dp
    val rowModifier = if (useScroll) {
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
    } else {
        Modifier.fillMaxWidth()
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        activeKinds.forEach { kind ->
            val selected = expandedKind == kind
            val accent = palette.accentFor(kind, todos, goal)
            val label = dockChipLabel(kind, activeKinds.size, commands, queuedItems, todos, goal)
            val interaction = remember { MutableInteractionSource() }
            val bg by animateColorAsState(
                targetValue = if (selected) accent.copy(alpha = if (isLight) 0.11f else 0.18f) else palette.bg,
                animationSpec = tween(180),
                label = "dock-pill-bg",
            )
            val borderColor by animateColorAsState(
                targetValue = if (selected) accent.copy(alpha = 0.50f) else palette.border,
                animationSpec = tween(180),
                label = "dock-pill-border",
            )
            Surface(
                shape = CapsuleShape,
                color = bg,
                border = BorderStroke(if (selected) 1.dp else 0.5.dp, borderColor),
                shadowElevation = if (isLight && !selected) 1.dp else 0.dp,
                modifier = Modifier
                    .then(if (useScroll) Modifier else Modifier.weight(1f))
                    .height(DockPillHeightDp)
                    .clickable(interactionSource = interaction, indication = null) { onClickKind(kind) }
                    .capsulePress(interaction, scaleDown = 0.96f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = if (activeKinds.size <= 2) 12.dp else 9.dp),
                ) {
                    Icon(
                        imageVector = dockIconFor(kind),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = label,
                        fontSize = if (activeKinds.size <= 2) 12.sp else 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) accent else palette.primaryText,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (activeKinds.size <= 2) {
                        Spacer(Modifier.width(4.dp))
                        DockChevron(
                            expanded = selected,
                            tint = if (selected) accent else palette.mutedText,
                            size = 15.dp,
                        )
                    }
                }
            }
        }
    }
}

/** 4 类胶囊共用的展开内容主体（单胶囊与多胶囊完全复用同一套渲染）。 */
@Composable
private fun DockPanelBody(
    kind: DockKind,
    commands: List<LiveSession.RunningCommandItem>,
    queuedItems: List<LiveSession.QueuedMessageItem>,
    todos: List<DshCards.Todo>,
    planMode: DshCards.PlanModeState?,
    goal: DshCards.GoalState?,
    palette: DockPalette,
    isLight: Boolean,
    onInterruptCommand: (LiveSession.RunningCommandItem) -> Unit,
    onRecallQueuedItem: (LiveSession.QueuedMessageItem) -> Unit,
    onSteerQueuedItem: (String) -> Unit,
    onRemoveQueuedItem: (String) -> Unit,
    onExecuteSlashCommand: (String) -> Unit,
    onFillInput: (String) -> Unit,
) {
    when (kind) {
        DockKind.PROCESS -> {
            commands.forEachIndexed { idx, cmd ->
                if (idx > 0) HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = cmd.label,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    InterruptCommandPill(
                        stopping = cmd.stopping,
                        isLight = isLight,
                        onClick = { onInterruptCommand(cmd) },
                    )
                }
            }
        }
        DockKind.QUEUE -> {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                queuedItems.forEach { item ->
                    val (bLabel, bColor) = queueBadgeMeta(item.placement)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.rowBg,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                        ) {
                            Surface(
                                shape = CapsuleShape,
                                color = bColor.copy(alpha = if (isLight) 0.14f else 0.18f),
                            ) {
                                Text(
                                    bLabel,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = bColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = formatQueuedItemSummary(item),
                                fontSize = 12.5.sp,
                                color = palette.primaryText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (item.placement == "queued") {
                                Spacer(Modifier.width(4.dp))
                                val steerInteraction = remember { MutableInteractionSource() }
                                Surface(
                                    shape = CapsuleShape,
                                    color = palette.queueAccent.copy(alpha = if (isLight) 0.12f else 0.18f),
                                    modifier = Modifier
                                        .clickable(
                                            interactionSource = steerInteraction,
                                            indication = null,
                                            onClick = { onSteerQueuedItem(item.id) },
                                        )
                                        .capsulePress(steerInteraction, scaleDown = 0.92f),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = palette.queueAccent,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            "插话",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.queueAccent,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                Spacer(Modifier.width(2.dp))
                                if (item.editable) {
                                    val editInteraction = remember { MutableInteractionSource() }
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable(
                                                interactionSource = editInteraction,
                                                indication = null,
                                                onClick = { onRecallQueuedItem(item) },
                                            )
                                            .capsulePress(editInteraction, scaleDown = 0.88f),
                                    ) {
                                        Icon(
                                            Icons.Filled.Edit,
                                            contentDescription = "编辑（撤回到输入框）",
                                            tint = palette.mutedText,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(2.dp))
                                }
                                val removeInteraction = remember { MutableInteractionSource() }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .clickable(
                                            interactionSource = removeInteraction,
                                            indication = null,
                                            onClick = { onRemoveQueuedItem(item.id) },
                                        )
                                        .capsulePress(removeInteraction, scaleDown = 0.88f),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "移除",
                                        tint = palette.danger,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        DockKind.PLAN -> {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp),
            ) {
                if (planMode?.active == true) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.planAccent.copy(alpha = if (isLight) 0.08f else 0.14f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "当前处于计划模式 · ${planMode.statusLabel()}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.planAccent,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "退出",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.planAccent,
                                modifier = Modifier
                                    .clip(CapsuleShape)
                                    .clickable { onExecuteSlashCommand("/plan off") }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                todos.forEach { todo ->
                    val isDone = todo.completed
                    val isInProgress = todo.inProgress
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        when {
                            isDone -> Icon(
                                Icons.Filled.CheckCircle,
                                "已完成",
                                tint = palette.doneAccent,
                                modifier = Modifier.size(15.dp),
                            )
                            isInProgress -> CircularProgressIndicator(
                                strokeWidth = 1.6.dp,
                                color = palette.planAccent,
                                modifier = Modifier.size(13.dp),
                            )
                            else -> Icon(
                                Icons.Filled.RadioButtonUnchecked,
                                "待办",
                                tint = palette.mutedText,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Text(
                            text = todo.content,
                            fontSize = 12.5.sp,
                            color = if (isDone) palette.mutedText else palette.primaryText,
                            textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        DockKind.GOAL -> {
            val g = goal ?: return
            val accent = palette.accentFor(DockKind.GOAL, todos, goal)
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp),
            ) {
                Text(
                    text = g.objective,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = palette.primaryText,
                )
                val metaParts = buildList {
                    add(g.statusLabel())
                    if (g.iteration != null) {
                        add(if (g.maxIterations != null) "第 ${g.iteration}/${g.maxIterations} 轮" else "第 ${g.iteration} 轮")
                    }
                    if (g.progress.isNotBlank()) add(g.progress)
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" · "),
                        fontSize = 11.5.sp,
                        color = palette.mutedText,
                        style = TabularNumStyle,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (g.isActive) {
                        GoalActionPill(
                            label = "暂停",
                            icon = Icons.Filled.Pause,
                            tint = palette.mutedText,
                            bg = palette.rowBg,
                            onClick = { onExecuteSlashCommand("/goal pause") },
                        )
                    } else if (g.isPaused) {
                        GoalActionPill(
                            label = "恢复",
                            icon = Icons.Filled.PlayArrow,
                            tint = accent,
                            bg = accent.copy(alpha = if (isLight) 0.12f else 0.18f),
                            onClick = { onExecuteSlashCommand("/goal resume") },
                        )
                    }
                    GoalActionPill(
                        label = "编辑",
                        icon = Icons.Filled.Edit,
                        tint = palette.primaryText,
                        bg = palette.rowBg,
                        onClick = { onFillInput("/goal edit ${g.objective}") },
                    )
                    Spacer(Modifier.weight(1f))
                    GoalActionPill(
                        label = "清除",
                        icon = Icons.Filled.Close,
                        tint = palette.danger,
                        bg = palette.danger.copy(alpha = if (isLight) 0.08f else 0.14f),
                        onClick = { onExecuteSlashCommand("/goal clear") },
                    )
                }
            }
        }
    }
}

@Composable
private fun GoalActionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    bg: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CapsuleShape,
        color = bg,
        modifier = Modifier
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .capsulePress(interaction, scaleDown = 0.94f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
        }
    }
}

// ---- 发送菜单玻璃卡片几何（卡片本体 186dp + 四周投影留白）----
private val SendMenuCardWidth = 186.dp
private val PopoverCardRadius = 18.dp
private val PopoverShadowSide = 16.dp
private val PopoverShadowBottom = 14.dp
private val PopoverArrowHeight = 6.dp
private val PopoverArrowOffset = 18.dp
private val PopoverGlassLightTop = Color(0xF7FFFFFF)
private val PopoverGlassLightBottom = Color(0xEEF4F6FA)
private val PopoverGlassDarkBottom = Color(0xED13151A)

/**
 * 发送菜单定位器：卡片紧贴发送按钮正上方 [gapDp]，箭头指向按钮顶部，整体落在右下角。
 * anchorBounds 是输入卡片（Popup 在卡片 Box 内组合），按钮位置由卡片右下角几何推出：
 * 按钮 36dp、右距 12dp、底距 8dp。Popup 内容四周带投影留白，
 * 底部留白 = 箭尖到弹窗底边（[PopoverShadowBottom]），右侧留白 = 卡片右缘到弹窗右缘（[PopoverShadowSide]）。
 */
@Composable
private fun rememberSendMenuProvider(gapDp: androidx.compose.ui.unit.Dp): PopupPositionProvider {
    val density = LocalDensity.current
    val gapPx = with(density) { gapDp.roundToPx() }
    val edgePx = with(density) { 12.dp.roundToPx() }
    val buttonPx = with(density) { ComposerCircleButtonSize.roundToPx() }
    val buttonInsetPx = with(density) { ComposerCircleButtonInset.roundToPx() }
    val shadowSidePx = with(density) { PopoverShadowSide.roundToPx() }
    val shadowBottomPx = with(density) { PopoverShadowBottom.roundToPx() }
    return remember(gapPx, edgePx, buttonPx, buttonInsetPx, shadowSidePx, shadowBottomPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                // 面板右缘与发送按钮右缘对齐（卡片右内缩 12dp），弹窗右上角再留投影边。
                val x = (anchorBounds.right - edgePx + shadowSidePx - popupContentSize.width)
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                // 箭尖 = 按钮顶边 - gap；箭尖在弹窗底边上方 shadowBottomPx。
                val y = (anchorBounds.bottom - buttonInsetPx - buttonPx - gapPx
                    + shadowBottomPx - popupContentSize.height).coerceAtLeast(0)
                return IntOffset(x, y)
            }
        }
    }
}

// ---- 底栏圆形按钮的统一几何口径（`+` / 麦克风 / 发送 / 停止共用）----
// 折叠态卡片高 52dp（10dp 上内边距 + 32dp 文本行 + 10dp 下内边距）。
// 36dp 圆按钮「由布局居中」而不是靠 bottom padding 算出来的：折叠态整行 `CenterStart` /
// `CenterEnd` 对齐，上下自然各留 8dp；展开态才改回底部锚定 + 8dp 底边距。
// 任何卡片高度变化（附件条、多行输入）都不会再让圆按钮偏心。
private val ComposerCircleButtonSize = 36.dp
// 展开态圆/胶囊按钮距卡片底边的距离。
private val ComposerCircleButtonInset = 8.dp
// 左右两端圆按钮距卡片左右边缘的距离（两侧同值 = 视觉对称）。胶囊左端半圆在按钮上下
// 边缘处内收约 7dp，10dp 起点让 36dp 白底圆环完整留在卡片内、不咬住圆角。
private val ComposerCircleButtonEdgeInset = 10.dp
// Material3 的 IconButton 默认会给内容套一层 48dp 最小可点尺寸（minimumInteractiveComponentSize），
// 它会在 36dp 的槽位里把「白底 + 描边」画布撑到 48dp —— 圆环因此压过卡片上下边缘、还要往左
// 顶住胶囊圆角，就是用户截图里那个「+ 错位」。底栏所有圆按钮统一走这个封装：
// 只在本组件内部关掉最小尺寸，IconButton 画多大就是多大（36dp）。
@Composable
private fun ComposerIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        IconButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            interactionSource = interactionSource,
        ) { content() }
    }
}

/**
 * 悬浮底部变形输入栏（单容器 + 四角锚点定位 + `/` 指令面板 + 附件预览条 + `+` SVG 多功能面板）。
 */
@Composable
internal fun ReplicaInputBar(
    input: String,
    onInputChange: (String) -> Unit,
    onSend: (String) -> Unit,
    onSendWithMode: (text: String, modeOverride: String?) -> Unit = { txt, _ -> onSend(txt) },
    onSendFork: (text: String) -> Unit = {},
    onCancel: () -> Unit = {},
    isRunning: Boolean = false,
    promptMode: String = "queue",
    onPromptModeToggle: () -> Unit = {},
    queuedItems: List<LiveSession.QueuedMessageItem> = emptyList(),
    onSteerQueuedItem: (String) -> Unit = {},
    onEditQueuedItem: (String, String) -> Unit = { _, _ -> },
    onRemoveQueuedItem: (String) -> Unit = {},
    onSteerAllQueued: () -> Unit = {},
    modelName: String = "选择模型",
    /** 群聊 @提及候选；非空且输入 @ 时向上弹出抽屉，点选把 @名字 填进输入框。 */
    mentionCandidates: List<MentionCandidate> = emptyList(),
    permissionLabel: String = "权限",
    permissionValue: String = "",
    permissionOptions: List<LiveSession.PermissionOption> = emptyList(),
    pendingAttachments: List<PendingComposerAttachment> = emptyList(),
    slashCommands: List<LiveSession.SlashCommandOption> = emptyList(),
    slashSkills: List<LiveSession.SkillOption> = emptyList(),
    onSlashMenuOpen: () -> Unit = {},
    onModelClick: () -> Unit = {},
    onPermissionClick: () -> Unit = {},
    onSelectPermission: (String) -> Unit = {},
    onPickAlbum: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onRemoveAttachment: (String) -> Unit = {},
    onRetryAttachment: (String) -> Unit = {},
    /** 文件附件「用其他应用打开」：由上层把本地暂存字节写成可共享的临时文件。 */
    onOpenAttachmentExternal: (String) -> Unit = {},
    onExecuteSlashCommand: (String) -> Unit = {},
    onOpenFeedback: () -> Unit = {},
    todos: List<DshCards.Todo> = emptyList(),
    goal: DshCards.GoalState? = null,
    planMode: DshCards.PlanModeState? = null,
    runningCommands: List<LiveSession.RunningCommandItem> = emptyList(),
    onInterruptCommand: (LiveSession.RunningCommandItem) -> Unit = {},
    ignoreIme: Boolean = false,
    onCardHeightChanged: (Int) -> Unit = {},
    // 仅「主输入卡片」自身高度（不含队列/待办/斜杠菜单），消息区底部实色遮罩的兜底口径
    onComposerHeightChanged: (Int) -> Unit = {},
    /** 主输入卡片上边缘的实测窗口坐标：底部遮罩严格从这条线上沿开始，不再从卡片中间切。 */
    onComposerTopChanged: (Float) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var isFocused by remember { mutableStateOf(false) }
    var addMenuExpanded by remember { mutableStateOf(false) }
    var tfv by remember { mutableStateOf(TextFieldValue(input, TextRange(input.length))) }
    // 点附件缩略图/文件卡 → 预览弹层（图片全屏，文件给信息卡）
    var previewAttachment by remember { mutableStateOf<PendingComposerAttachment?>(null) }
    // 主输入卡片自身高度（仅用于稳定高度口径；live 逐帧高度只给回到底部箭头定位）。
    var composerHeightForPadding by remember { mutableIntStateOf(0) }
    // 运行中且有草稿时，点发送按钮展开「插话/排队/分叉发送/中断会话」四选菜单。
    var sendMenuExpanded by remember { mutableStateOf(false) }
    // 收起动画播放期间保持弹层挂载，动画结束后再卸载。
    var sendMenuMounted by remember { mutableStateOf(false) }
    val motion = LocalQuayMotion.current
    var sendGuardUntilMs by remember { mutableLongStateOf(0L) }
    fun armSendGuard() {
        sendGuardUntilMs = composerGuardUntil(SystemClock.uptimeMillis(), motion.sendGuardMs)
    }
    fun guardedSend(text: String, modeOverride: String?) {
        armSendGuard()
        onSendWithMode(text, modeOverride)
    }
    fun guardedFork(text: String) {
        armSendGuard()
        onSendFork(text)
    }
    fun guardedCancel() {
        // 发送后按钮会立刻切成停止；短窗内吞掉落在停止键上的第二次点击。
        if (!composerActionAllowed(SystemClock.uptimeMillis(), sendGuardUntilMs)) return
        onCancel()
    }
    if (tfv.text != input) {
        tfv = TextFieldValue(input, TextRange(input.length))
    }

    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val cardInteraction = remember { MutableInteractionSource() }
    val imeInsets = WindowInsets.ime
    val imeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val effectiveImeVisible = imeVisible && !ignoreIme

    var hadImeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(effectiveImeVisible) {
        if (effectiveImeVisible) {
            hadImeVisible = true
        } else if (hadImeVisible) {
            hadImeVisible = false
            focusManager.clearFocus()
        }
    }

    val hasAttachments = pendingAttachments.isNotEmpty()
    val hasUploading = pendingAttachments.any { it.status == AttachmentUploadStatus.UPLOADING }
    val hasFailed = pendingAttachments.any { it.status == AttachmentUploadStatus.ERROR }
    val hasReadyAttachment = pendingAttachments.any { it.status == AttachmentUploadStatus.READY }
    val hasText = input.isNotBlank()
    val canSend = (hasText || hasReadyAttachment) && !hasUploading && !hasFailed
    val runningWithDraft = isRunning && canSend
    val expanded = (isFocused && !ignoreIme) || hasText || hasAttachments || effectiveImeVisible
    val isLight = DshTheme.isLight
    // 草稿失效/附件上传中等情况导致按钮离开「展开菜单」态时，直接卸载弹层。
    LaunchedEffect(runningWithDraft) {
        if (!runningWithDraft) {
            sendMenuExpanded = false
            sendMenuMounted = false
        }
    }
    // 发送菜单 / + 功能弹层都不抢窗口焦点（键盘保持展开），返回键由这里负责收起当前弹层。
    BackHandler(enabled = sendMenuExpanded || addMenuExpanded) {
        if (sendMenuExpanded) sendMenuExpanded = false else addMenuExpanded = false
    }

    // `/` 斜杠触发识别与指令列表过滤
    val slashTrigger = remember(tfv.text, tfv.selection, isFocused, ignoreIme, addMenuExpanded) {
        if (ignoreIme || addMenuExpanded || !isFocused) null
        else detectSlashTrigger(tfv.text, tfv.selection.end)
    }
    val slashEntries = remember(slashTrigger, slashCommands, slashSkills) {
        if (slashTrigger == null) emptyList()
        else buildSlashMenuEntries(slashCommands, slashSkills, slashTrigger.query, slashTrigger.isLeading)
    }

    // 群聊 @提及抽屉：仅候选非空、聚焦、无斜杠/加号菜单时识别；与 `/` 互斥避免两个浮层打架。
    val mentionTrigger = remember(tfv.text, tfv.selection, isFocused, ignoreIme, addMenuExpanded, slashTrigger, mentionCandidates) {
        if (ignoreIme || addMenuExpanded || slashTrigger != null || !isFocused || mentionCandidates.isEmpty()) null
        else detectMentionTrigger(tfv.text, tfv.selection.end)
    }
    val mentionEntries = remember(mentionTrigger, mentionCandidates) {
        if (mentionTrigger == null) emptyList()
        else {
            val q = mentionTrigger.query.trim()
            if (q.isEmpty()) mentionCandidates
            else mentionCandidates.filter { it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) }
        }
    }

    // 浮层每次打开都让上层刷新一次目录（命令 + skills，1.2s 节流）：
    // 刚 /skills import 进来的 skill、刚启用的插件命令无需重连就能出现在这里。
    val slashMenuOpen = slashTrigger != null
    LaunchedEffect(slashMenuOpen) {
        if (slashMenuOpen) onSlashMenuOpen()
    }

    fun replaceSlashTrigger(replacement: String) {
        val trig = slashTrigger ?: return
        val before = tfv.text.substring(0, trig.start)
        val after = tfv.text.substring(trig.end)
        val nextText = before + replacement + after
        val nextCaret = (before.length + replacement.length).coerceIn(0, nextText.length)
        tfv = TextFieldValue(nextText, TextRange(nextCaret))
        onInputChange(nextText)
    }

    fun replaceMentionTrigger(name: String) {
        val trig = mentionTrigger ?: return
        val result = applyMentionReplacement(tfv.text, trig, name)
        tfv = TextFieldValue(result.text, TextRange(result.caret))
        onInputChange(result.text)
    }

    // 弹簧动画参数
    val dpSpec = remember { tween<androidx.compose.ui.unit.Dp>(SpringDurationMs, easing = SpringEase) }
    val floatSpec = remember { tween<Float>(SpringDurationMs, easing = SpringEase) }
    val colorSpec = remember { tween<Color>(220, easing = SpringEase) }

    val textStartPadding by animateDpAsState(if (expanded) 16.dp else 52.dp, dpSpec, label = "textStart")
    val textEndPadding by animateDpAsState(if (expanded) 16.dp else 52.dp, dpSpec, label = "textEnd")
    val textTopPadding by animateDpAsState(if (expanded) 10.dp else 10.dp, dpSpec, label = "textTop")
    val textBottomPadding by animateDpAsState(if (expanded) 54.dp else 10.dp, dpSpec, label = "textBottom")

    val expandProgress by animateFloatAsState(if (expanded) 1f else 0f, floatSpec, label = "expandProgress")

    val micBgColorState = animateColorAsState(
        targetValue = when {
            expanded -> Color.Transparent
            isLight -> Color(0xFFDCE6FB)
            else -> Color(0xFF233354)
        },
        animationSpec = colorSpec,
        label = "micBg",
    )
    val micIconColor = when {
        expanded -> TextGray
        isLight -> Color(0xFF1F2329)
        else -> Color(0xFFDCE6FB)
    }

    val sendBgColorState = animateColorAsState(
        targetValue = when {
            canSend && isLight -> Color(0xFFBCD9FF)
            canSend && !isLight -> Color(0xFF2E4A75)
            isLight -> Color(0xFFE3E8F0)
            else -> ChipBg
        },
        animationSpec = colorSpec,
        label = "sendBg",
    )
    val sendIconColor = when {
        canSend && isLight -> Color(0xFF123E7C)
        canSend && !isLight -> Color(0xFFBCD9FF)
        isLight -> Color(0xFF9AA6BA)
        else -> Color(0xFF7A8496)
    }

    val cardShape = remember { RoundedCornerShape(30.dp) }
    val cardBorderColor = if (isLight) {
        Color.Black.copy(alpha = 0.05f)
    } else {
        BorderLight
    }
    val shadowColor = if (isLight) Color(0xFF0F172A).copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.35f)
    val placeholderColor = if (isLight) Color(0xFF9CA3AF) else Color(0xFF6E7685)
    val cursorColor = if (isLight) Color(0xFF2563EB) else LinkBlue

    val pillBg = if (isLight) Color(0xFFF5F7FA) else ChipBg
    val pillBorder = if (isLight) Color.Black.copy(alpha = 0.04f) else BorderLight.copy(alpha = 0.7f)
    val pillTextColor = if (isLight) Color(0xFF374151) else TextWhite
    val pillIconTint = if (isLight) Color(0xFF2563EB) else LinkBlue

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 锚定在输入卡片上方的 `/` 斜杠指令菜单
        SlashCommandPopup(
            visible = slashTrigger != null,
            entries = slashEntries,
            isLight = isLight,
            onSelect = { item ->
                if (item.kind == SlashEntryKind.SKILL) {
                    // 官方 ui-skill `onPick` 返回 `{ text: '/名称 ' }`：技能不执行指令，
                    // 而是把引用填进输入框，发送时作为普通消息（服务端注入 skill 正文）。
                    replaceSlashTrigger("/${item.name} ")
                    focusRequester.requestFocus()
                } else when (item.name) {
                    "file" -> {
                        replaceSlashTrigger("")
                        onPickFile()
                    }
                    "model" -> {
                        replaceSlashTrigger("")
                        onModelClick()
                    }
                    "permission" -> {
                        replaceSlashTrigger("")
                        onPermissionClick()
                    }
                    "feedback" -> {
                        replaceSlashTrigger("")
                        onOpenFeedback()
                    }
                    "compact" -> {
                        replaceSlashTrigger("")
                        onExecuteSlashCommand("/compact")
                    }
                    "export" -> {
                        replaceSlashTrigger("")
                        onExecuteSlashCommand("/export")
                    }
                    else -> {
                        if (item.inputHint != null) {
                            val token = if (item.zhToken.isNotBlank() && item.zhToken != item.name) item.zhToken else item.name
                            replaceSlashTrigger("/$token ")
                            focusRequester.requestFocus()
                        } else {
                            replaceSlashTrigger("")
                            onExecuteSlashCommand("/${item.name}")
                        }
                    }
                }
            },
        )

        // 群聊 @提及抽屉：锚定在输入卡片上方、向上展开，显示该群所有 BOT；点选填 @名字 到输入框。
        MentionMemberPopup(
            visible = mentionTrigger != null,
            entries = mentionEntries,
            isLight = isLight,
            onSelect = { member ->
                replaceMentionTrigger(member.name)
                focusRequester.requestFocus()
            },
        )

        // 卡片区常驻预留 50dp：无卡时也留空位；有卡时至少这块空位，展开时按实际上报高度增长。
        var dockAreaHeightPx by remember { mutableIntStateOf(0) }
        val reservedPx = with(LocalDensity.current) { DockCardReservedHeightDp.roundToPx() }
        val stableHeightPx = inputStackHeightPx(
            composerPx = composerHeightForPadding,
            dockAreaPx = dockAreaHeightPx,
            reservedPx = reservedPx,
        )
        LaunchedEffect(stableHeightPx) { onCardHeightChanged(stableHeightPx) }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 专用状态胶囊区：进程 / 排队 / 计划 / 目标模式（内联向上展开，无 Popup）。
            DockStackArea(
                runningCommands = runningCommands,
                queuedItems = queuedItems,
                todos = todos,
                planMode = planMode,
                goal = goal,
                isLight = isLight,
                onInterruptCommand = onInterruptCommand,
                onRecallQueuedItem = { item ->
                    val merged = mergeRecalledQueueText(input, item.text)
                    onRemoveQueuedItem(item.id)
                    tfv = TextFieldValue(merged, TextRange(merged.length))
                    onInputChange(merged)
                    focusRequester.requestFocus()
                    keyboardController?.show()
                },
                onSteerQueuedItem = onSteerQueuedItem,
                onRemoveQueuedItem = onRemoveQueuedItem,
                onSteerAllQueued = onSteerAllQueued,
                onExecuteSlashCommand = onExecuteSlashCommand,
                onFillInput = { text ->
                    tfv = TextFieldValue(text, TextRange(text.length))
                    onInputChange(text)
                    focusRequester.requestFocus()
                    keyboardController?.show()
                },
                onHeightChange = { dockAreaHeightPx = it },
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged {
                        composerHeightForPadding = it.height
                        onComposerHeightChanged(it.height)
                    }
                    .onGloballyPositioned { onComposerTopChanged(it.positionInRoot().y) }
                    .shadow(
                        elevation = if (isLight) 4.dp else 0.dp,
                        shape = cardShape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor,
                    )
                    .clip(cardShape)
                    .background(SurfaceWhite)
                    .border(1.dp, cardBorderColor, cardShape)
                    .clickable(
                        interactionSource = cardInteraction,
                        indication = null,
                        onClick = { focusRequester.requestFocus() },
                    ),
            ) {
                // 0. 待发送图片/文件附件预览条
                AnimatedVisibility(
                    visible = hasAttachments,
                    enter = expandVertically(tween(200, easing = SpringEase)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180, easing = SpringEase)) + fadeOut(tween(140)),
                ) {
                    PendingAttachmentsRail(
                        attachments = pendingAttachments,
                        isLight = isLight,
                        onRemove = onRemoveAttachment,
                        onRetry = onRetryAttachment,
                        onPreview = { att ->
                            // 预览是全屏层：先收键盘，避免输入法把预览顶成半屏。
                            focusManager.clearFocus()
                            previewAttachment = att
                        },
                    )
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    // 1. 文本输入区域
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = textStartPadding,
                                end = textEndPadding,
                                top = textTopPadding,
                                bottom = textBottomPadding,
                            ),
                        contentAlignment = if (expanded) Alignment.TopStart else Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = tfv,
                            onValueChange = { next ->
                                tfv = next
                                if (next.text != input) onInputChange(next.text)
                            },
                            cursorBrush = SolidColor(cursorColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .heightIn(
                                    min = if (expanded) 72.dp else 32.dp,
                                    max = if (expanded) 132.dp else 32.dp,
                                )
                                .onFocusChanged { isFocused = it.isFocused }
                                .padding(vertical = 5.dp),
                            singleLine = !expanded,
                            maxLines = if (expanded) 5 else 1,
                            keyboardOptions = KeyboardOptions(
                                imeAction = if (canSend) ImeAction.Send else ImeAction.Default,
                            ),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (canSend) {
                                        guardedSend(input.trim(), if (isRunning) promptMode else null)
                                    }
                                },
                            ),
                            textStyle = TextStyle(
                                color = TextWhite,
                                fontSize = 15.5.sp,
                                lineHeight = 22.sp,
                                fontFamily = DshTheme.fontFamily,
                            ),
                            decorationBox = { inner ->
                                Box(
                                    contentAlignment = if (expanded) Alignment.TopStart else Alignment.CenterStart,
                                ) {
                                    if (tfv.text.isEmpty()) {
                                        Text(
                                            text = when {
                                                isRunning && hasAttachments ->
                                                    if (promptMode == "steer") "补充说明，将立即插话…" else "补充说明，将加入排队…"
                                                isRunning ->
                                                    if (promptMode == "steer") "AI 回复中，输入将立即插话…" else "AI 回复中，输入将加入排队…"
                                                hasAttachments -> "补充说明，或直接发送…"
                                                else -> "发消息…（输入 / 使用指令）"
                                            },
                                            color = placeholderColor,
                                            fontSize = 15.5.sp,
                                            lineHeight = 22.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    }

                    // 2. 左下角锚点：+ 按钮 + 模型选择胶囊 + （无输入内容时的）排队/插话默认模式切换胶囊
                    // 折叠态：整行 CenterStart 居中 —— `+` 上下留白由布局保证（各 8dp），
                    // 不再依赖「行高 40dp + bottom 8dp」的心算，行里加任何东西都不会再把加号顶偏。
                    // 展开态：底部锚定 + 8dp 底边距，和右下角发送/停止同一水平线。
                    val clusterAlignment = if (expanded) Alignment.BottomStart else Alignment.CenterStart
                    val rightReserveDp = if (isRunning && canSend && expanded) 172.dp else 104.dp
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .align(clusterAlignment)
                            .padding(start = ComposerCircleButtonEdgeInset, end = rightReserveDp)
                            .padding(bottom = if (expanded) ComposerCircleButtonInset else 0.dp),
                    ) {
                        AddButton(
                            modelName = modelName,
                            permissionLabel = permissionLabel,
                            permissionValue = permissionValue,
                            permissionOptions = permissionOptions,
                            onModelClick = onModelClick,
                            onSelectPermission = onSelectPermission,
                            onPickAlbum = onPickAlbum,
                            onTakePhoto = onTakePhoto,
                            onPickFile = onPickFile,
                            menuExpanded = addMenuExpanded,
                            onMenuExpandedChange = { addMenuExpanded = it },
                            isLight = isLight,
                        )

                        // 参考展开样式：无底色模型名文本，点击打开模型选择
                        // 行高与圆按钮同高：整行高度 = 36dp，`+` 就是这一行的高度，
                        // 展开态「行底 8dp 边距」= 圆按钮底边 8dp，绝不会多出 2dp 悬空。
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(ComposerCircleButtonSize)
                                .graphicsLayer {
                                    val p = expandProgress
                                    alpha = p
                                    val scale = 0.84f + 0.16f * p
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = (-10).dp.toPx() * (1f - p)
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                }
                                .clip(RoundedCornerShape(12.dp))
                                .then(if (expanded) Modifier.clickable(onClick = onModelClick) else Modifier),
                        ) {
                            val selectedModelBrand = remember(modelName) {
                                detectModelBrandFromText(modelName)
                            }
                            if (selectedModelBrand != null) {
                                ModelBrandBadge(
                                    brand = selectedModelBrand,
                                    badgeSize = 24.dp,
                                    light = isLight,
                                )
                            }
                            Text(
                                text = modelName,
                                color = if (isLight) Color(0xFF5B6472) else TextGray,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 150.dp),
                            )
                        }

                    }

                    // 3. 右下角副槽位：
                    //   - 运行中 + 有草稿 → 直接保留可点击的 StopButton（不再藏进菜单，也不被占位麦克风挤掉）
                    //   - 其它展开/空闲态 → 麦克风按钮
                    when (resolveComposerSecondarySlot(isRunning = isRunning, expanded = expanded, runningWithDraft = runningWithDraft)) {
                        ComposerSecondarySlot.STOP -> {
                            StopButton(
                                onCancel = { guardedCancel() },
                                isLight = isLight,
                                modifier = Modifier
                                    .align(if (expanded) Alignment.BottomEnd else Alignment.CenterEnd)
                                    .padding(end = 62.dp)
                                    .padding(bottom = if (expanded) ComposerCircleButtonInset else 0.dp),
                            )
                        }
                        ComposerSecondarySlot.MIC -> {
                            ComposerIconButton(
                                onClick = {},
                                modifier = Modifier
                                    .align(if (expanded) Alignment.BottomEnd else Alignment.CenterEnd)
                                    .padding(end = ComposerCircleButtonEdgeInset)
                                    .padding(bottom = if (expanded) ComposerCircleButtonInset else 0.dp)
                                    .size(ComposerCircleButtonSize)
                                    .graphicsLayer {
                                        translationX = (-50).dp.toPx() * expandProgress
                                    }
                                    .clip(CircleShape)
                                    .then(
                                        if (!expanded) Modifier.drawBehind { drawCircle(micBgColorState.value) }
                                        else Modifier,
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Mic,
                                    contentDescription = "语音",
                                    tint = micIconColor,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        ComposerSecondarySlot.NONE -> Unit
                    }

                    // 4. 右下角锚点 B：发送按钮状态机
                    //   - 运行中 + 无内容 → 中断按钮
                    //   - 运行中 + 有内容 → 点按展开四选菜单（插话/排队/分叉发送/中断会话），同时左侧保留直达停止按钮
                    //   - 空闲 + 有内容 → 直接发送
                    val runningEmpty = isRunning && !hasText && !hasAttachments
                    when {
                        (!expanded && isRunning) || runningEmpty -> {
                            StopButton(
                                onCancel = { guardedCancel() },
                                isLight = isLight,
                                modifier = Modifier
                                    .align(if (expanded) Alignment.BottomEnd else Alignment.CenterEnd)
                                    .padding(end = if (expanded) 12.dp else ComposerCircleButtonEdgeInset)
                                    .then(if (expanded) Modifier.padding(bottom = ComposerCircleButtonInset) else Modifier),
                            )
                        }
                        runningWithDraft -> {
                            val menuInteraction = remember { MutableInteractionSource() }
                            ComposerIconButton(
                                onClick = {
                                    resolveSendMenuToggle(sendMenuExpanded, sendMenuMounted)?.let { next ->
                                        sendMenuExpanded = next
                                        if (next) sendMenuMounted = true
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 12.dp, bottom = ComposerCircleButtonInset)
                                    .size(ComposerCircleButtonSize)
                                    .clip(CircleShape)
                                    .drawBehind { drawCircle(sendBgColorState.value) }
                                    .capsulePress(menuInteraction, scaleDown = 0.9f),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowUpward,
                                    contentDescription = "展开发送选项",
                                    tint = sendIconColor,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        else -> {
                            ComposerIconButton(
                                onClick = { if (canSend && expanded) guardedSend(input.trim(), null) },
                                enabled = canSend && expanded,
                                modifier = Modifier
                                    .align(if (expanded) Alignment.BottomEnd else Alignment.CenterEnd)
                                    .padding(end = if (expanded) 12.dp else ComposerCircleButtonEdgeInset)
                                    .padding(bottom = if (expanded) ComposerCircleButtonInset else 0.dp)
                                    .size(ComposerCircleButtonSize)
                                    .graphicsLayer {
                                        val p = expandProgress
                                        alpha = p
                                        val sc = 0.5f + 0.5f * p
                                        scaleX = sc
                                        scaleY = sc
                                    }
                                    .clip(CircleShape)
                                    .drawBehind { drawCircle(sendBgColorState.value) },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowUpward,
                                    contentDescription = "发送",
                                    tint = sendIconColor,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // 四选发送菜单：玻璃卡片紧贴发送按钮正上方 8dp，右下角原点弹出。
                    if (sendMenuMounted) {
                        if (sendMenuExpanded) {
                            androidx.compose.ui.window.Popup(
                                popupPositionProvider = AddMenuScrimPositionProvider,
                                onDismissRequest = { sendMenuExpanded = false },
                                properties = PopupProperties(
                                    focusable = false,
                                    dismissOnClickOutside = false,
                                    usePlatformDefaultWidth = false,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            detectTapGestures { sendMenuExpanded = false }
                                        },
                                )
                            }
                        }
                        val menuProvider = rememberSendMenuProvider(gapDp = 8.dp)
                        androidx.compose.ui.window.Popup(
                            popupPositionProvider = menuProvider,
                            onDismissRequest = { sendMenuExpanded = false },
                            // 不抢焦点：展开卡片时输入框保持聚焦、软键盘不收起；
                            // 点外部由上方透明遮罩统一拦截收起，避免同一次抬手穿透重开。
                            properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
                        ) {
                            val collapseKeyboard = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            }
                            SendModeMenu(
                                open = sendMenuExpanded,
                                isLight = isLight,
                                activeMode = promptMode,
                                onDismissed = { sendMenuMounted = false },
                                onSteer = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    guardedSend(input.trim(), "steer")
                                },
                                onQueue = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    guardedSend(input.trim(), "queue")
                                },
                                onFork = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    guardedFork(input.trim())
                                },
                                onStop = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    onCancel()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // 待发送附件预览：未点发送也能直接打开，样式与已发送图片完全同一套（左上关闭 / 右上下载）。
    previewAttachment?.let { att ->
        AttachmentPreviewDialog(
            payload = att.toPreviewPayload(),
            onDismiss = { previewAttachment = null },
            onOpenExternal = if (att.isImage) null else ({ onOpenAttachmentExternal(att.id) }),
        )
    }
}

@Composable
private fun PendingAttachmentsRail(
    attachments: List<PendingComposerAttachment>,
    isLight: Boolean,
    onRemove: (String) -> Unit,
    onRetry: (String) -> Unit,
    onPreview: (PendingComposerAttachment) -> Unit = {},
) {
    val border = if (isLight) Color(0xFFE3E6ED) else BorderLight
    val fileBg = if (isLight) Color(0xFFF3F5F8) else ChipBg
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp),
    ) {
        attachments.forEach { att ->
            Box(modifier = Modifier.padding(top = 4.dp, end = 4.dp)) {
                if (att.isImage && att.previewBytes != null) {
                    val bmp by produceState<android.graphics.Bitmap?>(null, att.id, att.previewBytes) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val opts = BitmapFactory.Options().apply { inSampleSize = 3 }
                                BitmapFactory.decodeByteArray(att.previewBytes, 0, att.previewBytes.size, opts)
                            }.getOrNull()
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(fileBg)
                            .border(1.dp, border, RoundedCornerShape(12.dp))
                            .clickable(
                                enabled = att.previewBytes != null && att.status != AttachmentUploadStatus.ERROR,
                            ) { onPreview(att) },
                    ) {
                        val b = bmp
                        if (b != null) {
                            Image(
                                bitmap = b.asImageBitmap(),
                                contentDescription = att.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize(),
                            )
                        } else {
                            ComposerSvgIcon(ComposerSvgGlyph.ALBUM, tint = TextGray, size = 20.dp)
                        }
                    }
                } else {
                    val isErr = att.status == AttachmentUploadStatus.ERROR
                    val isBusy = att.status == AttachmentUploadStatus.UPLOADING
                    val badgeGlyph = if (DshDeliverables.extensionOf(att.name) in setOf("kt", "java", "ts", "js", "py", "json", "md", "txt", "xml")) {
                        ComposerSvgGlyph.FILE_CODE
                    } else ComposerSvgGlyph.FILE_DOC
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isErr) Color(0xFFEF4444).copy(alpha = 0.12f) else fileBg,
                        border = BorderStroke(1.dp, if (isErr) Color(0xFFEF4444).copy(alpha = 0.45f) else border),
                        modifier = Modifier
                            .height(56.dp)
                            .widthIn(min = 138.dp, max = 216.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (isErr) Modifier.clickable { onRetry(att.id) }
                                else Modifier.clickable { onPreview(att) },
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(LinkBlue.copy(alpha = 0.14f)),
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = LinkBlue)
                                } else {
                                    ComposerSvgIcon(badgeGlyph, tint = if (isErr) Color(0xFFEF4444) else LinkBlue, size = 16.dp)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = att.name,
                                    color = TextWhite,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when (att.status) {
                                        AttachmentUploadStatus.UPLOADING -> "正在上传…"
                                        AttachmentUploadStatus.ERROR -> "上传失败 · 点击重试"
                                        AttachmentUploadStatus.READY -> formatFileBytes(att.sizeBytes)
                                    },
                                    color = if (isErr) Color(0xFFEF4444) else TextGray,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // 移除角标
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (isLight) Color(0xFF1F2329) else Color(0xFF3A3F4B))
                        .clickable { onRemove(att.id) },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "移除附件",
                        tint = Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
    }
}

private fun formatFileBytes(bytes: Long): String = when {
    bytes < 1024L -> "${bytes} B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun StopButton(
    onCancel: () -> Unit,
    isLight: Boolean,
    modifier: Modifier = Modifier,
) {
    val bg = if (isLight) Color(0xFF1F2329) else Color(0xFFECEEF4)
    val tint = if (isLight) Color.White else BgBlack
    val stopInteraction = remember { MutableInteractionSource() }
    ComposerIconButton(
        onClick = onCancel,
        interactionSource = stopInteraction,
        modifier = modifier
            .size(ComposerCircleButtonSize)
            .clip(CircleShape)
            .background(bg)
            .capsulePress(stopInteraction, scaleDown = 0.92f),
    ) {
        Icon(Icons.Filled.Stop, contentDescription = "停止", tint = tint, modifier = Modifier.size(18.dp))
    }
}

// ---- 发送菜单动效：右下角原点弹性展开 + 菜单项逐项淡入（间隔 25ms）----
private const val SendMenuOpenMs = 280
private const val SendMenuFadeMs = 240
private const val SendMenuExitMs = 160
private const val SendMenuItemMs = 320
private val SendMenuSpringEase = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)
private val SendMenuFadeEase = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)
private val SendMenuItemEase = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val SendMenuItemDelayMs = intArrayOf(30, 55, 80, 105)

/**
 * 发送菜单玻璃卡片（深色 iOS 风格）：
 * - 深炭半透明渐变底 + 极细高光描边 + 顶部内发光 + 多层扩散投影；
 * - 从右下角（按钮一侧）以弹性曲线缩放展开，菜单项由下至上逐项淡入。
 */
@Composable
private fun SendModeMenu(
    open: Boolean,
    isLight: Boolean,
    activeMode: String?,
    onDismissed: () -> Unit,
    onSteer: () -> Unit,
    onQueue: () -> Unit,
    onFork: () -> Unit,
    onStop: () -> Unit,
) {
    val panelAnim = remember { Animatable(0f) }
    val fadeAnim = remember { Animatable(0f) }
    val itemAnims = remember { List(SendMenuItemDelayMs.size) { Animatable(0f) } }
    var panelHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(open) {
        if (open) {
            panelAnim.snapTo(0f)
            fadeAnim.snapTo(0f)
            itemAnims.forEach { it.snapTo(0f) }
            launch { panelAnim.animateTo(1f, tween(SendMenuOpenMs, easing = SendMenuSpringEase)) }
            launch { fadeAnim.animateTo(1f, tween(SendMenuFadeMs, easing = SendMenuFadeEase)) }
            itemAnims.forEachIndexed { index, anim ->
                launch {
                    delay(SendMenuItemDelayMs[index].toLong())
                    anim.animateTo(1f, tween(SendMenuItemMs, easing = SendMenuItemEase))
                }
            }
        } else {
            coroutineScope {
                launch { fadeAnim.animateTo(0f, tween(SendMenuExitMs, easing = SendMenuFadeEase)) }
                launch { panelAnim.animateTo(0f, tween(SendMenuExitMs, easing = SendMenuFadeEase)) }
            }
            onDismissed()
        }
    }

    val density = LocalDensity.current
    val cardWidthPx = with(density) { SendMenuCardWidth.toPx() }
    val cardShape = RoundedCornerShape(PopoverCardRadius)
    val glass = rememberGlassPopoverBrushes(isLight, cardWidthPx)
    val dividerColor = glass.divider

    Column(
        modifier = Modifier
            .width(SendMenuCardWidth + PopoverShadowSide * 2)
            .graphicsLayer {
                val p = panelAnim.value
                val sc = 0.6f + 0.4f * p
                val w = size.width.coerceAtLeast(1f)
                val h = size.height.coerceAtLeast(1f)
                // 原点在卡片本体右下角（面板底边与右缘的交点）。
                transformOrigin = TransformOrigin(
                    ((PopoverShadowSide.toPx() + cardWidthPx) / w).coerceIn(0f, 1f),
                    ((PopoverShadowSide.toPx() + panelHeightPx.toFloat()) / h).coerceIn(0f, 1f),
                )
                scaleX = sc
                scaleY = sc
                translationY = 20.dp.toPx() * (1f - p)
                alpha = fadeAnim.value.coerceIn(0f, 1f)
            }
            .drawBehind { drawGlassPopoverShadow(isLight, panelHeightPx, SendMenuCardWidth) }
            .drawWithContent {
                drawContent()
                if (panelHeightPx > 0) {
                    drawGlassPopoverArrow(isLight, panelHeightPx, SendMenuCardWidth, arrowAtStart = false)
                }
            },
    ) {
        Spacer(Modifier.height(PopoverShadowSide))
        Box(
            modifier = Modifier
                .padding(horizontal = PopoverShadowSide)
                .width(SendMenuCardWidth)
                .onSizeChanged { panelHeightPx = it.height }
                .glassPopoverSurface(isLight, cardShape, glass),
        ) {
            Column(modifier = Modifier.padding(8.dp)) {
                SendModeMenuItem(
                    glyph = ComposerSvgGlyph.SEND_STEER,
                    label = "插话",
                    isLight = isLight,
                    isActive = activeMode == "steer",
                    progress = { itemAnims[0].value },
                    onClick = onSteer,
                )
                SendModeMenuItem(
                    glyph = ComposerSvgGlyph.SEND_QUEUE,
                    label = "排队",
                    isLight = isLight,
                    isActive = activeMode != "steer",
                    progress = { itemAnims[1].value },
                    onClick = onQueue,
                )
                SendModeMenuItem(
                    glyph = ComposerSvgGlyph.SEND_FORK,
                    label = "分叉发送",
                    isLight = isLight,
                    isActive = false,
                    progress = { itemAnims[2].value },
                    onClick = onFork,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .height(1.dp)
                        .background(dividerColor),
                )
                SendModeMenuItem(
                    glyph = ComposerSvgGlyph.SEND_STOP,
                    label = "中断会话",
                    isLight = isLight,
                    isDanger = true,
                    progress = { itemAnims[3].value },
                    onClick = onStop,
                )
            }
        }
        Spacer(Modifier.height(PopoverArrowHeight + PopoverShadowBottom))
    }
}

/** 发送菜单中的一项：1.5px 描边图标 + 14sp Medium 文字，按下/当前模式有浅色胶囊高亮。 */
@Composable
private fun SendModeMenuItem(
    glyph: ComposerSvgGlyph,
    label: String,
    isLight: Boolean,
    progress: () -> Float,
    onClick: () -> Unit,
    isActive: Boolean = false,
    isDanger: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(10.dp)
    val highlight = when {
        isDanger && pressed -> Color(0xFFFF6B6B).copy(alpha = 0.12f)
        pressed -> if (isLight) Color(0xFF1F2937).copy(alpha = 0.06f) else Color.White.copy(alpha = 0.08f)
        isActive -> if (isLight) Color(0xFF1F2937).copy(alpha = 0.05f) else Color.White.copy(alpha = 0.08f)
        else -> Color.Transparent
    }
    val bg by animateColorAsState(highlight, tween(150), label = "sendMenuItemBg")
    val textColor = when {
        isDanger -> if (isLight) Color(0xFFD93A40) else Color(0xFFFF6B6B)
        isLight -> Color(0xFF1F2937)
        else -> Color.White
    }
    val iconTint = when {
        isDanger -> if (isLight) Color(0xFFD93A40) else Color(0xFFFF5E5E)
        isLight -> Color(0xFF3D4655)
        else -> Color(0xFFE8EBF2).copy(alpha = 0.86f)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .graphicsLayer {
                val p = progress().coerceIn(0f, 1f)
                alpha = p
                translationY = 8.dp.toPx() * (1f - p)
            }
            .clip(shape)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .capsulePress(interaction, scaleDown = 0.97f)
            .padding(horizontal = 12.dp),
    ) {
        ComposerSvgIcon(glyph, tint = iconTint, size = 20.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 20.sp,
            maxLines = 1,
        )
    }
}

/** 玻璃弹层的画笔集合（深色：深炭半透明渐变；浅色：白玻璃）。 */
private data class GlassPopoverBrushes(
    val card: Brush,
    val tint: Brush,
    val border: Brush,
    val divider: Color,
)

@Composable
private fun rememberGlassPopoverBrushes(isLight: Boolean, widthPx: Float): GlassPopoverBrushes =
    remember(isLight, widthPx) {
        val card = if (isLight) {
            Brush.linearGradient(
                colors = listOf(PopoverGlassLightTop, PopoverGlassLightBottom),
                start = Offset.Zero,
                end = Offset(widthPx, widthPx * 1.4f),
            )
        } else {
            Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color(0xF2272B36),
                    0.5f to Color(0xEE1D2029),
                    1f to PopoverGlassDarkBottom,
                ),
                start = Offset.Zero,
                end = Offset(widthPx, widthPx * 1.4f),
            )
        }
        val tint = if (isLight) {
            Brush.verticalGradient(listOf(Color(0x0AFFFFFF), Color(0x00FFFFFF), Color(0x08000000)))
        } else {
            Brush.verticalGradient(listOf(Color(0x14FFFFFF), Color(0x00FFFFFF), Color(0x0A7CB7FF)))
        }
        val border: Brush = if (isLight) {
            SolidColor(Color(0xFFE4E7EC))
        } else {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.18f),
                    Color.White.copy(alpha = 0.10f),
                    Color.White.copy(alpha = 0.06f),
                ),
            )
        }
        GlassPopoverBrushes(
            card = card,
            tint = tint,
            border = border,
            divider = if (isLight) Color(0x12000000) else Color.White.copy(alpha = 0.06f),
        )
    }

/** 玻璃卡片本体：圆角裁切 + 渐变底 + 色偏渐变 + 高光描边 + 顶部内发光细线。 */
private fun Modifier.glassPopoverSurface(
    isLight: Boolean,
    shape: Shape,
    brushes: GlassPopoverBrushes,
): Modifier = this
    .clip(shape)
    .background(brushes.card, shape)
    .background(brushes.tint, shape)
    .border(1.dp, brushes.border, shape)
    .drawWithContent {
        drawContent()
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = if (isLight) 0.55f else 0.16f),
                    Color.Transparent,
                ),
            ),
            start = Offset(18.dp.toPx(), 1.2.dp.toPx()),
            end = Offset((size.width - 18.dp.toPx()).coerceAtLeast(18.dp.toPx()), 1.2.dp.toPx()),
            strokeWidth = 1.dp.toPx(),
        )
    }

/** 多层扩散投影（不依赖硬件模糊）：远层大范围 + 近层贴边，叠加出柔和落影。 */
private fun DrawScope.drawGlassPopoverShadow(
    isLight: Boolean,
    panelHeightPx: Int,
    cardWidth: Dp,
) {
    if (panelHeightPx <= 0) return
    val side = PopoverShadowSide.toPx()
    val cardW = cardWidth.toPx()
    val cardH = panelHeightPx.toFloat()
    val radius = PopoverCardRadius.toPx()
    val layerAlpha = if (isLight) 0.020f else 0.032f
    val farSpread = 13.dp.toPx()
    for (i in 12 downTo 1) {
        val f = i / 12f
        val spread = farSpread * f
        drawRoundRect(
            color = Color.Black.copy(alpha = layerAlpha),
            topLeft = Offset(side - spread, side - spread + 6.dp.toPx()),
            size = Size(cardW + spread * 2, cardH + spread * 2),
            cornerRadius = CornerRadius(radius + spread * 0.5f),
        )
    }
    val nearSpread = 5.dp.toPx()
    for (i in 5 downTo 1) {
        val f = i / 5f
        val spread = nearSpread * f
        drawRoundRect(
            color = Color.Black.copy(alpha = layerAlpha * 1.1f),
            topLeft = Offset(side - spread, side - spread + 3.dp.toPx()),
            size = Size(cardW + spread * 2, cardH + spread * 2),
            cornerRadius = CornerRadius(radius + spread * 0.3f),
        )
    }
}

/** 指向锚点按钮的小三角箭头：底色接卡片底部，两侧描边与卡片边框同色；靠左或靠右定位。 */
private fun DrawScope.drawGlassPopoverArrow(
    isLight: Boolean,
    panelHeightPx: Int,
    cardWidth: Dp,
    arrowAtStart: Boolean,
) {
    val side = PopoverShadowSide.toPx()
    val cardLeft = side
    val cardRight = side + cardWidth.toPx()
    val cardBottom = side + panelHeightPx.toFloat()
    val cx = if (arrowAtStart) {
        cardLeft + PopoverArrowOffset.toPx()
    } else {
        cardRight - PopoverArrowOffset.toPx()
    }
    val half = 6.dp.toPx()
    val h = PopoverArrowHeight.toPx()
    val fill = if (isLight) PopoverGlassLightBottom else PopoverGlassDarkBottom
    val baseY = cardBottom - 1.5.dp.toPx()
    drawPath(
        path = Path().apply {
            moveTo(cx - half, baseY)
            lineTo(cx + half, baseY)
            lineTo(cx, cardBottom + h)
            close()
        },
        color = fill,
    )
    val edge = if (isLight) Color(0xFFE4E7EC) else Color.White.copy(alpha = 0.10f)
    drawPath(
        path = Path().apply {
            moveTo(cx - half, cardBottom)
            lineTo(cx, cardBottom + h)
            lineTo(cx + half, cardBottom)
        },
        color = edge,
        style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

/** 玻璃版 `+` 功能弹层：与发送菜单同款圆角、投影留边与箭头几何。 */
private val AddMenuCardWidth = 276.dp
private val AddMenuItemDelayMs = intArrayOf(30, 55, 80, 105, 130)

/** 透明遮罩铺满整屏，确保弹层打开时外部点击只负责收起，不会穿透到 `+` 按钮再触发一次展开。 */
private object AddMenuScrimPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset.Zero
}

/** 底部输入栏右侧副槽位（发送按钮左侧）：运行中有草稿时保留直达停止按钮。 */
internal enum class ComposerSecondarySlot { NONE, MIC, STOP }

internal fun resolveComposerSecondarySlot(
    isRunning: Boolean,
    expanded: Boolean,
    runningWithDraft: Boolean,
): ComposerSecondarySlot = when {
    runningWithDraft -> ComposerSecondarySlot.STOP
    expanded || !isRunning -> ComposerSecondarySlot.MIC
    else -> ComposerSecondarySlot.NONE
}

/** 发送选项菜单点击后的目标展开态；返回 null 表示正在收起卸载期间忽略本次点击。 */
internal fun resolveSendMenuToggle(menuExpanded: Boolean, menuMounted: Boolean): Boolean? = when {
    menuExpanded -> false
    menuMounted -> null
    else -> true
}

/**
 * `+` 按钮点击后的目标展开态；返回 null 表示忽略这次点击。
 *
 * 兜底处理非聚焦弹层在部分机型上仍可能把同一次抬手补发成 `+` 点击的情况：
 * 收起动画尚未卸载期间忽略这次点击，避免刚收起又被展开。
 */
internal fun resolveAddMenuToggle(menuExpanded: Boolean, menuMounted: Boolean): Boolean? = when {
    menuExpanded -> false
    menuMounted -> null
    else -> true
}

@Composable
private fun rememberAddMenuProvider(gapDp: Dp): PopupPositionProvider {
    val density = LocalDensity.current
    val gapPx = with(density) { gapDp.roundToPx() }
    val shadowSidePx = with(density) { PopoverShadowSide.roundToPx() }
    val shadowBottomPx = with(density) { PopoverShadowBottom.roundToPx() }
    return remember(gapPx, shadowSidePx, shadowBottomPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                // 面板左缘与 + 按钮左缘对齐；弹窗左侧留投影边。
                val x = (anchorBounds.left - shadowSidePx)
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                // 箭尖 = 按钮顶边 - gap；箭尖在弹窗底边上方 shadowBottomPx。
                val y = (anchorBounds.top - gapPx + shadowBottomPx - popupContentSize.height)
                    .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
                return IntOffset(x, y)
            }
        }
    }
}

/**
 * 玻璃版 `+` 功能弹层：
 * - 快捷三栏：相册 / 拍照 / 添加文件
 * - 工作区权限：点击展开内联预设（只读访问 / 工作区内修改 / 完全权限）
 * - 切换模型快捷入口
 * 展开动画与发送菜单一致：左下角原点弹性展开，内容分组逐项淡入。
 */
@Composable
private fun AddButton(
    modelName: String,
    permissionLabel: String,
    permissionValue: String,
    permissionOptions: List<LiveSession.PermissionOption>,
    onModelClick: () -> Unit,
    onSelectPermission: (String) -> Unit,
    onPickAlbum: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    isLight: Boolean,
) {
    // 参考展开样式：+ 按钮为白底圆形（细灰描边），深色细加号
    val btnBg = if (isLight) Color(0xFFFFFFFF) else ChipBg
    val btnBorder = if (isLight) Color(0xFFECEEF2) else Color(0xFF3A3F4B)
    val iconRotation by animateFloatAsState(
        targetValue = if (menuExpanded) 45f else 0f,
        animationSpec = tween(260, easing = SpringEase),
        label = "plusRotation",
    )
    // 收起动画播放期间保持弹层挂载，动画结束后再卸载。
    var menuMounted by remember { mutableStateOf(false) }
    LaunchedEffect(menuExpanded) {
        if (menuExpanded) menuMounted = true
    }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val collapseKeyboard = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    Box {
        // 36dp 白底圆环 + 1dp 细描边，画布尺寸就是 36dp（不再被 48dp 最小可点尺寸撑开）
        ComposerIconButton(
            onClick = {
                resolveAddMenuToggle(menuExpanded, menuMounted)?.let(onMenuExpandedChange)
            },
            modifier = Modifier
                .size(ComposerCircleButtonSize)
                .clip(CircleShape)
                .background(btnBg)
                .border(1.dp, btnBorder, CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = "添加与控制",
                tint = TextWhite,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = iconRotation },
            )
        }

        if (menuMounted) {
            if (menuExpanded) {
                Popup(
                    popupPositionProvider = AddMenuScrimPositionProvider,
                    onDismissRequest = { onMenuExpandedChange(false) },
                    properties = PopupProperties(
                        focusable = false,
                        dismissOnClickOutside = false,
                        usePlatformDefaultWidth = false,
                    ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures { onMenuExpandedChange(false) }
                            },
                    )
                }
            }
            val provider = rememberAddMenuProvider(gapDp = 8.dp)
            Popup(
                popupPositionProvider = provider,
                onDismissRequest = { onMenuExpandedChange(false) },
                // 不抢焦点：展开 + 卡片时输入框保持聚焦、软键盘不收起。
                properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
            ) {
                AddMenuCard(
                    open = menuExpanded,
                    isLight = isLight,
                    modelName = modelName,
                    permissionLabel = permissionLabel,
                    permissionValue = permissionValue,
                    permissionOptions = permissionOptions,
                    onDismissed = { menuMounted = false },
                    onPickAlbum = {
                        onMenuExpandedChange(false)
                        collapseKeyboard()
                        onPickAlbum()
                    },
                    onTakePhoto = {
                        onMenuExpandedChange(false)
                        collapseKeyboard()
                        onTakePhoto()
                    },
                    onPickFile = {
                        onMenuExpandedChange(false)
                        collapseKeyboard()
                        onPickFile()
                    },
                    onSelectPermission = { value ->
                        onMenuExpandedChange(false)
                        collapseKeyboard()
                        onSelectPermission(value)
                    },
                    onModelClick = {
                        onMenuExpandedChange(false)
                        collapseKeyboard()
                        onModelClick()
                    },
                )
            }
        }
    }
}

/** `+` 功能菜单的玻璃卡片：右下角（此处在左下）锚点展开，内容 5 组错峰淡入。 */
@Composable
private fun AddMenuCard(
    open: Boolean,
    isLight: Boolean,
    modelName: String,
    permissionLabel: String,
    permissionValue: String,
    permissionOptions: List<LiveSession.PermissionOption>,
    onDismissed: () -> Unit,
    onPickAlbum: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    onSelectPermission: (String) -> Unit,
    onModelClick: () -> Unit,
) {
    val panelAnim = remember { Animatable(0f) }
    val fadeAnim = remember { Animatable(0f) }
    val itemAnims = remember { List(AddMenuItemDelayMs.size) { Animatable(0f) } }
    var panelHeightPx by remember { mutableIntStateOf(0) }
    var permsExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(open) {
        if (open) {
            panelAnim.snapTo(0f)
            fadeAnim.snapTo(0f)
            itemAnims.forEach { it.snapTo(0f) }
            launch { panelAnim.animateTo(1f, tween(SendMenuOpenMs, easing = SendMenuSpringEase)) }
            launch { fadeAnim.animateTo(1f, tween(SendMenuFadeMs, easing = SendMenuFadeEase)) }
            itemAnims.forEachIndexed { index, anim ->
                launch {
                    delay(AddMenuItemDelayMs[index].toLong())
                    anim.animateTo(1f, tween(SendMenuItemMs, easing = SendMenuItemEase))
                }
            }
        } else {
            coroutineScope {
                launch { fadeAnim.animateTo(0f, tween(SendMenuExitMs, easing = SendMenuFadeEase)) }
                launch { panelAnim.animateTo(0f, tween(SendMenuExitMs, easing = SendMenuFadeEase)) }
            }
            onDismissed()
        }
    }

    val density = LocalDensity.current
    val cardWidthPx = with(density) { AddMenuCardWidth.toPx() }
    val cardShape = RoundedCornerShape(PopoverCardRadius)
    val glass = rememberGlassPopoverBrushes(isLight, cardWidthPx)
    val textPrimary = if (isLight) Color(0xFF1F2937) else Color.White
    val textMuted = if (isLight) Color(0xFF5B6472) else TextGray
    val tileBg = if (isLight) Color(0xFFF3F5F9) else Color.White.copy(alpha = 0.055f)
    val tilePressedBg = if (isLight) Color(0xFFE9EDF4) else Color.White.copy(alpha = 0.10f)
    val tileBorder = if (isLight) Color(0xFFE7EAF0) else Color.White.copy(alpha = 0.07f)
    val accentBlue = if (isLight) Color(0xFF2563EB) else Color(0xFF6EA8FF)
    val accentPurple = if (isLight) Color(0xFF7C3AED) else Color(0xFFB18CFF)
    val rowShape = RoundedCornerShape(12.dp)
    val modelBrand = remember(modelName) { detectModelBrandFromText(modelName) }

    Column(
        modifier = Modifier
            .width(AddMenuCardWidth + PopoverShadowSide * 2)
            .graphicsLayer {
                val p = panelAnim.value
                val sc = 0.6f + 0.4f * p
                val w = size.width.coerceAtLeast(1f)
                val h = size.height.coerceAtLeast(1f)
                // 原点在卡片左下角（+ 按钮一侧），向上向右弹出。
                transformOrigin = TransformOrigin(
                    (PopoverShadowSide.toPx() / w).coerceIn(0f, 1f),
                    ((PopoverShadowSide.toPx() + panelHeightPx.toFloat()) / h).coerceIn(0f, 1f),
                )
                scaleX = sc
                scaleY = sc
                translationY = 20.dp.toPx() * (1f - p)
                alpha = fadeAnim.value.coerceIn(0f, 1f)
            }
            .drawBehind { drawGlassPopoverShadow(isLight, panelHeightPx, AddMenuCardWidth) }
            .drawWithContent {
                drawContent()
                if (panelHeightPx > 0) {
                    drawGlassPopoverArrow(isLight, panelHeightPx, AddMenuCardWidth, arrowAtStart = true)
                }
            },
    ) {
        Spacer(Modifier.height(PopoverShadowSide))
        Box(
            modifier = Modifier
                .padding(horizontal = PopoverShadowSide)
                .width(AddMenuCardWidth)
                .onSizeChanged { panelHeightPx = it.height }
                .glassPopoverSurface(isLight, cardShape, glass),
        ) {
            Column(modifier = Modifier.padding(8.dp)) {
                // 1. 媒体与文件三宫格
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AddMenuQuickTile(
                        label = "相册",
                        glyph = ComposerSvgGlyph.ALBUM,
                        accent = Color(0xFF3B82F6),
                        isLight = isLight,
                        tileBg = tileBg,
                        tilePressedBg = tilePressedBg,
                        tileBorder = tileBorder,
                        textPrimary = textPrimary,
                        progress = { itemAnims[0].value },
                        modifier = Modifier.weight(1f),
                        onClick = onPickAlbum,
                    )
                    AddMenuQuickTile(
                        label = "拍照",
                        glyph = ComposerSvgGlyph.CAMERA,
                        accent = Color(0xFF10B981),
                        isLight = isLight,
                        tileBg = tileBg,
                        tilePressedBg = tilePressedBg,
                        tileBorder = tileBorder,
                        textPrimary = textPrimary,
                        progress = { itemAnims[1].value },
                        modifier = Modifier.weight(1f),
                        onClick = onTakePhoto,
                    )
                    AddMenuQuickTile(
                        label = "添加文件",
                        glyph = ComposerSvgGlyph.FILE_CLIP,
                        accent = Color(0xFFF59E0B),
                        isLight = isLight,
                        tileBg = tileBg,
                        tilePressedBg = tilePressedBg,
                        tileBorder = tileBorder,
                        textPrimary = textPrimary,
                        progress = { itemAnims[2].value },
                        modifier = Modifier.weight(1f),
                        onClick = onPickFile,
                    )
                }

                // 2. 分隔线 + 工作区权限（点击展开内联预设列表）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            val p = itemAnims[3].value.coerceIn(0f, 1f)
                            alpha = p
                            translationY = 8.dp.toPx() * (1f - p)
                        }
                        .padding(top = 6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .height(1.dp)
                            .background(glass.divider),
                    )
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowPressed by rowInteraction.collectIsPressedAsState()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(rowShape)
                            .background(
                                if (rowPressed || permsExpanded) {
                                    if (isLight) Color(0xFF1F2937).copy(alpha = 0.05f) else Color.White.copy(alpha = 0.08f)
                                } else {
                                    Color.Transparent
                                },
                            )
                            .clickable(interactionSource = rowInteraction, indication = null) { permsExpanded = !permsExpanded }
                            .padding(horizontal = 10.dp),
                    ) {
                        ComposerSvgIcon(ComposerSvgGlyph.PERMISSION, tint = accentBlue, size = 20.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "工作区权限",
                            color = textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(accentBlue.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = permissionLabel,
                                color = accentBlue,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = if (permsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    AnimatedVisibility(
                        visible = permsExpanded,
                        enter = expandVertically(
                            expandFrom = Alignment.Bottom,
                            animationSpec = tween(200, easing = SpringEase),
                        ) + fadeIn(tween(150)),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Bottom,
                            animationSpec = tween(180),
                        ) + fadeOut(tween(120)),
                    ) {
                        val presets = LiveSession.localizePermissionOptions(permissionOptions)
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 4.dp),
                        ) {
                            presets.forEach { opt ->
                                val selected = permissionValue == opt.value
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                selected -> accentBlue.copy(alpha = if (isLight) 0.10f else 0.14f)
                                                isLight -> Color(0xFFF3F5F9)
                                                else -> Color.White.copy(alpha = 0.045f)
                                            },
                                        )
                                        .clickable { onSelectPermission(opt.value) }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = opt.name.ifBlank { opt.value },
                                            color = if (selected) accentBlue else textPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        if (opt.description.isNotBlank()) {
                                            Text(
                                                text = opt.description,
                                                color = textMuted,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (selected) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = accentBlue,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. 切换模型快捷入口
                val modelInteraction = remember { MutableInteractionSource() }
                val modelPressed by modelInteraction.collectIsPressedAsState()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .graphicsLayer {
                            val p = itemAnims[4].value.coerceIn(0f, 1f)
                            alpha = p
                            translationY = 8.dp.toPx() * (1f - p)
                        }
                        .clip(rowShape)
                        .background(
                            if (modelPressed) {
                                if (isLight) Color(0xFF1F2937).copy(alpha = 0.05f) else Color.White.copy(alpha = 0.08f)
                            } else {
                                Color.Transparent
                            },
                        )
                        .clickable(interactionSource = modelInteraction, indication = null, onClick = onModelClick)
                        .padding(horizontal = 10.dp),
                ) {
                    if (modelBrand != null) {
                        ModelBrandBadge(
                            brand = modelBrand,
                            badgeSize = 24.dp,
                            light = isLight,
                        )
                    } else {
                        ComposerSvgIcon(ComposerSvgGlyph.MODEL, tint = accentPurple, size = 20.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "切换模型",
                        color = textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = modelName,
                        color = textMuted,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(PopoverArrowHeight + PopoverShadowBottom))
    }
}

@Composable
private fun AddMenuQuickTile(
    label: String,
    glyph: ComposerSvgGlyph,
    accent: Color,
    isLight: Boolean,
    tileBg: Color,
    tilePressedBg: Color,
    tileBorder: Color,
    textPrimary: Color,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) tilePressedBg else tileBg,
        animationSpec = tween(140),
        label = "addTileBg",
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .graphicsLayer {
                val p = progress().coerceIn(0f, 1f)
                alpha = p
                translationY = 8.dp.toPx() * (1f - p)
            }
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, tileBorder, shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .capsulePress(interaction, scaleDown = 0.96f)
            .padding(vertical = 12.dp, horizontal = 4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = if (isLight) 0.12f else 0.18f))
                .border(1.dp, accent.copy(alpha = if (isLight) 0.16f else 0.24f), RoundedCornerShape(11.dp)),
        ) {
            ComposerSvgIcon(glyph, tint = accent, size = 19.dp)
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = label,
            color = textPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun formatQueuedItemSummary(item: LiveSession.QueuedMessageItem): String = buildString {
    if (item.text.isNotBlank()) append(item.text)
    if (item.imageCount > 0) {
        if (isNotEmpty()) append(" ")
        append("[图片×${item.imageCount}]")
    }
    if (item.fileCount > 0) {
        if (isNotEmpty()) append(" ")
        append("[文件×${item.fileCount}]")
    }
    if (isBlank()) append("（空白续写）")
}

private fun queueBadgeMeta(placement: String): Pair<String, Color> = when (placement) {
    "steering" -> "插话中" to LinkBlue
    "sending" -> "发送中" to TextGray
    else -> "排队中" to Color(0xFFF59E0B)
}

/**
 * 终端任务的停止按钮：圆框 + 黑灰配色，只留 Stop 图标（不要红色、不要"中断"文字）。
 * stopping 态降低对比度并禁用点击，按下仍有干脆的 spring 按压反馈。
 * 外层热区扩至 30dp（视觉圆环 22dp），避免误触整行展开/收起。
 */
@Composable
private fun InterruptCommandPill(
    stopping: Boolean,
    isLight: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (isLight) Color(0xFF374151) else Color(0xFF9CA3AF)
    val iconTint = if (isLight) Color(0xFF1F2937) else Color(0xFFD1D5DB)
    val alpha = if (stopping) 0.45f else 1f
    val rowInteraction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = rowInteraction,
                indication = null,
                enabled = !stopping,
                onClick = onClick,
            )
            .capsulePress(rowInteraction, scaleDown = 0.88f),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer { this.alpha = alpha }
                .border(1.dp, borderColor, CircleShape),
        ) {
            Icon(
                imageVector = Icons.Filled.Stop,
                contentDescription = "停止",
                tint = iconTint,
                modifier = Modifier.size(10.dp),
            )
        }
    }
}
