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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.movableContentOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.ConnectionTester
import com.dsh.remote.gateway.detectConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY
import com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH
import com.dsh.remote.gateway.buildSshHost
import com.dsh.remote.gateway.extractFragmentPsk
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.gateway.isHermesRelayTransport
import com.dsh.remote.gateway.normalizeGatewayUrlAndToken
import com.dsh.remote.gateway.parseSshHostParts
import com.dsh.remote.quayremote.QuayRemoteModels
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.antigravity.AntigravityChatScreen
import com.dsh.remote.ui.screens.codex.CodexChatScreen
import com.dsh.remote.ui.screens.hermes.HermesChatScreen
import com.dsh.remote.ui.screens.chat.AgentBrandMark
import com.dsh.remote.ui.screens.chat.BgBlack
import com.dsh.remote.ui.screens.chat.toAgentBrand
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
import com.dsh.remote.ui.screens.chat.DshTheme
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
 * 网关注册表主界面（学 Hermes Desktop Settings → Gateways）：
 * 列表 + Add connection（SSH / Remote Gateway）+ Test 分腿报告 + 连接 + 删除。
 * SSH 对话框支持：密码认证 / 选择已导入密钥 / 导入新密钥（粘贴 PEM）。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun GatewayApp(
    vm: GatewayViewModel = viewModel(),
    startupSignal: Int = 0,
    onStartupReady: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // 启动画面只跟随真实启动时间：首屏可交互（已连接 / 空主机登录态 / 连接失败可重试）即通知退场。
    val currentOnStartupReady by rememberUpdatedState(onStartupReady)
    val startupReady = vm.activeLive != null ||
        vm.activeCodexEntry != null ||
        vm.activeAntigravityEntry != null ||
        vm.activeHermesEntry != null ||
        vm.registry.entries.isEmpty() ||
        vm.connectionBannerError
    LaunchedEffect(startupReady, startupSignal) {
        if (startupReady) currentOnStartupReady()
    }
    // 顶部悬浮 Bot 形象档位（无/小/中/大）：全局共享，面板改档即时生效并持久化
    val botAvatarSizeState = rememberBotAvatarSizeState()
    var showAddSsh by remember { mutableStateOf(false) }
    var showAddCodex by remember { mutableStateOf(false) }
    var showAddAntigravity by remember { mutableStateOf(false) }
    var showAddHermes by remember { mutableStateOf(false) }
    var showAddGateway by remember { mutableStateOf(false) }
    // 「添加主机」先行二级菜单：SSH 链接 / QuayRemote / 本机 DSH
    var showAddHostMenu by remember { mutableStateOf(false) }
    var showQuayRemote by remember { mutableStateOf(false) }
    var showLocalDshSetup by remember { mutableStateOf(false) }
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
    var addPrefill by remember { mutableStateOf<AddDevicePrefill?>(null) }
    var showKeyManager by remember { mutableStateOf(false) }
    // 设置页与账号面板的展开状态跨越「加载中 ↔ 已连接」两个界面分支共享：
    // 加载期间点开的页面在连接完成后必须原地保留。
    var showSettings by remember { mutableStateOf(false) }
    var accountPanelExpanded by remember { mutableStateOf(false) }
    // 左右侧栏是否展开也提升到宿主层：即使主界面在加载分支切换时被重新挂载，也保持用户刚打开的页面。
    var leftSidebarOpen by remember { mutableStateOf(false) }
    var rightSidebarOpen by remember { mutableStateOf(false) }
    // 顶栏三点菜单里的「文件」：提升到宿主层，actions 长命闭包与已连接分支 overlay 都能访问。
    var topBarHomeFilesOpen by remember { mutableStateOf(false) }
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
                    onOpenKeyManager = { showKeyManager = true },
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
        CameraTakePictureContract(),
    ) { ok ->
        val u = cameraOutputUri
        cameraOutputUri = null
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
    val launchCameraCapture = {
        if (!context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) {
            vm.showNotice("当前设备没有可用的相机")
        } else {
            runCatching {
                val u = vm.createCameraOutputUri()
                cameraOutputUri = u
                takeCameraPhotoLauncher.launch(u)
            }.onFailure { e ->
                cameraOutputUri = null
                vm.showNotice(
                    when (e) {
                        is android.content.ActivityNotFoundException -> "未找到可用的相机应用"
                        is SecurityException -> "需要相机权限才能拍照"
                        else -> "打开相机失败：${e.message ?: e.javaClass.simpleName}"
                    },
                )
            }
        }
    }
    val cameraPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            vm.showNotice("未授予相机权限，请在系统设置中允许使用相机")
        }
    }
    val launchCamera = {
        val cameraGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.CAMERA,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (cameraGranted) {
            launchCameraCapture()
        } else {
            cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }

    // 编辑对话框（预填原值，保存时按 id 更新）
    editingEntry?.let { e ->
        when (e.kind) {
            ConnectionKind.SSH -> EditSshDialog(vm, e) { editingEntry = null }
            ConnectionKind.LOCAL -> EditLocalDshDialog(
                vm = vm,
                entry = e,
                onOpenSetup = {
                    editingEntry = null
                    showLocalDshSetup = true
                },
                onDismiss = { editingEntry = null },
            )
            ConnectionKind.GATEWAY -> EditGatewayDialog(vm, e) { editingEntry = null }
            ConnectionKind.CODEX -> EditCodexDialog(vm, e) { editingEntry = null }
            ConnectionKind.ANTIGRAVITY -> EditAntigravityDialog(vm, e, onOpenKeyManager = { showKeyManager = true }) { editingEntry = null }
            ConnectionKind.HERMES -> EditHermesDialog(vm, e, onOpenKeyManager = { showKeyManager = true }) { editingEntry = null }
        }
        return
    }

    // 添加连接 / 密钥管理对话框放这里（在聊天分支前面），
    // 这样复刻界面的“添加连接”在聊天页也能弹出来；旧 ChatScreen 留着当 fallback
    if (showAddSsh) AddDeviceDialog(vm, initialKind = ConnectionKind.SSH, onOpenKeyManager = { showKeyManager = true }) { showAddSsh = false }
    if (showAddCodex) AddDeviceDialog(vm, initialKind = ConnectionKind.CODEX, onOpenKeyManager = { showKeyManager = true }) { showAddCodex = false }
    if (showAddAntigravity) AntigravityDeviceDialog(vm, editing = null, onOpenKeyManager = { showKeyManager = true }) { showAddAntigravity = false }
    if (showAddHermes) HermesDeviceDialog(vm, editing = null, onOpenKeyManager = { showKeyManager = true }) { showAddHermes = false }
    if (showAddGateway) AddDeviceDialog(vm, initialKind = ConnectionKind.GATEWAY, onOpenKeyManager = { showKeyManager = true }) { showAddGateway = false }
    if (showAddHostMenu) {
        AddHostMenu(
            onSsh = {
                showAddHostMenu = false
                showAddSsh = true
            },
            onCodex = {
                showAddHostMenu = false
                showAddCodex = true
            },
            onAntigravity = {
                showAddHostMenu = false
                showAddAntigravity = true
            },
            onHermes = {
                showAddHostMenu = false
                showAddHermes = true
            },
            onGateway = {
                showAddHostMenu = false
                showAddGateway = true
            },
            onQuayRemote = {
                showAddHostMenu = false
                showQuayRemote = true
            },
            onLocalDsh = {
                showAddHostMenu = false
                showLocalDshSetup = true
            },
            onDismiss = { showAddHostMenu = false },
        )
    }
    if (showLocalDshSetup) {
        LocalDshSetupDialog(
            vm = vm,
            onDismiss = { showLocalDshSetup = false },
            onBound = { showLocalDshSetup = false },
        )
    }
    vm.pinMismatchPrompt?.let { mismatch ->
        AlertDialog(
            onDismissRequest = { vm.dismissPinMismatchPrompt() },
            title = { Text("设备身份指纹已变化") },
            text = {
                Text(
                    buildString {
                        append("目标设备：${mismatch.entry.name.ifBlank { mismatch.deviceId }}\n")
                        append("设备 ID：${mismatch.deviceId}\n")
                        if (mismatch.pinnedFingerprint.isNotBlank()) {
                            append("原固定指纹：${mismatch.pinnedFingerprint.take(16)}\n")
                        }
                        if (mismatch.remoteFingerprint.isNotBlank()) {
                            append("当前远端指纹：${mismatch.remoteFingerprint.take(16)}\n")
                        }
                        append("\n常见于宿主机重装插件、重置身份或旧版密钥轮换。若确认是本人设备，可信任新指纹并重连。")
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmTrustNewFingerprint() }) {
                    Text("信任新指纹并重连")
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissPinMismatchPrompt() }) {
                    Text("取消")
                }
            },
        )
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
                if (!vm.connectRemoteHost(host, ticket)) {
                    val deviceUrl = com.dsh.remote.quayremote.QuayRemoteModels.buildDeviceUrl(
                        vm.getQuayBaseUrl(), host,
                    )
                    editingEntry = GatewayEntry(
                        id = java.util.UUID.randomUUID().toString(),
                        kind = ConnectionKind.HERMES,
                        name = host.displayName.ifBlank { host.hostId },
                        url = host.entryUrl.ifBlank { host.publicUrl }.ifBlank { deviceUrl },
                        accountHostId = host.hostId,
                        remoteTransport = REMOTE_TRANSPORT_GATEWAY,
                        hermesMode = "relay",
                        hermesScreenHostId = host.hostId,
                    )
                    android.widget.Toast.makeText(
                        context,
                        "请补全 Hermes 账号密码以连接：${host.displayName}",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    val label = host.agentLabel.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    android.widget.Toast.makeText(
                        context,
                        "正在免密连接：${host.displayName}$label",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
    addPrefill?.let { prefill ->
        AddDeviceDialog(
            vm,
            initialKind = prefill.kind,
            prefill = prefill,
            onOpenKeyManager = { showKeyManager = true },
        ) { addPrefill = null }
    }
    if (showKeyManager) KeyManagerDialog(vm) { showKeyManager = false }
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

    val visibleHosts = vm.visibleConnectionHosts()
    val handleSelectConnectionHost: (GatewayEntry) -> Unit = { target ->
        if (target.kind == ConnectionKind.HERMES &&
            target.isHermesRelayTransport() &&
            (target.hermesUsername.isBlank() || target.hermesPassword.isBlank())
        ) {
            editingEntry = if (target.id.startsWith("remote:")) {
                target.copy(id = java.util.UUID.randomUUID().toString())
            } else {
                target
            }
            android.widget.Toast.makeText(
                toastContext,
                "请补全 Hermes 账号密码以连接：${target.name}",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        } else {
            vm.switchHost(target)
        }
    }
    val handleEditConnectionHost: (GatewayEntry) -> Unit = { target ->
        editingEntry = if (target.id.startsWith("remote:")) {
            target.copy(id = java.util.UUID.randomUUID().toString())
        } else {
            target
        }
    }

    val activeCodex = vm.activeCodexEntry
    val activeCodexCtrl = vm.activeCodexController
    if (activeCodex != null && activeCodexCtrl != null) {
        CodexChatScreen(
            vm = vm,
            entry = activeCodex,
            controller = activeCodexCtrl,
            hosts = visibleHosts,
            onSwitchHost = handleSelectConnectionHost,
            onAddHost = { showAddHostMenu = true },
            onEditHost = handleEditConnectionHost,
            onTestHost = { target -> vm.runTest(target) },
            onDisconnect = { vm.disconnectAndReturn() },
        )
        return
    }

    val activeAntigravity = vm.activeAntigravityEntry
    val activeAntigravityCtrl = vm.activeAntigravityController
    if (activeAntigravity != null && activeAntigravityCtrl != null) {
        AntigravityChatScreen(
            vm = vm,
            entry = activeAntigravity,
            controller = activeAntigravityCtrl,
            hosts = visibleHosts,
            onSwitchHost = handleSelectConnectionHost,
            onAddHost = { showAddHostMenu = true },
            onEditHost = handleEditConnectionHost,
            onTestHost = { target -> vm.runTest(target) },
            onDisconnect = { vm.disconnectAndReturn() },
        )
        return
    }

    val activeHermes = vm.activeHermesEntry
    if (activeHermes != null) {
        HermesChatScreen(
            vm = vm,
            entry = activeHermes,
            hosts = visibleHosts,
            onSwitchHost = handleSelectConnectionHost,
            onAddHost = { showAddHostMenu = true },
            onEditHost = handleEditConnectionHost,
            onDisconnect = { vm.disconnectAndReturn() },
        )
        return
    }

    val currentLive = vm.activeLive
    if (currentLive != null) {
        val live = currentLive
        val scope = rememberCoroutineScope()
        // 官方交互卡片（提问 / 计划审查 / 审批 / 行动卡）：比一对接 DSH 的 session/projections
        val cards by live.cardsFlow.collectAsState()
        val todos by live.todosFlow.collectAsState()
        val goal by live.goalFlow.collectAsState()
        val planMode by live.planModeFlow.collectAsState()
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
        val activeLiveEntry = vm.registry.find(live.entryId)
        val activeLiveAccountHostId = activeLiveEntry?.accountHostId.orEmpty()
        val selectedAccount = visibleHosts.indexOfFirst {
            it.id == live.entryId ||
                (it.accountHostId.isNotBlank() && it.accountHostId.equals(activeLiveAccountHostId, ignoreCase = true))
        }.coerceAtLeast(0)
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
        // 📌 置顶 / 各工作区（Quay、DS Bot、bot、dsh-bot、默认工作区） / 未分组 / 📦 已归档；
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
        // 未连接设备显示「在线」/「离线」；当前已连接设备显示实际连接方式（「同域网连接」/「中继连接」）。
        val accounts = remember(visibleHosts, liveStatus, vm.remoteGatewayOnline, vm.quayAccountSession, vm.activeRouteLabel, activeLiveAccountHostId) {
            val connectedNow = liveStatus.startsWith("ready", ignoreCase = true)
            visibleHosts.map { e ->
                val online = vm.isRemoteGatewayOnline(e)
                val isCurrentConnected = connectedNow && (
                    e.id == live.entryId ||
                        (e.accountHostId.isNotBlank() && e.accountHostId.equals(activeLiveAccountHostId, ignoreCase = true))
                    )
                ReplicaAccount(
                    name = e.name,
                    subtitle = when (e.kind) {
                        ConnectionKind.SSH -> e.sshHost
                        ConnectionKind.CODEX -> if (e.isGatewayRemoteTransport()) {
                            "${e.accountHostId.ifBlank { e.url }} · Codex 网关"
                        } else {
                            "${e.sshHost} · Codex CLI"
                        }
                        ConnectionKind.ANTIGRAVITY -> if (e.isGatewayRemoteTransport()) {
                            "${e.accountHostId.ifBlank { e.url }} · Antigravity 网关"
                        } else {
                            "${e.sshHost} · Antigravity"
                        }
                        ConnectionKind.HERMES -> when {
                            e.isHermesRelayTransport() -> "${e.accountHostId.ifBlank { e.url }} · Hermes 中继"
                            e.hermesMode == "ssh" -> "${e.sshHost} · Hermes"
                            else -> "${e.hermesGatewayUrl} · Hermes"
                        }
                        ConnectionKind.LOCAL -> if (e.localDshPort > 0) "127.0.0.1:${e.localDshPort} · 本机自托管" else "本机自托管 DSH"
                        ConnectionKind.GATEWAY -> e.url
                    },
                    kind = e.kind,
                    status = when {
                        isCurrentConnected && e.kind == ConnectionKind.GATEWAY && e.accountHostId.isNotBlank() -> vm.activeConnectionModeLabel()
                        isCurrentConnected -> "已连接"
                        online -> "在线"
                        else -> "离线"
                    },
                    online = online || isCurrentConnected,
                )
            }
        }
        val dataSource = remember(live) { GatewayChatReplicaDataSource(live, scope) }
        val latestSummaries by rememberUpdatedState(summaries)
        val latestWorkspaceState by rememberUpdatedState(workspaceState)
        // actions 是稳定闭包；BOT 模式快照要读最新值，避免主屏幕信息停留在旧对象
        val latestBotModeState by rememberUpdatedState(botModeState)
        val latestVisibleHosts by rememberUpdatedState(visibleHosts)
        val latestSelectHost by rememberUpdatedState(handleSelectConnectionHost)
        val latestEditHost by rememberUpdatedState(handleEditConnectionHost)
        val latestActiveHostId by rememberUpdatedState(activeLiveAccountHostId)
        // 稳定 actions 实例，避免流式输出或重绘导致 ChatReplicaScreen 无谓整屏重组
        val actions = remember(live, vm) {
            val reloadSessions: () -> Unit = { scope.launch { delay(1200); sessionsVersion++ } }
            object : ChatReplicaActions {
                override fun onMenuClick() {}
                override fun onInviteClick() {}
                override fun onTopBarOpenFiles() {
                    topBarHomeFilesOpen = true
                }
                override fun onTopBarShowScreen() {
                    val info = vm.hostScreenInfo ?: latestBotModeState?.hostScreen
                    if (info?.enabled != true) {
                        vm.setHostScreenEnabled(true)
                        vm.refreshHostScreenState()
                    }
                    com.dsh.remote.ui.screens.chat.HostScreenPipController.openInApp()
                    vm.openHostScreenWs()
                    vm.setHostScreenStreamPaused(false)
                    if (vm.hostScreenStreamState.takenOver) vm.releaseHostScreen()
                }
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
                    accountPanelExpanded = false
                    val entry = latestVisibleHosts.getOrNull(index) ?: return
                    val isSameActive = entry.id == live.entryId ||
                        (entry.accountHostId.isNotBlank() && entry.accountHostId.equals(latestActiveHostId, ignoreCase = true))
                    if (isSameActive && vm.activeLive != null) return
                    latestSelectHost(entry)
                }
                override fun onAccountEdit(index: Int) {
                    accountPanelExpanded = false
                    latestVisibleHosts.getOrNull(index)?.let { latestEditHost(it) }
                }
                override fun onAccountLogin() {
                    accountPanelExpanded = false
                    showQuayRemote = true
                }
                override fun onAccountSignOut() { vm.signOutQuayAccount() }
                override fun onAddConnection() {
                    accountPanelExpanded = false
                    showAddHostMenu = true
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
                        showAddHostMenu = true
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
            goal = goal,
            planMode = planMode,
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
        // 兼容旧的右栏内文件入口；顶栏菜单打开时写入同一个布尔，overlay 用 OR 合并展示。
        var hostHomeFilesOpen by remember(live.entryId) { mutableStateOf(false) }
        val homeFilesOverlayOpen = hostHomeFilesOpen || topBarHomeFilesOpen
        // 标准模式远程文件同样挂在右侧侧栏内；侧栏收起 / 切到 BOT 模式 / 换主机时退出文件页。
        LaunchedEffect(selectedMode, rightSidebarOpen, live.entryId) {
            if (selectedMode != ChatMode.HARNESS || !rightSidebarOpen) {
                hostHomeFilesOpen = false
                topBarHomeFilesOpen = false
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
                    if (sidebarMotion.moving) {
                        androidx.compose.runtime.snapshotFlow { sidebarMotion.moving }.first { !it }
                    }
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
                        targetState = homeFilesOverlayOpen,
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
                                onBack = {
                                    hostHomeFilesOpen = false
                                    topBarHomeFilesOpen = false
                                },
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
                                        cursorPosFlow = vm.hostScreenCursorPos,
                                        cursorShapeFlow = vm.hostScreenCursorShape,
                                        statsFlow = vm.hostScreenStats,
                                        hostKey = live.entryId,
                                        hostHome = live.hostHome,
                                        isUsageTabActive = vm.rightSidebarTab == "usage",
                                        streamRequested = vm.hostScreenStreamRequested,
                                        toggleBusy = vm.hostScreenToggleBusy,
                                        actionError = vm.hostScreenActionError,
                                        onToggleEnabled = { en -> vm.setHostScreenEnabled(en) },
                                        onRefreshState = { vm.refreshHostScreenState() },
                                        onOpenStream = { vm.requestOpenHostScreen() },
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
    val selectedIdx = visibleHosts.indexOfFirst { it.name == vm.activeEntryName }.coerceAtLeast(0)
    val offlineAccounts = remember(visibleHosts, vm.remoteGatewayOnline, vm.quayAccountSession) {
        visibleHosts.map { e ->
            val online = vm.isRemoteGatewayOnline(e)
            ReplicaAccount(
                name = e.name,
                subtitle = when (e.kind) {
                    ConnectionKind.SSH -> e.sshHost
                    ConnectionKind.CODEX -> if (e.isGatewayRemoteTransport()) {
                        "${e.accountHostId.ifBlank { e.url }} · Codex 网关"
                    } else {
                        "${e.sshHost} · Codex CLI"
                    }
                    ConnectionKind.ANTIGRAVITY -> if (e.isGatewayRemoteTransport()) {
                        "${e.accountHostId.ifBlank { e.url }} · Antigravity 网关"
                    } else {
                        "${e.sshHost} · Antigravity"
                    }
                    ConnectionKind.HERMES -> when {
                        e.isHermesRelayTransport() -> "${e.accountHostId.ifBlank { e.url }} · Hermes 中继"
                        e.hermesMode == "ssh" -> "${e.sshHost} · Hermes"
                        else -> "${e.hermesGatewayUrl} · Hermes"
                    }
                    ConnectionKind.LOCAL -> if (e.localDshPort > 0) "127.0.0.1:${e.localDshPort} · 本机自托管" else "本机自托管 DSH"
                    ConnectionKind.GATEWAY -> e.url
                },
                kind = e.kind,
                status = if (online) "在线" else "离线",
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
    val latestOfflineVisibleHosts by rememberUpdatedState(visibleHosts)
    val latestOfflineSelectHost by rememberUpdatedState(handleSelectConnectionHost)
    val latestOfflineEditHost by rememberUpdatedState(handleEditConnectionHost)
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
            override fun onAccountToggle() {
                accountPanelExpanded = !accountPanelExpanded
                if (accountPanelExpanded) vm.refreshRemoteGatewayStatus()
            }
            override fun onAccountCollapse() { accountPanelExpanded = false }
            override fun onAccountSelect(index: Int) {
                accountPanelExpanded = false
                latestOfflineVisibleHosts.getOrNull(index)?.let { latestOfflineSelectHost(it) }
            }
            override fun onAccountEdit(index: Int) {
                accountPanelExpanded = false
                latestOfflineVisibleHosts.getOrNull(index)?.let { latestOfflineEditHost(it) }
            }
            override fun onAccountLogin() {
                accountPanelExpanded = false
                showQuayRemote = true
            }
            override fun onAccountSignOut() { vm.signOutQuayAccount() }
            override fun onAddConnection() {
                accountPanelExpanded = false
                showAddHostMenu = true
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
                else if (vm.registry.entries.isEmpty()) showAddHostMenu = true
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
        connectionBannerText = vm.connectionBannerText ?: if (visibleHosts.isEmpty()) {
            if (vm.quayAccountSession.isLoggedIn) "暂无已启动的 remote 节点" else "请先添加主机"
        } else null,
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
                        vm.registry.entries.isEmpty() -> ({ showAddHostMenu = true })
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

/** 二级菜单 / 扫码链接得到的预填内容，直接落进「添加设备」表单。 */
private data class AddDevicePrefill(
    val kind: ConnectionKind,
    val name: String = "",
    val sshHost: String = "",
    val gatewayUrl: String = "",
    val gatewayToken: String = "",
    val connectPassword: String = "",
    val e2ePsk: String = "",
    /** 扫码得到的是自托管 connect 链接，需要弹出密码输入框让用户确认/修改密码 */
    val needsPasswordEntry: Boolean = false,
)

/**
 * 重新设计的统一「添加设备」弹窗：
 * - SSH 隧道：用户名、主机地址（可选端口）、密码或私钥认证 + 可选高级配置
 * - Gateway 直连：支持直接输入含 `?token=` 的完整链接（如 https://dsh.xxx:8443/?token=...）自动识别连接，或 URL 与 Token 分开填写
 * - 任一模式中粘贴另一格式的连接串均自动识别切换并拆分回填
 */
@Composable
private fun AddDeviceDialog(
    vm: GatewayViewModel,
    initialKind: ConnectionKind = ConnectionKind.SSH,
    /** 扫码 / 二级菜单带来的预填内容；非空时按其中的类型直接落表。 */
    prefill: AddDevicePrefill? = null,
    onOpenKeyManager: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (prefillUser, prefillHost, prefillPort) = remember(prefill) {
        parseSshHostParts(prefill?.sshHost.orEmpty())
    }
    var mode by remember(prefill, initialKind) { mutableStateOf(prefill?.kind ?: initialKind) }
    var name by remember(prefill) { mutableStateOf(prefill?.name.orEmpty()) }

    // SSH 表单状态
    var sshUser by remember(prefill) { mutableStateOf(prefillUser) }
    var sshHost by remember(prefill) { mutableStateOf(prefillHost) }
    var sshPort by remember(prefill) { mutableStateOf(prefillPort) }
    var useKeyAuth by remember { mutableStateOf(false) }
    var sshPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf("") }
    var showInlineKeyImport by remember { mutableStateOf(false) }
    var inlineKeyName by remember { mutableStateOf("") }
    var inlineKeyPem by remember { mutableStateOf("") }
    var inlineKeyMsg by remember { mutableStateOf("") }
    var keyRefresh by remember { mutableStateOf(0) }
    val keys = remember(keyRefresh, useKeyAuth) { vm.listSshKeys() }
    var showSshAdvanced by remember { mutableStateOf(false) }
    var dshPath by remember { mutableStateOf("") }
    var remotePort by remember { mutableStateOf("0") }
    var localPort by remember { mutableStateOf("0") }
    var adopt by remember { mutableStateOf(false) }
    var codexPath by remember { mutableStateOf("") }
    var codexCwd by remember { mutableStateOf("") }
    var codexPort by remember { mutableStateOf("0") }
    var codexEnv by remember { mutableStateOf("") }
    var codexUseGateway by remember { mutableStateOf(vm.quayAccountSession.isLoggedIn) }
    var codexAccountHostId by remember { mutableStateOf("") }
    var codexGatewayUrl by remember { mutableStateOf("") }
    var codexGatewayPassword by remember { mutableStateOf("") }
    var codexGatewayPsk by remember { mutableStateOf("") }
    var codexAllowInsecureTls by remember { mutableStateOf(false) }

    // Gateway 表单状态
    var gatewayUrl by remember(prefill) { mutableStateOf(prefill?.gatewayUrl.orEmpty()) }
    var gatewayToken by remember(prefill) { mutableStateOf(prefill?.gatewayToken.orEmpty()) }
    var connectPassword by remember(prefill) { mutableStateOf(prefill?.connectPassword.orEmpty()) }
    var e2ePsk by remember(prefill) { mutableStateOf(prefill?.e2ePsk.orEmpty()) }
    var isConnectMode by remember(prefill) {
        mutableStateOf(prefill?.needsPasswordEntry == true || !prefill?.connectPassword.isNullOrBlank())
    }
    var showConnectPassword by remember { mutableStateOf(false) }

    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)

    val (parsedGatewayUrl, parsedGatewayToken) = remember(gatewayUrl, gatewayToken) {
        normalizeGatewayUrlAndToken(gatewayUrl, gatewayToken)
    }
    val effectiveE2ePsk = remember(gatewayUrl, e2ePsk) {
        e2ePsk.trim().ifBlank { com.dsh.remote.gateway.extractFragmentPsk(gatewayUrl) }
    }
    val urlHasEmbeddedToken = remember(gatewayUrl) {
        gatewayUrl.contains("token=", ignoreCase = true)
    }
    val composedSshHost = remember(sshUser, sshHost, sshPort) {
        buildSshHost(sshUser, sshHost, sshPort)
    }

    val canSubmit = when (mode) {
        ConnectionKind.SSH -> composedSshHost.isNotBlank() && (sshHost.isNotBlank() || sshUser.contains('@'))
        ConnectionKind.HERMES -> false
        ConnectionKind.CODEX -> if (codexUseGateway) {
            codexAccountHostId.isNotBlank() ||
                (normalizeGatewayUrlAndToken(codexGatewayUrl).first.isNotBlank() &&
                    (codexGatewayPassword.isNotBlank() || codexGatewayPsk.isNotBlank() || extractFragmentPsk(codexGatewayUrl).isNotBlank()))
        } else {
            composedSshHost.isNotBlank() && (sshHost.isNotBlank() || sshUser.contains('@'))
        }
        ConnectionKind.ANTIGRAVITY -> false
        // 有连接密码或 E2EE #k= 密钥时不需要 token
        ConnectionKind.GATEWAY -> parsedGatewayUrl.isNotBlank() && (
            effectiveE2ePsk.isNotBlank() ||
                connectPassword.isNotBlank() ||
                parsedGatewayToken.isNotBlank() ||
                gatewayUrl.contains("token=", ignoreCase = true)
            )
        ConnectionKind.LOCAL -> true
    }

    StyledDeviceDialogCard(
        title = "添加设备",
        subtitle = "支持 SSH 隧道托管连接与 Gateway 远程直连",
        onDismiss = onDismiss,
    ) {
        // 顶部连接类型切换胶囊
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ModeTabButton(
                    selected = mode == ConnectionKind.SSH,
                    label = "SSH 隧道",
                    icon = Icons.Filled.Computer,
                    modifier = Modifier.weight(1f),
                    onClick = { mode = ConnectionKind.SSH },
                )
                ModeTabButton(
                    selected = mode == ConnectionKind.CODEX,
                    label = "Codex",
                    icon = Icons.Filled.PlayArrow,
                    modifier = Modifier.weight(1f),
                    onClick = { mode = ConnectionKind.CODEX },
                )
                ModeTabButton(
                    selected = mode == ConnectionKind.GATEWAY,
                    label = "Gateway 直连",
                    icon = Icons.Filled.Public,
                    modifier = Modifier.weight(1f),
                    onClick = { mode = ConnectionKind.GATEWAY },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称（可选）") },
            placeholder = { Text(if (mode == ConnectionKind.SSH) "例如：我的主力电脑" else "例如：云端 Gateway") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))

        if (mode == ConnectionKind.CODEX) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeTabButton(codexUseGateway, "QuayRemote 网关", Icons.Filled.Public, Modifier.weight(1f)) {
                        codexUseGateway = true
                    }
                    ModeTabButton(!codexUseGateway, "SSH 隧道", Icons.Filled.Computer, Modifier.weight(1f)) {
                        codexUseGateway = false
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (mode == ConnectionKind.CODEX && codexUseGateway) {
            AgentGatewayConfigSection(
                vm = vm,
                accountHostId = codexAccountHostId,
                onAccountHostIdChange = { codexAccountHostId = it },
                gatewayUrl = codexGatewayUrl,
                onGatewayUrlChange = { codexGatewayUrl = it },
                connectPassword = codexGatewayPassword,
                onConnectPasswordChange = { codexGatewayPassword = it },
                e2ePsk = codexGatewayPsk,
                onE2ePskChange = { codexGatewayPsk = it },
                allowInsecureTls = codexAllowInsecureTls,
                onAllowInsecureTlsChange = { codexAllowInsecureTls = it },
                expectedAgentType = "codex",
                onAutoName = { suggested -> if (name.isBlank()) name = suggested },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexCwd,
                onValueChange = { codexCwd = it },
                label = { Text("默认工作目录（可选，留空用宿主机 HOME）") },
                placeholder = { Text("例如：/home/ubuntu/project 或 C:\\Users\\dev") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (mode == ConnectionKind.SSH || mode == ConnectionKind.CODEX) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = sshUser,
                    onValueChange = { raw ->
                        val trimmed = raw.trim()
                        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) || trimmed.contains("?token=")) {
                            gatewayUrl = trimmed
                            mode = ConnectionKind.GATEWAY
                        } else if (trimmed.contains('@')) {
                            val (u, h, p) = parseSshHostParts(trimmed)
                            sshUser = u
                            if (h.isNotBlank()) sshHost = h
                            if (p.isNotBlank()) sshPort = p
                        } else {
                            sshUser = raw
                        }
                    },
                    label = { Text("用户名") },
                    placeholder = { Text("ubuntu / root") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("端口") },
                    placeholder = { Text("22") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.75f),
                )
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = sshHost,
                onValueChange = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) || trimmed.contains("?token=")) {
                        gatewayUrl = trimmed
                        mode = ConnectionKind.GATEWAY
                    } else if (trimmed.contains('@') || (trimmed.startsWith("ssh://", true) && trimmed.length > 6)) {
                        val (u, h, p) = parseSshHostParts(trimmed)
                        if (u.isNotBlank() && sshUser.isBlank()) sshUser = u
                        sshHost = h
                        if (p.isNotBlank()) sshPort = p
                    } else {
                        sshHost = raw
                    }
                },
                label = { Text("主机地址") },
                placeholder = { Text("192.168.1.173 或 example.com") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))

            Text("登录凭证", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = TextGray)
            Spacer(Modifier.height(6.dp))

            // 密码 / 密钥 切换胶囊
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ModeTabButton(
                        selected = !useKeyAuth,
                        label = "密码认证",
                        icon = Icons.Filled.Lock,
                        modifier = Modifier.weight(1f),
                        onClick = { useKeyAuth = false },
                    )
                    ModeTabButton(
                        selected = useKeyAuth,
                        label = "密钥认证",
                        icon = Icons.Filled.Key,
                        modifier = Modifier.weight(1f),
                        onClick = { useKeyAuth = true },
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (!useKeyAuth) {
                OutlinedTextField(
                    value = sshPassword,
                    onValueChange = { sshPassword = it },
                    label = { Text("SSH 密码") },
                    placeholder = { Text("输入登录密码（将加密保存）") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                tint = TextGray,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (keys.isEmpty()) "暂无已导入私钥" else "选择私钥（留空将自动匹配全部密钥）",
                                fontSize = 12.5.sp,
                                color = TextGray,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (showInlineKeyImport) "收起导入" else "+ 导入私钥",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = LinkBlue,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showInlineKeyImport = !showInlineKeyImport }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (keys.isNotEmpty()) {
                            keys.forEach { k ->
                                val isSel = selectedKey == k
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                                    border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { selectedKey = if (isSel) "" else k },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    ) {
                                        Icon(Icons.Filled.Key, contentDescription = null, tint = if (isSel) LinkBlue else TextGray, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(k, fontSize = 13.sp, color = if (isSel) LinkBlue else TextWhite, modifier = Modifier.weight(1f))
                                        if (isSel) {
                                            Icon(Icons.Filled.Check, contentDescription = "已选中", tint = LinkBlue, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                        if (showInlineKeyImport) {
                            OutlinedTextField(
                                value = inlineKeyName,
                                onValueChange = { inlineKeyName = it },
                                label = { Text("密钥名称（如 id_ed25519）") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = inlineKeyPem,
                                onValueChange = { inlineKeyPem = it },
                                label = { Text("粘贴 PEM / OpenSSH 私钥内容") },
                                minLines = 3,
                                maxLines = 5,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = inlineKeyName.isNotBlank() && inlineKeyPem.isNotBlank(),
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = {
                                        val kn = inlineKeyName.trim()
                                        val ok = vm.importSshKey(kn, inlineKeyPem)
                                        if (ok) {
                                            selectedKey = kn
                                            inlineKeyName = ""
                                            inlineKeyPem = ""
                                            inlineKeyMsg = "已导入并选中 $kn"
                                            showInlineKeyImport = false
                                            keyRefresh++
                                        } else {
                                            inlineKeyMsg = "私钥格式无效，请检查 PEM 内容"
                                        }
                                    },
                                ) { Text("导入并使用", fontSize = 12.5.sp, color = Color.White) }
                                TextButton(onClick = onOpenKeyManager) {
                                    Text("密钥管理器", fontSize = 12.5.sp, color = LinkBlue)
                                }
                            }
                            if (inlineKeyMsg.isNotEmpty()) {
                                Text(inlineKeyMsg, fontSize = 11.5.sp, color = if (inlineKeyMsg.startsWith("已导入")) Color(0xFF10B981) else Color(0xFFDC2626))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 高级选项折叠区
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showSshAdvanced = !showSshAdvanced },
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (mode == ConnectionKind.CODEX) "高级选项（codex 路径 / 工作目录 / 端口）"
                            else "高级选项（接管已有网关 / dsh 路径 / 端口）",
                            fontSize = 12.5.sp,
                            color = TextGray,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (showSshAdvanced) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (showSshAdvanced) {
                        Spacer(Modifier.height(10.dp))
                        if (mode == ConnectionKind.SSH) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = adopt,
                                    onCheckedChange = { adopt = it },
                                    colors = CheckboxDefaults.colors(checkedColor = LinkBlue),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text("接管已有实例", fontSize = 13.sp, color = TextWhite)
                                    Text(
                                        "远端已有网关时直接复用，不重启以保护正在运行的会话",
                                        fontSize = 11.5.sp,
                                        color = TextGray,
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = dshPath,
                                onValueChange = { dshPath = it },
                                label = { Text("远端 dsh 路径（留空自动探测）") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = remotePort,
                                    onValueChange = { remotePort = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("远端端口(0=自动)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = inputColors,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = localPort,
                                    onValueChange = { localPort = it.filter { ch -> ch.isDigit() } },
                                    label = { Text("本地端口(0=自动)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = inputColors,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = codexPath,
                                onValueChange = { codexPath = it },
                                label = { Text("远端 codex 路径（留空自动探测）") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = codexCwd,
                                onValueChange = { codexCwd = it },
                                label = { Text("工作目录（留空用远端默认目录）") },
                                placeholder = { Text("例如：/home/ubuntu/project") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = codexPort,
                                onValueChange = { codexPort = it.filter { ch -> ch.isDigit() } },
                                label = { Text("app-server 端口（0=自动）") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = codexEnv,
                                onValueChange = { codexEnv = it },
                                label = { Text("环境变量（每行 KEY=VALUE）") },
                                placeholder = { Text("MEAPI_API_KEY=sk-...\nhttps_proxy=http://127.0.0.1:7890") },
                                minLines = 2,
                                maxLines = 5,
                                shape = RoundedCornerShape(12.dp),
                                colors = inputColors,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        } else {
            // Gateway 直连模式
            OutlinedTextField(
                value = gatewayUrl,
                onValueChange = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.startsWith("ssh://", true) ||
                        (!trimmed.startsWith("http://", true) &&
                            !trimmed.startsWith("https://", true) &&
                            trimmed.contains('@') &&
                            !trimmed.contains('?'))
                    ) {
                        val (u, h, p) = parseSshHostParts(trimmed)
                        sshUser = u
                        sshHost = h
                        sshPort = p
                        mode = ConnectionKind.SSH
                    } else if (trimmed.contains("/__dsh/connect")) {
                        com.dsh.remote.gateway.parseConnectLink(trimmed)?.let { (rootUrl, pw) ->
                            gatewayUrl = rootUrl
                            if (pw.isNotBlank()) connectPassword = pw
                            gatewayToken = ""
                            isConnectMode = true
                        } ?: run { gatewayUrl = raw }
                    } else {
                        gatewayUrl = raw
                    }
                },
                label = { Text(if (isConnectMode) "远程隧道地址（已自动填入）" else "网关地址 / 完整启动链接") },
                placeholder = { Text("https://<隧道域名>/__dsh/connect") },
                minLines = 2,
                maxLines = 4,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            // 扫码得到无 Token 密码连接模式时隐藏「启动 Token」输入框，避免误以为内容未填全
            if (!isConnectMode) {
                OutlinedTextField(
                    value = gatewayToken,
                    onValueChange = { gatewayToken = it },
                    label = {
                        Text(
                            if (urlHasEmbeddedToken && gatewayToken.isBlank()) "启动 Token（已从链接自动提取，可选覆盖）"
                            else "启动 Token（仅直连旧网关时填写）",
                        )
                    },
                    placeholder = { Text("使用远程隧道密码连接时无需填写") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(10.dp))
            }

            // 自托管连接密码：与启动 Token 二选一。填了密码就走 E2EE v2 零知识口令绑定。
            OutlinedTextField(
                value = connectPassword,
                onValueChange = { connectPassword = it },
                label = { Text(if (isConnectMode) "连接密码（必填，输入插件中设定的密码）" else "连接密码（推荐，无需 Token）") },
                placeholder = { Text("输入你在远程模块中设定的连接密码") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                visualTransformation = if (showConnectPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showConnectPassword = !showConnectPassword }) {
                        Icon(
                            if (showConnectPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showConnectPassword) "隐藏密码" else "显示密码",
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (urlHasEmbeddedToken) Color(0xFF10B981).copy(alpha = 0.12f) else ChipBg,
                border = BorderStroke(
                    1.dp,
                    if (urlHasEmbeddedToken) Color(0xFF10B981).copy(alpha = 0.4f) else BorderLight,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (urlHasEmbeddedToken && parsedGatewayToken.isNotBlank()) {
                        Text(
                            text = "✓ 已自动识别启动链接，点击即可连接",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF10B981),
                        )
                        Text(
                            text = "网关地址：$parsedGatewayUrl",
                            fontSize = 11.5.sp,
                            color = TextGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Token：${parsedGatewayToken.take(8)}…（将随加密凭证持久复用）",
                            fontSize = 11.5.sp,
                            color = TextGray,
                        )
                    } else {
                        Text(
                            text = "支持直接粘贴 dsh web 输出的完整启动 URL，或将地址与 Token 分开填写；兑换后的会话凭证会自动加密保存。",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = TextGray,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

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
                enabled = canSubmit,
                onClick = {
                    val hadActive = vm.activeLive != null || vm.activeCodexEntry != null
                    val entry = when (mode) {
                        ConnectionKind.SSH -> vm.addSsh(
                            name = name,
                            sshHost = composedSshHost,
                            dshPath = dshPath,
                            remotePort = remotePort.toIntOrNull() ?: 0,
                            localPort = localPort.toIntOrNull() ?: 0,
                            password = if (!useKeyAuth) sshPassword else "",
                            keyName = if (useKeyAuth) selectedKey else "",
                            adopt = adopt,
                        )
                        ConnectionKind.CODEX -> vm.addCodex(
                            name = name,
                            sshHost = composedSshHost,
                            codexPath = codexPath,
                            codexCwd = codexCwd,
                            codexPort = codexPort.toIntOrNull() ?: 0,
                            codexEnv = codexEnv,
                            password = if (!useKeyAuth) sshPassword else "",
                            keyName = if (useKeyAuth) selectedKey else "",
                            remoteTransport = if (codexUseGateway) REMOTE_TRANSPORT_GATEWAY else REMOTE_TRANSPORT_SSH,
                            url = codexGatewayUrl,
                            accountHostId = codexAccountHostId,
                            connectPassword = codexGatewayPassword,
                            e2ePsk = codexGatewayPsk,
                            allowInsecureTls = codexAllowInsecureTls,
                        )
                        else -> vm.addGateway(name, gatewayUrl, gatewayToken, connectPassword, effectiveE2ePsk)
                    }
                    onDismiss()
                    val currentId = vm.activeLive?.entryId ?: vm.activeCodexEntry?.id
                    if (hadActive && currentId != entry.id) {
                        vm.switchHost(entry)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = LinkBlue,
                    disabledContainerColor = LinkBlue.copy(alpha = 0.35f),
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1.4f).height(46.dp),
            ) {
                Text("添加并连接", color = Color.White, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** 编辑 SSH 连接：拆分为用户名 / 主机地址 / 端口 / 密码或密钥，保存按 id 更新。 */
@Composable
private fun EditSshDialog(vm: GatewayViewModel, entry: GatewayEntry, onDismiss: () -> Unit) {
    val (initUser, initHost, initPort) = remember(entry.sshHost) { parseSshHostParts(entry.sshHost) }
    var name by remember { mutableStateOf(entry.name) }
    var sshUser by remember { mutableStateOf(initUser) }
    var sshHost by remember { mutableStateOf(initHost) }
    var sshPort by remember { mutableStateOf(initPort) }
    var useKeyAuth by remember { mutableStateOf(entry.keyName.isNotBlank() && entry.password.isBlank()) }
    var password by remember { mutableStateOf(entry.password) }
    var showPassword by remember { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf(entry.keyName) }
    var dshPath by remember { mutableStateOf(entry.dshPath) }
    var remotePort by remember { mutableStateOf(entry.remotePort.toString()) }
    var localPort by remember { mutableStateOf(entry.localPort.toString()) }
    var adopt by remember { mutableStateOf(entry.adopt) }
    var showAdvanced by remember { mutableStateOf(false) }
    val keys = remember(useKeyAuth) { vm.listSshKeys() }

    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)
    val composedHost = remember(sshUser, sshHost, sshPort) { buildSshHost(sshUser, sshHost, sshPort) }

    StyledDeviceDialogCard(
        title = "编辑 SSH 设备",
        subtitle = "修改用户名、主机地址、密码或私钥配置",
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = sshUser,
                onValueChange = { sshUser = it },
                label = { Text("用户名") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.weight(1.4f),
            )
            OutlinedTextField(
                value = sshPort,
                onValueChange = { sshPort = it.filter { ch -> ch.isDigit() }.take(5) },
                label = { Text("端口") },
                placeholder = { Text("22") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(0.75f),
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = sshHost,
            onValueChange = { sshHost = it },
            label = { Text("主机地址") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeTabButton(!useKeyAuth, "密码认证", Icons.Filled.Lock, Modifier.weight(1f)) { useKeyAuth = false }
                ModeTabButton(useKeyAuth, "密钥认证", Icons.Filled.Key, Modifier.weight(1f)) { useKeyAuth = true }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!useKeyAuth) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("SSH 密码") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (keys.isEmpty()) "暂无已导入密钥（请先在设置中导入）" else "选择私钥（留空将自动匹配）",
                        fontSize = 12.sp,
                        color = TextGray,
                    )
                    keys.forEach { k ->
                        val isSel = selectedKey == k
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                            border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedKey = if (isSel) "" else k },
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Text(k, fontSize = 13.sp, color = if (isSel) LinkBlue else TextWhite, modifier = Modifier.weight(1f))
                                if (isSel) Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg.copy(alpha = 0.65f),
            border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { showAdvanced = !showAdvanced },
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("高级选项（接管实例 / dsh 路径 / 端口）", fontSize = 12.5.sp, color = TextGray, modifier = Modifier.weight(1f))
                    Icon(if (showAdvanced) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = TextGray, modifier = Modifier.size(18.dp))
                }
                if (showAdvanced) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = adopt, onCheckedChange = { adopt = it }, colors = CheckboxDefaults.colors(checkedColor = LinkBlue))
                        Text("接管已有实例（不重启远端网关）", fontSize = 13.sp, color = TextWhite)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dshPath,
                        onValueChange = { dshPath = it },
                        label = { Text("远端 dsh 路径（留空自动检索）") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = inputColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(remotePort, { remotePort = it.filter { ch -> ch.isDigit() } }, label = { Text("远端端口") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = inputColors, modifier = Modifier.weight(1f))
                        OutlinedTextField(localPort, { localPort = it.filter { ch -> ch.isDigit() } }, label = { Text("本地端口") }, singleLine = true, shape = RoundedCornerShape(12.dp), colors = inputColors, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { vm.delete(entry.id); onDismiss() }) {
                Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                enabled = composedHost.isNotBlank(),
                onClick = {
                    vm.updateLive(entry.copy(
                        name = name.trim().ifBlank { composedHost },
                        sshHost = composedHost,
                        dshPath = dshPath.trim(),
                        remotePort = remotePort.toIntOrNull() ?: 0,
                        localPort = localPort.toIntOrNull() ?: 0,
                        password = if (!useKeyAuth) password else "",
                        keyName = if (useKeyAuth) selectedKey else "",
                        adopt = adopt,
                    ))
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) { Text("保存并重连", color = Color.White) }
        }
    }
}

/** 编辑 Codex 远程连接：支持 QuayRemote 网关（LAN 直连 / 多中继 E2EE）与 SSH 隧道切换。 */
@Composable
private fun EditCodexDialog(vm: GatewayViewModel, entry: GatewayEntry, onDismiss: () -> Unit) {
    val (initUser, initHost, initPort) = remember(entry.sshHost) { parseSshHostParts(entry.sshHost) }
    var name by remember { mutableStateOf(entry.name) }
    var useGateway by remember { mutableStateOf(entry.isGatewayRemoteTransport()) }
    var accountHostId by remember { mutableStateOf(entry.accountHostId) }
    var gatewayUrl by remember { mutableStateOf(entry.url) }
    var connectPassword by remember { mutableStateOf(entry.connectPassword) }
    var e2ePsk by remember { mutableStateOf(entry.e2ePsk) }
    var allowInsecureTls by remember { mutableStateOf(entry.allowInsecureTls) }
    var sshUser by remember { mutableStateOf(initUser) }
    var sshHost by remember { mutableStateOf(initHost) }
    var sshPort by remember { mutableStateOf(initPort) }
    var useKeyAuth by remember { mutableStateOf(entry.keyName.isNotBlank() && entry.password.isBlank()) }
    var password by remember { mutableStateOf(entry.password) }
    var showPassword by remember { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf(entry.keyName) }
    var codexPath by remember { mutableStateOf(entry.codexPath) }
    var codexCwd by remember { mutableStateOf(entry.codexCwd) }
    var codexPort by remember { mutableStateOf(entry.codexPort.toString()) }
    var codexEnv by remember { mutableStateOf(entry.codexEnv) }
    val keys = remember(useKeyAuth) { vm.listSshKeys() }
    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)
    val composedHost = remember(sshUser, sshHost, sshPort) { buildSshHost(sshUser, sshHost, sshPort) }
    val canSave = if (useGateway) {
        accountHostId.isNotBlank() ||
            (normalizeGatewayUrlAndToken(gatewayUrl).first.isNotBlank() &&
                (connectPassword.isNotBlank() || e2ePsk.isNotBlank() || extractFragmentPsk(gatewayUrl).isNotBlank()))
    } else {
        composedHost.isNotBlank()
    }

    StyledDeviceDialogCard(
        title = "编辑 Codex 设备",
        subtitle = if (useGateway) {
            "经 QuayRemote 网关（局域网直连优先 + 多中继 E2EE）接入宿主机 Codex"
        } else {
            "通过 SSH 连接远端 codex app-server"
        },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeTabButton(useGateway, "QuayRemote 网关", Icons.Filled.Public, Modifier.weight(1f)) { useGateway = true }
                ModeTabButton(!useGateway, "SSH 隧道", Icons.Filled.Computer, Modifier.weight(1f)) { useGateway = false }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (useGateway) {
            AgentGatewayConfigSection(
                vm = vm,
                accountHostId = accountHostId,
                onAccountHostIdChange = { accountHostId = it },
                gatewayUrl = gatewayUrl,
                onGatewayUrlChange = { gatewayUrl = it },
                connectPassword = connectPassword,
                onConnectPasswordChange = { connectPassword = it },
                e2ePsk = e2ePsk,
                onE2ePskChange = { e2ePsk = it },
                allowInsecureTls = allowInsecureTls,
                onAllowInsecureTlsChange = { allowInsecureTls = it },
                expectedAgentType = "codex",
                onAutoName = { suggested -> if (name.isBlank()) name = suggested },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexCwd,
                onValueChange = { codexCwd = it },
                label = { Text("默认工作目录（留空用宿主机 HOME）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sshUser,
                    onValueChange = { sshUser = it },
                    label = { Text("用户名") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("端口") },
                    placeholder = { Text("22") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.75f),
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = sshHost,
                onValueChange = { sshHost = it },
                label = { Text("主机地址") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeTabButton(!useKeyAuth, "密码认证", Icons.Filled.Lock, Modifier.weight(1f)) { useKeyAuth = false }
                    ModeTabButton(useKeyAuth, "密钥认证", Icons.Filled.Key, Modifier.weight(1f)) { useKeyAuth = true }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!useKeyAuth) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("SSH 密码") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = TextGray,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (keys.isEmpty()) "暂无已导入密钥（请先在设置中导入）" else "选择私钥（留空将自动匹配）",
                            fontSize = 12.sp,
                            color = TextGray,
                        )
                        keys.forEach { k ->
                            val isSel = selectedKey == k
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                                border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedKey = if (isSel) "" else k },
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                    Text(k, fontSize = 13.sp, color = if (isSel) LinkBlue else TextWhite, modifier = Modifier.weight(1f))
                                    if (isSel) Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexPath,
                onValueChange = { codexPath = it },
                label = { Text("远端 codex 路径（留空自动探测）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexCwd,
                onValueChange = { codexCwd = it },
                label = { Text("工作目录（留空用远端默认目录）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexPort,
                onValueChange = { codexPort = it.filter { ch -> ch.isDigit() } },
                label = { Text("app-server 端口（0=自动）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = codexEnv,
                onValueChange = { codexEnv = it },
                label = { Text("环境变量（每行 KEY=VALUE）") },
                placeholder = { Text("MEAPI_API_KEY=sk-...") },
                minLines = 2,
                maxLines = 5,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { vm.delete(entry.id); onDismiss() }) {
                Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                enabled = canSave,
                onClick = {
                    val cleanUrl = normalizeGatewayUrlAndToken(gatewayUrl).first
                    val cleanPsk = e2ePsk.trim().ifBlank { extractFragmentPsk(gatewayUrl) }
                    val fallbackName = if (useGateway) accountHostId.trim().ifBlank { cleanUrl } else composedHost
                    vm.updateLive(entry.copy(
                        name = name.trim().ifBlank { fallbackName },
                        remoteTransport = if (useGateway) REMOTE_TRANSPORT_GATEWAY else REMOTE_TRANSPORT_SSH,
                        sshHost = if (useGateway) "" else composedHost,
                        codexPath = if (useGateway) "" else codexPath.trim(),
                        codexCwd = codexCwd.trim(),
                        codexPort = if (useGateway) 0 else (codexPort.toIntOrNull() ?: 0),
                        codexEnv = if (useGateway) "" else codexEnv.trim(),
                        password = if (!useGateway && !useKeyAuth) password else "",
                        keyName = if (!useGateway && useKeyAuth) selectedKey else "",
                        url = if (useGateway) cleanUrl else "",
                        accountHostId = if (useGateway) accountHostId.trim().trim('/') else "",
                        connectPassword = if (useGateway) connectPassword else "",
                        e2ePsk = if (useGateway) cleanPsk else "",
                        allowInsecureTls = if (useGateway) allowInsecureTls else false,
                    ))
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) { Text("保存并重连", color = Color.White) }
        }
    }
}

/** 添加 / 编辑 Antigravity 连接：支持 QuayRemote 网关（LAN 直连优先 + 多中继 E2EE）与 SSH 隧道双模式。 */
@Composable
private fun AntigravityDeviceDialog(
    vm: GatewayViewModel,
    editing: GatewayEntry?,
    onOpenKeyManager: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (initUser, initHost, initPort) = remember(editing?.sshHost) {
        parseSshHostParts(editing?.sshHost.orEmpty())
    }
    var name by remember(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var useGateway by remember(editing?.id) {
        mutableStateOf(editing?.isGatewayRemoteTransport() ?: vm.quayAccountSession.isLoggedIn)
    }
    var accountHostId by remember(editing?.id) { mutableStateOf(editing?.accountHostId.orEmpty()) }
    var gatewayUrl by remember(editing?.id) { mutableStateOf(editing?.url.orEmpty()) }
    var connectPassword by remember(editing?.id) { mutableStateOf(editing?.connectPassword.orEmpty()) }
    var e2ePsk by remember(editing?.id) { mutableStateOf(editing?.e2ePsk.orEmpty()) }
    var allowInsecureTls by remember(editing?.id) { mutableStateOf(editing?.allowInsecureTls ?: false) }
    var sshUser by remember(editing?.id) { mutableStateOf(initUser) }
    var sshHost by remember(editing?.id) { mutableStateOf(initHost) }
    var sshPort by remember(editing?.id) { mutableStateOf(initPort) }
    var useKeyAuth by remember(editing?.id) {
        mutableStateOf((editing?.keyName?.isNotBlank() == true) && editing?.password?.isBlank() == true)
    }
    var password by remember(editing?.id) { mutableStateOf(editing?.password.orEmpty()) }
    var showPassword by remember { mutableStateOf(false) }
    var selectedKey by remember(editing?.id) { mutableStateOf(editing?.keyName.orEmpty()) }
    var agyPath by remember(editing?.id) { mutableStateOf(editing?.antigravityPath.orEmpty()) }
    var agyCwd by remember(editing?.id) { mutableStateOf(editing?.antigravityCwd.orEmpty()) }
    var useDesktopData by remember(editing?.id) { mutableStateOf(editing?.antigravityUseDesktopData ?: true) }
    val keys = remember(useKeyAuth) { vm.listSshKeys() }
    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)
    val composedHost = remember(sshUser, sshHost, sshPort) { buildSshHost(sshUser, sshHost, sshPort) }
    val canSubmit = if (useGateway) {
        accountHostId.isNotBlank() ||
            (normalizeGatewayUrlAndToken(gatewayUrl).first.isNotBlank() &&
                (connectPassword.isNotBlank() || e2ePsk.isNotBlank() || extractFragmentPsk(gatewayUrl).isNotBlank()))
    } else {
        composedHost.isNotBlank()
    }

    StyledDeviceDialogCard(
        title = if (editing == null) "添加 Antigravity 桌面设备" else "编辑 Antigravity 桌面设备",
        subtitle = if (useGateway) {
            "经 QuayRemote 网关（局域网直连优先 + 多中继 E2EE）直连宿主机 language_server，零额外加密开销"
        } else {
            "优先挂载远端 Antigravity 桌面 language_server（ConnectRPC），实时同步对话与审批"
        },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称（可选）") },
            placeholder = { Text("例如：我的 Antigravity 主机") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeTabButton(useGateway, "QuayRemote 网关", Icons.Filled.Public, Modifier.weight(1f)) { useGateway = true }
                ModeTabButton(!useGateway, "SSH 隧道", Icons.Filled.Computer, Modifier.weight(1f)) { useGateway = false }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (useGateway) {
            AgentGatewayConfigSection(
                vm = vm,
                accountHostId = accountHostId,
                onAccountHostIdChange = { accountHostId = it },
                gatewayUrl = gatewayUrl,
                onGatewayUrlChange = { gatewayUrl = it },
                connectPassword = connectPassword,
                onConnectPasswordChange = { connectPassword = it },
                e2ePsk = e2ePsk,
                onE2ePskChange = { e2ePsk = it },
                allowInsecureTls = allowInsecureTls,
                onAllowInsecureTlsChange = { allowInsecureTls = it },
                expectedAgentType = "antigravity",
                onAutoName = { suggested -> if (name.isBlank()) name = suggested },
            )
            Spacer(Modifier.height(10.dp))
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sshUser,
                    onValueChange = { raw ->
                        if (raw.contains('@')) {
                            val (u, h, p) = parseSshHostParts(raw)
                            sshUser = u
                            if (h.isNotBlank()) sshHost = h
                            if (p.isNotBlank()) sshPort = p
                        } else sshUser = raw
                    },
                    label = { Text("用户名") },
                    placeholder = { Text("ubuntu / root") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("端口") },
                    placeholder = { Text("22") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.75f),
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = sshHost,
                onValueChange = { sshHost = it },
                label = { Text("主机地址") },
                placeholder = { Text("192.168.1.173 或 example.com") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeTabButton(!useKeyAuth, "密码认证", Icons.Filled.Lock, Modifier.weight(1f)) { useKeyAuth = false }
                    ModeTabButton(useKeyAuth, "密钥认证", Icons.Filled.Key, Modifier.weight(1f)) { useKeyAuth = true }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!useKeyAuth) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("SSH 密码") },
                    placeholder = { Text("输入登录密码（将加密保存）") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = TextGray,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (keys.isEmpty()) "暂无已导入私钥" else "选择私钥（留空将自动匹配全部密钥）",
                                fontSize = 12.sp,
                                color = TextGray,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onOpenKeyManager) {
                                Text("密钥管理器", fontSize = 12.sp, color = LinkBlue)
                            }
                        }
                        keys.forEach { k ->
                            val isSel = selectedKey == k
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                                border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedKey = if (isSel) "" else k },
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                    Text(k, fontSize = 13.sp, color = if (isSel) LinkBlue else TextWhite, modifier = Modifier.weight(1f))
                                    if (isSel) Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = agyPath,
                onValueChange = { agyPath = it },
                label = { Text("远端 agy 路径（留空自动探测）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
        }
        OutlinedTextField(
            value = agyCwd,
            onValueChange = { agyCwd = it },
            label = { Text("工作目录（留空用远端 HOME）") },
            placeholder = { Text("例如：/home/ubuntu/project 或 C:\\Users\\dev") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Checkbox(
                checked = useDesktopData,
                onCheckedChange = { useDesktopData = it },
                colors = CheckboxDefaults.colors(checkedColor = LinkBlue),
            )
            Column(Modifier.weight(1f)) {
                Text("使用 Antigravity 桌面版数据目录", fontSize = 13.sp, color = TextWhite)
                Text(
                    "共享桌面版登录态与历史会话（~/.gemini/antigravity）；关闭则使用 CLI 独立目录",
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (editing != null) {
                TextButton(onClick = { vm.delete(editing.id); onDismiss() }) {
                    Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                enabled = canSubmit,
                onClick = {
                    val key = if (!useGateway && useKeyAuth) selectedKey else ""
                    val pwd = if (!useGateway && !useKeyAuth) password else ""
                    val cleanUrl = normalizeGatewayUrlAndToken(gatewayUrl).first
                    val cleanPsk = e2ePsk.trim().ifBlank { extractFragmentPsk(gatewayUrl) }
                    val transport = if (useGateway) REMOTE_TRANSPORT_GATEWAY else REMOTE_TRANSPORT_SSH
                    if (editing == null) {
                        val hadActive = vm.activeLive != null || vm.activeCodexEntry != null || vm.activeAntigravityEntry != null
                        val added = vm.addAntigravity(
                            name = name,
                            sshHost = composedHost,
                            antigravityPath = agyPath,
                            antigravityCwd = agyCwd,
                            useDesktopData = useDesktopData,
                            password = pwd,
                            keyName = key,
                            remoteTransport = transport,
                            url = cleanUrl,
                            accountHostId = accountHostId,
                            connectPassword = connectPassword,
                            e2ePsk = cleanPsk,
                            allowInsecureTls = allowInsecureTls,
                        )
                        onDismiss()
                        val currentId = vm.activeLive?.entryId ?: vm.activeCodexEntry?.id ?: vm.activeAntigravityEntry?.id
                        if (hadActive && currentId != added.id) vm.switchHost(added)
                    } else {
                        val fallbackName = if (useGateway) accountHostId.trim().ifBlank { cleanUrl } else composedHost
                        vm.updateLive(
                            editing.copy(
                                name = name.trim().ifBlank { fallbackName },
                                remoteTransport = transport,
                                sshHost = if (useGateway) "" else composedHost,
                                antigravityPath = if (useGateway) "" else agyPath.trim(),
                                antigravityCwd = agyCwd.trim(),
                                antigravityUseDesktopData = useDesktopData,
                                antigravityAppDataDir = if (useDesktopData) "antigravity" else "antigravity-cli",
                                antigravityDesktopMigrated = true,
                                password = pwd,
                                keyName = key,
                                url = if (useGateway) cleanUrl else "",
                                accountHostId = if (useGateway) accountHostId.trim().trim('/') else "",
                                connectPassword = if (useGateway) connectPassword else "",
                                e2ePsk = if (useGateway) cleanPsk else "",
                                allowInsecureTls = if (useGateway) allowInsecureTls else false,
                            ),
                        )
                        onDismiss()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(if (editing == null) "添加并连接" else "保存并重连", color = Color.White)
            }
        }
    }
}

/** Codex / Antigravity 共用的 QuayRemote 网关接入配置段（账号设备一键绑定 + 手动网关地址/凭据）。 */
@Composable
private fun AgentGatewayConfigSection(
    vm: GatewayViewModel,
    accountHostId: String,
    onAccountHostIdChange: (String) -> Unit,
    gatewayUrl: String,
    onGatewayUrlChange: (String) -> Unit,
    connectPassword: String,
    onConnectPasswordChange: (String) -> Unit,
    e2ePsk: String,
    onE2ePskChange: (String) -> Unit,
    allowInsecureTls: Boolean,
    onAllowInsecureTlsChange: (Boolean) -> Unit,
    expectedAgentType: String = "",
    onAutoName: (String) -> Unit,
) {
    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)
    val acctSession = vm.quayAccountSession
    var hosts by remember(acctSession.email, expectedAgentType) { mutableStateOf<List<QuayRemoteModels.Host>>(emptyList()) }
    var loadingHosts by remember(acctSession.email, expectedAgentType) { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(accountHostId.isBlank() && gatewayUrl.isNotBlank()) }
    var showSecret by remember { mutableStateOf(false) }

    LaunchedEffect(acctSession.isLoggedIn, acctSession.sessionCookie, expectedAgentType) {
        if (acctSession.isLoggedIn) {
            loadingHosts = true
            hosts = runCatching { vm.loadQuayAccountHosts(expectedAgentType) }.getOrDefault(emptyList())
            loadingHosts = false
        } else {
            hosts = emptyList()
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ChipBg,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (acctSession.isLoggedIn) {
                        "QuayRemote 账号设备（${acctSession.email}）"
                    } else {
                        "QuayRemote 账号设备（未登录）"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextWhite,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = { showManual = !showManual },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(if (showManual) "收起手动" else "手动地址", fontSize = 11.5.sp, color = LinkBlue)
                }
            }
            if (!acctSession.isLoggedIn) {
                Text(
                    text = "登录后可直接复用同台电脑的 DSH 远程网关或独立 agent-host，自动同局域网直连 + 跨网多中继 E2EE；未登录可点击右侧「手动地址」直连。",
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
            } else if (loadingHosts) {
                Text("正在读取账号下的在线宿主机…", fontSize = 11.5.sp, color = TextGray)
            } else if (hosts.isEmpty()) {
                Text(
                    text = if (expectedAgentType.isNotBlank()) {
                        "账号下暂无已启动的 $expectedAgentType remote 节点，请先在电脑启动并登录对应 Agent。"
                    } else {
                        "账号下暂无已启动的 remote 节点，请先在电脑启动并登录对应 Agent。"
                    },
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
            } else {
                hosts.forEach { host ->
                    val isSel = accountHostId.equals(host.hostId, ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                        border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                if (isSel) {
                                    onAccountHostIdChange("")
                                } else {
                                    onAccountHostIdChange(host.hostId)
                                    val root = acctSession.baseUrl.trimEnd('/')
                                    onGatewayUrlChange("$root/${host.hostId}")
                                    onAutoName(host.displayName)
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        ) {
                            AgentBrandMark(
                                brand = host.connectionKind.toAgentBrand(),
                                light = DshTheme.isLight,
                                size = 18.dp,
                            )
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = host.displayName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isSel) LinkBlue else TextWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (host.agentLabel.isNotBlank()) {
                                        Text(
                                            text = host.agentLabel,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = LinkBlue,
                                        )
                                    }
                                }
                                Text(
                                    text = buildString {
                                        append(host.hostId)
                                        if (host.lanEndpoints.isNotEmpty()) append(" · 支持局域网直连")
                                    },
                                    fontSize = 11.sp,
                                    color = TextGray,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isSel) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManual || !acctSession.isLoggedIn) {
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = gatewayUrl,
            onValueChange = { raw ->
                onGatewayUrlChange(raw)
                val psk = extractFragmentPsk(raw)
                if (psk.isNotBlank() && e2ePsk.isBlank()) onE2ePskChange(psk)
                if (raw.isNotBlank() && accountHostId.isNotBlank() && !raw.contains(accountHostId, ignoreCase = true)) {
                    onAccountHostIdChange("")
                }
            },
            label = { Text("网关地址（局域网 IP 或中继 URL）") },
            placeholder = { Text("http://192.168.1.10:44692 或 https://quaybot.cc.cd/...") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        if (accountHostId.isBlank()) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = connectPassword,
                onValueChange = onConnectPasswordChange,
                label = { Text("连接密码（零知识 E2EE 口令，可选）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSecret = !showSecret }) {
                        Icon(
                            if (showSecret) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = e2ePsk,
                onValueChange = onE2ePskChange,
                label = { Text("E2EE 密钥 #k=（与连接密码二选一）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(
                    checked = allowInsecureTls,
                    onCheckedChange = onAllowInsecureTlsChange,
                    colors = CheckboxDefaults.colors(checkedColor = LinkBlue),
                )
                Text("允许自签 / 内网 HTTPS 证书", fontSize = 12.5.sp, color = TextGray)
            }
        }
    }
}

/** Hermes 远程屏幕宿主选择：复用 QuayRemote 账号下的 acdRemote 设备。 */
@Composable
private fun QuayRemoteScreenHostPicker(
    vm: GatewayViewModel,
    selectedHostId: String,
    onSelect: (String) -> Unit,
) {
    val acctSession = vm.quayAccountSession
    var hosts by remember(acctSession.email) { mutableStateOf<List<QuayRemoteModels.Host>>(emptyList()) }
    var loadingHosts by remember(acctSession.email) { mutableStateOf(false) }
    LaunchedEffect(acctSession.isLoggedIn, acctSession.sessionCookie) {
        if (acctSession.isLoggedIn) {
            loadingHosts = true
            hosts = runCatching { vm.loadQuayAccountHosts() }.getOrDefault(emptyList())
            loadingHosts = false
        } else {
            hosts = emptyList()
        }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ChipBg,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !acctSession.isLoggedIn -> Text(
                    text = "未登录 QuayRemote 账号：请先登录后再选择 acdRemote 设备；不选择也可正常保存 Hermes 连接。",
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
                loadingHosts -> Text("正在读取账号下的 acdRemote / 宿主机…", fontSize = 11.5.sp, color = TextGray)
                hosts.isEmpty() -> Text(
                    text = "账号下暂未发现宿主机，请先在电脑启动并登录 acdRemote。",
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
                else -> hosts.forEach { host ->
                    val isSel = selectedHostId.equals(host.hostId, ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                        border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(if (isSel) "" else host.hostId) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        ) {
                            AgentBrandMark(
                                brand = host.connectionKind.toAgentBrand(),
                                light = DshTheme.isLight,
                                size = 18.dp,
                            )
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = host.displayName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isSel) LinkBlue else TextWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (host.agentLabel.isNotBlank()) {
                                        Text(
                                            text = host.agentLabel,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = LinkBlue,
                                        )
                                    }
                                }
                                Text(
                                    text = buildString {
                                        append(host.hostId)
                                        if (host.lanEndpoints.isNotEmpty()) append(" · 支持局域网直连")
                                    },
                                    fontSize = 11.sp,
                                    color = TextGray,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isSel) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 添加 / 编辑 Hermes Agent 连接：QuayRemote E2EE 中继、Dashboard 直连或 SSH 隧道。 */
@Composable
private fun HermesDeviceDialog(
    vm: GatewayViewModel,
    editing: GatewayEntry?,
    onOpenKeyManager: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (initUser, initHost, initPort) = remember(editing?.id) {
        parseSshHostParts(editing?.sshHost.orEmpty())
    }
    var mode by remember(editing?.id) {
        mutableStateOf(
            when {
                editing != null && editing.isHermesRelayTransport() -> "relay"
                editing?.hermesMode == "ssh" -> "ssh"
                editing != null -> "gateway"
                vm.quayAccountSession.isLoggedIn -> "relay"
                else -> "gateway"
            },
        )
    }
    var name by remember(editing?.id) { mutableStateOf(editing?.name.orEmpty()) }
    var gatewayUrl by remember(editing?.id) { mutableStateOf(editing?.hermesGatewayUrl.orEmpty()) }
    var relayAccountHostId by remember(editing?.id) { mutableStateOf(editing?.accountHostId.orEmpty()) }
    var relayUrl by remember(editing?.id) { mutableStateOf(editing?.url.orEmpty()) }
    var relayPassword by remember(editing?.id) { mutableStateOf(editing?.connectPassword.orEmpty()) }
    var relayPsk by remember(editing?.id) { mutableStateOf(editing?.e2ePsk.orEmpty()) }
    var relayAllowInsecureTls by remember(editing?.id) { mutableStateOf(editing?.allowInsecureTls == true) }
    var hermesUser by remember(editing?.id) { mutableStateOf(editing?.hermesUsername.orEmpty()) }
    var hermesPassword by remember(editing?.id) { mutableStateOf(editing?.hermesPassword.orEmpty()) }
    var screenHostId by remember(editing?.id) { mutableStateOf(editing?.hermesScreenHostId.orEmpty()) }
    var showHermesPassword by remember { mutableStateOf(false) }

    var sshUser by remember(editing?.id) { mutableStateOf(initUser) }
    var sshHost by remember(editing?.id) { mutableStateOf(initHost) }
    var sshPort by remember(editing?.id) { mutableStateOf(initPort) }
    var useKeyAuth by remember(editing?.id) {
        mutableStateOf((editing?.keyName?.isNotBlank() == true) && editing?.password?.isBlank() == true)
    }
    var sshPassword by remember(editing?.id) { mutableStateOf(editing?.password.orEmpty()) }
    var showSshPassword by remember { mutableStateOf(false) }
    var selectedKey by remember(editing?.id) { mutableStateOf(editing?.keyName.orEmpty()) }
    var dashboardHost by remember(editing?.id) {
        mutableStateOf(editing?.hermesDashboardHost?.takeIf { it.isNotBlank() } ?: "127.0.0.1")
    }
    var dashboardPort by remember(editing?.id) {
        mutableStateOf((editing?.hermesDashboardPort?.takeIf { it > 0 } ?: 9119).toString())
    }
    val keys = remember(useKeyAuth) { vm.listSshKeys() }
    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)
    val composedSshHost = remember(sshUser, sshHost, sshPort) { buildSshHost(sshUser, sshHost, sshPort) }
    val canSubmit = when (mode) {
        "relay" -> {
            val hasRelayTarget = relayAccountHostId.isNotBlank() ||
                (normalizeGatewayUrlAndToken(relayUrl).first.isNotBlank() &&
                    (relayPassword.isNotBlank() || relayPsk.isNotBlank() || extractFragmentPsk(relayUrl).isNotBlank()))
            hasRelayTarget && hermesUser.isNotBlank() && hermesPassword.isNotBlank()
        }
        "gateway" -> gatewayUrl.isNotBlank() && hermesUser.isNotBlank() && hermesPassword.isNotBlank()
        else -> composedSshHost.isNotBlank() && hermesUser.isNotBlank() && hermesPassword.isNotBlank()
    }

    StyledDeviceDialogCard(
        title = if (editing == null) "添加 Hermes 实例" else "编辑 Hermes 实例",
        subtitle = "QuayRemote 中继（E2EE）、直连或 SSH 隧道，中继内层仍强制校验 Hermes 账号密码",
        onDismiss = onDismiss,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeTabButton(mode == "relay", "中继 E2EE", Icons.Filled.Cloud, Modifier.weight(1f)) { mode = "relay" }
                ModeTabButton(mode == "gateway", "直连", Icons.Filled.Public, Modifier.weight(1f)) { mode = "gateway" }
                ModeTabButton(mode == "ssh", "SSH", Icons.Filled.Computer, Modifier.weight(1f)) { mode = "ssh" }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (mode == "relay") {
            AgentGatewayConfigSection(
                vm = vm,
                accountHostId = relayAccountHostId,
                onAccountHostIdChange = { relayAccountHostId = it },
                gatewayUrl = relayUrl,
                onGatewayUrlChange = { relayUrl = it },
                connectPassword = relayPassword,
                onConnectPasswordChange = { relayPassword = it },
                e2ePsk = relayPsk,
                onE2ePskChange = { relayPsk = it },
                allowInsecureTls = relayAllowInsecureTls,
                onAllowInsecureTlsChange = { relayAllowInsecureTls = it },
                expectedAgentType = "hermes",
                onAutoName = { suggested -> if (name.isBlank()) name = suggested },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "外层复用 QuayRemote 端到端加密（同局域网直连优先 + 多中继自动容灾），内层仍强制验证宿主机 Hermes 账号密码（dashboard.basic_auth），并自动复用该电脑的主屏幕。",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = TextGray,
            )
        } else if (mode == "gateway") {
            OutlinedTextField(
                value = gatewayUrl,
                onValueChange = { gatewayUrl = it },
                label = { Text("Dashboard 地址") },
                placeholder = { Text("http://host:9119 或 https://hermes.example.com") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sshHost,
                    onValueChange = { raw ->
                        if (raw.contains('@')) {
                            val (u, h, p) = parseSshHostParts(raw)
                            sshUser = u
                            if (h.isNotBlank()) sshHost = h
                            if (p.isNotBlank()) sshPort = p
                        } else sshHost = raw
                    },
                    label = { Text("SSH host") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("SSH port") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.75f),
                )
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = sshUser,
                onValueChange = { sshUser = it },
                label = { Text("SSH username") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeTabButton(!useKeyAuth, "密码认证", Icons.Filled.Lock, Modifier.weight(1f)) { useKeyAuth = false }
                    ModeTabButton(useKeyAuth, "密钥认证", Icons.Filled.Key, Modifier.weight(1f)) { useKeyAuth = true }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (!useKeyAuth) {
                OutlinedTextField(
                    value = sshPassword,
                    onValueChange = { sshPassword = it },
                    label = { Text("SSH password") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    visualTransformation = if (showSshPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSshPassword = !showSshPassword }) {
                            Icon(
                                imageVector = if (showSshPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = TextGray,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (keys.isEmpty()) "暂无已导入私钥" else "选择私钥（留空自动匹配）",
                                fontSize = 12.sp,
                                color = TextGray,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onOpenKeyManager) {
                                Text("密钥管理器", fontSize = 12.sp, color = LinkBlue)
                            }
                        }
                        keys.forEach { k ->
                            val isSel = selectedKey == k
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) LinkBlue.copy(alpha = 0.14f) else SurfaceWhite,
                                border = BorderStroke(1.dp, if (isSel) LinkBlue else BorderLight),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { selectedKey = if (isSel) "" else k },
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                    Text(k, fontSize = 13.sp, color = if (isSel) LinkBlue else TextWhite, modifier = Modifier.weight(1f))
                                    if (isSel) Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = dashboardHost,
                    onValueChange = { dashboardHost = it },
                    label = { Text("Dashboard host") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    modifier = Modifier.weight(1.3f),
                )
                OutlinedTextField(
                    value = dashboardPort,
                    onValueChange = { dashboardPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Dashboard port") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = inputColors,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (mode != "relay") {
            Spacer(Modifier.height(12.dp))
            Text("远程屏幕（acdRemote，可选）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
            Spacer(Modifier.height(4.dp))
            Text(
                "选择同一 QuayRemote 账号下运行 acdRemote 的电脑，Hermes 会话页即可查看并接管其主屏幕；不选则仅使用聊天功能。",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = TextGray,
            )
            Spacer(Modifier.height(6.dp))
            QuayRemoteScreenHostPicker(
                vm = vm,
                selectedHostId = screenHostId,
                onSelect = { screenHostId = it },
            )
        }

        Spacer(Modifier.height(14.dp))
        Text(if (mode == "relay") "Hermes 账号密码认证" else "Sign In", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = hermesUser,
            onValueChange = { hermesUser = it },
            label = { Text(if (mode == "relay") "Hermes 用户名" else "Dashboard 用户名") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = hermesPassword,
            onValueChange = { hermesPassword = it },
            label = { Text(if (mode == "relay") "Hermes 密码" else "Dashboard 密码") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            visualTransformation = if (showHermesPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showHermesPassword = !showHermesPassword }) {
                    Icon(
                        imageVector = if (showHermesPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = null,
                        tint = TextGray,
                        modifier = Modifier.size(19.dp),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("实例名称（可选）") },
            placeholder = { Text("Home, Studio…") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (editing != null) {
                TextButton(onClick = { vm.delete(editing.id); onDismiss() }) {
                    Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                enabled = canSubmit,
                onClick = {
                    val sshPwd = if (!useKeyAuth) sshPassword else ""
                    val key = if (useKeyAuth) selectedKey else ""
                    val isRelay = mode == "relay"
                    val cleanRelayHostId = relayAccountHostId.trim().trim('/')
                    val (cleanRelayUrl, _) = normalizeGatewayUrlAndToken(relayUrl)
                    val cleanRelayPsk = relayPsk.trim().ifBlank { extractFragmentPsk(relayUrl) }
                    if (editing == null) {
                        val hadActive = vm.activeLive != null || vm.activeCodexEntry != null ||
                            vm.activeAntigravityEntry != null || vm.activeHermesEntry != null
                        val added = vm.addHermes(
                            name = name,
                            mode = mode,
                            gatewayUrl = gatewayUrl,
                            sshHost = composedSshHost,
                            password = sshPwd,
                            keyName = key,
                            dashboardHost = dashboardHost,
                            dashboardPort = dashboardPort.toIntOrNull() ?: 9119,
                            hermesUsername = hermesUser,
                            hermesPassword = hermesPassword,
                            screenHostId = if (isRelay) cleanRelayHostId else screenHostId,
                            remoteTransport = if (isRelay) REMOTE_TRANSPORT_GATEWAY else REMOTE_TRANSPORT_SSH,
                            url = if (isRelay) cleanRelayUrl else "",
                            accountHostId = if (isRelay) cleanRelayHostId else "",
                            connectPassword = if (isRelay) relayPassword else "",
                            e2ePsk = if (isRelay) cleanRelayPsk else "",
                            allowInsecureTls = if (isRelay) relayAllowInsecureTls else false,
                        )
                        onDismiss()
                        val currentId = vm.activeLive?.entryId ?: vm.activeCodexEntry?.id
                            ?: vm.activeAntigravityEntry?.id ?: vm.activeHermesEntry?.id
                        if (hadActive && currentId != added.id) vm.switchHost(added)
                    } else {
                        vm.updateLive(
                            editing.copy(
                                name = name.trim().ifBlank {
                                    when (mode) {
                                        "relay" -> cleanRelayHostId.ifBlank { cleanRelayUrl.ifBlank { "Hermes 中继" } }
                                        "ssh" -> composedSshHost
                                        else -> gatewayUrl.trim()
                                    }
                                },
                                hermesMode = mode,
                                hermesGatewayUrl = if (mode == "gateway") gatewayUrl.trim() else "",
                                sshHost = if (mode == "ssh") composedSshHost else "",
                                password = if (mode == "ssh") sshPwd else "",
                                keyName = if (mode == "ssh") key else "",
                                hermesDashboardHost = dashboardHost.trim().ifBlank { "127.0.0.1" },
                                hermesDashboardPort = dashboardPort.toIntOrNull() ?: 9119,
                                hermesUsername = hermesUser.trim(),
                                hermesPassword = hermesPassword,
                                hermesScreenHostId = if (isRelay) cleanRelayHostId else screenHostId.trim().trim('/'),
                                remoteTransport = if (isRelay) REMOTE_TRANSPORT_GATEWAY else REMOTE_TRANSPORT_SSH,
                                url = if (isRelay) cleanRelayUrl else "",
                                accountHostId = if (isRelay) cleanRelayHostId else "",
                                connectPassword = if (isRelay) relayPassword else "",
                                e2ePsk = if (isRelay) cleanRelayPsk else "",
                                allowInsecureTls = if (isRelay) relayAllowInsecureTls else false,
                            ),
                        )
                        onDismiss()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(if (editing == null) "连接" else "保存并重连", color = Color.White)
            }
        }
    }
}

@Composable
private fun EditHermesDialog(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    onOpenKeyManager: () -> Unit,
    onDismiss: () -> Unit,
) {
    HermesDeviceDialog(vm, editing = entry, onOpenKeyManager = onOpenKeyManager, onDismiss = onDismiss)
}

@Composable
private fun EditAntigravityDialog(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    onOpenKeyManager: () -> Unit,
    onDismiss: () -> Unit,
) {
    AntigravityDeviceDialog(vm, editing = entry, onOpenKeyManager = onOpenKeyManager, onDismiss = onDismiss)
}

/** 编辑 Remote Gateway 连接：支持粘贴完整 `?token=` 链接或分开编辑 URL / Token。 */
@Composable
private fun EditGatewayDialog(vm: GatewayViewModel, entry: GatewayEntry, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(entry.name) }
    var url by remember { mutableStateOf(entry.url) }
    var token by remember { mutableStateOf(entry.launchToken) }
    var connectPassword by remember { mutableStateOf(entry.connectPassword) }
    var showConnectPassword by remember { mutableStateOf(false) }
    var allowInsecureTls by remember { mutableStateOf(entry.allowInsecureTls) }
    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)

    StyledDeviceDialogCard(
        title = "编辑 Gateway 设备",
        subtitle = "支持直接粘贴完整启动链接或单独更新 Token",
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("网关 URL / 完整启动链接") },
            minLines = 2,
            maxLines = 4,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("启动 Token（留空则保持已存凭证）") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = connectPassword,
            onValueChange = { connectPassword = it },
            label = { Text("连接密码（自托管，与 Token 二选一）") },
            placeholder = { Text("扫码自动填入；留空则保持已存凭证") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            visualTransformation = if (showConnectPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { showConnectPassword = !showConnectPassword }) {
                    Icon(
                        if (showConnectPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showConnectPassword) "隐藏密码" else "显示密码",
                        tint = TextGray,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("允许自签名 TLS 证书", fontSize = 13.5.sp, color = TextWhite)
                Text(
                    "仅当网关使用自签/内网证书时开启，会跳过证书与主机名校验",
                    fontSize = 11.5.sp, color = TextGray,
                )
            }
            Switch(checked = allowInsecureTls, onCheckedChange = { allowInsecureTls = it })
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { vm.delete(entry.id); onDismiss() }) {
                Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                enabled = url.isNotBlank(),
                onClick = {
                    vm.updateLive(
                        entry.copy(
                            name = name.trim().ifBlank { url.trim() },
                            url = url.trim(),
                            launchToken = token.trim(),
                            connectPassword = connectPassword.trim(),
                            allowInsecureTls = allowInsecureTls,
                        )
                    )
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) { Text("保存并重连", color = Color.White) }
        }
    }
}

/** SSH 密钥管理：导入 PEM 私钥（内容粘贴）/ 列表 / 删除。 */
@Composable
private fun KeyManagerDialog(vm: GatewayViewModel, onDismiss: () -> Unit) {
    var keyName by remember { mutableStateOf("") }
    var pem by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableStateOf(0) }
    val keys = remember(refresh) { vm.listSshKeys() }
    val inputColors = themedInputColors()

    StyledDeviceDialogCard(
        title = "SSH 密钥管理",
        subtitle = "私钥将加密存储于本机安全存储区",
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = keyName,
            onValueChange = { keyName = it },
            label = { Text("密钥名称（如 id_ed25519）") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = pem,
            onValueChange = { pem = it },
            label = { Text("私钥内容（BEGIN OPENSSH PRIVATE KEY…）") },
            minLines = 3,
            maxLines = 6,
            shape = RoundedCornerShape(14.dp),
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Button(
            enabled = keyName.isNotBlank() && pem.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
            shape = RoundedCornerShape(12.dp),
            onClick = {
                message = if (vm.importSshKey(keyName.trim(), pem)) "已导入 ${keyName.trim()}" else "导入失败：请检查私钥格式"
                if (message.startsWith("已导入")) { pem = ""; keyName = ""; refresh++ }
            },
        ) { Text("导入密钥", color = Color.White) }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(message, fontSize = 12.sp, color = if (message.startsWith("已导入")) Color(0xFF10B981) else Color(0xFFDC2626))
        }
        if (keys.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("已导入密钥", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = TextGray)
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                keys.forEach { k ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ChipBg,
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Icon(Icons.Filled.Key, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(k, fontSize = 13.sp, color = TextWhite, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                com.dsh.remote.SshKeyStore.deleteKey(k); refresh++
                            }) { Text("删除", color = Color(0xFFDC2626), fontSize = 12.5.sp) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onDismiss,
            colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(44.dp),
        ) { Text("完成", color = Color.White) }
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
    connectionMode = vm.connectionMode.prefValue,
    activeRouteLabel = vm.activeRouteLabel,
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
    onOpenKeyManager: () -> Unit,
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
        onToggleLanBridge = { vm.updateLanBridgeEnabled(it) },
        lanBridgeEnabled = vm.lanBridgeEnabled,
        quayBaseUrl = vm.getQuayBaseUrl(),
        onQuayBaseUrlChange = { vm.setQuayBaseUrl(it) },
        onToggleLocalDshPowerSave = { vm.updateLocalDshPowerSave(it) },
        localDshPowerSave = vm.localDshPowerSave,
        onResetKnownHosts = { vm.resetKnownHosts() },
        knownHostsCount = vm.knownHostsCount(),
        onOpenKeyManager = onOpenKeyManager,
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
