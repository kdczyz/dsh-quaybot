package com.dsh.remote.ui.screens.chat

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.R
import com.dsh.remote.gateway.LiveSession

/** 纯函数：解析工作区展示名称（优先使用工作区友好标题，否则取末级目录名）。 */
internal fun resolveWorkspaceDisplayLabel(
    cwd: String,
    workspaces: List<Pair<String, String>>,
): String {
    val normalized = cwd.trim().trimEnd('/')
    if (normalized.isEmpty()) return "选择工作区"
    val matched = workspaces.firstOrNull { it.second.trim().trimEnd('/') == normalized }?.first?.trim()
    if (!matched.isNullOrBlank()) return matched
    return normalized.substringAfterLast('/').ifBlank { normalized }
}

private val HeroEntranceEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/**
 * 新建空白会话极简 Hero 页：
 * 只保留最核心的三层居中构图，与顶栏白瓷圆按钮、底栏悬浮输入胶囊材质完全统一：
 * 1. 小巧精致的悬浮圆角方星芒徽章（背后一抹极柔单色微光，无多余线条）；
 * 2. 干净克制的主标题「探索未至之境」与一行当前模式副标；
 * 3. 一体式双段悬浮胶囊（左：工作区，右：工作模式），去除了冗长前缀与多余卡片。
 */
