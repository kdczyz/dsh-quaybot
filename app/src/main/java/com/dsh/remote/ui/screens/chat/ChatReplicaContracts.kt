package com.dsh.remote.ui.screens.chat

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import com.dsh.remote.gateway.ConnectionKind

// 复刻屏的接口声明：UI 与 remote 数据层之间的契约。
// 只声明，不实现、不改行为。2026-11-16 09:03 重新核对：本文件是目标契约，
// 叶子组件目前仍接散落的 lambda（见下面“接线状态”），不是直接接本接口；
// 接 remote 时先写适配器把 lambda 收到 ChatReplicaActions，再换数据源，
// 不用改叶子 UI。
//
// 入口：
// - ChatReplicaScreen(state, actions, dataSource) 是当前主入口（GatewayApp 的聊天分支），
//   数据源由 RemoteChatReplicaAdapter 提供；旧的 ChatScreen 入口已删除。
// - ReplicaMessage 在 ChatReplicaTheme.kt：(text, isUser, card: ReplicaCard? = null)；
//   ReplicaCard(title, subtitle) 也在 Theme.kt，本文件不再重复声明，避免重定义。
//
// 接线状态（2026-11-16 09:15 已修，详见 INTERFACE.md 第 4 节）：
// - 本地已接线：全部 15 个原有动作 + 新增的 4 个会话菜单动作
//   （onSessionPinToggle / onSessionRename / onSessionFork / onSessionArchive）。
//   新建会话、会话行、添加连接、设置按钮不再只调 onCloseSidebar，
//   各自调自己的动作；入口 selectedMode 已改用 ChatMode；
//   文件夹已改用 List<ReplicaFolder>，会话用 ReplicaSession（含 folder / archived）。
// - 本地已接线：ChatReplicaDataSource 由入口的 LocalChatReplicaDataSource 实现
//   （内存 StateFlow，send 只追加用户消息，无后端）；
//   TraceDataSource 由 RightSidebar 的 traceItems 参数接（默认 18 条假数据）。
// - 仍未接 remote：LocalChatReplicaDataSource 只是独立运行的假实现，
//   真实数据要换成 GatewayChatReplicaDataSource（见 INTERFACE.md 第 5 节）；
//   onAddConnection / onSettingsClick 独立运行默认空实现，等 remote 的对话框。

// ---- 模式：左侧边栏顶部切换按钮，默认 harness（普通对话），点击进入 bot 模式 ----
enum class ChatMode(val label: String) {
    BOT("bot"),
    HARNESS("harness");

    fun toggle(): ChatMode = if (this == BOT) HARNESS else BOT

    companion object {
        fun fromLabel(label: String): ChatMode =
            if (label == BOT.label) BOT else HARNESS
    }
}

/**
 * 输入栏「是否回复中」的唯一判定口径。
 *
 * 群聊（inRoom）时只认房间自身的 running：live 会话的 runningFlow 绑定的是进入 BOT 模式时
 * 打开的私聊 session，与群聊无关。把它算进来会让已 settled 的群聊仍显示「AI 回复中，
 * 输入将加入排队…」并只能靠「打断」清除（room_67b44836ee 复现）。
 * 单聊 / 普通会话维持原语义：live 在跑，或当前 BOT 在跑。
 */
internal fun resolveComposerRunning(
    mode: ChatMode,
    liveRunning: Boolean,
    activeBotRunning: Boolean,
    inRoom: Boolean,
    roomRunning: Boolean,
): Boolean = if (mode == ChatMode.BOT && inRoom) {
    roomRunning
} else {
    liveRunning || (mode == ChatMode.BOT && activeBotRunning)
}

// ---- 账号：左侧边栏底部胶囊里最多 3 个，index 即 selectedAccount ----
data class ReplicaAccount(
    val name: String,
    val subtitle: String,
    /** 展示文案：未连接时为「在线」/「离线」，已连接时为「同域网连接」/「中继连接」。 */
    val status: String = "在线",
    /** 远程 DSH 网关服务是否在线，与当前 App 是否已连接到它无关。 */
    val online: Boolean = status == "在线",
    // 连接类型：SSH / 直连网关 / 本机自托管 DSH
    val kind: ConnectionKind = ConnectionKind.GATEWAY,
)

