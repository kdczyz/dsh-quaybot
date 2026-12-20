package com.dsh.remote.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.*
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.movableContentOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.chat.BgBlack
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.BotAvatarPrefs
import com.dsh.remote.ui.screens.chat.rememberBotAvatarSizeState
import com.dsh.remote.ui.screens.chat.effectiveAvatarPrefs
import com.dsh.remote.ui.screens.chat.chatContentTopPadding
import com.dsh.remote.ui.screens.chat.BotAvatarSignals
import com.dsh.remote.ui.screens.chat.BotSettingsScreen
import com.dsh.remote.ui.screens.chat.BotVirtualScreenSidebar
import com.dsh.remote.ui.screens.chat.deriveBotSidebarPalette
import com.dsh.remote.ui.screens.chat.ChatLoadingSkeleton
import com.dsh.remote.ui.screens.chat.ChatMode
import com.dsh.remote.ui.screens.chat.ChatReplicaActions
import com.dsh.remote.ui.screens.chat.ChatReplicaDataSource
import com.dsh.remote.ui.screens.chat.BotAvatarSizeState
import com.dsh.remote.ui.screens.chat.resolveComposerRunning
import com.dsh.remote.ui.screens.chat.ChatReplicaUiState
import com.dsh.remote.ui.screens.chat.ChipBg
import com.dsh.remote.ui.screens.chat.GatewayChatReplicaDataSource
import com.dsh.remote.ui.screens.chat.GatewayDisconnectedHero
import com.dsh.remote.ui.screens.chat.PerformanceUsageSummary
import com.dsh.remote.ui.screens.chat.ReplicaAccount
import com.dsh.remote.ui.screens.chat.ReplicaFolder
import com.dsh.remote.ui.screens.chat.ReplicaSession
import com.dsh.remote.ui.screens.chat.DshSettingsUiState
import com.dsh.remote.ui.screens.chat.RemoteMessageList
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.ModelSelectorSheet
import com.dsh.remote.ui.screens.chat.ReplicaRightSidebar
import com.dsh.remote.ui.screens.chat.SessionFeedbackDialog
import com.dsh.remote.ui.screens.chat.SettingsScreen
import com.dsh.remote.ui.screens.chat.sidebarOverlayContentTransform
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import com.dsh.remote.ui.screens.chat.TrajectoryModel
import com.dsh.remote.ui.screens.chat.computePerformanceUsage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ChatReplicaScreen 的宿主参数。用 movableContentOf 在「连接中」与「已连接」两个分支之间
 * 移动同一份界面组合，侧栏开合、设置子页、账号面板等本地页面状态才不会在加载完成时被重建回会话页。
 */
private class ChatReplicaHostParams(
    val state: ChatReplicaUiState,
    val actions: ChatReplicaActions,
    val dataSource: ChatReplicaDataSource,
    val sizeState: BotAvatarSizeState,
    val leftSidebarSettingsContent: (@Composable (onClose: () -> Unit) -> Unit),
    val rightSidebarContent: (@Composable () -> Unit)?,
    val rightSidebarBackdropTop: Color?,
    val rightSidebarBackdropBottom: Color?,
    val messageContent: @Composable (LazyListState, Dp) -> Unit,
)

/** 内嵌设置页的实时数据；内容 lambda 用稳定引用读取它，加载完成只刷新数据、不重建设置子页。 */
private data class SidebarSettingsHostParams(
    val dsh: DshSettingsUiState,
    val disconnectAfterClose: Boolean,
)