@Composable
internal fun DshEmptyHero(
    sessionReady: Boolean,
    cwd: String,
    light: Boolean,
    workspaces: List<Pair<String, String>> = emptyList(),
    agentPresets: List<LiveSession.AgentPresetItem> = emptyList(),
    /** 预设目录是否已成功同步过网关（已同步后即使为空也不再展示内置占位）。 */
    presetsSynced: Boolean = false,
    selectedPresetId: String = "standard",
    onSelectWorkspace: ((String) -> Unit)? = null,
    onSelectPreset: ((String) -> Unit)? = null,
    /** 打开预设选择器时向网关重新拉目录（三处签名共用，默认不刷新）。 */
    onRefreshPresets: (() -> Unit)? = null,
    hostDirectoryListing: LiveSession.HostDirectoryListing? = null,
    hostDirectoryLoading: Boolean = false,
    hostDirectoryError: String? = null,
    onBrowseHostDirectory: (String?) -> Unit = {},
    onCreateHostDirectory: (parentPath: String, name: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var showWorkspacePicker by remember { mutableStateOf(false) }
    var showPresetPicker by remember { mutableStateOf(false) }

    // 网关目录优先：已同步过就照网关展示（含空），只有从未同步成功时才用内置占位
    val presets = when {
        agentPresets.isNotEmpty() -> agentPresets
        presetsSynced -> emptyList()
        else -> fallbackAgentPresets(selectedPresetId)
    }
    val activePreset = presets.firstOrNull { it.id == selectedPresetId } ?: presets.firstOrNull()
    val presetLabel = presetDisplayName(activePreset, selectedPresetId)
    val presetDesc = activePreset?.let { presetDescription(it) }
        ?.takeIf { it.isNotBlank() }
        ?: "输入任务或提问开始对话"
    val wsLabel = resolveWorkspaceDisplayLabel(cwd, workspaces)

    if (showWorkspacePicker && onSelectWorkspace != null) {
        HostDirectoryBrowserDialog(
            title = "选择工作区目录",
            confirmLabel = "使用此目录",
            initialPath = cwd.takeIf { it.isNotBlank() },
            recentWorkspaces = workspaces,
            listing = hostDirectoryListing,
            loading = hostDirectoryLoading,
            error = hostDirectoryError,
            onBrowsePath = onBrowseHostDirectory,
            onCreateDirectory = onCreateHostDirectory,
            onConfirmPath = { selectedPath ->
                showWorkspacePicker = false
                onSelectWorkspace(selectedPath)
            },
            onDismiss = { showWorkspacePicker = false },
        )
    }

    if (showPresetPicker && onSelectPreset != null) {
        // 与侧栏同一套底部抽屉：空会话页的模式切换也直接读网关目录
        AgentPresetPickerSheet(
            presets = presets,
            activePresetId = selectedPresetId,
            title = "选择工作模式（Agent 预设）",
            onSelect = { presetId ->
                showPresetPicker = false
                onSelectPreset(presetId)
            },
            onDismiss = { showPresetPicker = false },
            onRefresh = { onRefreshPresets?.invoke() },
        )
    }

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val entrance by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 280, easing = HeroEntranceEasing),
        label = "emptyHeroEntrance",
    )

    val titleColor = if (light) Color(0xFF181C24) else Color(0xFFF0F2F7)
    val subColor = if (light) Color(0xFF838A96) else Color(0xFF8E96A8)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawSubtleAmbientGlow(light = light) }
            .padding(horizontal = 24.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .padding(bottom = 18.dp)
                .graphicsLayer {
                    alpha = 0.3f + 0.7f * entrance
                    translationY = (1f - entrance) * 10f
                },
        ) {
            MinimalHeroEmblem(
                light = light,
                busy = !sessionReady,
                brand = AgentBrand.DSH,
            )

            Spacer(Modifier.height(16.dp))

            Text(
                text = if (sessionReady) "探索未至之境" else "正在连接网关…",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                color = titleColor,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(6.dp))

            if (!sessionReady) {
                Text(
                    text = "正在建立远程 DSH 会话通道",
                    fontSize = 13.sp,
                    color = subColor,
                    textAlign = TextAlign.Center,
                )
            } else {
                AnimatedContent(
                    targetState = presetDesc,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "heroSubtitle",
                ) { desc ->
                    Text(
                        text = desc,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = subColor,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 280.dp),
                    )
                }

                if (onSelectWorkspace != null || onSelectPreset != null) {
                    Spacer(Modifier.height(20.dp))
                    UnifiedContextPill(
                        light = light,
                        workspaceLabel = wsLabel,
                        presetLabel = presetLabel,
                        showWorkspace = onSelectWorkspace != null,
                        showPreset = onSelectPreset != null,
                        onWorkspaceClick = { showWorkspacePicker = true },
                        onPresetClick = {
                            showPresetPicker = true
                            onRefreshPresets?.invoke()
                        },
                    )
                } else if (cwd.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = wsLabel,
                        fontSize = 12.5.sp,
                        color = subColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Codex / Antigravity 新建会话页的统一 Hero：
 * 与 DSH 空会话页共用同一套三层居中构图——官方品牌徽章、主副标题、一体式工作区/模式胶囊，
 * 并复用同一份远程目录浏览与选择交互。
 */
@Composable
internal fun AgentNewChatHero(
    brand: AgentBrand,
    light: Boolean,
    subtitle: String,
    workspaceLabel: String,
    modeLabel: String,
    busy: Boolean = false,
    isError: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    workspacePath: String = "",
    recentWorkspaces: List<Pair<String, String>> = emptyList(),
    onSelectWorkspace: ((String) -> Unit)? = null,
    onSelectMode: (() -> Unit)? = null,
    hostDirectoryListing: LiveSession.HostDirectoryListing? = null,
    hostDirectoryLoading: Boolean = false,
    hostDirectoryError: String? = null,
    onBrowseHostDirectory: (String?) -> Unit = {},
    onCreateHostDirectory: (parentPath: String, name: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var showWorkspacePicker by remember { mutableStateOf(false) }

    if (showWorkspacePicker && onSelectWorkspace != null) {
        HostDirectoryBrowserDialog(
            title = "选择工作区目录",
            confirmLabel = "使用此目录",
            initialPath = workspacePath.takeIf { it.isNotBlank() },
            recentWorkspaces = recentWorkspaces,
            listing = hostDirectoryListing,
            loading = hostDirectoryLoading,
            error = hostDirectoryError,
            onBrowsePath = onBrowseHostDirectory,
            onCreateDirectory = onCreateHostDirectory,
            onConfirmPath = { selectedPath ->
                showWorkspacePicker = false
                onSelectWorkspace(selectedPath)
            },
            onDismiss = { showWorkspacePicker = false },
        )
    }

    val titleColor = if (light) Color(0xFF181C24) else Color(0xFFF0F2F7)
    val subColor = if (light) Color(0xFF838A96) else Color(0xFF8E96A8)
    val showPill = !busy && !isError && (onSelectWorkspace != null || onSelectMode != null)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawSubtleAmbientGlow(light = light, isError = isError) }
            .padding(horizontal = 24.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .padding(bottom = 18.dp),
        ) {
            MinimalHeroEmblem(
                light = light,
                busy = busy,
                isError = isError,
                brand = brand,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "探索未至之境",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                color = titleColor,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = subColor,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 280.dp),
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LinkBlue,
                        contentColor = Color.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(
                        defaultElevation = 0.dp,
                        pressedElevation = 0.dp,
                    ),
                    modifier = Modifier.height(40.dp),
                ) {
                    Text(
                        text = actionLabel,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
            } else if (showPill) {
                Spacer(Modifier.height(20.dp))
                UnifiedContextPill(
                    light = light,
                    workspaceLabel = workspaceLabel.ifBlank { "选择工作区" },
                    presetLabel = modeLabel,
                    showWorkspace = onSelectWorkspace != null,
                    showPreset = onSelectMode != null,
                    onWorkspaceClick = { showWorkspacePicker = true },
                    onPresetClick = { onSelectMode?.invoke() },
                )
            }
        }
    }
}

/**
 * 未连接主机 / 连接异常时的统一极简引导页：与 [DshEmptyHero] 保持同一套克制三层视觉。
 */
@Composable
internal fun GatewayDisconnectedHero(
    light: Boolean,
    title: String = "探索未至之境",
    subtitle: String,
    actionLabel: String? = null,
    isError: Boolean = false,
    busy: Boolean = false,
    brand: AgentBrand = AgentBrand.DSH,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val titleColor = if (light) Color(0xFF181C24) else Color(0xFFF0F2F7)
    val subColor = if (light) Color(0xFF838A96) else Color(0xFF8E96A8)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawSubtleAmbientGlow(light = light, isError = isError) }
            .padding(horizontal = 24.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .padding(bottom = 18.dp),
        ) {
            MinimalHeroEmblem(
                light = light,
                busy = busy,
                isError = isError,
                customIconRes = if (!busy && !isError && actionLabel != null) R.drawable.ic_sb_devices else null,
                brand = brand,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = title,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                color = titleColor,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = subColor,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LinkBlue,
                        contentColor = Color.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(
                        defaultElevation = 0.dp,
                        pressedElevation = 0.dp,
                    ),
                    modifier = Modifier.height(40.dp),
                ) {
                    Text(
                        text = actionLabel,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
            }
        }
    }
}

