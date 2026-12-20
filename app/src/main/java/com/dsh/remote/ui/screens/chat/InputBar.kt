package com.dsh.remote.ui.screens.chat

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 物理弹簧缓动曲线：起手迅捷、落点无回弹过冲（对齐 `ai.html` `--spring-ease`）。 */
private val SpringEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private const val SpringDurationMs = 260

/**
 * 展开/收起的阻尼曲线：先快后慢（ease-out cubic），起手迅速冲出、末段平滑收住不过冲。
 * cubic-bezier(0.16, 1, 0.3, 1)：与流式水墨入场同一族，但用于整卡展开的高度/位移。
 */
private val DockExpandEase = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private const val DockExpandDurationMs = 260
private const val DockCollapseDurationMs = 200

/**
 * 计划卡/排队卡的稳定高度口径（驱动正文 padding）：只取折叠态单行的高度，
 * 展开态的高度变化不进 padding（展开列表在卡片内部 overlay，不推挤正文）。
 * [rowCount]>0 表示计划卡（略高），否则排队卡。
 */
internal fun dockStableHeightDp(todosRowCount: Int): androidx.compose.ui.unit.Dp =
    if (todosRowCount > 0) 44.dp else 40.dp

/**
 * 胶囊卡片的按压反馈调制器：按下时轻微缩小 + 降低不透明度，松手回弹。
 * - 展开收起类（胶囊整体可点）：spring 回弹，手感明确；
 * - 与「拖拽瞬间咬死 / 复制利落对勾」刻意区分，不共用同一缓动。
 */
@Composable
private fun Modifier.capsulePress(
    interactionSource: MutableInteractionSource,
    scaleDown: Float = 0.985f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) scaleDown else 1f,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.55f, stiffness = 520f
        ),
        label = "capsule-press",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        alpha = if (pressed) 0.92f else 1f
        transformOrigin = TransformOrigin.Center
    }
}

/**
 * Dock 外壳半径口径：短边一半，但封顶到 [maxCornerPx]。
 *
 * - 折叠态很矮（高约 34–42dp）：`min(宽,高)/2` 小于封顶值 → 完美胶囊。
 * - 展开态变高：`min(宽,高)/2` 超过封顶 → 半径恒定 [maxCornerPx]，呈圆角长方形，
 *   四角不再随高度膨胀成半圆/整圆，两侧文字不会被裁。
 * - `min` 在交叉点连续，展开/收起动画全程半径平滑变化，无跳变。
 */
internal fun dockShellRadiusPx(widthPx: Float, heightPx: Float, maxCornerPx: Float): Float =
    minOf(minOf(widthPx, heightPx) / 2f, maxCornerPx)

/** 展开态外壳圆角上限（dp）：超过它就用固定圆角长方形，不再长成圆。 */
private val DockMaxCornerRadius = 20.dp

/**
 * Dock 外壳 Shape：胶囊 ↔ 圆角长方形自适应（见 [dockShellRadiusPx]）。
 * 比旧的 `RoundedCornerShape(999.dp)`（对 X/Y 分别 clamp，拉高后 Y 半径跟着变大 → 椭圆）
 * 和旧的 StadiumShape（半径恒等于短边一半，拉高后变整圆）都稳。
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

/**
 * 展开内容区：位于胶囊头部上方，与头部同属一枚胶囊。
 * 展开时以底边（贴头部的一侧）为锚点**向上生长**——展开内容出现在头部上方，
 * 绝不向下顶进输入框。收起时反向收回底边。展开/收起共用先快后慢阻尼曲线 [DockExpandEase]。
 */