// ---- 旁聊文件夹二级存储：点文件夹头折叠/展开，会话缩进显示 ----
// folder 是所属文件夹 id（"project" / "work"）；archived 归档后从列表隐藏；
// id 是唯一 Session ID，长按菜单“复制 Session ID”复制的就是它。
data class ReplicaSession(
    val id: String,
    val title: String,
    val pinned: Boolean = false,
    val folder: String = "",
    val archived: Boolean = false,
    // 沿用 remote 选择页的格式：turns 是会话轮数，cwd 是工作目录
    // （左侧边栏按 cwd 分组，置顶组在前、已归档组在后）
    val turns: Int = 0,
    val cwd: String = "",
    val agentPreset: String = "",
    val statusKind: com.dsh.remote.gateway.LiveSession.SessionStatusKind =
        com.dsh.remote.gateway.LiveSession.SessionStatusKind.IDLE,
    val waitingLabel: String? = null,
    val endedAt: Long = 0L,
)

// ---- 群聊 @提及抽屉候选成员 ----
/** 输入 @ 时向上弹出的成员候选；id 唯一，name 用于填充 @名字，avatarPrefs 决定头像。 */
data class MentionCandidate(
    val id: String,
    val name: String,
    val avatarPrefs: BotAvatarPrefs? = null,
    val role: String = "",
)

data class ReplicaFolder(
    val id: String,
    val name: String,
    val sessions: List<ReplicaSession>,
    val expanded: Boolean = true,
    val cwd: String = "",
    val isSpecialGroup: Boolean = false,
) {
    val count: Int get() = sessions.size
}

// ---- 右侧轨迹：工具橙色、模型紫色、时间绿色 ----
enum class TraceType { TOOL, MODEL, TIME }

data class TraceItem(
    val type: TraceType,
    val text: String
)

// ---- 输入框待发送附件 ----
enum class AttachmentUploadStatus { UPLOADING, READY, ERROR }

data class PendingComposerAttachment(
    val id: String,
    val isImage: Boolean,
    val name: String,
    val mediaType: String,
    val sizeBytes: Long,
    val previewBytes: ByteArray? = null,
    val status: AttachmentUploadStatus = AttachmentUploadStatus.READY,
    val errorMessage: String? = null,
)