/** 极淡单一柔光背景：无额外装饰线条，只在中心点缀一点通透呼吸感。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSubtleAmbientGlow(
    light: Boolean,
    isError: Boolean = false,
) {
    val center = Offset(size.width * 0.5f, size.height * 0.44f)
    val radius = size.minDimension * 0.62f
    val glow = when {
        isError && light -> Color(0xFFEF4444).copy(alpha = 0.055f)
        isError && !light -> Color(0xFFEF4444).copy(alpha = 0.11f)
        light -> Color(0xFF0A7CFF).copy(alpha = 0.055f)
        else -> Color(0xFF3B82F6).copy(alpha = 0.10f)
    }
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(glow, Color.Transparent),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}

/** 小巧克制的 44dp 圆角方白瓷徽章。 */
@Composable
private fun MinimalHeroEmblem(
    light: Boolean,
    busy: Boolean = false,
    isError: Boolean = false,
    @DrawableRes customIconRes: Int? = null,
    brand: AgentBrand = AgentBrand.DSH,
) {
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        light -> Color(0xFFFFFFFF)
        else -> SurfaceWhite
    }
    val border = when {
        isError && light -> Color(0xFFFCA5A5).copy(alpha = 0.6f)
        isError && !light -> Color(0xFFEF4444).copy(alpha = 0.38f)
        light -> Color.Black.copy(alpha = 0.055f)
        else -> BorderLight
    }
    val shadowColor = when {
        isError -> Color(0xFFEF4444).copy(alpha = if (light) 0.16f else 0.28f)
        light -> Color(0xFF0F172A).copy(alpha = 0.08f)
        else -> Color.Black.copy(alpha = 0.34f)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .shadow(
                elevation = if (light) 8.dp else 10.dp,
                shape = shape,
                ambientColor = shadowColor,
                spotColor = shadowColor,
            )
            .clip(shape)
            .background(bg)
            .border(width = 1.dp, color = border, shape = shape),
    ) {
        when {
            busy -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = LinkBlue,
                )
            }
            customIconRes != null -> {
                Icon(
                    painter = painterResource(id = customIconRes),
                    contentDescription = null,
                    tint = LinkBlue,
                    modifier = Modifier.size(20.dp),
                )
            }
            isError -> {
                Icon(
                    painter = painterResource(id = R.drawable.ic_sb_cloud_off),
                    contentDescription = null,
                    tint = Color(0xFFEF4444),
                    modifier = Modifier.size(20.dp),
                )
            }
            else -> {
                AgentBrandMark(brand = brand, light = light, size = 24.dp)
            }
        }
    }
}

