package com.dsh.remote.ui.screens.chat

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.UploadFile
import com.dsh.remote.gateway.BotModeModelSync
import com.dsh.remote.gateway.VaultLoginMethod
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.ui.GatewayViewModel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs

/** BOT 模式独立设置页。普通模式的模型、权限、插件等 DSH 设置不出现在这里。 */
private enum class BotSettingsPage(val title: String) {
    HOME("BOT 设置"),
    OVERVIEW("BOT 概览"),
    SCREEN("虚拟屏"),
    ROUTINES("定时任务与产物"),
    VAULT("密码箱"),
    SYSTEM("系统与网关"),
}

// ── 设计令牌：分类色只用于图标底片与状态，正文仍由主题的 TextWhite/TextGray 承担 ──
private val AccentBlue: Color get() = if (DshTheme.isLight) Color(0xFF3B7BFF) else Color(0xFF5B8DFF)
private val AccentTeal: Color get() = if (DshTheme.isLight) Color(0xFF12A594) else Color(0xFF2BBFAB)
private val AccentAmber: Color get() = if (DshTheme.isLight) Color(0xFFE08A00) else Color(0xFFF2A33C)
private val AccentViolet: Color get() = if (DshTheme.isLight) Color(0xFF8B5CF6) else Color(0xFFA78BFA)
private val AccentSlate: Color get() = if (DshTheme.isLight) Color(0xFF64748B) else Color(0xFF94A3B8)
private val StatusGreen: Color get() = if (DshTheme.isLight) Color(0xFF1FA97A) else Color(0xFF35C893)
private val StatusWarn: Color get() = if (DshTheme.isLight) Color(0xFFE08A00) else Color(0xFFF0A83C)
private val StatusDanger: Color get() = if (DshTheme.isLight) Color(0xFFE5484D) else Color(0xFFFF6B6E)

/** 悬浮账号胶囊压在这一层上面，滚动内容底部必须让出净空。 */
private val HomeBottomInset = 104.dp
private val PageBottomInset = 92.dp

@Composable
internal fun BotSettingsScreen(
    vm: GatewayViewModel,
    onClose: () -> Unit,
) {
    var page by remember { mutableStateOf(BotSettingsPage.HOME) }
    var editingBot by remember { mutableStateOf(false) }
    val state = vm.botModeState
    val activeBot = vm.activeBot()

    BackHandler(enabled = page != BotSettingsPage.HOME) { page = BotSettingsPage.HOME }
    LaunchedEffect(Unit) {
        vm.refreshBotMode()
        vm.refreshBotModels()
        vm.refreshBotSystemConfig()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack),
    ) {
        BotSettingsTopBar(
            title = page.title,
            isHome = page == BotSettingsPage.HOME,
            loading = vm.botModeLoading || vm.botSystemConfigLoading,
            onBack = { if (page == BotSettingsPage.HOME) onClose() else page = BotSettingsPage.HOME },
            onRefresh = {
                vm.refreshBotMode()
                if (page == BotSettingsPage.VAULT) vm.refreshVaultEntries() else vm.refreshBotSystemConfig()
            },
        )
        AnimatedContent(
            targetState = page,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                fadeIn(tween(durationMillis = 180)) togetherWith fadeOut(tween(durationMillis = 120))
            },
            label = "botSettingsPageSwitch",
        ) { current ->
            when (current) {
                BotSettingsPage.HOME -> BotSettingsHome(
                    vm = vm,
                    bot = activeBot,
                    onOpen = { page = it },
                )
                BotSettingsPage.OVERVIEW -> BotOverviewSettings(
                    vm = vm,
                    state = state,
                    activeBot = activeBot,
                    onEdit = { editingBot = true },
                )
                BotSettingsPage.SCREEN -> BotScreenSettings(vm = vm, bot = activeBot)
                BotSettingsPage.ROUTINES -> BotRoutineSettings(vm = vm, bot = activeBot)
                BotSettingsPage.VAULT -> VaultSettings(vm = vm)
                BotSettingsPage.SYSTEM -> BotSystemSettings(vm = vm)
            }
        }
    }

    if (editingBot && activeBot != null) {
        BotEditorDialog(
            initialBot = activeBot,
            sections = state?.sections.orEmpty(),
            modelCatalog = vm.botModelCatalog,
            avatarCatalog = vm.botAvatarCatalog,
            onSave = { botId, draft ->
                vm.saveBot(botId, draft) { editingBot = false }
            },
            onDismiss = { editingBot = false },
        )
    }
}

// ─────────────────────────────── 顶部栏 ───────────────────────────────

@Composable
private fun BotSettingsTopBar(
    title: String,
    isHome: Boolean,
    loading: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SoftIconButton(
                icon = if (isHome) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = if (isHome) "关闭" else "返回",
                onClick = onBack,
            )
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextWhite,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isHome) "网关 · 虚拟屏 · 任务" else "BOT 设置",
                    color = TextGray,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                )
            }
            SoftIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                onClick = onRefresh,
                tint = if (loading) LinkBlue else TextGray,
                loading = loading,
            )
        }
        HorizontalDivider(color = BorderLight.copy(alpha = 0.55f))
    }
}

@Composable
private fun SoftIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    tint: Color = TextWhite.copy(alpha = 0.82f),
    loading: Boolean = false,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.95f else 0.75f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp, color = LinkBlue)
        } else {
            Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(19.dp))
        }
    }
}

// ─────────────────────────────── HOME ───────────────────────────────

@Composable
private fun BotSettingsHome(
    vm: GatewayViewModel,
    bot: BotModeModels.BotInfo?,
    onOpen: (BotSettingsPage) -> Unit,
) {
    val snapshot = vm.botModeState
    val screen = bot?.let { snapshot?.screens?.get(it.id) }
    val approvalCount = snapshot?.approvals.orEmpty().count { it.botId == bot?.id }
    val routines = snapshot?.routines.orEmpty().filter { it.botId == bot?.id }
    val enabledRoutines = routines.count { it.enabled }

    val screenLabel = when {
        screen == null || !screen.isRunning -> "未启动"
        screen.isFrozen -> "已冻结"
        screen.needsHuman -> "待接管"
        else -> "运行中"
    }
    val screenTint = when {
        screen == null || !screen.isRunning -> TextGray
        screen.isFrozen || screen.needsHuman -> StatusWarn
        else -> StatusGreen
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        BotHeroCard(
            bot = bot,
            screen = screen,
            approvalCount = approvalCount,
            onOpen = { onOpen(BotSettingsPage.OVERVIEW) },
        )
        BotSettingsSection("BOT 功能") {
            BotNavRow(
                icon = Icons.Rounded.Tune,
                accent = AccentBlue,
                title = "BOT 概览",
                subtitle = "人格、模型与审批策略",
                onClick = { onOpen(BotSettingsPage.OVERVIEW) },
            )
            BotRowDivider()
            BotNavRow(
                icon = Icons.Rounded.Computer,
                accent = AccentTeal,
                title = "虚拟屏",
                subtitle = "运行状态、画质与接管",
                trailing = screenLabel,
                trailingColor = screenTint,
                onClick = { onOpen(BotSettingsPage.SCREEN) },
            )
            BotRowDivider()
            BotNavRow(
                icon = Icons.Rounded.Schedule,
                accent = AccentAmber,
                title = "定时任务与产物",
                subtitle = "cron 任务与交付物",
                trailing = if (routines.isEmpty()) "无任务" else "$enabledRoutines/${routines.size} 启用",
                onClick = { onOpen(BotSettingsPage.ROUTINES) },
            )
        }
        BotSettingsSection("DSH-BOT 服务") {
            BotNavRow(
                icon = Icons.Rounded.Lock,
                accent = AccentViolet,
                title = "密码箱",
                subtitle = "来源、账号与使用记录",
                trailing = if (vm.vaultEntries.isEmpty()) "查看" else "${vm.vaultEntries.size} 条",
                onClick = { onOpen(BotSettingsPage.VAULT) },
            )
            BotRowDivider()
            BotNavRow(
                icon = Icons.Rounded.Settings,
                accent = AccentSlate,
                title = "系统与网关",
                subtitle = "系统信息、监控与推送",
                onClick = { onOpen(BotSettingsPage.SYSTEM) },
            )
        }
        vm.botModeError?.takeIf { it.isNotBlank() }?.let { BotErrorNote(it) }
        Text(
            text = "这里只管理 BOT 及其虚拟屏、任务和 dsh-bot 网关。普通对话的模型、权限和插件仍在普通模式设置中。",
            color = TextGray.copy(alpha = 0.9f),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp),
        )
        Spacer(Modifier.height(HomeBottomInset))
    }
}