/**
 * 远程设备主界面：只保留 QuayRemote 账号下的 E2EE 持久连接。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun GatewayApp(vm: GatewayViewModel = viewModel()) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 顶部悬浮 Bot 形象档位（无/小/中/大）：全局共享，面板改档即时生效并持久化
    val botAvatarSizeState = rememberBotAvatarSizeState()
    // 远程连接仅保留 QuayRemote 账号持久连接；添加入口直接打开账号设备列表。
    var showQuayRemote by remember { mutableStateOf(false) }
    // GitHub 深链回调到达时自动弹出 QuayRemote 登录弹窗去消费票据
    LaunchedEffect(vm.pendingGithubTicket) {
        if (!vm.pendingGithubTicket.isNullOrBlank()) showQuayRemote = true
    }
    // 首次启动无任何主机条目时自动弹出账号登录，登录后直接连接账号下设备。
    LaunchedEffect(Unit) {
        if (vm.registry.entries.isEmpty()) showQuayRemote = true
    }
    // 账号会话失效自愈：续票失败时 ViewModel 发信号，自动弹出登录框让用户重登
    LaunchedEffect(Unit) {
        vm.reLoginPrompt.collect { msg ->
            showQuayRemote = true
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    // 设置页与账号面板的展开状态跨越「加载中 ↔ 已连接」两个界面分支共享：
    // 加载期间点开的页面在连接完成后必须原地保留。
    var showSettings by remember { mutableStateOf(false) }
    var accountPanelExpanded by remember { mutableStateOf(false) }
    // 左右侧栏是否展开也提升到宿主层：即使主界面在加载分支切换时被重新挂载，也保持用户刚打开的页面。
    var leftSidebarOpen by remember { mutableStateOf(false) }
    var rightSidebarOpen by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showPermissionPicker by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<GatewayEntry?>(null) }

    // 同一个 movableContent 实例在加载分支与已连接分支之间搬运主界面，保留 ChatReplicaScreen 内部状态。
    val chatReplicaHost = remember {
        movableContentOf<ChatReplicaHostParams> { p ->
            ChatReplicaScreen(
                state = p.state,
                actions = p.actions,
                dataSource = p.dataSource,
                sizeState = p.sizeState,
                leftSidebarSettingsContent = p.leftSidebarSettingsContent,
                rightSidebarContent = p.rightSidebarContent,
                rightSidebarBackdropTop = p.rightSidebarBackdropTop,
                rightSidebarBackdropBottom = p.rightSidebarBackdropBottom,
                onLeftSidebarVisibilityChanged = { leftSidebarOpen = it },
                onRightSidebarVisibilityChanged = { rightSidebarOpen = it },
                messageContent = p.messageContent,
            )
        }
    }
    val sidebarSettingsHost = remember { mutableStateOf<SidebarSettingsHostParams?>(null) }
    // 设置内容用稳定 lambda，只读取最新宿主数据；加载切到已连接时不会重置设置页当前子页。
    val sidebarSettingsContent: @Composable (onClose: () -> Unit) -> Unit = remember {
        { onClose ->
            val host = sidebarSettingsHost.value
            if (host != null) {
                EmbeddedSidebarSettings(
                    vm = vm,
                    dsh = host.dsh,
                    onClose = onClose,
                    onDisconnect = {
                        onClose()
                        if (host.disconnectAfterClose) vm.disconnectAndReturn()
                    },
                    onDiscoverModels = { ns, prov, url, api, key ->
                        vm.discoverProviderModels(ns, prov, url, api, key)
                    },
                )
            }
        }
    }

    var cameraOutputUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var botScreenUploadBotId by remember { mutableStateOf<String?>(null) }
    val pickBotScreenFileLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val bid = botScreenUploadBotId
        botScreenUploadBotId = null
        if (uri != null && !bid.isNullOrBlank()) {
            vm.uploadUriToBotScreen(bid, uri)
        }
    }
    var botArtifactUploadTarget by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val pickBotArtifactLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val target = botArtifactUploadTarget
        botArtifactUploadTarget = null
        if (uri != null && target != null && target.first.isNotBlank()) {
            vm.uploadUriAsBotArtifact(target.first, uri, target.second)
        }
    }
    val pickAlbumLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(5),
    ) { uris ->
        uris.forEach { vm.addImageFromUri(it) }
    }
    val pickFilesLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        uris.forEach { vm.addFileFromUri(it) }
    }
    val takeCameraPhotoLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture(),
    ) { ok ->
        val u = cameraOutputUri
        if (ok && u != null) vm.addImageFromUri(u)
    }
    val launchAlbum = {
        pickAlbumLauncher.launch(
            androidx.activity.result.PickVisualMediaRequest(
                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
            ),
        )
    }
    val launchFiles = { pickFilesLauncher.launch(arrayOf("*/*")) }
    val launchCamera = {
        val u = vm.createCameraOutputUri()
        cameraOutputUri = u
        takeCameraPhotoLauncher.launch(u)
    }

    // 远程设备只允许修改显示名；连接地址与认证由 QuayRemote 账号设备决定。
    editingEntry?.let { e ->
        EditRemoteAccountDialog(vm, e) { editingEntry = null }
        return
    }

    if (showQuayRemote) {
        QuayRemoteLoginDialog(
            baseUrl = vm.getQuayBaseUrl(),
            vm = vm,
            onSessionChanged = { vm.refreshQuayAccountSession() },
            onDismiss = {
                showQuayRemote = false
                vm.refreshQuayAccountSession()
            },
            onSelectDevice = { host, ticket ->
                showQuayRemote = false
                val deviceUrl = com.dsh.remote.quayremote.QuayRemoteModels.buildDeviceUrl(
                    vm.getQuayBaseUrl(), host,
                )
                // 账号票据免密连接：直接建条目并用票据完成 E2EE 绑定，无需设备连接密码。
                vm.addGatewayWithAccountTicket(
                    name = host.displayName.ifBlank { host.hostId },
                    url = deviceUrl,
                    ticket = ticket,
                    accountHostId = host.hostId,
                )
                android.widget.Toast.makeText(
                    context,
                    "正在免密连接：${host.displayName}",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
    if (showFeedbackDialog) {
        SessionFeedbackDialog(
            onSubmit = { cat, note ->
                vm.submitSessionFeedback(cat, note)
                showFeedbackDialog = false
            },
            onDismiss = { showFeedbackDialog = false },
        )
    }
    if (vm.appUpdateState.showPromptDialog && vm.appUpdateState.latestRelease != null) {
        AppUpdateDialog(
            state = vm.appUpdateState,
            onDownloadOrInstall = { vm.downloadAndInstallAppUpdate() },
            onCancelDownload = { vm.cancelAppUpdateDownload() },
            onOpenGitHub = { vm.openAppUpdateReleasePage() },
            onIgnoreVersion = { vm.ignoreLatestAppUpdate() },
            onDismiss = { vm.dismissAppUpdateDialog() },
        )
    }

    val toastContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(vm.actionMessage) {
        vm.actionMessage?.let { msg ->
            android.widget.Toast.makeText(toastContext, msg, android.widget.Toast.LENGTH_SHORT).show()
            vm.clearActionMessage()
        }
    }

    val currentLive = vm.activeLive
    if (currentLive != null) {
        val live = currentLive
        val scope = rememberCoroutineScope()
        // 官方交互卡片（提问 / 计划审查 / 审批 / 行动卡）：比一对接 DSH 的 session/projections
        val cards by live.cardsFlow.collectAsState()
        val todos by live.todosFlow.collectAsState()
        val runningCommands by live.runningCommandsFlow.collectAsState()
        val queuedItems by live.queueFlow.collectAsState()
        val approvals by live.approvalsFlow.collectAsState()
        val running by live.runningFlow.collectAsState()
        val permission by live.permissionFlow.collectAsState()
        val permissionCatalog by live.permissionCatalogFlow.collectAsState()
        val slashCommands by live.commandsFlow.collectAsState()
        val slashSkills by live.skillsFlow.collectAsState()
        val liveCatalog by live.modelCatalog.collectAsState()
        val vmCatalog by vm.modelCatalog.collectAsState()
        val modelCatalog = liveCatalog ?: vmCatalog
        val liveModel by live.currentModel.collectAsState()
        val vmModel by vm.currentModel.collectAsState()
        val currentModel = liveModel ?: vmModel
        val liveDefaultModel by live.defaultModel.collectAsState()
        val vmDefaultModel by vm.defaultModel.collectAsState()
        val defaultModel = liveDefaultModel ?: vmDefaultModel
        val workspaceState by live.workspaceState.collectAsState()
        val liveStatus by live.status.collectAsState()
        val sessionId by live.sessionIdFlow.collectAsState()
        // 草稿状态的身份只跟 live 绑定，绝不能再把 sessionId 当 remember 的 key：
        // 下面的 actions 是 remember(live, vm) 造成的「长命闭包」，它按值捕获了 input 的
        // MutableState 引用；一旦切会话时把 sessionId 也当 key，remember 会换成一个新的
        // MutableState，而旧闭包仍写旧 state、输入框却读新 state —— 表现就是「文字输不进去 /
        // 每敲一个字符就被清空」。草稿的会话隔离改由下面的 LaunchedEffect 在切会话时清空完成。
        var input by remember(live) { mutableStateOf("") }
        // 切会话 / 切模式 / 切 BOT / 切群聊（或重连换了 live）时清空草稿与待发送附件：
        // 它们是会话级的临时暂存，绝不能把上一个会话没发出去的文字/照片带到新会话，更不能误发。
        LaunchedEffect(live, sessionId, vm.selectedMode, vm.activeBotId, vm.activeRoomId) {
            input = ""
            // 加载期已点发送的附件要留给待发队列，不能在这里被新会话的清理逻辑先删掉。
            if (!vm.hasQueuedComposerInput()) vm.clearPendingAttachments()
        }
        // 指令因缺参数失败时，VM 回填 `/名称 ` 到输入框（浮层点选 → 补参 → 回车即可发送）。
        // 按 live 重启：重连换新 LiveSession 后要重新捕获当前的 input state 引用。
        LaunchedEffect(live) {
            vm.composerDraft.collect { draft ->
                if (draft != null) {
                    input = draft
                    vm.clearComposerDraft()
                }
            }
        }
        val selectedMode = vm.selectedMode
        val botModeState = vm.botModeState
        val activeBot = vm.activeBot()
        val activeRoom = vm.activeRoom()
        // 「加载段」统一信号：切会话（含 BOT ↔ 标准切回来重开会话）+ 进 BOT 模式刚拉列表。
        // 这几段都铺扫光骨架，而不是摆着上一份内容或一句空文案。
        val transcriptLoading = vm.switchingSessionId != null ||
            (selectedMode == ChatMode.BOT && vm.botModeLoading && activeBot == null)
        var selectedAccount by remember(live) {
            mutableStateOf(
                vm.registry.entries.indexOfFirst { it.name == vm.activeEntryName }.coerceAtLeast(0)
            )
        }
        val liveSessions by live.sessionsFlow.collectAsState()
        var summaries by remember(live) { mutableStateOf(live.sessionsFlow.value) }
        var sessionsVersion by remember(live) { mutableStateOf(0) }
        // 「未分组」与「已归档」默认折叠，需用户手动点击文件夹头才展开；
        // 其余置顶/工作区文件夹默认展开。用户手动点击后 collapsedFolders 会相应增删，保持用户选择。
        var collapsedFolders by remember(live) {
            mutableStateOf(setOf("ungrouped", "archived"))
        }
        fun shouldUpdateSummaries(old: List<LiveSession.SessionSummary>, next: List<LiveSession.SessionSummary>): Boolean {
            if (old.size != next.size) return true
            for (i in old.indices) {
                val a = old[i]
                val b = next[i]
                if (a.sessionId != b.sessionId ||
                    a.title != b.title ||
                    a.cwd != b.cwd ||
                    a.turns != b.turns ||
                    a.blank != b.blank ||
                    a.running != b.running ||
                    a.statusKind != b.statusKind ||
                    a.waitingLabel != b.waitingLabel ||
                    a.endedAt != b.endedAt ||
                    a.agentPreset != b.agentPreset
                ) {
                    return true
                }
            }
            return false
        }
        LaunchedEffect(liveSessions) {
            if (liveSessions.isNotEmpty() && shouldUpdateSummaries(summaries, liveSessions)) {
                summaries = liveSessions
            }
        }
        LaunchedEffect(live, sessionsVersion) {
            if (sessionsVersion > 0 || live.sessionsFlow.value.isEmpty()) {
                val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { live.listSessions() }.getOrNull()
                }
                if (fetched != null && shouldUpdateSummaries(summaries, fetched)) {
                    summaries = fetched
                }
            }
        }
        // 选择页的加载时机：刚连上时目录还没同步完，第一次 listSessions 经常是空；
        // 跟选择页一样，订阅 catalogDirty，目录一变 600ms 后在 IO 线程静默重拉，仅在可见字段变化时更新 UI
        LaunchedEffect(live) {
            live.catalogDirty.collect {
                delay(600)
                val fetched = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { live.listSessions() }.getOrNull()
                }
                if (fetched != null && shouldUpdateSummaries(summaries, fetched)) {
                    summaries = fetched
                }
            }
        }
        // 文件夹：优先与 DSH 桌面客户端（workspace/follow + tree.ts）一比一对齐 ——
        // 📌 置顶 / 各工作区（public-bot、DS Bot、bot、dsh-bot、默认工作区） / 未分组 / 📦 已归档；
        // 未选中的空白占位会话（blank=true）自动隐藏，杜绝 (空会话) 污染列表。
        val activeAgentPreset by live.agentPresetFlow.collectAsState()
        val effectivePresetId = activeAgentPreset?.takeIf { it.isNotBlank() }
            ?: vm.uiPrefs.defaultPreset.takeIf { it.isNotBlank() }
            ?: vm.agentPresets.firstOrNull { it.isDefault }?.id
            ?: "standard"
        val folders = remember(summaries, workspaceState, collapsedFolders, sessionId) {
            val pinnedIds = workspaceState.pinnedIds
            val archivedIds = workspaceState.archivedIds
            val workspaces = workspaceState.workspaces
            fun toSession(s: LiveSession.SessionSummary, folderId: String) = ReplicaSession(
                id = s.sessionId,
                title = s.title,
                pinned = s.sessionId in pinnedIds,
                folder = folderId,
                archived = s.sessionId in archivedIds,
                turns = s.turns,
                cwd = s.cwd,
                agentPreset = s.agentPreset,
                statusKind = s.statusKind,
                waitingLabel = s.waitingLabel,
                endedAt = s.endedAt,
            )
            // 会话栏统一按「最新活动」排序：组内行按最近活动倒序，组与组之间按组内最新会话倒序。
            // 之前组内用 createdAt（本客户端里它等于 Host 的 updatedAt）排序、组间沿用 Host 的工作区
            // 创建顺序，导致「刚聊过的会话」被压在靠后的老工作区分组里，看不到最新会话。
            fun recencyOf(s: LiveSession.SessionSummary): Long = maxOf(s.endedAt, s.createdAt)
            fun List<LiveSession.SessionSummary>.newestFirst(): List<LiveSession.SessionSummary> =
                sortedWith(
                    compareByDescending<LiveSession.SessionSummary> { recencyOf(it) }
                        .thenByDescending { it.sessionId },
                )
            fun folderNewest(folder: ReplicaFolder): Long =
                folder.sessions.maxOfOrNull { it.endedAt } ?: Long.MIN_VALUE
            val out = mutableListOf<ReplicaFolder>()
            val visibleSummaries = summaries.filter { !it.blank || it.sessionId == sessionId }
            val active = visibleSummaries.filter { it.sessionId !in archivedIds }
            val pinned = active.filter { it.sessionId in pinnedIds }
                .sortedBy { pinnedIds.indexOf(it.sessionId) }
            if (pinned.isNotEmpty()) out += ReplicaFolder(
                id = "pinned", name = "置顶",
                sessions = pinned.map { toSession(it, "pinned") },
                expanded = "pinned" !in collapsedFolders,
                isSpecialGroup = true,
            )
            val unpinned = active.filter { it.sessionId !in pinnedIds }
            // 工作区分组先收集到独立的列表，最后统一按「组内最新会话」倒序并入 out。
            val workingFolders = mutableListOf<ReplicaFolder>()
            var ungroupedFolder: ReplicaFolder? = null
            if (workspaces.isNotEmpty()) {
                val allExplicitWsSessionIds = workspaces.flatMapTo(HashSet()) { it.sessionIds }
                val accounted = HashSet<String>()
                for (ws in workspaces) {
                    val wsIdSet = ws.sessionIds.toHashSet()
                    val normWsPath = ws.path.trimEnd('/')
                    val members = unpinned.filter { s ->
                        s.sessionId !in accounted && (
                            s.sessionId in wsIdSet ||
                                (s.sessionId !in allExplicitWsSessionIds && normWsPath.isNotEmpty() && s.cwd.trimEnd('/') == normWsPath)
                            )
                    }.newestFirst()
                    members.forEach { accounted.add(it.sessionId) }
                    val displayName = when {
                        ws.title == "default-workspace" -> "默认工作区"
                        ws.title.isNotBlank() -> ws.title
                        else -> ws.path.substringAfterLast('/').ifBlank { ws.path }
                    }
                    workingFolders += ReplicaFolder(
                        id = ws.workspaceId,
                        name = displayName,
                        sessions = members.map { toSession(it, ws.workspaceId) },
                        expanded = ws.workspaceId !in collapsedFolders,
                        cwd = ws.path,
                        isSpecialGroup = false,
                    )
                }
                val stray = unpinned.filter { it.sessionId !in accounted }.newestFirst()
                if (stray.isNotEmpty()) {
                    ungroupedFolder = ReplicaFolder(
                        id = "ungrouped",
                        name = "未分组",
                        sessions = stray.map { toSession(it, "ungrouped") },
                        expanded = "ungrouped" !in collapsedFolders,
                        isSpecialGroup = true,
                    )
                }
            } else {
                // Host 工作区列表为空（尚未注册任何工作区）：
                // 统一按「未分组」展示，不再把裸路径伪装成工作区 id（否则点 + 会把路径当 workspaceId 发给服务端报错）。
                if (unpinned.isNotEmpty()) {
                    ungroupedFolder = ReplicaFolder(
                        id = "ungrouped",
                        name = "未分组",
                        sessions = unpinned.newestFirst().map { toSession(it, "ungrouped") },
                        expanded = "ungrouped" !in collapsedFolders,
                        isSpecialGroup = true,
                    )
                }
            }
            // 组间顺序：置顶 → 最近有活动的组（倒序）→ 未分组 / 其它特殊组 → 已归档
            out += workingFolders
                .filter { !it.isSpecialGroup }
                .sortedWith(
                    compareByDescending<ReplicaFolder> { folderNewest(it) }
                        .thenBy { it.id },
                )
            out += workingFolders.filter { it.isSpecialGroup }
            ungroupedFolder?.let { out += it }
            val archived = visibleSummaries.filter { it.sessionId in archivedIds }.newestFirst()
            if (archived.isNotEmpty()) out += ReplicaFolder(
                id = "archived", name = "已归档",
                sessions = archived.map { toSession(it, "archived") },
                expanded = "archived" !in collapsedFolders,
                isSpecialGroup = true,
            )
            out
        }
        // 设备状态只表示远端 DSH 网关服务是否在线，不表示本机当前是否连着它。
        val accounts = remember(vm.registry, liveStatus, vm.remoteGatewayOnline, vm.quayAccountSession) {
            vm.registry.entries.map { e ->
                val online = vm.isRemoteGatewayOnline(e)
                ReplicaAccount(
                    name = e.name,
                    subtitle = when (e.kind) {
                        ConnectionKind.GATEWAY -> e.url
                        else -> e.name
                    },
                    kind = e.kind,
                    status = if (online) "在线" else "不在线",
                    online = online,
                )
            }
        }
        val dataSource = remember(live) { GatewayChatReplicaDataSource(live, scope) }
        val latestSummaries by rememberUpdatedState(summaries)
        val latestWorkspaceState by rememberUpdatedState(workspaceState)
        // 稳定 actions 实例，避免流式输出或重绘导致 ChatReplicaScreen 无谓整屏重组
        val actions = remember(live, vm) {
            val reloadSessions: () -> Unit = { scope.launch { delay(1200); sessionsVersion++ } }
            object : ChatReplicaActions {
                override fun onMenuClick() {}
                override fun onInviteClick() {}
                override fun onAvatarClick() {}
                override fun onNameClick() {}
                override fun onInputChange(text: String) { input = text }
                override fun onSend(text: String) {
                    onSendWithMode(text, null)
                }
                override fun onSendWithMode(text: String, modeOverride: String?) {
                    val dispatched = if (vm.selectedMode == ChatMode.BOT) {
                        vm.sendBotMessage(
                            rawText = text,
                            onPickFile = launchFiles,
                            onOpenModel = {
                                if (vm.activeRoom() != null) {
                                    vm.showNotice("群聊内各 BOT 分别使用自己的模型，请切到对应 BOT 修改")
                                } else {
                                    vm.refreshBotModels(force = false)
                                    vm.loadModelCatalog()
                                    showModelPicker = true
                                }
                            },
                            onOpenPermission = {
                                if (vm.activeRoom() == null) {
                                    showPermissionPicker = true
                                }
                            },
                            onOpenFeedback = { showFeedbackDialog = true },
                            modeOverride = modeOverride,
                        )
                    } else {
                        vm.sendComposerInput(
                            rawText = text,
                            onPickFile = launchFiles,
                            onOpenModel = {
                                vm.loadModelCatalog()
                                showModelPicker = true
                            },
                            onOpenPermission = {
                                vm.loadModelCatalog()
                                showPermissionPicker = true
                            },
                            onOpenFeedback = { showFeedbackDialog = true },
                            modeOverride = modeOverride,
                        )
                    }
                    if (dispatched) input = ""
                }
                override fun onSendFork(text: String) {
                    // fork 是网关会话层操作，切到子会话后统一按普通消息发送（modeOverride=null）。
                    val dispatched = vm.sendForkAndSend(
                        rawText = text,
                        onPickFile = launchFiles,
                        onOpenModel = { vm.loadModelCatalog(); showModelPicker = true },
                        onOpenPermission = { vm.loadModelCatalog(); showPermissionPicker = true },
                        onOpenFeedback = { showFeedbackDialog = true },
                    )
                    if (dispatched) input = ""
                }
                override fun onPromptModeToggle() { vm.togglePromptMode() }
                override fun onSteerQueuedItem(itemId: String) { vm.steerQueuedMessage(itemId) }
                override fun onEditQueuedItem(itemId: String, text: String) { vm.editQueuedMessage(itemId, text) }
                override fun onRemoveQueuedItem(itemId: String) { vm.removeQueuedMessage(itemId) }
                override fun onSteerAllQueued() { vm.steerAllQueuedMessages() }
                override fun onPickAlbum() { launchAlbum() }
                override fun onTakePhoto() { launchCamera() }
                override fun onPickFile() { launchFiles() }
                override fun onRemoveAttachment(id: String) { vm.removePendingAttachment(id) }
                override fun onRetryAttachment(id: String) { vm.retryPendingAttachment(id) }
                override fun onOpenAttachmentExternal(id: String) { vm.openPendingAttachmentExternally(id) }
                override fun onSelectPermission(preset: String) {
                    if (vm.selectedMode == ChatMode.BOT) vm.setBotApprovalPolicy(preset)
                    else vm.setPermission(preset)
                }
                override fun onExecuteSlashCommand(line: String) { vm.executeSlashCommand(line) }
                override fun onSlashMenuOpen() { vm.refreshSlashCatalog() }
                override fun onOpenFeedback() { showFeedbackDialog = true }
                override fun onCancel() {
                    if (vm.selectedMode == ChatMode.BOT) vm.cancelBotRun() else vm.cancelRun()
                }
                override fun onModelClick() {
                    if (vm.selectedMode == ChatMode.BOT) {
                        if (vm.activeRoom() != null) {
                            vm.showNotice("群聊内各 BOT 分别使用自己的模型，请切到对应 BOT 修改")
                            return
                        }
                        vm.refreshBotModels(force = false)
                    }
                    vm.loadModelCatalog()
                    showModelPicker = true
                }
                override fun onPermissionClick() {
                    if (vm.selectedMode == ChatMode.BOT && vm.activeRoom() != null) {
                        vm.showNotice("群聊审批策略由各 BOT 单独控制")
                        return
                    }
                    vm.loadModelCatalog()
                    showPermissionPicker = true
                }
                override fun onLoadOlderHistory() {
                    scope.launch { runCatching { live.loadMoreHistory() } }
                }
                override fun onModeToggle() { vm.toggleChatMode() }
                override fun onSelectMode(mode: ChatMode) {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.setChatMode(mode)
                }
                override fun onSelectBot(botId: String) {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.selectBot(botId)
                }
                override fun onSaveBot(botId: String?, draft: BotModeModels.BotDraft) {
                    vm.saveBot(botId, draft)
                }
                override fun onSaveBotAvatar(botId: String, avatar: BotModeModels.BotAvatarConfig) {
                    vm.saveBotAvatar(botId, avatar)
                }
                override fun onRandomizeBotAvatar(botId: String) {
                    vm.randomizeBotAvatar(botId)
                }
                override fun onDeleteBot(botId: String) {
                    vm.deleteBot(botId)
                }
                override fun onStopBot(botId: String) {
                    vm.stopBot(botId)
                }
                override fun onArchiveBotChat(botId: String) {
                    vm.archiveBotChat(botId)
                }
                override fun onDeleteBotChat(botId: String) {
                    vm.deleteBotChat(botId)
                }
                override fun onRefreshBotMode() {
                    vm.refreshBotMode()
                    vm.refreshBotModels(force = true)
                    vm.refreshBotAvatarCatalog()
                }
                override fun onInstallBotPlugin() {
                    vm.installBotModePlugin()
                }
                override fun onUpdateBotPlugin() {
                    vm.updateUserPlugin(BotModeModels.PLUGIN_PACKAGE)
                }
                override fun onSelectRoom(roomId: String) {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.selectRoom(roomId)
                }
                override fun onSaveRoom(roomId: String?, draft: BotModeModels.BotRoomDraft) {
                    vm.saveRoom(roomId, draft)
                }
                override fun onDeleteRoom(roomId: String) {
                    vm.deleteRoom(roomId)
                }
                override fun onControlRoom(roomId: String, action: String) {
                    vm.controlRoom(roomId, action)
                }
                override fun onDecideBotApproval(approvalId: String, decision: String) {
                    vm.decideBotApproval(approvalId, decision)
                }
                override fun onDecideBotQuestion(questionId: String, answers: kotlinx.serialization.json.JsonObject) {
                    vm.decideBotQuestion(questionId, answers)
                }
                override fun onDecideBotScreenHelp(helpId: String, decision: String, note: String) {
                    vm.decideBotScreenHelp(helpId, decision, note)
                }
                override fun onTakeoverBotScreen(botId: String) {
                    vm.takeoverBotScreen(botId)
                }
                override fun onNewSession() {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.startNewSession()
                    reloadSessions()
                }
                override fun onCloseSidebar() { accountPanelExpanded = false }
                override fun onFolderToggle(folderId: String) {
                    collapsedFolders = if (folderId in collapsedFolders) collapsedFolders - folderId
                    else collapsedFolders + folderId
                }
                override fun onSessionClick(sessionId: String) {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.openHistorical(sessionId)
                }
                override fun onSessionPinToggle(sessionId: String) {
                    vm.setPinned(sessionId, sessionId !in latestWorkspaceState.pinnedIds)
                }
                override fun onSessionRename(sessionId: String, title: String) {
                    vm.renameSession(sessionId, title)
                    reloadSessions()
                }
                override fun onSessionFork(sessionId: String) {
                    vm.forkSession(sessionId)
                    reloadSessions()
                }
                override fun onSessionArchive(sessionId: String) {
                    if (sessionId in latestWorkspaceState.archivedIds) {
                        vm.undoArchive(sessionId)
                    } else {
                        val title = latestSummaries.firstOrNull { it.sessionId == sessionId }?.title ?: ""
                        vm.archiveSession(sessionId, title)
                    }
                }
                override fun onAccountToggle() {
                    accountPanelExpanded = !accountPanelExpanded
                    if (accountPanelExpanded) vm.refreshRemoteGatewayStatus()
                }
                override fun onAccountCollapse() { accountPanelExpanded = false }
                override fun onAccountSelect(index: Int) {
                    selectedAccount = index
                    accountPanelExpanded = false
                    val entry = vm.registry.entries.getOrNull(index) ?: return
                    if (entry.name == vm.activeEntryName && vm.activeLive != null) return
                    vm.switchHost(entry)
                }
                override fun onAccountEdit(index: Int) {
                    accountPanelExpanded = false
                    editingEntry = vm.registry.entries.getOrNull(index)
                }
                override fun onAccountShowQr(index: Int) {
                    accountPanelExpanded = false
                }
                override fun onAccountLogin() {
                    accountPanelExpanded = false
                    showQuayRemote = true
                }
                override fun onAccountSignOut() { vm.signOutQuayAccount() }
                override fun onAddConnection() {
                    accountPanelExpanded = false
                    showQuayRemote = true
                }
                override fun onSettingsClick() {
                    accountPanelExpanded = false
                    showSettings = !showSettings
                }
                override fun onCloseSettings() {
                    showSettings = false
                }
                override fun onBannerClick() {
                    if (vm.connectionBannerError || (vm.connectionBannerBusy && vm.activeLive != null)) {
                        vm.forceReconnectActive()
                    } else if (vm.registry.entries.isEmpty()) {
                        showQuayRemote = true
                    }
                }
                override fun onRightSidebarTabSelect(tab: String) { vm.updateRightSidebarTab(tab) }
                override fun onSelectAgentPreset(presetId: String) {
                    vm.selectNewSessionPreset(presetId)
                }
                override fun onRefreshAgentPresets() {
                    vm.refreshAgentPresets(announce = true)
                }
                override fun onNewSessionInWorkspace(cwd: String, workspaceId: String) {
                    accountPanelExpanded = false
                    showSettings = false
                    vm.startNewSessionWithOptions(cwd = cwd, workspaceId = workspaceId, agentPreset = effectivePresetId)
                    reloadSessions()
                }
                override fun onBrowseHostDirectory(path: String?) {
                    vm.loadHostDirectories(path)
                }
                override fun onCreateHostDirectory(parentPath: String, name: String) {
                    vm.createHostDirectoryAndEnter(parentPath, name)
                }
                override fun onCreateWorkspace(path: String) {
                    vm.createWorkspace(path) { reloadSessions() }
                }
                override fun onRenameWorkspace(workspaceId: String, title: String) {
                    vm.renameWorkspace(workspaceId, title)
                    reloadSessions()
                }
                override fun onDeleteWorkspace(workspaceId: String) {
                    vm.deleteWorkspace(workspaceId)
                    reloadSessions()
                }
                override fun onArchiveWorkspace(workspaceId: String, workspaceTitle: String, sessionIds: List<String>) {
                    vm.archiveWorkspaceSessions(sessionIds, workspaceTitle)
                    reloadSessions()
                }
                override fun onInterruptCommand(command: LiveSession.RunningCommandItem) {
                    vm.interruptRunningCommand(command)
                }
            }
        }
        val chatScrollAnchor = remember(live, sessionId) { ChatScrollAnchorHolder() }
        // Bot 形象动作信号：完全由 agent 回复轨迹的实时投影推导（不编造）
        val botAvatarSignals = BotAvatarSignals(
            running = running,
            working = runningCommands.isNotEmpty() || todos.any { it.inProgress },
            blocked = approvals.isNotEmpty() || cards.any {
                !it.settled && (
                    it.kind == com.dsh.remote.gateway.DshCards.Kind.QUESTION ||
                        it.kind == com.dsh.remote.gateway.DshCards.Kind.PLAN_REVIEW ||
                        it.kind == com.dsh.remote.gateway.DshCards.Kind.APPROVAL ||
                        it.kind == com.dsh.remote.gateway.DshCards.Kind.ACTION_CARD
                    )
            },
            waiting = !running && (queuedItems.isNotEmpty() || vm.connectionBannerBusy),
            error = vm.connectionBannerError,
            detail = runningCommands.firstOrNull()?.label
                ?: todos.firstOrNull { it.inProgress }?.content
                ?: "",
            toolActive = runningCommands.isNotEmpty(),
        )
        val botModelOptions = remember(vm.botModelCatalog, modelCatalog) {
            com.dsh.remote.gateway.BotModeModelSync.toModelOptions(vm.botModelCatalog, modelCatalog)
        }
        val botDefaultModel = remember(vm.botModelCatalog, modelCatalog, defaultModel) {
            com.dsh.remote.gateway.BotModeModelSync.resolveDefaultModel(vm.botModelCatalog, modelCatalog, defaultModel)
        }
        val effectiveBotModel = remember(activeBot, vm.botModelCatalog, modelCatalog, defaultModel) {
            com.dsh.remote.gateway.BotModeModelSync.resolveEffectiveModel(
                bot = activeBot,
                botCatalog = vm.botModelCatalog,
                liveCatalog = modelCatalog,
                liveDefault = defaultModel,
            )
        }
        val displayedModelSelection = if (selectedMode == ChatMode.BOT && activeRoom == null) {
            effectiveBotModel.selection
        } else {
            currentModel
        }
        val displayedModelName = when {
            selectedMode == ChatMode.BOT && activeRoom != null -> "按成员模型"
            selectedMode == ChatMode.BOT -> effectiveBotModel.displayLabel
            else -> currentModel?.modelName ?: "选择模型"
        }
        val displayedPermissionLabel = when {
            selectedMode == ChatMode.BOT && activeBot != null ->
                com.dsh.remote.gateway.BotModeModelSync.approvalPolicyLabel(activeBot.approvalPolicy)
            selectedMode == ChatMode.BOT -> "群聊规则"
            else -> permissionLabelFor(permission)
        }
        val activeContextWindow = remember(displayedModelSelection, modelCatalog) {
            displayedModelSelection?.let { cm ->
                modelCatalog?.firstOrNull { it.provider == cm.provider && it.modelId == cm.model }?.contextWindow
            }
        }
        // 侧栏主机胶囊左侧头像 = 该机默认 BOT 形象。
        // botModeState 随所连主机实时同步，activeBot() 即当前机的默认 BOT；
        // 无 BOT 时用黑色 neko 白眼兜底（见 blackNekoAvatarPrefs）。
        val hostBotAvatarPrefs = remember(botModeState, vm.activeBotId, vm.activeEntryName) {
            val defaultBot = botModeState?.bots?.firstOrNull { it.id == vm.activeBotId }
                ?: botModeState?.visibleBots?.firstOrNull()
            defaultBot?.effectiveAvatarPrefs() ?: blackNekoAvatarPrefs()
        }
        // 群聊 @提及抽屉候选：当前房间成员 BOT；无房间时取该机可见 BOT 列表。
        // 仅用于输入 "@" 时向上弹出选择面板，点选后把 @名字 填进输入框。
        val mentionCandidates = remember(botModeState, activeRoom, selectedMode, vm.activeBotId) {
            if (selectedMode != ChatMode.BOT) emptyList()
            else {
                val bots = botModeState?.bots.orEmpty()
                val memberIds = activeRoom?.memberIds.orEmpty().ifEmpty { activeRoom?.members?.map { it.id }.orEmpty() }
                val source = if (activeRoom != null && memberIds.isNotEmpty()) {
                    memberIds.mapNotNull { id -> bots.firstOrNull { it.id == id } }
                } else {
                    botModeState?.visibleBots.orEmpty()
                }
                source.map { bot ->
                    com.dsh.remote.ui.screens.chat.MentionCandidate(
                        id = bot.id,
                        name = bot.name.ifBlank { bot.id },
                        avatarPrefs = bot.effectiveAvatarPrefs(),
                        role = bot.role,
                    )
                }.distinctBy { it.name }
            }
        }
        // 侧栏会话列表还在路上：刚连上主机（banner busy）或切换会话正在拉列表。
        // 只在列表真的空着时才铺骨架，已有列表绝不因一次切换被抹成灰块。
        val sessionListLoading = summaries.isEmpty() && (vm.connectionBannerBusy || vm.switchingSessionId != null)
        val state = ChatReplicaUiState(
            input = input,
            showLeftSidebar = leftSidebarOpen,
            showRightSidebar = rightSidebarOpen,
            selectedMode = selectedMode,
            accounts = accounts,
            selectedAccount = selectedAccount,
            accountPanelExpanded = accountPanelExpanded,
            folders = folders,
            traceTurns = summaries.firstOrNull { it.sessionId == sessionId }?.turns ?: 0,
            traceSteps = 0,
            sessionLoadingText = null,
            statSpeed = null,
            statCacheHit = null,
            statTotal = null,
            usageStats = null,
            activeContextWindow = activeContextWindow,
            rightSidebarTab = vm.rightSidebarTab,
            currentModelName = displayedModelName,
            mentionCandidates = mentionCandidates,
            permissionLabel = displayedPermissionLabel,
            currentSessionId = sessionId,
            switchingSessionId = vm.switchingSessionId,
            sessionListLoading = sessionListLoading,
            isRunning = resolveComposerRunning(
                mode = selectedMode,
                liveRunning = running,
                activeBotRunning = activeBot?.running == true,
                inRoom = activeRoom != null,
                roomRunning = activeRoom?.running == true,
            ),
            connectionBannerText = vm.connectionBannerText,
            connectionBannerBusy = vm.connectionBannerBusy,
            connectionBannerSuccess = vm.connectionBannerSuccess,
            connectionBannerError = vm.connectionBannerError,
            leftSidebarSettingsOpen = showSettings,
            pendingAttachments = vm.pendingAttachments,
            slashCommands = slashCommands,
            slashSkills = slashSkills,
            permissionOptions = permissionCatalog,
            permissionValue = permission.orEmpty(),
            promptMode = vm.promptMode,
            queuedItems = if (selectedMode == ChatMode.BOT && activeRoom != null) emptyList() else queuedItems,
            agentPresets = vm.agentPresets,
            activePresetId = effectivePresetId,
            agentPresetsSyncing = vm.agentPresetsSyncing,
            agentPresetsSyncedAt = vm.agentPresetsSyncedAt,
            agentPresetsSyncError = vm.agentPresetsSyncError,
            presetSwitchingId = vm.presetSwitchingId,
            hostHome = live.hostHome,
            hostRemoteUrl = live.remoteBaseUrl ?: live.hostHeader,
            hostIsGatewayOnly = !live.hasSshHost,
            sessionCwd = live.sessionCwd,
            hostDirectoryListing = vm.hostDirectoryListing,
            hostDirectoryLoading = vm.hostDirectoryLoading,
            hostDirectoryError = vm.hostDirectoryError,
            todos = todos,
            runningCommands = runningCommands,
            botAvatarSignals = botAvatarSignals,
            botModeState = botModeState,
            botModeLoading = vm.botModeLoading,
            botModeError = vm.botModeError,
            botPluginInstall = vm.botPluginInstall,
            activeBotId = vm.activeBotId,
            activeRoomId = vm.activeRoomId,
            openRightSidebarNonce = vm.openRightSidebarNonce,
            botModelCatalog = vm.botModelCatalog,
            botAvatarCatalog = vm.botAvatarCatalog,
            botAvatarSyncing = vm.botAvatarSyncing,
            hostBotAvatarPrefs = hostBotAvatarPrefs,
            accountAvatarUrl = null,
            accountDisplayName = vm.quayAccountSession.email,
            accountSignedIn = vm.quayAccountSession.isLoggedIn,
            pendingActionLabel = vm.pendingActionLabel,
        )
        var botTerminalOpen by remember { mutableStateOf(false) }
        var botHomeFilesOpen by remember { mutableStateOf(false) }
        var hostHomeFilesOpen by remember(live.entryId) { mutableStateOf(false) }
        // 标准模式远程文件同样挂在右侧侧栏内；侧栏收起 / 切到 BOT 模式 / 换主机时退出文件页。
        LaunchedEffect(selectedMode, rightSidebarOpen, live.entryId) {
            if (selectedMode != ChatMode.HARNESS || !rightSidebarOpen) {
                hostHomeFilesOpen = false
            }
        }
        // BOT 模式右侧边栏展开时，根背板同步使用当前 BOT 的专属配色（与侧边栏同一套色板）。
        // 终端页 / 远程文件页打开时根背板切到对应底色，避免主页面圆角/侧栏边缘漏出 BOT 背板色。
        val botSidebarBackdropPalette = remember(
            selectedMode,
            activeBot?.id,
            activeBot?.color,
            activeBot?.avatar,
            com.dsh.remote.ui.screens.chat.DshTheme.isLight,
            botTerminalOpen,
            botHomeFilesOpen,
        ) {
            if (selectedMode == ChatMode.BOT && botTerminalOpen) {
                val terminalBg = if (com.dsh.remote.ui.screens.chat.DshTheme.isLight) {
                    Color(0xFFFFFFFF)
                } else {
                    com.dsh.remote.ui.screens.chat.DshTheme.palette.bgBlack
                }
                deriveBotSidebarPalette("#000000", com.dsh.remote.ui.screens.chat.DshTheme.isLight).copy(
                    backgroundTop = terminalBg,
                    backgroundBottom = terminalBg,
                )
            } else if (selectedMode == ChatMode.BOT && botHomeFilesOpen) {
                val filesBg = com.dsh.remote.ui.screens.chat.gatewayHomeFilesBackgroundColor(
                    com.dsh.remote.ui.screens.chat.DshTheme.isLight,
                )
                deriveBotSidebarPalette("#000000", com.dsh.remote.ui.screens.chat.DshTheme.isLight).copy(
                    backgroundTop = filesBg,
                    backgroundBottom = filesBg,
                )
            } else if (selectedMode == ChatMode.BOT) {
                val avatarColor = activeBot?.effectiveAvatarPrefs()?.color ?: activeBot?.color ?: "#2563EB"
                deriveBotSidebarPalette(avatarColor, com.dsh.remote.ui.screens.chat.DshTheme.isLight)
            } else {
                null
            }
        }
        // 设置页数据随连接状态刷新，但内容组合位置保持不变，加载完成后不会把设置子页弹回首页。
        SideEffect {
            sidebarSettingsHost.value = SidebarSettingsHostParams(
                dsh = dshUi(
                    vm = vm,
                    modelCatalog = modelCatalog,
                    currentModel = currentModel,
                    defaultModel = defaultModel,
                    permission = permission,
                    permissionCatalog = permissionCatalog,
                    liveStatus = liveStatus,
                    sessionId = live.sessionId,
                    sessionCwd = live.sessionCwd,
                ),
                disconnectAfterClose = true,
            )
        }
        // 消息区与轨迹侧栏分别按需订阅 live.itemsFlow 与 live.usageFlow：流式吐字期间不再牵动顶栏/左栏/输入栏重组
        chatReplicaHost(
            ChatReplicaHostParams(
                state = state,
                actions = actions,
                dataSource = dataSource,
                sizeState = botAvatarSizeState,
                leftSidebarSettingsContent = sidebarSettingsContent,
                rightSidebarBackdropTop = botSidebarBackdropPalette?.backgroundTop,
                rightSidebarBackdropBottom = botSidebarBackdropPalette?.backgroundBottom,
                rightSidebarContent = {
                val usage by live.usageFlow.collectAsState()
                val traceRevision by live.transcript.durableVersion.collectAsState()
                val sidebarMotion = LocalSidebarMoving.current
                val sidebarPresence = LocalSidebarPresence.current
                var traceEvents by remember(live, sessionId) {
                    mutableStateOf<List<com.dsh.remote.gateway.ChatTranscript.Event>>(emptyList())
                }
                var traceItemsList by remember(live, sessionId) {
                    mutableStateOf<List<com.dsh.remote.gateway.ChatTranscript.ChatItem>>(emptyList())
                }
                // 纯 assistant-stream 文本 delta 不增加 durableVersion：右侧栏打开时也不复制全量原始日志。
                LaunchedEffect(traceRevision, sessionId, sidebarMotion, sidebarPresence) {
                    // 侧边栏收起（常驻挂载）时不做全量快照复制，等重新展开再继续
                    if (!sidebarPresence.rightVisible) {
                        androidx.compose.runtime.snapshotFlow { sidebarPresence.rightVisible }.first { it }
                    }
                    if (sidebarMotion.moving && traceEvents.isNotEmpty()) return@LaunchedEffect
                    val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        live.rawEventsSnapshot() to live.itemsFlow.value
                    }
                    traceEvents = snapshot.first
                    traceItemsList = snapshot.second
                }
                val fetchGatewayStats = remember(vm, live) {
                    suspend { vm.fetchGatewaySystemStats() }
                }
                val pingGateway = remember(vm) {
                    suspend { vm.pingGateway() }
                }
                LaunchedEffect(selectedMode == ChatMode.BOT) {
                    if (selectedMode == ChatMode.BOT) vm.refreshScreenQuality()
                }
                if (selectedMode == ChatMode.BOT) {
                    val screensMap = botModeState?.screens.orEmpty()
                    val activeScreen = activeBot?.let { screensMap[it.id] }
                    BotVirtualScreenSidebar(
                        bot = activeBot,
                        screen = activeScreen,
                        screenGateway = botModeState?.screenGateway ?: BotModeModels.BotScreenGatewayInfo(),
                        onFetchGatewaySystemStats = fetchGatewayStats,
                        onPingGateway = pingGateway,
                        routines = botModeState?.routines.orEmpty(),
                        screenFiles = vm.botScreenFiles,
                        screenHelps = botModeState?.screenHelps.orEmpty(),
                        approvals = botModeState?.approvals.orEmpty(),
                        actionBusy = vm.botScreenActionBusy,
                        errorMessage = vm.botScreenError,
                        fetchPreview = { botId, cached -> vm.fetchBotScreenPreview(botId, cached) },
                        openTileStream = { botId -> vm.openBotTileStream(botId) },
                        openScreenWs = { botId, onFrame, onState, onError -> vm.openBotScreenWs(botId, onFrame, onState, onError) },
                        onCloseScreenWs = { vm.closeBotScreenWs() },
                        terminalStart = { botId, cols, rows -> vm.startBotTerminal(botId, cols, rows) },
                        terminalStop = { botId, sessionId -> vm.stopBotTerminal(botId, sessionId) },
                        openTerminalWs = { botId, sessionId, cols, rows, callbacks ->
                            vm.openBotTerminalWs(botId, sessionId, cols, rows, callbacks)
                        },
                        closeTerminalWs = { vm.closeBotTerminalWs() },
                        sendTerminalInput = { data -> vm.sendBotTerminalInput(data) },
                        sendTerminalResize = { cols, rows -> vm.sendBotTerminalResize(cols, rows) },
                        onTerminalOpenChange = { botTerminalOpen = it },
                        onStartScreen = { vm.startBotScreen(it) },
                        onStopScreen = { vm.stopBotScreen(it) },
                        onFreezeScreen = { vm.freezeBotScreen(it) },
                        onThawScreen = { vm.thawBotScreen(it) },
                        onTakeoverScreen = { vm.takeoverBotScreen(it) },
                        onReleaseScreen = { vm.releaseBotScreen(it) },
                        onBrakeScreen = { vm.brakeBotScreen(it) },
                        onSendScreenInput = { botId, inp -> vm.sendBotScreenInput(botId, inp) },
                        onRefreshFiles = { vm.refreshBotScreenFiles(it) },
                        onPickUploadFile = { botId ->
                            botScreenUploadBotId = botId
                            pickBotScreenFileLauncher.launch(arrayOf("*/*"))
                        },
                        onDownloadFile = { botId, name -> vm.downloadAndShareBotScreenFile(botId, name) },
                        onDeleteFile = { botId, name -> vm.deleteBotScreenFile(botId, name) },
                        onSaveRoutine = { bid, n, c, p -> vm.saveBotRoutine(bid, n, c, p) },
                        onToggleRoutine = { rid, en -> vm.toggleBotRoutine(rid, en) },
                        onRunRoutine = { rid -> vm.runBotRoutine(rid) },
                        onDeleteRoutine = { rid -> vm.deleteBotRoutine(rid) },
                        onDecideScreenHelp = { hid, dec, note -> vm.decideBotScreenHelp(hid, dec, note) },
                        onDecideApproval = { aid, dec -> vm.decideBotApproval(aid, dec) },
                        onRefreshBotMode = { vm.refreshBotMode() },
                        autoOpenFullscreen = vm.pendingAutoFullscreenScreen,
                        onConsumedAutoFullscreen = { vm.consumeAutoFullscreenScreen() },
                        artifacts = vm.botArtifacts,
                        artifactsLoading = vm.botArtifactsLoading,
                        artifactsError = vm.botArtifactsError,
                        artifactBusyId = vm.botArtifactBusyId,
                        onRefreshArtifacts = { bid, rid -> vm.refreshBotArtifacts(bid, rid) },
                        onDownloadArtifact = { art -> vm.downloadBotArtifactToLocal(art) },
                        onLoadArtifactPreview = { aid, bid -> vm.downloadBotArtifactBytes(aid, bid, inline = true) },
                        onDownloadArtifactsBundle = { ids, bid, rid, fn ->
                            vm.downloadBotArtifactsBundleToLocal(ids, bid, rid, fn)
                        },
                        onPickUploadArtifact = { bid, rid ->
                            botArtifactUploadTarget = bid to rid
                            pickBotArtifactLauncher.launch(arrayOf("*/*"))
                        },
                        onDeleteArtifact = { aid, bid -> vm.deleteBotArtifact(aid, bid) },
                        downloadTasks = vm.downloadTasks,
                        onOpenDownloaded = { key -> vm.openDownloadedFile(key) },
                        onCancelDownload = { key -> vm.cancelDownloadTask(key) },
                        onListHomeFiles = { path -> vm.listGatewayHomeFiles(path) },
                        onFetchHomeFilesConfig = { vm.fetchGatewayHomeFilesConfig() },
                        onSaveHomeFilesConfig = { en, allowRoot, paths ->
                            vm.saveGatewayHomeFilesConfig(en, allowRoot, paths)
                        },
                        onPreviewHomeFile = { path -> vm.previewGatewayHomeFile(path) },
                        onDownloadHomeFile = { entry -> vm.downloadGatewayHomeFileToLocal(entry) },
                        onDownloadHomeFolderZip = { path, name -> vm.downloadGatewayHomeFolderZipToLocal(path, name) },
                        onOpenDownloadDirectory = { vm.openDownloadDirectory() },
                        onHomeFilesOpenChange = { botHomeFilesOpen = it },
                        screenQuality = vm.screenQuality,
                        onSetScreenQuality = { vm.applyScreenQuality(it) },
                        screenFrameRate = vm.screenFrameRate,
                        onSetScreenFrameRate = { vm.applyScreenFrameRate(it) },
                        mirrorProbing = vm.botScreenMirrorProbing,
                        vmSetupBusy = vm.botScreenVmSetupBusy,
                        onProbeMirrors = { vm.probeBotScreenMirrors() },
                        onSetupVm = { vm.setupBotScreenVm() },
                        isNativeAndroidBrowser = vm.isNativeAndroidBrowserAvailable(),
                        obtainNativeBrowser = { bid -> vm.obtainNativeBotBrowser(bid) },
                    )
                } else {
                    AnimatedContent(
                        targetState = hostHomeFilesOpen,
                        transitionSpec = { sidebarOverlayContentTransform(targetState) },
                        modifier = Modifier.fillMaxSize(),
                        label = "standardSidebarHomeFilesOverlay",
                    ) { filesVisible ->
                        if (filesVisible) {
                            com.dsh.remote.ui.screens.chat.GatewayHomeFilesPage(
                                onListHomeFiles = { path -> vm.listGatewayHomeFiles(path) },
                                onFetchHomeFilesConfig = { vm.fetchGatewayHomeFilesConfig() },
                                onSaveHomeFilesConfig = { en, allowRoot, paths ->
                                    vm.saveGatewayHomeFilesConfig(en, allowRoot, paths)
                                },
                                onPreviewHomeFile = { path -> vm.previewGatewayHomeFile(path) },
                                onDownloadHomeFile = { entry -> vm.downloadGatewayHomeFileToLocal(entry) },
                                onDownloadHomeFolderZip = { path, name ->
                                    vm.downloadGatewayHomeFolderZipToLocal(path, name)
                                },
                                downloadTasks = vm.downloadTasks,
                                onOpenDownloaded = { key -> vm.openDownloadedFile(key) },
                                onCancelDownload = { key -> vm.cancelDownloadTask(key) },
                                onOpenDownloadDirectory = { vm.openDownloadDirectory() },
                                onBack = { hostHomeFilesOpen = false },
                            )
                        } else {
                            ReplicaRightSidebar(
                                modifier = Modifier.fillMaxSize(),
                                events = traceEvents,
                                items = traceItemsList,
                                hasMoreHistory = live.transcript.hasMoreHistory,
                                onLoadOlderHistory = { actions.onLoadOlderHistory() },
                                turns = usage?.turns ?: (summaries.firstOrNull { it.sessionId == sessionId }?.turns ?: 0),
                                steps = usage?.steps ?: traceItemsList.size,
                                speedText = usage?.speedText,
                                cacheHitText = usage?.cacheHitText,
                                totalText = usage?.totalText,
                                usageStats = usage,
                                activeContextWindow = activeContextWindow,
                                selectedTab = vm.rightSidebarTab,
                                onSelectTab = { vm.updateRightSidebarTab(it) },
                                anchorTurn = chatScrollAnchor.turn,
                                anchorSeq = chatScrollAnchor.seq,
                                hostLabel = vm.activeEntryName,
                                hostHome = live.hostHome,
                                hostRemoteUrl = live.remoteBaseUrl ?: live.hostHeader,
                                sessionCwd = live.sessionCwd,
                                onFetchGatewaySystemStats = fetchGatewayStats,
                                hostScreenSection = {
                                    com.dsh.remote.ui.screens.chat.HostScreenSidebarCard(
                                        hostInfo = vm.hostScreenInfo ?: botModeState?.hostScreen,
                                        streamState = vm.hostScreenStreamState,
                                        hostKey = live.entryId,
                                        isUsageTabActive = vm.rightSidebarTab == "usage",
                                        toggleBusy = vm.hostScreenToggleBusy,
                                        actionError = vm.hostScreenActionError,
                                        onToggleEnabled = { en -> vm.setHostScreenEnabled(en) },
                                        onRefreshState = { vm.refreshHostScreenState() },
                                        onOpenStream = { vm.openHostScreenWs() },
                                        onCloseStream = { vm.closeHostScreenWs() },
                                        onSetStreamPaused = { paused -> vm.setHostScreenStreamPaused(paused) },
                                        onAttachSurface = { surface -> vm.attachHostScreenSurface(surface) },
                                        onDetachSurface = { surface -> vm.detachHostScreenSurface(surface) },
                                        onTakeover = { force -> vm.takeoverHostScreen(force) },
                                        onRelease = { vm.releaseHostScreen() },
                                        onDismissConflict = { vm.dismissHostScreenConflict() },
                                        onSendInput = { inp, overwriteMove -> vm.sendHostScreenInput(inp, overwriteMove) },
                                        onOpenHomeFiles = { hostHomeFilesOpen = true },
                                    )
                                },
                            )
                        }
                    }
                }
            },
                messageContent = { listState, bottomPadding ->
            val workspaceChoices = remember(workspaceState, summaries, live.sessionCwd) {
                val out = linkedMapOf<String, String>()
                for (ws in workspaceState.workspaces) {
                    val p = ws.path.trim()
                    if (p.isNotBlank()) {
                        val name = when {
                            ws.title == "default-workspace" -> "默认工作区"
                            ws.title.isNotBlank() -> ws.title
                            else -> p.substringAfterLast('/').ifBlank { p }
                        }
                        out[p.trimEnd('/')] = name
                    }
                }
                for (s in summaries) {
                    val p = s.cwd.trim()
                    if (p.isNotBlank() && p.trimEnd('/') !in out) {
                        out[p.trimEnd('/')] = p.substringAfterLast('/').ifBlank { p }
                    }
                }
                val cur = live.sessionCwd.trim()
                if (cur.isNotBlank() && cur.trimEnd('/') !in out) {
                    out[cur.trimEnd('/')] = cur.substringAfterLast('/').ifBlank { cur }
                }
                out.entries.map { (p, name) -> name to p }
            }
            val selectedPresetId = vm.agentPresets.firstOrNull { it.isDefault }?.id
                ?: vm.uiPrefs.defaultPreset.ifBlank { "standard" }
            RemoteMessageList(
                live = live,
                listState = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = chatContentTopPadding(selectedMode == ChatMode.BOT, botAvatarSizeState.level), bottom = bottomPadding),
                light = com.dsh.remote.ui.screens.chat.DshTheme.isLight,
                cards = cards,
                todos = todos,
                approvals = approvals,
                onCardAnswer = { callId, answers -> vm.answerCard(callId, answers) },
                onCardAct = { callId, verb -> vm.actOnCard(callId, verb) },
                onApprovalRespond = { eventId, allow -> vm.respondApproval(eventId, allow) },
                onVisibleAnchorChanged = { turn, seq ->
                    chatScrollAnchor.turn = turn
                    chatScrollAnchor.seq = seq
                },
                workspaces = workspaceChoices,
                agentPresets = vm.agentPresets,
                presetsSynced = vm.agentPresetsSyncedAt != null,
                selectedPresetId = effectivePresetId,
                onSelectWorkspace = { cwd -> vm.selectNewSessionWorkspace(cwd) },
                onSelectPreset = { pid -> vm.selectNewSessionPreset(pid) },
                onRefreshPresets = { vm.refreshAgentPresets() },
                hostDirectoryListing = vm.hostDirectoryListing,
                hostDirectoryLoading = vm.hostDirectoryLoading,
                hostDirectoryError = vm.hostDirectoryError,
                onBrowseHostDirectory = { vm.loadHostDirectories(it) },
                onCreateHostDirectory = { p, n -> vm.createHostDirectoryAndEnter(p, n) },
                isBotMode = selectedMode == ChatMode.BOT,
                transcriptLoading = transcriptLoading,
                activeBot = activeBot,
                activeRoom = activeRoom,
                roomBots = botModeState?.bots.orEmpty(),
                botScreenHelps = botModeState?.screenHelps.orEmpty(),
                botApprovals = botModeState?.approvals.orEmpty(),
                botQuestions = botModeState?.questions.orEmpty(),
                onDecideBotScreenHelp = { hid, dec, note -> vm.decideBotScreenHelp(hid, dec, note) },
                onDecideBotApproval = { aid, dec -> vm.decideBotApproval(aid, dec) },
                onDecideBotQuestion = { qid, ans -> vm.decideBotQuestion(qid, ans) },
                onOpenVirtualScreenTakeover = { botId ->
                    vm.takeoverBotScreen(botId)
                    vm.requestOpenRightSidebar(autoFullscreen = true)
                },
                onControlRoom = { rid, act -> vm.controlRoom(rid, act) },
                downloadDeliverableBytes = { path -> vm.downloadDeliverableViaGateway(path) },
                botArtifacts = vm.botArtifacts,
                botArtifactsLoading = vm.botArtifactsLoading,
                botArtifactsError = vm.botArtifactsError,
                botArtifactBusyId = vm.botArtifactBusyId,
                onRefreshBotArtifacts = { bid, rid -> vm.refreshBotArtifacts(bid, rid) },
                onDownloadBotArtifact = { art -> vm.downloadBotArtifactToLocal(art) },
                onLoadBotArtifactPreview = { aid, bid -> vm.downloadBotArtifactBytes(aid, bid, inline = true) },
                onDownloadBotArtifactsBundle = { ids, bid, rid, fn ->
                    vm.downloadBotArtifactsBundleToLocal(ids, bid, rid, fn)
                },
                onPickUploadBotArtifact = { bid, rid ->
                    botArtifactUploadTarget = bid to rid
                    pickBotArtifactLauncher.launch(arrayOf("*/*"))
                },
                onDeleteBotArtifact = { aid, bid -> vm.deleteBotArtifact(aid, bid) },
                downloadTasks = vm.downloadTasks,
                onOpenDownloaded = { key -> vm.openDownloadedFile(key) },
                onDownloadPresentedFile = { file -> vm.downloadPresentedDeliverable(file) },
                onDismissFailedNotice = { key -> vm.dismissFailedNotice(key) },
                onRetryFailedNotice = { key -> vm.retryFailedNotice(key) },
                isBotLastErrorDismissed = { bid, err -> vm.isBotLastErrorDismissed(bid, err) },
                onDismissBotLastError = { bid, err -> vm.dismissBotLastError(bid, err) },
                onForkSession = { vm.forkSession(live.sessionId) },
                onAssistantActionNotice = { msg -> vm.showToast(msg) },
            )
                },
            ),
        )
        // 权限选择器：BOT 模式走 BOT 审批策略，普通模式走服务端 permissionPresets/catalog
        if (showPermissionPicker) {
            if (selectedMode == ChatMode.BOT && activeBot != null) {
                val curPolicy = com.dsh.remote.gateway.BotModeModelSync.normalizeApprovalPolicy(activeBot.approvalPolicy)
                val botPolicies = listOf("ask", "always", "never")
                AlertDialog(
                    onDismissRequest = { showPermissionPicker = false },
                    containerColor = SurfaceWhite,
                    titleContentColor = TextWhite,
                    textContentColor = TextWhite,
                    title = { Text("BOT 审批策略 · ${activeBot.name}", color = TextWhite) },
                    text = {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(botPolicies.size) { idx ->
                                val policy = botPolicies[idx]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            vm.setBotApprovalPolicy(policy)
                                            showPermissionPicker = false
                                        }
                                        .padding(vertical = 10.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            com.dsh.remote.gateway.BotModeModelSync.approvalPolicyLabel(policy),
                                            color = TextWhite,
                                            fontSize = 16.sp,
                                        )
                                        Text(
                                            com.dsh.remote.gateway.BotModeModelSync.approvalPolicyDescription(policy),
                                            color = TextGray,
                                            fontSize = 13.sp,
                                        )
                                    }
                                    if (curPolicy == policy) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前", tint = LinkBlue)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showPermissionPicker = false }) {
                            Text("关闭", color = LinkBlue)
                        }
                    },
                )
            } else {
                val presets = LiveSession.localizePermissionOptions(permissionCatalog)
                AlertDialog(
                    onDismissRequest = { showPermissionPicker = false },
                    containerColor = SurfaceWhite,
                    titleContentColor = TextWhite,
                    textContentColor = TextWhite,
                    title = { Text("会话权限", color = TextWhite) },
                    text = {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(presets.size) { idx ->
                                val opt = presets[idx]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            vm.setPermission(opt.value)
                                            showPermissionPicker = false
                                        }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(opt.name.ifBlank { opt.value }, color = TextWhite, fontSize = 16.sp)
                                        if (opt.description.isNotBlank()) {
                                            Text(opt.description, color = TextGray, fontSize = 13.sp)
                                        }
                                    }
                                    if (permission == opt.value) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前", tint = LinkBlue)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showPermissionPicker = false }) {
                            Text("关闭", color = LinkBlue)
                        }
                    },
                )
            }
        }
        // 模型与推理配置弹窗：BOT 模式严格绑定 dsh-bot 的 bot.model / bot.approvalPolicy，普通模式走 DSH session RPC
        if (showModelPicker) {
            val botModePicker = selectedMode == ChatMode.BOT && activeRoom == null
            ModelSelectorSheet(
                modelCatalog = if (botModePicker) botModelOptions else modelCatalog,
                currentModel = if (botModePicker) effectiveBotModel.selection else currentModel,
                defaultModel = if (botModePicker) botDefaultModel else defaultModel,
                favouriteIds = vm.favouriteModelIds,
                promptMode = vm.promptMode,
                permission = permission,
                permissionCatalog = permissionCatalog,
                permissionLabel = displayedPermissionLabel,
                onSelectModel = { p, m, effort ->
                    if (botModePicker) vm.selectBotModel(p, m, effort, followDefault = false)
                    else vm.selectModel(p, m, effort)
                },
                onToggleFavourite = { p, m -> vm.toggleFavouriteModel(p, m) },
                onSetPromptMode = { mode -> vm.setPromptMode(mode) },
                onSetPermission = { preset -> vm.setPermission(preset) },
                onRefreshCatalog = {
                    if (botModePicker) vm.refreshBotModels(force = true)
                    vm.loadModelCatalog()
                },
                onDismiss = { showModelPicker = false },
                isBotMode = botModePicker,
                isFollowingDefault = if (botModePicker) effectiveBotModel.isFollowingDefault else false,
                onSelectFollowDefault = if (botModePicker) {
                    { vm.selectBotModel("", "", null, followDefault = true) }
                } else null,
                botApprovalPolicy = if (botModePicker) activeBot?.approvalPolicy else null,
                onSetBotApprovalPolicy = if (botModePicker) {
                    { policy -> vm.setBotApprovalPolicy(policy) }
                } else null,
            )
        }
        return
    }

    // 尚未完成建连（冷启动自动重连中 / 重试 / 无设备）：同样直接停留在主聊天界面，设置仍在左侧边栏内原位替换展开
    var offlineInput by remember { mutableStateOf("") }
    val selectedIdx = vm.registry.entries.indexOfFirst { it.name == vm.activeEntryName }.coerceAtLeast(0)
    val offlineAccounts = remember(vm.registry, vm.remoteGatewayOnline, vm.quayAccountSession) {
        vm.registry.entries.map { e ->
            val online = vm.isRemoteGatewayOnline(e)
            ReplicaAccount(
                name = e.name,
                subtitle = when (e.kind) {
                    ConnectionKind.GATEWAY -> e.url
                    else -> e.name
                },
                kind = e.kind,
                status = if (online) "在线" else "不在线",
                online = online,
            )
        }
    }
    val offlineDataSource = remember(vm) {
        object : com.dsh.remote.ui.screens.chat.ChatReplicaDataSource {
            private val emptyMsgs = kotlinx.coroutines.flow.MutableStateFlow<List<com.dsh.remote.ui.screens.chat.ReplicaMessage>>(emptyList())
            private val notStreaming = kotlinx.coroutines.flow.MutableStateFlow(false)
            override val messages = emptyMsgs
            override val streaming = notStreaming
            override suspend fun send(text: String) {}
            override fun cancel() {}
        }
    }
    val offlineActions = remember(vm) {
        object : ChatReplicaActions {
            override fun onMenuClick() {}
            override fun onInviteClick() {}
            override fun onAvatarClick() {}
            override fun onNameClick() {}
            override fun onInputChange(text: String) { offlineInput = text }
            override fun onSend(text: String) {
                // 加载期发送不重启连接、不吞消息：先记下输入，首个会话打开后由 ViewModel 派发。
                if (!vm.queueComposerInputForAfterLoad(text)) return
                offlineInput = ""
                if (vm.connectionBannerError || (!vm.connectionBannerBusy && vm.activeLive == null)) {
                    vm.retryConnection()
                }
            }
            override fun onModeToggle() { vm.toggleChatMode() }
            override fun onSelectMode(mode: ChatMode) { vm.setChatMode(mode) }
            override fun onRefreshBotMode() { vm.retryConnection() }
            override fun onInstallBotPlugin() { vm.retryConnection() }
            override fun onNewSession() {
                accountPanelExpanded = false
                // 加载中也能新建：ViewModel 记录这条意图，连上后优先于自动恢复旧会话执行。
                vm.startNewSession()
            }
            override fun onCloseSidebar() { accountPanelExpanded = false }
            override fun onFolderToggle(folderId: String) {}
            override fun onSessionClick(sessionId: String) { accountPanelExpanded = false }
            override fun onSessionPinToggle(sessionId: String) {}
            override fun onSessionRename(sessionId: String, title: String) {}
            override fun onSessionFork(sessionId: String) {}
            override fun onSessionArchive(sessionId: String) {}
            override fun onAccountToggle() { accountPanelExpanded = !accountPanelExpanded }
            override fun onAccountCollapse() { accountPanelExpanded = false }
            override fun onAccountSelect(index: Int) {
                accountPanelExpanded = false
                vm.registry.entries.getOrNull(index)?.let { vm.switchHost(it) }
            }
            override fun onAccountEdit(index: Int) {
                accountPanelExpanded = false
                editingEntry = vm.registry.entries.getOrNull(index)
            }
            override fun onAccountShowQr(index: Int) {
                accountPanelExpanded = false
            }
            override fun onAccountLogin() {
                accountPanelExpanded = false
                showQuayRemote = true
            }
            override fun onAccountSignOut() { vm.signOutQuayAccount() }
            override fun onAddConnection() {
                accountPanelExpanded = false
                showQuayRemote = true
            }
            override fun onSettingsClick() {
                accountPanelExpanded = false
                showSettings = !showSettings
            }
            override fun onCloseSettings() {
                showSettings = false
            }
            override fun onPickAlbum() { launchAlbum() }
            override fun onTakePhoto() { launchCamera() }
            override fun onPickFile() { launchFiles() }
            override fun onRemoveAttachment(id: String) { vm.removePendingAttachment(id) }
            override fun onRetryAttachment(id: String) { vm.retryPendingAttachment(id) }
            override fun onOpenAttachmentExternal(id: String) { vm.openPendingAttachmentExternally(id) }
            override fun onBannerClick() {
                if (vm.connectionBannerError) vm.retryConnection()
                else if (vm.registry.entries.isEmpty()) showQuayRemote = true
            }
            override fun onRightSidebarTabSelect(tab: String) { vm.updateRightSidebarTab(tab) }
        }
    }
    val offlineState = ChatReplicaUiState(
        input = offlineInput,
        showLeftSidebar = leftSidebarOpen,
        showRightSidebar = rightSidebarOpen,
        selectedMode = vm.selectedMode,
        accounts = offlineAccounts,
        selectedAccount = selectedIdx,
        accountPanelExpanded = accountPanelExpanded,
        folders = emptyList(),
        rightSidebarTab = vm.rightSidebarTab,
        currentModelName = "选择模型",
        permissionLabel = "权限",
        connectionBannerText = vm.connectionBannerText ?: if (vm.registry.entries.isEmpty()) "请先添加主机" else null,
        connectionBannerBusy = vm.connectionBannerBusy,
        connectionBannerSuccess = vm.connectionBannerSuccess,
        connectionBannerError = vm.connectionBannerError,
        sessionListLoading = vm.connectionBannerBusy,
        leftSidebarSettingsOpen = showSettings,
        pendingAttachments = vm.pendingAttachments,
        botAvatarSignals = BotAvatarSignals(
            waiting = vm.connectionBannerBusy,
            error = vm.connectionBannerError,
        ),
        hostBotAvatarPrefs = blackNekoAvatarPrefs(),
        accountAvatarUrl = null,
        accountDisplayName = vm.quayAccountSession.email,
        accountSignedIn = vm.quayAccountSession.isLoggedIn,
        pendingActionLabel = vm.pendingActionLabel,
    )
    val offlinePermission by vm.permission.collectAsState()
    val offlineBackdropPalette = remember(vm.selectedMode, com.dsh.remote.ui.screens.chat.DshTheme.isLight) {
        if (vm.selectedMode == ChatMode.BOT) {
            deriveBotSidebarPalette("#2563EB", com.dsh.remote.ui.screens.chat.DshTheme.isLight)
        } else {
            null
        }
    }
    // 加载阶段同样更新设置页数据，主界面与设置页组合由 movableContent 保持，连上后不回到会话页。
    SideEffect {
        sidebarSettingsHost.value = SidebarSettingsHostParams(
            dsh = dshUi(
                vm = vm,
                modelCatalog = null,
                currentModel = null,
                defaultModel = null,
                permission = offlinePermission,
                permissionCatalog = emptyList(),
                liveStatus = if (vm.connectionBannerBusy) "连接中" else "未连接",
                sessionId = "",
                sessionCwd = "",
            ),
            disconnectAfterClose = false,
        )
    }
    chatReplicaHost(
        ChatReplicaHostParams(
            state = offlineState,
            actions = offlineActions,
            dataSource = offlineDataSource,
            sizeState = botAvatarSizeState,
            leftSidebarSettingsContent = sidebarSettingsContent,
            rightSidebarBackdropTop = offlineBackdropPalette?.backgroundTop,
            rightSidebarBackdropBottom = offlineBackdropPalette?.backgroundBottom,
            rightSidebarContent = if (vm.selectedMode == ChatMode.BOT) {
            {
                BotVirtualScreenSidebar(
                    bot = null,
                    screen = null,
                    screenGateway = BotModeModels.BotScreenGatewayInfo(),
                    routines = emptyList(),
                    screenFiles = emptyList(),
                    screenHelps = emptyList(),
                    approvals = emptyList(),
                    actionBusy = false,
                    errorMessage = null,
                    fetchPreview = { _, _ -> Result.failure(IllegalStateException("未连接网关")) },
                    onStartScreen = {},
                    onFreezeScreen = {},
                    onThawScreen = {},
                    onTakeoverScreen = {},
                    onReleaseScreen = {},
                    onBrakeScreen = {},
                    onSendScreenInput = { _, _ -> },
                    onRefreshFiles = {},
                    onPickUploadFile = {},
                    onDownloadFile = { _, _ -> },
                    onDeleteFile = { _, _ -> },
                    onSaveRoutine = { _, _, _, _ -> },
                    onToggleRoutine = { _, _ -> },
                    onRunRoutine = {},
                    onDeleteRoutine = {},
                    onDecideScreenHelp = { _, _, _ -> },
                    onDecideApproval = { _, _ -> },
                    onRefreshBotMode = { vm.retryConnection() },
                    screenQuality = vm.screenQuality,
                    onSetScreenQuality = { vm.applyScreenQuality(it) },
                    screenFrameRate = vm.screenFrameRate,
                    onSetScreenFrameRate = { vm.applyScreenFrameRate(it) },
                )
            }
        } else null,
            messageContent = { _, bottomPadding ->
        // 链接主机就是「加载」：正在连接中 / 正在准备会话，一律铺扫光骨架屏 ——
        // 灰块按真实会话摆位（助手回复的左侧头像 + 多行正文、工具行、右侧用户气泡），
        // 上面整块盖一条半透明的光，1500ms 匀速从左到右扫过、循环不止。
        // 只有真需要用户动手的两态（连接失败、还没添加主机）才保留文字与按钮。
        val linkingHost = !vm.connectionBannerError && vm.registry.entries.isNotEmpty()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 88.dp, bottom = bottomPadding),
        ) {
            if (linkingHost) {
                ChatLoadingSkeleton(modifier = Modifier.fillMaxSize())
            } else {
                GatewayDisconnectedHero(
                    light = com.dsh.remote.ui.screens.chat.DshTheme.isLight,
                    title = "探索未至之境",
                    subtitle = when {
                        vm.connectionBannerBusy -> "正在连接 ${vm.activeEntryName}…"
                        vm.registry.entries.isEmpty() -> "请点击左上角菜单或下方按钮添加你的主机设备"
                        vm.connectionBannerError -> "连接失败，请点击重试或切换主机"
                        else -> "正在准备会话…"
                    },
                    actionLabel = when {
                        vm.connectionBannerError -> "重新连接"
                        vm.registry.entries.isEmpty() -> "添加主机连接"
                        else -> null
                    },
                    isError = vm.connectionBannerError,
                    busy = vm.connectionBannerBusy,
                    onAction = when {
                        vm.connectionBannerError -> ({ vm.retryConnection() })
                        vm.registry.entries.isEmpty() -> ({ showQuayRemote = true })
                        else -> null
                    },
                )
            }
        }
            },
        ),
    )
}

