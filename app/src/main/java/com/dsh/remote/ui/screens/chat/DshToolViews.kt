package com.dsh.remote.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.ChatTranscript.ChatItem
import com.dsh.remote.gateway.ChatTranscript.ToolStatus
import com.dsh.remote.ui.md.MarkdownBody
import com.dsh.remote.ui.screens.chat.DshChatModel.GroupMember
import java.net.URI

/**
 * DSH 过程组：轨迹展示三档在这里落地（策略见 [DshChatModel.TranscriptViewMode]）：
 * - 不展示：折叠为一行摘要，点标题展开查看全部轨迹；
 * - 展示部分：折叠态铺最新 3 行，点标题展开查看全部轨迹；
 * - 全部展示：全部轨迹内容不折叠铺开。
 *
 * 左侧图标 + 垂直连线 + 运行态流光共同构成轨迹视觉。
 */
@Composable
internal fun DshProcessGroupRow(
    group: DshChatModel.FlowEntry.ProcessGroup,
    expanded: Boolean,
    onToggle: () -> Unit,
    expandedTools: MutableMap<String, Boolean>,
    light: Boolean,
    view: String = DshChatModel.TranscriptViewMode.PARTIAL,
    /** 本轮正在运行时的耗时文案（如「10秒」），显示在顶部状态栏右侧步数旁。 */
    elapsedText: String? = null,
    /**
     * 本轮已结束、且当前是收起态：整组收成**一行摘要**（标题 + 工具调用次数），
     * 一条步骤行都不铺；点开才按 [view] 档位铺行。见
     * [DshChatModel.TranscriptViewMode.collapsesToSummary]。
     */
    collapseToSummary: Boolean = false,
) {
    val policy = DshChatModel.TranscriptViewMode.normalize(view)
    val autoExpandTool = DshChatModel.TranscriptViewMode.autoExpandsToolDetail(policy)
    // 设置档位始终生效：不展示档折为一行、展示部分最多最新 3 行、全部展示铺全部。
    // 默认展开态只在「全部展示」档为 true；不展示/展示部分保持折叠窗口，只有用户点击才铺开全部。
    val showAll = expanded || policy == DshChatModel.TranscriptViewMode.ALL
    val summaryOnly = collapseToSummary && !showAll
    // 自动注入的上下文（runtime-context / skill-catalog / time-context …）属于模型输入，
    // 不是用户可见的 Agent 轨迹；即使旧数据里混进了 Context 成员，这里也不铺出来。
    val visibleMembers = remember(group.members) {
        group.members.filterNot { it is GroupMember.Context }
    }
    val windowRows = if (showAll) {
        visibleMembers
    } else {
        DshChatModel.TranscriptViewMode.liveWindow(visibleMembers, policy)
    }
    val earlierRows = if (showAll) emptyList() else visibleMembers.dropLast(windowRows.size)
    // 摘要行上的计数只在收起态出现：展开后步骤行自己说明了有多少次调用。
    val summarySuffix = remember(group.members) { DshChatModel.toolCallSummarySuffix(group.members) }

    val hasError = remember(group.members) {
        group.members.any { m -> m is GroupMember.Tool && DshChatModel.toolHasError(m.item) }
    }
    val isRunning = !group.closed
    val leadGlyph = glyphForActivity(group.leadActivity, isError = hasError)
    // 已完成步骤保持低饱和浅灰；当前运行态才稍加深作为文字扫光底色。
    val mutedText = if (isRunning) {
        if (light) Color(0xFF4B5563) else Color(0xFF9CA3AF)
    } else {
        if (light) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    }
    val shimmerHighlight = if (light) Color(0xFFFFFFFF) else Color(0xFFFFFFFF)
    val headerIconTint = if (hasError) TraceErrorRed else mutedText
    val arrowRot by animateFloatAsState(
        targetValue = if (showAll) 180f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "processGroupChevron",
    )
    val headerBadgeBg = when {
        hasError -> TraceErrorRed.copy(alpha = 0.12f)
        isRunning -> TraceRunningBlue.copy(alpha = 0.12f)
        else -> Color.Transparent
    }

    Column(Modifier.fillMaxWidth()) {
        // 折叠标签：无背板悬浮（仅文字 + 点阵思考动画），展开内容在下方 Column，保持不动。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = policy != DshChatModel.TranscriptViewMode.ALL) { onToggle() },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
            ) {
                // 语义图标加一层很轻的圆角底，运行/报错时才显色，作为整条轨迹的视觉锚点。
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(headerBadgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = leadGlyph.imageVector,
                        contentDescription = null,
                        tint = headerIconTint,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Spacer(Modifier.width(9.dp))
                val headerText = buildString {
                    append(group.title)
                    when {
                        // 收起态：标题 + 「· N 次工具调用」，一行说清这轮干了什么、几次调用。
                        summaryOnly -> append(summarySuffix)
                        isRunning && group.detail.isNotBlank() -> append(" · ").append(group.detail)
                    }
                }
                val termSp = DshTheme.terminalFontSizeSp
                ShimmerSweepText(
                    text = headerText,
                    active = isRunning,
                    baseColor = if (hasError) TraceErrorRed else mutedText,
                    highlightColor = shimmerHighlight,
                    fontSize = termSp.sp,
                    lineHeight = (termSp * 1.46f).sp,
                    fontWeight = if (isRunning || hasError) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                val stepText = when {
                    hasError -> "报错 · ${visibleMembers.size}步"
                    else -> {
                        val hiddenSteps = if (showAll || summaryOnly) 0 else earlierRows.size
                        if (hiddenSteps in 1 until visibleMembers.size) {
                            "${visibleMembers.size}步 · 还有${hiddenSteps}步"
                        } else {
                            "${visibleMembers.size}步"
                        }
                    }
                }
                // 顶部状态栏右侧：步数与耗时并排，耗时不再孤零零飘在右下角。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (stepText.isNotBlank()) {
                        Text(
                            text = stepText,
                            fontSize = 11.sp,
                            color = if (hasError) TraceErrorRed else mutedText.copy(alpha = 0.84f),
                            maxLines = 1,
                        )
                    }
                    if (isRunning && !elapsedText.isNullOrBlank()) {
                        Text(
                            text = elapsedText,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = mutedText.copy(alpha = 0.84f),
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (showAll) "收起" else "展开",
                    tint = mutedText.copy(alpha = 0.9f),
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = arrowRot },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp),
        ) {
            // 折叠态按档位只铺窗口（隐藏 0 行 / 展示部分最新 3 行），展开或「全部展示」铺全部。
            // 收成一行摘要时不铺任何步骤行。
            if (!summaryOnly && windowRows.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp),
                ) {
                    windowRows.forEachIndexed { idx, member ->
                        ProcessMemberRow(
                            member = member,
                            // 窗口末行就是整组最后一步，连线在此收尾
                            isLast = idx == windowRows.lastIndex,
                            groupRunning = isRunning,
                            autoExpandTool = autoExpandTool,
                            expandedTools = expandedTools,
                            light = light,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 过程组内的一行轨迹：左侧图标 + 竖线，右侧按成员类型渲染思考 / 工具 / 上下文。
 * 折叠窗口、展开全量和「全部展示」共用同一套节点与连线，保证状态色一致。
 */
@Composable
private fun ProcessMemberRow(
    member: GroupMember,
    isLast: Boolean,
    groupRunning: Boolean,
    autoExpandTool: Boolean,
    expandedTools: MutableMap<String, Boolean>,
    light: Boolean,
) {
    val guideColor = if (light) Color(0xFFE5E7EB) else BorderLight
    val (nodeGlyph, isNodeError, isNodeRunning) = when (member) {
        is GroupMember.Thinking -> Triple(
            AgentTraceGlyph.THINKING_REASONING,
            false,
            member.item.streaming || (groupRunning && isLast),
        )
        is GroupMember.Context -> Triple(
            AgentTraceGlyph.CONTEXT_INJECTION,
            false,
            false,
        )
        is GroupMember.Tool -> {
            val st = member.item.toolStatus
            val err = DshChatModel.toolHasError(member.item)
            val run = st == ToolStatus.RUNNING || st == ToolStatus.STREAMING
            Triple(
                glyphForActivity(DshChatModel.classifyActivity(member.item.tool?.name.orEmpty()), isError = err),
                err,
                run,
            )
        }
    }
    // 视觉重心完全留给当前执行的最后一步：其它步骤纯静态低饱和灰，最后一步才用运行色。
    // 仅在 isCurrentStep 为真时才挂载无限呼吸动画，避免长轨迹历史步骤堆积几十个常驻动画帧回调。
    val isCurrentStep = groupRunning && isLast && !isNodeError
    val breath = if (isCurrentStep) {
        rememberInfiniteTransition(label = "currentStepBreath").animateFloat(
            initialValue = 0.35f,
            targetValue = 0.8f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "currentStepBreathAlpha",
        ).value
    } else {
        0f
    }
    val nodeIconTint = when {
        isNodeError -> TraceErrorRed
        isCurrentStep -> TraceRunningBlue
        else -> if (light) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth(),
    ) {
        // 极简竖向轨迹线：1dp 浅灰贯穿相邻步骤；只有当前运行的最后一步叠一层很轻的呼吸微光。
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(20.dp)
                .drawBehind {
                    val cx = size.width / 2f
                    if (!isLast) {
                        drawLine(
                            color = guideColor,
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    if (isCurrentStep) {
                        val radius = (5.5f + breath * 3.5f).dp.toPx()
                        drawCircle(
                            color = TraceRunningBlue.copy(alpha = 0.06f + breath * 0.13f),
                            radius = radius,
                            center = Offset(cx, 13.dp.toPx()),
                        )
                    }
                },
        ) {
            Spacer(Modifier.height(5.dp))
            Icon(
                imageVector = nodeGlyph.imageVector,
                contentDescription = null,
                tint = nodeIconTint,
                modifier = Modifier.size(16.dp),
            )
            if (!isLast) Spacer(Modifier.height(4.dp))
        }
        Spacer(Modifier.width(7.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 2.dp else 6.dp),
        ) {
            when (member) {
                is GroupMember.Thinking -> DshThinkingRow(
                    member = member,
                    light = light,
                    forceRunning = isNodeRunning,
                    autoOpen = autoExpandTool,
                )
                is GroupMember.Tool -> DshToolRow(
                    item = member.item,
                    expandedTools = expandedTools,
                    light = light,
                    autoExpand = autoExpandTool,
                )
                is GroupMember.Context -> DshContextRow(member.item, light)
            }
        }
    }
}

/**
 * 流光渐变：中心亮、两翼快速衰减到透明，只作用于文字像素本身（BlendMode.SrcAtop），
 * 不会把整行背景染亮，也不会在文字外留下色块。
 */
private fun shimmerBrush(center: Float, halfBand: Float, highlight: Color): Brush =
    Brush.linearGradient(
        colorStops = arrayOf(
            0f to Color.Transparent,
            0.2f to highlight.copy(alpha = 0.08f),
            0.4f to highlight.copy(alpha = 0.38f),
            0.5f to highlight.copy(alpha = 0.96f),
            0.6f to highlight.copy(alpha = 0.38f),
            0.8f to highlight.copy(alpha = 0.08f),
            1f to Color.Transparent,
        ),
        start = Offset(center - halfBand, 0f),
        end = Offset(center + halfBand, 0f),
    )

/**
 * 文字流光（Text Shimmer）：使用正常 Text 排版（自然处理宽度、省略号与换行，不会越界绘制），
 * 再用 SrcAtop 把「中心亮、两边弱」的流光带叠到文字字形上。动画相位只在绘制阶段读取，
 * 逐帧不重组；静态时保持低饱和灰。
 */
@Composable
internal fun ShimmerSweepText(
    text: String,
    active: Boolean,
    baseColor: Color,
    highlightColor: Color,
    fontSize: TextUnit = 12.5.sp,
    lineHeight: TextUnit = 18.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    fontFamily: FontFamily = FontFamily.Default,
    maxLines: Int = 1,
    modifier: Modifier = Modifier,
) {
    val style = remember(
        baseColor,
        highlightColor,
        active,
        fontSize,
        lineHeight,
        fontWeight,
        fontFamily,
    ) {
        TextStyle(
            color = baseColor,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            // 很淡的一圈字形辉光，和移动高光叠加成「字体发光」，不铺整行背板。
            shadow = if (active) {
                Shadow(
                    color = highlightColor.copy(alpha = 0.26f),
                    offset = Offset.Zero,
                    blurRadius = 6f,
                )
            } else {
                null
            },
        )
    }
    if (!active) {
        // 非运行态直接渲染纯静态 Text：不挂载 rememberInfiniteTransition，不分配离屏图层。
        Text(
            text = text,
            style = style,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "textShimmer")
    val phase = transition.animateFloat(
        initialValue = -0.25f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "textShimmerPhase",
    )
    Text(
        text = text,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            // SrcAtop 必须限制在独立图层内，否则会把文字背后的页面底色也当成目标像素染亮。
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                val width = size.width
                if (width > 0f) {
                    val halfBand = maxOf(width * 0.24f, 30.dp.toPx())
                    val center = phase.value * (width + halfBand * 2f) - halfBand
                    drawRect(
                        brush = shimmerBrush(center, halfBand, highlightColor),
                        size = size,
                        blendMode = BlendMode.SrcAtop,
                    )
                }
            },
    )
}

/**
 * 思考行：
 * - 折叠态固定一行，正文压平后向左匀速滚动，完整显示全部思考内容；
 * - 点一下展开完整 Markdown 全文，再点收起；
 * - 流式/运行中文字叠一层只在字形上流动的「中心亮、两边弱」流光。
 */
@Composable
internal fun DshThinkingRow(
    member: GroupMember.Thinking,
    light: Boolean,
    forceRunning: Boolean = false,
    autoOpen: Boolean = false,
) {
    var open by remember(member.item.key) { mutableStateOf(false) }
    val expanded = open || autoOpen
    val isRunning = member.item.streaming || forceRunning
    val muted = if (isRunning) {
        if (light) Color(0xFF4B5563) else Color(0xFF9CA3AF)
    } else {
        if (light) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    }
    val shimmerHighlight = Color.White
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "thinkChevron",
    )
    val thinkSp = (DshTheme.terminalFontSizeSp - 1f).coerceIn(10f, 19f)
    val lineHeight = (thinkSp * 1.5f).dp
    val bodyText = remember(member.cleanText) {
        member.cleanText.trimEnd()
    }
    val marqueeText = remember(bodyText) {
        flattenReasoningForMarquee(bodyText)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = member.cleanText.isNotBlank()) { open = !open }
            .padding(vertical = 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            val termSp = DshTheme.terminalFontSizeSp
            val subTermSp = (termSp - 0.5f).coerceIn(10f, 20f)
            ShimmerSweepText(
                text = "思考推理",
                active = isRunning,
                baseColor = muted,
                highlightColor = shimmerHighlight,
                fontSize = subTermSp.sp,
                lineHeight = (subTermSp * 1.44f).sp,
                fontWeight = if (isRunning) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (member.cleanText.isNotBlank()) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起思考" else "展开思考",
                    tint = muted.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(15.dp)
                        .graphicsLayer { rotationZ = chevronRot },
                )
            }
        }
        if (bodyText.isNotBlank() && !expanded) {
            ThinkingScrollWindow(
                text = marqueeText,
                color = muted,
                fontSize = thinkSp.sp,
                lineHeight = lineHeight,
                active = isRunning,
                highlightColor = shimmerHighlight,
                modifier = Modifier.padding(top = 3.dp, end = 2.dp),
            )
        }
        AnimatedVisibility(visible = expanded && member.cleanText.isNotBlank()) {
            Column(Modifier.padding(top = 6.dp, end = 2.dp)) {
                MarkdownBody(member.cleanText, streaming = false)
            }
        }
    }
}

private val MARQUEE_FENCE = Regex("```[A-Za-z0-9_+\\-]*")
private val MARQUEE_EMPHASIS = Regex("\\*\\*|__|`")
private val MARQUEE_SPACES = Regex("\\s+")
internal const val MAX_THINKING_MARQUEE_CHARS = 320

/** 单行跑马灯正文：保留全部可读文本，把换行/缩进/代码围栏收成干净的一行。 */
internal fun flattenReasoningForMarquee(raw: String): String =
    raw.replace(MARQUEE_FENCE, " ")
        .replace(MARQUEE_EMPHASIS, "")
        .replace(MARQUEE_SPACES, " ")
        .trim()

/**
 * 限制跑马灯单行排版长度：避免长思考（上万字）在 `unbounded = true` 的单行 Text 中
 * 生成超大字形纹理阻塞主线程；保留尾部最新内容供实时跟踪，点击行即可展开完整正文。
 */
internal fun capMarqueeReasoningText(
    flat: String,
    maxChars: Int = MAX_THINKING_MARQUEE_CHARS,
): String {
    if (maxChars <= 1 || flat.length <= maxChars) return flat
    return "…" + flat.takeLast(maxChars - 1).trimStart()
}

/**
 * 单行思考滚动窗：
 * - 非运行态（历史步骤）：直接静态单行省略，不启动 `withFrameNanos` 循环、不建无限动画、不做无界横排；
 * - 运行态：截取最新窗口内文本在绘制阶段推进 translationX，兼顾实时流动与长会话零掉帧。
 */
@Composable
private fun ThinkingScrollWindow(
    text: String,
    color: Color,
    fontSize: TextUnit,
    lineHeight: Dp,
    active: Boolean,
    highlightColor: Color,
    modifier: Modifier = Modifier,
) {
    val style = remember(color, fontSize, lineHeight, active, highlightColor) {
        TextStyle(
            color = color,
            fontSize = fontSize,
            lineHeight = lineHeight.value.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            shadow = if (active) {
                Shadow(
                    color = highlightColor.copy(alpha = 0.24f),
                    offset = Offset.Zero,
                    blurRadius = 6f,
                )
            } else {
                null
            },
        )
    }
    val boundedText = remember(text) { capMarqueeReasoningText(text) }
    if (!active) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(lineHeight + 2.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = boundedText,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }
    val density = LocalDensity.current
    val textWidthState = remember { mutableFloatStateOf(0f) }
    val viewportWidthState = remember { mutableFloatStateOf(0f) }
    val scrollX = remember { mutableFloatStateOf(0f) }
    val shimmerTransition = rememberInfiniteTransition(label = "thinkMarqueeShimmer")
    val shimmerPhase = shimmerTransition.animateFloat(
        initialValue = -0.25f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "thinkMarqueeShimmerPhase",
    )
    LaunchedEffect(active, boundedText.isNotEmpty()) {
        if (!active || boundedText.isEmpty()) return@LaunchedEffect
        val speedPxPerSec = with(density) { 44.dp.toPx() }
        var offset = 0f
        var lastFrame = 0L
        var holdStart = 0L
        var holdingAtEnd = false
        while (true) {
            val frame = withFrameNanos { it }
            val dt = if (lastFrame == 0L) {
                0f
            } else {
                ((frame - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
            }
            lastFrame = frame
            val limit = (textWidthState.floatValue - viewportWidthState.floatValue).coerceAtLeast(0f)
            if (limit <= 1f) {
                if (scrollX.floatValue != 0f) scrollX.floatValue = 0f
                offset = 0f
                holdingAtEnd = false
                continue
            }
            if (holdingAtEnd) {
                if (frame - holdStart >= 750_000_000L) {
                    holdingAtEnd = false
                    offset = 0f
                    scrollX.floatValue = 0f
                }
            } else {
                offset = (offset + speedPxPerSec * dt).coerceAtMost(limit)
                if (offset != scrollX.floatValue) scrollX.floatValue = offset
                if (offset >= limit - 0.5f) {
                    holdingAtEnd = true
                    holdStart = frame
                }
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(lineHeight + 2.dp)
            .clipToBounds()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .onSizeChanged { viewportWidthState.floatValue = it.width.toFloat() }
            .drawWithContent {
                drawContent()
                val width = size.width
                if (width > 0f) {
                    val halfBand = maxOf(width * 0.26f, 30.dp.toPx())
                    val center = shimmerPhase.value * (width + halfBand * 2f) - halfBand
                    drawRect(
                        brush = shimmerBrush(center, halfBand, highlightColor),
                        size = size,
                        blendMode = BlendMode.SrcAtop,
                    )
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = boundedText,
            style = style,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Visible,
            onTextLayout = { result ->
                val measured = result.size.width.toFloat()
                if (textWidthState.floatValue != measured) textWidthState.floatValue = measured
            },
            modifier = Modifier
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .graphicsLayer { translationX = -scrollX.floatValue },
        )
    }
}

@Composable
internal fun DshContextRow(item: ChatItem, light: Boolean) {
    var open by remember(item.key) { mutableStateOf(false) }
    val muted = if (light) Color(0xFF8C93A1) else Color(0xFF8E95A5)
    val title = if (item.contextKind == "session-reference") "跨会话召回" else "上下文注入"
    val label = item.producerLabel.ifBlank { item.contextKind }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.text.isNotBlank()) { open = !open }
            .padding(vertical = 3.dp),
    ) {
        val ctxSp = (DshTheme.terminalFontSizeSp - 0.5f).coerceIn(10f, 20f)
        Text(
            text = buildString {
                append(title)
                if (label.isNotBlank()) append("  ").append(label)
                if (item.contextDetail.isNotBlank()) append(" · ").append(item.contextDetail)
            },
            fontSize = ctxSp.sp,
            lineHeight = (ctxSp * 1.44f).sp,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        AnimatedVisibility(visible = open && item.text.isNotBlank()) {
            Column(Modifier.padding(top = 5.dp)) {
                Text(
                    item.text,
                    fontSize = (ctxSp - 1f).coerceAtLeast(10f).sp,
                    lineHeight = (ctxSp * 1.42f).sp,
                    fontFamily = FontFamily.Monospace,
                    color = muted,
                )
            }
        }
    }
}

@Composable
internal fun DshToolRow(
    item: ChatItem,
    expandedTools: MutableMap<String, Boolean>,
    light: Boolean,
    depth: Int = 0,
    autoExpand: Boolean = false,
) {
    val info = item.tool ?: return
    val cardKey = "${item.key}:$depth"
    // 完全展开档默认把每条工具详情铺开；用户单条点收后仍以手动状态为准
    val expanded = expandedTools[cardKey] ?: autoExpand
    val activity = DshChatModel.classifyActivity(info.name)
    val title = DshChatModel.toolDisplayTitle(info.name)

    // 标题副行的 detail 必须实时：流式 tool-call 的 arguments 每帧追加，副行文字要跟着更新。
    // liveToolDetail 内部已有 parseJsonObj LRU 缓存，成本低，不做外层 remember。
    val detail = DshChatModel.liveToolDetail(info.name, info.arguments)
    // 错误标识 / 匹配摘要用的卡片较重（会解析整段 output / 匹配数组），用逻辑内容做 key 缓存；
    // arguments.length 纳入 key —— 流式追加参数时重算，避免副行停在旧摘要。
    val cardKeySuffix = "${item.key}|${item.toolStatus}|${item.toolResult.length}|${info.arguments.length}"
    val terminalSub = remember(cardKeySuffix) { DshChatModel.terminalCard(item) }
    val webFetchSub = remember(cardKeySuffix) { DshChatModel.webFetchCard(item) }
    val searchSub = remember(cardKeySuffix) { DshChatModel.searchCard(item) }
    val readSub = remember(cardKeySuffix) { DshChatModel.readCard(item) }
    // 错误态只用轻量判定，避免为折叠行构造完整卡片（连带解析整段 arguments 与 output）。
    val isErrorState = DshChatModel.toolHasError(item)
    val isRunningState = item.toolStatus == ToolStatus.RUNNING || item.toolStatus == ToolStatus.STREAMING
    val glyph = glyphForActivity(activity, isError = isErrorState)

    val muted = if (light) Color(0xFF8C93A1) else Color(0xFF8E95A5)
    val shimmerHighlight = if (light) Color(0xFFFFFFFF) else Color(0xFFE8EBF2)
    val inlineColor = if (isErrorState) TraceErrorRed else muted

    // 仅保留异常/被取消态的精简文字标识；删除“已完成”字样卡片
    val errorInlineTag: String? = when {
        item.toolStatus == ToolStatus.DENIED -> "已拒绝"
        item.toolStatus == ToolStatus.CANCELLED -> "已停止"
        item.toolStatus == ToolStatus.FAILED -> "失败"
        terminalSub != null && terminalSub.exitCode != null && terminalSub.exitCode != 0 -> "退出码 ${terminalSub.exitCode}"
        terminalSub != null && terminalSub.signal != null -> "信号 ${terminalSub.signal}"
        webFetchSub != null && webFetchSub.statusCode != null && webFetchSub.statusCode >= 400 -> "HTTP ${webFetchSub.statusCode}"
        else -> null
    }

    val summarySuffix: String? = when {
        searchSub != null && searchSub.isMatches -> {
            val shown = searchSub.files.sumOf { it.matches.size }
            "${shown}处匹配·${searchSub.files.size}文件"
        }
        searchSub != null -> "${searchSub.paths.size}个路径"
        readSub != null && readSub.totalLines > 0 -> "${readSub.lines.size}/${readSub.totalLines}行"
        else -> null
    }

    val subLine = buildString {
        if (detail.isNotBlank()) append(detail)
        if (summarySuffix != null) {
            if (isNotEmpty()) append(" · ")
            append(summarySuffix)
        }
    }
    // 「运行命令」与命令文本并排单行展示（无线条、无背板、淡灰字；运行中附带左→右字体流光动画）
    val combinedRowText = if (subLine.isNotBlank()) "$title  $subLine" else title

    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "toolChevron",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (depth * 10).dp)
            .clickable { expandedTools[cardKey] = !expanded }
            .padding(vertical = 3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (depth > 0) {
                Icon(
                    imageVector = glyph.imageVector,
                    contentDescription = null,
                    tint = inlineColor,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            val toolRowSp = (DshTheme.terminalFontSizeSp - 0.5f).coerceIn(10f, 20f)
            ShimmerSweepText(
                text = combinedRowText,
                active = isRunningState,
                baseColor = inlineColor,
                highlightColor = shimmerHighlight,
                fontSize = toolRowSp.sp,
                lineHeight = (toolRowSp * 1.44f).sp,
                maxLines = if (expanded) 2 else 1,
                modifier = Modifier.weight(1f),
            )
            if (errorInlineTag != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = errorInlineTag,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TraceErrorRed,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = muted.copy(alpha = 0.8f),
                modifier = Modifier
                    .size(15.dp)
                    .graphicsLayer { rotationZ = chevronRot },
            )
        }

        AnimatedVisibility(visible = expanded) {
            // 正文卡片只在展开时解析；webFetch/search/terminal/read 复用副行已算好的结果，
            // 这里只多解析 webSearch 与 diffs。折叠态完全不进这个分支。
            val webSearch = remember(item) { DshChatModel.webSearchCard(item) }
            val diffs = remember(item) { DshChatModel.diffHunks(item) }
            Column(Modifier.padding(top = 6.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    webSearch != null -> WebSearchBody(webSearch, item.toolResult, light)
                    webFetchSub != null -> WebFetchBody(webFetchSub, item.toolResult, light)
                    searchSub != null -> SearchBody(searchSub, light)
                    terminalSub != null -> TerminalBody(terminalSub, light)
                    readSub != null -> ReadBody(readSub, light)
                    diffs.isNotEmpty() -> DiffBody(diffs, light)
                    else -> GenericToolBody(item, light)
                }
                if (item.subCalls.isNotEmpty()) {
                    Text("嵌套调用 (${item.subCalls.size})", fontSize = 11.5.sp, color = muted)
                    item.subCalls.forEach { sub ->
                        DshToolRow(
                            item = sub,
                            expandedTools = expandedTools,
                            light = light,
                            depth = depth + 1,
                            autoExpand = autoExpand,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebSearchBody(card: DshChatModel.WebSearchCard, fallbackText: String, light: Boolean) {
    val uriHandler = LocalUriHandler.current
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val linkColor = if (light) Color(0xFF0A7CFF) else Color(0xFF8B93FF)
    val sourceBg = if (light) Color(0xFFF6F7FA) else ChipBg

    if (card.queries.isNotEmpty()) {
        Text(
            "搜索词：${card.queries.joinToString(" / ")}",
            fontSize = 12.sp,
            color = muted,
        )
    }
    if (!card.answer.isNullOrBlank()) {
        MarkdownBody(card.answer, streaming = false)
    }
    if (card.sources.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            card.sources.forEach { src ->
                val host = runCatching { URI(src.url).host ?: src.url }.getOrDefault(src.url)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(sourceBg)
                        .clickable { runCatching { uriHandler.openUri(src.url) } }
                        .padding(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            src.title?.takeIf { it.isNotBlank() } ?: host,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = linkColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = linkColor, modifier = Modifier.size(13.dp))
                    }
                    Text(
                        buildString {
                            append(host)
                            if (!src.publishedAt.isNullOrBlank()) append(" · ").append(src.publishedAt)
                        },
                        fontSize = 11.sp,
                        color = muted,
                    )
                    if (!src.snippet.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(src.snippet, fontSize = 12.sp, lineHeight = 17.sp, color = textColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (card.truncated) {
            Text("来源列表已截断", fontSize = 11.sp, color = muted)
        }
    } else if (card.answer.isNullOrBlank()) {
        Text(fallbackText.ifBlank { "未找到结果" }, fontSize = 12.sp, color = muted)
    }
}

@Composable
private fun WebFetchBody(card: DshChatModel.WebFetchCard, contentText: String, light: Boolean) {
    val uriHandler = LocalUriHandler.current
    val linkColor = if (light) Color(0xFF0A7CFF) else Color(0xFF8B93FF)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable { runCatching { uriHandler.openUri(card.url) } },
    ) {
        Text(
            card.url,
            fontSize = 12.5.sp,
            color = linkColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = linkColor, modifier = Modifier.size(14.dp))
    }
    if (contentText.isNotBlank()) {
        val preview = if (contentText.length > 2000) contentText.take(2000) + "\n… (已截断)" else contentText
        Text(preview, fontSize = 12.sp, lineHeight = 18.sp, color = textColor)
    }
    if (card.truncated) {
        Text("内容已截断", fontSize = 11.sp, color = muted)
    }
}

@Composable
private fun SearchBody(card: DshChatModel.SearchCard, light: Boolean) {
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val codeSp = DshTheme.codeFontSizeSp
    if (card.isMatches) {
        if (card.files.isEmpty()) {
            Text("无结果", fontSize = codeSp.sp, color = muted)
            return
        }
        card.files.take(20).forEach { fg ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(fg.path, fontSize = codeSp.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = textColor)
                fg.matches.take(8).forEach { m ->
                    Text(
                        "${m.lineNumber}: ${m.line.trim()}",
                        fontSize = (codeSp - 0.5f).coerceAtLeast(10f).sp,
                        fontFamily = FontFamily.Monospace,
                        color = muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    } else {
        if (card.paths.isEmpty()) {
            Text("无结果", fontSize = codeSp.sp, color = muted)
            return
        }
        card.paths.take(30).forEach { p ->
            Text(p, fontSize = (codeSp - 0.5f).coerceAtLeast(10f).sp, fontFamily = FontFamily.Monospace, color = textColor)
        }
    }
    if (card.truncated) {
        Text("结果已截断（共 ${card.total} 项）", fontSize = 11.sp, color = muted)
    }
}

@Composable
private fun TerminalBody(card: DshChatModel.TerminalCard, light: Boolean) {
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val cmdBg = if (light) Color(0xFFF3F4F6) else CodeBg
    val termSp = DshTheme.terminalFontSizeSp
    val outSp = (termSp - 0.5f).coerceAtLeast(10f)

    if (!card.cwd.isNullOrBlank()) {
        Text("目录: ${card.cwd}", fontSize = (termSp - 1.5f).coerceAtLeast(10f).sp, fontFamily = FontFamily.Monospace, color = muted)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(cmdBg)
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        Text("$ ${card.command}", fontSize = termSp.sp, lineHeight = (termSp * 1.45f).sp, fontFamily = FontFamily.Monospace, color = textColor)
    }
    if (card.output.isNotBlank()) {
        val out = if (card.output.length > 3000) card.output.take(3000) + "\n… (已截断)" else card.output
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            Text(out, fontSize = outSp.sp, lineHeight = (outSp * 1.48f).sp, fontFamily = FontFamily.Monospace, color = muted)
        }
    } else if (!card.running) {
        Text("无输出", fontSize = outSp.sp, color = muted)
    }
}

@Composable
private fun ReadBody(card: DshChatModel.ReadCard, light: Boolean) {
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val codeSp = DshTheme.codeFontSizeSp
    Text("${card.path} · 共 ${card.totalLines} 行", fontSize = (codeSp - 0.5f).coerceAtLeast(10f).sp, fontFamily = FontFamily.Monospace, color = muted)
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        card.lines.take(40).forEach { ln ->
            Text(
                "${ln.number.toString().padStart(4)}  ${ln.text}",
                fontSize = codeSp.sp,
                lineHeight = (codeSp * 1.48f).sp,
                fontFamily = FontFamily.Monospace,
                color = textColor,
            )
        }
    }
}

@Composable
private fun DiffBody(hunks: List<DshChatModel.DiffHunk>, light: Boolean) {
    val delBg = Color(0xFFC62828).copy(alpha = 0.14f)
    val addBg = Color(0xFF2E7D32).copy(alpha = 0.14f)
    val delFg = if (light) Color(0xFFB91C1C) else Color(0xFFE57373)
    val addFg = if (light) Color(0xFF15803D) else Color(0xFF81C784)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val codeSp = DshTheme.codeFontSizeSp

    hunks.forEach { hunk ->
        Text(hunk.path, fontSize = codeSp.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = muted)
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            hunk.oldText?.lines()?.take(20)?.forEach { line ->
                Text(
                    "- $line",
                    fontSize = codeSp.sp,
                    lineHeight = (codeSp * 1.48f).sp,
                    fontFamily = FontFamily.Monospace,
                    color = delFg,
                    modifier = Modifier.fillMaxWidth().background(delBg).padding(horizontal = 4.dp),
                )
            }
            hunk.newText.lines().take(25).forEach { line ->
                Text(
                    "+ $line",
                    fontSize = codeSp.sp,
                    lineHeight = (codeSp * 1.48f).sp,
                    fontFamily = FontFamily.Monospace,
                    color = addFg,
                    modifier = Modifier.fillMaxWidth().background(addBg).padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun GenericToolBody(item: ChatItem, light: Boolean) {
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9BA0AF)
    val textColor = if (light) Color(0xFF1F2329) else Color(0xFFE8E8F0)
    val codeSp = DshTheme.codeFontSizeSp
    val args = item.tool?.arguments
    if (!args.isNullOrBlank()) {
        Text(
            prettyArgs(args),
            fontSize = codeSp.sp,
            lineHeight = (codeSp * 1.48f).sp,
            fontFamily = FontFamily.Monospace,
            color = muted,
        )
    }
    if (item.toolErrorMessage.isNotBlank()) {
        Text(
            item.toolErrorMessage,
            fontSize = codeSp.sp,
            color = if (light) Color(0xFFDC2626) else Color(0xFFEF5350),
        )
    }
    if (item.toolResult.isNotBlank()) {
        if (!args.isNullOrBlank()) HorizontalDivider()
        val res = if (item.toolResult.length > 2500) item.toolResult.take(2500) + "\n… (已截断)" else item.toolResult
        Text(res, fontSize = codeSp.sp, lineHeight = (codeSp * 1.48f).sp, fontFamily = FontFamily.Monospace, color = textColor)
    }
}