/** 主卡：用动态 bot 形象承担身份，替代原先的机器人图标。 */
@Composable
private fun BotHeroCard(
    bot: BotModeModels.BotInfo?,
    screen: BotModeModels.BotScreenStatus?,
    approvalCount: Int,
    onOpen: () -> Unit,
) {
    val status = when {
        bot == null -> "未选择" to TextGray
        approvalCount > 0 -> "等待确认" to StatusWarn
        bot.running -> "运行中" to StatusGreen
        bot.queued > 0 -> "排队 ${bot.queued}" to StatusWarn
        screen?.needsHuman == true -> "待人工接管" to StatusWarn
        else -> "空闲" to TextGray
    }
    val prefs = remember(bot?.id, bot?.avatar, bot?.color) {
        bot?.effectiveAvatarPrefs() ?: BotAvatarPrefs()
    }
    val stateKey = when {
        approvalCount > 0 -> "blocked"
        bot?.running == true -> "working"
        (bot?.queued ?: 0) > 0 -> "thinking"
        else -> "idle"
    }
    val accent = parseBotColor(prefs.color)
    val shape = RoundedCornerShape(22.dp)

    Surface(
        color = SurfaceWhite,
        shape = shape,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.9f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(enabled = bot != null, onClick = onOpen),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BotAvatarHero(prefs = prefs, stateKey = stateKey, accent = accent, statusColor = status.second, dim = bot == null)
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = bot?.name ?: "尚未选择 BOT",
                    color = if (bot == null) TextGray else TextWhite,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusChip(status.first, status.second, pulsing = status.second == StatusGreen)
                    ModelChip(bot?.model?.displayLabel ?: "选择 BOT 后显示模型")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = bot?.role?.ifBlank { "未设置角色" } ?: "先在 BOT 模式创建或选择一个 BOT",
                    color = TextGray,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.9f else 0.7f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = TextGray,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

/** 主卡头像：软色晕 + 动态形象 + 右下状态点。 */
@Composable
private fun BotAvatarHero(
    prefs: BotAvatarPrefs,
    stateKey: String,
    accent: Color,
    statusColor: Color,
    dim: Boolean,
) {
    Box(modifier = Modifier.size(62.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.03f)),
                    ),
                ),
        )
        BotAvatarView(
            prefs = prefs,
            stateKey = stateKey,
            animated = !dim,
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .alpha(if (dim) 0.35f else 1f),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(16.dp)
                .clip(CircleShape)
                .background(SurfaceWhite),
            contentAlignment = Alignment.Center,
        ) {
            if (statusColor == StatusGreen) PulsingDot(statusColor, size = 9.dp)
            else Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor))
        }
    }
}

