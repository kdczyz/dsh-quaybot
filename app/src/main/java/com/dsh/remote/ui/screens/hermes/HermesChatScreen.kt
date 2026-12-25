package com.dsh.remote.ui.screens.hermes

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.isHermesRelayTransport
import com.dsh.remote.hermes.HermesApproval
import com.dsh.remote.hermes.HermesChatController
import com.dsh.remote.hermes.HermesMessage
import com.dsh.remote.hermes.HermesRole
import com.dsh.remote.hermes.HermesSessionSummary
import com.dsh.remote.hermes.HermesWorkspace
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.ChatReplicaScreen
import com.dsh.remote.ui.screens.chat.AgentBrand
import com.dsh.remote.ui.screens.chat.AgentNewChatHero
import com.dsh.remote.ui.screens.chat.AssistantReplyView
import com.dsh.remote.ui.screens.chat.RemoteComposerAttachmentHandle
import com.dsh.remote.ui.screens.chat.rememberRemoteComposerAttachments
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.ChatMode
import com.dsh.remote.ui.screens.chat.ChatReplicaActions
import com.dsh.remote.ui.screens.chat.ChatReplicaDataSource
import com.dsh.remote.ui.screens.chat.ChatReplicaUiState
import com.dsh.remote.ui.screens.chat.DshChatModel
import com.dsh.remote.ui.screens.chat.DshNoticeRow
import com.dsh.remote.ui.screens.chat.DshProcessGroupRow
import com.dsh.remote.ui.screens.chat.DshTheme
import com.dsh.remote.ui.screens.chat.DeviceSystemStats
import com.dsh.remote.ui.screens.chat.GatewayDisconnectedHero
import com.dsh.remote.ui.screens.chat.HostScreenControlSheet
import com.dsh.remote.ui.screens.chat.HostScreenSidebarCardForVm
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.ModelSelectorSheet
import com.dsh.remote.ui.screens.chat.ReplicaAccount
import com.dsh.remote.ui.screens.chat.ReplicaFolder
import com.dsh.remote.ui.screens.chat.ReplicaMessage
import com.dsh.remote.ui.screens.chat.ReplicaSession
import com.dsh.remote.ui.screens.chat.ReplicaRightSidebar
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import com.dsh.remote.ui.screens.chat.UserBubble
import com.dsh.remote.ui.screens.chat.chatContentTopPadding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Hermes Agent 远程连接页面：直连网关 / SSH 隧道共用同一 Dashboard 协议，
 * 页面外壳继续复用 DSH 的 ChatReplicaScreen 与工作轨迹组件。
 */