// ---- UI 状态：入口 ChatReplicaScreen 里所有 remember 的状态收拢到这里 ----
// messages / input 由 dataSource 驱动时，仍以这里为准做本地回显；
// showLeftSidebar / showRightSidebar 互斥；avatar / name 各自独立展开。
data class ChatReplicaUiState(
    val messages: List<ReplicaMessage> = emptyList(),
    val input: String = "",
    val showLeftSidebar: Boolean = false,
    val showRightSidebar: Boolean = false,
    val selectedMode: ChatMode = ChatMode.HARNESS,
    val accounts: List<ReplicaAccount> = listOf(
        ReplicaAccount("203.0.113.10", "ARM 服务器"),
        ReplicaAccount("user@example.com", "Google 账号"),
        ReplicaAccount("0cadhjae-vm35px", "100.64.0.2")
    ),
    val selectedAccount: Int = 0,
    val accountPanelExpanded: Boolean = false,
    val currentSessionId: String = "",
    val switchingSessionId: String? = null,
    /** 侧边栏会话列表正在加载：列表区改铺扫光骨架行（不再是空白/转圈）。 */
    val sessionListLoading: Boolean = false,
    val folders: List<ReplicaFolder> = listOf(
        ReplicaFolder(
            id = "project",
            name = "复刻项目",
            sessions = listOf(
                ReplicaSession("sess-replica", "复刻界面去掉底部导航", pinned = true, folder = "project")
            )
        ),
        ReplicaFolder(
            id = "work",
            name = "工作",
            sessions = listOf(
                ReplicaSession("sess-career", "生成职业规划大赛文件", folder = "work"),
                ReplicaSession("sess-arm", "控制 arm 服务器 xdg 桌面", folder = "work")
            )
        )
    ),
    val avatarExpanded: Boolean = false,
    val nameExpanded: Boolean = false,
    val traceItems: List<TraceItem> = emptyList(),
    val traceEvents: List<com.dsh.remote.gateway.ChatTranscript.Event> = emptyList(),
    val traceChatItems: List<com.dsh.remote.gateway.ChatTranscript.ChatItem> = emptyList(),
    val traceHasMoreHistory: Boolean = false,
    val traceTurns: Int = 0,
    val traceSteps: Int = 0,
    val sessionLoadingText: String? = null,
    val statSpeed: String? = null,
    val statCacheHit: String? = null,
    val statTotal: String? = null,
    val usageStats: com.dsh.remote.gateway.LiveSession.SessionUsageStats? = null,
    val activeContextWindow: Long? = null,
    val rightSidebarTab: String = "trajectory",
    val currentModelName: String = "选择模型",
    // 群聊 @提及抽屉候选（仅 bot 群聊模式有值；空列表时不弹出抽屉）
    val mentionCandidates: List<MentionCandidate> = emptyList(),
    // 当前会话权限的中文标签（只读 / 工作区写入 / 完全访问 / 自动 / 权限）
    val permissionLabel: String = "权限",
    val isRunning: Boolean = false,
    val connectionBannerText: String? = null,
    val connectionBannerBusy: Boolean = false,
    val connectionBannerSuccess: Boolean = false,
    val connectionBannerError: Boolean = false,
    val leftSidebarSettingsOpen: Boolean = false,
    val pendingAttachments: List<PendingComposerAttachment> = emptyList(),
    val slashCommands: List<com.dsh.remote.gateway.LiveSession.SlashCommandOption> = emptyList(),
    // 用户可调用 Skill（`skills/list`）：官方 `/` 浮层的第二个来源，选中后填 `/名称 ` 再作为消息发送
    val slashSkills: List<com.dsh.remote.gateway.LiveSession.SkillOption> = emptyList(),
    val permissionOptions: List<com.dsh.remote.gateway.LiveSession.PermissionOption> = emptyList(),
    val permissionValue: String = "",
    val promptMode: String = "queue",
    val queuedItems: List<com.dsh.remote.gateway.LiveSession.QueuedMessageItem> = emptyList(),
    val agentPresets: List<com.dsh.remote.gateway.LiveSession.AgentPresetItem> = emptyList(),
    val activePresetId: String = "standard",
    /** 预设目录与网关的同步状态（选择器抽屉头部展示）。 */
    val agentPresetsSyncing: Boolean = false,
    val agentPresetsSyncedAt: Long? = null,
    val agentPresetsSyncError: String? = null,
    /** 正在切换的预设 id（抽屉里该行显示进度）。 */
    val presetSwitchingId: String? = null,
    val hostHome: String = "",
    val hostRemoteUrl: String? = null,
    val hostIsGatewayOnly: Boolean = false,
    val sessionCwd: String = "",
    val hostDirectoryListing: com.dsh.remote.gateway.LiveSession.HostDirectoryListing? = null,
    val hostDirectoryLoading: Boolean = false,
    val hostDirectoryError: String? = null,
    val todos: List<com.dsh.remote.gateway.DshCards.Todo> = emptyList(),
    val goal: com.dsh.remote.gateway.DshCards.GoalState? = null,
    val planMode: com.dsh.remote.gateway.DshCards.PlanModeState? = null,
    val runningCommands: List<com.dsh.remote.gateway.LiveSession.RunningCommandItem> = emptyList(),
    // Bot 形象动作信号：全部由 agent 回复轨迹（running / approvals / todos / commands / 队列）投影而来
    val botAvatarSignals: BotAvatarSignals = BotAvatarSignals(),
    // BOT 模式状态（通过 DSH 网关 /botmode/api/* 同步）
    val botModeState: com.dsh.remote.gateway.BotModeModels.BotModeSnapshot? = null,
    val botModeLoading: Boolean = false,
    val botModeError: String? = null,
    // BOT 模式插件（dsh-quay-bot）缺失时的一键安装进度
    val botPluginInstall: com.dsh.remote.gateway.BotModeModels.BotPluginInstall =
        com.dsh.remote.gateway.BotModeModels.BotPluginInstall(),
    val activeBotId: String? = null,
    val activeRoomId: String? = null,
    val openRightSidebarNonce: Int = 0,
    val botModelCatalog: com.dsh.remote.gateway.BotModeModels.BotModelCatalog? = null,
    val botAvatarCatalog: com.dsh.remote.gateway.BotModeModels.BotAvatarCatalogInfo? = null,
    val botAvatarSyncing: Boolean = false,
    /** 侧栏主机胶囊左侧头像：设备行选中主机的默认 BOT 形象；无默认 BOT 时为黑色 neko 白眼兜底。 */
    val hostBotAvatarPrefs: BotAvatarPrefs? = null,
    /** 已登录的 QuayRemote 账号（显示在最下方展开按钮上）。 */
    val accountAvatarUrl: String? = null,
    val accountDisplayName: String = "",
    val accountSignedIn: Boolean = false,
    /** 全局非阻塞操作加载提示（如「正在新建会话…」「正在创建 BOT…」「正在终止会话…」）。 */
    val pendingActionLabel: String? = null,
)

