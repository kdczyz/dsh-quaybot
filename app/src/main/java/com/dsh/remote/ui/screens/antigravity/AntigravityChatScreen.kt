package com.dsh.remote.ui.screens.antigravity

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
import com.dsh.remote.antigravity.AntigravityApproval
import com.dsh.remote.antigravity.AntigravityChatController
import com.dsh.remote.antigravity.AntigravityMessage
import com.dsh.remote.antigravity.AntigravityMode
import com.dsh.remote.antigravity.AntigravityRole
import com.dsh.remote.antigravity.AntigravitySessionSummary
import com.dsh.remote.antigravity.AntigravityTransportMode
import com.dsh.remote.antigravity.normalizeAntigravityCwd
import com.dsh.remote.antigravity.resolveAntigravitySelection
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteLatencyMetrics
import com.dsh.remote.gateway.isGatewayRemoteTransport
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Antigravity 桌面/远程（SSH）聊天页：
 * - 控制器由 [com.dsh.remote.ui.GatewayViewModel] 全局托管，退后台不断联并支持流体云一键授权/停止；
 * - 完整对齐 DSH 模块：置顶/重命名/分支/归档、排队删除、`/` 指令与 Workflows/Skills、右侧文件/终端/产物。
 */
@Composable
fun AntigravityChatScreen(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    controller: AntigravityChatController,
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
    LaunchedEffect(controller, showModelPicker.value) {
        if (showModelPicker.value) controller.refreshQuota()
    }
    val showModePicker = remember(entry.id) { mutableStateOf(false) }
    val rightSidebarTab = remember(entry.id) { mutableStateOf("trajectory") }
    val rightSubpage = remember(entry.id) { mutableStateOf(RemoteRightSubpage.NONE) }
    var showHostScreenSheet by remember(entry.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val favouriteModels = rememberPersistedFavouriteModels("favourite_models_antigravity")
    val rightSidebarNonce = remember(entry.id) { mutableStateOf(0) }
    val expandedGroups = remember(entry.id) { mutableStateMapOf<String, Boolean>() }
    val expandedTools = remember(entry.id) { mutableStateMapOf<String, Boolean>() }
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

    val uiPrefs = vm.uiPrefs
    val transcriptView = uiPrefs.transcriptView
    val collapseTiming = uiPrefs.collapseTiming
    val foldedReplies = uiPrefs.foldedReplies
    val dataSource = remember(controller) { AntigravityReplicaDataSource(controller) }
    val replicaMessages = remember(state.messages) { antigravityToReplicaMessages(state.messages) }
    val traceChatItems = remember(state.messages) { antigravityMessagesToTraceItems(state.messages) }
    val flowEntries = remember(traceChatItems, state.running, transcriptView, foldedReplies, collapseTiming) {
        DshChatModel.buildFlowEntries(
            items = traceChatItems,
            sessionRunning = state.running,
            transcriptView = transcriptView,
            foldedReplies = foldedReplies,
            collapseTiming = collapseTiming,
        )
    }
    val latestTurn = remember(flowEntries) { DshChatModel.latestFlowTurn(flowEntries) }
    var elapsedNow by remember(entry.id, state.activeSessionId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.running, state.runningStartedAtMs, entry.id, state.activeSessionId) {
        while (state.running) {
            elapsedNow = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val elapsedText: String? = if (state.running) {
        val start = state.runningStartedAtMs
        if (start != null && start > 0L) {
            DshChatModel.formatElapsed((elapsedNow - start).coerceAtLeast(1_000L))
        } else {
            "1秒"
        }
    } else null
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
                subtitle = antigravityHostSubtitle(host),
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
        state.sessions,
        state.activeSessionId,
        state.running,
        state.runningSessionIds,
        collapsedFolders.value,
        state.remoteHome,
    ) {
        buildAntigravityFolders(
            sessions = state.sessions,
            activeSessionId = state.activeSessionId,
            running = state.running,
            runningSessionIds = state.runningSessionIds,
            collapsed = collapsedFolders.value,
            home = state.remoteHome,
        )
    }

    val modelOptions = remember(state.models) {
        state.models.map { model ->
            LiveSession.ModelOption(
                provider = "antigravity",
                providerName = "Antigravity",
                modelId = model.id,
                modelName = model.name.ifBlank { model.id },
                description = model.description.ifBlank { model.id },
                badge = if (model.isDefault) "默认" else "",
                efforts = model.thinkingLevels.map { level ->
                    LiveSession.ReasoningEffort(
                        id = level.suffix,
                        name = level.displayName,
                    )
                },
                defaultEffort = model.defaultThinkingSuffix,
                quota = if (model.fiveHourRemainingPercent != null ||
                    model.weeklyRemainingPercent != null ||
                    model.fiveHourDisabled ||
                    model.weeklyDisabled
                ) {
                    LiveSession.ModelQuota(
                        fiveHourPercent = model.fiveHourRemainingPercent,
                        weeklyPercent = model.weeklyRemainingPercent,
                        fiveHourDisabled = model.fiveHourDisabled,
                        weeklyDisabled = model.weeklyDisabled,
                    )
                } else {
                    null
                },
            )
        }
    }
    val resolvedModelSelection = remember(
        state.models,
        state.currentModelId,
        state.currentThinkingSuffix,
    ) {
        resolveAntigravitySelection(
            models = state.models,
            rawModelId = state.currentModelId,
            preferredSuffix = state.currentThinkingSuffix,
        )
    }
    val currentBaseModelId = resolvedModelSelection?.modelId
        ?: state.currentModelId?.takeIf { it.isNotBlank() }
    val currentEffort = resolvedModelSelection?.thinkingSuffix
        ?: state.currentThinkingSuffix
    val currentModelSelection = currentBaseModelId?.let { id ->
        val option = modelOptions.firstOrNull { it.modelId == id }
        LiveSession.ModelSelection(
            provider = "antigravity",
            model = id,
            modelName = option?.modelName ?: id,
            reasoningEffort = currentEffort ?: option?.defaultEffort,
        )
    }
    val currentModelOption = modelOptions.firstOrNull { it.modelId == currentBaseModelId }
    val permissionOptions = remember(state.modes) {
        if (state.modes.isEmpty()) {
            listOf(
                LiveSession.PermissionOption(
                    value = "default",
                    name = "默认模式",
                    description = "关键操作前询问授权",
                ),
            )
        } else {
            state.modes.map { localizeAntigravityMode(it) }
        }
    }
    val currentPermissionValue = state.currentModeId?.takeIf { it.isNotBlank() }
        ?: permissionOptions.firstOrNull()?.value
        ?: "default"
    val currentModeName = permissionOptions.firstOrNull { it.value == currentPermissionValue }?.name
        ?: state.modes.firstOrNull { it.id == state.currentModeId }?.name
    val currentModeDescription = permissionOptions
        .firstOrNull { it.value == currentPermissionValue }
        ?.description
        ?.takeIf { it.isNotBlank() }
        ?: "处理代码、文件和资料，适合大多数任务"
    val heroWorkspaces = remember(state.sessions, state.remoteHome) {
        val seen = HashSet<String>()
        buildList {
            state.sessions
                .filter { !it.archived && it.cwd.isNotBlank() }
                .forEach { session ->
                    val path = normalizeAntigravityCwd(session.cwd, state.remoteHome).trimEnd('/')
                    if (path.isNotBlank() && seen.add(path)) {
                        add(path.substringAfterLast('/').ifBlank { path } to path)
                    }
                }
        }
    }

    val slashCommands = remember {
        listOf(
            LiveSession.SlashCommandOption("/new", "在当前工作区新建对话"),
            LiveSession.SlashCommandOption("/fork", "从当前对话创建分支"),
        )
    }
    val slashSkills = remember(state.skills) {
        state.skills.map { sk ->
            LiveSession.SkillOption(
                name = sk.name,
                description = sk.description,
            )
        }
    }

    val artifacts = remember(state.artifacts) {
        state.artifacts.mapIndexed { idx, a ->
            RemoteArtifactDisplay(
                id = "agy-art-$idx-${a.path}",
                name = a.name,
                path = a.path,
                subtitle = a.topicTitle.ifBlank { a.path },
                sizeBytes = a.sizeBytes,
            )
        }
    }

    val connecting = !state.connected && (state.connecting || state.reconnecting)
    val failed = !state.connected && !state.connecting && !state.reconnecting
    val bannerText = when {
        state.reconnecting -> state.status
        connecting -> state.status
        failed -> state.error ?: "连接失败，点击重试"
        state.loadingSession -> "正在加载会话…"
        state.connected && state.running -> "Antigravity 正在工作…"
        else -> null
    }

    val currentSessionCwd = state.sessions.firstOrNull { it.id == state.activeSessionId }?.cwd
        ?.takeIf { it.isNotBlank() }
        ?: state.activeCwd.orEmpty()
    val gatewayStatsFetch: suspend () -> Result<DeviceSystemStats> = remember(vm) {
        { vm.fetchGatewaySystemStats() }
    }
    val heroCwd = normalizeAntigravityCwd(
        currentSessionCwd.ifBlank { entry.antigravityCwd.ifBlank { state.remoteHome } },
        state.remoteHome,
    )
    val heroWorkspaceLabel = resolveWorkspaceDisplayLabel(heroCwd, heroWorkspaces)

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
                val hasUploadingOrError = attState.pendingAttachments.any {
                    it.status == AttachmentUploadStatus.UPLOADING || it.status == AttachmentUploadStatus.ERROR
                }
                val hasReady = attState.hasReadyAttachments()
                val canQueue = controller.state.transportMode != AntigravityTransportMode.ACP_FALLBACK
                if ((text.isNotBlank() || hasReady) && !hasUploadingOrError && (canQueue || !controller.state.running)) {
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
            override fun onRemoveQueuedItem(itemId: String) {
                controller.removeQueuedStep(itemId)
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
            override fun onCancel() = controller.cancel()
            override fun onPromptModeToggle() {}
            override fun onModelClick() {
                showModelPicker.value = true
            }
            override fun onPermissionClick() {
                if (controller.state.modes.isNotEmpty()) showModePicker.value = true
            }
            override fun onSelectPermission(preset: String) {
                if (controller.state.modes.any { it.id == preset }) {
                    controller.selectMode(preset)
                }
            }
            override fun onModeToggle() {}
            override fun onSelectMode(mode: ChatMode) {}
            override fun onNewSession() {
                accountPanelExpanded.value = false
                controller.newSession()
            }
            override fun onNewSessionInWorkspace(cwd: String, workspaceId: String) {
                accountPanelExpanded.value = false
                controller.newSession(cwdOverride = cwd)
            }
            override fun onBrowseHostDirectory(path: String?) {
                controller.browseHostDirectories(path)
            }
            override fun onCreateHostDirectory(parentPath: String, name: String) {
                controller.createHostDirectoryAndEnter(parentPath, name)
            }
            override fun onCreateWorkspace(path: String) {
                accountPanelExpanded.value = false
                controller.newSession(cwdOverride = path)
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
                    controller.connect(entryRef.value, preserveSession = true)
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
                controller.refreshArtifacts()
                rightSubpage.value = RemoteRightSubpage.ARTIFACTS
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
                        "远程屏幕需使用 QuayRemote 网关连接（acdRemote）",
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
        currentModelName = currentModelOption?.modelName
            ?: state.currentModelId?.takeIf { it.isNotBlank() }
            ?: "Antigravity 默认",
        permissionLabel = currentModeName ?: "默认模式",
        permissionValue = currentPermissionValue,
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
        traceTurns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
        traceSteps = traceChatItems.size,
        rightSidebarTab = rightSidebarTab.value,
        openRightSidebarNonce = rightSidebarNonce.value,
    )

    ChatReplicaScreen(
        state = uiState,
        actions = actions,
        dataSource = dataSource,
        reverseMessageLayout = true,
        leftSidebarSettingsContent = { onClose ->
            AntigravityConnectionSettings(
                entry = entry,
                connected = state.connected,
                connecting = state.connecting,
                status = state.status,
                transportMode = state.transportMode,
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
                hasMoreHistory = false,
                onLoadOlderHistory = {},
                turns = traceChatItems.count { it.kind == ChatTranscript.Kind.User },
                steps = traceChatItems.size,
                usageStats = null,
                hostHome = state.remoteHome,
                sessionCwd = currentSessionCwd,
                hostLabel = entry.name,
                hostRemoteUrl = entry.accountHostId.ifBlank { entry.url }.ifBlank { entry.sshHost },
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
                onRefreshArtifacts = { controller.refreshArtifacts() },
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
            val pendingCount = reversedApprovals.size
            val activeSessionKey = state.activeSessionId.orEmpty()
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

            val snapFirstKey = reversedApprovals.firstOrNull()?.let { "agy-approval:${it.stableId}" }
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
                        brand = AgentBrand.ANTIGRAVITY,
                        light = DshTheme.isLight,
                        subtitle = state.error ?: "连接远端 Antigravity 桌面失败，请重试",
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentModeName ?: "默认模式",
                        isError = true,
                        actionLabel = "重新连接",
                        onAction = { controller.connect(entry, preserveSession = true) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                connecting && flowEntries.isEmpty() && pendingCount == 0 -> {
                    AgentNewChatHero(
                        brand = AgentBrand.ANTIGRAVITY,
                        light = DshTheme.isLight,
                        subtitle = state.status.ifBlank { "正在连接 Antigravity 桌面…" },
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentModeName ?: "默认模式",
                        busy = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                flowEntries.isEmpty() && pendingCount == 0 -> {
                    AgentNewChatHero(
                        brand = AgentBrand.ANTIGRAVITY,
                        light = DshTheme.isLight,
                        subtitle = when {
                            state.loadingSession -> "正在加载会话记录…"
                            !state.error.isNullOrBlank() -> state.error
                            else -> currentModeDescription
                        },
                        workspaceLabel = heroWorkspaceLabel,
                        modeLabel = currentModeName ?: "默认模式",
                        busy = state.running || state.loadingSession,
                        workspacePath = heroCwd,
                        recentWorkspaces = heroWorkspaces,
                        onSelectWorkspace = { path -> controller.newSession(cwdOverride = path) },
                        onSelectMode = { showModePicker.value = true },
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
                            // 倒置列表：索引 0 贴底（最新审批卡 → 最新消息 → 历史消息）
                            itemsIndexed(
                                reversedApprovals,
                                key = { _, a -> "agy-approval:${a.stableId}" },
                            ) { _, approval ->
                                AntigravityNativeApprovalCard(
                                    approval = approval,
                                    light = DshTheme.isLight,
                                    onOption = { optionId -> controller.respondApproval(approval, optionId) },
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
                                        val isLatestTurn = item.turn > 0 && item.turn == latestTurn
                                        LaunchedEffect(item.key, item.closed, item.followedByFormalText, collapseTiming, transcriptView, isLatestTurn, state.running) {
                                            if (DshChatModel.TranscriptViewMode.shouldClearManualExpansionOnClose(
                                                    foldedReplies = foldedReplies,
                                                    collapseTiming = collapseTiming,
                                                    groupClosed = item.closed,
                                                    isLatestTurn = isLatestTurn,
                                                    running = state.running,
                                                    followedByFormalText = item.followedByFormalText,
                                                )
                                            ) {
                                                expandedGroups.remove(item.key)
                                            }
                                        }
                                        val defaultOpen = DshChatModel.TranscriptViewMode.processGroupDefaultExpanded(
                                            view = transcriptView,
                                            foldedReplies = foldedReplies,
                                            collapseTiming = collapseTiming,
                                            groupClosed = item.closed,
                                            isLatestTurn = isLatestTurn,
                                            running = state.running,
                                            memberCount = item.members.size,
                                        )
                                        val curExpanded = expandedGroups[item.key] ?: defaultOpen
                                        DshProcessGroupRow(
                                            group = item,
                                            expanded = curExpanded,
                                            onToggle = { expandedGroups[item.key] = !curExpanded },
                                            expandedTools = expandedTools,
                                            light = DshTheme.isLight,
                                            view = transcriptView,
                                            elapsedText = if (state.running && isLatestTurn) elapsedText else null,
                                            collapseToSummary = DshChatModel.TranscriptViewMode.collapsesToSummary(
                                                view = transcriptView,
                                                foldedReplies = foldedReplies,
                                                collapseTiming = collapseTiming,
                                                groupClosed = item.closed,
                                                isLatestTurn = isLatestTurn,
                                                running = state.running,
                                                expanded = curExpanded,
                                                followedByFormalText = item.followedByFormalText,
                                            ),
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
            defaultModel = null,
            favouriteIds = favouriteModels.value,
            promptMode = "queue",
            permission = currentPermissionValue,
            permissionCatalog = permissionOptions,
            permissionLabel = currentModeName ?: "默认模式",
            onSelectModel = { _, modelId, _ ->
                controller.selectModel(modelId)
                showModelPicker.value = false
            },
            onSelectEffort = { _, modelId, effort ->
                controller.selectModel(modelId, effort)
            },
            onToggleFavourite = { provider, modelId ->
                togglePersistedFavouriteModel(
                    context = context,
                    prefsKey = "favourite_models_antigravity",
                    state = favouriteModels,
                    provider = provider,
                    modelId = modelId,
                )
            },
            onSetPromptMode = {},
            onSetPermission = { modeId ->
                if (controller.state.modes.any { it.id == modeId }) {
                    controller.selectMode(modeId)
                }
                showModelPicker.value = false
            },
            onRefreshCatalog = { controller.refreshModels() },
            onDismiss = { showModelPicker.value = false },
        )
    }

    if (showModePicker.value) {
        AlertDialog(
            onDismissRequest = { showModePicker.value = false },
            containerColor = SurfaceWhite,
            title = { Text("执行模式", color = TextWhite, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    permissionOptions.forEach { mode ->
                        val selected = mode.value == currentPermissionValue
                        TextButton(
                            onClick = {
                                controller.selectMode(mode.value)
                                showModePicker.value = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = (if (selected) "● " else "○ ") + mode.name,
                                    color = if (selected) LinkBlue else TextWhite,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                if (mode.description.isNotBlank()) {
                                    Text(mode.description, color = TextGray, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModePicker.value = false }) {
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
private fun AntigravityConnectionSettings(
    entry: GatewayEntry,
    connected: Boolean,
    connecting: Boolean,
    status: String,
    transportMode: AntigravityTransportMode,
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
            Text("Antigravity 桌面连接", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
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
            text = endpointText + (if (entry.antigravityCwd.isNotBlank()) " · ${entry.antigravityCwd}" else ""),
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
                if (connected) append(" · ").append(transportMode.label)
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

@Composable
private fun AntigravityNativeApprovalCard(
    approval: AntigravityApproval,
    light: Boolean,
    onOption: (String?) -> Unit,
) {
    val actions = if (approval.options.isEmpty()) {
        listOf(AgentApprovalAction(id = "__cancel__", label = "取消", destructive = true))
    } else {
        val allow = approval.options.filterNot { it.kind.startsWith("reject", ignoreCase = true) }
        val reject = approval.options.filter { it.kind.startsWith("reject", ignoreCase = true) }
        val ordered = allow.sortedByDescending { it.kind.contains("once", ignoreCase = true) } + reject
        ordered.map { opt ->
            val isReject = opt.kind.startsWith("reject", ignoreCase = true)
            val isPrimary = !isReject && (opt.kind.contains("once", ignoreCase = true) || allow.size == 1)
            AgentApprovalAction(
                id = opt.optionId,
                label = localizeAntigravityPermissionOption(opt.kind, opt.name),
                primary = isPrimary,
                destructive = isReject,
            )
        }
    }
    AgentApprovalCard(
        title = approval.title,
        hint = "Antigravity 请求授权",
        detail = approval.detail,
        actions = actions,
        onAction = { id -> onOption(if (id == "__cancel__") null else id) },
        light = light,
        monospace = true,
    )
}

private fun localizeAntigravityPermissionOption(kind: String, rawName: String): String = when (kind.lowercase()) {
    "allow_once" -> "允许一次"
    "allow_always" -> "始终允许"
    "reject_once" -> "拒绝"
    "reject_always" -> "始终拒绝"
    else -> rawName.ifBlank { "确认" }
}

private fun localizeAntigravityMode(mode: AntigravityMode): LiveSession.PermissionOption {
    val key = mode.id.lowercase()
    val (zhName, zhDesc) = when {
        key == "default" || key == "ask" -> "默认模式" to (mode.description.ifBlank { "关键操作前询问授权" })
        key == "plan" -> "计划模式" to (mode.description.ifBlank { "先制定方案，不直接修改文件" })
        key == "auto" || key == "acceptedits" || key == "accept-edits" || key == "edit" ->
            "自动编辑" to (mode.description.ifBlank { "自动接受文件修改，命令仍受策略控制" })
        key == "yolo" || key == "bypasspermissions" || key == "bypass" || key == "full" ->
            "完全权限" to (mode.description.ifBlank { "自动放行全部工具调用" })
        key == "readonly" || key == "read-only" ->
            "只读访问" to (mode.description.ifBlank { "仅读取文件，不修改工作区" })
        else -> mode.name.ifBlank { mode.id } to mode.description
    }
    return LiveSession.PermissionOption(value = mode.id, name = zhName, description = zhDesc)
}

private class AntigravityReplicaDataSource(
    private val controller: AntigravityChatController,
) : ChatReplicaDataSource {
    override val messages = MutableStateFlow<List<ReplicaMessage>>(emptyList())
    override val streaming = MutableStateFlow(false)
    override suspend fun send(text: String) {
        controller.send(text)
    }
    override fun cancel() {
        controller.cancel()
    }
}

private fun antigravityToReplicaMessages(messages: List<AntigravityMessage>): List<ReplicaMessage> {
    val out = ArrayList<ReplicaMessage>(messages.size)
    for (msg in messages) {
        when (msg.role) {
            AntigravityRole.USER -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = true)
            AntigravityRole.ASSISTANT -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
            AntigravityRole.ERROR -> out += ReplicaMessage("⚠️ ${msg.text}", isUser = false)
            AntigravityRole.SYSTEM -> if (msg.text.isNotBlank()) out += ReplicaMessage(msg.text, isUser = false)
            AntigravityRole.REASONING, AntigravityRole.TOOL -> Unit
        }
    }
    return out
}

private fun antigravityMessagesToTraceItems(messages: List<AntigravityMessage>): List<ChatTranscript.ChatItem> {
    val out = ArrayList<ChatTranscript.ChatItem>(messages.size)
    var seq = 0
    var turn = 0
    var step = 0
    for (msg in messages) {
        when (msg.role) {
            AntigravityRole.USER -> {
                if (msg.text.isBlank() && msg.attachments.isEmpty()) continue
                turn++
                step = 0
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.User,
                    seq = seq,
                    key = "agy:${msg.id}",
                    text = msg.text,
                    turn = turn,
                    images = msg.attachments.count { it.isImage },
                    files = msg.attachments.count { !it.isImage },
                    attachments = msg.attachments,
                )
            }
            AntigravityRole.ASSISTANT -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Assistant,
                    seq = seq,
                    key = "agy:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            AntigravityRole.REASONING -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Thinking,
                    seq = seq,
                    key = "agy:${msg.id}",
                    text = msg.text,
                    streaming = msg.running,
                    turn = turn,
                    step = step,
                )
            }
            AntigravityRole.TOOL -> {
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
                    key = "agy:${msg.id}",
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
            AntigravityRole.ERROR, AntigravityRole.SYSTEM -> {
                if (msg.text.isBlank()) continue
                step++
                seq++
                out += ChatTranscript.ChatItem(
                    kind = ChatTranscript.Kind.Notice,
                    seq = seq,
                    key = "agy:${msg.id}",
                    text = msg.text,
                    turn = turn,
                    step = step,
                )
            }
        }
    }
    return out
}

internal fun buildAntigravityFolders(
    sessions: List<AntigravitySessionSummary>,
    activeSessionId: String?,
    running: Boolean,
    runningSessionIds: Set<String>,
    collapsed: Set<String>,
    home: String = "",
): List<ReplicaFolder> {
    fun normalizePath(path: String): String = normalizeAntigravityCwd(path, home)

    fun toSession(s: AntigravitySessionSummary, folderId: String): ReplicaSession {
        val active = s.id == activeSessionId
        val isRunning = (active && running) || s.id in runningSessionIds || s.runState.contains("RUNNING", true)
        return ReplicaSession(
            id = s.id,
            title = s.title.ifBlank { "未命名对话" },
            pinned = s.pinned,
            folder = folderId,
            archived = s.archived,
            cwd = s.cwd,
            endedAt = s.updatedAt,
            statusKind = if (isRunning) LiveSession.SessionStatusKind.RUNNING else LiveSession.SessionStatusKind.IDLE,
            waitingLabel = if (isRunning) "运行中" else null,
        )
    }

    val activeSessions = sessions.filterNot { it.archived }
    val pinnedSessions = activeSessions.filter { it.pinned }
    val unpinned = activeSessions.filterNot { it.pinned }
    val folders = mutableListOf<ReplicaFolder>()

    if (pinnedSessions.isNotEmpty()) {
        val fid = "pinned"
        folders += ReplicaFolder(
            id = fid,
            name = "已置顶",
            sessions = pinnedSessions.sortedByDescending { it.updatedAt }.map { toSession(it, fid) },
            expanded = fid !in collapsed,
            isSpecialGroup = true,
        )
    }

    val grouped = unpinned.groupBy { normalizePath(it.cwd).ifBlank { "" } }
    val baseNames = grouped.keys.filter { it.isNotBlank() }.associateWith { cwd ->
        cwd.substringAfterLast('/').ifBlank { cwd }
    }
    val baseNameCounts = baseNames.values.groupingBy { it }.eachCount()
    fun folderDisplayName(cwd: String): String {
        if (cwd.isBlank()) return "默认目录"
        val base = baseNames[cwd] ?: cwd.substringAfterLast('/').ifBlank { cwd }
        if ((baseNameCounts[base] ?: 0) <= 1) return base
        // 同名不同目录：带上父目录消歧；父目录也重名时退回完整路径。
        val parent = cwd.substringBeforeLast('/', "").substringAfterLast('/')
        val candidate = if (parent.isNotBlank()) "$parent/$base" else cwd
        val candidateCount = grouped.keys.filter { it.isNotBlank() }.count { key ->
            val p = key.substringBeforeLast('/', "").substringAfterLast('/')
            (if (p.isNotBlank()) "$p/${baseNames[key] ?: key.substringAfterLast('/')}" else key) == candidate
        }
        return if (candidateCount <= 1) candidate else cwd
    }
    val cwdFolders = grouped.map { (cwd, group) ->
        val folderId = "cwd:${cwd.ifBlank { "__default__" }}"
        val folderName = folderDisplayName(cwd)
        ReplicaFolder(
            id = folderId,
            name = folderName,
            sessions = group.sortedByDescending { it.updatedAt }.map { toSession(it, folderId) },
            expanded = folderId !in collapsed,
            cwd = cwd,
        )
    }.sortedWith(
        compareByDescending<ReplicaFolder> { f -> f.sessions.maxOfOrNull { it.endedAt } ?: Long.MIN_VALUE }
            .thenBy { it.name },
    )
    folders += cwdFolders

    val archived = sessions.filter { it.archived }
    if (archived.isNotEmpty()) {
        val fid = "archived"
        folders += ReplicaFolder(
            id = fid,
            name = "已归档",
            sessions = archived.sortedByDescending { it.updatedAt }.map { toSession(it, fid) },
            expanded = fid !in collapsed,
            isSpecialGroup = true,
        )
    }
    return folders
}

private fun antigravityHostSubtitle(entry: GatewayEntry): String = when (entry.kind) {
    ConnectionKind.HERMES -> when {
        entry.hermesMode.equals("relay", ignoreCase = true) || entry.isGatewayRemoteTransport() ->
            "${entry.accountHostId.ifBlank { entry.url }} · Hermes 中继"
        else -> "${entry.hermesGatewayUrl.ifBlank { entry.sshHost }} · Hermes"
    }
    ConnectionKind.ANTIGRAVITY -> if (entry.isGatewayRemoteTransport()) {
        "${entry.accountHostId.ifBlank { entry.url }} · Antigravity 网关"
    } else {
        "${entry.sshHost} · Antigravity 桌面"
    }
    ConnectionKind.CODEX -> if (entry.isGatewayRemoteTransport()) {
        "${entry.accountHostId.ifBlank { entry.url }} · Codex 网关"
    } else {
        "${entry.sshHost} · Codex 桌面"
    }
    ConnectionKind.SSH -> "${entry.sshHost} · DSH"
    ConnectionKind.GATEWAY -> entry.url
    ConnectionKind.LOCAL -> if (entry.localDshPort > 0) "127.0.0.1:${entry.localDshPort} · 本机 DSH" else "本机自托管 DSH"
}