@Composable
fun HermesChatScreen(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    hosts: List<GatewayEntry>,
    onSwitchHost: (GatewayEntry) -> Unit,
    onAddHost: () -> Unit,
    onEditHost: (GatewayEntry) -> Unit,
    onDisconnect: () -> Unit,
) {
    val controller = remember(entry.id) { HermesChatController(vm::createRemoteGatewaySessionProvider) }
    LaunchedEffect(entry) { controller.connect(entry) }
    DisposableEffect(controller) { onDispose { controller.close() } }
    val context = LocalContext.current
    // Hermes 的附件在发送时通过 image/file.attach 上传，这里只负责本地相册/拍照/文件选择与压缩。
    val attachmentHandle = rememberRemoteComposerAttachments(key = entry.id) { name, _ -> name }
    val attachmentHandleRef = rememberUpdatedState(attachmentHandle)

    val state = controller.state
    val input = remember(entry.id) { mutableStateOf("") }
    val accountPanelExpanded = remember(entry.id) { mutableStateOf(false) }
    val collapsedFolders = remember(entry.id) { mutableStateOf(setOf<String>()) }
    val settingsOpen = remember(entry.id) { mutableStateOf(false) }
    val showModelPicker = remember(entry.id) { mutableStateOf(false) }
    val favouriteModels = remember(entry.id) { mutableStateOf(setOf<String>()) }
    val rightSidebarNonce = remember(entry.id) { mutableStateOf(0) }
    val rightSidebarTab = remember(entry.id) { mutableStateOf("trajectory") }
    var showHostScreenSheet by remember(entry.id) { mutableStateOf(false) }
    val expandedGroups = remember(entry.id) { mutableStateMapOf<String, Boolean>() }
    val expandedTools = remember(entry.id) { mutableStateMapOf<String, Boolean>() }

    val hostsRef = rememberUpdatedState(hosts)
    val switchHostRef = rememberUpdatedState(onSwitchHost)
    val addHostRef = rememberUpdatedState(onAddHost)
    val editHostRef = rememberUpdatedState(onEditHost)
    val disconnectRef = rememberUpdatedState(onDisconnect)
    val entryRef = rememberUpdatedState(entry)

    val dataSource = remember(controller) { HermesReplicaDataSource(controller) }
    val replicaMessages = remember(state.messages) { hermesToReplicaMessages(state.messages) }
    val traceChatItems = remember(state.messages) { hermesMessagesToTraceItems(state.messages) }
    val flowEntries = remember(traceChatItems, state.running) {
        DshChatModel.buildFlowEntries(
            items = traceChatItems,
            sessionRunning = state.running,
            transcriptView = DshChatModel.TranscriptViewMode.PARTIAL,
            foldedReplies = "all",
            collapseTiming = "completion",
        )
    }
    LaunchedEffect(replicaMessages, state.running) {
        dataSource.messages.value = replicaMessages
        dataSource.streaming.value = state.running
    }

    val modelOptions = remember(state.modelProviders, state.provider, state.model) {
        state.modelProviders.flatMap { p ->
            p.models.map { id ->
                LiveSession.ModelOption(
                    provider = p.slug,
                    providerName = p.name,
                    modelId = id,
                    modelName = id,
                    badge = if (p.slug == state.provider && id == state.model) "当前" else "",
                )
            }
        }
    }
    val currentModelSelection = state.model?.takeIf { it.isNotBlank() }?.let { m ->
        LiveSession.ModelSelection(
            provider = state.provider.orEmpty(),
            model = m,
            modelName = m,
            reasoningEffort = state.reasoningEffort,
        )
    }
    val defaultModelSelection = state.defaultModel?.takeIf { it.isNotBlank() }?.let { m ->
        LiveSession.ModelSelection(
            provider = state.defaultProvider.orEmpty(),
            model = m,
            modelName = m,
        )
    }
    val slashCommands = remember(state.slashCommands) {
        val fromServer = state.slashCommands.map { (name, desc) ->
            LiveSession.SlashCommandOption(
                name = if (name.startsWith("/")) name else "/$name",
                description = desc,
            )
        }
        if (fromServer.isNotEmpty()) fromServer else listOf(
            LiveSession.SlashCommandOption("/new", "新建会话"),
            LiveSession.SlashCommandOption("/model", "切换模型"),
            LiveSession.SlashCommandOption("/compact", "压缩当前会话上下文"),
            LiveSession.SlashCommandOption("/fork", "从当前会话创建分支"),
        )
    }

    val accounts = remember(hosts, entry.id, state.connected, state.status, vm.remoteGatewayOnline, vm.quayAccountSession) {
        hosts.map { host ->
            val current = host.id == entry.id || (host.accountHostId.isNotBlank() && host.accountHostId.equals(entry.accountHostId, ignoreCase = true))
            val remoteOnline = vm.isRemoteGatewayOnline(host)
            ReplicaAccount(
                name = host.name.ifBlank { host.sshHost.ifBlank { host.url.ifBlank { host.kind.name } } },
                subtitle = hermesHostSubtitle(host),
                kind = host.kind,
                status = when {
                    current && state.connected && host.isHermesRelayTransport() -> state.status.ifBlank { "已连接" }
                    current && state.connected -> "已连接"
                    current && state.connecting -> "连接中"
                    current && state.error != null -> "连接失败"
                    remoteOnline -> "在线"
                    else -> "离线"
                },
                online = (current && state.connected) || remoteOnline,
            )
        }
    }
    val selectedAccount = hosts.indexOfFirst {
        it.id == entry.id || (it.accountHostId.isNotBlank() && it.accountHostId.equals(entry.accountHostId, ignoreCase = true))
    }.coerceAtLeast(0)

    val folders = remember(state.sessions, state.workspaces, state.profiles, state.activeSessionId, state.running, collapsedFolders.value) {
        if (state.sessions.isEmpty()) emptyList() else {
            val profileLabels = state.profiles.associate { it.name to it.displayName.ifBlank { it.name } }
            fun profileLabel(name: String): String =
                profileLabels[name].orEmpty().ifBlank { if (name.isBlank()) "" else name }
            fun row(s: HermesSessionSummary, folderId: String): ReplicaSession {
                val active = s.id == state.activeSessionId
                val baseTitle = s.title.ifBlank { s.preview.ifBlank { "未命名会话" } }
                val label = profileLabel(s.profile)
                val title = if (state.profiles.size > 1 && label.isNotBlank()) "$label · $baseTitle" else baseTitle
                return ReplicaSession(
                    id = s.id,
                    title = title,
                    folder = folderId,
                    endedAt = s.updatedAt,
                    turns = s.messageCount,
                    agentPreset = s.model,
                    statusKind = if (s.running || (active && state.running)) LiveSession.SessionStatusKind.RUNNING else LiveSession.SessionStatusKind.IDLE,
                    waitingLabel = if (s.running || (active && state.running)) "运行中" else null,
                )
            }
            fun norm(p: String): String = p.trimEnd('/').ifBlank { "/" }
            fun matches(s: HermesSessionSummary, ws: HermesWorkspace): Boolean {
                if (ws.sessionIds.contains(s.id)) return true
                if (s.projectId.isNotBlank() && (s.projectId == ws.id || s.projectId == ws.path)) return true
                val cwd = norm(s.cwd)
                if (s.cwd.isBlank()) return false
                return ws.paths.any { norm(it) == cwd }
            }
            val live = state.sessions.filterNot { it.archived }
            val assigned = HashSet<String>()
            val result = ArrayList<ReplicaFolder>()
            state.workspaces
                .filter { !it.archived && it.id != "__no_project__" }
                .forEach { ws ->
                    val inWs = live.filter { it.id !in assigned && matches(it, ws) }
                    inWs.forEach { assigned += it.id }
                    // 工作区全部展示（即使暂时没有会话），保证与 Hermes 工作区列表同步。
                    if (inWs.isNotEmpty() || ws.path.isNotBlank() || ws.paths.isNotEmpty()) {
                        val folderId = "ws:${ws.id}"
                        result += ReplicaFolder(
                            id = folderId,
                            name = ws.name.ifBlank { ws.path.ifBlank { "工作区" } },
                            cwd = ws.path.ifBlank { ws.paths.firstOrNull().orEmpty() },
                            expanded = folderId !in collapsedFolders.value,
                            sessions = inWs.sortedWith(compareByDescending<HermesSessionSummary> { it.running }.thenByDescending { it.updatedAt }).map { row(it, folderId) },
                        )
                    }
                }
            val rest = live.filter { it.id !in assigned }
            if (rest.isNotEmpty()) {
                val folderId = "hermes-sessions"
                result += ReplicaFolder(
                    id = folderId,
                    name = if (result.isEmpty()) "全部会话" else "其他会话",
                    expanded = folderId !in collapsedFolders.value,
                    sessions = rest.sortedWith(compareByDescending<HermesSessionSummary> { it.running }.thenByDescending { it.updatedAt }).map { row(it, folderId) },
                )
            }
            val archivedSessions = state.sessions.filter { it.archived }
            if (archivedSessions.isNotEmpty()) {
                val folderId = "hermes-archived"
                result += ReplicaFolder(
                    id = folderId,
                    name = "已归档",
                    expanded = folderId !in collapsedFolders.value,
                    sessions = archivedSessions.sortedByDescending { it.updatedAt }.map { row(it, folderId) },
                )
            }
            result
        }
    }

    val permissionOptions = remember {
        listOf(
            LiveSession.PermissionOption("manual", "逐次审批", "每次执行命令或写文件都需要你确认"),
            LiveSession.PermissionOption("smart", "智能审批", "低风险操作自动放行，高风险操作请求确认"),
            LiveSession.PermissionOption("off", "完全权限", "不请求审批，允许执行任意命令与文件操作"),
        )
    }
    val currentPermissionValue = state.approvalMode.ifBlank { "manual" }
    val currentPermissionLabel = permissionOptions.firstOrNull { it.value == currentPermissionValue }?.name ?: "Hermes 策略"
    val recentWorkspaces = remember(state.workspaces) {
        state.workspaces.filter { it.path.isNotBlank() && !it.archived }.take(8).map { it.name to it.path }
    }

    val connecting = !state.connected && state.connecting
    val failed = !state.connected && !state.connecting
    val bannerText = when {
        connecting -> state.status
        failed -> state.error ?: "连接失败，点击重试"
        state.loadingSession -> "正在加载会话…"
        state.connected && state.running -> "Hermes 正在工作…"
        else -> null
    }

    val actions = remember(controller, entry.id) {
        object : ChatReplicaActions {
            override fun onMenuClick() {
                controller.refreshSessions()
            }
            override fun onInviteClick() {}
            override fun onAvatarClick() {}
            override fun onNameClick() {}
            override fun onInputChange(text: String) {
                input.value = text
            }
            override fun onSend(text: String) {
                val attState = attachmentHandleRef.value.state
                val hasAtt = attState.hasReadyAttachments()
                if ((text.isNotBlank() || hasAtt) && !controller.state.running) {
                    val ready = if (hasAtt) attState.consumeReadyAttachments() else emptyList()
                    controller.send(text, ready)
                    input.value = ""
                }
            }
            override fun onSendWithMode(text: String, modeOverride: String?) = onSend(text)
            override fun onCancel() = controller.interrupt()
            override fun onModelClick() {
                showModelPicker.value = true
                if (controller.state.modelProviders.isEmpty()) controller.refreshModels()
            }
            override fun onPermissionClick() {
                showModelPicker.value = true
            }
            override fun onSelectPermission(preset: String) {
                controller.selectApprovalMode(preset)
            }
            override fun onPickAlbum() {
                attachmentHandleRef.value.launchAlbum()
            }
            override fun onTakePhoto() {
                attachmentHandleRef.value.launchCamera()
            }
            override fun onPickFile() {
                attachmentHandleRef.value.launchFiles()
            }
            override fun onRemoveAttachment(id: String) {
                attachmentHandleRef.value.state.remove(id)
            }
            override fun onRetryAttachment(id: String) {
                attachmentHandleRef.value.state.retry(id)
            }
            override fun onOpenAttachmentExternal(id: String) {
                attachmentHandleRef.value.state.openExternal(id)
            }
            override fun onExecuteSlashCommand(line: String) {
                controller.executeSlashCommand(line)
                input.value = ""
            }
            override fun onSlashMenuOpen() {
                controller.refreshCommands()
            }
            override fun onPromptModeToggle() {}
            override fun onModeToggle() {}
            override fun onSelectMode(mode: ChatMode) {}
            override fun onNewSession() {
                accountPanelExpanded.value = false
                controller.newSession()
            }
            override fun onNewSessionInWorkspace(cwd: String, workspaceId: String) {
                accountPanelExpanded.value = false
                controller.newSessionInWorkspace(cwd, workspaceId.ifBlank { null })
            }
            override fun onBrowseHostDirectory(path: String?) {
                controller.browseHostDirectories(path)
            }
            override fun onCreateHostDirectory(parentPath: String, name: String) {
                controller.createHostDirectory(parentPath, name)
            }
            override fun onCreateWorkspace(path: String) {
                accountPanelExpanded.value = false
                controller.createWorkspace(path)
            }
            override fun onRenameWorkspace(workspaceId: String, title: String) {
                controller.renameWorkspace(workspaceId, title)
            }
            override fun onDeleteWorkspace(workspaceId: String) {
                controller.deleteWorkspace(workspaceId)
            }
            override fun onArchiveWorkspace(workspaceId: String, workspaceTitle: String, sessionIds: List<String>) {
                controller.archiveWorkspace(workspaceId)
            }
            override fun onCloseSidebar() {
                accountPanelExpanded.value = false
            }
            override fun onFolderToggle(folderId: String) {
                collapsedFolders.value =
                    if (folderId in collapsedFolders.value) collapsedFolders.value - folderId
                    else collapsedFolders.value + folderId
            }
            override fun onSessionClick(sessionId: String) {
                accountPanelExpanded.value = false
                controller.openSession(sessionId)
            }
            override fun onSessionPinToggle(sessionId: String) {
                controller.togglePinSession(sessionId)
            }
            override fun onSessionRename(sessionId: String, title: String) {
                controller.renameSession(sessionId, title)
            }
            override fun onSessionFork(sessionId: String) {
                controller.forkSession(sessionId)
            }
            override fun onSessionArchive(sessionId: String) {
                controller.archiveSession(sessionId)
            }
            override fun onAccountToggle() {
                accountPanelExpanded.value = !accountPanelExpanded.value
                if (accountPanelExpanded.value) vm.refreshRemoteGatewayStatus()
            }
            override fun onAccountCollapse() {
                accountPanelExpanded.value = false
            }
            override fun onAccountSelect(index: Int) {
                accountPanelExpanded.value = false
                hostsRef.value.getOrNull(index)?.let { switchHostRef.value(it) }
            }
            override fun onAccountEdit(index: Int) {
                accountPanelExpanded.value = false
                hostsRef.value.getOrNull(index)?.let { editHostRef.value(it) }
            }
            override fun onAddConnection() {
                accountPanelExpanded.value = false
                addHostRef.value()
            }
            override fun onSettingsClick() {
                accountPanelExpanded.value = false
                settingsOpen.value = !settingsOpen.value
            }
            override fun onCloseSettings() {
                settingsOpen.value = false
            }
            override fun onBannerClick() {
                if (!controller.state.connected && !controller.state.connecting) {
                    controller.connect(entryRef.value)
                }
            }
            override fun onTopBarOpenFiles() {
                rightSidebarNonce.value++
            }
            override fun onRightSidebarTabSelect(tab: String) {
                rightSidebarTab.value = tab
            }
            override fun onTopBarShowScreen() {
                if (vm.supportsHostScreenForActive()) {
                    showHostScreenSheet = true
                    vm.prepareHostScreenForViewing()
                } else {
                    Toast.makeText(
                        context,
                        "未绑定 acdRemote 屏幕宿主，请在编辑连接中选择",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            override fun onSelectAgentPreset(presetId: String) {}
            override fun onRefreshAgentPresets() {}
        }
    }

    val uiState = ChatReplicaUiState(
        messages = replicaMessages,
        input = input.value,
        showLeftSidebar = false,
        showRightSidebar = false,
        selectedMode = ChatMode.HARNESS,
        accounts = accounts,
        selectedAccount = selectedAccount,
        accountPanelExpanded = accountPanelExpanded.value,
        accountDisplayName = vm.quayAccountSession.email,
        accountSignedIn = vm.quayAccountSession.isLoggedIn,
        currentSessionId = state.activeSessionId.orEmpty(),
        folders = folders,
        currentModelName = state.model?.takeIf { it.isNotBlank() }?.let { m ->
            state.provider?.takeIf { it.isNotBlank() }?.let { "$it / $m" } ?: m
        } ?: state.defaultModel?.takeIf { it.isNotBlank() } ?: "Hermes 模型",
        slashCommands = slashCommands,
        permissionLabel = currentPermissionLabel,
        permissionValue = currentPermissionValue,
        permissionOptions = permissionOptions,
        pendingAttachments = attachmentHandle.state.pendingAttachments,
        hostDirectoryListing = state.hostDirectoryListing,
        hostDirectoryLoading = state.hostDirectoryLoading,
        hostDirectoryError = state.hostDirectoryError,
        isRunning = state.running,
        connectionBannerText = bannerText,
        connectionBannerBusy = connecting,
        connectionBannerSuccess = state.connected && state.running,
        connectionBannerError = failed,
        leftSidebarSettingsOpen = settingsOpen.value,
        sessionCwd = state.cwd.orEmpty(),
        hostHome = state.cwd.orEmpty(),
        traceChatItems = traceChatItems,
        traceEvents = emptyList(),
        traceTurns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
        traceSteps = traceChatItems.size,
        rightSidebarTab = rightSidebarTab.value,
        openRightSidebarNonce = rightSidebarNonce.value,
        pendingActionLabel = if (connecting) state.status else null,
    )
    val gatewayStatsFetch: suspend () -> Result<DeviceSystemStats> = remember(vm) {
        { vm.fetchGatewaySystemStats() }
    }

    ChatReplicaScreen(
        state = uiState,
        actions = actions,
        dataSource = dataSource,
        leftSidebarSettingsContent = { onClose ->
            HermesConnectionSettings(
                entry = entry,
                connected = state.connected,
                connecting = state.connecting,
                status = state.status,
                error = state.error,
                onReconnect = { controller.connect(entry) },
                onEdit = { onClose(); editHostRef.value(entry) },
                onDisconnect = { onClose(); disconnectRef.value() },
                onClose = onClose,
            )
        },
        rightSidebarContent = {
            ReplicaRightSidebar(
                modifier = Modifier.fillMaxSize(),
                events = emptyList(),
                items = traceChatItems,
                hasMoreHistory = false,
                onLoadOlderHistory = {},
                turns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
                steps = traceChatItems.size,
                selectedTab = rightSidebarTab.value,
                onSelectTab = { rightSidebarTab.value = it },
                hostLabel = entry.name,
                hostHome = state.cwd.orEmpty(),
                hostRemoteUrl = hermesHostSubtitle(entry),
                sessionCwd = state.cwd.orEmpty(),
                onFetchGatewaySystemStats = gatewayStatsFetch,
                hostScreenSection = {
                    HostScreenSidebarCardForVm(
                        vm = vm,
                        hostKey = entry.id,
                        hostHome = state.cwd.orEmpty(),
                        isUsageTabActive = rightSidebarTab.value == "usage",
                    )
                },
            )
        },
        messageContent = { listState, bottomPadding ->
            val lastTextLength = traceChatItems.lastOrNull()?.text?.length ?: 0
            LaunchedEffect(flowEntries.size, lastTextLength) {
                if (flowEntries.isNotEmpty()) {
                    runCatching { listState.scrollToItem(flowEntries.lastIndex) }
                }
            }
            when {
                failed -> {
                    GatewayDisconnectedHero(
                        light = DshTheme.isLight,
                        title = "Hermes 连接失败",
                        subtitle = state.error ?: "无法连接 Hermes Dashboard",
                        actionLabel = "重新连接",
                        isError = true,
                        brand = AgentBrand.HERMES,
                        onAction = { controller.connect(entry) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                connecting -> {
                    GatewayDisconnectedHero(
                        light = DshTheme.isLight,
                        title = "Hermes Agent",
                        subtitle = state.status,
                        busy = true,
                        brand = AgentBrand.HERMES,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                flowEntries.isEmpty() -> {
                    AgentNewChatHero(
                        brand = AgentBrand.HERMES,
                        light = DshTheme.isLight,
                        subtitle = buildString {
                            append(
                                if (state.loadingSession) "正在加载会话记录…"
                                else "输入任务即可开始新会话，或从左侧会话列表恢复远端已有会话。",
                            )
                            state.error?.takeIf { it.isNotBlank() }?.let { append("\n").append(it) }
                        },
                        workspaceLabel = state.cwd?.substringAfterLast('/')?.ifBlank { null } ?: "选择工作区",
                        modeLabel = currentPermissionLabel,
                        busy = state.running || state.loadingSession,
                        workspacePath = state.cwd.orEmpty(),
                        recentWorkspaces = recentWorkspaces,
                        onSelectWorkspace = { path -> controller.newSessionInWorkspace(path) },
                        onSelectMode = { showModelPicker.value = true },
                        hostDirectoryListing = state.hostDirectoryListing,
                        hostDirectoryLoading = state.hostDirectoryLoading,
                        hostDirectoryError = state.hostDirectoryError,
                        onBrowseHostDirectory = { path -> controller.browseHostDirectories(path) },
                        onCreateHostDirectory = { parent, name -> controller.createHostDirectory(parent, name) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            contentPadding = PaddingValues(
                                top = chatContentTopPadding(false),
                                bottom = bottomPadding.coerceAtLeast(96.dp),
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(flowEntries, key = { _, e -> e.key }) { _, item ->
                                when (item) {
                                    is DshChatModel.FlowEntry.UserRow -> {
                                        UserBubble(text = item.item.text, light = DshTheme.isLight)
                                    }
                                    is DshChatModel.FlowEntry.AssistantRow -> {
                                        AssistantReplyView(
                                            text = item.item.text,
                                            streaming = item.item.streaming,
                                            interrupted = item.item.interrupted,
                                            assistantImages = 0,
                                            light = DshTheme.isLight,
                                        )
                                    }
                                    is DshChatModel.FlowEntry.ProcessGroup -> {
                                        val curExpanded = expandedGroups[item.key] ?: false
                                        DshProcessGroupRow(
                                            group = item,
                                            expanded = curExpanded,
                                            onToggle = { expandedGroups[item.key] = !curExpanded },
                                            expandedTools = expandedTools,
                                            light = DshTheme.isLight,
                                            view = DshChatModel.TranscriptViewMode.PARTIAL,
                                            collapseToSummary = false,
                                        )
                                    }
                                    is DshChatModel.FlowEntry.NoticeRow -> {
                                        DshNoticeRow(item = item.item, light = DshTheme.isLight)
                                    }
                                    is DshChatModel.FlowEntry.RetryRow,
                                    is DshChatModel.FlowEntry.CompactionRow -> Unit
                                }
                            }
                        }
                        state.error?.takeIf { it.isNotBlank() }?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SurfaceWhite,
                                border = BorderStroke(1.dp, BorderLight),
                                modifier = Modifier
                                    .align(androidx.compose.ui.Alignment.TopCenter)
                                    .padding(top = 96.dp, start = 16.dp, end = 16.dp),
                            ) {
                                Text(
                                    text = err,
                                    fontSize = 12.sp,
                                    color = androidx.compose.ui.graphics.Color(0xFFDC2626),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
    )

    if (showModelPicker.value) {
        ModelSelectorSheet(
            modelCatalog = modelOptions,
            currentModel = currentModelSelection,
            defaultModel = defaultModelSelection,
            favouriteIds = favouriteModels.value,
            promptMode = "queue",
            permission = currentPermissionValue,
            permissionCatalog = permissionOptions,
            permissionLabel = currentPermissionLabel,
            onSelectModel = { provider, modelId, effort ->
                controller.selectModel(provider, modelId, effort)
                showModelPicker.value = false
            },
            onToggleFavourite = { provider, modelId ->
                val key = "$provider/$modelId"
                favouriteModels.value = if (key in favouriteModels.value) favouriteModels.value - key else favouriteModels.value + key
            },
            onSetPromptMode = {},
            onSetPermission = { preset -> controller.selectApprovalMode(preset) },
            onRefreshCatalog = { controller.refreshModels() },
            onDismiss = { showModelPicker.value = false },
        )
    }

    state.approvals.firstOrNull()?.let { approval ->
        HermesApprovalDialog(
            approval = approval,
            onChoice = { choice -> controller.respondApproval(approval, choice) },
        )
    }

    if (showHostScreenSheet) {
        HostScreenControlSheet(
            vm = vm,
            hostKey = entry.id,
            hostHome = state.cwd.orEmpty(),
            onDismiss = { showHostScreenSheet = false },
        )
    }
}

@Composable
private fun HermesConnectionSettings(
    entry: GatewayEntry,
    connected: Boolean,
    connecting: Boolean,
    status: String,
    error: String?,
    onReconnect: () -> Unit,
    onEdit: () -> Unit,
    onDisconnect: () -> Unit,
    onClose: () -> Unit,
) {
    val target = when {
        entry.isHermesRelayTransport() -> entry.accountHostId.ifBlank { entry.url }
        entry.hermesMode == "ssh" -> "${entry.sshHost} → ${entry.hermesDashboardHost.ifBlank { "127.0.0.1" }}:${entry.hermesDashboardPort}"
        else -> entry.hermesGatewayUrl
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Hermes 连接", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
            TextButton(onClick = onClose) { Text("返回", color = LinkBlue, fontSize = 13.sp) }
        }
        Text(entry.name.ifBlank { target }, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TextWhite)
        Text(target, fontSize = 12.sp, color = TextGray)
        Text(
            text = when {
                entry.isHermesRelayTransport() -> "远程屏幕：自动复用当前 acdRemote 网关"
                entry.hermesScreenHostId.isBlank() -> "远程屏幕：未绑定 acdRemote（编辑连接可绑定同一 QuayRemote 账号下的电脑）"
                else -> "远程屏幕：acdRemote ${entry.hermesScreenHostId}"
            },
            fontSize = 12.sp,
            color = TextGray,
        )
        Text(status, fontSize = 12.sp, color = if (connected) LinkBlue else TextGray)
        error?.takeIf { it.isNotBlank() }?.let { err ->
            Text(text = err, fontSize = 12.sp, lineHeight = 17.sp, color = androidx.compose.ui.graphics.Color(0xFFDC2626))
        }
        Spacer(Modifier.height(2.dp))
        Button(
            onClick = onReconnect,
            enabled = !connecting,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (connected) "重新连接" else "连接", fontSize = 13.5.sp) }
        OutlinedButton(onClick = onEdit, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Text("编辑连接", fontSize = 13.5.sp, color = TextWhite)
        }
        if (connected) {
            TextButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                Text("断开连接", fontSize = 13.5.sp, color = androidx.compose.ui.graphics.Color(0xFFDC2626))
            }
        }
    }
}

@Composable
private fun HermesApprovalDialog(approval: HermesApproval, onChoice: (String) -> Unit) {
    val allow = approval.choices.filter { it != "deny" }
    AlertDialog(
        onDismissRequest = { onChoice("deny") },
        containerColor = SurfaceWhite,
        title = { Text(approval.title, color = TextWhite, fontWeight = FontWeight.SemiBold) },
        text = {
            if (approval.detail.isNotBlank()) {
                Text(
                    text = approval.detail,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = TextGray,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { onChoice("deny") }) {
                Text("拒绝", color = androidx.compose.ui.graphics.Color(0xFFDC2626))
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                allow.forEach { choice ->
                    TextButton(onClick = { onChoice(choice) }) {
                        Text(
                            text = when (choice) {
                                "once" -> "允许一次"
                                "session" -> "本会话允许"
                                "always" -> "始终允许"
                                else -> choice
                            },
                            color = if (choice == "always") TextGray else LinkBlue,
                            fontWeight = if (choice == "once") FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        },
    )
}

private class HermesReplicaDataSource(
    private val controller: HermesChatController,
) : ChatReplicaDataSource {
    override val messages = MutableStateFlow<List<ReplicaMessage>>(emptyList())
    override val streaming = MutableStateFlow(false)
    override suspend fun send(text: String) {
        controller.send(text)
    }
    override fun cancel() {
        controller.interrupt()
    }
}

private fun hermesToReplicaMessages(messages: List<HermesMessage>): List<ReplicaMessage> {
    val out = ArrayList<ReplicaMessage>(messages.size)
    for (msg in messages) {
        when (msg.role) {
            HermesRole.USER -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = true)
            HermesRole.ASSISTANT -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
            HermesRole.ERROR -> out += ReplicaMessage("⚠️ ${msg.text}", isUser = false)
            HermesRole.SYSTEM -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
            HermesRole.REASONING, HermesRole.TOOL -> Unit
        }
    }
    return out
}

private fun hermesMessagesToTraceItems(messages: List<HermesMessage>): List<ChatTranscript.ChatItem> {
    val out = ArrayList<ChatTranscript.ChatItem>(messages.size)
    var seq = 0
    var turn = 0
    var step = 0
    for (msg in messages) {
        when (msg.role) {
            HermesRole.USER -> {
                if (msg.text.isBlank()) continue
                turn++
                step = 0
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.User,
                    seq = seq,
                    key = "hermes:${msg.id}",
                    text = msg.text,
                    turn = turn,
                )
            }
            HermesRole.ASSISTANT -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Assistant,
                    seq = seq,
                    key = "hermes:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            HermesRole.REASONING -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Thinking,
                    seq = seq,
                    key = "hermes:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            HermesRole.TOOL -> {
                step++
                seq++
                val activityName = msg.toolName?.takeIf { it.isNotBlank() }
                    ?: msg.title?.takeIf { it.isNotBlank() }
                    ?: "tool"
                val args = if (activityName == "bash" && !msg.detail.isNullOrBlank()) {
                    buildJsonObject { put("command", msg.detail) }.toString()
                } else {
                    msg.detail.orEmpty()
                }
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Tool,
                    seq = seq,
                    key = "hermes:${msg.id}",
                    text = msg.title.orEmpty(),
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                    tool = ChatTranscript.ToolInfo(
                        callId = msg.id,
                        name = activityName,
                        arguments = args,
                    ),
                    toolStatus = when {
                        msg.running -> ChatTranscript.ToolStatus.RUNNING
                        msg.failed -> ChatTranscript.ToolStatus.FAILED
                        else -> ChatTranscript.ToolStatus.SUCCEEDED
                    },
                    toolResult = msg.text,
                    toolError = msg.failed,
                    toolErrorMessage = if (msg.failed) msg.text.lineSequence().firstOrNull().orEmpty().take(200) else "",
                )
            }
            HermesRole.ERROR, HermesRole.SYSTEM -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Notice,
                    seq = seq,
                    key = "hermes:${msg.id}",
                    text = msg.text,
                    turn = turn,
                    step = step,
                )
            }
        }
    }
    return out
}

private fun hermesHostSubtitle(entry: GatewayEntry): String = when (entry.kind) {
    ConnectionKind.HERMES -> when {
        entry.isHermesRelayTransport() -> "${entry.accountHostId.ifBlank { entry.url }} · Hermes 中继"
        entry.hermesMode == "ssh" -> "${entry.sshHost} · Hermes"
        else -> "${entry.hermesGatewayUrl} · Hermes"
    }
    ConnectionKind.ANTIGRAVITY -> "${entry.sshHost} · Antigravity"
    ConnectionKind.CODEX -> "${entry.sshHost} · Codex CLI"
    ConnectionKind.SSH -> "${entry.sshHost} · DSH"
    ConnectionKind.GATEWAY -> entry.url
    ConnectionKind.LOCAL -> if (entry.localDshPort > 0) "127.0.0.1:${entry.localDshPort} · 本机 DSH" else "本机自托管 DSH"
}