/**
 * 一体式双段悬浮胶囊：
 * 把工作区与工作模式整合在同一枚白瓷（深色墨灰）悬浮胶囊内，中线轻隔、语义清晰，
 * 视觉上与顶部圆形按钮及底部悬浮输入胶囊完全同源。
 */
@Composable
private fun UnifiedContextPill(
    light: Boolean,
    workspaceLabel: String,
    presetLabel: String,
    showWorkspace: Boolean,
    showPreset: Boolean,
    onWorkspaceClick: () -> Unit,
    onPresetClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    val bg = if (light) Color(0xFFFFFFFF) else SurfaceWhite
    val border = if (light) Color.Black.copy(alpha = 0.06f) else BorderLight
    val divider = if (light) Color(0xFFE6EAF0) else BorderLight
    val shadowColor = if (light) Color(0xFF0F172A).copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.34f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .shadow(
                elevation = if (light) 8.dp else 10.dp,
                shape = shape,
                ambientColor = shadowColor,
                spotColor = shadowColor,
            )
            .clip(shape)
            .background(bg)
            .border(width = 1.dp, color = border, shape = shape)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        if (showWorkspace) {
            ContextPillSegment(
                light = light,
                label = workspaceLabel,
                iconRes = R.drawable.ic_sb_folder_open,
                iconTint = if (light) Color(0xFF0A7CFF) else Color(0xFF60A5FA),
                contentDescription = "切换工作区",
                maxLabelWidth = 132.dp,
                onClick = onWorkspaceClick,
            )
        }
        if (showWorkspace && showPreset) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(16.dp)
                    .background(divider),
            )
        }
        if (showPreset) {
            ContextPillSegment(
                light = light,
                label = presetLabel,
                iconRes = R.drawable.ic_sb_preset,
                iconTint = if (light) Color(0xFF5B5CE6) else Color(0xFFA5B4FC),
                contentDescription = "切换工作模式",
                maxLabelWidth = 116.dp,
                onClick = onPresetClick,
            )
        }
    }
}

@Composable
private fun ContextPillSegment(
    light: Boolean,
    label: String,
    @DrawableRes iconRes: Int,
    iconTint: Color,
    contentDescription: String,
    maxLabelWidth: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val segBg by animateColorAsState(
        targetValue = when {
            pressed && light -> Color(0xFFF2F5FA)
            pressed && !light -> Color.White.copy(alpha = 0.07f)
            else -> Color.Transparent
        },
        animationSpec = tween(130),
        label = "pillSegmentBg",
    )
    val textColor = if (light) Color(0xFF232832) else Color(0xFFEAECEF)
    val chevronColor = if (light) Color(0xFF9AA1AE) else Color(0xFF7B8396)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(segBg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = maxLabelWidth),
        )
        Spacer(Modifier.width(3.dp))
        Icon(
            painter = painterResource(id = R.drawable.ic_sb_chevron_down),
            contentDescription = contentDescription,
            tint = chevronColor,
            modifier = Modifier.size(13.dp),
        )
    }
}
