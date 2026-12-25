package com.dsh.remote.ui.screens.chat

import com.dsh.remote.gateway.CommandResultText
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import com.dsh.remote.ui.md.LocalDshCodeFontSizeSp
import com.dsh.remote.ui.md.LocalDshFontFamily
import com.dsh.remote.ui.md.LocalDshLetterSpacingSp
import com.dsh.remote.ui.md.LocalDshLineHeightMult
import com.dsh.remote.ui.md.LocalDshTextFontSizeSp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.DshDeliverables
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.MessageAttachment
import com.dsh.remote.gateway.VaultClient
import com.dsh.remote.ui.md.InjectedContext
import com.dsh.remote.ui.md.LocalMentionAvatarSlot
import com.dsh.remote.ui.md.LocalMentionTint
import com.dsh.remote.ui.md.MarkdownBody
import com.dsh.remote.ui.md.StreamingMarkdownBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * DSH 官方对话页消息渲染（对齐 `dsh-client-ui-chat`）：
 * - 用户消息：右对齐柔和蓝气泡，带图片/文件附件徽章
 * - 过程组（思考 + 工具调用）：按 DSH 规则自动折叠归类（如「执行了命令」「执行了命令并修改了文件」「已搜索网页」），点击展开逐条明细
 * - 助手回复：无气泡全宽 Markdown 正文，流式期间纯文本零正则卡顿，落定后完整渲染标题/行内代码/代码块/表格/链接
 * - 实时运行状态：「深度求索中，用时 X秒 ···」按秒刷新
 * - 交互卡片：任务清单 todos + 提问卡 / 计划审查 / 行动卡 / 工具审批卡
 */
@Composable
internal fun RemoteMessageList(
    live: LiveSession,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    light: Boolean = false,
    cards: List<DshCards.Card> = emptyList(),
    todos: List<DshCards.Todo> = emptyList(),
    approvals: List<LiveSession.PendingApproval> = emptyList(),
    onCardAnswer: (String, List<DshCards.AnswerItem>) -> Unit = { _, _ -> },
    onCardAct: (String, String) -> Unit = { _, _ -> },
    onApprovalRespond: (String, Boolean) -> Unit = { _, _ -> },
    onVisibleAnchorChanged: (turn: Int, seq: Int) -> Unit = { _, _ -> },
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
    sidebarMotion: com.dsh.remote.ui.screens.SidebarMovingState =
        com.dsh.remote.ui.screens.LocalSidebarMoving.current,
    isBotMode: Boolean = false,
    /** 会话 / 模式切换后的刷新段：屏蔽上一份内容，先铺扫光骨架，加载完再换成真内容。 */
    transcriptLoading: Boolean = false,
    /** 密码箱卡片用的网关句柄；群聊与 1:1 两条渲染路径共用。 */
    vaultRpc: com.dsh.remote.net.DshRpc? = null,
    activeBot: com.dsh.remote.gateway.BotModeModels.BotInfo? = null,
    activeRoom: com.dsh.remote.gateway.BotModeModels.BotRoomInfo? = null,
    /** 全部 BOT 名单：群聊消息按 botId 回查形象与名字（成员快照缺头像 / 改名时兜底）。 */
    roomBots: List<com.dsh.remote.gateway.BotModeModels.BotInfo> = emptyList(),
    botScreenHelps: List<com.dsh.remote.gateway.BotModeModels.BotScreenHelp> = emptyList(),
    botApprovals: List<com.dsh.remote.gateway.BotModeModels.BotApproval> = emptyList(),
    botQuestions: List<com.dsh.remote.gateway.BotModeModels.BotQuestion> = emptyList(),
    onDecideBotScreenHelp: (helpId: String, decision: String, note: String) -> Unit = { _, _, _ -> },
    onDecideBotApproval: (approvalId: String, decision: String) -> Unit = { _, _ -> },
    onDecideBotQuestion: (questionId: String, answers: kotlinx.serialization.json.JsonObject) -> Unit = { _, _ -> },
    onOpenVirtualScreenTakeover: (botId: String) -> Unit = {},
    onControlRoom: (roomId: String, action: String) -> Unit = { _, _ -> },
    downloadDeliverableBytes: (suspend (String) -> Result<ByteArray>)? = null,
    botArtifacts: List<com.dsh.remote.gateway.BotModeModels.BotArtifact> = emptyList(),
    botArtifactsLoading: Boolean = false,
    botArtifactsError: String? = null,
    botArtifactBusyId: String? = null,
    onRefreshBotArtifacts: (botId: String?, roomId: String?) -> Unit = { _, _ -> },
    onDownloadBotArtifact: (com.dsh.remote.gateway.BotModeModels.BotArtifact) -> Unit = {},
    onLoadBotArtifactPreview: suspend (artifactId: String, botId: String?) -> Result<com.dsh.remote.gateway.BotModeModels.DownloadedArtifact> = { _, _ ->
        Result.failure(IllegalStateException("未连接网关"))
    },
    onDownloadBotArtifactsBundle: (ids: List<String>, botId: String?, roomId: String?, filename: String) -> Unit = { _, _, _, _ -> },
    onPickUploadBotArtifact: (botId: String, roomId: String?) -> Unit = { _, _ -> },
    onDeleteBotArtifact: (artifactId: String, botId: String?) -> Unit = { _, _ -> },
    /** 产物 / 交付文件下载任务状态（进度与完成态），产物面板、交付卡与预览抽屉共享。 */
    downloadTasks: Map<String, com.dsh.remote.download.DownloadTaskState> = emptyMap(),
    /** 下载完成后点击「打开」的回调，key 与 downloadTasks 的 key 一致。 */
    onOpenDownloaded: (String) -> Unit = {},
    /** 交付文件下载入口（由 ViewModel 驱动，带进度与通知）。 */
    onDownloadPresentedFile: ((DshDeliverables.PresentedFile) -> Unit)? = null,
    /** 关闭底部「发送失败」红条（localKey）。 */
    onDismissFailedNotice: (String) -> Unit = {},
    /** 点击底部「发送失败」红条的「填入重发」（localKey）。 */
    onRetryFailedNotice: (String) -> Unit = {},
    /** 检查某 BOT 的 lastError 是否已被用户关闭或覆盖。 */
    isBotLastErrorDismissed: (botId: String, errorText: String) -> Boolean = { _, _ -> false },
    /** 关闭底部 BOT 最近错误卡片。 */
    onDismissBotLastError: (botId: String, errorText: String) -> Unit = { _, _ -> },
    /** 回复底部「新建分支会话」：从当前会话分叉出一个新会话。 */
    onForkSession: () -> Unit = {},
    /** 回复底部按钮的轻提示通道（复制成功等）。 */
    onAssistantActionNotice: (String) -> Unit = {},
) {
    val uiPrefs = DshTheme.prefs
    val textSp = DshTheme.textFontSizeSp
    val codeSp = DshTheme.codeFontSizeSp
    val fontFam = DshTheme.fontFamily
    val letterSp = DshTheme.letterSpacingSp
    val lineMult = DshTheme.lineHeightMultiplier
    val scheme = remember(light) {
        if (light) {
            lightColorScheme(
                primary = LinkBlue,
                onSurface = TextWhite,
                onSurfaceVariant = TextGray,
                surface = SurfaceWhite,
                surfaceVariant = ChipBg,
                outlineVariant = BorderLight,
            )
        } else {
            darkColorScheme(
                primary = LinkBlue,
                onPrimary = Color.White,
                background = MainBg,
                onBackground = TextWhite,
                onSurface = TextWhite,
                onSurfaceVariant = TextGray,
                // 消息区内的卡片/代码块用深灰卡片面；页面底色统一纯黑。
                surface = SurfaceWhite,
                surfaceVariant = ChipBg,
                surfaceContainerLowest = MainBg,
                surfaceContainerLow = SurfaceWhite,
                surfaceContainer = SurfaceWhite,
                surfaceContainerHigh = SurfaceWhite,
                surfaceContainerHighest = BubbleGray,
                surfaceTint = Color.Transparent,
                outline = BorderLight,
                outlineVariant = BorderLight,
            )
        }
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides TextWhite,
            LocalDshTextFontSizeSp provides textSp,
            LocalDshCodeFontSizeSp provides codeSp,
            LocalDshFontFamily provides fontFam,
            LocalDshLetterSpacingSp provides letterSp,
            LocalDshLineHeightMult provides lineMult,
            LocalMentionTint provides (if (light) Color(0xFF0A7CFF) else Color(0xFF22D3EE)),
        ) {
            RemoteMessageListContent(
                live = live,
                listState = listState,
                modifier = modifier,
                contentPadding = contentPadding,
                light = light,
                transcriptView = uiPrefs.transcriptView,
                collapseTiming = uiPrefs.collapseTiming,
                foldedReplies = uiPrefs.foldedReplies,
                cards = cards,
                todos = todos,
                approvals = approvals,
                onCardAnswer = onCardAnswer,
                onCardAct = onCardAct,
                onApprovalRespond = onApprovalRespond,
                onVisibleAnchorChanged = onVisibleAnchorChanged,
                workspaces = workspaces,
                agentPresets = agentPresets,
                presetsSynced = presetsSynced,
                selectedPresetId = selectedPresetId,
                onSelectWorkspace = onSelectWorkspace,
                onSelectPreset = onSelectPreset,
                onRefreshPresets = onRefreshPresets,
                hostDirectoryListing = hostDirectoryListing,
                hostDirectoryLoading = hostDirectoryLoading,
                hostDirectoryError = hostDirectoryError,
                onBrowseHostDirectory = onBrowseHostDirectory,
                onCreateHostDirectory = onCreateHostDirectory,
                sidebarMotion = sidebarMotion,
                isBotMode = isBotMode,
                transcriptLoading = transcriptLoading,
                vaultRpc = live.rpc,
                activeBot = activeBot,
                activeRoom = activeRoom,
                roomBots = roomBots,
                botScreenHelps = botScreenHelps,
                botApprovals = botApprovals,
                botQuestions = botQuestions,
                onDecideBotScreenHelp = onDecideBotScreenHelp,
                onDecideBotApproval = onDecideBotApproval,
                onDecideBotQuestion = onDecideBotQuestion,
                onOpenVirtualScreenTakeover = onOpenVirtualScreenTakeover,
                onControlRoom = onControlRoom,
                downloadDeliverableBytes = downloadDeliverableBytes,
                botArtifacts = botArtifacts,
                botArtifactsLoading = botArtifactsLoading,
                botArtifactsError = botArtifactsError,
                botArtifactBusyId = botArtifactBusyId,
                onRefreshBotArtifacts = onRefreshBotArtifacts,
                onDownloadBotArtifact = onDownloadBotArtifact,
                onLoadBotArtifactPreview = onLoadBotArtifactPreview,
                onDownloadBotArtifactsBundle = onDownloadBotArtifactsBundle,
                onPickUploadBotArtifact = onPickUploadBotArtifact,
                onDeleteBotArtifact = onDeleteBotArtifact,
                downloadTasks = downloadTasks,
                onOpenDownloaded = onOpenDownloaded,
                onDownloadPresentedFile = onDownloadPresentedFile,
                onDismissFailedNotice = onDismissFailedNotice,
                onRetryFailedNotice = onRetryFailedNotice,
                isBotLastErrorDismissed = isBotLastErrorDismissed,
                onDismissBotLastError = onDismissBotLastError,
                onForkSession = onForkSession,
                onAssistantActionNotice = onAssistantActionNotice,
            )
        }
    }
}