@Composable
private fun DockExpandContent(
    expanded: Boolean,
    maxHeight: androidx.compose.ui.unit.Dp = 200.dp,
    content: @Composable () -> Unit,
) {
    androidx.compose.animation.AnimatedVisibility(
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

/**
 * 展开面板标题栏右侧的明确「收起」按钮：小胶囊 + 向上箭头，按下有按压反馈。
 */
@Composable
private fun CollapsePill(onClick: () -> Unit, tint: Color) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        shape = CapsuleShape,
        color = tint.copy(alpha = 0.12f),
        modifier = Modifier
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .capsulePress(interaction, scaleDown = 0.92f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        ) {
            Icon(
                Icons.Filled.KeyboardArrowUp,
                contentDescription = "收起",
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text("收起", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tint, maxLines = 1)
        }
    }
}

/**
 * 专用卡片区（输入栏上方）：
 * - 分两组：任务组（终端 + 计划）与 插话/排队组。
 * - 两组都在：左右各一枚胶囊（一分为二）；插话/排队单独显示、不并入折叠计数。
 *   点任一半 → 两枚胶囊以「水滴融合」动效合并成一枚，并向上展开全部子卡。
 * - 只有一组：直接显示那张卡，不分割、不融合。
 */
@Composable
private fun DockStackArea(
    terminal: @Composable () -> Unit,
    plan: @Composable () -> Unit,
    queue: @Composable () -> Unit,
    hasTerminal: Boolean,
    hasPlan: Boolean,
    hasQueue: Boolean,
    terminalSummary: String,
    planSummary: String,
    queueSummary: String,
    isLight: Boolean,
    onHeightChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasTask = hasTerminal || hasPlan
    val hasComm = hasQueue
    val totalKinds = (if (hasTerminal) 1 else 0) + (if (hasPlan) 1 else 0) + (if (hasQueue) 1 else 0)
    if (totalKinds == 0) {
        LaunchedEffect(Unit) { onHeightChange(0) }
        return
    }

    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(totalKinds) { if (totalKinds <= 1) expanded = false }

    val tint = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val shellBg = if (isLight) Color(0xFFFDFEFE) else SurfaceWhite
    val shellBorder = if (isLight) Color(0xFFE2E8F0) else BorderLight
    val primaryText = if (isLight) Color(0xFF1F2937) else Color(0xFFE5E7EB)
    val taskColor = if (isLight) Color(0xFF16A34A) else Color(0xFF4ADE80)
    val commColor = if (isLight) Color(0xFF2563EB) else LinkBlue

    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = DockCardReservedHeightDp)
            .onSizeChanged { onHeightChange(it.height) },
    ) {
        when {
            // 两组都在：一分为二 + 水滴融合展开。
            hasTask && hasComm -> SplitDockRow(
                expanded = expanded,
                onExpand = { expanded = true },
                taskSummary = listOfNotNull(terminalSummary.takeIf { hasTerminal }, planSummary.takeIf { hasPlan }).joinToString(" · "),
                commSummary = queueSummary,
                taskColor = taskColor,
                commColor = commColor,
                shellBg = shellBg,
                shellBorder = shellBorder,
                primaryText = primaryText,
                tint = tint,
                isLight = isLight,
            )
            // 只有任务组：不分割，直接显示终端或计划胶囊（它自己管理展开明细）。
            hasTask -> if (hasTerminal) terminal() else plan()
            // 只有插话/排队：不分割，直接显示。
            else -> queue()
        }
    }

    // 融合后向上展开全部子卡（不进 padding，覆盖在消息区上方）。
    if (expanded) {
        val provider = rememberDockAboveProvider(gapDp = 8.dp)
        androidx.compose.ui.window.Popup(
            popupPositionProvider = provider,
            onDismissRequest = { expanded = false },
            properties = PopupProperties(focusable = false),
        ) {
            Surface(
                shape = CapsuleShape,
                color = shellBg,
                border = BorderStroke(0.5.dp, shellBorder),
                shadowElevation = if (isLight) 6.dp else 4.dp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            "运行信息 · $totalKinds 项",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            modifier = Modifier.weight(1f),
                        )
                        CollapsePill(onClick = { expanded = false }, tint = tint)
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = if (isLight) Color(0xFFEFF2F7) else BorderLight)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (hasTerminal) terminal()
                        if (hasPlan) plan()
                        if (hasQueue) queue()
                    }
                }
            }
        }
    }
}