// ---- UI 动作：各叶子组件的回调收拢到这里 ----
// onCloseSidebar 只用于：点主页面收起侧边栏；新建会话、点会话、点设置
// 各自有自己的动作，不再共用 onCloseSidebar。
// onAccountSelect 只选账号并收起胶囊；onAddConnection 是胶囊内顶部“添加连接”。
// onSessionPinToggle / onSessionRename / onSessionFork / onSessionArchive
// 是长按会话菜单的 4 个动作，对应 remote 的 setPinned / renameSession /
// forkSession / archiveSession（见 INTERFACE.md 第 4 节）。
// 状态：全部 19 个动作本地已接线（见文件头接线状态）。
interface ChatReplicaActions {
    fun onMenuClick()
    fun onInviteClick()
    fun onAvatarClick()
    fun onNameClick()
    fun onInputChange(text: String)
    fun onSend(text: String)
    fun onSendWithMode(text: String, modeOverride: String?) { onSend(text) }
    fun onSendFork(text: String) {}
    fun onPromptModeToggle() {}
    fun onSteerQueuedItem(itemId: String) {}
    fun onEditQueuedItem(itemId: String, text: String) {}
    fun onRemoveQueuedItem(itemId: String) {}
    fun onSteerAllQueued() {}
    fun onCancel() {}
    fun onModelClick() {}
    fun onPermissionClick() {}
    fun onLoadOlderHistory() {}
    fun onModeToggle()
    fun onSelectMode(mode: ChatMode) {}
    fun onSelectBot(botId: String) {}
    fun onSaveBot(botId: String?, draft: com.dsh.remote.gateway.BotModeModels.BotDraft) {}
    fun onSaveBotAvatar(botId: String, avatar: com.dsh.remote.gateway.BotModeModels.BotAvatarConfig) {}
    fun onRandomizeBotAvatar(botId: String) {}
    fun onDeleteBot(botId: String) {}
    fun onStopBot(botId: String) {}
    fun onArchiveBotChat(botId: String) {}
    fun onDeleteBotChat(botId: String) {}
    fun onRefreshBotMode() {}
    fun onInstallBotPlugin() {}
    fun onUpdateBotPlugin() {}
    fun onSelectRoom(roomId: String) {}
    fun onSaveRoom(roomId: String?, draft: com.dsh.remote.gateway.BotModeModels.BotRoomDraft) {}
    fun onDeleteRoom(roomId: String) {}
    fun onControlRoom(roomId: String, action: String) {}
    fun onDecideBotApproval(approvalId: String, decision: String) {}
    fun onDecideBotQuestion(questionId: String, answers: kotlinx.serialization.json.JsonObject) {}
    fun onDecideBotScreenHelp(helpId: String, decision: String, note: String) {}
    fun onTakeoverBotScreen(botId: String) {}
    fun onNewSession()
    fun onCloseSidebar()
    fun onFolderToggle(folderId: String)
    fun onSessionClick(sessionId: String)
    fun onSessionPinToggle(sessionId: String)
    fun onSessionRename(sessionId: String, title: String)
    fun onSessionFork(sessionId: String)
    fun onSessionArchive(sessionId: String)
    fun onAccountToggle()
    fun onAccountCollapse() {}
    fun onAccountSelect(index: Int)
    fun onAccountEdit(index: Int) {}
    /** 展开面板顶栏：打开 QuayRemote 中转账号登录 / 云端设备弹窗。 */
    fun onAccountLogin() {}
    /** 展开面板顶栏：退出 QuayRemote 中转账号。 */
    fun onAccountSignOut() {}
    fun onAddConnection()
    fun onSettingsClick()
    fun onCloseSettings() {}
    fun onPickAlbum() {}
    fun onTakePhoto() {}
    fun onPickFile() {}
    fun onRemoveAttachment(id: String) {}
    fun onRetryAttachment(id: String) {}
    /** 输入栏附件预览里点「用其他应用打开」：由上层写临时文件并交给系统 Intent。 */
    fun onOpenAttachmentExternal(id: String) {}
    fun onSelectPermission(preset: String) {}
    fun onExecuteSlashCommand(line: String) {}
    /** `/` 浮层打开：让上层按节流刷新服务端命令 + skill 目录（实时性对齐官方客户端）。 */
    fun onSlashMenuOpen() {}
    fun onOpenFeedback() {}
    /** 顶栏三点二级菜单：打开远程主机文件页（与右侧栏「文件」一致）。 */
    fun onTopBarOpenFiles() {}
    /** 顶栏三点二级菜单：是否提供远程终端 / 产物快捷入口（Codex、Antigravity 等桌面连接）。 */
    fun supportsTopBarRemoteTools(): Boolean = false
    fun onTopBarOpenTerminal() {}
    fun onTopBarOpenArtifacts() {}
    /** 顶栏三点二级菜单：以应用内悬浮窗打开远程主屏幕。 */
    fun onTopBarShowScreen() {}
    fun onBannerClick() {}
    fun onRightSidebarTabSelect(tab: String) {}
    fun onSelectAgentPreset(presetId: String) {}
    /** 打开预设抽屉/手动刷新：向网关重新拉取 `agentPresets/list`。 */
    fun onRefreshAgentPresets() {}
    fun onNewSessionInWorkspace(cwd: String, workspaceId: String = "") {}
    fun onBrowseHostDirectory(path: String? = null) {}
    fun onCreateHostDirectory(parentPath: String, name: String) {}
    fun onCreateWorkspace(path: String) {}
    fun onRenameWorkspace(workspaceId: String, title: String) {}
    fun onDeleteWorkspace(workspaceId: String) {}
    fun onArchiveWorkspace(workspaceId: String, workspaceTitle: String, sessionIds: List<String>) {}
    fun onInterruptCommand(command: com.dsh.remote.gateway.LiveSession.RunningCommandItem) {}
}