@Composable
internal fun themedInputColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = TextWhite,
    unfocusedTextColor = TextWhite,
    focusedContainerColor = ChipBg,
    unfocusedContainerColor = ChipBg,
    focusedBorderColor = LinkBlue,
    unfocusedBorderColor = BorderLight,
    focusedLabelColor = LinkBlue,
    unfocusedLabelColor = TextGray,
    focusedPlaceholderColor = TextGray,
    unfocusedPlaceholderColor = TextGray,
    cursorColor = LinkBlue,
)

@Composable
private fun ModeTabButton(
    selected: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = if (selected) LinkBlue else Color.Transparent,
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color.White else TextGray,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) Color.White else TextGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StyledDeviceDialogCard(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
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
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextWhite,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 12.5.sp,
                        color = TextGray,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = TextGray, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

/** 编辑 QuayRemote 设备：只允许修改显示名称，连接地址与认证由账号设备统一管理。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditRemoteAccountDialog(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    onDismiss: () -> Unit,
) {
    var name by remember(entry.id) { mutableStateOf(entry.name) }
    val inputColors = themedInputColors()
    StyledDeviceDialogCard(
        title = "编辑设备",
        subtitle = "仅修改显示名称；连接地址与认证由 QuayRemote 账号管理",
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.weight(0.8f).height(46.dp),
            ) {
                Text("取消", color = TextGray, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Button(
                enabled = name.trim().isNotBlank(),
                onClick = {
                    vm.updateLive(entry.copy(name = name.trim()))
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = LinkBlue,
                    disabledContainerColor = LinkBlue.copy(alpha = 0.35f),
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1.4f).height(46.dp),
            ) {
                Text("保存并重连", color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** 非响应式聊天视口锚点容器：滚动聊天列表或流式吐字更新当前可见 turn/seq 时不触发 GatewayApp 顶层重组。 */
private class ChatScrollAnchorHolder(
    @Volatile var turn: Int? = null,
    @Volatile var seq: Int? = null,
)

/** 侧栏主机头像兜底：黑色 body + 白眼的 neko 形象（无默认 BOT 时使用）。 */
private fun blackNekoAvatarPrefs(): com.dsh.remote.ui.screens.chat.BotAvatarPrefs =
    com.dsh.remote.ui.screens.chat.BotAvatarPrefs(
        avatarId = "neko",
        color = "#111111",
        eyeColor = "#FFFFFF",
        material = "flat",
        clay = false,
    )

/** DSH permission preset 值 -> 输入栏 chip 显示的中文标签 */
private fun permissionLabelFor(value: String?): String = when (value) {
    "read-only" -> "只读访问"
    "workspace-write" -> "工作区内修改"
    "danger-full-access" -> "完全权限"
    "auto" -> "自动审批"
    "custom" -> "自定义"
    else -> "权限"
}

/**
 * 把 GatewayViewModel 的 DSH 实时数据投影成官方设置中心 UI 状态。
 */
private fun dshUi(
    vm: GatewayViewModel,
    modelCatalog: List<LiveSession.ModelOption>?,
    currentModel: LiveSession.ModelSelection?,
    defaultModel: LiveSession.ModelSelection?,
    permission: String?,
    permissionCatalog: List<LiveSession.PermissionOption>,
    liveStatus: String,
    sessionId: String,
    sessionCwd: String,
): DshSettingsUiState = DshSettingsUiState(
    settings = vm.dshSettings,
    uiPrefs = vm.uiPrefs,
    account = vm.dshAccount,
    credentials = vm.dshCredentials,
    providerDirectory = vm.providerDirectory,
    pluginInventory = vm.pluginInventory,
    officialBundles = vm.officialBundles,
    userPlugins = vm.userPlugins,
    userPluginsBusy = vm.userPluginsBusy,
    marketPlugins = vm.marketPlugins,
    marketPluginsLoading = vm.marketPluginsLoading,
    agentPresets = vm.agentPresets,
    agentPresetsSynced = vm.agentPresetsSyncedAt != null,
    accountAuthBusy = vm.accountAuthBusy,
    accountAuthStatus = vm.accountAuthStatus,
    gatewayRestarting = vm.gatewayRestarting,
    canRestartGateway = vm.canRestartGateway,
    syncStatus = vm.settingsSyncStatus,
    connected = vm.activeLive != null,
    saving = vm.settingsSaving,
    changedElsewhere = vm.settingsChangedElsewhere,
    currentModel = currentModel,
    defaultModel = defaultModel,
    modelCatalog = modelCatalog.orEmpty(),
    permission = permission.orEmpty(),
    permissionCatalog = permissionCatalog,
    promptMode = vm.promptMode,
    hostTitle = vm.activeEntryName,
    liveStatus = liveStatus,
    sessionId = sessionId,
    sessionCwd = sessionCwd,
    cacheEnabled = vm.cacheEnabled,
    cacheUsageText = vm.cacheUsageText,
    startupSessionMode = vm.startupSessionMode,
    appVersion = "0.2.2-rc.1",
    dshUpdateState = vm.dshUpdateState,
    dshLatestVersion = vm.dshLatestVersion,
    dshUpdateError = vm.dshUpdateError,
)

/**
 * 左侧边栏内嵌设置视图：挂载时启动 DSH 配置同步，卸载或切回会话列表时停止。
 */
@Composable
private fun EmbeddedSidebarSettings(
    vm: GatewayViewModel,
    dsh: DshSettingsUiState,
    onClose: () -> Unit,
    onDisconnect: () -> Unit,
    onDiscoverModels: suspend (
        settingsNs: String,
        provider: String?,
        baseUrl: String?,
        api: String?,
        apiKey: String?,
    ) -> Result<List<LiveSession.DiscoveredModel>> = { _, _, _, _, _ ->
        Result.failure(IllegalStateException("网关未连接"))
    },
) {
    LaunchedEffect(vm.activeLive) { vm.startSettingsSync() }
    val releaseContext = androidx.compose.ui.platform.LocalContext.current
    // 产物下载目录选择器（SAF 持久授权，无需存储权限）
    val pickDownloadTreeLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) vm.selectDownloadDirectory(uri)
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val settingsContext = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && vm.accountAuthBusy) {
                vm.refreshDshAccount()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    DisposableEffect(Unit) { onDispose { vm.stopSettingsSync() } }
    if (vm.selectedMode == ChatMode.BOT) {
        BotSettingsScreen(vm = vm, onClose = onClose)
        return
    }
    SettingsScreen(
        dsh = dsh,
        embedded = true,
        onClose = onClose,
        onDisconnect = onDisconnect,
        onRefresh = { vm.refreshDshSettings(); vm.refreshDshAccount() },
        onSilentRefresh = { vm.refreshDshSettings(announceChange = false, silent = true) },
        onAcknowledgeChange = { vm.clearSettingsChangeNotice() },
        onOpenDocument = { vm.openDshSettingsDocument() },
        onMutateSetting = { ns, path, v, unset -> vm.mutateDshSetting(ns, path, v, unset) },
        onMutateSettingBatch = { ns, ops -> vm.mutateDshSettingsBatch(ns, ops) },
        onSaveProviderConfig = { ns, ops, credRef, newKey, clearKey ->
            vm.saveProviderConfig(ns, ops, credRef, newKey, clearKey)
        },
        onRemoveProviderConfig = { provider, ns, path, credRef ->
            vm.removeProviderConfig(provider, ns, path, credRef)
        },
        onSetPromptMode = { mode -> vm.setPromptMode(mode) },
        onSelectModel = { p, m, effort -> vm.selectModel(p, m, effort) },
        onSetPermission = { vm.setPermission(it) },
        onSaveCredential = { ref, secret -> vm.saveCredential(ref, secret) },
        onClearCredential = { ref -> vm.clearCredential(ref) },
        onToggleCache = { vm.updateCacheEnabled(it) },
        onClearCache = { vm.clearCache() },
        onUpdateStartupSessionMode = { vm.updateStartupSessionMode(it) },
        quayBaseUrl = vm.getQuayBaseUrl(),
        onQuayBaseUrlChange = { vm.setQuayBaseUrl(it) },
        onDiscoverModels = onDiscoverModels,
        onStartAccountLogin = { onOpenUrl -> vm.startDeepSeekAccountLogin(onOpenUrl) },
        onCancelAccountLogin = { vm.cancelDeepSeekAccountLogin() },
        onSignOutAccount = { vm.signOutDeepSeekAccount() },
        onRestartGateway = { vm.restartGateway() },
        onCheckDshUpdate = { vm.checkDshUpdate() },
        onOpenDshRelease = { version: String ->
            if (vm.isActiveLocalManagedDsh) {
                vm.performLocalDshUpdate()
            } else {
                runCatching {
                    // 版本号只用于日志占位；GitHub release 的 tag 命名不保证与 npm 版本一致，
                    // 因此统一打开 releases 列表页，避免拼出不存在的 tag 导致 404。
                    val url = "https://github.com/deepseek-ai/deepseek-harness/releases"
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    settingsContext.startActivity(intent)
                }
            }
        },
        onToggleUserPlugin = { id, enabled -> vm.toggleUserPlugin(id, enabled) },
        onToggleInventoryPlugin = { entryId, mod, enabled -> vm.toggleInventoryPlugin(entryId, mod, enabled) },
        onInstallUserPlugin = { spec, reg -> vm.installUserPlugin(spec, reg) },
        onUpdateUserPlugin = { id -> vm.updateUserPlugin(id) },
        onUninstallUserPlugin = { id -> vm.uninstallUserPlugin(id) },
        onSearchMarketPlugins = { q -> vm.searchMarketPlugins(q) },
        onLoadPluginDetail = { name, fromNpm -> vm.loadPluginBundleDetail(name, fromNpm) },
        notificationPrefs = vm.notificationPrefs,
        hasNotificationPermission = vm.hasNotificationPermission,
        onUpdateNotificationPrefs = { transform -> vm.updateNotificationPrefs(transform) },
        onSendTestNotification = { vm.sendTestNotification() },
        onOpenSystemNotificationSettings = { vm.openSystemNotificationSettings() },
        onIslandPrefsChanged = { vm.refreshIslandNow() },
        downloadPrefs = vm.downloadPrefs,
        onUpdateDownloadPrefs = { transform -> vm.updateDownloadPrefs(transform) },
        onPickDownloadDirectory = { pickDownloadTreeLauncher.launch(null) },
        onResetDownloadDirectory = { vm.resetDownloadDirectory() },
        onOpenDownloadDirectory = { vm.openDownloadDirectory() },
        appUpdateState = vm.appUpdateState,
        appUpdatePrefs = vm.appUpdatePrefs,
        onCheckAppUpdate = { vm.checkAppUpdate(manual = true, openDialogOnAvailable = true) },
        onOpenAppUpdateDialog = { vm.openAppUpdateDialog() },
        onOpenAppReleasePage = { vm.openAppUpdateReleasePage() },
        onUpdateAppUpdatePrefs = { transform -> vm.updateAppUpdatePrefs(transform) },
        onClearIgnoredAppUpdate = { vm.clearIgnoredAppUpdateVersion() },
    )
}
