package com.dsh.remote.ui.screens.codex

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.codex.CodexApproval
import com.dsh.remote.codex.CodexChatController
import com.dsh.remote.codex.CodexMessage
import com.dsh.remote.codex.CodexProject
import com.dsh.remote.codex.CodexRole
import com.dsh.remote.codex.CodexThreadSummary
import com.dsh.remote.codex.CodexTransportMode
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteLatencyMetrics
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.gateway.normalizeWorkspaceCwd
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.ChatReplicaScreen
import com.dsh.remote.ui.screens.LocalSidebarMoving
import com.dsh.remote.ui.screens.chat.AgentApprovalAction
import com.dsh.remote.ui.screens.chat.AgentApprovalCard
import com.dsh.remote.ui.screens.chat.AgentBrand
import com.dsh.remote.ui.screens.chat.AgentNewChatHero
import com.dsh.remote.ui.screens.chat.AssistantReplyView
import com.dsh.remote.ui.screens.chat.AttachmentUploadStatus
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.ChatBottomThresholdDp
import com.dsh.remote.ui.screens.chat.ChatMode
import com.dsh.remote.ui.screens.chat.ChatReplicaActions
import com.dsh.remote.ui.screens.chat.ChatReplicaDataSource
import com.dsh.remote.ui.screens.chat.ChatReplicaUiState
import com.dsh.remote.ui.screens.chat.DshCardView
import com.dsh.remote.ui.screens.chat.DshChatModel
import com.dsh.remote.ui.screens.chat.DshNoticeRow
import com.dsh.remote.ui.screens.chat.DshProcessGroupRow
import com.dsh.remote.ui.screens.chat.DshTheme
import com.dsh.remote.ui.screens.chat.DeviceSystemStats
import com.dsh.remote.ui.screens.chat.HostScreenControlSheet
import com.dsh.remote.ui.screens.chat.HostScreenSidebarCardForVm
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.ModelSelectorSheet
import com.dsh.remote.ui.screens.chat.RemoteArtifactDisplay
import com.dsh.remote.ui.screens.chat.RemoteDesktopRightSidebar
import com.dsh.remote.ui.screens.chat.RemoteRightSubpage
import com.dsh.remote.ui.screens.chat.ReplicaAccount
import com.dsh.remote.ui.screens.chat.ReplicaFolder
import com.dsh.remote.ui.screens.chat.ReplicaMessage
import com.dsh.remote.ui.screens.chat.ReplicaSession
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import com.dsh.remote.ui.screens.chat.UserBubble
import com.dsh.remote.ui.screens.chat.chatContentTopPadding
import com.dsh.remote.ui.screens.chat.isInvertedListAtLatest
import com.dsh.remote.ui.screens.chat.latestRowKeyChanged
import com.dsh.remote.ui.screens.chat.rememberPersistedFavouriteModels
import com.dsh.remote.ui.screens.chat.rememberRemoteComposerAttachments
import com.dsh.remote.ui.screens.chat.resolveWorkspaceDisplayLabel
import com.dsh.remote.ui.screens.chat.scrollToLatest
import com.dsh.remote.ui.screens.chat.shouldSnapToLatest
import com.dsh.remote.ui.screens.chat.togglePersistedFavouriteModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Codex 桌面/远程（SSH）聊天页：
 * - 控制器由 [com.dsh.remote.ui.GatewayViewModel] 全局托管，退后台不断联并支持流体云一键审批/停止；
 * - 完整对齐 DSH 主连接模块：会话置顶/重命名/分支/归档、排队插话、`/` 指令与 Skills、右侧文件/终端/产物/用量。
 */