@Composable
private fun StatusChip(text: String, color: Color, pulsing: Boolean = false) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (pulsing) PulsingDot(color, size = 6.dp) else Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(text, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ModelChip(text: String) {
    Box(
        modifier = Modifier
            .widthIn(max = 124.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(ChipBg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = TextGray,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PulsingDot(color: Color, size: androidx.compose.ui.unit.Dp) {
    val transition = rememberInfiniteTransition(label = "botStatusPulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "botStatusPulseAlpha",
    )
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = alpha)))
}

// ─────────────────────────────── 分组与行 ───────────────────────────────

@Composable
private fun BotSettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Row(
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(width = 3.dp, height = 11.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(LinkBlue.copy(alpha = 0.8f)),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = title,
                color = TextGray,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
            )
        }
        Surface(
            color = SurfaceWhite,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun BotNavRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    trailing: String? = null,
    trailingColor: Color = TextGray,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = if (DshTheme.isLight) 0.10f else 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = TextWhite,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = TextGray,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Text(trailing, color = trailingColor, fontSize = 10.5.sp, maxLines = 1)
        }
        Spacer(Modifier.width(3.dp))
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = TextGray.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun BotRowDivider() {
    HorizontalDivider(
        color = BorderLight.copy(alpha = 0.55f),
        modifier = Modifier.padding(start = 59.dp, end = 13.dp),
    )
}

@Composable
private fun BotErrorNote(text: String) {
    Surface(
        color = StatusDanger.copy(alpha = 0.10f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = StatusDanger, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, color = StatusDanger, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
    }
}

// ─────────────────────────────── 概览 ───────────────────────────────

@Composable
private fun BotOverviewSettings(
    vm: GatewayViewModel,
    state: BotModeModels.BotModeSnapshot?,
    activeBot: BotModeModels.BotInfo?,
    onEdit: () -> Unit,
) {
    val bots = state?.visibleBots.orEmpty()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        if (bots.isEmpty()) {
            Text(
                "暂无 BOT，请返回 BOT 聊天页创建。",
                color = TextGray,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        } else {
            BotOverviewSwitcher(
                bots = bots,
                activeBotId = activeBot?.id,
                onSelect = { vm.selectBot(it.id) },
            )
        }
        if (activeBot != null) {
            BotSettingsCard {
                BotInfoRow("名称", activeBot.name)
                BotInfoRow("角色", activeBot.role.ifBlank { "未设置" })
                BotInfoRow("模型", activeBot.model.displayLabel)
                BotInfoRow("思考强度", activeBot.model.reasoningEffort.ifBlank { "模型默认" })
                BotInfoRow("审批策略", BotModeModelSync.approvalPolicyLabel(activeBot.approvalPolicy))
                BotInfoRow("工作目录", activeBot.dir.ifBlank { "由 dsh-bot 分配" })
                BotInfoRow("会话", activeBot.sessionId.ifBlank { "等待分配" })
                if (activeBot.lastError.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    BotErrorNote("最近错误：${activeBot.lastError}")
                }
                if (activeBot.instructions.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("人格与指令", color = TextGray, fontSize = 11.sp, letterSpacing = 0.4.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        activeBot.instructions,
                        color = TextWhite,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onEdit,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                ) {
                    Icon(Icons.Filled.Edit, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("编辑 BOT 设置")
                }
            }
        }
        Spacer(Modifier.height(PageBottomInset))
    }
}

/**
 * 概览顶部的 BOT 横向拨盘：中间形象放大、两侧露出相邻 BOT，左右滑动吸附切换。
 * 每次落页切换触发一次轻触感反馈，并与 VM 选中态保持同步。
 */
@Composable
internal fun BotOverviewSwitcher(
    bots: List<BotModeModels.BotInfo>,
    activeBotId: String?,
    onSelect: (BotModeModels.BotInfo) -> Unit,
    animateAvatars: Boolean = true,
) {
    if (bots.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = bots.indexOfFirst { it.id == activeBotId }.coerceAtLeast(0),
        pageCount = { bots.size },
    )
    val latestBots by rememberUpdatedState(bots)
    val latestActiveBotId by rememberUpdatedState(activeBotId)
    val latestOnSelect by rememberUpdatedState(onSelect)

    // 滑动/点按落页后切换 BOT；外部刷新导致 activeBot 变化时由下方同步，不会误触发震感。
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .drop(1)
            .collect { page ->
                val bot = latestBots.getOrNull(page) ?: return@collect
                if (bot.id != latestActiveBotId) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestOnSelect(bot)
                }
            }
    }

    val botIds = bots.map { it.id }
    LaunchedEffect(botIds, activeBotId) {
        val index = bots.indexOfFirst { it.id == activeBotId }
        if (index >= 0 && index != pagerState.settledPage) {
            pagerState.scrollToPage(index)
        }
    }

    val centeredBot = bots.getOrNull(pagerState.currentPage)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val pageWidth = (maxWidth / 2f - 32.dp).coerceIn(104.dp, 132.dp).coerceAtMost(maxWidth)
        val sidePadding = ((maxWidth - pageWidth) / 2f).coerceAtLeast(0.dp)
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxWidth().height(164.dp),
                contentPadding = PaddingValues(horizontal = sidePadding),
                pageSize = PageSize.Fixed(pageWidth),
                pageSpacing = 0.dp,
                userScrollEnabled = bots.size > 1,
            ) { page ->
                val bot = bots[page]
                val isSelected = page == pagerState.settledPage
                val isCentered = page == pagerState.currentPage
                val interaction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics {
                            contentDescription = if (isSelected) "当前 BOT ${bot.name}" else "切换到 ${bot.name}"
                            selected = isSelected
                        }
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                        ) {
                            if (page != pagerState.settledPage) {
                                scope.launch { pagerState.animateScrollToPage(page) }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val distance = if (page in 0 until pagerState.pageCount) {
                                    abs(pagerState.getOffsetDistanceInPages(page)).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                val scale = 1f - 0.42f * distance
                                scaleX = scale
                                scaleY = scale
                                alpha = 1f - 0.60f * distance
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val prefs = remember(bot.id, bot.avatar, bot.color) { bot.effectiveAvatarPrefs() }
                        val accent = remember(prefs.color) { parseBotColor(prefs.color) }
                        Box(
                            modifier = Modifier
                                .size(132.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(
                                            accent.copy(alpha = 0.26f),
                                            accent.copy(alpha = 0.07f),
                                            Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                        BotAvatarView(
                            prefs = prefs,
                            stateKey = if (bot.running) "working" else "idle",
                            animated = animateAvatars && isCentered,
                            modifier = Modifier.size(108.dp).clip(CircleShape),
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            AnimatedContent(
                targetState = centeredBot?.id,
                transitionSpec = {
                    fadeIn(tween(durationMillis = 160)) togetherWith fadeOut(tween(durationMillis = 100))
                },
                label = "botSwitcherName",
            ) { id ->
                Text(
                    text = bots.firstOrNull { it.id == id }?.name.orEmpty(),
                    color = TextWhite,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }
        }
    }
}

// ─────────────────────────────── 虚拟屏 ───────────────────────────────

@Composable
private fun BotScreenSettings(vm: GatewayViewModel, bot: BotModeModels.BotInfo?) {
    val screen = bot?.let { vm.botModeState?.screens?.get(it.id) }
    val busy = vm.botScreenActionBusy
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        if (bot == null) {
            BotSettingsCard { Text("请先选择一个 BOT。", color = TextGray) }
            Spacer(Modifier.height(PageBottomInset))
            return@Column
        }
        BotSettingsCard(title = "${bot.name} 的虚拟屏") {
            BotInfoRow("状态", screen?.state ?: "未启动")
            BotInfoRow("显示编号", screen?.display?.ifBlank { "—" } ?: "—")
            BotInfoRow("会话槽位", screen?.slot?.takeIf { it > 0 }?.toString() ?: "—")
            if (!screen?.error.isNullOrBlank()) Text(screen?.error.orEmpty(), color = StatusDanger, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (screen?.isRunning == true) {
                    BotSmallButton("停止", enabled = !busy) { vm.stopBotScreen(bot.id) }
                    if (screen.isFrozen) BotSmallButton("解冻", enabled = !busy) { vm.thawBotScreen(bot.id) }
                    else BotSmallButton("冻结", enabled = !busy) { vm.freezeBotScreen(bot.id) }
                } else {
                    BotSmallButton("启动虚拟屏", enabled = !busy) { vm.startBotScreen(bot.id) }
                }
            }
            if (screen?.isRunning == true) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (screen.needsHuman) BotSmallButton("交还 BOT", enabled = !busy) { vm.releaseBotScreen(bot.id) }
                    else BotSmallButton("人工接管", enabled = !busy) { vm.takeoverBotScreen(bot.id) }
                    BotSmallButton("急停", enabled = !busy) { vm.brakeBotScreen(bot.id) }
                }
            }
        }
        BotSettingsCard(title = "画面质量") {
            Text("与 dsh-bot 的 system.config 共用，保存后从下一帧生效。", color = TextGray, fontSize = 12.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(10.dp))
            BotChoiceRow(
                options = listOf("high" to "高画质", "balanced" to "均衡", "low" to "省流量"),
                selected = vm.screenQuality,
                onSelect = vm::applyScreenQuality,
            )
        }
        BotSettingsCard(title = "帧率上限") {
            BotChoiceRow(
                options = listOf("60" to "60 fps", "30" to "30 fps", "15" to "15 fps"),
                selected = vm.screenFrameRate.toString(),
                onSelect = { vm.applyScreenFrameRate(it.toInt()) },
            )
            Spacer(Modifier.height(8.dp))
            Text("高帧率会增加网关 CPU 与手机流量；远程网页操作建议 30 fps。", color = TextGray, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.height(PageBottomInset))
    }
}

// ─────────────────────────────── 定时任务 ───────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BotRoutineSettings(vm: GatewayViewModel, bot: BotModeModels.BotInfo?) {
    val routines = vm.botModeState?.routines.orEmpty().filter { it.botId == bot?.id }
    var confirmDelete by remember { mutableStateOf<BotModeModels.BotRoutine?>(null) }
    var editingRoutine by remember { mutableStateOf<BotModeModels.BotRoutine?>(null) }
    var showRoutineDialog by remember { mutableStateOf(false) }
    var confirmDeleteFile by remember { mutableStateOf<String?>(null) }
    val uploadScreenFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val bid = bot?.id
        if (uri != null && !bid.isNullOrBlank()) {
            vm.uploadUriToBotScreen(bid, uri)
        }
    }
    LaunchedEffect(bot?.id) {
        if (bot != null) {
            vm.refreshBotScreenFiles(bot.id)
            vm.refreshBotArtifacts(bot.id)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        BotSettingsCard(title = "定时任务") {
            if (bot == null) {
                Text("请先选择一个 BOT。", color = TextGray)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "时区：${java.util.TimeZone.getDefault().id}",
                        color = TextGray,
                        fontSize = 11.5.sp,
                    )
                    OutlinedButton(onClick = {
                        editingRoutine = null
                        showRoutineDialog = true
                    }) {
                        Icon(Icons.Filled.Add, null, modifier = Modifier.size(15.dp), tint = LinkBlue)
                        Spacer(Modifier.width(4.dp))
                        Text("新建任务", color = LinkBlue, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (routines.isEmpty()) {
                    Text(
                        "当前 BOT 还没有定时任务。点击上方「新建任务」即可设置每日、工作日或固定间隔自动执行。",
                        color = TextGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                routines.forEach { routine ->
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(routine.name, color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(routine.cron, color = LinkBlue, fontSize = 11.sp)
                            }
                            Switch(
                                checked = routine.enabled,
                                onCheckedChange = { vm.toggleBotRoutine(routine.id, it) },
                                colors = SwitchDefaults.colors(checkedTrackColor = LinkBlue),
                            )
                        }
                        Text(routine.prompt, color = TextGray, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (routine.nextAt.isNotBlank()) Text("下次：${routine.nextAt}", color = TextGray, fontSize = 11.sp)
                        if (routine.lastStatus.isNotBlank()) Text("上次状态：${routine.lastStatus}", color = TextGray, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                            BotSmallButton("立即运行") { vm.runBotRoutine(routine.id) }
                            BotSmallButton("编辑") {
                                editingRoutine = routine
                                showRoutineDialog = true
                            }
                            BotSmallButton("删除", danger = true) { confirmDelete = routine }
                        }
                    }
                    HorizontalDivider(color = BorderLight)
                }
            }
        }
        BotSettingsCard(title = "虚拟屏文件") {
            if (bot == null) {
                Text("请先选择一个 BOT。", color = TextGray)
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(onClick = { uploadScreenFileLauncher.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Filled.UploadFile, null, modifier = Modifier.size(15.dp), tint = LinkBlue)
                        Spacer(Modifier.width(4.dp))
                        Text("上传到虚拟屏", color = LinkBlue, fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = {
                        vm.refreshBotScreenFiles(bot.id)
                        vm.refreshBotArtifacts(bot.id)
                    }) {
                        Text("刷新", color = LinkBlue, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                BotInfoRow("屏幕文件", "${vm.botScreenFiles.size} 个")
                BotInfoRow("交付产物", "${vm.botArtifacts.size} 个（可在右侧虚拟屏面板「产物」查看与打包）")
                if (vm.botScreenFiles.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("虚拟屏共享目录暂无文件。", color = TextGray, fontSize = 12.sp)
                } else {
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = BorderLight.copy(alpha = 0.6f))
                    vm.botScreenFiles.forEachIndexed { idx, file ->
                        if (idx > 0) HorizontalDivider(color = BorderLight.copy(alpha = 0.45f))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    file.name,
                                    color = TextWhite,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    com.dsh.remote.download.DownloadFormat.formatBytes(file.size),
                                    color = TextGray,
                                    fontSize = 11.sp,
                                )
                            }
                            IconButton(onClick = { vm.downloadAndShareBotScreenFile(bot.id, file.name) }) {
                                Icon(Icons.Filled.Download, contentDescription = "下载", tint = LinkBlue, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { confirmDeleteFile = file.name }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "删除", tint = StatusDanger, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(PageBottomInset))
    }
    if (showRoutineDialog && bot != null) {
        var rName by remember(editingRoutine?.id) { mutableStateOf(editingRoutine?.name.orEmpty()) }
        var rCron by remember(editingRoutine?.id) { mutableStateOf(editingRoutine?.cron?.ifBlank { "daily 09:00" } ?: "daily 09:00") }
        var rPrompt by remember(editingRoutine?.id) { mutableStateOf(editingRoutine?.prompt.orEmpty()) }
        val presets = listOf(
            "每天 09:00" to "daily 09:00",
            "工作日 09:00" to "weekdays 09:00",
            "每 30 分钟" to "every 30m",
            "每小时" to "every 1h",
        )
        val canSave = rName.trim().isNotEmpty() && rCron.trim().isNotEmpty() && rPrompt.trim().isNotEmpty()
        AlertDialog(
            onDismissRequest = { showRoutineDialog = false },
            containerColor = SurfaceWhite,
            title = {
                Text(
                    if (editingRoutine == null) "新建定时任务 · ${bot.name}" else "编辑定时任务",
                    color = TextWhite,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                ) {
                    BotSettingsField("任务名称 *", rName, "例如：每日站会汇总") { rName = it }
                    Text("快捷频率", color = TextGray, fontSize = 11.5.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        presets.forEach { (label, expr) ->
                            val active = rCron.trim() == expr
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (active) LinkBlue.copy(alpha = 0.16f) else ChipBg,
                                border = BorderStroke(1.dp, if (active) LinkBlue else BorderLight.copy(alpha = 0.6f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { rCron = expr },
                            ) {
                                Text(
                                    label,
                                    color = if (active) LinkBlue else TextWhite,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    BotSettingsField("调度规则 (cron / 简写) *", rCron, "daily 09:00 或 0 9 * * 1-5") { rCron = it }
                    OutlinedTextField(
                        value = rPrompt,
                        onValueChange = { rPrompt = it },
                        label = { Text("执行指令 (Prompt) *") },
                        placeholder = { Text("到点后让 BOT 执行什么任务…") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextWhite,
                            unfocusedTextColor = TextWhite,
                            focusedBorderColor = LinkBlue,
                            unfocusedBorderColor = BorderLight,
                            focusedLabelColor = LinkBlue,
                            unfocusedLabelColor = TextGray,
                        ),
                    )
                    Text(
                        "将自动使用设备时区（${java.util.TimeZone.getDefault().id}），任务在后台隔离会话运行并把结果回传到私聊。",
                        color = TextGray,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        vm.saveBotRoutine(
                            botId = bot.id,
                            name = rName.trim(),
                            cron = rCron.trim(),
                            prompt = rPrompt.trim(),
                            routineId = editingRoutine?.id,
                        )
                        showRoutineDialog = false
                    },
                ) { Text("保存", color = if (canSave) LinkBlue else TextGray, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { showRoutineDialog = false }) { Text("取消", color = TextGray) }
            },
        )
    }
    confirmDeleteFile?.let { fileName ->
        AlertDialog(
            onDismissRequest = { confirmDeleteFile = null },
            containerColor = SurfaceWhite,
            title = { Text("删除虚拟屏文件？", color = TextWhite) },
            text = { Text("将从虚拟屏目录删除「$fileName」。", color = TextGray) },
            confirmButton = {
                TextButton(onClick = {
                    if (bot != null) vm.deleteBotScreenFile(bot.id, fileName)
                    confirmDeleteFile = null
                }) { Text("删除", color = StatusDanger) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteFile = null }) { Text("取消", color = TextGray) } },
        )
    }
    confirmDelete?.let { routine ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = SurfaceWhite,
            title = { Text("删除定时任务？", color = TextWhite) },
            text = { Text("将删除「${routine.name}」，不会删除已产生的文件和产物。", color = TextGray) },
            confirmButton = {
                TextButton(onClick = { vm.deleteBotRoutine(routine.id); confirmDelete = null }) { Text("删除", color = StatusDanger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消", color = TextGray) } },
        )
    }
}

// ─────────────────────────────── 密码箱 ───────────────────────────────

/**
 * 二级菜单结构：
 * 第一层 = 站点卡片（站点头像 + 站点链接），点击进入第二层；
 * 第二层 = 该站点存的全部账号，点一条账号行展开「调用记录 + 编辑账号 / 改密码 / 填入 / 删除」。
 * 旧版的统计卡、搜索框、筛选条与能力说明卡全部移除。
 */
private data class VaultSiteGroup(
    val key: String,
    val title: String,
    val origin: String,
    val originKind: String,
    val originAvailable: Boolean,
    val entries: List<BotModeModels.VaultEntrySummary>,
)

private fun buildVaultSiteGroups(entries: List<BotModeModels.VaultEntrySummary>): List<VaultSiteGroup> {
    val known = entries
        .filter { it.originAvailable && it.origin.isNotBlank() }
        .groupBy { it.origin.trim() }
    val legacy = entries.filterNot { it.originAvailable && it.origin.isNotBlank() }
    val groups = known.map { (origin, items) ->
        VaultSiteGroup(
            key = origin,
            title = vaultSiteHost(origin).ifBlank { origin },
            origin = origin,
            originKind = items.firstOrNull()?.originKind ?: "web",
            originAvailable = true,
            entries = items.sortedWith(
                compareByDescending<BotModeModels.VaultEntrySummary> { it.lastUsedAt.ifBlank { it.createdAt } }
                    .thenByDescending { it.createdAt },
            ),
        )
    }.toMutableList()
    if (legacy.isNotEmpty()) {
        groups += VaultSiteGroup(
            key = "::legacy",
            title = "旧记录：来源未知",
            origin = "",
            originKind = "web",
            originAvailable = false,
            entries = legacy.sortedByDescending { it.createdAt },
        )
    }
    return groups.sortedByDescending { group ->
        group.entries.maxOf { it.lastUsedAt.ifBlank { it.createdAt } }
    }
}

@Composable
private fun VaultSettings(vm: GatewayViewModel) {
    val bot = vm.activeBot()
    LaunchedEffect(Unit) { vm.refreshVaultEntries() }
    val clipboard = LocalClipboardManager.current

    // 二级菜单状态：selectedSiteKey = 空 → 站点层；非空 → 该站点账号层；
    // expandedEntryId = 行内展开的账号（调用记录 + 编辑）。
    var selectedSiteKey by remember { mutableStateOf<String?>(null) }
    var expandedEntryId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<BotModeModels.VaultEntrySummary?>(null) }
    var pendingFill by remember { mutableStateOf<BotModeModels.VaultEntrySummary?>(null) }
    var editingEntry by remember { mutableStateOf<BotModeModels.VaultEntrySummary?>(null) }
    var relockingEntry by remember { mutableStateOf<BotModeModels.VaultEntrySummary?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var addOriginPrefill by remember { mutableStateOf("") }
    var addOriginKindPrefill by remember { mutableStateOf("web") }

    val entries = vm.vaultEntries
    val groups = remember(entries) { buildVaultSiteGroups(entries) }
    val selected = selectedSiteKey?.let { key -> groups.firstOrNull { it.key == key } }

    BackHandler(enabled = selectedSiteKey != null) {
        if (expandedEntryId != null) expandedEntryId = null else selectedSiteKey = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        vm.vaultFillNotice?.let { notice ->
            VaultNotice(text = notice, ok = vm.vaultFillNoticeOk, onDismiss = vm::clearVaultFillNotice)
        }

        when {
            vm.vaultEntriesLoading && entries.isEmpty() -> VaultLoadingCard()
            !vm.vaultEntriesLoading && entries.isEmpty() && vm.vaultEntriesError != null -> {
                BotErrorNote(vm.vaultEntriesError.orEmpty())
                OutlinedButton(onClick = { vm.refreshVaultEntries() }) { Text("重新读取", color = LinkBlue) }
            }
            entries.isEmpty() -> {
                VaultEmptyCard(
                    title = "密码箱还没有记录",
                    body = "可点击下方新增登录，或让任意 BOT 在对话中发送密码箱卡片；填入前会先选择登录方式，并以提示词形式通知 Agent。",
                )
                Button(
                    onClick = {
                        addOriginPrefill = ""
                        addOriginKindPrefill = "web"
                        showAddDialog = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新增登录")
                }
            }
            selected == null -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${groups.size} 个站点 · ${entries.size} 条账号",
                        color = TextGray,
                        fontSize = 10.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    VaultActionChip(
                        text = "新增登录",
                        enabled = vm.vaultRpc() != null,
                        primary = true,
                        leading = {
                            Icon(Icons.Filled.Add, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(14.dp))
                        },
                        onClick = {
                            addOriginPrefill = ""
                            addOriginKindPrefill = "web"
                            showAddDialog = true
                        },
                    )
                }
                groups.forEach { group ->
                    VaultSiteCard(
                        group = group,
                        onClick = {
                            selectedSiteKey = group.key
                            expandedEntryId = null
                        },
                    )
                }
            }
            else -> {
                VaultSiteHeader(
                    group = selected,
                    onBack = {
                        selectedSiteKey = null
                        expandedEntryId = null
                    },
                    onAddAccount = {
                        addOriginPrefill = selected.origin
                        addOriginKindPrefill = selected.originKind
                        showAddDialog = true
                    },
                )
                selected.entries.forEach { entry ->
                    VaultAccountRow(
                        entry = entry,
                        bot = bot,
                        screenRunning = bot?.let { vm.botModeState?.screens?.get(it.id)?.isRunning } == true,
                        screenKnown = bot != null && vm.botModeState?.screens?.containsKey(bot.id) == true,
                        filling = vm.vaultFillingEntryId == entry.entryId,
                        fillBusy = vm.vaultFillingEntryId != null,
                        expanded = expandedEntryId == entry.entryId,
                        audit = vm.vaultAudit[entry.entryId],
                        auditLoading = vm.vaultAuditLoading.contains(entry.entryId),
                        auditError = vm.vaultAuditError[entry.entryId],
                        onToggle = {
                            val opening = expandedEntryId != entry.entryId
                            expandedEntryId = if (opening) entry.entryId else null
                            if (opening) vm.loadVaultAudit(entry.entryId)
                        },
                        onRefreshAudit = { vm.loadVaultAudit(entry.entryId, force = true) },
                        onEdit = { editingEntry = entry },
                        onRelock = { relockingEntry = entry },
                        onFill = { pendingFill = entry },
                        onDelete = { pendingDelete = entry },
                        onCopy = {
                            if (entry.username.isNotBlank()) {
                                clipboard.setText(AnnotatedString(entry.username))
                                vm.showToast("账号已复制")
                            }
                        },
                    )
                }
            }
        }

        if (!vm.vaultEntriesLoading && entries.isNotEmpty() && vm.vaultEntriesError != null) {
            BotErrorNote(vm.vaultEntriesError.orEmpty())
        }
        Spacer(Modifier.height(PageBottomInset))
    }

    pendingFill?.let { entry ->
        VaultFillDialog(
            entry = entry,
            bot = bot,
            busy = vm.vaultFillingEntryId == entry.entryId,
            onConfirm = { pressEnter ->
                if (bot != null) {
                    vm.fillVaultEntry(
                        entryId = entry.entryId,
                        origin = entry.origin,
                        botId = bot.id,
                        botName = bot.name,
                        pressEnter = pressEnter,
                    )
                }
                pendingFill = null
            },
            onDismiss = { pendingFill = null },
        )
    }
    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SurfaceWhite,
            title = { Text("删除这条密码箱记录？", color = TextWhite) },
            text = {
                Text(
                    "删除后所有 BOT 都不能再自动填充「${entry.origin.ifBlank { entry.username }}」，密码无法找回。",
                    color = TextGray,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    vm.revokeVaultEntry(entry.entryId)
                }) { Text("删除", color = StatusDanger) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消", color = TextGray) } },
        )
    }
    editingEntry?.let { entry ->
        VaultEditUsernameDialog(
            entry = entry,
            onSave = { username, loginMethod, loginMethodCustom ->
                vm.updateVaultUsername(entry.entryId, username, loginMethod, loginMethodCustom) { error ->
                    if (error == null) editingEntry = null else vm.showToast(error)
                }
            },
            onSwitchToRelock = {
                editingEntry = null
                relockingEntry = entry
            },
            onDismiss = { editingEntry = null },
        )
    }
    relockingEntry?.let { entry ->
        VaultRelockDialog(
            rpc = vm.vaultRpc(),
            origin = entry.origin,
            originKind = entry.originKind,
            usernamePrefill = entry.username,
            loginMethodPrefill = entry.loginMethod,
            loginMethodCustomPrefill = entry.loginMethodCustom,
            onMint = { username, loginMethod, loginMethodCustom ->
                vm.mintVaultEditCard(entry, username, loginMethod, loginMethodCustom)
            },
            onStored = { stored, username ->
                vm.onVaultSecretStored(entry.entryId, stored, username)
                relockingEntry = null
            },
            onDismiss = { relockingEntry = null },
        )
    }
    if (showAddDialog) {
        VaultAddDialog(
            rpc = vm.vaultRpc(),
            originPrefill = addOriginPrefill,
            originKindPrefill = addOriginKindPrefill,
            onMint = { origin, originKind, title, username, loginMethod, loginMethodCustom ->
                vm.mintVaultNewCard(origin, originKind, title, username, loginMethod, loginMethodCustom)
            },
            onStored = { stored ->
                vm.onVaultEntryAdded(stored)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false },
        )
    }
}

// ── 第一层：站点卡片 —— 只保留站点头像和站点链接，其余信息全部收进第二层 ──

@Composable
private fun VaultSiteCard(group: VaultSiteGroup, onClick: () -> Unit) {
    val latest = group.entries.maxOf { it.lastUsedAt }
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaultSiteAvatar(
                origin = group.origin.ifBlank { group.title },
                originKind = group.originKind,
                modifier = Modifier.size(44.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = group.title,
                    color = TextWhite,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = group.origin.ifBlank { "缺少来源，重新存卡即可补齐" },
                    color = TextGray,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = if (group.entries.size == 1) "1 个账号" else "${group.entries.size} 个账号",
                    color = LinkBlue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (latest.isNotBlank()) "最近 ${latest.vaultStamp()}" else "从未填入",
                    color = TextGray.copy(alpha = 0.85f),
                    fontSize = 10.sp,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "查看该站点的账号",
                tint = TextGray.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// ── 第二层页头：面包屑返回 + 站点头像与完整链接 + 账号摘要 ──

@Composable
private fun VaultSiteHeader(
    group: VaultSiteGroup,
    onBack: () -> Unit,
    onAddAccount: () -> Unit = {},
) {
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 13.dp, end = 13.dp, top = 8.dp, bottom = 13.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "返回站点列表",
                        tint = LinkBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text("站点列表", color = LinkBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.weight(1f))
                if (group.originAvailable) {
                    Text(
                        text = "+ 新增账号",
                        color = LinkBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onAddAccount)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                VaultSiteAvatar(
                    origin = group.origin.ifBlank { group.title },
                    originKind = group.originKind,
                    modifier = Modifier.size(46.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = group.title,
                        color = TextWhite,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (group.origin.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = group.origin,
                            color = TextGray,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "${group.entries.size} 个账号 · 累计填入 ${group.entries.sumOf { it.useCount }} 次",
                color = TextGray,
                fontSize = 11.sp,
            )
        }
    }
}

// ── 第二层：一条账号。整行点击展开 —— 调用记录、编辑账号、改密码、填入、删除都收在这里 ──

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VaultAccountRow(
    entry: BotModeModels.VaultEntrySummary,
    bot: BotModeModels.BotInfo?,
    screenRunning: Boolean,
    screenKnown: Boolean,
    filling: Boolean,
    fillBusy: Boolean,
    expanded: Boolean,
    audit: List<BotModeModels.VaultAuditRecord>?,
    auditLoading: Boolean,
    auditError: String?,
    onToggle: () -> Unit,
    onRefreshAudit: () -> Unit,
    onEdit: () -> Unit,
    onRelock: () -> Unit,
    onFill: () -> Unit,
    onDelete: () -> Unit,
    onCopy: () -> Unit,
) {
    val canFill = bot != null && entry.originAvailable && entry.hasPassword && !fillBusy
    val canRelock = entry.originAvailable
    val methodBadge = remember(entry.loginMethod, entry.loginMethodCustom, entry.loginMethodLabel, entry.hasPassword) {
        val base = entry.loginMethodLabel.ifBlank { VaultLoginMethod.formatLabel(entry.loginMethod, entry.loginMethodCustom) }
        if (!entry.hasPassword) "$base · 无需密码" else base
    }
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 13.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaultSiteAvatar(
                    origin = entry.origin.ifBlank { "•" },
                    originKind = entry.originKind,
                    modifier = Modifier.size(36.dp),
                    corner = 10.dp,
                )
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = entry.username.ifBlank { "未记录账号" },
                        color = TextWhite,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = methodBadge,
                        color = if (!entry.hasPassword) StatusGreen else LinkBlue,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            if (entry.useCount > 0) append("填入 ${entry.useCount} 次") else append("从未填入")
                            if (entry.lastUsedAt.isNotBlank()) append(" · 最近 ${entry.lastUsedAt.vaultStamp()}")
                        },
                        color = TextGray,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = if (expanded) "收起" else "展开调用记录与编辑",
                    tint = if (expanded) LinkBlue else TextGray.copy(alpha = 0.6f),
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(if (expanded) 90f else 0f),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(start = 13.dp, end = 13.dp, bottom = 13.dp)) {
                    HorizontalDivider(color = BorderLight.copy(alpha = 0.6f))
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "调用记录",
                            color = TextWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "刷新",
                            color = LinkBlue,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onRefreshAudit)
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    when {
                        auditLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = LinkBlue)
                            Spacer(Modifier.width(8.dp))
                            Text("正在读取调用记录…", color = TextGray, fontSize = 11.sp)
                        }
                        auditError != null -> Text(
                            auditError,
                            color = StatusDanger,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                        audit.isNullOrEmpty() -> Text(
                            "还没有调用记录。填入一次后，这里会出现这条密码的存入与使用时间线。",
                            color = TextGray,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                        )
                        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            audit.take(8).forEach { record -> VaultAuditRow(record) }
                            if (audit.size > 8) {
                                Text(
                                    "仅显示最近 8 条（共 ${audit.size} 条）",
                                    color = TextGray.copy(alpha = 0.8f),
                                    fontSize = 10.sp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(11.dp))
                    HorizontalDivider(color = BorderLight.copy(alpha = 0.6f))
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        if (entry.hasPassword) {
                            VaultActionChip(
                                text = when {
                                    filling -> "填入中…"
                                    bot == null -> "填入当前 BOT"
                                    else -> "填入 ${bot.name}"
                                },
                                enabled = canFill,
                                primary = true,
                                leading = {
                                    if (filling) {
                                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = LinkBlue)
                                    } else {
                                        Icon(Icons.Rounded.Computer, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(14.dp))
                                    }
                                },
                                onClick = onFill,
                            )
                        }
                        VaultActionChip(
                            text = "编辑账号 / 登录方式",
                            enabled = true,
                            leading = { Icon(Icons.Filled.Edit, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(14.dp)) },
                            onClick = onEdit,
                        )
                        if (canRelock) {
                            VaultActionChip(
                                text = if (entry.hasPassword) "修改密码 / 凭据" else "设置密码 / 修改凭据",
                                enabled = true,
                                leading = { Icon(Icons.Rounded.Lock, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(14.dp)) },
                                onClick = onRelock,
                            )
                        }
                        if (entry.username.isNotBlank()) {
                            VaultActionChip(
                                text = "复制账号",
                                enabled = true,
                                leading = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = TextGray, modifier = Modifier.size(14.dp)) },
                                onClick = onCopy,
                            )
                        }
                        VaultActionChip(
                            text = "删除",
                            enabled = true,
                            danger = true,
                            leading = { Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = StatusDanger, modifier = Modifier.size(14.dp)) },
                            onClick = onDelete,
                        )
                    }
                    val hint = when {
                        !entry.hasPassword -> "该记录为验证码登录（无需密码），Agent 登录时会自动收到登录方式提示词并仅填入账号。"
                        bot == null -> "先在 BOT 模式选一个 BOT，才能把密码填进它的虚拟屏。"
                        !entry.originAvailable -> "旧记录缺少来源，让 BOT 重新发一次卡片即可补齐。"
                        screenKnown && !screenRunning -> "该 BOT 的虚拟屏未启动，填入前请先启动虚拟屏。"
                        else -> null
                    }
                    if (hint != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(hint, color = TextGray, fontSize = 10.5.sp, lineHeight = 15.sp)
                    }
                }
            }
        }
    }
}

/** 调用轨迹里的一行：事件名 + 执行者 + 时间。审计只有事件名，永远没有密码内容。 */
@Composable
private fun VaultAuditRow(record: BotModeModels.VaultAuditRecord) {
    val fail = record.action.endsWith("_failed")
    val tint = when {
        fail -> StatusDanger
        record.action == "fill" -> StatusGreen
        record.action == "username_update" || record.action == "entry_update" -> AccentAmber
        else -> AccentViolet
    }
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(tint),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = vaultAuditLabel(record.action),
                    color = tint,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                val who = vaultAuditActor(record)
                if (who.isNotBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = who,
                        color = TextGray,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (record.error.isNotBlank()) {
                Text(
                    "失败原因：${record.error}",
                    color = StatusDanger.copy(alpha = 0.85f),
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                )
            }
            Text(record.ts.vaultStamp(), color = TextGray.copy(alpha = 0.8f), fontSize = 10.sp)
        }
    }
}

private fun vaultAuditLabel(action: String): String = when (action) {
    "card_create" -> "生成存卡"
    "entry_create" -> "存入"
    "entry_update" -> "重新存入"
    "username_update" -> "修改账号"
    "fill" -> "填入"
    "fill_failed" -> "填入失败"
    "fill_decrypt_failed" -> "解密失败"
    "entry_delete" -> "删除"
    else -> action
}

private fun vaultAuditActor(record: BotModeModels.VaultAuditRecord): String = when {
    record.botId.isNotBlank() -> "BOT ${record.botId.take(14)}"
    record.actor == "app" -> "App 手动"
    else -> ""
}

@Composable
private fun VaultActionChip(
    text: String,
    enabled: Boolean,
    primary: Boolean = false,
    danger: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    !enabled -> ChipBg
                    danger -> StatusDanger.copy(alpha = if (DshTheme.isLight) 0.10f else 0.16f)
                    else -> LinkBlue.copy(alpha = if (DshTheme.isLight) 0.10f else 0.16f)
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = text,
            color = when {
                !enabled -> TextGray
                danger -> StatusDanger
                else -> LinkBlue
            },
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun VaultEditUsernameDialog(
    entry: BotModeModels.VaultEntrySummary,
    onSave: (username: String, loginMethod: String, loginMethodCustom: String) -> Unit,
    onSwitchToRelock: () -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(entry.username) }
    var selectedMethod by remember {
        mutableStateOf<VaultLoginMethod?>(VaultLoginMethod.fromId(entry.loginMethod) ?: VaultLoginMethod.PASSWORD)
    }
    var customMethod by remember { mutableStateOf(entry.loginMethodCustom) }
    val needPasswordForSwitch = !entry.hasPassword && (selectedMethod?.requiresPassword == true)
    val customInvalid = selectedMethod == VaultLoginMethod.OTHER && customMethod.isBlank()
    val changed = value.trim() != entry.username
        || (selectedMethod?.id != entry.loginMethod)
        || (selectedMethod == VaultLoginMethod.OTHER && customMethod.trim() != entry.loginMethodCustom)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        title = { Text("编辑账号与登录方式", color = TextWhite) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    entry.origin.ifBlank { "来源未知" },
                    color = TextGray,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                VaultLoginMethodSelector(
                    selected = selectedMethod,
                    customText = customMethod,
                    label = "登录方式",
                    onSelect = { selectedMethod = it },
                    onCustomChange = { customMethod = it },
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("账号") },
                    placeholder = { Text(selectedMethod?.accountPlaceholder ?: "账号 / 邮箱") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextWhite,
                        unfocusedTextColor = TextWhite,
                        focusedBorderColor = LinkBlue,
                        unfocusedBorderColor = BorderLight,
                        focusedLabelColor = LinkBlue,
                        unfocusedLabelColor = TextGray,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                if (needPasswordForSwitch) {
                    Text(
                        "原记录为验证码登录（无密码），切换为此登录方式需要设置密码。",
                        color = StatusDanger,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                } else {
                    Text(
                        if (selectedMethod == VaultLoginMethod.VERIFICATION_CODE) {
                            "切换为验证码登录后将不保存密码，仅保留账号与登录方式提示给 Agent。"
                        } else {
                            "只修改账号和登录方式；密码保持不变，也不会显示。"
                        },
                        color = TextGray,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
            }
        },
        confirmButton = {
            if (needPasswordForSwitch) {
                TextButton(onClick = onSwitchToRelock) { Text("去设置密码", color = LinkBlue) }
            } else {
                TextButton(
                    enabled = value.isNotBlank() && selectedMethod != null && !customInvalid && changed,
                    onClick = {
                        val method = selectedMethod ?: return@TextButton
                        val cleanCustom = if (method == VaultLoginMethod.OTHER) customMethod.trim() else ""
                        onSave(value.trim(), method.id, cleanCustom)
                    },
                ) { Text("保存", color = LinkBlue) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = TextGray) } },
    )
}

@Composable
private fun VaultNotice(text: String, ok: Boolean, onDismiss: () -> Unit) {
    val tint = if (ok) StatusGreen else StatusDanger
    Surface(color = tint.copy(alpha = 0.10f), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(text, color = tint, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = tint, modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun VaultLoadingCard() {
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = LinkBlue)
            Spacer(Modifier.width(10.dp))
            Text("正在读取密码箱…", color = TextGray, fontSize = 12.sp)
        }
    }
}

@Composable
private fun VaultEmptyCard(title: String, body: String) {
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(AccentViolet.copy(alpha = if (DshTheme.isLight) 0.10f else 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.height(11.dp))
            Text(title, color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(
                body,
                color = TextGray,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun VaultFillDialog(
    entry: BotModeModels.VaultEntrySummary,
    bot: BotModeModels.BotInfo?,
    busy: Boolean,
    onConfirm: (pressEnter: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var pressEnter by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        title = { Text("填入虚拟屏？", color = TextWhite) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (bot != null) {
                        BotAvatarView(
                            prefs = bot.effectiveAvatarPrefs(),
                            stateKey = if (bot.running) "working" else "idle",
                            animated = false,
                            modifier = Modifier.size(34.dp).clip(CircleShape),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(bot?.name ?: "未选择 BOT", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(bot?.model?.displayLabel.orEmpty(), color = TextGray, fontSize = 10.5.sp, maxLines = 1)
                    }
                }
                Text(
                    entry.origin.ifBlank { "来源未知" },
                    color = TextWhite,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
                Text(
                    "密码由 vault 进程直接合成按键打进当前焦点窗口，不经过剪贴板、日志和对话。先把光标点进密码框。",
                    color = TextGray,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("填入后按回车提交", color = TextWhite, fontSize = 12.5.sp)
                        Text("多步表单先关掉，等 BOT 填完再提交", color = TextGray, fontSize = 10.5.sp)
                    }
                    Switch(
                        checked = pressEnter,
                        onCheckedChange = { pressEnter = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = LinkBlue),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(pressEnter) }, enabled = bot != null && !busy) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = LinkBlue)
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (busy) "填入中…" else "填入", color = if (bot != null && !busy) LinkBlue else TextGray)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消", color = TextGray) } },
    )
}

private fun String.vaultStamp(): String {
    if (isBlank()) return "从未"
    return runCatching {
        val local = java.time.Instant.parse(this)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDateTime()
        String.format(
            java.util.Locale.US,
            "%04d-%02d-%02d %02d:%02d",
            local.year, local.monthValue, local.dayOfMonth, local.hour, local.minute,
        )
    }.getOrElse {
        replace('T', ' ').removeSuffix("Z").take(16)
    }
}

// ─────────────────────────────── 系统与网关 ───────────────────────────────

@Composable
private fun BotSystemSettings(vm: GatewayViewModel) {
    val config = vm.botSystemConfig
    var enabled by remember(config) { mutableStateOf(config?.enabled ?: true) }
    var diskPath by remember(config) { mutableStateOf(config?.diskPaths?.firstOrNull() ?: "/") }
    var refreshSec by remember(config) { mutableStateOf(config?.refreshIntervalSec?.toString() ?: "2") }
    var pushUrl by remember(config) { mutableStateOf(config?.pushUrl.orEmpty()) }
    var pushSec by remember(config) { mutableStateOf(config?.pushIntervalSec?.toString() ?: "30") }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        val appUpdate = vm.appUpdateState
        BotSettingsCard(title = "客户端版本与更新") {
            BotInfoRow("当前版本", "v${appUpdate.currentVersion.trimStart('v', 'V')}")
            if (appUpdate.hasUpdate && appUpdate.latestRelease != null) {
                BotInfoRow("最新版本", "v${appUpdate.latestRelease.versionName}")
            }
            appUpdate.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(err, color = StatusDanger, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (appUpdate.hasUpdate && appUpdate.latestRelease != null) {
                            vm.openAppUpdateDialog()
                        } else {
                            vm.checkAppUpdate(manual = true, openDialogOnAvailable = true)
                        }
                    },
                    enabled = appUpdate.status != com.dsh.remote.update.AppUpdateStatus.CHECKING,
                ) {
                    Text(
                        when {
                            appUpdate.status == com.dsh.remote.update.AppUpdateStatus.CHECKING -> "正在检查…"
                            appUpdate.hasUpdate && appUpdate.latestRelease != null -> "查看新版本 v${appUpdate.latestRelease.versionName}"
                            appUpdate.status == com.dsh.remote.update.AppUpdateStatus.UP_TO_DATE -> "已是最新 · 再次检查"
                            else -> "检查客户端更新"
                        },
                        color = LinkBlue,
                    )
                }
                OutlinedButton(onClick = { vm.openAppUpdateReleasePage() }) {
                    Text("GitHub", color = TextWhite)
                }
            }
        }
        BotSettingsCard(title = "本机 DSH 省电模式") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("省电模式", color = TextWhite, fontSize = 14.sp)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (vm.localDshPowerSave) {
                            "已开启：切后台继续保活，划掉 App 卡片或退出时自动停止本机 DSH"
                        } else {
                            "默认关闭：退出或划掉 App 后本机 DSH 在后台继续运行"
                        },
                        color = TextGray,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = vm.localDshPowerSave,
                    onCheckedChange = { vm.updateLocalDshPowerSave(it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = LinkBlue),
                )
            }
        }
        Text(
            "这些字段直接保存到 dsh-quay-bot 的 system.config，并同步到 BotScreen 网关。管理员令牌和推送令牌不在手机端读取或展示。",
            color = TextGray,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        if (config == null) {
            BotSettingsCard {
                if (vm.botSystemConfigLoading) CircularProgressIndicator(color = LinkBlue)
                else Text("尚未读取系统配置。", color = TextGray)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { vm.refreshBotSystemConfig() }) { Text("重新读取", color = LinkBlue) }
            }
        } else {
            BotSettingsCard(title = "系统信息") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("启用系统信息接口", color = TextWhite, fontSize = 14.sp)
                        Text("虚拟屏侧栏的 CPU、内存和磁盘状态", color = TextGray, fontSize = 11.sp)
                    }
                    Switch(checked = enabled, onCheckedChange = { enabled = it }, colors = SwitchDefaults.colors(checkedTrackColor = LinkBlue))
                }
                BotSettingsField("磁盘监控路径", diskPath, "例如 /") { diskPath = it }
                BotSettingsField("状态刷新间隔（秒）", refreshSec, "1–60") { refreshSec = it.filter(Char::isDigit).take(2) }
            }
            BotSettingsCard(title = "系统状态推送") {
                BotSettingsField("推送地址（留空关闭）", pushUrl, "https://…") { pushUrl = it }
                BotSettingsField("推送间隔（秒，0 为关闭）", pushSec, "0 或 5–3600") { pushSec = it.filter(Char::isDigit).take(4) }
            }
            BotSettingsCard(title = "BotScreen 网关") {
                BotInfoRow("实际地址", config.effectiveGatewayUrl.ifBlank { "http://127.0.0.1:6200" })
                BotInfoRow("同步状态", when (config.gatewaySynced) {
                    true -> "已同步"
                    false -> "同步失败"
                    null -> "读取时未提供"
                })
                if (config.gatewayError.isNotBlank()) Text(config.gatewayError, color = StatusDanger, fontSize = 12.sp)
            }
            Button(
                onClick = {
                    val next = config.copy(
                        enabled = enabled,
                        diskPaths = listOf(diskPath.trim().ifBlank { "/" }),
                        refreshIntervalSec = (refreshSec.toIntOrNull() ?: 2).coerceIn(1, 60),
                        pushUrl = pushUrl.trim(),
                        pushIntervalSec = (pushSec.toIntOrNull() ?: 30).let { if (it <= 0) 0 else it.coerceIn(5, 3600) },
                    )
                    vm.saveBotSystemConfig(next)
                },
                enabled = !vm.botSystemConfigSaving,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
            ) {
                if (vm.botSystemConfigSaving) CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                else Text("保存 BOT 系统设置")
            }
        }
        vm.botSystemConfigError?.let { BotErrorNote(it) }
        Spacer(Modifier.height(PageBottomInset))
    }
}

// ─────────────────────────────── 通用块 ───────────────────────────────

@Composable
private fun BotSettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Row(
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(width = 3.dp, height = 11.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(LinkBlue.copy(alpha = 0.8f)),
            )
            Spacer(Modifier.width(7.dp))
            Text(title, color = TextGray, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp)
        }
        Surface(
            color = SurfaceWhite,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun BotSettingsCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(15.dp)) {
            if (title != null) {
                Text(title, color = TextWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
private fun BotInfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = TextGray, fontSize = 12.sp, modifier = Modifier.width(82.dp))
        Text(value, color = TextWhite, fontSize = 12.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun BotChoiceRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, label) ->
            val active = id == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) LinkBlue else ChipBg)
                    .clickable { onSelect(id) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (active) Color.White else TextGray,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun BotSmallButton(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        if (text == "立即运行") Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(16.dp), tint = if (danger) StatusDanger else LinkBlue)
        if (text == "删除") Icon(Icons.Filled.DeleteOutline, null, modifier = Modifier.size(16.dp), tint = StatusDanger)
        Text(text, color = if (danger) StatusDanger else LinkBlue, fontSize = 12.sp)
    }
}

@Composable
private fun BotSettingsField(label: String, value: String, placeholder: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextWhite,
            unfocusedTextColor = TextWhite,
            focusedBorderColor = LinkBlue,
            unfocusedBorderColor = BorderLight,
            focusedLabelColor = LinkBlue,
            unfocusedLabelColor = TextGray,
        ),
    )
}