// ---- 接 remote 的数据源：UI 只依赖这个接口，不直接依赖 GatewayViewModel ----
// remote 侧由 GatewayViewModel / LiveSession 实现：
// messages 接 LiveSession 的 StateFlow，send 接 DshRpc，流式仍走项目现有的 50ms 渲染泵，
// 不要每 token 重组；Markdown / 工具调用卡片复用 remote 现成的 ui/md/ 渲染。
// 纯 UI 预览时用 initialMessages() 造一个内存实现即可，不用改叶子 UI。
// 状态：本地已接线。入口的 LocalChatReplicaDataSource 就是这个内存实现
// （send 只追加用户消息）；接 remote 时换成 GatewayChatReplicaDataSource。
interface ChatReplicaDataSource {
    val messages: StateFlow<List<ReplicaMessage>>
    val streaming: StateFlow<Boolean>
    suspend fun send(text: String)
    fun cancel()
}

// 只读轨迹流：右侧边栏的数据源，当前是写死的 18 条，
// 接真实数据时把它换成 LiveSession 的轨迹 Flow 即可，UI 不用改。
// 状态：本地已接线。ReplicaRightSidebar 已改接 traceItems 参数
// （默认 defaultTraceItems() 的 18 条）；接 remote 时把 state.traceItems
// 换成 LiveSession 的轨迹 Flow 映射结果。
interface TraceDataSource {
    val traces: Flow<List<TraceItem>>
}