@Composable
fun CodexChatScreen(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    controller: CodexChatController,
    hosts: List<GatewayEntry>,
    onSwitchHost: (GatewayEntry) -> Unit,
    onAddHost: () -> Unit,
    onEditHost: (GatewayEntry) -> Unit,
    onTestHost: (GatewayEntry) -> Unit = {},
    onDisconnect: () -> Unit,
) {
    val state = controller.state
    val input = remember(entry.id) { mutableStateOf("") }
    val accountPanelExpanded = remember(entry.id) { mutableStateOf(false) }
    val collapsedFolders = remember(entry.id) { mutableStateOf(setOf<String>()) }
    val settingsOpen = remember(entry.id) { mutableStateOf(false) }
    val showModelPicker = remember(entry.id) { mutableStateOf(false) }
    val showPermissionPicker = remember(entry.id) { mutableStateOf(false) }
    val rightSidebarTab = remember(entry.id) { mutableStateOf("trajectory") }
    val rightSubpage = remember(entry.id) { mutableStateOf(RemoteRightSubpage.NONE) }
    var showHostScreenSheet by remember(entry.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val favouriteModels = rememberPersistedFavouriteModels("favourite_models_codex")
    val rightSidebarNonce = remember(entry.id) { mutableStateOf(0) }
    val attachmentHandle = rememberRemoteComposerAttachments(
        key = entry.id,
        uploadRemote = { fileName, bytes -> controller.uploadAttachment(fileName, bytes) },
    )
    val attachmentHandleRef = rememberUpdatedState(attachmentHandle)

    val hostsRef = rememberUpdatedState(hosts)
    val switchHostRef = rememberUpdatedState(onSwitchHost)
    val addHostRef = rememberUpdatedState(onAddHost)
    val editHostRef = rememberUpdatedState(onEditHost)
    val testHostRef = rememberUpdatedState(onTestHost)
    val disconnectRef = rememberUpdatedState(onDisconnect)
    val entryRef = rememberUpdatedState(entry)

    val dataSource = remember(controller) { CodexReplicaDataSource(controller) }
    val replicaMessages = remember(state.messages) { codexToReplicaMessages(state.messages) }
    val traceChatItems = remember(state.messages) { codexMessagesToTraceItems(state.messages) }
    val expandedGroups = remember(entry.id) { mutableStateMapOf<String, Boolean>() }
    val expandedTools = remember(entry.id) { mutableStateMapOf<String, Boolean>() }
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

    val accounts = remember(hosts, entry.id, state.connected, state.status, state.transportMode, vm.remoteGatewayOnline, vm.quayAccountSession) {
        hosts.map { host ->
            val current = host.id == entry.id || (host.accountHostId.isNotBlank() && host.accountHostId.equals(entry.accountHostId, ignoreCase = true))
            val remoteOnline = vm.isRemoteGatewayOnline(host)
            ReplicaAccount(
                name = host.name.ifBlank { host.sshHost.ifBlank { host.url.ifBlank { host.kind.name } } },
                subtitle = codexHostSubtitle(host),
                kind = host.kind,
                status = when {
                    current && state.connected -> state.transportMode.label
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

    val folders = remember(
        state.threads,
        state.projects,
        state.activeThreadId,
        state.running,
        state.runningThreadIds,
        state.pinnedThreadIds,
        collapsedFolders.value,
        state.remoteHome,
    ) {
        buildCodexFolders(
            threads = state.threads,
            projects = state.projects,
            activeThreadId = state.activeThreadId,
            running = state.running,
            runningThreadIds = state.runningThreadIds,
            pinnedThreadIds = state.pinnedThreadIds,
            collapsed = collapsedFolders.value,
            home = state.remoteHome,
        )
    }

    val modelOptions = remember(state.models) {
        state.models.map { model ->
            LiveSession.ModelOption(
                provider = "codex",
                providerName = "Codex",
                modelId = model.id,
                modelName = model.displayName.ifBlank { model.id },
                description = model.description,
                badge = if (model.isDefault) "默认" else "",
                efforts = model.efforts.map { effort ->
                    LiveSession.ReasoningEffort(
                        id = effort.id,
                        name = effort.id.replaceFirstChar { it.uppercase() },
                        description = effort.description,
                    )
                },
                defaultEffort = model.defaultEffort,
            )
        }
    }
    val effectiveModelId = state.model ?: state.defaultModelId
    val effectiveModelOption = modelOptions.firstOrNull { it.modelId == effectiveModelId }
    val currentModelSelection = effectiveModelId?.takeIf { it.isNotBlank() }?.let { id ->
        LiveSession.ModelSelection(
            provider = "codex",
            model = id,
            modelName = effectiveModelOption?.modelName ?: id,
            reasoningEffort = state.reasoningEffort ?: effectiveModelOption?.defaultEffort,
        )
    }
    val defaultModelSelection = state.defaultModelId?.let { id ->
        val option = modelOptions.firstOrNull { it.modelId == id }
        LiveSession.ModelSelection(
            provider = "codex",
            model = id,
            modelName = option?.modelName ?: id,
            reasoningEffort = option?.defaultEffort,
        )
    }

    val slashCommands = remember {
        listOf(
            LiveSession.SlashCommandOption("/compact", "压缩当前线程上下文"),
            LiveSession.SlashCommandOption("/fork", "从当前会话创建分支"),
            LiveSession.SlashCommandOption("/new", "在当前目录新建会话"),
        )
    }
    val slashSkills = remember(state.skills) {
        state.skills.map { sk ->
            LiveSession.SkillOption(
                name = sk.name,
                description = sk.description,
                path = sk.path.ifBlank { null },
            )
        }
    }

    val permissionOptions = remember { LiveSession.defaultPermissionOptions }
    val currentPermissionLabel = remember(state.permissionPreset) {
        LiveSession.localizePermissionOption(state.permissionPreset).name
    }
    val currentPermissionDescription = remember(state.permissionPreset) {
        LiveSession.localizePermissionOption(state.permissionPreset).description
    }
    val heroWorkspaces = remember(state.projects, state.threads) {
        val seen = HashSet<String>()
        buildList {
            state.projects.forEach { project ->
                val path = project.roots.firstOrNull()?.trim()?.trimEnd('/').orEmpty()
                if (path.isNotBlank() && seen.add(path)) {
                    val label = project.name.ifBlank { path.substringAfterLast('/').ifBlank { path } }
                    add(label to path)
                }
            }
            state.threads
                .filter { !it.archived && it.cwd.isNotBlank() }
                .forEach { thread ->
                    val path = thread.cwd.trim().trimEnd('/')
                    if (path.isNotBlank() && seen.add(path)) {
                        add(path.substringAfterLast('/').ifBlank { path } to path)
                    }
                }
        }
    }

    val connecting = !state.connected && (state.connecting || state.reconnecting)
    val failed = !state.connected && !state.connecting && !state.reconnecting
    val bannerText = when {
        state.reconnecting -> state.status
        connecting -> state.status
        failed -> state.error ?: "连接失败，点击重试"
        state.connected && state.running -> "Codex 正在工作…"
        else -> null
    }

    val artifacts = remember(state.diffArtifacts) {
        state.diffArtifacts.mapIndexed { idx, d ->
            RemoteArtifactDisplay(
                id = "codex-diff-$idx-${d.path}",
                name = d.path.substringAfterLast('/'),
                path = d.path,
                subtitle = d.path,
                previewText = d.diff,
            )
        }
    }

    val actions = remember(controller, entry.id) {
        object : ChatReplicaActions {
            override fun onMenuClick() {
                controller.refreshThreads()
            }
            override fun onInviteClick() {}
            override fun onAvatarClick() {}
            override fun onNameClick() {}
            override fun onInputChange(text: String) {
                input.value = text
            }
            override fun onSend(text: String) {
                val attState = attachmentHandleRef.value.state
                val hasUploadingOrError = attState.pendingAttachments.any {
                    it.status == AttachmentUploadStatus.UPLOADING || it.status == AttachmentUploadStatus.ERROR
                }
                val hasReady = attState.hasReadyAttachments()
                // 运行中也允许通过官方 turn/steer 排队/插话
                if ((text.isNotBlank() || hasReady) && !hasUploadingOrError) {
                    val attachments = attState.consumeReadyAttachments()
                    controller.send(text, attachments)
                    input.value = ""
                }
            }
            override fun onSendWithMode(text: String, modeOverride: String?) = onSend(text)
            override fun onExecuteSlashCommand(line: String) {
                controller.executeSlashCommand(line)
                input.value = ""
            }
            override fun onSlashMenuOpen() {
                controller.refreshSkills()
            }
            override fun onLoadOlderHistory() {
                controller.loadOlderHistory()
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
            override fun onCancel() = controller.interrupt()
            override fun onPromptModeToggle() {}
            override fun onModelClick() {
                showModelPicker.value = true
            }
            override fun onSelectPermission(preset: String) {
                controller.selectPermission(preset)
            }
            override fun onModeToggle() {}
            override fun onSelectMode(mode: ChatMode) {}
            override fun onNewSession() {
                accountPanelExpanded.value = false
                controller.newThread()
            }
            override fun onNewSessionInWorkspace(cwd: String, workspaceId: String) {
                accountPanelExpanded.value = false
                controller.newThread(cwdOverride = cwd)
            }
            override fun onBrowseHostDirectory(path: String?) {
                controller.browseHostDirectories(path)
            }
            override fun onCreateHostDirectory(parentPath: String, name: String) {
                controller.createHostDirectoryAndEnter(parentPath, name)
            }
            override fun onCreateWorkspace(path: String) {
                accountPanelExpanded.value = false
                controller.newThread(cwdOverride = path)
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
                controller.openThread(sessionId)
            }
            override fun onSessionPinToggle(sessionId: String) {
                controller.togglePinThread(sessionId)
            }
            override fun onSessionRename(sessionId: String, title: String) {
                controller.renameThread(sessionId, title)
            }
            override fun onSessionFork(sessionId: String) {
                controller.forkThread(sessionId)
            }
            override fun onSessionArchive(sessionId: String) {
                controller.archiveThread(sessionId)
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
                    controller.connect(entryRef.value, preserveSession = true)
                }
            }
            override fun onTopBarShowScreen() {
                if (vm.supportsHostScreenForActive()) {
                    showHostScreenSheet = true
                    vm.prepareHostScreenForViewing()
                } else {
                    Toast.makeText(
                        context,
                        "远程屏幕需使用 QuayRemote 网关连接（acdRemote）",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            override fun onTopBarOpenFiles() {
                controller.browseRemoteFiles(controller.state.activeCwd)
                rightSubpage.value = RemoteRightSubpage.FILES
                rightSidebarNonce.value++
            }
            override fun supportsTopBarRemoteTools(): Boolean = true
            override fun onTopBarOpenTerminal() {
                controller.openTerminal(controller.state.activeCwd)
                rightSubpage.value = RemoteRightSubpage.TERMINAL
                rightSidebarNonce.value++
            }
            override fun onTopBarOpenArtifacts() {
                rightSubpage.value = RemoteRightSubpage.ARTIFACTS
                rightSidebarNonce.value++
            }
            override fun onRightSidebarTabSelect(tab: String) {
                rightSidebarTab.value = tab
            }
            override fun onSelectAgentPreset(presetId: String) {}
            override fun onRefreshAgentPresets() {}
        }
    }

    val currentSessionCwd = state.threads.firstOrNull { it.id == state.activeThreadId }?.cwd
        ?.takeIf { it.isNotBlank() }
        ?: state.activeCwd.orEmpty()
    val gatewayStatsFetch: suspend () -> Result<DeviceSystemStats> = remember(vm) {
        { vm.fetchGatewaySystemStats() }
    }
    val heroCwd = currentSessionCwd.ifBlank { entry.codexCwd.trim() }
    val heroWorkspaceLabel = resolveWorkspaceDisplayLabel(heroCwd, heroWorkspaces)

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
        currentSessionId = state.activeThreadId.orEmpty(),
        folders = folders,
        currentModelName = effectiveModelOption?.modelName
            ?: effectiveModelId?.takeIf { it.isNotBlank() }
            ?: "Codex 默认",
        permissionLabel = currentPermissionLabel,
        permissionValue = state.permissionPreset,
        permissionOptions = permissionOptions,
        isRunning = state.running,
        queuedItems = state.queuedItems,
        todos = state.todos,
        slashCommands = slashCommands,
        slashSkills = slashSkills,
        connectionBannerText = bannerText,
        connectionBannerBusy = connecting,
        connectionBannerSuccess = state.connected && state.running,
        connectionBannerError = failed,
        leftSidebarSettingsOpen = settingsOpen.value,
        pendingAttachments = attachmentHandle.state.pendingAttachments,
        hostHome = state.remoteHome,
        sessionCwd = currentSessionCwd,
        hostDirectoryListing = state.hostDirectoryListing,
        hostDirectoryLoading = state.hostDirectoryLoading,
        hostDirectoryError = state.hostDirectoryError,
        traceChatItems = traceChatItems,
        traceEvents = emptyList(),
        traceHasMoreHistory = state.hasMoreHistory,
        traceTurns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
        traceSteps = traceChatItems.size,
        usageStats = state.usageStats,
        rightSidebarTab = rightSidebarTab.value,
        openRightSidebarNonce = rightSidebarNonce.value,
    )

    ChatReplicaScreen(
        state = uiState,
        actions = actions,
        dataSource = dataSource,
        reverseMessageLayout = true,
        leftSidebarSettingsContent = { onClose ->
            CodexConnectionSettings(
                entry = entry,
                connected = state.connected,
                connecting = state.connecting,
                status = state.status,
                transportMode = state.transportMode,
                daemonReused = state.daemonReused,
                transportNotice = state.transportNotice,
                latencyMetrics = state.latencyMetrics,
                error = state.error,
                version = state.version,
                onReconnect = { controller.connect(entry, preserveSession = true) },
                onTest = { testHostRef.value(entry) },
                onEdit = { onClose(); editHostRef.value(entry) },
                onDisconnect = { onClose(); disconnectRef.value() },
                onClose = onClose,
            )
        },
        rightSidebarContent = {
            RemoteDesktopRightSidebar(
                activeSubpage = rightSubpage.value,
                onSubpageChange = { rightSubpage.value = it },
                selectedTab = rightSidebarTab.value,
                onSelectTab = { rightSidebarTab.value = it },
                traceChatItems = traceChatItems,
                hasMoreHistory = state.hasMoreHistory,
                onLoadOlderHistory = { controller.loadOlderHistory() },
                turns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
                steps = traceChatItems.size,
                usageStats = state.usageStats,
                hostHome = state.remoteHome,
                sessionCwd = currentSessionCwd,
                hostLabel = entry.name,
                hostRemoteUrl = entry.accountHostId.ifBlank { entry.url }.ifBlank { entry.sshHost },
                speedText = state.usageStats?.speedText,
                cacheHitText = state.usageStats?.cacheHitText,
                totalText = state.usageStats?.totalText,
                activeContextWindow = state.usageStats?.contextWindowTokens?.takeIf { it > 0L },
                onFetchGatewaySystemStats = gatewayStatsFetch,
                remoteFiles = state.remoteFiles,
                remoteFilesLoading = state.remoteFilesLoading,
                remoteFilesError = state.remoteFilesError,
                onBrowseFiles = { p -> controller.browseRemoteFiles(p) },
                onReadFileBytes = { p -> controller.readRemoteFileBytes(p) },
                terminalOutput = state.terminalOutput,
                terminalRunning = state.terminalRunning,
                terminalError = state.terminalError,
                onOpenTerminal = { controller.openTerminal(currentSessionCwd) },
                onWriteTerminal = { t -> controller.writeTerminal(t) },
                onCloseTerminal = { controller.closeTerminal() },
                artifacts = artifacts,
                hostScreenSection = {
                    HostScreenSidebarCardForVm(
                        vm = vm,
                        hostKey = entry.id,
                        hostHome = state.remoteHome,
                        isUsageTabActive = rightSidebarTab.value == "usage",
                        onOpenHomeFiles = {
                            controller.browseRemoteFiles(currentSessionCwd)
                            rightSubpage.value = RemoteRightSubpage.FILES
                            rightSidebarNonce.value++
                        },
                    )
                },
            )
        },
        messageContent = { listState, bottomPadding ->
            val reversedFlowEntries = remember(flowEntries) { flowEntries.asReversed() }
            val reversedApprovals = remember(state.approvals) { state.approvals.asReversed() }
            val reversedQuestions = remember(state.questions) { state.questions.asReversed() }
            val pendingCount = reversedApprovals.size + reversedQuestions.size
            val activeSessionKey = state.activeThreadId.orEmpty()
            val density = LocalDensity.current
            val bottomThresholdPx = remember(density) { with(density) { ChatBottomThresholdDp.roundToPx() } }
            val sidebarMoving = LocalSidebarMoving.current
            var autoFollow by remember(activeSessionKey) { mutableStateOf(true) }
            var programmaticSnapUntilNs by remember(activeSessionKey) { mutableLongStateOf(0L) }

            // 对齐 DSH RemoteMessageList 倒置贴底守卫：同条流式吐字零滚动抢锁，上滑看历史绝不拽回
            LaunchedEffect(listState, activeSessionKey, bottomThresholdPx) {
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

            val snapFirstKey = reversedQuestions.firstOrNull()?.let { "codex-question:${it.requestId}" }
                ?: reversedApprovals.firstOrNull()?.let { "codex-approval:${it.requestId}" }
                ?: reversedFlowEntries.firstOrNull()?.key
            var prevSnapFirstKey by remember(activeSessionKey) { mutableStateOf<String?>(null) }
            var prevOwnSendEpoch by remember(activeSessionKey) { mutableLongStateOf(state.ownSendEpoch) }
            LaunchedEffect(activeSessionKey, snapFirstKey, state.ownSendEpoch) {
                val changed = latestRowKeyChanged(prevSnapFirstKey, snapFirstKey)
                val ownSend = state.ownSendEpoch != prevOwnSendEpoch
                prevSnapFirstKey = snapFirstKey
                prevOwnSendEpoch = state.ownSendEpoch
                if (shouldSnapToLatest(autoFollow, sidebarMoving.moving, changed || ownSend, ownSend)) {
                    programmaticSnapUntilNs = System.nanoTime() + 200L * 1_000_000L
                    scrollToLatest(listState, animate = false)
                }
            }

            when {
                failed && flowEntries.isEmpty() && pendingCount == 0 -> {
                    AgentNewChatHero(
                        brand = AgentBrand.CODEX,
                        light = DshTheme.isLight,
                        subtitle = state.error ?: "连接远端 Codex 桌面失败，请重试",
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentPermissionLabel,
                        isError = true,
                        actionLabel = "重新连接",
                        onAction = { controller.connect(entry, preserveSession = true) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                connecting && flowEntries.isEmpty() && pendingCount == 0 -> {
                    AgentNewChatHero(
                        brand = AgentBrand.CODEX,
                        light = DshTheme.isLight,
                        subtitle = state.status.ifBlank { "正在连接 Codex 桌面…" },
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentPermissionLabel,
                        busy = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                flowEntries.isEmpty() && pendingCount == 0 -> {
                    AgentNewChatHero(
                        brand = AgentBrand.CODEX,
                        light = DshTheme.isLight,
                        subtitle = state.error?.takeIf { it.isNotBlank() }
                            ?: currentPermissionDescription.ifBlank { "处理代码、文件和资料，适合大多数任务" },
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentPermissionLabel,
                        busy = state.running,
                        workspacePath = heroCwd,
                        recentWorkspaces = heroWorkspaces,
                        onSelectWorkspace = { path -> controller.newThread(cwdOverride = path) },
                        onSelectMode = { showPermissionPicker.value = true },
                        hostDirectoryListing = state.hostDirectoryListing,
                        hostDirectoryLoading = state.hostDirectoryLoading,
                        hostDirectoryError = state.hostDirectoryError,
                        onBrowseHostDirectory = { path -> controller.browseHostDirectories(path) },
                        onCreateHostDirectory = { parent, name -> controller.createHostDirectoryAndEnter(parent, name) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            reverseLayout = true,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            contentPadding = PaddingValues(
                                top = chatContentTopPadding(false),
                                bottom = bottomPadding.coerceAtLeast(96.dp),
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // 倒置列表：索引 0 贴底（最新提问/审批卡 → 最新消息 → 历史消息 → 顶部加载更早）
                            itemsIndexed(
                                reversedQuestions,
                                key = { _, q -> "codex-question:${q.requestId}" },
                            ) { _, qReq ->
                                DshCardView(
                                    card = qReq.card,
                                    onSubmit = { answers -> controller.respondQuestion(qReq, answers) },
                                    onAct = {},
                                    light = DshTheme.isLight,
                                )
                            }
                            itemsIndexed(
                                reversedApprovals,
                                key = { _, a -> "codex-approval:${a.requestId}" },
                            ) { _, approval ->
                                CodexNativeApprovalCard(
                                    approval = approval,
                                    light = DshTheme.isLight,
                                    onDecision = { decision -> controller.respondApproval(approval, decision) },
                                )
                            }
                            itemsIndexed(reversedFlowEntries, key = { _, e -> e.key }) { _, item ->
                                when (item) {
                                    is DshChatModel.FlowEntry.UserRow -> {
                                        UserBubble(
                                            text = item.item.text,
                                            light = DshTheme.isLight,
                                            images = item.item.images,
                                            files = item.item.files,
                                            attachments = item.item.attachments,
                                            loadAttachmentBytes = { att ->
                                                RemoteAttachmentHelper.loadInlineAttachmentBytes(att)
                                            },
                                        )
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
                            if (state.hasMoreHistory) {
                                item(key = "codex-load-older") {
                                    TextButton(
                                        onClick = { controller.loadOlderHistory() },
                                        enabled = !state.loadingOlderHistory,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = if (state.loadingOlderHistory) "正在加载更早记录…" else "加载更早历史记录",
                                            fontSize = 12.sp,
                                            color = LinkBlue,
                                        )
                                    }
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
                                    color = Color(0xFFDC2626),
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
            permission = state.permissionPreset,
            permissionCatalog = permissionOptions,
            permissionLabel = currentPermissionLabel,
            onSelectModel = { _, modelId, effort ->
                controller.selectModel(modelId, effort)
                showModelPicker.value = false
            },
            onToggleFavourite = { provider, modelId ->
                togglePersistedFavouriteModel(
                    context = context,
                    prefsKey = "favourite_models_codex",
                    state = favouriteModels,
                    provider = provider,
                    modelId = modelId,
                )
            },
            onSetPromptMode = {},
            onSetPermission = { preset ->
                controller.selectPermission(preset)
                showModelPicker.value = false
            },
            onRefreshCatalog = { controller.refreshModels() },
            onDismiss = { showModelPicker.value = false },
        )
    }

    if (showPermissionPicker.value) {
        AlertDialog(
            onDismissRequest = { showPermissionPicker.value = false },
            containerColor = SurfaceWhite,
            title = { Text("工作区权限", color = TextWhite, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    permissionOptions.forEach { option ->
                        val selected = option.value == state.permissionPreset
                        TextButton(
                            onClick = {
                                controller.selectPermission(option.value)
                                showPermissionPicker.value = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = (if (selected) "● " else "○ ") + option.name,
                                    color = if (selected) LinkBlue else TextWhite,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                if (option.description.isNotBlank()) {
                                    Text(
                                        text = option.description,
                                        color = TextGray,
                                        fontSize = 11.5.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPermissionPicker.value = false }) {
                    Text("关闭", color = LinkBlue)
                }
            },
        )
    }

    if (showHostScreenSheet) {
        HostScreenControlSheet(
            vm = vm,
            hostKey = entry.id,
            hostHome = state.remoteHome,
            onDismiss = { showHostScreenSheet = false },
        )
    }
}

@Composable
private fun CodexConnectionSettings(
    entry: GatewayEntry,
    connected: Boolean,
    connecting: Boolean,
    status: String,
    transportMode: CodexTransportMode,
    daemonReused: Boolean,
    transportNotice: String?,
    latencyMetrics: RemoteLatencyMetrics,
    error: String?,
    version: String?,
    onReconnect: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDisconnect: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Codex 桌面连接", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
            TextButton(onClick = onClose) {
                Text("返回", color = LinkBlue, fontSize = 13.sp)
            }
        }
        val endpointText = if (entry.isGatewayRemoteTransport()) {
            entry.accountHostId.ifBlank { entry.url }
        } else {
            entry.sshHost
        }
        Text(
            text = entry.name.ifBlank { endpointText },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = TextWhite,
        )
        Text(
            text = endpointText + (if (entry.codexCwd.isNotBlank()) " · ${entry.codexCwd}" else ""),
            fontSize = 12.sp,
            color = TextGray,
        )
        latencyMetrics.formatSummary()?.let { summary ->
            Text(
                text = "响应诊断：$summary",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = TextGray,
            )
        }
        Text(
            text = buildString {
                append(status)
                if (connected) {
                    append(" · ").append(transportMode.label)
                    if (daemonReused) append("（已挂载运行中桌面守护进程）")
                }
                version?.takeIf { it.isNotBlank() && connected }?.let { append("\n$it") }
            },
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = if (connected) LinkBlue else TextGray,
        )
        transportNotice?.takeIf { it.isNotBlank() }?.let { notice ->
            Text(text = notice, fontSize = 11.5.sp, lineHeight = 16.sp, color = TextGray)
        }
        error?.takeIf { it.isNotBlank() }?.let { err ->
            Text(text = err, fontSize = 12.sp, lineHeight = 17.sp, color = Color(0xFFDC2626))
        }
        Spacer(Modifier.height(2.dp))
        Button(
            onClick = onReconnect,
            enabled = !connecting,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (connected) "重新连接" else "连接", fontSize = 13.5.sp)
        }
        OutlinedButton(
            onClick = onTest,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("五腿连接诊断", fontSize = 13.5.sp, color = TextWhite)
        }
        OutlinedButton(
            onClick = onEdit,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("编辑连接", fontSize = 13.5.sp, color = TextWhite)
        }
        if (connected) {
            TextButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                Text("断开连接", fontSize = 13.5.sp, color = Color(0xFFDC2626))
            }
        }
    }
}

private class CodexReplicaDataSource(
    private val controller: CodexChatController,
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

private fun codexToReplicaMessages(messages: List<CodexMessage>): List<ReplicaMessage> {
    val out = ArrayList<ReplicaMessage>(messages.size)
    for (msg in messages) {
        when (msg.role) {
            CodexRole.USER -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = true)
            CodexRole.ASSISTANT -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
            CodexRole.REASONING, CodexRole.TOOL -> Unit
            CodexRole.ERROR -> out += ReplicaMessage("⚠️ ${msg.text}", isUser = false)
            CodexRole.SYSTEM -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
        }
    }
    return out
}

private fun codexMessagesToTraceItems(messages: List<CodexMessage>): List<ChatTranscript.ChatItem> {
    val out = ArrayList<ChatTranscript.ChatItem>(messages.size)
    var seq = 0
    var turn = 0
    var step = 0
    for (msg in messages) {
        when (msg.role) {
            CodexRole.USER -> {
                if (msg.text.isBlank() && msg.attachments.isEmpty()) continue
                turn++
                step = 0
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.User,
                    seq = seq,
                    key = "codex:${msg.id}",
                    text = msg.text,
                    turn = turn,
                    images = msg.attachments.count { it.isImage },
                    files = msg.attachments.count { !it.isImage },
                    attachments = msg.attachments,
                )
            }
            CodexRole.ASSISTANT -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Assistant,
                    seq = seq,
                    key = "codex:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            CodexRole.REASONING -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Thinking,
                    seq = seq,
                    key = "codex:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            CodexRole.TOOL -> {
                step++
                seq++
                val activityName = msg.toolName?.takeIf { it.isNotBlank() }
                    ?: msg.title?.takeIf { it.isNotBlank() }
                    ?: "tool"
                val toolArguments = if (activityName == "exec_command" && !msg.detail.isNullOrBlank()) {
                    buildJsonObject { put("command", msg.detail) }.toString()
                } else {
                    msg.detail.orEmpty()
                }
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Tool,
                    seq = seq,
                    key = "codex:${msg.id}",
                    text = msg.title.orEmpty(),
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                    tool = ChatTranscript.ToolInfo(
                        callId = msg.id,
                        name = activityName,
                        arguments = toolArguments,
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
            CodexRole.ERROR, CodexRole.SYSTEM -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Notice,
                    seq = seq,
                    key = "codex:${msg.id}",
                    text = msg.text,
                    turn = turn,
                    step = step,
                )
            }
        }
    }
    return out
}

internal fun buildCodexFolders(
    threads: List<CodexThreadSummary>,
    projects: List<CodexProject>,
    activeThreadId: String?,
    running: Boolean,
    runningThreadIds: Set<String>,
    pinnedThreadIds: Set<String>,
    collapsed: Set<String>,
    home: String = "",
): List<ReplicaFolder> {
    fun normalizePath(path: String): String = normalizeWorkspaceCwd(path, home)

    fun toSession(thread: CodexThreadSummary, folderId: String): ReplicaSession {
        val active = thread.id == activeThreadId
        val isRunning = (active && running) || thread.status == "active" || thread.id in runningThreadIds
        val pinned = thread.pinned || thread.id in pinnedThreadIds
        return ReplicaSession(
            id = thread.id,
            title = thread.preview.ifBlank { "未命名会话" },
            pinned = pinned,
            folder = folderId,
            archived = thread.archived,
            cwd = thread.cwd,
            endedAt = thread.updatedAt * 1000L,
            statusKind = when {
                isRunning -> LiveSession.SessionStatusKind.RUNNING
                thread.status == "systemError" -> LiveSession.SessionStatusKind.ERROR
                else -> LiveSession.SessionStatusKind.IDLE
            },
            waitingLabel = if (isRunning) "运行中" else null,
        )
    }

    val activeThreads = threads.filter { !it.archived }
    val pinnedThreads = activeThreads.filter { it.pinned || it.id in pinnedThreadIds }
    val unpinnedThreads = activeThreads.filterNot { it.pinned || it.id in pinnedThreadIds }
    val assigned = HashSet<String>()
    val folders = mutableListOf<ReplicaFolder>()

    if (pinnedThreads.isNotEmpty()) {
        val folderId = "pinned"
        folders += ReplicaFolder(
            id = folderId,
            name = "已置顶",
            sessions = pinnedThreads.sortedByDescending { it.updatedAt }.map { toSession(it, folderId) },
            expanded = folderId !in collapsed,
            isSpecialGroup = true,
        )
    }

    val workspaceFolders = mutableListOf<ReplicaFolder>()
    for (project in projects) {
        val roots = project.roots.map { normalizePath(it) }.filter { it.isNotEmpty() }
        val members = unpinnedThreads.filter { thread ->
            if (thread.id in assigned) return@filter false
            if (!thread.projectId.isNullOrBlank()) return@filter thread.projectId == project.id
            val cwd = normalizePath(thread.cwd)
            cwd.isNotEmpty() && roots.any { root -> cwd == root || cwd.startsWith("$root/") }
        }
        if (members.isEmpty()) continue
        members.forEach { assigned += it.id }
        val folderId = "project:${project.id}"
        workspaceFolders += ReplicaFolder(
            id = folderId,
            name = project.name.ifBlank { roots.firstOrNull()?.substringAfterLast('/') ?: "工作区" },
            sessions = members.sortedByDescending { it.updatedAt }.map { toSession(it, folderId) },
            expanded = folderId !in collapsed,
            cwd = roots.firstOrNull().orEmpty(),
        )
    }

    val remaining = unpinnedThreads.filter { it.id !in assigned }
    val grouped = remaining.groupBy { normalizePath(it.cwd).ifBlank { "" } }
    for ((cwd, group) in grouped) {
        val folderId = "cwd:${cwd.ifBlank { "__default__" }}"
        val folderName = when {
            cwd.isBlank() -> "默认目录"
            else -> cwd.substringAfterLast('/').ifBlank { cwd }
        }
        workspaceFolders += ReplicaFolder(
            id = folderId,
            name = folderName,
            sessions = group.sortedByDescending { it.updatedAt }.map { toSession(it, folderId) },
            expanded = folderId !in collapsed,
            cwd = cwd,
        )
    }

    val nameCounts = workspaceFolders.groupingBy { it.name }.eachCount()
    val disambiguated = workspaceFolders.map { folder ->
        if ((nameCounts[folder.name] ?: 0) <= 1 || folder.cwd.isBlank()) {
            folder
        } else {
            val parent = folder.cwd.substringBeforeLast('/', "").substringAfterLast('/')
            folder.copy(name = if (parent.isNotBlank()) "${folder.name} · $parent" else folder.name)
        }
    }
    val secondCounts = disambiguated.groupingBy { it.name }.eachCount()
    val finalFolders = disambiguated.map { folder ->
        if ((secondCounts[folder.name] ?: 0) > 1 && folder.cwd.isNotBlank()) {
            folder.copy(name = "${folder.name} · ${folder.cwd}")
        } else {
            folder
        }
    }.toMutableList()

    finalFolders.sortWith(
        compareByDescending<ReplicaFolder> { folder -> folder.sessions.maxOfOrNull { it.endedAt } ?: Long.MIN_VALUE }
            .thenBy { it.name },
    )
    folders += finalFolders

    val archivedThreads = threads.filter { it.archived }
    if (archivedThreads.isNotEmpty()) {
        val folderId = "archived"
        folders += ReplicaFolder(
            id = folderId,
            name = "已归档",
            sessions = archivedThreads.sortedByDescending { it.updatedAt }.map { toSession(it, folderId) },
            expanded = folderId !in collapsed,
            isSpecialGroup = true,
        )
    }
    return folders
}

private fun codexHostSubtitle(entry: GatewayEntry): String = when (entry.kind) {
    ConnectionKind.HERMES -> when {
        entry.hermesMode.equals("relay", ignoreCase = true) || entry.isGatewayRemoteTransport() ->
            "${entry.accountHostId.ifBlank { entry.url }} · Hermes 中继"
        else -> "${entry.hermesGatewayUrl.ifBlank { entry.sshHost }} · Hermes"
    }
    ConnectionKind.CODEX -> if (entry.isGatewayRemoteTransport()) {
        "${entry.accountHostId.ifBlank { entry.url }} · Codex 网关"
    } else {
        "${entry.sshHost} · Codex 桌面"
    }
    ConnectionKind.ANTIGRAVITY -> if (entry.isGatewayRemoteTransport()) {
        "${entry.accountHostId.ifBlank { entry.url }} · Antigravity 网关"
    } else {
        "${entry.sshHost} · Antigravity 桌面"
    }
    ConnectionKind.SSH -> "${entry.sshHost} · DSH"
    ConnectionKind.GATEWAY -> entry.url
    ConnectionKind.LOCAL -> if (entry.localDshPort > 0) "127.0.0.1:${entry.localDshPort} · 本机 DSH" else "本机自托管 DSH"
}

@Composable
private fun CodexNativeApprovalCard(
    approval: CodexApproval,
    light: Boolean,
    onDecision: (String) -> Unit,
) {
    val actions = listOf(
        AgentApprovalAction(id = "decline", label = "拒绝", destructive = true),
        AgentApprovalAction(id = "acceptForSession", label = "本会话允许"),
        AgentApprovalAction(id = "accept", label = "允许", primary = true),
    )
    AgentApprovalCard(
        title = approval.title,
        hint = "Codex 请求授权",
        detail = approval.detail,
        actions = actions,
        onAction = onDecision,
        light = light,
        monospace = approval.command != null || approval.permissionsJson != null,
        footnote = "允许后 Codex 会在远端主机执行该操作。",
    )
}