/**
 * 一分为二的运行信息胶囊：左侧任务组、右侧插话/排队组。
 * 点击任一半 → [expanded] 置真，两枚胶囊以 spring「水滴融合」动效向中间收拢淡出，
 * 一枚合并胶囊从中心涨出（低阻尼回弹），随即向上弹出全部明细。
 */
@Composable
private fun SplitDockRow(
    expanded: Boolean,
    onExpand: () -> Unit,
    taskSummary: String,
    commSummary: String,
    taskColor: Color,
    commColor: Color,
    shellBg: Color,
    shellBorder: Color,
    primaryText: Color,
    tint: Color,
    isLight: Boolean,
) {
    // 水滴融合：收拢进度（展开时两半向中心收缩、合并体放大回弹）。
    val fusion by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
        label = "dock-fusion",
    )
    val leftInteraction = remember { MutableInteractionSource() }
    val rightInteraction = remember { MutableInteractionSource() }
    val mergedInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(DockCardReservedHeightDp),
        contentAlignment = Alignment.Center,
    ) {
        // 两枚独立胶囊（未融合态）：向两侧收拢、淡出。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = 1f - fusion
                    scaleX = 1f - 0.06f * fusion
                },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = CapsuleShape,
                color = shellBg,
                border = BorderStroke(0.5.dp, shellBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(DockCardReservedHeightDp)
                    .clickable(interactionSource = leftInteraction, indication = null, onClick = onExpand)
                    .capsulePress(leftInteraction),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    Icon(Icons.Filled.Checklist, null, tint = taskColor, modifier = Modifier.size(15.dp))
                    Text(
                        taskSummary,
                        fontSize = 11.5.sp,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Surface(
                shape = CapsuleShape,
                color = shellBg,
                border = BorderStroke(0.5.dp, shellBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(DockCardReservedHeightDp)
                    .clickable(interactionSource = rightInteraction, indication = null, onClick = onExpand)
                    .capsulePress(rightInteraction),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    Icon(Icons.Filled.Queue, null, tint = commColor, modifier = Modifier.size(15.dp))
                    Text(
                        commSummary,
                        fontSize = 11.5.sp,
                        color = primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        // 融合后的合并胶囊：从中心涨出（低阻尼回弹 = 水滴融合手感）。
        if (fusion > 0f) {
            val mergeScale = 0.82f + 0.18f * fusion
            Surface(
                shape = CapsuleShape,
                color = shellBg,
                border = BorderStroke(0.5.dp, shellBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DockCardReservedHeightDp)
                    .graphicsLayer {
                        alpha = fusion
                        scaleX = mergeScale
                        scaleY = mergeScale
                    }
                    .clickable(interactionSource = mergedInteraction, indication = null, onClick = onExpand),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 14.dp),
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = commColor, modifier = Modifier.size(16.dp))
                    Text(
                        "运行信息",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryText,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Filled.KeyboardArrowUp, "展开", tint = tint, modifier = Modifier.size(18.dp))
                }
            }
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

/** 向上锚定弹层定位器：面板底边贴在锚点上方 [gapDp]。 */
@Composable
private fun rememberDockAboveProvider(gapDp: androidx.compose.ui.unit.Dp): PopupPositionProvider {
    val density = LocalDensity.current
    val gapPx = with(density) { gapDp.roundToPx() }
    val hPadPx = with(density) { 16.dp.roundToPx() }
    return remember(gapPx, hPadPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = IntOffset(
                anchorBounds.left.coerceIn(hPadPx, (windowSize.width - popupContentSize.width - hPadPx).coerceAtLeast(hPadPx)),
                (anchorBounds.top - gapPx - popupContentSize.height).coerceAtLeast(0),
            )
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
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        IconButton(onClick = onClick, modifier = modifier, enabled = enabled) { content() }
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
    var editingQueueItem by remember { mutableStateOf<LiveSession.QueuedMessageItem?>(null) }
    var editingQueueText by remember { mutableStateOf("") }
    var tfv by remember { mutableStateOf(TextFieldValue(input, TextRange(input.length))) }
    // 点附件缩略图/文件卡 → 预览弹层（图片全屏，文件给信息卡）
    var previewAttachment by remember { mutableStateOf<PendingComposerAttachment?>(null) }
    // 主输入卡片自身高度（仅用于稳定高度口径；live 逐帧高度只给回到底部箭头定位）。
    var composerHeightForPadding by remember { mutableIntStateOf(0) }
    // 运行中且有草稿时，点发送按钮展开「插话/排队/分叉发送/中断会话」四选菜单。
    var sendMenuExpanded by remember { mutableStateOf(false) }
    // 收起动画播放期间保持弹层挂载，动画结束后再卸载。
    var sendMenuMounted by remember { mutableStateOf(false) }
    // 输入被清空或运行结束时自动收起发送菜单，避免菜单与按钮状态脱节。
    LaunchedEffect(isRunning, input.isBlank()) {
        if (!isRunning || input.isBlank()) {
            sendMenuExpanded = false
            sendMenuMounted = false
        }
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

    editingQueueItem?.let { target ->
        AlertDialog(
            onDismissRequest = { editingQueueItem = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("编辑排队消息", color = TextWhite, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = editingQueueText,
                    onValueChange = { editingQueueText = it },
                    minLines = 2,
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextWhite,
                        unfocusedTextColor = TextWhite,
                        focusedBorderColor = LinkBlue,
                        unfocusedBorderColor = BorderLight,
                        cursorColor = LinkBlue,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = editingQueueText.trim().isNotEmpty(),
                    onClick = {
                        onEditQueuedItem(target.id, editingQueueText.trim())
                        editingQueueItem = null
                    },
                ) { Text("保存", color = LinkBlue, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { editingQueueItem = null }) { Text("取消", color = TextGray) }
            },
        )
    }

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
            // 专用卡片区：折叠态一行，展开时上报实际高度 → 聊天向上让出空位。
            DockStackArea(
                hasTerminal = runningCommands.isNotEmpty(),
                hasPlan = todos.isNotEmpty(),
                hasQueue = queuedItems.isNotEmpty(),
                terminalSummary = "${runningCommands.size} 项进程",
                planSummary = "计划 ${todos.count { it.completed }}/${todos.size}",
                queueSummary = "队列 ${queuedItems.size} 条",
                isLight = isLight,
                onHeightChange = { dockAreaHeightPx = it },
                terminal = {
                    RunningCommandsDock(
                        commands = runningCommands,
                        isLight = isLight,
                        onInterrupt = onInterruptCommand,
                    )
                },
                plan = {
                    TodoDockCard(todos = todos, isLight = isLight)
                },
                queue = {
                    PendingQueueDock(
                        items = queuedItems,
                        isLight = isLight,
                        onEditItem = { item ->
                            editingQueueItem = item
                            editingQueueText = item.text
                        },
                        onRemoveItem = onRemoveQueuedItem,
                    )
                },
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
                                        onSendWithMode(input.trim(), if (isRunning) promptMode else null)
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

                    // 3. 左下角锚点 A：麦克风按钮（运行中不再显示插话/排队独立按钮，统一收进发送菜单）
                    if (expanded || !isRunning) {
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

                    // 4. 右下角锚点 B：发送按钮状态机
                    //   - 运行中 + 无内容 → 中断按钮
                    //   - 运行中 + 有内容 → 点按展开四选菜单（插话/排队/中断/分叉发送）
                    //   - 空闲 + 有内容 → 直接发送
                    val runningEmpty = isRunning && !hasText && !hasAttachments
                    when {
                        (!expanded && isRunning) || runningEmpty -> {
                            StopButton(
                                onCancel = onCancel,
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
                                    sendMenuExpanded = true
                                    sendMenuMounted = true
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
                                onClick = { if (canSend && expanded) onSendWithMode(input.trim(), null) },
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
                        val menuProvider = rememberSendMenuProvider(gapDp = 8.dp)
                        androidx.compose.ui.window.Popup(
                            popupPositionProvider = menuProvider,
                            onDismissRequest = { sendMenuExpanded = false },
                            // 不抢焦点：展开卡片时输入框保持聚焦、软键盘不收起；
                            // 点外部仍由弹窗自身的 ACTION_OUTSIDE 处理收起。
                            properties = PopupProperties(focusable = false),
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
                                    onSendWithMode(input.trim(), "steer")
                                },
                                onQueue = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    onSendWithMode(input.trim(), "queue")
                                },
                                onFork = {
                                    sendMenuExpanded = false
                                    collapseKeyboard()
                                    onSendFork(input.trim())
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
    ComposerIconButton(
        onClick = onCancel,
        modifier = modifier
            .size(ComposerCircleButtonSize)
            .clip(CircleShape)
            .background(bg),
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
            onClick = { onMenuExpandedChange(!menuExpanded) },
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
            val provider = rememberAddMenuProvider(gapDp = 8.dp)
            Popup(
                popupPositionProvider = provider,
                onDismissRequest = { onMenuExpandedChange(false) },
                // 不抢焦点：展开 + 卡片时输入框保持聚焦、软键盘不收起；
                // 点外部仍由弹窗自身的 ACTION_OUTSIDE 处理收起。
                properties = PopupProperties(focusable = false),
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
                    ComposerSvgIcon(ComposerSvgGlyph.MODEL, tint = accentPurple, size = 20.dp)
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
 * 待发送消息队列条（对齐 DSH `QueueDock`）：
 * 默认以紧凑堆叠卡片展示（多条时呈多层卡片叠放效果），点击即可展开逐条编辑、立即插话或移除。
 */
@Composable
private fun PendingQueueDock(
    items: List<LiveSession.QueuedMessageItem>,
    isLight: Boolean,
    onEditItem: (LiveSession.QueuedMessageItem) -> Unit,
    onRemoveItem: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(items.isEmpty()) { if (items.isEmpty()) expanded = false }

    val cardBorder = if (isLight) Color.Black.copy(alpha = 0.08f) else BorderLight
    val rowBg = if (isLight) Color(0xFFF5F7FA) else ChipBg
    val frontItem = items.firstOrNull() ?: return
    val (badgeLabel, badgeColor) = queueBadgeMeta(frontItem.placement)
    val headerInteraction = remember { MutableInteractionSource() }

    // 单一胶囊：展开内容在头部上方，展开时整枚胶囊向上拉长（不再是独立浮层）。
    Surface(
        shape = CapsuleShape,
        color = SurfaceWhite,
        border = BorderStroke(0.5.dp, cardBorder),
        shadowElevation = if (isLight) 1.dp else 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 展开区在上方：从贴头部一侧向上生长，收起反向收回，先快后慢阻尼。
            DockExpandContent(expanded = expanded, maxHeight = 240.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Queue, null, tint = LinkBlue, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "待发送队列 · ${items.size} 条",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TextWhite,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    items.forEach { item ->
                        val (bLabel, bColor) = queueBadgeMeta(item.placement)
                        Surface(shape = RoundedCornerShape(12.dp), color = rowBg, modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            ) {
                                Surface(shape = CapsuleShape, color = bColor.copy(alpha = 0.16f)) {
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
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    formatQueuedItemSummary(item),
                                    fontSize = 12.5.sp,
                                    color = TextWhite,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (item.placement == "queued") {
                                    if (item.editable) {
                                        IconButton(onClick = { onEditItem(item) }, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Filled.Edit, "编辑", tint = TextGray, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                    IconButton(onClick = { onRemoveItem(item.id) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Filled.Close, "移除", tint = Color(0xFFEF4444), modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // 头部（折叠态就是这一行）：收起时在标题栏内给出明确的收起按钮。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dockStableHeightDp(todosRowCount = 0))
                    .padding(horizontal = 13.dp)
                    .clickable(interactionSource = headerInteraction, indication = null) { expanded = !expanded }
                    .capsulePress(headerInteraction),
            ) {
                Surface(shape = CapsuleShape, color = badgeColor.copy(alpha = 0.16f)) {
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
                    formatQueuedItemSummary(frontItem),
                    fontSize = 13.sp,
                    color = TextWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (items.size > 1) {
                    Surface(shape = CapsuleShape, color = LinkBlue.copy(alpha = 0.14f)) {
                        Text(
                            "共 ${items.size} 条",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LinkBlue,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                if (expanded) {
                    CollapsePill(onClick = { expanded = false }, tint = TextGray)
                } else {
                    Icon(
                        Icons.Filled.KeyboardArrowUp,
                        contentDescription = "展开队列",
                        tint = TextGray,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * 终端运行胶囊：单一胶囊，折叠态固定 42dp；多条时点箭头向上拉长胶囊展示明细，
 * 标题栏内给明确「收起」。命令一出一消只淡入淡出，不改整摞高度 → 正文不上抬。
 */
@Composable
private fun RunningCommandsDock(
    commands: List<LiveSession.RunningCommandItem>,
    isLight: Boolean,
    onInterrupt: (LiveSession.RunningCommandItem) -> Unit,
) {
    if (commands.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(commands.isEmpty()) { if (commands.isEmpty()) expanded = false }

    val bg = if (isLight) Color(0xFFFDFEFE) else SurfaceWhite
    val border = if (isLight) Color(0xFFE2E8F0) else BorderLight
    val primaryText = if (isLight) Color(0xFF1F2937) else Color(0xFFE5E7EB)
    val mutedText = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val dividerColor = if (isLight) Color(0xFFEFF2F7) else BorderLight
    val terminalCount = commands.size
    val front = commands.first()
    val rowInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = CapsuleShape,
        color = bg,
        border = BorderStroke(0.5.dp, border),
        shadowElevation = if (isLight) 1.dp else 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 展开区在头部上方：向上拉长，先快后慢阻尼。
            DockExpandContent(expanded = terminalCount > 1 && expanded, maxHeight = 200.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Filled.Terminal, null, tint = mutedText, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "运行中 · $terminalCount 项",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                    commands.forEachIndexed { idx, cmd ->
                        if (idx > 0) HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                cmd.label,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            InterruptCommandPill(
                                stopping = cmd.stopping,
                                isLight = isLight,
                                onClick = { onInterrupt(cmd) },
                            )
                        }
                    }
                }
            }
            // 头部：折叠态就是这一行（固定 42dp）；多条时可点展开/收起。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DockCardSlotHeightDp)
                    .padding(horizontal = 12.dp)
                    .then(
                        if (terminalCount > 1) Modifier.clickable(
                            interactionSource = rowInteraction,
                            indication = null,
                        ) { expanded = !expanded } else Modifier
                    )
                    .then(if (terminalCount > 1) Modifier.capsulePress(rowInteraction) else Modifier),
            ) {
                Icon(Icons.Filled.Terminal, null, tint = mutedText, modifier = Modifier.size(14.dp))
                Text(
                    if (terminalCount == 1) front.label else "$terminalCount tasks running · ${front.label}",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                InterruptCommandPill(
                    stopping = front.stopping,
                    isLight = isLight,
                    onClick = { onInterrupt(front) },
                )
                if (terminalCount > 1) {
                    if (expanded) {
                        CollapsePill(onClick = { expanded = false }, tint = mutedText)
                    } else {
                        Icon(Icons.Filled.KeyboardArrowUp, "展开", tint = mutedText, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

/**
 * 终端任务的停止按钮：圆框 + 黑灰配色，只留 Stop 图标（不要红色、不要"中断"文字）。
 * stopping 态降低对比度并禁用点击，按下仍有干脆的 spring 按压反馈。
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
            .size(22.dp)
            .graphicsLayer { this.alpha = alpha }
            .border(1.dp, borderColor, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = rowInteraction,
                indication = null,
                enabled = !stopping,
                onClick = onClick,
            )
            // 圆框按钮：按下缩小更明显（0.88）+ 高刚度 spring，干脆利落。
            .capsulePress(rowInteraction, scaleDown = 0.88f),
    ) {
        Icon(
            imageVector = Icons.Filled.Stop,
            contentDescription = "停止",
            tint = iconTint,
            modifier = Modifier.size(10.dp),
        )
    }
}

/**
 * 任务计划胶囊：单一胶囊，头部固定 44dp；点箭头向上拉长胶囊铺全部计划项，
 * 标题栏内给明确「收起」。展开区向上生长，先快后慢阻尼。
 */
@Composable
private fun TodoDockCard(
    todos: List<DshCards.Todo>,
    isLight: Boolean,
) {
    if (todos.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }

    val doneCount = remember(todos) { todos.count { it.status == "completed" } }
    val activeTodo = remember(todos) {
        todos.firstOrNull { it.status == "in_progress" }
            ?: todos.firstOrNull { it.status != "completed" }
    }
    val bg = if (isLight) Color(0xFFFDFEFE) else SurfaceWhite
    val border = if (isLight) Color(0xFFE2E8F0) else BorderLight
    val primaryText = if (isLight) Color(0xFF1F2937) else Color(0xFFE5E7EB)
    val mutedText = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val dividerColor = if (isLight) Color(0xFFEFF2F7) else BorderLight
    val doneGreen = Color(0xFF16A34A)
    val activeBlue = Color(0xFF3B82F6)
    val rowInteraction = remember { MutableInteractionSource() }

    Surface(
        shape = CapsuleShape,
        color = bg,
        border = BorderStroke(0.5.dp, border),
        shadowElevation = if (isLight) 1.dp else 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 展开区在上方。
            DockExpandContent(expanded = expanded, maxHeight = 200.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            Icons.Filled.Checklist,
                            null,
                            tint = if (doneCount == todos.size) doneGreen else activeBlue,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "任务计划 ($doneCount/${todos.size})",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = primaryText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 8.dp),
                    ) {
                        todos.forEach { todo ->
                            val isDone = todo.status == "completed"
                            val isInProgress = todo.status == "in_progress"
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                when {
                                    isDone -> Icon(
                                        Icons.Filled.CheckCircle,
                                        "已完成",
                                        tint = doneGreen,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    isInProgress -> CircularProgressIndicator(
                                        strokeWidth = 1.6.dp,
                                        color = activeBlue,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    else -> Icon(
                                        Icons.Filled.RadioButtonUnchecked,
                                        "待办",
                                        tint = mutedText,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                Text(
                                    todo.content,
                                    fontSize = 12.5.sp,
                                    color = if (isDone) mutedText else primaryText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
            // 头部：固定 44dp；折叠态就是这一行。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dockStableHeightDp(todosRowCount = 1))
                    .padding(horizontal = 13.dp)
                    .clickable(interactionSource = rowInteraction, indication = null) { expanded = !expanded }
                    .capsulePress(rowInteraction),
            ) {
                Icon(
                    Icons.Filled.Checklist,
                    null,
                    tint = if (doneCount == todos.size) doneGreen else activeBlue,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    "任务计划 ($doneCount/${todos.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = primaryText,
                    maxLines = 1,
                )
                if (!expanded && activeTodo != null) {
                    Text(
                        activeTodo.content,
                        fontSize = 12.sp,
                        color = mutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (expanded) {
                    CollapsePill(onClick = { expanded = false }, tint = mutedText)
                } else {
                    Icon(
                        Icons.Filled.KeyboardArrowUp,
                        "展开",
                        tint = mutedText,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