@Composable
private fun RemoteMessageListContent(
    live: LiveSession,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    light: Boolean = false,
    transcriptView: String = DshChatModel.TranscriptViewMode.PARTIAL,
    collapseTiming: String = "completion",
    foldedReplies: String = "all",
    cards: List<DshCards.Card> = emptyList(),
    todos: List<DshCards.Todo> = emptyList(),
    approvals: List<LiveSession.PendingApproval> = emptyList(),
    onCardAnswer: (String, List<DshCards.AnswerItem>) -> Unit = { _, _ -> },
    onCardAct: (String, String) -> Unit = { _, _ -> },
    onApprovalRespond: (String, Boolean) -> Unit = { _, _ -> },
    onVisibleAnchorChanged: (turn: Int, seq: Int) -> Unit = { _, _ -> },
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
    sidebarMotion: com.dsh.remote.ui.screens.SidebarMovingState =
        com.dsh.remote.ui.screens.LocalSidebarMoving.current,
    isBotMode: Boolean = false,
    transcriptLoading: Boolean = false,
    /** 密码箱卡片用的网关句柄；群聊与 1:1 两条渲染路径共用。 */
    vaultRpc: com.dsh.remote.net.DshRpc? = null,
    activeBot: com.dsh.remote.gateway.BotModeModels.BotInfo? = null,
    activeRoom: com.dsh.remote.gateway.BotModeModels.BotRoomInfo? = null,
    /** 全部 BOT 名单：群聊消息按 botId 回查形象与名字（成员快照缺头像 / 改名时兜底）。 */
    roomBots: List<com.dsh.remote.gateway.BotModeModels.BotInfo> = emptyList(),
    botScreenHelps: List<com.dsh.remote.gateway.BotModeModels.BotScreenHelp> = emptyList(),
    botApprovals: List<com.dsh.remote.gateway.BotModeModels.BotApproval> = emptyList(),
    botQuestions: List<com.dsh.remote.gateway.BotModeModels.BotQuestion> = emptyList(),
    onDecideBotScreenHelp: (helpId: String, decision: String, note: String) -> Unit = { _, _, _ -> },
    onDecideBotApproval: (approvalId: String, decision: String) -> Unit = { _, _ -> },
    onDecideBotQuestion: (questionId: String, answers: kotlinx.serialization.json.JsonObject) -> Unit = { _, _ -> },
    onOpenVirtualScreenTakeover: (botId: String) -> Unit = {},
    onControlRoom: (roomId: String, action: String) -> Unit = { _, _ -> },
    downloadDeliverableBytes: (suspend (String) -> Result<ByteArray>)? = null,
    botArtifacts: List<com.dsh.remote.gateway.BotModeModels.BotArtifact> = emptyList(),
    botArtifactsLoading: Boolean = false,
    botArtifactsError: String? = null,
    botArtifactBusyId: String? = null,
    onRefreshBotArtifacts: (botId: String?, roomId: String?) -> Unit = { _, _ -> },
    onDownloadBotArtifact: (com.dsh.remote.gateway.BotModeModels.BotArtifact) -> Unit = {},
    onLoadBotArtifactPreview: suspend (artifactId: String, botId: String?) -> Result<com.dsh.remote.gateway.BotModeModels.DownloadedArtifact> = { _, _ ->
        Result.failure(IllegalStateException("未连接网关"))
    },
    onDownloadBotArtifactsBundle: (ids: List<String>, botId: String?, roomId: String?, filename: String) -> Unit = { _, _, _, _ -> },
    onPickUploadBotArtifact: (botId: String, roomId: String?) -> Unit = { _, _ -> },
    onDeleteBotArtifact: (artifactId: String, botId: String?) -> Unit = { _, _ -> },
    /** 产物 / 交付文件下载任务状态（进度与完成态），产物面板、交付卡与预览抽屉共享。 */
    downloadTasks: Map<String, com.dsh.remote.download.DownloadTaskState> = emptyMap(),
    /** 下载完成后点击「打开」的回调，key 与 downloadTasks 的 key 一致。 */
    onOpenDownloaded: (String) -> Unit = {},
    /** 交付文件下载入口（由 ViewModel 驱动，带进度与通知）。 */
    onDownloadPresentedFile: ((DshDeliverables.PresentedFile) -> Unit)? = null,
    /** 关闭底部「发送失败」红条（localKey）。 */
    onDismissFailedNotice: (String) -> Unit = {},
    /** 点击底部「发送失败」红条的「填入重发」（localKey）。 */
    onRetryFailedNotice: (String) -> Unit = {},
    /** 检查某 BOT 的 lastError 是否已被用户关闭或覆盖。 */
    isBotLastErrorDismissed: (botId: String, errorText: String) -> Boolean = { _, _ -> false },
    /** 关闭底部 BOT 最近错误卡片。 */
    onDismissBotLastError: (botId: String, errorText: String) -> Unit = { _, _ -> },
    /** 回复底部「新建分支会话」：从当前会话分叉出一个新会话。 */
    onForkSession: () -> Unit = {},
    /** 回复底部按钮的轻提示通道（复制成功等）。 */
    onAssistantActionNotice: (String) -> Unit = {},
) {
    // 倒置列表里索引 0 的消息继续长高会把上方内容顶动。上翻读历史 / 拖动侧栏时，
    // 不 collectAsState 读取每一帧，而是在协程里只保留最新快照；恢复跟随时一次接上。
    val activeSessionId by live.sessionIdFlow.collectAsState()
    var autoFollow by remember(live) { mutableStateOf(true) }
    var items by remember(live, activeSessionId) { mutableStateOf(live.itemsFlow.value) }
    // 命令式贴底的保护窗口（纳秒绝对时间）：贴底 scrollToItem 期间冻结 snapshotFlow 对
    // autoFollow 的改写，避免滚动中间帧把「正在贴底」误判成「离开底部」。
    var programmaticSnapUntilNs by remember(live, activeSessionId) { mutableLongStateOf(0L) }
    // 「用户自己发送」的版本号：每次乐观 User 气泡出现就 +1，供贴底 effect 无条件命中。
    var ownSendEpoch by remember(live, activeSessionId) { mutableLongStateOf(0L) }
    val followNow by rememberUpdatedState(autoFollow)
    LaunchedEffect(live, activeSessionId) {
        live.itemsFlow.collect { raw ->
            val sentOptimistic = raw.lastOrNull()
                ?.takeIf { it.optimistic && it.kind == ChatTranscript.Kind.User } != null
            if (sentOptimistic) {
                autoFollow = true
                ownSendEpoch++
            }
            // 数据更新只受「拖侧栏」门控，绝不能门控在 autoFollow/followNow 上：
            // 命令式贴底 scrollToItem(0) 会让 snapshotFlow 在滚动中间帧误判「离开底部」，
            // 把 autoFollow 打回 false；若这里再按 followNow 冻结 items，流式吐字、AI 回复、
            // 工具事件等所有非乐观新数据都不再写入列表 —— 表现成「发送后会话永久冻结/不刷新」。
            // 阅读位置的保持交给 LazyColumn 的 scroll anchoring + 贴底 effect，不靠冻结数据。
            // sidebarMotion 是稳定对象，.moving 只在协程里读取，不触发本列表重组。
            val sidebarMovingNow = sidebarMotion.moving
            if (shouldApplyItemsUpdate(sidebarMovingNow)) items = raw
        }
    }
    LaunchedEffect(live, activeSessionId, sidebarMotion) {
        // 侧栏松手后无条件接上最新数据。数据更新已与 autoFollow 解耦，key 里不再保留 autoFollow
        // （否则它每次抖动都会白跑一次同步，还会误导维护者以为数据刷新依赖跟随状态）。
        snapshotFlow { sidebarMotion.moving }.collect { moving ->
            val sidebarMoving = moving
            if (shouldApplyItemsUpdate(sidebarMoving)) items = live.itemsFlow.value
        }
    }
    val running by live.runningFlow.collectAsState()
    val turnStartTime by live.turnStartTimeFlow.collectAsState()
    var elapsedNow by remember(live, activeSessionId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, turnStartTime, live, activeSessionId) {
        while (running) {
            elapsedNow = System.currentTimeMillis()
            delay(1000)
        }
    }
    val elapsedText: String? = if (running) {
        val start = turnStartTime
        if (start != null && start > 0L) {
            DshChatModel.formatElapsed((elapsedNow - start).coerceAtLeast(1000L))
        } else {
            "1秒"
        }
    } else null
    val deliverablesByTurn by live.deliverablesFlow.collectAsState()
    val changesSummaries by live.changesSummaryFlow.collectAsState()
    // token 按钮：会话累计来自 projections；逐轮数据来自原始事件的 usage 字段。
    val sessionUsage by live.usageFlow.collectAsState()
    var turnUsageByNumber by remember(live, activeSessionId) {
        mutableStateOf<kotlin.collections.Map<Int, AssistantTurnUsage>>(emptyMap())
    }
    // durableVersion 是 StateFlow：必须 collectAsState 取「值」作为 effect key。
    // 直接把 StateFlow 对象当 key 引用恒定，effect 永不随 turn/end 重启 → token 明细只算一次、之后不刷新。
    val durableVersion by live.transcript.durableVersion.collectAsState()
    LaunchedEffect(live, activeSessionId, durableVersion, running) {
        // 运行中工具事件高频递增 durableVersion，做 350ms 防抖避免每次 tool/call/result 都锁表拷贝全量日志；
        // 停止/刚打开会话时立即计算，确保 turn/end 后 token 用量零延迟落定。
        if (running) kotlinx.coroutines.delay(350)
        val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            computeTurnUsage(live.rawEventsSnapshot())
        }
        // 计算期间可能已切到别的会话：旧会话事件的用量绝不能写进新会话的 token 按钮。
        if (activeSessionId == live.sessionIdFlow.value) turnUsageByNumber = snapshot
    }
    var previewPresented by remember(live, activeSessionId) { mutableStateOf<DshDeliverables.PresentedFile?>(null) }
    var previewDiffTarget by remember(live, activeSessionId) { mutableStateOf<Triple<Int, Int, DshDeliverables.ChangedFile>?>(null) }
    val msgScope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val effectiveDownloadBytes: suspend (String) -> Result<ByteArray> = remember(live, downloadDeliverableBytes) {
        downloadDeliverableBytes ?: { p -> live.downloadDeliverableBytes(p) }
    }
    // 回复正文里的蓝色链接：网页交给系统；宿主机文件进入与交付卡一致的预览/下载/打开链路。
    val openReplyLink: (String) -> Unit = remember(
        uriHandler,
        context,
        downloadTasks,
        onOpenDownloaded,
    ) {
        { target ->
            when {
                isExternalReplyLink(target) -> {
                    runCatching { uriHandler.openUri(target) }.onFailure { err ->
                        android.widget.Toast.makeText(
                            context,
                            "打开链接失败：${err.message ?: "请重试"}",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                isHostFileReplyLink(target) -> {
                    val path = normalizeReplyFileTarget(target)
                    val key = com.dsh.remote.download.presentedDownloadKey(path)
                    if (downloadTasks[key]?.isFinished == true) {
                        onOpenDownloaded(key)
                    } else {
                        previewPresented = DshDeliverables.PresentedFile(
                            path = path,
                            description = "回复中的文件 · 可下载到本地",
                            seq = 0,
                            index = 0,
                        )
                    }
                }
                else -> android.widget.Toast.makeText(
                    context,
                    "暂不支持打开该链接",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    // 切会话 / 切模式（含 BOT ↔ 标准）正在加载：不摆上一份内容、也不摆空态文案，
    // 直接铺扫光骨架 —— 每个占位块各扫一条光，加载完一次性换成真内容，避免中途跳变。
    // 140ms 防闪：有本地缓存的会话切换是瞬间完成的，不延迟就会闪过一帧白块。
    if (rememberSkeletonGate(transcriptLoading)) {
        ChatLoadingSkeleton(modifier = modifier.padding(contentPadding))
        return
    }

    if (isBotMode && activeRoom != null) {
        val roomHelps = remember(botScreenHelps, activeRoom.id) {
            botScreenHelps.filter { it.roomId == activeRoom.id || it.botId in activeRoom.memberIds }
        }
        val roomApprovals = remember(botApprovals, activeRoom.id) {
            botApprovals.filter { it.roomId == activeRoom.id }
        }
        val roomQuestions = remember(botQuestions, activeRoom.id) {
            botQuestions.filter { it.roomId == activeRoom.id }
        }
        BotRoomTranscriptView(
            room = activeRoom,
            bots = roomBots,
            listState = listState,
            helps = roomHelps,
            approvals = roomApprovals,
            questions = roomQuestions,
            light = light,
            contentPadding = contentPadding,
            vaultRpc = live.rpc,
            modifier = modifier,
            onDecideScreenHelp = onDecideBotScreenHelp,
            onDecideApproval = onDecideBotApproval,
            onDecideQuestion = onDecideBotQuestion,
            onOpenVirtualScreenTakeover = onOpenVirtualScreenTakeover,
            onControlRoom = onControlRoom,
            artifacts = botArtifacts,
            artifactsLoading = botArtifactsLoading,
            artifactsError = botArtifactsError,
            artifactBusyId = botArtifactBusyId,
            onRefreshArtifacts = onRefreshBotArtifacts,
            onDownloadArtifact = onDownloadBotArtifact,
            onLoadArtifactPreview = onLoadBotArtifactPreview,
            onDownloadArtifactsBundle = onDownloadBotArtifactsBundle,
            onPickUploadArtifact = onPickUploadBotArtifact,
            onDeleteArtifact = onDeleteBotArtifact,
            downloadTasks = downloadTasks,
            onOpenDownloaded = onOpenDownloaded,
            onLinkClick = openReplyLink,
        )
        previewPresented?.let { file ->
            val sheetKey = com.dsh.remote.download.presentedDownloadKey(file.path)
            DeliverablePreviewSheet(
                file = file,
                loadContent = { p -> live.readDeliverableText(p) },
                loadBytes = { p -> effectiveDownloadBytes(p) },
                onDismiss = { previewPresented = null },
                downloadTask = downloadTasks[sheetKey],
                onStartDownload = onDownloadPresentedFile?.let { { it(file) } },
                onOpenDownloaded = { onOpenDownloaded(sheetKey) },
            )
        }
        return
    }

    // Bot 单聊：同一提问/审批同时出现在通用投影与 botmode 控制面，按内容剔除通用侧重复项。
    // botmode 卡是权威通道（与群聊视图一致），无对应物的计划审查/行动卡等原样保留。
    val singleChatBotQuestions = remember(botQuestions, activeBot) {
        if (isBotMode && activeBot != null) {
            botQuestions.filter { it.botId == activeBot.id && it.roomId.isBlank() }
        } else emptyList()
    }
    val singleChatBotApprovals = remember(botApprovals, activeBot) {
        if (isBotMode && activeBot != null) {
            botApprovals.filter { it.botId == activeBot.id && it.roomId.isBlank() }
        } else emptyList()
    }
    val shownCards = remember(cards, singleChatBotQuestions) {
        // 会话栏最底部只展示当前待处理（未结算）的交互卡片，绝不把历史已处理卡片积压在最新消息底部
        val actionable = com.dsh.remote.gateway.filterBottomActionableCards(cards)
        BotModeCardDedup.dedupCards(actionable, singleChatBotQuestions)
    }
    val shownApprovals = remember(approvals, singleChatBotApprovals) {
        BotModeCardDedup.dedupApprovals(approvals, singleChatBotApprovals)
    }

    // ---- 倒置列表（索引 0 = 最新）----
    // 窗口必须前移到分组之前：旧实现先对全历史 buildFlowEntries，再裁 80 条，
    // 绘制虽少，流式每帧的模型计算仍随会话长度线性增长。
    var windowSize by remember(live, activeSessionId) {
        mutableIntStateOf(ChatMessageWindowInitial)
    }
    val rawWindowStart = remember(items, windowSize) {
        DshChatModel.flowItemWindowStart(items, windowSize)
    }
    val windowedItems = remember(items, rawWindowStart) {
        if (rawWindowStart == 0) items else items.subList(rawWindowStart, items.size)
    }
    val expandedGroups = remember(live, activeSessionId, collapseTiming, foldedReplies, transcriptView) { mutableStateMapOf<String, Boolean>() }
    val flowEntries = remember(windowedItems, running, transcriptView, foldedReplies, collapseTiming) {
        DshChatModel.buildFlowEntries(windowedItems, running, transcriptView, foldedReplies, collapseTiming)
    }
    val displayEntries = remember(flowEntries) { flowEntries.asReversed() }

    // ---- 产物区跟随「本轮最终回答」----
    //
    // 交付卡 / 改动卡 / 引用图不再挂在会话最底部的一个独立条目上（那样与产生它的那条回答
    // 脱节、还会跨轮次串在一起）。现在它们直接渲染在**本轮最终回答那一行内部、回答正文
    // 之下**：谁的回复产出，就贴在哪条回复下面；天然只属于当前会话，不跨会话/跨轮次聚合。
    //
    // 注意倒置列表的条目内部排布是「先铺的子组件贴底」（LazyListMeasuredItem 对每个
    // placeable 取 mainAxisLayoutSize - offset - size）。所以必须把「回答 + 产物」包进
    // **一个根 Column**（对外只算一个 placeable），内部才按正常的自上而下顺序；若把产物
    // 当成回答之外的第二个顶层子组件，它会被顶到回答上方。
    //
    // 引用图按「条目恒等」记忆：同一 ChatItem 实例只跑一次三条正则，避免每帧全量重扫掉帧。
    // memo 以会话 ID 隔离：即使极端时序下 items 列表短暂复用同一批 ChatItem，
    // 缓存键也带会话前缀，绝不会把 A 会话解析出的引用图返回给 B 会话。
    val referencedImageMemo = remember(live, activeSessionId) { ReferencedImageMemo(activeSessionId) }
    // 哪些轮次「看起来」有引用图：只看 Assistant 条目的位图引用标记与两三个子串，
    // 不做正则（真正的提取在上面的 memo 里按需做）。
    val referenceImageTurns = remember(activeSessionId, windowedItems) {
        val out = HashSet<Int>()
        for (item in windowedItems) {
            if (item.kind != ChatTranscript.Kind.Assistant || item.turn < 1) continue
            if (item.inlineImageRefs.isNotEmpty() || looksLikeImageAnswer(item.text)) out += item.turn
        }
        out
    }
    val latestTurn = remember(flowEntries) { DshChatModel.latestFlowTurn(flowEntries) }
    val entryKeys = remember(displayEntries) { uniqueKeysFor(displayEntries) { it.key } }
    val approvalKeys = remember(shownApprovals) { uniqueKeysFor(shownApprovals) { "approval#${it.eventId}" } }
    val cardKeys = remember(shownCards) { uniqueKeysFor(shownCards) { "card#${it.callId}#${it.phase}" } }

    // 每一轮「最终回答」那一行的 key：displayEntries 是「新→旧」，同一轮最先遇到的
    // AssistantRow 就是该轮最终回答（也是视觉上最贴底、最靠后的一条）。产物卡只挂在这一条
    // 回答下面，避免一轮里有多个 assistant 文本片段时重复挂载。
    val finalAssistantEntryKeys = remember(displayEntries) {
        val seenTurns = HashSet<Int>()
        val keys = HashSet<String>()
        for (entry in displayEntries) {
            if (entry is DshChatModel.FlowEntry.AssistantRow) {
                val turn = entry.item.turn
                if (turn >= 1 && seenTurns.add(turn)) keys.add(entry.key)
            }
        }
        keys
    }

    // 展开态缓存必须在「收起时机 / 展示档位」变化时重置：
    // 旧实现只按会话重建，用户点开过某组后改设置，手动状态会一直覆盖 defaultOpen，
    // 表现为「选中态变了但画面没变」。把这两项纳入 key 即可让改设置立即生效。
    val expandedTools = remember(live, activeSessionId) { mutableStateMapOf<String, Boolean>() }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val bottomThresholdPx = remember(density) { with(density) { ChatBottomThresholdDp.roundToPx() } }

    // 倒置语义下的「停在最新内容上」：索引 0 且滚动偏移在容差内。
    // 这里不再有「进会话贴底」标记、也不再补溢出像素 —— reverseLayout 的滚动原点是底边，
    // 新消息插在索引 0、末条流式长高都是从底边向上长，视口本身不动，不需要任何命令式滚动。
    // programmaticSnapUntilNs：命令式贴底发出的瞬间，滚动中间帧 firstVisibleIndex 还是旧值(>0)，
    // 若此时让 snapshotFlow 按 atLatest 改写 autoFollow，会被误判成「离开底部」而关闭跟随。
    // 贴底窗口内冻结这处改写；贴底完成后 atLatest 自然为 true，下一帧照常恢复。
    LaunchedEffect(listState, bottomThresholdPx) {
        snapshotFlow {
            isInvertedListAtLatest(
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleOffsetPx = listState.firstVisibleItemScrollOffset,
                thresholdPx = bottomThresholdPx,
            ) to (listState.isScrollInProgress to System.nanoTime())
        }.collect { (atLatest, scrollingAndNow) ->
            val (scrolling, now) = scrollingAndNow
            if (now < programmaticSnapUntilNs) return@collect
            if (scrolling) {
                autoFollow = atLatest
            } else if (atLatest && !autoFollow) {
                autoFollow = true
            }
        }
    }

    // 「发送后贴底」：倒置列表的滚动原点在底边，但 Compose 的 scroll anchoring 会在头部
    // 插入新条目时锁住旧锚点的视觉位置 —— 键盘收起、顶部插入运行计时行后，刚发出的消息
    // 会停在视口下方。旧实现只更新 items/autoFollow，从不发命令式滚动，于是表现为
    // 「发出去了却不往下滚」。这里在「最新一行换成新条目」时瞬时贴底到索引 0：
    // - 用户自己发消息：ownSendEpoch 递增 → 无条件贴底（键盘收起可能误关 autoFollow，不看它）；
    // - 别人发新消息但用户在读历史：autoFollow=false，不贴底，保留阅读位置；
    // - 流式吐字：行 key 不变、epoch 不变，effect 不重启，倒置布局天然跟随，不抢滚动锁。
    val snapFirstKey = displayEntries.firstOrNull()?.key
    var prevSnapFirstKey by remember(live, activeSessionId) { mutableStateOf<String?>(null) }
    var prevOwnSendEpoch by remember(live, activeSessionId) { mutableLongStateOf(ownSendEpoch) }
    LaunchedEffect(live, activeSessionId, snapFirstKey, ownSendEpoch) {
        val sidebarMovingNow = sidebarMotion.moving
        val changed = latestRowKeyChanged(prevSnapFirstKey, snapFirstKey)
        val ownSend = ownSendEpoch != prevOwnSendEpoch
        prevSnapFirstKey = snapFirstKey
        prevOwnSendEpoch = ownSendEpoch
        if (shouldSnapToLatest(followNow, sidebarMovingNow, changed || ownSend, ownSend)) {
            // 贴底前先开保护窗口：scrollToItem 的中间帧 firstVisibleIndex 还是旧值，
            // snapshotFlow 会据此把 autoFollow 误判为 false。窗口内冻结那处改写。
            programmaticSnapUntilNs = System.nanoTime() + 200L * 1_000_000L
            scrollToLatest(listState, animate = false)
        }
    }

    // 上滑到最旧端：先扩 UI 窗口（纯本地，不发网络），窗口已到底再静默翻页 session/page。
    // 倒置列表里「最旧端」就是索引最大的那一头，和正序列表的「顶部」是同一条物理边。
    var loadingOlder by remember(live, activeSessionId) { mutableStateOf(false) }
    LaunchedEffect(listState, activeSessionId, displayEntries.size, windowSize, rawWindowStart) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 5 && lastVisible >= total - 2
        }.collect { nearOldest ->
            if (!nearOldest || loadingOlder) return@collect
            if (rawWindowStart > 0) {
                windowSize += ChatMessageWindowStep
                delay(180)
            } else if (live.transcript.hasMoreHistory) {
                loadingOlder = true
                try {
                    live.loadMoreHistory()
                    delay(180)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                } finally {
                    loadingOlder = false
                }
            }
        }
    }

    LaunchedEffect(activeSessionId) {
        autoFollow = true
        windowSize = ChatMessageWindowInitial
    }

    // 追踪主聊天视口当前停留的消息轮次与 seq，供右侧轨迹侧边栏打开时自动定位。
    // 倒置后「中部可见行」的 index 要先减去前沿条目数（审批 / 卡片 / BOT 卡）
    // 才是 displayEntries 下标；不在最新端时锚点取视口正中那一行，在最新端时直接取最新一行。
    val leadingItemCount = shownApprovals.size + shownCards.size +
        (if (isBotMode && activeBot != null) {
            botScreenHelps.count { it.botId == activeBot.id && it.roomId.isBlank() } +
                botApprovals.count { it.botId == activeBot.id && it.roomId.isBlank() } +
                botQuestions.count { it.botId == activeBot.id && it.roomId.isBlank() }
        } else 0)
    val anchorCallback by rememberUpdatedState(onVisibleAnchorChanged)
    val latestDisplayEntries by rememberUpdatedState(displayEntries)
    LaunchedEffect(listState, leadingItemCount, autoFollow) {
        snapshotFlow {
            val entries = latestDisplayEntries
            if (entries.isEmpty()) return@snapshotFlow null
            val entry = if (autoFollow) {
                entries.first()
            } else {
                val info = listState.layoutInfo
                val visible = info.visibleItemsInfo
                if (visible.isEmpty()) {
                    entries.first()
                } else {
                    val midY = (info.viewportStartOffset + info.viewportEndOffset) / 2
                    val picked = visible.minByOrNull { item ->
                        val center = item.offset + item.size / 2
                        kotlin.math.abs(center - midY)
                    } ?: visible.first()
                    val flowIdx = (picked.index - leadingItemCount).coerceIn(0, entries.lastIndex)
                    entries[flowIdx]
                }
            }
            when (entry) {
                is DshChatModel.FlowEntry.UserRow -> entry.item.turn to entry.item.seq
                is DshChatModel.FlowEntry.AssistantRow -> entry.item.turn to entry.item.seq
                is DshChatModel.FlowEntry.ProcessGroup -> {
                    val seq = entry.members.lastOrNull()?.item?.seq
                        ?: entry.members.firstOrNull()?.item?.seq
                        ?: 0
                    entry.turn to seq
                }
                is DshChatModel.FlowEntry.RetryRow -> entry.item.turn to entry.item.seq
                is DshChatModel.FlowEntry.CompactionRow -> entry.item.turn to entry.item.seq
                is DshChatModel.FlowEntry.NoticeRow -> entry.item.turn to entry.item.seq
            }
        }.collect { anchor ->
            if (anchor != null) anchorCallback(anchor.first, anchor.second)
        }
    }

    val activeBotHelps = remember(isBotMode, activeBot, botScreenHelps) {
        if (isBotMode && activeBot != null) {
            botScreenHelps.filter { it.botId == activeBot.id && it.roomId.isBlank() }
        } else {
            emptyList()
        }
    }
    val hasActiveBotOverlay = isBotMode && activeBot != null && (
        activeBotHelps.isNotEmpty() ||
            singleChatBotApprovals.isNotEmpty() ||
            singleChatBotQuestions.isNotEmpty() ||
            activeBot.running ||
            activeBot.lastError.isNotBlank()
        )
    if (flowEntries.isEmpty() && !running && shownCards.isEmpty() && shownApprovals.isEmpty() && !hasActiveBotOverlay) {
        if (isBotMode) {
            BotEmptyHero(
                bot = activeBot,
                modifier = modifier.padding(contentPadding),
            )
        } else if (activeSessionId.isBlank()) {
            // 会话还没建起来 = 「链接主机」的加载段：按真实消息摆灰块 + 扫光，不再只留一句
            // 「正在连接网关…」的空文案；连上后直接换成真内容，布局不跳。
            ChatLoadingSkeleton(modifier = modifier.padding(contentPadding))
        } else {
            DshEmptyHero(
                sessionReady = true,
                cwd = live.sessionCwd,
                light = light,
                workspaces = workspaces,
                agentPresets = agentPresets,
                presetsSynced = presetsSynced,
                selectedPresetId = selectedPresetId,
                onSelectWorkspace = onSelectWorkspace,
                onSelectPreset = onSelectPreset,
                onRefreshPresets = onRefreshPresets,
                hostDirectoryListing = hostDirectoryListing,
                hostDirectoryLoading = hostDirectoryLoading,
                hostDirectoryError = hostDirectoryError,
                onBrowseHostDirectory = onBrowseHostDirectory,
                onCreateHostDirectory = onCreateHostDirectory,
                modifier = modifier.padding(contentPadding),
            )
        }
        return
    }

    // 交付文件下载入口：记住一次，列表每帧重组时不重新构造闭包（也免得 remember 里捕获一堆局部量）。
    val downloadPresentedFile: (DshDeliverables.PresentedFile) -> Unit = remember(
        context,
        onDownloadPresentedFile,
        effectiveDownloadBytes,
        downloadTasks,
    ) {
        { file ->
            val direct = onDownloadPresentedFile
            if (direct != null) {
                direct(file)
            } else {
                msgScope.launch {
                    val res = effectiveDownloadBytes(file.path).fold(
                        onSuccess = { bytes -> saveDeliverableToLocalDownloads(context, file.fileName, bytes) },
                        onFailure = { Result.failure(it) },
                    )
                    res.onSuccess { saved ->
                        android.widget.Toast.makeText(context, "已下载到本地：$saved", android.widget.Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        android.widget.Toast.makeText(context, "下载失败：${err.message ?: "请重试"}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    LazyColumn(
        modifier = modifier.padding(horizontal = 14.dp),
        state = listState,
        // 倒置：索引 0 = 最新，布局从底边开始。LazyListState 初值 (0, 0) 就在底部，
        // 切会话零定位；新内容插在索引 0、末条长高都从底边向上长，不产生任何滚动指令。
        reverseLayout = true,
        // reverseLayout 只反转条目顺序，不反转 PaddingValues 的物理边缘：
        // top 仍是「最早消息上方」的形象预留，bottom 仍是「最新消息下方」的输入栏让位。
        // 旧代码在这里把 top/bottom 交换了一次，导致顶部只分到输入栏高度（< 78dp 雾化带）、
        // 底部却分到形象整段预留 —— 正是「最早消息被雾化遮住 + 最新底部留白过多」的根因。
        contentPadding = transcriptPhysicalPadding(contentPadding),
    ) {
        // 运行耗时不再作为独立条目飘在列表底部；由顶部状态栏右侧步数旁展示。

        itemsIndexed(shownApprovals, key = { idx, _ -> approvalKeys[idx] }) { _, approval ->
            DshApprovalCard(
                approval = approval,
                onRespond = { allow -> onApprovalRespond(approval.eventId, allow) },
                light = light,
            )
        }

        itemsIndexed(shownCards, key = { idx, _ -> cardKeys[idx] }) { _, card ->
            DshCardView(
                card = card,
                onSubmit = { answers -> onCardAnswer(card.callId, answers) },
                onAct = { verb -> onCardAct(card.callId, verb) },
                light = light,
            )
        }

        if (isBotMode && activeBot != null) {
            val showBotError = activeBot.lastError.isNotBlank() &&
                !activeBot.running &&
                !running &&
                !isBotLastErrorDismissed(activeBot.id, activeBot.lastError)
            if (showBotError) {
                item(key = "bot-last-error-${activeBot.id}") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (light) Color(0xFFFEF2F2) else Color(0xFF7F1D1D).copy(alpha = 0.28f),
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "${activeBot.name} 最近运行出错",
                                    color = Color(0xFFEF4444),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "关闭错误提示",
                                    tint = Color(0xFFEF4444).copy(alpha = 0.8f),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable { onDismissBotLastError(activeBot.id, activeBot.lastError) }
                                        .padding(2.dp),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = activeBot.lastError,
                                color = TextWhite,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                }
            }

            itemsIndexed(activeBotHelps, key = { _, h -> "bot-help-${h.id}" }) { _, help ->
                BotScreenHelpSessionCard(
                    help = help,
                    light = light,
                    onOpenTakeover = { onOpenVirtualScreenTakeover(help.botId) },
                    onRelease = { note -> onDecideBotScreenHelp(help.id, "release", note) },
                    onCancel = { note -> onDecideBotScreenHelp(help.id, "cancel", note) },
                )
            }
            itemsIndexed(singleChatBotApprovals, key = { _, ap -> "bot-ap-${ap.id}" }) { _, ap ->
                BotApprovalSessionCard(
                    approval = ap,
                    light = light,
                    onDecide = { dec -> onDecideBotApproval(ap.id, dec) },
                )
            }
            itemsIndexed(singleChatBotQuestions, key = { _, q -> "bot-q-${q.id}" }) { _, q ->
                BotQuestionSessionCard(
                    question = q,
                    light = light,
                    onSubmit = { answers -> onDecideBotQuestion(q.id, answers) },
                )
            }
        }
        // 产物区不再作为列表尾部的独立条目：交付卡 / 改动卡 / 引用图已改为挂在「本轮最终
        // 回答」那一行内部（见下方 AssistantRow 分支），谁的回复产出就贴在哪条回复下面。
        itemsIndexed(
            items = displayEntries,
            key = { idx, _ -> entryKeys[idx] },
            contentType = { _, entry -> entry::class.simpleName ?: "row" },
        ) { _, entry ->
            when (entry) {
                is DshChatModel.FlowEntry.UserRow -> {
                    UserBubble(
                        text = entry.item.text,
                        light = light,
                        images = entry.item.images,
                        files = entry.item.files,
                        attachments = entry.item.attachments,
                        loadAttachmentBytes = { live.loadAttachmentImage(it) },
                    )
                    Spacer(Modifier.height(10.dp))
                }
                is DshChatModel.FlowEntry.AssistantRow -> {
                    val turn = entry.item.turn
                    val isFinalAssistantOfTurn = entry.key in finalAssistantEntryKeys
                    val deliv = if (isFinalAssistantOfTurn) deliverablesByTurn[turn] else null
                    val changesSummary = deliv?.changesSeq?.let { changesSummaries[it] }
                    val hasArtifacts = isFinalAssistantOfTurn && (deliv != null || turn in referenceImageTurns)
                    // 关键：回答正文 + 产物区必须包在同一个根 Column 里（对倒置列表只算一个
                    // placeable），否则产物会被倒置排布顶到回答上方。Column 内部按正常上下顺序
                    // 排：先回答正文，后产物卡 —— 即「产物在回复内容下边」。
                    Column(Modifier.fillMaxWidth()) {
                        AssistantReplyView(
                            text = entry.item.text,
                            streaming = entry.item.streaming,
                            interrupted = entry.item.interrupted,
                            assistantImages = entry.item.assistantImages,
                            light = light,
                            vaultRpc = vaultRpc,
                            onLinkClick = openReplyLink,
                            loadReferencedImageBytes = { src -> live.loadReferencedImageBytes(src) },
                        )
                        if (hasArtifacts) {
                            SessionArtifactsTail(
                                deliverables = deliv,
                                changesSummary = changesSummary,
                                images = remember(activeSessionId, turn, windowedItems, deliverablesByTurn, changesSummaries, referencedImageMemo) {
                                    referencedImageMemo.tailRefsForTurn(
                                        items = windowedItems,
                                        turn = turn,
                                        deliverables = deliv,
                                        changesSummary = changesSummary,
                                    )
                                },
                                light = light,
                                onOpenDiff = { seq, fileIdx, file -> previewDiffTarget = Triple(seq, fileIdx, file) },
                                onPreviewPresented = { file -> previewPresented = file },
                                onDownloadPresented = downloadPresentedFile,
                                downloadTasks = downloadTasks,
                                onOpenDownloaded = onOpenDownloaded,
                                loadReferencedImageBytes = { src -> live.loadReferencedImageBytes(src) },
                            )
                        }
                        // 每个已完成轮次的最终回答底部三个实体操作：复制 / 新建分支会话 / 本轮 token。
                        // isFinalAssistantOfTurn 锁定「这一轮最终回答」、!streaming 锁定「这条已生成完毕」，
                        // 两者叠加即「最终回复」：中间流式片段、进行中的临时回复都不显示按钮。
                        if (isFinalAssistantOfTurn && !entry.item.streaming) {
                            val sessionTotals = sessionUsage?.totalTokens ?: 0L
                            val usage = turnUsageByNumber[turn]?.copy(sessionTokens = sessionTotals)
                                ?: AssistantTurnUsage(sessionTokens = sessionTotals)
                            AssistantActionRow(
                                text = entry.item.text,
                                usage = usage,
                                light = light,
                                onForkSession = onForkSession,
                                onNotice = onAssistantActionNotice,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                is DshChatModel.FlowEntry.ProcessGroup -> {
                    val isLatestTurn = entry.turn > 0 && entry.turn == latestTurn
                    // 旧流程遇到正式文本 / 本轮结束 / 进入下一轮后清掉手动展开态，
                    // 让它回到一行摘要；正在执行的当前组不受影响。
                    LaunchedEffect(entry.key, entry.closed, entry.followedByFormalText, collapseTiming, transcriptView, isLatestTurn, running) {
                        val shouldClear = DshChatModel.TranscriptViewMode.shouldClearManualExpansionOnClose(
                            foldedReplies,
                            collapseTiming,
                            entry.closed,
                            isLatestTurn,
                            running,
                            followedByFormalText = entry.followedByFormalText,
                        )
                        if (shouldClear) {
                            expandedGroups.remove(entry.key)
                        }
                    }
                    // 「Agent 轨迹展示」三档的可见步数策略在 DshProcessGroupRow 内落地，
                    // 这里只负责默认展开态：档位决定是否展开，用户点开的手动展开态另行覆盖。
                    val defaultOpen = DshChatModel.TranscriptViewMode.processGroupDefaultExpanded(
                        view = transcriptView,
                        foldedReplies = foldedReplies,
                        collapseTiming = collapseTiming,
                        groupClosed = entry.closed,
                        isLatestTurn = isLatestTurn,
                        running = running,
                        memberCount = entry.members.size,
                    )
                    val curExpanded = expandedGroups[entry.key] ?: defaultOpen
                    DshProcessGroupRow(
                        group = entry,
                        expanded = curExpanded,
                        onToggle = {
                            // 「仅最终回答」下这一行已经是整轮合并后的流程：点开只铺开这条记录的
                            // 全部步骤，不把隐去的中间回复再放回来，否则又会摊回多条。
                            expandedGroups[entry.key] = !curExpanded
                        },
                        expandedTools = expandedTools,
                        light = light,
                        view = transcriptView,
                        // 本轮运行中：耗时紧跟步数放在顶部状态栏右侧。
                        elapsedText = if (running && isLatestTurn) elapsedText else null,
                        // 不展示档始终折为一行；展示部分遇到正式文本后把旧流程收成一行，
                        // 正在执行的组仍保留最新 3 行；全部展示默认铺开。
                        collapseToSummary = DshChatModel.TranscriptViewMode.collapsesToSummary(
                            view = transcriptView,
                            foldedReplies = foldedReplies,
                            collapseTiming = collapseTiming,
                            groupClosed = entry.closed,
                            isLatestTurn = isLatestTurn,
                            running = running,
                            expanded = curExpanded,
                            followedByFormalText = entry.followedByFormalText,
                        ),
                    )
                    Spacer(Modifier.height(4.dp))
                }
                is DshChatModel.FlowEntry.RetryRow -> {
                    DshRetryRow(entry.item, light)
                    Spacer(Modifier.height(4.dp))
                }
                is DshChatModel.FlowEntry.CompactionRow -> {
                    DshCompactionRow(entry.item, light)
                    Spacer(Modifier.height(4.dp))
                }
                is DshChatModel.FlowEntry.NoticeRow -> {
                    DshNoticeRow(
                        item = entry.item,
                        light = light,
                        onDismissFailed = if (entry.item.sendFailed && entry.item.localKey.isNotBlank()) {
                            { onDismissFailedNotice(entry.item.localKey) }
                        } else null,
                        onRetryFailed = if (entry.item.sendFailed && entry.item.localKey.isNotBlank()) {
                            { onRetryFailedNotice(entry.item.localKey) }
                        } else null,
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    previewPresented?.let { file ->
        val sheetKey = com.dsh.remote.download.presentedDownloadKey(file.path)
        DeliverablePreviewSheet(
            file = file,
            loadContent = { p -> live.readDeliverableText(p) },
            loadBytes = { p -> effectiveDownloadBytes(p) },
            onDismiss = { previewPresented = null },
            downloadTask = downloadTasks[sheetKey],
            onStartDownload = onDownloadPresentedFile?.let { { it(file) } },
            onOpenDownloaded = { onOpenDownloaded(sheetKey) },
        )
    }

    previewDiffTarget?.let { (seq, fileIdx, file) ->
        ChangesDiffPreviewSheet(
            file = file,
            seq = seq,
            index = fileIdx,
            loadDiff = { s, i -> live.fetchChangesDiff(s, i) },
            onDismiss = { previewDiffTarget = null },
        )
    }
}

/**
 * 为 LazyColumn 条目生成保证唯一的 key：首项保留原 key 以稳定展开状态与动画，
 * 发生重复或空白时自动追加消歧后缀，防止 Compose 抛出 duplicate key 崩溃。
 */
internal fun <T> uniqueKeysFor(items: List<T>, baseKey: (T) -> String): List<String> {
    if (items.isEmpty()) return emptyList()
    val counts = HashMap<String, Int>(items.size)
    return items.mapIndexed { idx, item ->
        val raw = baseKey(item).ifBlank { "blank#$idx" }
        val n = counts.getOrDefault(raw, 0)
        counts[raw] = n + 1
        if (n == 0) raw else "$raw#$n"
    }
}

/**
 * Bot 单聊里同一个提问/审批会走两条通道各渲染一次：
 * - 通用 DSH 会话投影 `cards` / `approvals`（蓝色卡、发送回答）；
 * - botmode 控制面 `botQuestions` / `botApprovals`（紫色「XX 需要你确认」）。
 *
 * 两套 id 体系不同，无法按 id 对齐；但 botmode 卡是权威通道（提交走 question.decide /
 * approval.decide，且群聊视图本来只认 botmode 卡）。因此按**内容指纹**剔除通用侧的重复项，
 * 保留 botmode 没有对应物的卡（计划审查 / 行动卡 / 无提问项的卡）。
 */
internal object BotModeCardDedup {
    private val NON_TEXT = Regex("[^\\p{L}\\p{N}]")

    private fun norm(s: String): String = NON_TEXT.replace(s, "").lowercase()

    private fun cardFingerprint(card: DshCards.Card): String =
        norm(card.questions.joinToString(" ") { "${it.header} ${it.question} ${it.detail}" })

    private fun botFingerprint(q: com.dsh.remote.gateway.BotModeModels.BotQuestion): String =
        norm(q.questions.joinToString(" ") { "${it.header} ${it.question} ${it.detail}" })

    /** 短文本要求完全相等，长文本允许一方包含另一方（botmode 正文常带 header 前缀）。 */
    private fun matches(a: String, b: String): Boolean {
        if (a.length < 8 || b.length < 8) return a == b
        return a.contains(b) || b.contains(a)
    }

    fun dedupCards(
        cards: List<DshCards.Card>,
        botQuestions: List<com.dsh.remote.gateway.BotModeModels.BotQuestion>,
    ): List<DshCards.Card> {
        if (botQuestions.isEmpty()) return cards
        val fps = botQuestions.map(::botFingerprint)
        return cards.filterNot { card ->
            card.kind == DshCards.Kind.QUESTION &&
                card.questions.isNotEmpty() &&
                fps.any { matches(cardFingerprint(card), it) }
        }
    }

    private fun approvalFingerprint(tool: String, reason: String): String = norm("$tool $reason")

    fun dedupApprovals(
        approvals: List<com.dsh.remote.gateway.LiveSession.PendingApproval>,
        botApprovals: List<com.dsh.remote.gateway.BotModeModels.BotApproval>,
    ): List<com.dsh.remote.gateway.LiveSession.PendingApproval> {
        if (botApprovals.isEmpty()) return approvals
        val fps = botApprovals.map { approvalFingerprint(it.toolName, it.reason) }
        return approvals.filterNot { pa ->
            val fp = approvalFingerprint(pa.toolName, pa.reason)
            fps.any { matches(fp, it) }
        }
    }
}

/**
 * 倒置列表（`reverseLayout = true`，索引 0 = 最新）里的「停在最新内容上」判定。
 *
 * 倒置后滚动原点是底边：`firstVisibleItemIndex == 0` 表示最新一条已经贴住视口底边，
 * `firstVisibleItemScrollOffset` 是这条消息被滚过去的像素（0 = 一点没滚过去）。
 * 容差沿用 [ChatBottomThresholdDp] 的口径 —— 箭头显隐、autoFollow、冻结流式三者同源。
 *
 * 纯函数，便于单测；空列表（还没排过版）按「在最新端」处理。
 */
internal fun isInvertedListAtLatest(
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    thresholdPx: Int,
): Boolean = firstVisibleIndex <= 0 && firstVisibleOffsetPx <= thresholdPx

/**
 * itemsFlow 的新快照是否应写入 UI 数据 [items]。
 *
 * 只受 [sidebarMoving] 门控：拖侧栏期间冻结数据以保满帧跟手；其余时刻一律应用，
 * 与 autoFollow/阅读位置彻底解耦。阅读位置由 LazyColumn scroll anchoring 与贴底 effect
 * 负责，绝不通过「不更新数据」来保持 —— 后者会让 autoFollow 被贴底滚动误判关闭后，
 * 整个会话的数据流冻结（流式/回复/工具事件全停），表现为「发送不过去、会话不刷新」。
 */
internal fun shouldApplyItemsUpdate(sidebarMoving: Boolean): Boolean = !sidebarMoving

/**
 * 最新行的稳定 key 是否真的换成了新条目。
 *
 * 首帧（previous == null）与列表清空（current == null）都不算「新消息」——
 * 否则进会话 / 切会话时会空滚一次，正好破坏「倒置列表切会话零定位」的设计。
 */
internal fun latestRowKeyChanged(previous: String?, current: String?): Boolean =
    previous != null && current != null && previous != current

/**
 * 新行到达时是否要命令式贴底（修「在最底部发送后新消息不跟随」）。
 *
 * - [ownSend]：新首行是用户自己刚发的乐观气泡。发送瞬间键盘收起会改 bottomPadding，
 *   可能把 autoFollow 误判成「离开底部」，所以自己的消息必须无条件贴底，不看 autoFollow。
 * - [autoFollow]：其它新行（助手新回复 / 网关回灌）只在用户没上翻读历史时贴底，
 *   读历史时保留阅读位置不动。
 * - [sidebarMoving]：拖侧栏期间冻结一切命令式滚动，保证满帧跟手。
 * - [latestKeyChanged]：只在新条目插入时贴底；流式吐字时行 key 不变，倒置布局天然跟随，
 *   没必要每帧抢滚动锁（那正是旧实现去掉命令式滚动的原因，这里不破坏它）。
 */
internal fun shouldSnapToLatest(
    autoFollow: Boolean,
    sidebarMoving: Boolean,
    latestKeyChanged: Boolean,
    ownSend: Boolean = false,
): Boolean = !sidebarMoving && latestKeyChanged && (ownSend || autoFollow)

/**
 * 倒置列表的「回到底部」：滚回索引 0 即可。
 *
 * 倒置列表的索引 0 就是最新一条，且滚动偏移 0 意味着这条消息的底边贴住视口底边 ——
 * 长回复（几千像素）也不需要像正序列表那样再补溢出像素，一次 scrollToItem(0) 到位。
 * 用 animateScrollToItem 而非 scrollToItem：它会取消正在跑的惯性滑动，点击永远有效。
 */
internal suspend fun scrollToLatest(listState: LazyListState, animate: Boolean = true) {
    if (listState.layoutInfo.totalItemsCount <= 0) return
    try {
        if (animate) listState.animateScrollToItem(0) else listState.scrollToItem(0)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        // 列表尚未完成首次布局或并发缩短时忽略滚动异常
    }
}

/** 窗口化初始条数：进入会话只把最新这么多条拍成行。 */
internal const val ChatMessageWindowInitial = 80

/** 滑到最旧端时每次增加的窗口条数。 */
internal const val ChatMessageWindowStep = 80

/**
 * 窗口范围（纯函数，便于单测）：从「最新」往回截 [windowSize] 条，返回 `[start, total)`。
 * 窗口只决定拍平多少行，不改变远端分页的窗口（`session/follow` 的 window 由 LiveSession 决定）。
 */
internal fun chatMessageWindowStart(total: Int, windowSize: Int): Int {
    if (total <= 0) return 0
    val w = windowSize.coerceIn(1, total)
    return (total - w).coerceIn(0, total)
}

@Composable
internal fun AssistantReplyView(
    text: String,
    streaming: Boolean,
    interrupted: Boolean,
    assistantImages: Int,
    light: Boolean,
    vaultRpc: com.dsh.remote.net.DshRpc? = null,
    onLinkClick: (String) -> Unit = {},
    /** 非空时，正文中独占一行的图片引用在原位内联成小缩略图（随流式正文出现，不再堆到尾部）。 */
    loadReferencedImageBytes: (suspend (String) -> Result<ByteArray>)? = null,
) {
    // 流式期间不提取最终卡片；正文清洗内部有廉价标记预检，普通回复零正则。
    val vaultCards = remember(text, streaming) {
        if (streaming) emptyList() else VaultClient.markersIn(text)
    }
    val bodyText = remember(text) { InjectedContext.strip(VaultClient.stripMarkers(text)) }
    // 1%~3% 微对比色阶分层：回复区靠底色差与周边区分，不画生硬边框；暗底用白叠加，浅底用墨叠加。
    val replyLayer = if (light) Color(0xFF0F172A).copy(alpha = 0.02f) else Color.White.copy(alpha = 0.025f)
    val imageBlock: (@Composable (String, String) -> Unit)? = if (loadReferencedImageBytes == null) {
        null
    } else {
        { alt, src ->
            ReplyMarkdownImage(
                alt = alt,
                source = src,
                light = light,
                loadBytes = loadReferencedImageBytes,
            )
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(replyLayer)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        if (bodyText.isNotBlank()) {
            // 流式与落定都走同一个 Markdown 组件：边收边渲染标题/列表/代码块/表格，
            // 回答结束时不再从纯文本「跳变」成排版。整段包在 SelectionContainer 内，
            // 流式期间同样可以选中复制。
            SelectionContainer {
                Column(Modifier.fillMaxWidth()) {
                    if (streaming) {
                        val split = remember(bodyText) { streamingStablePrefix(bodyText) }
                        StreamingMarkdownBody(bodyText, split, onLinkClick = onLinkClick, imageBlock = imageBlock)
                        Text("▍", color = MaterialTheme.colorScheme.primary, fontSize = 15.sp)
                    } else {
                        MarkdownBlock(bodyText, streaming = false, onLinkClick = onLinkClick, imageBlock = imageBlock)
                    }
                }
            }
        }
        if (!streaming) {
            vaultCards.forEach { cardId ->
                VaultCardView(rpc = vaultRpc, cardId = cardId, light = light)
            }
        }
        if (assistantImages > 0) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text("包含 $assistantImages 张图片", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (interrupted) {
            Spacer(Modifier.height(4.dp))
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = if (light) Color(0xFFE6E9EF) else BubbleGray,
            ) {
                Text(
                    "已停止",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * 发送气泡配色契约（浅色浅蓝 / 深色亮蓝）。
 * 集中成纯函数便于单测与跨入口复用，避免各处再写死色值。
 */
internal object UserBubbleColors {
    val lightBubble = Color(0xFFCBE5FE)
    val darkBubble = Color(0xFF0174E9)
    val lightText = Color(0xFF1F2329)
    val darkText = Color(0xFFF5FAFF)

    fun bubble(light: Boolean): Color = if (light) lightBubble else darkBubble
    fun text(light: Boolean): Color = if (light) lightText else darkText
}

@Composable
internal fun UserBubble(
    text: String,
    light: Boolean = false,
    images: Int = 0,
    files: Int = 0,
    attachments: List<MessageAttachment> = emptyList(),
    loadAttachmentBytes: suspend (MessageAttachment) -> ByteArray? = { null },
) {
    val visibleText = remember(text) { InjectedContext.strip(text) }
    // 发送气泡配色：浅色模式浅蓝 #CBE5FE，深色模式亮蓝 #0174E9（文字取高对比色）。
    val bubbleColor = UserBubbleColors.bubble(light)
    val userTextColor = UserBubbleColors.text(light)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
            // wrapContentWidth + widthIn(max) 让气泡长度随内容变化，长文本才折行、上限 310dp
            modifier = Modifier.widthIn(max = 310.dp).wrapContentWidth(),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                if (visibleText.isNotBlank()) {
                    // 用户发送的内容也走同一个 Markdown 组件：与回复一致地渲染标题/列表/代码块/链接，
                    // wrapWidth=true 让正文按内容宽度包裹，气泡不会撑满 310dp 上限。
                    SelectionContainer {
                        CompositionLocalProvider(LocalContentColor provides userTextColor) {
                            MarkdownBody(
                                md = visibleText,
                                onLinkClick = null,
                                wrapWidth = true,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
                if (attachments.isNotEmpty()) {
                    if (visibleText.isNotBlank()) Spacer(Modifier.height(8.dp))
                    UserAttachmentPanel(
                        attachments = attachments,
                        light = light,
                        loadAttachmentBytes = loadAttachmentBytes,
                    )
                } else if (images > 0 || files > 0) {
                    if (visibleText.isNotBlank()) Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (images > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.Image,
                                    contentDescription = "图片",
                                    tint = if (light) Color(0xFF1F2329) else LocalContentColor.current,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(3.dp))
                                Text("$images 张图片", color = if (light) Color(0xFF1F2329) else Color.Unspecified, fontSize = 12.sp)
                            }
                        }
                        if (files > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.AttachFile,
                                    contentDescription = "文件",
                                    tint = if (light) Color(0xFF1F2329) else LocalContentColor.current,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(3.dp))
                                Text("$files 个文件", color = if (light) Color(0xFF1F2329) else Color.Unspecified, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 已发送消息的附件区：图片只铺一排缩略图，超出气泡宽度就左右滑动查看；
 * 文件仍逐张铺卡片（名称 + 类型 · 大小）。
 * 点击任意附件打开预览；图片字节按需从 `session/attachment` 取，失败给占位而不是空白。
 */
@Composable
private fun UserAttachmentPanel(
    attachments: List<MessageAttachment>,
    light: Boolean,
    loadAttachmentBytes: suspend (MessageAttachment) -> ByteArray?,
) {
    var preview by remember { mutableStateOf<AttachmentPreviewPayload?>(null) }
    val imageList = remember(attachments) { attachments.filter { it.isImage } }
    val fileList = remember(attachments) { attachments.filterNot { it.isImage } }
    val imageScroll = rememberScrollState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (imageList.isNotEmpty()) {
            // 单排横向滑动：图片再多也不折行，气泡高度恒定。
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(imageScroll),
            ) {
                imageList.forEach { att ->
                    UserAttachmentThumb(
                        attachment = att,
                        light = light,
                        widthDp = if (imageList.size == 1) 200 else 136,
                        square = imageList.size > 1,
                        loadAttachmentBytes = loadAttachmentBytes,
                        onOpen = { bytes -> preview = att.toPreviewPayload(bytes) },
                    )
                }
            }
        }
        fileList.forEach { att ->
            AttachmentFileCard(
                name = att.name,
                mediaType = att.mediaType,
                bytes = att.bytes,
                light = light,
                onClick = { preview = att.toPreviewPayload(null) },
            )
        }
    }
    preview?.let { payload ->
        AttachmentPreviewDialog(payload = payload, onDismiss = { preview = null })
    }
}

@Composable
private fun UserAttachmentThumb(
    attachment: MessageAttachment,
    light: Boolean,
    widthDp: Int,
    square: Boolean = false,
    loadAttachmentBytes: suspend (MessageAttachment) -> ByteArray?,
    onOpen: (ByteArray?) -> Unit,
) {
    val key = attachment.attachmentId.ifBlank { "${attachment.name}|${attachment.bytes}" }
    var bytes by remember(key) { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(key) {
        bytes = runCatching { loadAttachmentBytes(attachment) }.getOrNull()
    }
    // 单排里统一正方形裁切，行高不随每张图的原始比例跳；单图时保留原始比例。
    val ratio = if (square) {
        1f
    } else if (attachment.width > 0 && attachment.height > 0) {
        attachment.width.toFloat() / attachment.height.toFloat()
    } else {
        1f
    }
    AttachmentImageThumb(
        bytes = bytes,
        name = attachment.name,
        light = light,
        widthDp = widthDp,
        ratio = ratio,
        onClick = { onOpen(bytes) },
    )
}

@Composable
private fun DshRetryRow(item: ChatTranscript.ChatItem, light: Boolean) {
    val info = item.retryInfo ?: return
    var open by remember(item.key) { mutableStateOf(false) }
    val muted = if (light) Color(0xFF6B7280) else MaterialTheme.colorScheme.onSurfaceVariant
    val hasFailure = info.failureMessage.isNotBlank() || info.failureCode.isNotBlank()
    val isRunning = info.state == "scheduled" || info.state == "started"
    val stateColor = traceStateColor(isError = hasFailure && info.state != "started", isRunning = isRunning && !hasFailure)
    val glyph = if (hasFailure) AgentTraceGlyph.ERROR_EXCEPTION else AgentTraceGlyph.RETRY_LOOP
    val stateLabel = when (info.state) {
        "cancelled" -> "模型请求重试已取消"
        "started" -> "已重试模型请求"
        else -> "等待重试模型请求"
    }
    val maxStr = info.maxRetries?.toString() ?: "∞"
    val secs = ((info.delayMs + 999L) / 1000L).coerceAtLeast(1L)
    val cardBg = if (hasFailure) stateColor.copy(alpha = if (light) 0.04f else 0.06f) else if (light) Color.White else SurfaceWhite

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = cardBg,
        border = BorderStroke(1.dp, stateColor.copy(alpha = 0.32f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { open = !open },
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                AgentSvgBadge(
                    glyph = glyph,
                    overrideColor = stateColor,
                    boxSize = 24.dp,
                    iconSize = 13.dp,
                    cornerRadius = 7.dp,
                    activePulse = info.state == "started",
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "$stateLabel（${info.retry}/$maxStr） · ${secs}s",
                    fontSize = 12.5.sp,
                    color = if (hasFailure) stateColor else if (light) Color(0xFF374151) else Color(0xFFE2E4ED),
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = muted,
                    modifier = Modifier.size(15.dp),
                )
            }
            if (open) {
                Column(Modifier.padding(start = 32.dp, top = 5.dp, bottom = 2.dp)) {
                    Text("重试延迟：${info.delayMs}毫秒", fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = muted)
                    if (info.failureMessage.isNotBlank()) {
                        Text("失败原因：${info.failureMessage}", fontSize = 11.5.sp, color = TraceErrorRed)
                    }
                }
            }
        }
    }
}

@Composable
private fun DshCompactionRow(item: ChatTranscript.ChatItem, light: Boolean) {
    val info = item.compactionInfo ?: return
    var open by remember(item.key) { mutableStateOf(false) }
    val muted = if (light) Color(0xFF8C93A1) else Color(0xFF8E95A5)
    val accent = AgentTraceGlyph.CONTEXT_COMPACT.color
    val stateColor = when {
        info.failed -> TraceErrorRed
        info.running -> accent
        else -> muted
    }
    val expandable = info.summary.isNotBlank() || info.failed
    // 对齐官方 `message.compaction*` 文案：标题「上下文已压缩」，摘要「已压缩 N 条历史记录（约 X tokens）」
    val title = when {
        info.running -> "正在压缩…"
        info.failed -> "上下文压缩未应用"
        else -> "上下文已压缩"
    }
    val summary = when {
        info.running -> "温习历史生成摘要中"
        info.failed -> CommandResultText.humanize(info.error)
        info.itemsCount > 0 && info.tokens > 0 -> "已压缩 ${info.itemsCount} 条历史记录（约 ${info.tokens} tokens）"
        info.itemsCount > 0 -> "已压缩 ${info.itemsCount} 条历史记录"
        info.summary.isNotBlank() -> "点击查看压缩摘要"
        else -> "压缩摘要不可用"
    }
    val chevronRot by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        animationSpec = tween(200),
        label = "compactionChevron",
    )
    // 与工具调用同一种行式：无卡片背板、单行标题 + 分隔点 + 摘要 + 折叠箭头，行首一个 SVG 图标
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = expandable) { open = !open }
            .padding(vertical = 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            AgentSvgIcon(
                glyph = AgentTraceGlyph.CONTEXT_COMPACT,
                tint = stateColor,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(6.dp))
            val rowSp = (DshTheme.terminalFontSizeSp - 0.5f).coerceIn(10f, 20f)
            ShimmerSweepText(
                text = title,
                active = info.running,
                baseColor = stateColor,
                highlightColor = if (light) Color(0xFF1F2937) else Color(0xFFFFFFFF),
                fontSize = rowSp.sp,
                lineHeight = (rowSp * 1.44f).sp,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            Text("·", fontSize = rowSp.sp, color = muted.copy(alpha = 0.7f))
            Spacer(Modifier.width(6.dp))
            Text(
                text = summary,
                fontSize = rowSp.sp,
                lineHeight = (rowSp * 1.44f).sp,
                color = if (info.failed) TraceErrorRed.copy(alpha = 0.9f) else muted,
                maxLines = if (open) 3 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (expandable) {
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
        }
        AnimatedVisibility(visible = open && expandable) {
            Column(Modifier.padding(start = 20.dp, top = 6.dp, bottom = 2.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (light) Color(0xFFF6F7FA) else ChipBg)
                        .padding(10.dp),
                ) {
                    MarkdownBody(info.summary.ifBlank { CommandResultText.humanize(info.error) }, streaming = false)
                }
            }
        }
    }
}

@Composable
internal fun DshNoticeRow(
    item: ChatTranscript.ChatItem,
    light: Boolean,
    onDismissFailed: (() -> Unit)? = null,
    onRetryFailed: (() -> Unit)? = null,
) {
    val isErr = item.text.contains("失败") || item.text.contains("错误") || item.sendFailed
    val stateColor = traceStateColor(isError = isErr, isRunning = false)
    val glyph = if (isErr) AgentTraceGlyph.ERROR_EXCEPTION else AgentTraceGlyph.CONTEXT_INJECTION
    val textColor = if (isErr) {
        if (light) Color(0xFFB91C1C) else TraceErrorRed
    } else {
        if (light) Color(0xFF6B7280) else MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isErr) stateColor.copy(alpha = 0.08f) else Color.Transparent,
        border = if (isErr) BorderStroke(1.dp, stateColor.copy(alpha = 0.30f)) else null,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = if (isErr) 8.dp else 2.dp, vertical = 6.dp),
        ) {
            AgentSvgBadge(glyph = glyph, overrideColor = stateColor, boxSize = 22.dp, iconSize = 12.dp, cornerRadius = 6.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = item.text,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = textColor,
                modifier = Modifier.weight(1f),
            )
            if (onRetryFailed != null) {
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = LinkBlue.copy(alpha = 0.14f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onRetryFailed),
                ) {
                    Text(
                        text = "重填",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = LinkBlue,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
            if (onDismissFailed != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "关闭提示",
                    tint = textColor.copy(alpha = 0.75f),
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismissFailed)
                        .padding(2.dp),
                )
            }
        }
    }
}

/**
 * 流式文本的稳定前缀切点（纯函数，便于单测）：最后一个空行之后的偏移。
 *
 * 空行之前的内容不会再变（Markdown 段落边界），可以固定成静态 Text；
 * 没有空行时返回 0，整段都算活跃尾段（与旧的整段纯文本渲染等价）。
 */
internal fun streamingStablePrefix(text: String): Int {
    val idx = text.lastIndexOf("\n\n")
    return if (idx < 0) 0 else idx + 2
}

private val REPLY_URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/** HTTP 等由系统处理的链接；其它自定义 scheme 不冒充宿主机文件路径。 */
internal fun isExternalReplyLink(target: String): Boolean {
    val value = target.trim()
    return value.startsWith("http://", ignoreCase = true) ||
        value.startsWith("https://", ignoreCase = true) ||
        value.startsWith("mailto:", ignoreCase = true) ||
        value.startsWith("tel:", ignoreCase = true)
}

/** 回复里可由 DSH `workspaceFiles/read*` 读取的宿主机文件目标。 */
internal fun isHostFileReplyLink(target: String): Boolean {
    val value = target.trim()
    if (value.isBlank() || value.startsWith("#")) return false
    if (value.startsWith("file://", ignoreCase = true) ||
        value.startsWith("dsh-resource://file/", ignoreCase = true)
    ) return true
    if (value.startsWith("/") || value.startsWith("~/") || value.startsWith("./") ||
        value.startsWith("../") || value.startsWith("\\\\")
    ) return true
    if (value.length >= 3 && value[0].isLetter() && value[1] == ':' &&
        (value[2] == '/' || value[2] == '\\')
    ) return true
    return !REPLY_URI_SCHEME.containsMatchIn(value)
}

/** 将 file/dsh-resource URI 统一为读取接口接受的路径，保留空格与中文。 */
internal fun normalizeReplyFileTarget(target: String): String {
    var value = target.trim()
    if (value.startsWith('<') && value.endsWith('>') && value.length >= 2) {
        value = value.substring(1, value.lastIndex)
    }
    when {
        value.startsWith("dsh-resource://file/absolute/", ignoreCase = true) -> {
            value = value.substring("dsh-resource://file/absolute/".length)
            if (!value.startsWith("/") && !(value.length >= 2 && value[1] == ':')) value = "/$value"
        }
        value.startsWith("dsh-resource://file/session/", ignoreCase = true) -> {
            val rest = value.substring("dsh-resource://file/session/".length)
            val slash = rest.indexOf('/')
            if (slash >= 0) value = rest.substring(slash + 1)
        }
        value.startsWith("file://", ignoreCase = true) -> {
            value = value.substring("file://".length)
            if (value.startsWith("localhost/")) value = value.substring("localhost".length)
            if (value.length >= 3 && value[0] == '/' && value[1].isLetter() && value[2] == ':') {
                value = value.substring(1)
            }
        }
    }
    if (value.contains('%')) {
        value = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
    return value.trim()
}

@Composable
private fun MarkdownBlock(
    text: String,
    streaming: Boolean,
    onLinkClick: (String) -> Unit = {},
    imageBlock: (@Composable (alt: String, source: String) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Column(Modifier.fillMaxWidth()) {
            MarkdownBody(text, streaming = streaming, onLinkClick = onLinkClick, imageBlock = imageBlock)
            if (streaming) Text("▍", color = MaterialTheme.colorScheme.primary, fontSize = 15.sp)
        }
    }
}

@Composable
private fun BotEmptyHero(
    bot: com.dsh.remote.gateway.BotModeModels.BotInfo?,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxSize().padding(horizontal = 24.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (bot == null) {
                Text(
                    text = "BOT 模式已就绪",
                    color = TextWhite,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "向右滑动打开左侧侧边栏，选择一个 BOT 或点击右上角「+」新建 BOT 开始对话。",
                    color = TextGray,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(64.dp),
                ) {
                    BotAvatarView(
                        prefs = bot.effectiveAvatarPrefs(),
                        stateKey = if (bot.running) "thinking" else "idle",
                        animated = true,
                        modifier = Modifier.size(64.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = bot.name,
                    color = TextWhite,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (bot.role.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = bot.role,
                        color = LinkBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (bot.instructions.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceWhite.copy(alpha = 0.7f),
                        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.5f)),
                    ) {
                        Text(
                            text = bot.instructions,
                            color = TextGray,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "向左滑动或点击右上角屏幕图标，可查看与接管「${bot.name}」的虚拟屏幕。",
                    color = TextGray.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}

@Composable
private fun BotRoomTranscriptView(
    room: com.dsh.remote.gateway.BotModeModels.BotRoomInfo,
    bots: List<com.dsh.remote.gateway.BotModeModels.BotInfo> = emptyList(),
    /** 由外层 ChatReplicaScreen 传入，与「回到底部」箭头共享同一实例；群聊滚动必须更新它，箭头点击才能生效。 */
    listState: LazyListState,
    helps: List<com.dsh.remote.gateway.BotModeModels.BotScreenHelp>,
    approvals: List<com.dsh.remote.gateway.BotModeModels.BotApproval>,
    questions: List<com.dsh.remote.gateway.BotModeModels.BotQuestion>,
    light: Boolean,
    contentPadding: PaddingValues,
    vaultRpc: com.dsh.remote.net.DshRpc? = null,
    modifier: Modifier = Modifier,
    onDecideScreenHelp: (helpId: String, decision: String, note: String) -> Unit,
    onDecideApproval: (approvalId: String, decision: String) -> Unit,
    onDecideQuestion: (questionId: String, answers: kotlinx.serialization.json.JsonObject) -> Unit,
    onOpenVirtualScreenTakeover: (botId: String) -> Unit,
    onControlRoom: (roomId: String, action: String) -> Unit,
    artifacts: List<com.dsh.remote.gateway.BotModeModels.BotArtifact> = emptyList(),
    artifactsLoading: Boolean = false,
    artifactsError: String? = null,
    artifactBusyId: String? = null,
    onRefreshArtifacts: (botId: String?, roomId: String?) -> Unit = { _, _ -> },
    onDownloadArtifact: (com.dsh.remote.gateway.BotModeModels.BotArtifact) -> Unit = {},
    onLoadArtifactPreview: suspend (artifactId: String, botId: String?) -> Result<com.dsh.remote.gateway.BotModeModels.DownloadedArtifact> = { _, _ ->
        Result.failure(IllegalStateException("未连接网关"))
    },
    onDownloadArtifactsBundle: (ids: List<String>, botId: String?, roomId: String?, filename: String) -> Unit = { _, _, _, _ -> },
    onPickUploadArtifact: (botId: String, roomId: String?) -> Unit = { _, _ -> },
    onDeleteArtifact: (artifactId: String, botId: String?) -> Unit = { _, _ -> },
    downloadTasks: Map<String, com.dsh.remote.download.DownloadTaskState> = emptyMap(),
    onOpenDownloaded: (String) -> Unit = {},
    onLinkClick: (String) -> Unit = {},
) {
    var roomArtifactsOpen by remember(room.id) { mutableStateOf(false) }
    // 倒置列表：新消息在索引 0，所以这里按「新 → 旧」喂数据；同时过滤掉网关自动派发的 [vault] 等内部服务消息
    val transcriptDesc = remember(room.transcript) {
        room.transcript
            .filterNot { m -> m.kind == "user" && InjectedContext.isHiddenSystemUserMessage(m.text) }
            .asReversed()
    }
    val roomArtifactCount = remember(artifacts, room.id) { artifacts.count { it.roomId == room.id } }
    // 倒置列表：索引 0 = 最新，LazyListState 初值就在底部，进群聊不再需要 scrollToItem(totalCount)。

    // @提及胶囊：名字→该 BOT 形象的本地解析器；用户发送与 BOT 回复共用同一套胶囊样式。
    val mentionAvatarSlot: @Composable (String) -> Unit = { mentionName ->
        val prefs = resolveMentionAvatarPrefs(mentionName, bots, room)
        if (prefs != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.85f)),
            ) {
                BotAvatarView(prefs = prefs, stateKey = "idle", animated = false, modifier = Modifier.size(13.dp))
            }
        }
    }
    val mentionTint = if (light) Color(0xFF0A7CFF) else Color(0xFF22D3EE)

    CompositionLocalProvider(
        LocalMentionAvatarSlot provides mentionAvatarSlot,
        LocalMentionTint provides mentionTint,
    ) {
    LazyColumn(
        state = listState,
        reverseLayout = true,
        // 与单聊一致：倒置不交换物理边缘，top = 顶部形象预留，bottom = 输入栏让位。
        contentPadding = transcriptPhysicalPadding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        itemsIndexed(helps, key = { _, h -> "room-help-${h.id}" }) { _, help ->
            BotScreenHelpSessionCard(
                help = help,
                light = light,
                onOpenTakeover = { onOpenVirtualScreenTakeover(help.botId) },
                onRelease = { note -> onDecideScreenHelp(help.id, "release", note) },
                onCancel = { note -> onDecideScreenHelp(help.id, "cancel", note) },
            )
        }
        itemsIndexed(approvals, key = { _, ap -> "room-ap-${ap.id}" }) { _, ap ->
            BotApprovalSessionCard(
                approval = ap,
                light = light,
                onDecide = { dec -> onDecideApproval(ap.id, dec) },
            )
        }
        itemsIndexed(questions, key = { _, q -> "room-q-${q.id}" }) { _, q ->
            BotQuestionSessionCard(
                question = q,
                light = light,
                onSubmit = { answers -> onDecideQuestion(q.id, answers) },
            )
        }
        if (room.transcript.isEmpty()) {
            item(key = "room-empty-${room.id}") {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                ) {
                    Text(
                        text = "在下方输入目标或问题，群内 BOT 将协同讨论并回复。",
                        color = TextGray,
                        fontSize = 13.sp,
                    )
                }
            }
        } else {
            itemsIndexed(transcriptDesc, key = { _, m -> "rmsg-${m.id}" }) { _, msg ->
                when (msg.kind) {
                    "user" -> {
                        // 与标准模式完全一致：右侧气泡、不显示头像与名称；正文走同一套 UserBubble。
                        UserBubble(text = InjectedContext.strip(msg.text), light = light)
                        Spacer(Modifier.height(10.dp))
                    }
                    "system" -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Text(
                                text = msg.text,
                                color = TextGray,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                    else -> {
                        val bColor = parseBotColor(msg.color)
                        // 群聊里每条 BOT 回复都必须带自己的形象和名字（解析规则见 resolveRoomMessageAuthor）
                        val author = resolveRoomMessageAuthor(msg, room, bots)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // 头像底盘：BOT 主题色 16% 铺底，形象居中绘制（26dp），和左侧栏 / 顶栏同一套形象
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(bColor.copy(alpha = 0.16f)),
                                ) {
                                    BotAvatarView(
                                        prefs = author.prefs,
                                        // 静态渲染：列表里可能同时出现多条同一 BOT 的回复，
                                        // 逐条跑动画会白烧帧；「正在干嘛」由顶部形象下方气泡统一表达。
                                        stateKey = "idle",
                                        animated = false,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = author.name,
                                    color = TextWhite,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (author.role.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = author.role,
                                        color = bColor,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            // 正文与名字左缘对齐（30dp 头像 + 8dp 间距），像群聊里的一条条 BOT 发言
                            val vaultCards = remember(msg.text) { VaultClient.markersIn(msg.text) }
                            val bodyText = remember(msg.text) { InjectedContext.strip(VaultClient.stripMarkers(msg.text)) }
                            Box(Modifier.padding(start = 38.dp)) {
                                Column {
                                    if (bodyText.isNotBlank()) {
                                        SelectionContainer {
                                            MarkdownBody(md = bodyText, onLinkClick = onLinkClick)
                                        }
                                    }
                                    vaultCards.forEach { cardId ->
                                        VaultCardView(rpc = vaultRpc, cardId = cardId, light = light)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 群聊「XXbot 正在干嘛」不在这里占一行：已上移到顶部 BOT 形象下方的气泡（见 BotAvatarModule.activityText）。

        item(key = "room-header-${room.id}") {
            val roomColor = parseBotColor(room.color)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceWhite.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(roomColor.copy(alpha = 0.2f)),
                        ) {
                            Text(room.name.take(1).uppercase(), color = roomColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(room.name, color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            val names = room.members.joinToString(" · ") { it.name }.ifBlank { "${room.memberIds.size} 位 BOT 成员" }
                            Text(names, color = TextGray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { roomArtifactsOpen = true }) {
                            Text(
                                text = if (roomArtifactCount > 0) "产物($roomArtifactCount)" else "产物",
                                color = LinkBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (room.running) {
                            TextButton(onClick = { onControlRoom(room.id, "stop") }) {
                                Text("停止", color = Color(0xFFEF4444), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        } else if (room.needsYou || room.status == "paused" || room.status == "stalled" || room.status == "capped") {
                            TextButton(onClick = { onControlRoom(room.id, "continue") }) {
                                Text("继续讨论", color = LinkBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (room.purpose.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(room.purpose, color = TextGray, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        }

    }
    } // CompositionLocalProvider（@提及胶囊形象注入）

    if (roomArtifactsOpen) {
        val uploadBotId = room.leadBotId.ifBlank { room.members.firstOrNull()?.id.orEmpty() }
        BotArtifactsSheet(
            title = "${room.name} · 群聊网关产物",
            scopeBotId = uploadBotId.takeIf { it.isNotBlank() },
            scopeRoomId = room.id,
            artifacts = artifacts,
            loading = artifactsLoading,
            errorMessage = artifactsError,
            busyId = artifactBusyId,
            onRefresh = onRefreshArtifacts,
            onDownloadArtifact = onDownloadArtifact,
            onLoadPreview = onLoadArtifactPreview,
            onDownloadBundle = onDownloadArtifactsBundle,
            onUploadArtifact = if (uploadBotId.isNotBlank()) onPickUploadArtifact else null,
            onDeleteArtifact = onDeleteArtifact,
            onDismiss = { roomArtifactsOpen = false },
            downloadTasks = downloadTasks,
            onOpenDownloaded = onOpenDownloaded,
        )
    }
}

@Composable
private fun BotScreenHelpSessionCard(
    help: com.dsh.remote.gateway.BotModeModels.BotScreenHelp,
    light: Boolean,
    onOpenTakeover: () -> Unit,
    onRelease: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    var note by remember(help.id) { mutableStateOf("") }
    // 0=待用户决定，1=已接管（等待交还/取消），2=已结束
    var phase by remember(help.id) { mutableIntStateOf(0) }
    var finished by remember(help.id) { mutableStateOf<Pair<String, Boolean>?>(null) }

    val cardBg = if (light) Color(0xFFFFFFFF) else SurfaceWhite
    val borderCol = if (light) Color(0xFFE2E2E6) else BorderLight
    val textCol = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val secondaryCol = if (light) Color(0xFF8B8B91) else Color(0xFF98989F)
    val boardCol = if (light) Color(0xFFF2F2F4) else ChipBg
    val outlineCol = if (light) Color(0xFFD8D8DE) else BorderLight
    val primaryBg = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val primaryText = if (light) Color(0xFFFFFFFF) else Color(0xFF0A0A0C)
    val successCol = if (light) Color(0xFF1A7F4B) else Color(0xFF4CC38A)
    val dangerCol = if (light) Color(0xFFB3261E) else Color(0xFFFF8A80)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(1.dp, borderCol),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Monitor,
                    contentDescription = null,
                    tint = textCol,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("请求接管屏幕", color = textCol, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "${help.botName.ifBlank { "Agent" }} 需要你操作",
                    color = secondaryCol,
                    fontSize = 13.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            // 需求原因：因为什么原因需要接管屏幕
            Surface(shape = RoundedCornerShape(14.dp), color = boardCol, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (help.reason.isNotBlank()) help.reason else "当前屏幕等待人工接管",
                    color = textCol,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }

            when (phase) {
                0 -> {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NewCardPrimaryButton("接管", primaryBg, primaryText, borderCol, Modifier.weight(1f)) {
                            phase = 1
                            onOpenTakeover()
                        }
                        Spacer(Modifier.width(10.dp))
                        NewCardTextButton("拒绝", secondaryCol) {
                            finished = "已拒绝" to false
                            phase = 2
                            onCancel("")
                        }
                    }
                }
                1 -> {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        singleLine = true,
                        placeholder = { Text("可选：交还时附带说明（如已登录/已完成验证）", color = secondaryCol, fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NewCardPrimaryButton("已完成交还", primaryBg, primaryText, borderCol, Modifier.weight(1f)) {
                            finished = "已交还" to true
                            phase = 2
                            onRelease(note.trim())
                        }
                        Spacer(Modifier.width(10.dp))
                        NewCardTextButton("取消", secondaryCol) {
                            finished = "已取消" to false
                            phase = 2
                            onCancel(note.trim())
                        }
                    }
                }
                else -> {
                    Spacer(Modifier.height(16.dp))
                    finished?.let { NewCardResult(it.first, it.second, successCol, dangerCol) }
                }
            }
        }
    }
}

@Composable
private fun BotApprovalSessionCard(
    approval: com.dsh.remote.gateway.BotModeModels.BotApproval,
    light: Boolean,
    onDecide: (String) -> Unit,
) {
    var decided by remember(approval.id) { mutableStateOf<Pair<String, Boolean>?>(null) }

    // 目标样式：中性黑白灰卡片。命令放灰底等宽块；按钮「本次允许 / 始终允许 / 拒绝」；点选后原地显示结果。
    val cardBg = if (light) Color(0xFFFFFFFF) else SurfaceWhite
    val borderCol = if (light) Color(0xFFE2E2E6) else BorderLight
    val textCol = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val secondaryCol = if (light) Color(0xFF8B8B91) else Color(0xFF98989F)
    val boardCol = if (light) Color(0xFFF2F2F4) else ChipBg
    val outlineCol = if (light) Color(0xFFD8D8DE) else BorderLight
    val hoverCol = if (light) Color(0xFFECECEF) else BubbleGray
    val primaryBg = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val primaryText = if (light) Color(0xFFFFFFFF) else Color(0xFF0A0A0C)
    val successCol = if (light) Color(0xFF1A7F4B) else Color(0xFF4CC38A)
    val dangerCol = if (light) Color(0xFFB3261E) else Color(0xFFFF8A80)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(1.dp, borderCol),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = textCol,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("请求权限", color = textCol, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Agent 想执行命令",
                    color = secondaryCol,
                    fontSize = 13.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            // 命令内容：需要审批的指令权限
            Surface(shape = RoundedCornerShape(14.dp), color = boardCol, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = approval.toolName.ifBlank { "（未指定命令）" },
                    color = textCol,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                )
            }
            if (approval.reason.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(approval.reason, color = secondaryCol, fontSize = 12.5.sp, lineHeight = 18.sp)
            }
            Spacer(Modifier.height(16.dp))

            val current = decided
            if (current == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NewCardPrimaryButton("本次允许", primaryBg, primaryText, borderCol, Modifier.weight(1f)) {
                        decided = "已允许 · 本次" to true; onDecide("once")
                    }
                    Spacer(Modifier.width(10.dp))
                    NewCardOutlineButton("始终允许", outlineCol, textCol, hoverCol, Modifier.weight(1f)) {
                        decided = "已允许 · 始终" to true; onDecide(if (approval.roomId.isBlank()) "always" else "session")
                    }
                    Spacer(Modifier.width(10.dp))
                    NewCardTextButton("拒绝", secondaryCol) {
                        decided = "已拒绝" to false; onDecide("deny")
                    }
                }
            } else {
                NewCardResult(current.first, current.second, successCol, dangerCol)
            }
        }
    }
}

/** 新卡片样式的主按钮：填充色、14dp 圆角、最小高度 40dp。 */
@Composable
private fun NewCardPrimaryButton(
    label: String,
    bg: Color,
    fg: Color,
    borderCol: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, borderCol),
        modifier = modifier.height(40.dp)
            .clip(RoundedCornerShape(14.dp))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .alpha(if (enabled) 1f else 0.35f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** 新卡片样式的描边次按钮。 */
@Composable
private fun NewCardOutlineButton(
    label: String,
    outlineCol: Color,
    textCol: Color,
    hoverCol: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, outlineCol),
        modifier = modifier.height(40.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = textCol, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** 新卡片样式的纯文字按钮（拒绝 / 跳过）。 */
@Composable
private fun NewCardTextButton(label: String, color: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.height(40.dp).clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
    ) {
        Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 新卡片样式的操作结果行：成功绿勾 / 失败红叉 + 文案。 */
@Composable
private fun NewCardResult(text: String, ok: Boolean, successCol: Color, dangerCol: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(40.dp)) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Close,
            contentDescription = null,
            tint = if (ok) successCol else dangerCol,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, color = if (ok) successCol else dangerCol, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BotQuestionSessionCard(
    question: com.dsh.remote.gateway.BotModeModels.BotQuestion,
    light: Boolean,
    onSubmit: (kotlinx.serialization.json.JsonObject) -> Unit,
) {
    val items = question.questions
    var index by remember(question.id) { mutableIntStateOf(0) }
    var submitted by remember(question.id) { mutableStateOf(false) }
    var cancelled by remember(question.id) { mutableStateOf(false) }
    val selected = remember(question.id) { mutableStateMapOf<String, List<String>>() }
    val customInputs = remember(question.id) { mutableStateMapOf<String, String>() }

    val cardBg = if (light) Color(0xFFFFFFFF) else SurfaceWhite
    val borderCol = if (light) Color(0xFFE2E2E6) else BorderLight
    val textCol = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val secondaryCol = if (light) Color(0xFF8B8B91) else Color(0xFF98989F)
    val boardCol = if (light) Color(0xFFF2F2F4) else ChipBg
    val outlineCol = if (light) Color(0xFFD8D8DE) else BorderLight
    val primaryBg = if (light) Color(0xFF17171A) else Color(0xFFF5F5F7)
    val primaryText = if (light) Color(0xFFFFFFFF) else Color(0xFF0A0A0C)
    val successCol = if (light) Color(0xFF1A7F4B) else Color(0xFF4CC38A)
    val dangerCol = if (light) Color(0xFFB3261E) else Color(0xFFFF8A80)

    val isLast = index >= items.lastIndex
    val current = items.getOrNull(index)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(1.dp, borderCol),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Filled.Forum,
                    contentDescription = null,
                    tint = textCol,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("提问", color = textCol, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f))
                Text(
                    if (items.isNotEmpty()) "${index + 1} / ${items.size}" else "0 / 0",
                    color = secondaryCol,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = 8.dp, top = 3.dp),
                )
            }

            if (cancelled) {
                Spacer(Modifier.height(16.dp))
                NewCardResult("已取消", false, successCol, dangerCol)
            } else if (submitted) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = successCol, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("已提交", color = successCol, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(10.dp))
                items.forEachIndexed { i, item ->
                    val answer = buildList {
                        selected[item.id].orEmpty().forEach { add(it) }
                        customInputs[item.id]?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString("、")
                    Surface(shape = RoundedCornerShape(14.dp), color = boardCol, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text("${i + 1}. ${item.question}", color = secondaryCol, fontSize = 13.sp, lineHeight = 18.sp)
                            Text(
                                answer.ifBlank { "已跳过" },
                                color = if (answer.isBlank()) secondaryCol else textCol,
                                fontSize = 14.sp, fontWeight = if (answer.isBlank()) FontWeight.Normal else FontWeight.Medium,
                                lineHeight = 20.sp,
                            )
                        }
                    }
                    if (i < items.lastIndex) Spacer(Modifier.height(10.dp))
                }
            } else if (current != null) {
                Spacer(Modifier.height(14.dp))
                if (current.header.isNotBlank()) {
                    Text(current.header, color = textCol, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    if (current.multiSelect) "${current.question}（可多选）" else current.question,
                    color = textCol,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 21.sp,
                )
                if (current.detail.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(current.detail, color = secondaryCol, fontSize = 12.5.sp, lineHeight = 18.sp)
                }

                val curSel = selected[current.id].orEmpty()
                if (current.options.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    current.options.forEach { opt ->
                        val isSel = opt.label in curSel
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSel) boardCol else Color.Transparent,
                            border = BorderStroke(1.dp, if (isSel) textCol else outlineCol),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    selected[current.id] = if (current.multiSelect) {
                                        if (isSel) curSel - opt.label else curSel + opt.label
                                    } else {
                                        listOf(opt.label)
                                    }
                                },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                // 单选圆点 / 多选方框
                                Box(
                                    modifier = Modifier.size(16.dp)
                                        .border(1.5.dp, if (isSel) textCol else secondaryCol,
                                            if (current.multiSelect) RoundedCornerShape(3.dp) else CircleShape)
                                        .background(if (isSel) textCol else Color.Transparent,
                                            if (current.multiSelect) RoundedCornerShape(3.dp) else CircleShape),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(opt.label, color = textCol,
                                        fontSize = 14.sp, fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                        lineHeight = 19.sp)
                                    if (opt.description.isNotBlank()) {
                                        Text(opt.description, color = secondaryCol, fontSize = 12.sp, lineHeight = 17.sp)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }

                OutlinedTextField(
                    value = customInputs[current.id].orEmpty(),
                    onValueChange = { customInputs[current.id] = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            if (current.options.isEmpty()) "输入你的回答…" else "手动输入…",
                            color = secondaryCol,
                            fontSize = 14.sp,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))

                val canAdvance = curSel.isNotEmpty() || !customInputs[current.id].orEmpty().trim().isBlank()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NewCardPrimaryButton(
                        if (isLast) "提交" else "下一个",
                        primaryBg, primaryText, borderCol, Modifier.weight(1f),
                        enabled = canAdvance,
                    ) {
                        if (isLast) {
                            onSubmit(
                                com.dsh.remote.gateway.BotModeModelSync.buildQuestionAnswersPayload(
                                    items, selected, customInputs,
                                )
                            )
                            submitted = true
                        } else {
                            index += 1
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    NewCardTextButton(if (isLast) "取消" else "跳过", secondaryCol) {
                        if (isLast) {
                            cancelled = true
                        } else {
                            index += 1
                        }
                    }
                }
            }
        }
    }
}

/**
 * 回复里有没有图片引用标记（`![alt](…)` / `<img …>`）。
 *
 * 只做子串判断，不做正则：这个函数被每帧、每条助手回复调用，是「这一轮要不要挂引用图」的廉价筛。
 * 真正的提取在 [ReferencedImageMemo] 里按条目恒等做一次。
 */
internal fun looksLikeImageAnswer(text: String): Boolean =
    text.contains("![") || text.contains("<img", ignoreCase = true)

/**
 * 引用图缓存（配合「每轮产物区」）：同一 `ChatItem` 实例只跑一次三条正则。
 *
 * 之前是每帧把**全部历史**助手回复重扫一遍求 `turnReferencedImages`（流式时 20fps 触发），
 * 长会话里就是稳定的掉帧来源。现在：
 * - 助手文本按 `item === cached` 恒等判断，流式时只有正在写的那一条会重新提取；
 * - 交付物（present / producedPaths）那部分按对象恒等单独缓存；
 * - 只算「当前可见到、需要挂产物区的那些轮次」，历史轮次完全不碰。
 */
internal class ReferencedImageMemo(private val sessionId: String = "") {
    private val byItem = LinkedHashMap<String, Pair<ChatTranscript.ChatItem, List<TurnImageRef>>>()
    private var deliverablesKey: Any? = null
    private var summaryKey: Any? = null
    private var deliverablesRefs: List<TurnImageRef> = emptyList()

    /** 缓存键带会话前缀：同一份 memo 实例即使跨会话复用（或 items key 撞名）也不会串会话。 */
    private fun cacheKeyOf(item: ChatTranscript.ChatItem): String =
        if (sessionId.isBlank()) item.key else "$sessionId|${item.key}"

    fun refsForTurn(
        items: List<ChatTranscript.ChatItem>,
        turn: Int,
        deliverables: DshDeliverables.TurnDeliverables?,
        changesSummary: DshDeliverables.ChangesSummary?,
    ): List<TurnImageRef> {
        if (deliverables !== deliverablesKey || changesSummary !== summaryKey) {
            deliverablesKey = deliverables
            summaryKey = changesSummary
            deliverablesRefs = extractTurnReferencedImages(
                assistantItems = emptyList(),
                deliverables = deliverables,
                changesSummary = changesSummary,
            )
        }
        // 顺序：先回复正文里点到的图（用户读到的是这些），再本轮交付/产出里的图。
        var merged: ArrayList<TurnImageRef>? = null
        for (item in items) {
            if (item.turn != turn || item.kind != ChatTranscript.Kind.Assistant) continue
            val cacheKey = cacheKeyOf(item)
            val cached = byItem[cacheKey]
            val refs = if (cached != null && cached.first === item) {
                cached.second
            } else {
                extractTurnReferencedImages(listOf(item)).also { byItem[cacheKey] = item to it }
            }
            if (refs.isEmpty()) continue
            val target = merged ?: ArrayList<TurnImageRef>().also { merged = it }
            target.addAll(refs)
        }
        if (deliverablesRefs.isNotEmpty()) {
            val target = merged ?: ArrayList<TurnImageRef>().also { merged = it }
            target.addAll(deliverablesRefs)
        }
        val out = merged ?: return emptyList()
        return if (out.size <= 1) out else out.distinctBy { it.source }
    }

    /**
     * 尾部缩略条要展示的图：排除已经在回复正文里内联成缩略图的独立图片行，
     * 避免同一张图在正文与尾部出现两次；交付物/改动文件/路径引用等仍留在尾部。
     */
    fun tailRefsForTurn(
        items: List<ChatTranscript.ChatItem>,
        turn: Int,
        deliverables: DshDeliverables.TurnDeliverables?,
        changesSummary: DshDeliverables.ChangesSummary?,
    ): List<TurnImageRef> {
        val all = refsForTurn(items, turn, deliverables, changesSummary)
        if (all.isEmpty()) return all
        val inlineKeys = HashSet<String>()
        for (item in items) {
            if (item.turn != turn || item.kind != ChatTranscript.Kind.Assistant) continue
            if (item.text.isBlank()) continue
            com.dsh.remote.ui.md.MdBlocks.standaloneImageLines(item.text).forEach { (_, src) ->
                inlineKeys += dedupKeyForImage(src)
            }
        }
        if (inlineKeys.isEmpty()) return all
        return all.filterNot { dedupKeyForImage(it.source) in inlineKeys }
    }

    /** 换会话 / 关闭会话时把引用放掉，别让旧会话的字符串一直挂在缓存里。 */
    fun clear() {
        byItem.clear()
        deliverablesRefs = emptyList()
        deliverablesKey = null
        summaryKey = null
    }
}

/**
 * 本轮产物区：这一轮「最终回答」的交付卡 + 改动卡 + 引用图，直接贴在回答正文之下。
 *
 * 由 [AssistantRow][DshChatModel.FlowEntry.AssistantRow] 分支在本行内部渲染，不是列表尾部
 * 的独立条目 —— 谁的回复产出就贴在哪条回复下面，只属于当前会话、不跨轮次聚合。
 *
 * 渲染时调用方已把「回答 + 本区」包在同一个根 `Column` 里，因此这里再套一层 Column 也只是
 * 正常的自上而下顺序，不受倒置列表的条目内排布影响。
 */
@Composable
private fun SessionArtifactsTail(
    deliverables: DshDeliverables.TurnDeliverables?,
    changesSummary: DshDeliverables.ChangesSummary?,
    images: List<TurnImageRef>,
    light: Boolean,
    onOpenDiff: (seq: Int, fileIdx: Int, file: DshDeliverables.ChangedFile) -> Unit,
    onPreviewPresented: (DshDeliverables.PresentedFile) -> Unit,
    onDownloadPresented: (DshDeliverables.PresentedFile) -> Unit,
    downloadTasks: Map<String, com.dsh.remote.download.DownloadTaskState>,
    onOpenDownloaded: (String) -> Unit,
    loadReferencedImageBytes: suspend (String) -> Result<ByteArray>,
) {
    if (deliverables == null && images.isEmpty()) return
    Column(modifier = Modifier.fillMaxWidth()) {
        if (deliverables != null) {
            TurnDeliverablesTail(
                deliverables = deliverables,
                changesSummary = changesSummary,
                light = light,
                onOpenDiff = onOpenDiff,
                onPreviewPresented = onPreviewPresented,
                onDownloadPresented = onDownloadPresented,
                downloadTasks = downloadTasks,
                onOpenDownloaded = onOpenDownloaded,
            )
        }
        if (images.isNotEmpty()) {
            TurnStackedImageDeck(
                images = images,
                light = light,
                loadBytes = loadReferencedImageBytes,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * 从原始事件里按 turn 汇总 token 用量。
 *
 * `assistant/message` 事件的 `usage` 对象带 inputTokens / outputTokens / cacheReadTokens /
 * thinkingTokens，是 DSH 投影里唯一能拿到「逐轮」口径的数据；没有 usage 的旧网关事件返回空表，
 * token 按钮据此回退到会话累计并明确标注。纯函数，便于单测。
 */
internal fun computeTurnUsage(
    events: List<ChatTranscript.Event>,
): Map<Int, AssistantTurnUsage> {
    val out = LinkedHashMap<Int, AssistantTurnUsage>()
    for (e in events) {
        if (e.type != "assistant/message") continue
        val usage = (e.data["usage"] as? kotlinx.serialization.json.JsonObject)
            ?: ((e.data["message"] as? kotlinx.serialization.json.JsonObject)?.get("usage") as? kotlinx.serialization.json.JsonObject)
            ?: continue
        fun num(vararg keys: String): Long {
            for (k in keys) {
                val p = usage[k] as? kotlinx.serialization.json.JsonPrimitive ?: continue
                val parsed = p.content.toLongOrNull()
                if (parsed != null) return parsed
            }
            return 0L
        }
        val input = num("inputTokens", "input", "promptTokens")
        val output = num("outputTokens", "output", "completionTokens")
        val think = num("thinkTokens", "thinkingTokens", "reasoningTokens", "thinking")
        val cacheRead = num("cacheReadTokens", "cachedInputTokens", "cacheRead")
        val turn = (e.data["turn"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: continue
        if (input <= 0L && output <= 0L && think <= 0L && cacheRead <= 0L) continue
        val prev = out[turn] ?: AssistantTurnUsage()
        val total = input + output + think + cacheRead
        out[turn] = prev.copy(
            inputTokens = prev.inputTokens + input,
            outputTokens = prev.outputTokens + output,
            thinkTokens = prev.thinkTokens + think,
            cacheReadTokens = prev.cacheReadTokens + cacheRead,
            turnTokens = prev.turnTokens + total,
        )
    }
    return out
}
