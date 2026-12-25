package com.dsh.remote.antigravity

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.LocalFirstOverlay
import com.dsh.remote.gateway.MessageAttachment
import com.dsh.remote.gateway.RemoteAgentHostCallbacks
import com.dsh.remote.gateway.RemoteAgentLiveSnapshot
import com.dsh.remote.gateway.RemoteGatewaySessionProvider
import com.dsh.remote.gateway.RemoteHostSnapshotCache
import com.dsh.remote.gateway.RemoteIslandActionHandler
import com.dsh.remote.gateway.RemoteStreamDisplayPump
import com.dsh.remote.gateway.applyQueueOverlay
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.island.ApprovalSeed
import com.dsh.remote.island.PlanStep
import com.dsh.remote.island.RunningSeed
import com.dsh.remote.notify.DshNotificationEvent
import com.dsh.remote.notify.NotificationEventKind
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import com.dsh.remote.ssh.RemoteConnectionPhase
import com.dsh.remote.ssh.RemoteReconnectPolicy
import com.dsh.remote.ssh.SshSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 与官方桌面端 `fetchAvailableModels` 的 5~6 分钟刷新节奏对齐。 */
private const val QUOTA_REFRESH_INTERVAL_MS = 5 * 60 * 1000L

/**
 * Antigravity 桌面版 SSH 会话控制器：
 * - 主路径直连官方 `language_server`（优先挂载运行中桌面 Hub `hub_*.json`，其次常驻 `ls_<hash>.json`），
 *   通过 ConnectRPC (`ConversationService` + `LanguageServerService` + `StreamCascadeReactiveUpdates`) 实现零杀流、零 SQLite 轮询的桌面级实时同步；
 * - 远端仅装了旧 `agy` CLI 无 `language_server` 时自动降级至 [AntigravityAcpClient]；
 * - 由 `GatewayViewModel` 全局托管生命周期，接入流体云一键审批/停止、通知与加密本地快照缓存。
 */
class AntigravityChatController(
    private val hostCallbacks: RemoteAgentHostCallbacks? = null,
    private val snapshotCache: RemoteHostSnapshotCache? = null,
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
) : RemoteIslandActionHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var state by mutableStateOf(AntigravityUiState())
        private set

    private var connectClient: AntigravityConnectClient? = null
    private var acpClient: AntigravityAcpClient? = null
    private var entry: GatewayEntry? = null

    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var healthJob: Job? = null
    private var resumeProbeJob: Job? = null
    private var reactiveStreamJob: Job? = null
    private var bufferedFlushJob: Job? = null
    private var reactiveRefreshJob: Job? = null
    private var reconcileJob: Job? = null
    private var displayPumpJob: Job? = null
    private var prewarmJob: Job? = null
    private var quotaRefreshJob: Job? = null
    private var trajectoryBuffer: AntigravityTrajectoryBuffer? = null
    private var lastCacheSaveAtMs = 0L
    @Volatile private var lastQuotaRefreshAtMs = 0L
    @Volatile private var lastStreamEventAtMs = 0L
    @Volatile private var bufferedFlushDirty = false
    @Volatile private var reactiveRefreshPending = false
    private var terminalReadJob: Job? = null
    private var ptyShell: SshSession.PtyShell? = null

    private fun logWarn(message: String, tr: Throwable? = null) {
        runCatching { android.util.Log.w("AntigravityCtrl", message, tr) }
    }

    // DSH 同款 60fps 匀速吐字泵 + 本地先行意图层
    private val displayPump = RemoteStreamDisplayPump()
    private var authoritativeMessages: List<AntigravityMessage> = emptyList()
    private var hostSessionsRaw: List<AntigravitySessionSummary> = emptyList()
    private val pinnedOverlay = LocalFirstOverlay<String, Boolean>()
    private val titleOverlay = LocalFirstOverlay<String, String>()
    private val archivedOverlay = LocalFirstOverlay<String, Boolean>()
    private val deletedOverlay = LocalFirstOverlay<String, Boolean>()
    private val removedQueueOverlay = LocalFirstOverlay<String, Boolean>()
    private val dismissedApprovalOverlay = LocalFirstOverlay<String, Boolean>()
    private var pendingSendStartedAtMs: Long? = null
    private var pendingFirstTokenBaselineId: String? = null
    private var pendingFirstTokenBaselineLen: Int = 0
    private var sessionOpenStartedAtMs: Long? = null

    private var reconnectAttempt = 0
    private var connectedAtMs = 0L
    @Volatile private var closedByUser = false
    @Volatile private var isForeground = true
    @Volatile private var localPromptInFlight = false
    private val runningSinceBySession = LinkedHashMap<String, Long>()
    private val seenApprovalKeys = LinkedHashSet<String>()

    // ACP 降级分支状态
    private val loadedRunningTools = mutableSetOf<String>()
    private var replayBuffer: MutableList<AntigravityMessage>? = null
    private var replaySessionId: String? = null
    private var replayGeneration = 0
    private var localSeq = 0
    private var turnSeq = 0

    private val defaultModes = listOf(
        AntigravityMode("default", "默认模式", "关键操作前询问授权"),
        AntigravityMode("plan", "计划模式", "先制定方案，不直接修改文件"),
        AntigravityMode("auto", "自动编辑", "自动接受文件修改，命令仍受策略控制"),
        AntigravityMode("yolo", "完全权限", "自动放行全部工具调用"),
    )

    private fun isConnectMode(): Boolean = connectClient != null

    fun connect(target: GatewayEntry, preserveSession: Boolean = false) {
        if (preserveSession && localPromptInFlight && isTransportAlive()) return
        closedByUser = false
        connectJob?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        healthJob?.cancel()
        healthJob = null
        resumeProbeJob?.cancel()
        resumeProbeJob = null
        reactiveStreamJob?.cancel()
        reactiveStreamJob = null
        bufferedFlushJob?.cancel()
        bufferedFlushJob = null
        bufferedFlushDirty = false
        reactiveRefreshJob?.cancel()
        reactiveRefreshJob = null
        reactiveRefreshPending = false
        reconcileJob?.cancel()
        reconcileJob = null
        lastStreamEventAtMs = 0L
        displayPumpJob?.cancel()
        displayPumpJob = null
        prewarmJob?.cancel()
        prewarmJob = null
        quotaRefreshJob?.cancel()
        quotaRefreshJob = null
        trajectoryBuffer = null
        displayPump.reset()
        authoritativeMessages = emptyList()
        if (!preserveSession) {
            pinnedOverlay.clearAll()
            titleOverlay.clearAll()
            archivedOverlay.clearAll()
            deletedOverlay.clearAll()
            removedQueueOverlay.clearAll()
            dismissedApprovalOverlay.clearAll()
            reconnectAttempt = 0
        }
        closeTerminal()
        connectClient?.close()
        connectClient = null
        acpClient?.close()
        acpClient = null
        entry = target

        val cached = if (!preserveSession) snapshotCache?.load(target.id) else null
        val prevSessionId = if (preserveSession) state.activeSessionId else cached?.activeSessionId
        val prevCwd = if (preserveSession) state.activeCwd else cached?.activeCwd
        val prevMessages = if (preserveSession) state.messages else cached?.messages?.map { it.toAgyMessage() }.orEmpty()
        val cachedSessions = if (!preserveSession) cached?.sessions?.map { it.toAgySessionSummary() }.orEmpty() else state.sessions
        val prevModeId = if (preserveSession) state.currentModeId else "default"
        val prevModelId = if (preserveSession) state.currentModelId else null

        val isGw = target.isGatewayRemoteTransport()
        state = if (preserveSession) {
            state.copy(
                phase = RemoteConnectionPhase.RECONNECTING,
                connecting = true,
                connected = false,
                reconnecting = true,
                error = null,
                status = "正在重连 Antigravity…",
                approvals = emptyList(),
            )
        } else {
            AntigravityUiState(
                phase = RemoteConnectionPhase.SSH_CONNECTING,
                connecting = true,
                status = if (isGw) "正在连接 QuayRemote 网关…" else "正在建立 SSH 通道…",
                sessions = cachedSessions,
                activeSessionId = prevSessionId,
                activeCwd = prevCwd,
                messages = prevMessages,
                modes = defaultModes,
                currentModeId = prevModeId,
            )
        }
        publishHostSnapshot(urgent = false)

        connectJob = scope.launch {
            // 优先走官方桌面版 language_server + ConnectRPC（网关模式与 SSH 模式共享）
            val cc = AntigravityConnectClient(target, gatewayProviderFactory)
            connectClient = cc
            try {
                val info = cc.connect { p ->
                    scope.launch {
                        if (connectClient === cc && !state.connected) {
                            val nextPhase = when {
                                p.tunnelDetail.isNotBlank() -> RemoteConnectionPhase.HANDSHAKING
                                p.discoveryDetail.isNotBlank() -> RemoteConnectionPhase.TUNNELING
                                else -> RemoteConnectionPhase.BOOTSTRAPPING
                            }
                            val nextStatus = if (isGw) {
                                when (nextPhase) {
                                    RemoteConnectionPhase.BOOTSTRAPPING -> "正在建立 E2EE 网关会话…"
                                    RemoteConnectionPhase.TUNNELING -> "正在探测宿主机 Antigravity 服务…"
                                    RemoteConnectionPhase.HANDSHAKING -> "正在同步 Antigravity 会话目录…"
                                    else -> "正在连接 QuayRemote 网关…"
                                }
                            } else {
                                when (nextPhase) {
                                    RemoteConnectionPhase.BOOTSTRAPPING -> "正在发现远端桌面 language_server…"
                                    RemoteConnectionPhase.TUNNELING -> "正在建立 SSH 转发并探活…"
                                    RemoteConnectionPhase.HANDSHAKING -> "正在校验 CSRF 与会话目录…"
                                    else -> "正在建立 SSH 通道…"
                                }
                            }
                            state = state.copy(phase = nextPhase, status = nextStatus)
                        }
                    }
                }
                if (connectClient !== cc) return@launch
                onConnectRpcReady(cc, info, prevSessionId, prevCwd, prevMessages, prevModelId, prevModeId)
            } catch (noLs: AntigravityLanguageServerNotFoundException) {
                if (connectClient !== cc) return@launch
                runCatching { cc.close() }
                connectClient = null
                if (isGw) {
                    // 网关模式绝不回退至 SSH-only ACP，直接报出清晰引导提示
                    handleConnectFailure(noLs, preserveSession)
                } else {
                    // SSH 模式下远端无 language_server 时自动降级至保留的 agy acp CLI 模式
                    connectViaAcpFallback(target, prevSessionId, prevCwd, prevMessages, prevModelId, prevModeId)
                }
            } catch (e: Throwable) {
                if (connectClient !== cc) return@launch
                runCatching { cc.close() }
                connectClient = null
                handleConnectFailure(e, preserveSession)
            }
        }
    }

    private suspend fun onConnectRpcReady(
        cc: AntigravityConnectClient,
        info: AntigravityConnectionInfo,
        prevSessionId: String?,
        prevCwd: String?,
        prevMessages: List<AntigravityMessage>,
        prevModelId: String?,
        prevModeId: String?,
    ) {
        reconnectAttempt = 0
        connectedAtMs = System.currentTimeMillis()
        state = state.copy(
            phase = RemoteConnectionPhase.CONNECTED,
            connecting = false,
            connected = true,
            reconnecting = false,
            transportMode = info.transportMode,
            transportNotice = info.notice,
            error = null,
            status = "已连接",
            version = info.version.ifBlank { info.agentName },
            remoteHome = info.remoteHome,
            messages = prevMessages,
            activeSessionId = prevSessionId,
            activeCwd = prevCwd,
            modes = defaultModes,
            currentModeId = prevModeId ?: "default",
            currentModelId = prevModelId ?: state.currentModelId,
        )
        val sessionsRes = runCatching { cc.listSessions() }
        if (connectClient !== cc || !state.connected) return
        val sessions = sessionsRes.getOrDefault(emptyList())
        hostSessionsRaw = sessions
        val mergedSessions = applySessionOverlays(sessions)
        val runningIds = mergedSessions.filter { isRunStateActive(it.runState) }.map { it.id }.toSet()
        runningIds.forEach { runningSinceBySession.putIfAbsent(it, System.currentTimeMillis()) }
        state = state.copy(
            sessions = mergedSessions,
            runningSessionIds = runningIds,
            error = sessionsRes.exceptionOrNull()?.let {
                "读取 Antigravity 会话记录失败：${it.message ?: it.javaClass.simpleName}"
            },
        )
        saveSnapshotToCache()
        publishHostSnapshot(urgent = true)

        // 异步加载模型与 Skills / Workflows，不阻塞主界面
        scope.launch {
            val catalog = runCatching { cc.fetchModelCatalog() }.getOrNull()
            val models = catalog?.models.orEmpty()
            val skills = runCatching { cc.listSkillsAndWorkflows() }.getOrDefault(emptyList())
            if (connectClient === cc && state.connected) {
                if (models.isNotEmpty()) {
                    state = applyModelCatalog(models, catalog?.defaultModelId)
                }
                state = state.copy(skills = skills)
            }
        }

        if (!prevSessionId.isNullOrBlank() && mergedSessions.any { it.id == prevSessionId }) {
            loadAndSubscribeConnectSession(cc, prevSessionId, silent = true)
        }
        if (connectClient === cc && state.connected) {
            startHealthLoop()
            startQuotaRefreshLoop()
            scheduleTopSessionPrewarm(cc)
        }
    }

    private suspend fun connectViaAcpFallback(
        target: GatewayEntry,
        prevSessionId: String?,
        prevCwd: String?,
        prevMessages: List<AntigravityMessage>,
        prevModelId: String?,
        prevModeId: String?,
    ) {
        state = state.copy(status = "未检测到桌面 language_server，降级连接 agy acp…")
        val holder = arrayOfNulls<AntigravityAcpClient>(1)
        val c = AntigravityAcpClient(target, createAcpListener(holder))
        holder[0] = c
        acpClient = c
        try {
            val info = c.connect()
            if (acpClient !== c) return
            reconnectAttempt = 0
            connectedAtMs = System.currentTimeMillis()
            state = state.copy(
                phase = RemoteConnectionPhase.CONNECTED,
                connecting = false,
                connected = true,
                reconnecting = false,
                transportMode = AntigravityTransportMode.ACP_FALLBACK,
                transportNotice = "远端未安装 Antigravity 桌面版，当前处于 CLI ACP 降级模式；安装桌面版后可启用实时同步与完整会话管理",
                error = null,
                status = "已连接（ACP 降级）",
                version = info.version.ifBlank { info.agentName },
                remoteHome = c.remoteHome(),
                messages = prevMessages,
                activeSessionId = prevSessionId,
                activeCwd = prevCwd,
                currentModeId = prevModeId ?: state.currentModeId,
                currentModelId = prevModelId ?: state.currentModelId,
            )
            val sessions = runCatching { c.listSessions() }.getOrDefault(emptyList())
            val models = runCatching { c.listCliModels() }.getOrDefault(emptyList())
            if (acpClient !== c || !state.connected) return
            state = state.copy(
                sessions = sessions,
                models = if (models.isNotEmpty()) models else state.models,
            )
            if (models.isNotEmpty()) {
                state = applyModelCatalog(models)
            }
            saveSnapshotToCache()
            publishHostSnapshot(urgent = true)
        } catch (e: Throwable) {
            if (acpClient !== c) return
            runCatching { c.close() }
            acpClient = null
            handleConnectFailure(e, preserveSession = prevSessionId != null)
        }
    }

    private fun handleConnectFailure(e: Throwable, preserveSession: Boolean) {
        state = state.copy(
            phase = RemoteConnectionPhase.DISCONNECTED,
            connecting = false,
            connected = false,
            reconnecting = false,
            running = false,
            status = "连接失败",
            error = e.message ?: e.javaClass.simpleName,
        )
        publishHostSnapshot(urgent = true)
        if (preserveSession && !closedByUser) scheduleReconnect(e.message ?: "重连失败")
    }

    private fun isTransportAlive(): Boolean =
        connectClient?.isAlive() == true || acpClient?.isAlive() == true

    // ---------------------------------------------------------------------
    // 唤醒探活 + 桌面端后启动无感切换 + 健康保活
    // ---------------------------------------------------------------------

    fun setForeground(inForeground: Boolean) {
        isForeground = inForeground
        if (inForeground) {
            state.activeSessionId?.takeIf { it.isNotBlank() }?.let {
                hostCallbacks?.onClearSessionNotifications(it)
            }
            resumeHealthy()
        } else {
            saveSnapshotToCache()
        }
    }

    fun resumeHealthy() {
        if (closedByUser) return
        val target = entry ?: return
        if (state.connecting || state.reconnecting) return
        val cc = connectClient
        if (cc != null) {
            resumeProbeJob?.cancel()
            resumeProbeJob = scope.launch {
                val healthy = cc.checkHealth(RemoteReconnectPolicy.RESUME_PROBE_TIMEOUT_MS)
                if (connectClient !== cc) return@launch
                if (!healthy) {
                    connect(target, preserveSession = true)
                    return@launch
                }
                // 设计默认决策：仅在回前台唤醒探活且当前挂载的是常驻 LS 且无运行中任务时，检查一次桌面 Hub 是否新启动
                if (cc.currentTransportMode() == AntigravityTransportMode.PERSISTENT_LS && !state.running) {
                    val hubAppeared = runCatching { cc.isDesktopHubNewlyAvailable() }.getOrDefault(false)
                    if (hubAppeared && connectClient === cc && !state.running) {
                        connect(target, preserveSession = true)
                        return@launch
                    }
                }
                refreshSessions()
                val activeId = state.activeSessionId
                if (!activeId.isNullOrBlank()) {
                    refreshConnectTrajectory(cc, activeId)
                    if (reactiveStreamJob?.isActive != true) {
                        val buf = trajectoryBuffer?.takeIf { it.cascadeId == activeId }
                            ?: AntigravityTrajectoryBuffer(activeId).also { trajectoryBuffer = it }
                        subscribeReactiveStream(cc, activeId, buf)
                    }
                }
            }
            return
        }
        val acp = acpClient
        if (acp == null || !state.connected || !acp.isAlive()) {
            connect(target, preserveSession = state.activeSessionId != null || state.messages.isNotEmpty())
        } else {
            refreshSessions()
        }
    }

    private fun startHealthLoop() {
        healthJob?.cancel()
        if (closedByUser) return
        val cc = connectClient ?: return
        healthJob = scope.launch {
            while (!closedByUser && connectClient === cc && state.connected) {
                delay(RemoteReconnectPolicy.HEALTH_CHECK_INTERVAL_MS)
                if (closedByUser || connectClient !== cc || !state.connected) break
                val healthy = cc.checkHealth(RemoteReconnectPolicy.RESUME_PROBE_TIMEOUT_MS)
                if (!healthy && connectClient === cc && state.connected && !closedByUser) {
                    onConnectRpcDisconnected("远端 Antigravity 服务已关闭或网络中断")
                    break
                }
            }
        }
    }

    /**
     * 对齐官方桌面端额度刷新节奏：
     * 官方 language_server 日志中 `fetchAvailableModels` 约每 5~6 分钟刷新一次；
     * 这里在连接期间每 5 分钟拉一次本地模型配置与配额摘要，前台恢复时若已过期也补一次。
     */
    private fun startQuotaRefreshLoop() {
        quotaRefreshJob?.cancel()
        if (closedByUser) return
        val cc = connectClient ?: return
        quotaRefreshJob = scope.launch {
            while (!closedByUser && connectClient === cc && state.connected) {
                delay(QUOTA_REFRESH_INTERVAL_MS)
                if (closedByUser || connectClient !== cc || !state.connected) break
                if (!isForeground) continue
                val catalog = runCatching { cc.fetchModelCatalog() }.getOrNull() ?: continue
                if (closedByUser || connectClient !== cc || !state.connected) break
                if (catalog.models.isNotEmpty()) {
                    state = applyModelCatalog(catalog.models, catalog.defaultModelId)
                }
                lastQuotaRefreshAtMs = System.currentTimeMillis()
            }
        }
    }

    private fun onConnectRpcDisconnected(reason: String) {
        reactiveStreamJob?.cancel()
        reactiveStreamJob = null
        bufferedFlushJob?.cancel()
        bufferedFlushJob = null
        bufferedFlushDirty = false
        reactiveRefreshJob?.cancel()
        reactiveRefreshJob = null
        reactiveRefreshPending = false
        reconcileJob?.cancel()
        reconcileJob = null
        val wasEstablished = state.connected
        if (wasEstablished && connectedAtMs > 0L &&
            System.currentTimeMillis() - connectedAtMs >= RemoteReconnectPolicy.STABLE_SESSION_RESET_MS
        ) {
            reconnectAttempt = 0
        }
        state = state.copy(
            phase = RemoteConnectionPhase.DISCONNECTED,
            connecting = false,
            connected = false,
            reconnecting = false,
            running = false,
            approvals = emptyList(),
            status = "连接已断开",
            error = "与 Antigravity 的连接已断开：$reason",
        )
        publishHostSnapshot(urgent = true)
        if (wasEstablished && !closedByUser) {
            postNotification(
                NotificationEventKind.GATEWAY_STATUS,
                state.activeSessionId.orEmpty(),
                "Antigravity 连接中断",
                "正在自动重新发现并连接…",
                "agy-disc:${entry?.id.orEmpty()}",
            )
            scheduleReconnect(reason)
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (closedByUser) return
        val target = entry ?: return
        val delayMs = RemoteReconnectPolicy.nextDelayMs(reconnectAttempt)
        if (delayMs == null) {
            state = state.copy(
                phase = RemoteConnectionPhase.DISCONNECTED,
                reconnecting = false,
                status = "连接已断开",
                error = "长连接已断开，已自动重试 ${RemoteReconnectPolicy.BACKOFF_DELAYS_MS.size} 次失败：$reason",
            )
            publishHostSnapshot(urgent = true)
            return
        }
        reconnectAttempt++
        reconnectJob?.cancel()
        state = state.copy(
            phase = RemoteConnectionPhase.RECONNECTING,
            reconnecting = true,
            status = "连接中断，${delayMs / 1000}s 后自动重连（$reconnectAttempt/${RemoteReconnectPolicy.BACKOFF_DELAYS_MS.size}）…",
        )
        publishHostSnapshot(urgent = false)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (closedByUser || state.connected || state.connecting) return@launch
            connect(target, preserveSession = true)
        }
    }

    // ---------------------------------------------------------------------
    // ConnectRPC 轨迹加载与实时增量流订阅（StreamAgentStateUpdates 零往返补丁）
    // ---------------------------------------------------------------------

    private suspend fun loadAndSubscribeConnectSession(
        cc: AntigravityConnectClient,
        sessionId: String,
        silent: Boolean = false,
    ) {
        prewarmJob?.cancel()
        prewarmJob = null
        reactiveStreamJob?.cancel()
        reactiveStreamJob = null
        bufferedFlushJob?.cancel()
        bufferedFlushJob = null
        bufferedFlushDirty = false
        reactiveRefreshJob?.cancel()
        reactiveRefreshJob = null
        reactiveRefreshPending = false
        reconcileJob?.cancel()
        reconcileJob = null
        lastStreamEventAtMs = 0L
        displayPumpJob?.cancel()
        displayPumpJob = null
        displayPump.reset()
        pendingSendStartedAtMs = null

        val hostId = entry?.id.orEmpty()
        val openedAt = System.currentTimeMillis()
        sessionOpenStartedAtMs = openedAt

        // L1 内存热缓存 0ms 同步命中；未命中则异步检查 L2 加密磁盘缓存
        val cachedSession = snapshotCache?.loadSessionFromMemory(hostId, sessionId)
            ?: withContext(Dispatchers.IO) { snapshotCache?.loadSession(hostId, sessionId) }
        val cachedMessages = cachedSession?.messages?.map { it.toAgyMessage() }.orEmpty()

        val buffer = AntigravityTrajectoryBuffer(sessionId)
        trajectoryBuffer = buffer
        val cwd = state.sessions.firstOrNull { it.id == sessionId }?.cwd?.takeIf { it.isNotBlank() }
            ?: cachedSession?.cwd?.takeIf { it.isNotBlank() }
            ?: cc.remoteCwd()

        val cacheHit = cachedMessages.isNotEmpty()
        if (cacheHit) {
            authoritativeMessages = cachedMessages
            val lastAssistant = cachedMessages.lastOrNull { it.role == AntigravityRole.ASSISTANT }
            displayPump.seedSettled(lastAssistant?.id, lastAssistant?.text.orEmpty())
            val openMs = (System.currentTimeMillis() - openedAt).coerceAtLeast(0L)
            sessionOpenStartedAtMs = null
            state = state.copy(
                activeSessionId = sessionId,
                activeCwd = cwd,
                messages = cachedMessages,
                loadingSession = false,
                error = null,
                status = "已连接",
                approvals = emptyList(),
                queuedItems = emptyList(),
                latencyMetrics = state.latencyMetrics.copy(
                    lastSessionOpenMs = openMs,
                    lastSessionOpenFromCache = true,
                ),
            )
        } else if (!silent) {
            authoritativeMessages = emptyList()
            state = state.copy(
                activeSessionId = sessionId,
                activeCwd = cwd,
                messages = emptyList(),
                loadingSession = true,
                error = null,
                status = "正在加载会话…",
                approvals = emptyList(),
                queuedItems = emptyList(),
            )
        }
        // 立刻建立实时流（首帧即带完整 PROD_UI 快照），仅在流尚未送达首帧时用 GetCascadeTrajectory 补底
        subscribeReactiveStream(cc, sessionId, buffer)
        refreshConnectTrajectory(cc, sessionId, overwriteExisting = false)
        if (connectClient === cc && state.activeSessionId == sessionId) {
            scope.launch {
                val arts = runCatching { cc.listArtifacts(sessionId) }.getOrDefault(emptyList())
                if (connectClient === cc && state.activeSessionId == sessionId) {
                    state = state.copy(artifacts = arts)
                }
            }
        }
    }

    private suspend fun refreshConnectTrajectory(
        cc: AntigravityConnectClient,
        sessionId: String,
        overwriteExisting: Boolean = true,
    ) {
        val snap = runCatching { cc.getTrajectory(sessionId) }.getOrElse { e ->
            logWarn("getTrajectory($sessionId) failed: ${e.message}", e)
            if (connectClient === cc && state.activeSessionId == sessionId) {
                val hasLiveData = trajectoryBuffer?.takeIf { it.cascadeId == sessionId }?.stepCount()?.let { it > 0 } == true
                if (state.loadingSession || !hasLiveData) {
                    state = state.copy(
                        loadingSession = false,
                        status = if (state.running) "Antigravity 正在工作…" else "已连接",
                        error = "读取会话轨迹失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
            return
        }
        if (connectClient !== cc || state.activeSessionId != sessionId) return
        val buf = trajectoryBuffer?.takeIf { it.cascadeId == sessionId }
            ?: AntigravityTrajectoryBuffer(sessionId).also { trajectoryBuffer = it }
        if (buf.seed(snap, overwriteExisting = overwriteExisting)) {
            applyTrajectorySnapshot(buf.toSnapshot(), fromStream = false)
        }
    }

    private suspend fun refreshIncrementalSteps(
        cc: AntigravityConnectClient,
        sessionId: String,
        buffer: AntigravityTrajectoryBuffer,
    ) {
        val currentCount = buffer.stepCount()
        if (currentCount == 0 || buffer.hasGaps()) {
            refreshConnectTrajectory(cc, sessionId, overwriteExisting = true)
            return
        }
        val earliestRunning = buffer.firstRunningStepIndex()
        val tailBase = (currentCount - 2).coerceAtLeast(0)
        val offset = if (earliestRunning >= 0) minOf(tailBase, earliestRunning) else tailBase
        val tail = runCatching { cc.getTrajectorySteps(sessionId, offset) }.getOrNull()
        if (tail == null || tail.isEmpty()) {
            refreshConnectTrajectory(cc, sessionId, overwriteExisting = true)
            return
        }
        if (connectClient !== cc || state.activeSessionId != sessionId) return
        val changed = buffer.applyIncrementalSteps(offset, tail)
        // 若增量返回中已无运行中步骤且总长度可能缩短/已结束，补一次全量轨迹同步最新 status/fullyIdle
        val tailStillRunning = tail.any { step ->
            val st = step.agsStr("status")?.uppercase().orEmpty()
            st.contains("RUNNING") || st.contains("PENDING") || st.contains("GENERATING")
        }
        if (state.running && !tailStillRunning) {
            refreshConnectTrajectory(cc, sessionId, overwriteExisting = true)
            return
        }
        if (changed) {
            applyTrajectorySnapshot(buffer.toSnapshot(), fromStream = true)
        }
    }

    private fun ensureDisplayPumpRunning() {
        if (displayPumpJob?.isActive == true) return
        if (!displayPump.hasPendingWork()) return
        displayPumpJob = scope.launch {
            while (!closedByUser && state.connected) {
                delay(16L)
                val step = displayPump.stepFrame()
                if (step.changed || step.settled) {
                    val projected = projectMessagesWithPump(authoritativeMessages)
                    state = state.copy(messages = projected)
                }
                if (!step.hasMoreWork) break
            }
            displayPumpJob = null
        }
    }

    private fun projectMessagesWithPump(source: List<AntigravityMessage>): List<AntigravityMessage> {
        val targetId = displayPump.activeTargetId() ?: return source
        return source.map { msg ->
            if (msg.id == targetId) {
                val vis = displayPump.visibleTextFor(msg.id, msg.text)
                if (vis.length != msg.text.length) msg.copy(text = vis) else msg
            } else msg
        }
    }

    private fun applyTrajectorySnapshot(
        snap: AntigravityConnectClient.TrajectorySnapshot,
        fromStream: Boolean,
    ) {
        val sessionId = snap.cascadeId
        val mappedRaw = parseCascadeTrajectorySteps(snap)
        val wasRunning = state.running
        val statusUpper = snap.status.uppercase()
        val statusExplicitlyIdle = statusUpper.contains("IDLE") ||
            statusUpper.contains("COMPLETED") ||
            statusUpper.contains("DONE") ||
            statusUpper.contains("FAILED") ||
            statusUpper.contains("CANCEL")
        val isRunning = when {
            isRunStateActive(snap.status) -> true
            statusExplicitlyIdle -> false
            else -> mappedRaw.messages.any { it.running }
        }
        val mapped = if (!isRunning && mappedRaw.messages.any { it.running }) {
            mappedRaw.copy(messages = mappedRaw.messages.map { if (it.running) it.copy(running = false) else it })
        } else {
            mappedRaw
        }
        if (isRunning) runningSinceBySession.putIfAbsent(sessionId, System.currentTimeMillis())
        else runningSinceBySession.remove(sessionId)
        val startedAtMs = if (isRunning) runningSinceBySession[sessionId] else null

        val dismissedApprovals = dismissedApprovalOverlay.snapshot().keys
        val visibleApprovals = mapped.approvals.filterNot { it.stableId in dismissedApprovals }
        val removedQueueIds = removedQueueOverlay.snapshot().keys
        val visibleQueue = applyQueueOverlay(mapped.queuedItems, removedQueueIds, emptySet(), emptyMap())

        val prevCount = authoritativeMessages.size
        val hadMessagesBefore = authoritativeMessages.isNotEmpty()
        authoritativeMessages = mapped.messages

        val lastAssistant = mapped.messages.lastOrNull { it.role == AntigravityRole.ASSISTANT }
        if (!hadMessagesBefore && !fromStream) {
            displayPump.seedSettled(lastAssistant?.id, lastAssistant?.text.orEmpty())
        } else if (lastAssistant != null) {
            if (isRunning || displayPump.activeTargetId() == lastAssistant.id) {
                displayPump.pushFullText(lastAssistant.id, lastAssistant.text, isRunning)
            } else {
                displayPump.seedSettled(lastAssistant.id, lastAssistant.text)
            }
            if (!isRunning) displayPump.markRunFinished()
        } else if (!isRunning) {
            displayPump.markRunFinished()
        }
        if (mapped.messages.size != prevCount || visibleApprovals.size != state.approvals.size) {
            displayPump.markUrgent()
        }

        var nextMetrics = state.latencyMetrics
        val openStart = sessionOpenStartedAtMs
        if (openStart != null) {
            sessionOpenStartedAtMs = null
            nextMetrics = nextMetrics.copy(
                lastSessionOpenMs = (System.currentTimeMillis() - openStart).coerceAtLeast(0L),
                lastSessionOpenFromCache = false,
            )
        }
        val sendStart = pendingSendStartedAtMs
        if (sendStart != null && lastAssistant != null) {
            val advanced = lastAssistant.id != pendingFirstTokenBaselineId ||
                lastAssistant.text.length > pendingFirstTokenBaselineLen
            if (advanced && lastAssistant.text.isNotEmpty()) {
                pendingSendStartedAtMs = null
                nextMetrics = nextMetrics.copy(
                    lastFirstTokenMs = (System.currentTimeMillis() - sendStart).coerceAtLeast(0L),
                )
            }
        }

        val projectedMessages = projectMessagesWithPump(mapped.messages)
        val nextRunningIds = if (isRunning) state.runningSessionIds + sessionId else state.runningSessionIds - sessionId
        state = state.copy(
            loadingSession = false,
            messages = projectedMessages,
            approvals = visibleApprovals,
            queuedItems = visibleQueue,
            todos = mapped.todos,
            running = isRunning,
            runningStartedAtMs = startedAtMs,
            runningSessionIds = nextRunningIds,
            status = if (isRunning) "Antigravity 正在工作…" else "已连接",
            error = null,
            latencyMetrics = nextMetrics,
        )
        ensureDisplayPumpRunning()
        saveActiveSessionToMemoryCache()

        // 对新出现的审批推送系统通知
        for (appr in visibleApprovals) {
            if (seenApprovalKeys.add(appr.stableId)) {
                postNotification(
                    NotificationEventKind.APPROVAL,
                    sessionId,
                    "Antigravity 请求授权：${appr.title}",
                    appr.detail.lineSequence().firstOrNull().orEmpty().take(120),
                    "agy-appr:${appr.stableId}",
                )
            }
        }
        if (wasRunning && !isRunning) {
            postNotification(
                NotificationEventKind.COMPLETED,
                sessionId,
                "Antigravity 已完成回复",
                activeSessionTitle(),
                "agy-done:$sessionId:${snap.numTotalSteps}",
            )
            refreshSessions()
        }
        val now = System.currentTimeMillis()
        // 流式高频更新时 3s 节流落盘，避免每次 token 都触发主线程拷贝与 AES-GCM 加密写盘竞争
        if (!fromStream || !isRunning || now - lastCacheSaveAtMs >= 3_000L) {
            lastCacheSaveAtMs = now
            saveSnapshotToCache()
        }
        publishHostSnapshot(urgent = visibleApprovals.isNotEmpty() || (wasRunning != isRunning))
    }

    private fun scheduleTopSessionPrewarm(cc: AntigravityConnectClient) {
        val cache = snapshotCache ?: return
        val hostId = entry?.id ?: return
        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            delay(800L)
            val candidates = state.sessions
                .asSequence()
                .filter { !it.archived && it.id != state.activeSessionId }
                .take(3)
                .toList()
            var warmed = 0
            for (cand in candidates) {
                if (closedByUser || connectClient !== cc || !state.connected || state.running) break
                if (cache.hasSessionInMemory(hostId, cand.id)) {
                    warmed++
                    continue
                }
                val snap = runCatching { cc.getTrajectory(cand.id) }.getOrNull()
                if (snap != null) {
                    val mapped = parseCascadeTrajectorySteps(snap)
                    if (mapped.messages.isNotEmpty()) {
                        cache.saveSession(
                            hostId,
                            RemoteHostSnapshotCache.SessionTranscriptSnapshot(
                                sessionId = cand.id,
                                cwd = cand.cwd,
                                messages = mapped.messages.map { it.toCachedMessage() },
                            ),
                        )
                        warmed++
                    }
                }
                delay(300L)
            }
            if (warmed > 0 && connectClient === cc && state.connected) {
                scope.launch {
                    state = state.copy(latencyMetrics = state.latencyMetrics.copy(prewarmedCount = warmed))
                }
            }
        }
    }

    private fun scheduleBufferedUiFlush(
        cc: AntigravityConnectClient,
        sessionId: String,
        buffer: AntigravityTrajectoryBuffer,
    ) {
        bufferedFlushDirty = true
        scope.launch {
            if (bufferedFlushJob?.isActive == true) return@launch
            bufferedFlushJob = scope.launch {
                while (bufferedFlushDirty && connectClient === cc && state.activeSessionId == sessionId && !closedByUser) {
                    bufferedFlushDirty = false
                    delay(40L)
                    if (connectClient === cc && state.activeSessionId == sessionId) {
                        applyTrajectorySnapshot(buffer.toSnapshot(), fromStream = true)
                    }
                }
            }
        }
    }

    private fun scheduleReactiveNetworkRefresh(
        cc: AntigravityConnectClient,
        sessionId: String,
        buffer: AntigravityTrajectoryBuffer,
        delayMs: Long = 100L,
        fullRefresh: Boolean = false,
    ) {
        reactiveRefreshPending = true
        scope.launch {
            if (reactiveRefreshJob?.isActive == true) return@launch
            reactiveRefreshJob = scope.launch {
                var nextFull = fullRefresh
                while (reactiveRefreshPending && connectClient === cc && state.activeSessionId == sessionId && !closedByUser) {
                    reactiveRefreshPending = false
                    if (delayMs > 0L) delay(delayMs)
                    if (connectClient !== cc || state.activeSessionId != sessionId) break
                    if (nextFull) {
                        refreshConnectTrajectory(cc, sessionId, overwriteExisting = true)
                        nextFull = false
                    } else {
                        refreshIncrementalSteps(cc, sessionId, buffer)
                    }
                }
            }
        }
    }

    /**
     * 活跃轮次对账看门狗：流正常推送时不发额外请求；
     * 若处于运行中且连续 >= 4s 未收到任何流帧（静默假死 / 未识别帧结构 / 长命令无增量），
     * 自动向 language_server 对账一次全量 PROD_UI 轨迹，防止手机端停在旧步骤。
     */
    private fun startStallReconcileLoop(
        cc: AntigravityConnectClient,
        sessionId: String,
        buffer: AntigravityTrajectoryBuffer,
    ) {
        reconcileJob?.cancel()
        reconcileJob = scope.launch {
            while (!closedByUser && connectClient === cc && state.connected && state.activeSessionId == sessionId) {
                delay(2_000L)
                if (closedByUser || connectClient !== cc || !state.connected || state.activeSessionId != sessionId) break
                if (!isForeground) continue
                val now = System.currentTimeMillis()
                val silentMs = now - lastStreamEventAtMs
                val shouldReconcile = (state.running && silentMs >= 4_000L) ||
                    (buffer.hasGaps() && silentMs >= 1_500L)
                if (shouldReconcile) {
                    lastStreamEventAtMs = now
                    refreshConnectTrajectory(cc, sessionId, overwriteExisting = true)
                }
            }
        }
    }

    private fun subscribeReactiveStream(
        cc: AntigravityConnectClient,
        sessionId: String,
        buffer: AntigravityTrajectoryBuffer,
    ) {
        reactiveStreamJob?.cancel()
        lastStreamEventAtMs = System.currentTimeMillis()
        startStallReconcileLoop(cc, sessionId, buffer)
        reactiveStreamJob = scope.launch(Dispatchers.IO) {
            var retry = 0
            var useLegacyReactive = false
            while (!closedByUser && connectClient === cc && state.connected && state.activeSessionId == sessionId) {
                try {
                    if (!useLegacyReactive) {
                        cc.streamAgentStateUpdates(
                            cascadeId = sessionId,
                            onUpdate = { frame ->
                                val applied = buffer.applyAgentStateUpdate(frame)
                                if (applied) {
                                    lastStreamEventAtMs = System.currentTimeMillis()
                                    scheduleBufferedUiFlush(cc, sessionId, buffer)
                                } else {
                                    // 收到未知结构的流帧：触发一次全量轨迹对账，避免静默漏更新
                                    scheduleReactiveNetworkRefresh(cc, sessionId, buffer, delayMs = 150L, fullRefresh = true)
                                }
                            },
                            onReactiveTick = { _ ->
                                lastStreamEventAtMs = System.currentTimeMillis()
                                scheduleReactiveNetworkRefresh(cc, sessionId, buffer, delayMs = 100L, fullRefresh = false)
                            },
                        )
                    } else {
                        cc.streamCascadeReactiveUpdates(sessionId) { _ ->
                            lastStreamEventAtMs = System.currentTimeMillis()
                            scheduleReactiveNetworkRefresh(cc, sessionId, buffer, delayMs = 120L, fullRefresh = false)
                        }
                    }
                    retry = 0
                    // 流正常结束（EOF / kind=end）时立刻补拉一次最新轨迹，防止重订阅窗口内丢步骤或漏结束态
                    if (!closedByUser && connectClient === cc && state.activeSessionId == sessionId) {
                        scheduleReactiveNetworkRefresh(cc, sessionId, buffer, delayMs = 0L, fullRefresh = true)
                    }
                    delay(400L)
                } catch (e: Throwable) {
                    if (closedByUser || connectClient !== cc || state.activeSessionId != sessionId) break
                    val msg = e.message.orEmpty()
                    logWarn("reactive stream error (legacy=$useLegacyReactive, sid=$sessionId): $msg", e)
                    if (!useLegacyReactive && (msg.contains("HTTP 404") || msg.contains("unimplemented", ignoreCase = true))) {
                        useLegacyReactive = true
                        retry = 0
                        continue
                    }
                    val ok = cc.checkHealth(RemoteReconnectPolicy.RESUME_PROBE_TIMEOUT_MS)
                    if (!ok) {
                        scope.launch { onConnectRpcDisconnected("实时流通道已断开") }
                        break
                    }
                    // 断流重试期间立刻做一次全量轨迹同步，修复旧步骤与运行状态
                    scheduleReactiveNetworkRefresh(cc, sessionId, buffer, delayMs = 0L, fullRefresh = true)
                    retry++
                    delay((retry.coerceAtMost(4) * 600L))
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 会话 CRUD（新建 / 打开 / 置顶 / 重命名 / 分支 / 归档 / 删除）
    // ---------------------------------------------------------------------

    /**
     * 新建会话的默认工作目录：优先当前会话 cwd，其次最近一条有效工作区的会话，最后才回落到远端 home。
     * 避免「+」新建把会话落到 $HOME，从而与桌面工作区拆成两个同名文件夹。
     */
    private fun defaultSessionCwd(): String? =
        state.activeCwd?.takeIf { it.isNotBlank() }
            ?: state.sessions.firstOrNull { !it.archived && it.cwd.isNotBlank() }?.cwd

    fun newSession(cwdOverride: String? = null) {
        if (!state.connected) return
        val cc = connectClient
        if (cc != null) {
            scope.launch {
                val targetCwd = cwdOverride?.trim()?.takeIf { it.isNotBlank() }?.let { cc.resolveCwd(it) }
                    ?: defaultSessionCwd()?.let { cc.resolveCwd(it) }
                    ?: cc.remoteCwd()
                state = state.copy(status = "正在创建会话…", error = null)
                runCatching { cc.startCascade(targetCwd) }
                    .onSuccess { newId ->
                        state = state.copy(
                            activeSessionId = newId,
                            activeCwd = targetCwd,
                            messages = emptyList(),
                            approvals = emptyList(),
                            queuedItems = emptyList(),
                            todos = emptyList(),
                            artifacts = emptyList(),
                            running = false,
                            loadingSession = false,
                            status = "已连接",
                        )
                        val buf = AntigravityTrajectoryBuffer(newId).also { trajectoryBuffer = it }
                        subscribeReactiveStream(cc, newId, buf)
                        refreshSessions()
                        saveSnapshotToCache()
                        publishHostSnapshot(urgent = false)
                    }
                    .onFailure { e ->
                        state = state.copy(status = "已连接", error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                    }
            }
            return
        }
        val acp = acpClient ?: return
        if (localPromptInFlight) return
        scope.launch {
            val targetCwd = cwdOverride?.trim()?.takeIf { it.isNotBlank() }?.let { acp.resolveCwd(it) }
                ?: defaultSessionCwd()?.let { acp.resolveCwd(it) }
                ?: acp.remoteCwd()
            state = state.copy(status = "正在创建会话…", error = null)
            runCatching { acp.newSession(targetCwd) }
                .onSuccess { info ->
                    turnSeq = 0
                    val nextModels = if (info.models.isNotEmpty()) info.models else state.models
                    val selection = resolveAntigravitySelection(
                        models = nextModels,
                        rawModelId = state.currentModelId ?: info.currentModelId,
                        preferredSuffix = state.currentThinkingSuffix,
                    )
                    state = state.copy(
                        activeSessionId = info.sessionId,
                        activeCwd = targetCwd,
                        messages = emptyList(),
                        approvals = emptyList(),
                        running = false,
                        status = "已连接",
                        models = nextModels,
                        modes = if (info.modes.isNotEmpty()) info.modes else state.modes,
                        currentModelId = selection?.modelId ?: state.currentModelId ?: info.currentModelId,
                        currentThinkingSuffix = selection?.thinkingSuffix ?: state.currentThinkingSuffix,
                        currentModeId = info.currentModeId ?: state.currentModeId,
                    )
                    refreshSessions()
                }
                .onFailure { e ->
                    state = state.copy(status = "已连接", error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                }
        }
    }

    fun openSession(sessionId: String) {
        if (!state.connected) return
        hostCallbacks?.onClearSessionNotifications(sessionId)
        val cc = connectClient
        if (cc != null) {
            scope.launch { loadAndSubscribeConnectSession(cc, sessionId, silent = false) }
            return
        }
        val acp = acpClient ?: return
        if (localPromptInFlight) return
        loadedRunningTools.clear()
        val gen = ++replayGeneration
        replaySessionId = sessionId
        replayBuffer = mutableListOf()
        scope.launch {
            val cwd = state.sessions.firstOrNull { it.id == sessionId }?.cwd ?: acp.remoteCwd()
            state = state.copy(
                status = "正在加载会话…",
                error = null,
                activeSessionId = sessionId,
                activeCwd = cwd,
                messages = emptyList(),
                approvals = emptyList(),
                loadingSession = true,
            )
            turnSeq = 0
            localSeq = 0
            runCatching { acp.loadSession(sessionId, cwd) }
                .onSuccess { info ->
                    if (gen != replayGeneration || acpClient !== acp) return@onSuccess
                    val loaded = replayBuffer.orEmpty().toList()
                    replayBuffer = null
                    replaySessionId = null
                    val nextModels = if (info.models.isNotEmpty()) info.models else state.models
                    val selection = resolveAntigravitySelection(
                        models = nextModels,
                        rawModelId = info.currentModelId ?: state.currentModelId,
                        preferredSuffix = state.currentThinkingSuffix,
                    )
                    state = state.copy(
                        loadingSession = false,
                        status = "已连接",
                        models = nextModels,
                        modes = if (info.modes.isNotEmpty()) info.modes else state.modes,
                        currentModelId = selection?.modelId ?: info.currentModelId ?: state.currentModelId,
                        currentThinkingSuffix = selection?.thinkingSuffix ?: state.currentThinkingSuffix,
                        currentModeId = info.currentModeId ?: state.currentModeId,
                        messages = loaded.map { it.copy(running = false) },
                    )
                    saveSnapshotToCache()
                }
                .onFailure { e ->
                    if (gen != replayGeneration) return@onFailure
                    replayBuffer = null
                    replaySessionId = null
                    state = state.copy(
                        loadingSession = false,
                        status = "已连接",
                        error = "读取会话记录失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
        }
    }

    private fun applySessionOverlays(raw: List<AntigravitySessionSummary>): List<AntigravitySessionSummary> =
        mergeAntigravitySessionsWithOverlay(
            host = raw,
            pinned = pinnedOverlay.snapshot(),
            titles = titleOverlay.snapshot(),
            archived = archivedOverlay.snapshot(),
            deletedIds = deletedOverlay.snapshot().keys,
        )

    fun togglePinSession(sessionId: String) {
        val cc = connectClient ?: return
        val cur = state.sessions.firstOrNull { it.id == sessionId } ?: return
        val nextPinned = !cur.pinned
        val seq = pinnedOverlay.put(sessionId, nextPinned)
        state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
        scope.launch {
            runCatching { cc.updateConversation(sessionId, pinned = nextPinned) }
                .onSuccess {
                    hostSessionsRaw = hostSessionsRaw.map { if (it.id == sessionId) it.copy(pinned = nextPinned) else it }
                    pinnedOverlay.clear(sessionId, seq)
                    state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
                }
                .onFailure {
                    pinnedOverlay.clear(sessionId, seq)
                    state = state.copy(
                        sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }),
                        error = "置顶失败：${it.message}",
                    )
                }
        }
    }

    fun renameSession(sessionId: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val cc = connectClient ?: return
        val seq = titleOverlay.put(sessionId, clean)
        state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
        scope.launch {
            runCatching { cc.updateConversation(sessionId, title = clean) }
                .onSuccess {
                    hostSessionsRaw = hostSessionsRaw.map { if (it.id == sessionId) it.copy(title = clean) else it }
                    titleOverlay.clear(sessionId, seq)
                    state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
                }
                .onFailure {
                    titleOverlay.clear(sessionId, seq)
                    state = state.copy(
                        sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }),
                        error = "重命名失败：${it.message}",
                    )
                }
        }
    }

    fun archiveSession(sessionId: String) {
        val cc = connectClient ?: return
        val cur = state.sessions.firstOrNull { it.id == sessionId } ?: return
        val nextArchived = !cur.archived
        val seq = archivedOverlay.put(sessionId, nextArchived)
        state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
        scope.launch {
            runCatching { cc.updateConversation(sessionId, archived = nextArchived) }
                .onSuccess {
                    hostSessionsRaw = hostSessionsRaw.map { if (it.id == sessionId) it.copy(archived = nextArchived) else it }
                    archivedOverlay.clear(sessionId, seq)
                    state = state.copy(sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }))
                }
                .onFailure {
                    archivedOverlay.clear(sessionId, seq)
                    state = state.copy(
                        sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }),
                        error = "归档操作失败：${it.message}",
                    )
                }
        }
    }

    fun forkSession(sessionId: String) {
        val cc = connectClient ?: return
        val cwd = state.sessions.firstOrNull { it.id == sessionId }?.cwd ?: state.activeCwd
        scope.launch {
            state = state.copy(status = "正在创建分支会话…", error = null)
            runCatching { cc.forkConversation(sessionId, cwd) }
                .onSuccess { newId ->
                    refreshSessions()
                    openSession(newId)
                }
                .onFailure { state = state.copy(status = "已连接", error = "创建分支失败：${it.message}") }
        }
    }

    fun deleteSession(sessionId: String) {
        val cc = connectClient ?: return
        val seq = deletedOverlay.put(sessionId, true)
        val cleared = state.activeSessionId == sessionId
        if (cleared) {
            displayPump.reset()
            authoritativeMessages = emptyList()
        }
        state = state.copy(
            sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }),
            activeSessionId = if (cleared) null else state.activeSessionId,
            messages = if (cleared) emptyList() else state.messages,
        )
        scope.launch {
            runCatching { cc.deleteConversation(sessionId) }
                .onSuccess {
                    hostSessionsRaw = hostSessionsRaw.filterNot { it.id == sessionId }
                    deletedOverlay.clear(sessionId, seq)
                    entry?.id?.let { hid -> scope.launch(Dispatchers.IO) { snapshotCache?.deleteSession(hid, sessionId) } }
                    state = state.copy(sessions = applySessionOverlays(hostSessionsRaw))
                    saveSnapshotToCache()
                }
                .onFailure {
                    deletedOverlay.clear(sessionId, seq)
                    state = state.copy(
                        sessions = applySessionOverlays(hostSessionsRaw.ifEmpty { state.sessions }),
                        error = "删除会话失败：${it.message}",
                    )
                }
        }
    }

    fun removeQueuedStep(itemId: String) {
        val cc = connectClient ?: return
        val sessionId = state.activeSessionId ?: return
        val stepIndex = itemId.removePrefix("agy-q-").toIntOrNull() ?: return
        val seq = removedQueueOverlay.put(itemId, true)
        state = state.copy(
            queuedItems = applyQueueOverlay(state.queuedItems, removedQueueOverlay.snapshot().keys, emptySet(), emptyMap()),
        )
        scope.launch {
            runCatching { cc.deleteQueuedStep(sessionId, stepIndex) }
                .onSuccess {
                    removedQueueOverlay.clear(itemId, seq)
                    refreshConnectTrajectory(cc, sessionId)
                }
                .onFailure {
                    removedQueueOverlay.clear(itemId, seq)
                    state = state.copy(error = "取消排队失败：${it.message}")
                    refreshConnectTrajectory(cc, sessionId)
                }
        }
    }

    // ---------------------------------------------------------------------
    // 发送 / 运行中排队 / 取消 / 审批 / 模型与模式
    // ---------------------------------------------------------------------

    suspend fun uploadAttachment(fileName: String, bytes: ByteArray): String {
        connectClient?.let { return it.uploadAttachment(fileName, bytes) }
        acpClient?.let { return it.uploadAttachment(fileName, bytes) }
        throw IllegalStateException("Antigravity 尚未连接")
    }

    fun send(text: String, attachments: List<RemoteAttachmentPayload> = emptyList()) {
        val content = text.trim()
        if ((content.isEmpty() && attachments.isEmpty()) || !state.connected) return
        val cc = connectClient
        if (cc != null) {
            prewarmJob?.cancel()
            prewarmJob = null
            scope.launch {
                val sid = state.activeSessionId ?: runCatching {
                    val targetCwd = defaultSessionCwd()?.let { cc.resolveCwd(it) } ?: cc.remoteCwd()
                    val created = cc.startCascade(targetCwd)
                    authoritativeMessages = emptyList()
                    displayPump.reset()
                    state = state.copy(activeSessionId = created, activeCwd = targetCwd, messages = emptyList())
                    val buf = AntigravityTrajectoryBuffer(created).also { trajectoryBuffer = it }
                    subscribeReactiveStream(cc, created, buf)
                    created
                }.getOrElse { e ->
                    state = state.copy(error = "创建会话失败：${e.message}")
                    return@launch
                }
                val lastA = authoritativeMessages.lastOrNull { it.role == AntigravityRole.ASSISTANT }
                pendingSendStartedAtMs = System.currentTimeMillis()
                pendingFirstTokenBaselineId = lastA?.id
                pendingFirstTokenBaselineLen = lastA?.text?.length ?: 0
                val optimisticId = "agy-pending-${++localSeq}"
                val bubbleAtts = RemoteAttachmentHelper.toMessageAttachments(attachments)
                val sentAt = System.currentTimeMillis()
                runningSinceBySession[sid] = sentAt
                state = state.copy(
                    running = true,
                    runningStartedAtMs = sentAt,
                    runningSessionIds = state.runningSessionIds + sid,
                    status = "Antigravity 正在工作…",
                    error = null,
                    ownSendEpoch = state.ownSendEpoch + 1L,
                    messages = state.messages + AntigravityMessage(
                        id = optimisticId,
                        role = AntigravityRole.USER,
                        text = RemoteAttachmentHelper.displayTextForBubble(content, attachments),
                        pending = true,
                        attachments = bubbleAtts,
                    ),
                )
                publishHostSnapshot(urgent = true)
                runCatching {
                    cc.sendUserMessage(
                        cascadeId = sid,
                        text = content,
                        attachments = attachments,
                        modelId = resolveSendModelId(),
                        modeId = state.currentModeId,
                    )
                }.onSuccess {
                    val buf = trajectoryBuffer?.takeIf { it.cascadeId == sid }
                    if (buf != null && buf.stepCount() > 0) {
                        refreshIncrementalSteps(cc, sid, buf)
                    } else {
                        refreshConnectTrajectory(cc, sid, overwriteExisting = false)
                    }
                    refreshSessions()
                }.onFailure { e ->
                    pendingSendStartedAtMs = null
                    state = state.copy(
                        messages = state.messages.filterNot { it.id == optimisticId } +
                            AntigravityMessage("agy-err-${System.nanoTime()}", AntigravityRole.ERROR, "发送失败：${e.message}"),
                        running = false,
                        status = "已连接",
                    )
                    publishHostSnapshot(urgent = true)
                }
            }
            return
        }
        // ACP 降级分支
        val acp = acpClient ?: return
        if (state.running) return
        scope.launch {
            val sid = state.activeSessionId ?: runCatching {
                val info = acp.newSession(
                    defaultSessionCwd()?.let { acp.resolveCwd(it) } ?: acp.remoteCwd(),
                )
                state = state.copy(activeSessionId = info.sessionId, messages = emptyList())
                info.sessionId
            }.getOrElse { e ->
                state = state.copy(error = "创建会话失败：${e.message}")
                return@launch
            }
            dispatchAcpPrompt(acp, sid, content, attachments)
        }
    }

    fun executeSlashCommand(line: String) {
        val trimmed = line.trim()
        when (trimmed.substringBefore(' ').lowercase()) {
            "/new", "/clear" -> newSession(state.activeCwd)
            "/fork" -> state.activeSessionId?.let { forkSession(it) }
            else -> send(trimmed)
        }
    }

    private suspend fun dispatchAcpPrompt(
        acp: AntigravityAcpClient,
        sessionId: String,
        content: String,
        attachments: List<RemoteAttachmentPayload>,
    ) {
        turnSeq++
        localSeq++
        val optimisticId = "agy-pending-$localSeq"
        localPromptInFlight = true
        state = state.copy(
            running = true,
            runningSessionIds = state.runningSessionIds + sessionId,
            error = null,
            status = "Antigravity 正在工作…",
            messages = state.messages + AntigravityMessage(
                id = optimisticId,
                role = AntigravityRole.USER,
                text = RemoteAttachmentHelper.displayTextForBubble(content, attachments),
                pending = true,
                attachments = RemoteAttachmentHelper.toMessageAttachments(attachments),
            ),
        )
        try {
            acp.prompt(sessionId, content, attachments)
            state = state.copy(
                running = false,
                runningSessionIds = state.runningSessionIds - sessionId,
                status = "已连接",
                messages = state.messages.map { it.copy(pending = false, running = false) },
            )
            refreshSessions()
        } catch (e: Throwable) {
            state = state.copy(
                running = false,
                runningSessionIds = state.runningSessionIds - sessionId,
                status = "已连接",
                messages = state.messages.filterNot { it.id == optimisticId && it.pending } +
                    AntigravityMessage("agy-err-${System.nanoTime()}", AntigravityRole.ERROR, "发送失败：${e.message}"),
            )
        } finally {
            localPromptInFlight = false
        }
    }

    fun cancel() {
        val sessionId = state.activeSessionId ?: return
        val cc = connectClient
        if (cc != null) {
            scope.launch {
                state = state.copy(status = "正在停止…")
                runCatching { cc.cancelCascade(sessionId) }
                    .onFailure { state = state.copy(error = "停止失败：${it.message}") }
                refreshConnectTrajectory(cc, sessionId)
            }
            return
        }
        acpClient?.cancel(sessionId)
        state = state.copy(status = "正在停止…")
    }

    /**
     * 选择基础模型与思考档位：
     * - 模型选择只切换基础模型，思考档位由模型声明的 `thinkingLevels` 自动适配；
     * - 发送时再解析成对应变体的模型标识（`MODEL_PLACEHOLDER_*` 或 ACP 模型 id）。
     */
    fun selectModel(modelId: String, thinkingSuffix: String? = null) {
        val models = state.models
        val baseMatch = models.firstOrNull { it.id == modelId }
        val variantMatch = if (baseMatch == null) {
            models.firstNotNullOfOrNull { m ->
                m.variants.firstOrNull { it.modelToken == modelId || it.modelId == modelId }
                    ?.let { m to it }
            }
        } else {
            null
        }
        val model = baseMatch ?: variantMatch?.first
        val baseId: String
        val suffix: String?
        if (model != null) {
            baseId = model.id
            val requested = thinkingSuffix?.takeIf { it.isNotBlank() }
            suffix = requested?.takeIf { s -> model.thinkingLevels.any { it.suffix == s } }
                ?: variantMatch?.second?.suffix?.takeIf { it.isNotBlank() }
                ?: model.defaultThinkingSuffix
                ?: model.thinkingLevels.firstOrNull()?.suffix
        } else {
            baseId = modelId
            suffix = thinkingSuffix?.takeIf { it.isNotBlank() }
        }
        state = state.copy(
            currentModelId = baseId,
            currentThinkingSuffix = suffix,
            error = null,
        )
        val acp = acpClient ?: return
        val sid = state.activeSessionId ?: return
        val token = model?.modelTokenFor(suffix) ?: baseId
        scope.launch { runCatching { acp.setModel(sid, token) } }
    }

    private fun applyModelCatalog(
        models: List<AntigravityModel>,
        defaultModelId: String? = null,
    ): AntigravityUiState {
        if (models.isEmpty()) return state
        val resolved = resolveAntigravitySelection(
            models = models,
            rawModelId = state.currentModelId,
            preferredSuffix = state.currentThinkingSuffix,
        )
        val fallback = models.firstOrNull { it.id == defaultModelId }
            ?: models.firstOrNull { it.isDefault }
            ?: models.firstOrNull()
        return state.copy(
            models = models,
            currentModelId = resolved?.modelId ?: fallback?.id ?: state.currentModelId,
            currentThinkingSuffix = resolved?.thinkingSuffix
                ?: fallback?.defaultThinkingSuffix
                ?: state.currentThinkingSuffix,
        )
    }

    private fun resolveSendModelId(): String? {
        val currentId = state.currentModelId?.takeIf { it.isNotBlank() } ?: return null
        val model = state.models.firstOrNull { it.id == currentId }
            ?: state.models.firstOrNull { m ->
                m.variants.any { it.modelToken == currentId || it.modelId == currentId }
            }
        return model?.modelTokenFor(state.currentThinkingSuffix)?.takeIf { it.isNotBlank() }
            ?: currentId
    }

    fun selectMode(modeId: String) {
        state = state.copy(currentModeId = modeId, error = null)
        val acp = acpClient ?: return
        val sid = state.activeSessionId ?: return
        scope.launch { runCatching { acp.setMode(sid, modeId) } }
    }

    fun refreshModels() {
        scope.launch {
            val cc = connectClient
            if (cc != null) {
                val catalog = runCatching { cc.fetchModelCatalog() }.getOrNull()
                if (connectClient === cc && state.connected && catalog != null && catalog.models.isNotEmpty()) {
                    state = applyModelCatalog(catalog.models, catalog.defaultModelId)
                }
                return@launch
            }
            val acp = acpClient ?: return@launch
            val models = runCatching { acp.listCliModels() }.getOrDefault(emptyList())
            if (acpClient === acp && models.isNotEmpty()) {
                state = applyModelCatalog(models)
            }
        }
    }

    /** 只刷新配额百分比，不重拉模型目录；打开模型面板时调用。 */
    fun refreshQuota() {
        val cc = connectClient ?: return
        scope.launch {
            val quota = runCatching { cc.fetchQuotaSummary() }.getOrNull() ?: return@launch
            if (connectClient === cc && state.connected) {
                state = state.copy(models = applyAntigravityQuota(state.models, quota))
            }
        }
    }

    fun refreshSkills() {
        val cc = connectClient ?: return
        scope.launch {
            val skills = runCatching { cc.listSkillsAndWorkflows() }.getOrDefault(emptyList())
            if (connectClient === cc && skills.isNotEmpty()) state = state.copy(skills = skills)
        }
    }

    fun refreshArtifacts() {
        val cc = connectClient ?: return
        val sid = state.activeSessionId ?: return
        scope.launch {
            val arts = runCatching { cc.listArtifacts(sid) }.getOrDefault(emptyList())
            if (connectClient === cc && state.activeSessionId == sid) state = state.copy(artifacts = arts)
        }
    }

    fun respondApproval(approval: AntigravityApproval, optionId: String?) {
        val cc = connectClient
        if (cc != null) {
            val allow = optionId != null && !optionId.startsWith("reject", ignoreCase = true)
            val allowAlways = optionId?.contains("always", ignoreCase = true) == true
            val seq = dismissedApprovalOverlay.put(approval.stableId, true)
            state = state.copy(approvals = state.approvals.filterNot { it.stableId == approval.stableId })
            publishHostSnapshot(urgent = true)
            scope.launch {
                runCatching { cc.handleUserInteraction(approval, allow = allow, allowAlways = allowAlways) }
                    .onSuccess {
                        dismissedApprovalOverlay.clear(approval.stableId, seq)
                    }
                    .onFailure {
                        dismissedApprovalOverlay.clear(approval.stableId, seq)
                        state = state.copy(
                            approvals = (state.approvals + approval).distinctBy { it.stableId },
                            error = "提交授权失败：${it.message}",
                        )
                        publishHostSnapshot(urgent = true)
                    }
                state.activeSessionId?.let { sid ->
                    val buf = trajectoryBuffer?.takeIf { it.cascadeId == sid }
                    if (buf != null && buf.stepCount() > 0) refreshIncrementalSteps(cc, sid, buf)
                    else refreshConnectTrajectory(cc, sid)
                }
            }
            return
        }
        val acp = acpClient ?: return
        val result = if (optionId.isNullOrBlank()) {
            buildJsonObject { put("outcome", buildJsonObject { put("outcome", "cancelled") }) }
        } else {
            buildJsonObject {
                put("outcome", buildJsonObject { put("outcome", "selected"); put("optionId", optionId) })
            }
        }
        acp.respond(approval.requestId, result)
        state = state.copy(approvals = state.approvals.filterNot { it.requestId == approval.requestId })
        publishHostSnapshot(urgent = true)
    }

    fun refreshSessions() {
        val cc = connectClient
        if (cc != null) {
            scope.launch {
                val sessions = runCatching { cc.listSessions() }.getOrNull() ?: return@launch
                if (connectClient !== cc) return@launch
                hostSessionsRaw = sessions
                val merged = applySessionOverlays(sessions)
                val runningIds = merged.filter { isRunStateActive(it.runState) }.map { it.id }.toSet()
                state = state.copy(sessions = merged, runningSessionIds = runningIds)
                saveSnapshotToCache()
            }
            return
        }
        val acp = acpClient ?: return
        scope.launch {
            val sessions = runCatching { acp.listSessions() }.getOrNull() ?: return@launch
            if (acpClient === acp) {
                state = state.copy(sessions = sessions)
                saveSnapshotToCache()
            }
        }
    }

    // ---------------------------------------------------------------------
    // 目录浏览 / 文件浏览 / SSH PTY 终端
    // ---------------------------------------------------------------------

    fun browseHostDirectories(path: String?) {
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            val res = runCatching {
                connectClient?.listHostDirectories(path)
                    ?: acpClient?.listHostDirectories(path)
                    ?: throw IllegalStateException("尚未连接")
            }
            res.onSuccess { listing ->
                state = state.copy(hostDirectoryListing = listing, hostDirectoryLoading = false, hostDirectoryError = null)
            }.onFailure { e ->
                state = state.copy(hostDirectoryLoading = false, hostDirectoryError = e.message ?: "读取目录失败")
            }
        }
    }

    fun createHostDirectoryAndEnter(parentPath: String, name: String) {
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            val res = runCatching {
                val cc = connectClient
                if (cc != null) {
                    val created = cc.createHostDirectory(parentPath, name)
                    cc.listHostDirectories(created)
                } else {
                    val acp = acpClient ?: throw IllegalStateException("尚未连接")
                    val created = acp.createHostDirectory(parentPath, name)
                    acp.listHostDirectories(created)
                }
            }
            res.onSuccess { listing ->
                state = state.copy(hostDirectoryListing = listing, hostDirectoryLoading = false, hostDirectoryError = null)
            }.onFailure { e ->
                state = state.copy(hostDirectoryLoading = false, hostDirectoryError = e.message ?: "创建文件夹失败")
            }
        }
    }

    fun browseRemoteFiles(path: String? = null) {
        val cc = connectClient ?: return
        scope.launch {
            val target = path ?: state.activeCwd?.takeIf { it.isNotBlank() } ?: state.remoteHome.ifBlank { null }
            state = state.copy(remoteFilesLoading = true, remoteFilesError = null)
            runCatching { cc.listRemoteFiles(target) }
                .onSuccess { listing ->
                    if (connectClient === cc) {
                        state = state.copy(remoteFiles = listing, remoteFilesLoading = false, remoteFilesError = null)
                    }
                }
                .onFailure { e ->
                    if (connectClient === cc) {
                        state = state.copy(remoteFilesLoading = false, remoteFilesError = e.message ?: "读取文件失败")
                    }
                }
        }
    }

    suspend fun readRemoteFileBytes(path: String): ByteArray {
        val cc = connectClient ?: throw IllegalStateException("当前模式不支持文件读取")
        return cc.readRemoteFileBytes(path)
    }

    fun openTerminal(cwd: String? = null) {
        val cc = connectClient ?: return
        if (ptyShell?.isConnected == true) return
        closeTerminal()
        scope.launch {
            state = state.copy(terminalError = null, terminalRunning = true)
            runCatching { cc.openPtyShell(cols = 96, rows = 28, cwd = cwd ?: state.activeCwd) }
                .onSuccess { shell ->
                    ptyShell = shell
                    terminalReadJob = scope.launch(Dispatchers.IO) {
                        val buf = ByteArray(4096)
                        val acc = StringBuilder()
                        try {
                            while (shell.isConnected) {
                                val n = shell.input.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    acc.append(String(buf, 0, n, Charsets.UTF_8))
                                    if (acc.length > 64_000) acc.delete(0, acc.length - 48_000)
                                    val snap = acc.toString()
                                    scope.launch { state = state.copy(terminalOutput = snap) }
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            scope.launch { state = state.copy(terminalRunning = false) }
                        }
                    }
                }
                .onFailure { e ->
                    state = state.copy(terminalRunning = false, terminalError = e.message ?: "打开终端失败")
                }
        }
    }

    fun writeTerminal(text: String) {
        val shell = ptyShell ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                shell.output.write(text.toByteArray(Charsets.UTF_8))
                shell.output.flush()
            }
        }
    }

    fun closeTerminal() {
        terminalReadJob?.cancel()
        terminalReadJob = null
        val s = ptyShell
        ptyShell = null
        runCatching { s?.close() }
        if (state.terminalRunning) state = state.copy(terminalRunning = false)
    }

    // ---------------------------------------------------------------------
    // RemoteIslandActionHandler（流体云 / 实况通知一键审批与停止）
    // ---------------------------------------------------------------------

    override fun handleApprove(eventId: String, approved: Boolean) {
        scope.launch {
            val target = state.approvals.firstOrNull { it.stableId == eventId }
                ?: state.approvals.firstOrNull()
                ?: return@launch
            val optId = if (approved) {
                target.options.firstOrNull { it.kind.contains("once", true) && !it.kind.startsWith("reject", true) }?.optionId
                    ?: "allow_once"
            } else {
                target.options.firstOrNull { it.kind.startsWith("reject", true) }?.optionId
                    ?: "reject_once"
            }
            respondApproval(target, optId)
        }
    }

    override fun handleAnswer(callId: String, questionId: String, optionIndex: Int) {
        handleApprove(callId, approved = optionIndex == 0)
    }

    override fun handleStop(sessionId: String) {
        scope.launch {
            if (sessionId.isBlank() || sessionId == state.activeSessionId) cancel()
        }
    }

    override fun handleOpenSession(sessionId: String) {
        scope.launch {
            if (sessionId.isNotBlank() && sessionId != state.activeSessionId) openSession(sessionId)
        }
    }

    fun close() {
        closedByUser = true
        saveSnapshotToCache()
        closeTerminal()
        prewarmJob?.cancel()
        displayPumpJob?.cancel()
        displayPump.reset()
        bufferedFlushJob?.cancel()
        bufferedFlushDirty = false
        reactiveRefreshJob?.cancel()
        reactiveRefreshPending = false
        reconcileJob?.cancel()
        reactiveStreamJob?.cancel()
        healthJob?.cancel()
        resumeProbeJob?.cancel()
        reconnectJob?.cancel()
        connectJob?.cancel()
        connectClient?.close()
        connectClient = null
        acpClient?.close()
        acpClient = null
        runCatching { scope.cancel() }
    }

    // ---------------------------------------------------------------------
    // ACP 降级事件回调（兼容纯 CLI 远端主机）
    // ---------------------------------------------------------------------

    private fun createAcpListener(holder: Array<AntigravityAcpClient?>) = object : AntigravityAcpClient.Listener {
        override fun onNotification(method: String, params: JsonObject) {
            scope.launch {
                if (acpClient === holder[0] && method == "session/update") handleAcpUpdate(params)
            }
        }

        override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {
            scope.launch {
                if (acpClient !== holder[0]) return@launch
                if (method == "session/request_permission") {
                    val toolCall = params.agsObj("toolCall")
                    val opts = params.agsArr("options")?.agsObjects().orEmpty().mapNotNull { o ->
                        val oid = o.agsStr("optionId") ?: return@mapNotNull null
                        AntigravityPermissionOption(oid, o.agsStr("name").orEmpty(), o.agsStr("kind").orEmpty())
                    }
                    val appr = AntigravityApproval(
                        requestId = requestId,
                        sessionId = params.agsStr("sessionId").orEmpty(),
                        toolCallId = toolCall?.agsStr("toolCallId").orEmpty(),
                        title = toolCall?.agsStr("title")?.take(24) ?: "请求权限",
                        detail = (toolCall?.get("rawInput") ?: toolCall?.get("args"))?.toString().orEmpty().take(4000),
                        options = opts,
                    )
                    state = state.copy(approvals = state.approvals + appr)
                    publishHostSnapshot(urgent = true)
                } else {
                    acpClient?.respondError(requestId, -32601, "暂不支持：$method")
                }
            }
        }

        override fun onDisconnected(reason: String) {
            scope.launch {
                if (acpClient !== holder[0]) return@launch
                onConnectRpcDisconnected(reason)
            }
        }
    }

    private fun handleAcpUpdate(params: JsonObject) {
        val update = params.agsObj("update") ?: return
        val kind = update.agsStr("sessionUpdate").orEmpty()
        val list = replayBuffer ?: state.messages.toMutableList()
        when (kind) {
            "user_message_chunk" -> {
                val text = update.agsObj("content")?.agsStr("text").orEmpty()
                val att = parseAntigravityUserChunkAttachment(update, "agy-u-att-${localSeq + 1}")
                if (text.isBlank() && att == null) return
                val idx = list.indexOfFirst { it.role == AntigravityRole.USER && it.pending }
                if (idx >= 0) {
                    val old = list[idx]
                    list[idx] = old.copy(text = old.text.ifBlank { text }, pending = false)
                } else {
                    turnSeq++
                    list += AntigravityMessage("agy-u-${++localSeq}", AntigravityRole.USER, text, attachments = listOfNotNull(att))
                }
            }
            "agent_message_chunk" -> {
                val text = update.agsObj("content")?.agsStr("text").orEmpty()
                if (text.isEmpty()) return
                val id = "agy-a:$turnSeq:${update.agsStr("messageId") ?: "m"}"
                val idx = list.indexOfFirst { it.id == id }
                if (idx >= 0) list[idx] = list[idx].copy(text = list[idx].text + text, running = replayBuffer == null)
                else list += AntigravityMessage(id, AntigravityRole.ASSISTANT, text, running = replayBuffer == null)
            }
            "agent_thought_chunk" -> {
                val text = update.agsObj("content")?.agsStr("text").orEmpty()
                if (text.isEmpty()) return
                val id = "agy-t:$turnSeq:${update.agsStr("messageId") ?: "t"}"
                val idx = list.indexOfFirst { it.id == id }
                if (idx >= 0) list[idx] = list[idx].copy(text = list[idx].text + text, running = replayBuffer == null)
                else list += AntigravityMessage(id, AntigravityRole.REASONING, text, running = replayBuffer == null)
            }
            "tool_call", "tool_call_update" -> {
                val tid = update.agsStr("toolCallId") ?: return
                val id = "agy-tool:$tid"
                val st = update.agsStr("status").orEmpty().lowercase()
                val done = st == "completed" || st == "done" || st == "succeeded" || st == "failed" || st == "error"
                val failed = st == "failed" || st == "error"
                val idx = list.indexOfFirst { it.id == id }
                val title = update.agsStr("title") ?: update.agsStr("name") ?: "工具调用"
                if (idx >= 0) {
                    list[idx] = list[idx].copy(title = title, running = !done && replayBuffer == null, failed = failed)
                } else {
                    list += AntigravityMessage(id, AntigravityRole.TOOL, title = title, toolName = update.agsStr("name") ?: "tool", running = !done && replayBuffer == null, failed = failed)
                }
            }
        }
        if (replayBuffer == null) state = state.copy(messages = list)
    }

    // ---------------------------------------------------------------------
    // 系统状态桥接与本地加密缓存
    // ---------------------------------------------------------------------

    private fun activeSessionTitle(): String {
        val sid = state.activeSessionId ?: return "Antigravity 会话"
        return state.sessions.firstOrNull { it.id == sid }?.title?.takeIf { it.isNotBlank() } ?: "Antigravity 会话"
    }

    private fun publishHostSnapshot(urgent: Boolean) {
        val cb = hostCallbacks ?: return
        val e = entry ?: return
        val now = System.currentTimeMillis()
        val runningSeeds = state.runningSessionIds.map { sid ->
            val title = state.sessions.firstOrNull { it.id == sid }?.title?.ifBlank { "Antigravity 会话" } ?: "Antigravity 会话"
            RunningSeed(sid = sid, title = title, sinceMs = runningSinceBySession[sid] ?: (now - 1000L))
        }
        val othersBase = runningSeeds.size
        val approvalSeeds = state.approvals.map { a ->
            ApprovalSeed(
                sid = a.sessionId.ifBlank { state.activeSessionId.orEmpty() },
                eventId = a.stableId,
                callId = a.toolCallId.ifBlank { a.stableId },
                toolName = a.title,
                reason = a.detail.lineSequence().firstOrNull().orEmpty().take(120),
                othersRunning = (othersBase - 1).coerceAtLeast(0),
            )
        }
        val planSteps = state.todos.mapIndexed { idx, t -> PlanStep(t.content, t.status, idx + 1) }
        cb.onSnapshotChanged(
            RemoteAgentLiveSnapshot(
                hostId = e.id,
                hostName = e.name.ifBlank { e.sshHost },
                kind = ConnectionKind.ANTIGRAVITY,
                connected = state.connected,
                activeSessionId = state.activeSessionId.orEmpty(),
                activeSessionTitle = activeSessionTitle(),
                running = state.running,
                runningSessions = runningSeeds,
                approvals = approvalSeeds,
                planSteps = planSteps,
            ),
            urgent = urgent,
        )
    }

    private fun postNotification(
        kind: NotificationEventKind,
        sessionId: String,
        title: String,
        body: String,
        dedupKey: String,
    ) {
        val e = entry ?: return
        hostCallbacks?.onNotificationEvent(
            DshNotificationEvent(
                kind = kind,
                sessionId = sessionId,
                sessionTitle = activeSessionTitle(),
                title = title,
                body = body,
                dedupKey = dedupKey,
                entryId = e.id,
                hostName = e.name.ifBlank { e.sshHost },
            ),
        )
    }

    private fun saveActiveSessionToMemoryCache() {
        val cache = snapshotCache ?: return
        val hostId = entry?.id ?: return
        val sid = state.activeSessionId?.takeIf { it.isNotBlank() } ?: return
        val src = authoritativeMessages.ifEmpty { state.messages }.filterNot { it.pending }
        if (src.isEmpty()) return
        cache.putSessionInMemory(
            hostId,
            RemoteHostSnapshotCache.SessionTranscriptSnapshot(
                sessionId = sid,
                cwd = state.activeCwd.orEmpty(),
                messages = src.map { it.toCachedMessage() },
            ),
        )
    }

    private fun saveSnapshotToCache() {
        val cache = snapshotCache ?: return
        val hostId = entry?.id ?: return
        val srcMessages = authoritativeMessages.ifEmpty { state.messages }.filterNot { it.pending }
        val cachedMessages = srcMessages.map { it.toCachedMessage() }
        val snap = RemoteHostSnapshotCache.HostSnapshot(
            activeSessionId = state.activeSessionId,
            activeCwd = state.activeCwd,
            sessions = state.sessions.map {
                RemoteHostSnapshotCache.CachedSessionItem(
                    id = it.id,
                    title = it.title,
                    cwd = it.cwd,
                    updatedAt = it.updatedAt,
                    archived = it.archived,
                    pinned = it.pinned,
                    status = it.runState,
                    projectId = it.projectId,
                )
            },
            messages = cachedMessages,
        )
        val sid = state.activeSessionId?.takeIf { it.isNotBlank() }
        val sessionSnap = if (sid != null && cachedMessages.isNotEmpty()) {
            RemoteHostSnapshotCache.SessionTranscriptSnapshot(
                sessionId = sid,
                cwd = state.activeCwd.orEmpty(),
                messages = cachedMessages,
            )
        } else null
        scope.launch(Dispatchers.IO) {
            cache.save(hostId, snap)
            if (sessionSnap != null) cache.saveSession(hostId, sessionSnap)
        }
    }
}

internal fun mergeAntigravitySessionsWithOverlay(
    host: List<AntigravitySessionSummary>,
    pinned: Map<String, Boolean>,
    titles: Map<String, String>,
    archived: Map<String, Boolean>,
    deletedIds: Set<String>,
): List<AntigravitySessionSummary> {
    if (pinned.isEmpty() && titles.isEmpty() && archived.isEmpty() && deletedIds.isEmpty()) return host
    return host.mapNotNull { s ->
        if (s.id in deletedIds) return@mapNotNull null
        var cur = s
        pinned[s.id]?.let { if (cur.pinned != it) cur = cur.copy(pinned = it) }
        titles[s.id]?.let { if (cur.title != it) cur = cur.copy(title = it) }
        archived[s.id]?.let { if (cur.archived != it) cur = cur.copy(archived = it) }
        cur
    }
}

private fun AntigravityMessage.toCachedMessage() = RemoteHostSnapshotCache.CachedMessageItem(
    id = id,
    role = role.name,
    text = text.take(RemoteHostSnapshotCache.MAX_MESSAGE_TEXT_CHARS),
    title = title,
    detail = detail?.take(4_000),
    toolName = toolName,
    failed = failed,
)

private fun isRunStateActive(raw: String): Boolean {
    val s = raw.uppercase()
    return s.contains("RUNNING") || s.contains("IN_PROGRESS") || s == "ACTIVE"
}

private fun RemoteHostSnapshotCache.CachedSessionItem.toAgySessionSummary() = AntigravitySessionSummary(
    id = id,
    cwd = normalizeAntigravityCwd(cwd, home = ""),
    title = title,
    updatedAt = updatedAt,
    pinned = pinned,
    archived = archived,
    runState = status,
    projectId = projectId,
)

private fun RemoteHostSnapshotCache.CachedMessageItem.toAgyMessage() = AntigravityMessage(
    id = id,
    role = runCatching { AntigravityRole.valueOf(role) }.getOrDefault(AntigravityRole.ASSISTANT),
    text = text,
    title = title,
    detail = detail,
    toolName = toolName,
    running = false,
    failed = failed,
)

internal data class ParsedCascadeTrajectory(
    val messages: List<AntigravityMessage>,
    val approvals: List<AntigravityApproval>,
    val queuedItems: List<LiveSession.QueuedMessageItem>,
    val todos: List<DshCards.Todo>,
)

/**
 * 把 Antigravity `GetCascadeTrajectory` 返回的 `.gemini_coder.Step[]` 精确归约为 Quay 渲染消息、审批卡片、排队项与计划清单。
 */
internal fun parseCascadeTrajectorySteps(snap: AntigravityConnectClient.TrajectorySnapshot): ParsedCascadeTrajectory {
    val messages = mutableListOf<AntigravityMessage>()
    val approvals = mutableListOf<AntigravityApproval>()
    val queuedItems = mutableListOf<LiveSession.QueuedMessageItem>()
    val todos = mutableListOf<DshCards.Todo>()

    snap.steps.forEachIndexed { pos, step ->
        val idx = snap.stepIndices.getOrNull(pos) ?: pos
        val statusRaw = step.agsStr("status").orEmpty().uppercase()
        val isRunning = statusRaw.contains("RUNNING") || statusRaw.contains("PENDING") || statusRaw.contains("GENERATING")
        val isWaiting = statusRaw.contains("WAITING")
        val isFailed = statusRaw.contains("ERROR") || statusRaw.contains("FAILED") || statusRaw.contains("CANCELED") || statusRaw.contains("CANCELLED")

        // 1. 用户消息（含排队项）
        step.agsObj("userInput")?.let { ui ->
            val itemsText = ui.agsArr("items")?.agsObjects().orEmpty()
                .mapNotNull { it.agsStr("text")?.takeIf { t -> t.isNotBlank() } }
                .joinToString("\n")
            val text = itemsText.ifBlank { ui.agsStr("userResponse") ?: ui.agsStr("query").orEmpty() }
            val isQueued = ui.agsBool("isQueuedMessage") == true && (isRunning || statusRaw.contains("QUEUED") || statusRaw.contains("PENDING"))
            if (isQueued && text.isNotBlank()) {
                queuedItems += LiveSession.QueuedMessageItem(id = "agy-q-$idx", text = text)
            } else if (text.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-u-$idx",
                    role = AntigravityRole.USER,
                    text = text,
                    stepIndex = idx,
                )
            }
            return@forEachIndexed
        }

        // 2. 模型思考 + 助手回复
        step.agsObj("plannerResponse")?.let { pr ->
            val thought = pr.agsStr("thinking")?.takeIf { it.isNotBlank() }
                ?: pr.agsStr("rawThinking")?.takeIf { it.isNotBlank() }
                ?: pr.agsStr("thought").orEmpty()
            if (thought.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-t-$idx",
                    role = AntigravityRole.REASONING,
                    text = thought,
                    running = isRunning,
                    stepIndex = idx,
                )
            }
            val reply = pr.agsStr("modifiedResponse")?.takeIf { it.isNotBlank() }
                ?: pr.agsStr("response")?.takeIf { it.isNotBlank() }
                ?: pr.agsStr("text").orEmpty()
            if (reply.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-a-$idx",
                    role = AntigravityRole.ASSISTANT,
                    text = reply,
                    running = isRunning,
                    stepIndex = idx,
                )
            }
            return@forEachIndexed
        }

        // 3. NotifyUser（面向用户的正式答复）
        step.agsObj("notifyUser")?.let { nu ->
            val text = nu.agsStr("notificationContent").orEmpty()
            if (text.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-nu-$idx",
                    role = AntigravityRole.ASSISTANT,
                    text = text,
                    running = isRunning,
                    stepIndex = idx,
                )
            }
            return@forEachIndexed
        }

        // 4. 运行命令 / 终端状态与输入（含等待确认审批）
        step.agsObj("runCommand")?.let { rc ->
            val cmd = rc.agsStr("commandLine")?.takeIf { it.isNotBlank() }
                ?: rc.agsStr("proposedCommandLine")?.takeIf { it.isNotBlank() }
                ?: rc.agsStr("command").orEmpty()
            val out = rc.agsObj("combinedOutput")?.agsStr("full")?.takeIf { it.isNotBlank() }
                ?: rc.agsStr("stdout").orEmpty()
            messages += AntigravityMessage(
                id = "agy-step-cmd-$idx",
                role = AntigravityRole.TOOL,
                text = out,
                title = "执行命令",
                detail = cmd,
                toolName = "exec_command",
                running = isRunning,
                failed = isFailed || rc.agsBool("userRejected") == true,
                stepIndex = idx,
            )
            if (isWaiting || step.agsObj("requestedInteraction") != null) {
                approvals += AntigravityApproval(
                    requestId = JsonPrimitive("agy-int-$idx"),
                    sessionId = snap.cascadeId,
                    toolCallId = "step-$idx",
                    title = "执行命令",
                    detail = cmd.ifBlank { "Antigravity 请求执行命令" },
                    options = listOf(
                        AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                        AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                    ),
                    trajectoryId = snap.trajectoryId,
                    stepIndex = idx,
                    interactionKind = "run_command",
                    proposedCommand = cmd,
                )
            }
            return@forEachIndexed
        }

        step.agsObj("commandStatus")?.let { cs ->
            val cmdId = cs.agsStr("commandId").orEmpty()
            val statusStr = cs.agsStr("status").orEmpty()
            val out = cs.agsStr("output")?.takeIf { it.isNotBlank() }
                ?: cs.agsObj("combinedOutput")?.agsStr("full").orEmpty()
            val detail = listOf(cmdId, statusStr).filter { it.isNotBlank() }.joinToString(" · ")
            messages += AntigravityMessage(
                id = "agy-step-cmdst-$idx",
                role = AntigravityRole.TOOL,
                text = out,
                title = "查看命令输出",
                detail = detail,
                toolName = "exec_command",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        step.agsObj("sendCommandInput")?.let { sci ->
            val input = sci.agsStr("input")?.takeIf { it.isNotBlank() }
                ?: sci.agsStr("commandId").orEmpty()
            messages += AntigravityMessage(
                id = "agy-step-stdin-$idx",
                role = AntigravityRole.TOOL,
                text = input,
                title = "终端输入",
                detail = input,
                toolName = "write_stdin",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        // 5. 文件修改 / 写入 / 代码操作
        step.agsObj("codeAction")?.let { ca ->
            val desc = ca.agsStr("description").orEmpty().ifBlank { ca.agsStr("codeInstruction").orEmpty() }
            messages += AntigravityMessage(
                id = "agy-step-code-$idx",
                role = AntigravityRole.TOOL,
                text = desc,
                title = "修改文件",
                detail = desc,
                toolName = "apply_patch",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            if (isWaiting) {
                approvals += AntigravityApproval(
                    requestId = JsonPrimitive("agy-int-$idx"),
                    sessionId = snap.cascadeId,
                    toolCallId = "step-$idx",
                    title = "修改文件",
                    detail = desc.ifBlank { "Antigravity 请求修改文件" },
                    options = listOf(
                        AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                        AntigravityPermissionOption("allow_always", "始终允许", "allow_always"),
                        AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                    ),
                    trajectoryId = snap.trajectoryId,
                    stepIndex = idx,
                    interactionKind = "file_permission",
                )
            }
            return@forEachIndexed
        }

        (step.agsObj("replaceFileContent")
            ?: step.agsObj("multiReplaceFileContent")
            ?: step.agsObj("editFile")
            ?: step.agsObj("applyPatch"))?.let { ed ->
            val path = (ed.agsStr("targetFile") ?: ed.agsStr("filePath") ?: ed.agsStr("path") ?: ed.agsStr("absolutePathUri").orEmpty())
                .removePrefix("file://")
            val desc = ed.agsStr("instruction")?.takeIf { it.isNotBlank() }
                ?: ed.agsStr("description")?.takeIf { it.isNotBlank() }
                ?: path
            messages += AntigravityMessage(
                id = "agy-step-edit-$idx",
                role = AntigravityRole.TOOL,
                text = desc,
                title = "编辑文件",
                detail = path.ifBlank { desc },
                toolName = "edit",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            if (isWaiting) {
                approvals += AntigravityApproval(
                    requestId = JsonPrimitive("agy-int-$idx"),
                    sessionId = snap.cascadeId,
                    toolCallId = "step-$idx",
                    title = "编辑文件",
                    detail = path.ifBlank { desc }.ifBlank { "Antigravity 请求编辑文件" },
                    options = listOf(
                        AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                        AntigravityPermissionOption("allow_always", "始终允许", "allow_always"),
                        AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                    ),
                    trajectoryId = snap.trajectoryId,
                    stepIndex = idx,
                    interactionKind = "file_permission",
                )
            }
            return@forEachIndexed
        }

        (step.agsObj("writeToFile") ?: step.agsObj("writeFile"))?.let { wf ->
            val path = (wf.agsStr("targetFile") ?: wf.agsStr("filePath") ?: wf.agsStr("path") ?: wf.agsStr("absolutePathUri").orEmpty())
                .removePrefix("file://")
            val desc = wf.agsStr("description")?.takeIf { it.isNotBlank() } ?: path
            messages += AntigravityMessage(
                id = "agy-step-write-$idx",
                role = AntigravityRole.TOOL,
                text = desc,
                title = "写入文件",
                detail = path.ifBlank { desc },
                toolName = "write",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            if (isWaiting) {
                approvals += AntigravityApproval(
                    requestId = JsonPrimitive("agy-int-$idx"),
                    sessionId = snap.cascadeId,
                    toolCallId = "step-$idx",
                    title = "写入文件",
                    detail = path.ifBlank { desc }.ifBlank { "Antigravity 请求写入文件" },
                    options = listOf(
                        AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                        AntigravityPermissionOption("allow_always", "始终允许", "allow_always"),
                        AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                    ),
                    trajectoryId = snap.trajectoryId,
                    stepIndex = idx,
                    interactionKind = "file_permission",
                )
            }
            return@forEachIndexed
        }

        // 6. 读取文件 / 目录 / 检索 / 网页 / 任务进度 / 子智能体 / MCP / 报错
        (step.agsObj("viewFile") ?: step.agsObj("readFile") ?: step.agsObj("viewFileOutline") ?: step.agsObj("viewCodeItem"))?.let { vf ->
            val path = (vf.agsStr("absolutePathUri") ?: vf.agsStr("filePath") ?: vf.agsStr("path") ?: vf.agsStr("file").orEmpty())
                .removePrefix("file://")
            messages += AntigravityMessage(
                id = "agy-step-vf-$idx",
                role = AntigravityRole.TOOL,
                title = "读取文件",
                detail = path,
                toolName = "read",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        (step.agsObj("listDir") ?: step.agsObj("listDirectory") ?: step.agsObj("findByName") ?: step.agsObj("findFiles"))?.let { ld ->
            val path = (ld.agsStr("directoryPath") ?: ld.agsStr("searchDirectory") ?: ld.agsStr("path") ?: ld.agsStr("pattern").orEmpty())
                .removePrefix("file://")
            val isFind = step.agsObj("findByName") != null || step.agsObj("findFiles") != null
            messages += AntigravityMessage(
                id = "agy-step-dir-$idx",
                role = AntigravityRole.TOOL,
                title = if (isFind) "查找文件" else "查看目录",
                detail = path,
                toolName = if (isFind) "glob" else "ls",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        step.agsObj("grepSearch")?.let { gs ->
            val detail = gs.agsStr("query")?.takeIf { it.isNotBlank() }
                ?: gs.agsStr("pattern")?.takeIf { it.isNotBlank() }
                ?: gs.toString().take(400)
            messages += AntigravityMessage(
                id = "agy-step-grep-$idx",
                role = AntigravityRole.TOOL,
                title = "检索代码",
                detail = detail,
                toolName = "grep",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        (step.agsObj("searchWeb") ?: step.agsObj("webSearch"))?.let { sw ->
            val query = sw.agsStr("query")?.takeIf { it.isNotBlank() } ?: sw.toString().take(240)
            messages += AntigravityMessage(
                id = "agy-step-websearch-$idx",
                role = AntigravityRole.TOOL,
                title = "搜索网页",
                detail = query,
                toolName = "web_search",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        (step.agsObj("readUrlContent") ?: step.agsObj("webFetch"))?.let { wf ->
            val url = wf.agsStr("url")?.takeIf { it.isNotBlank() } ?: wf.toString().take(240)
            messages += AntigravityMessage(
                id = "agy-step-webfetch-$idx",
                role = AntigravityRole.TOOL,
                title = "访问网页",
                detail = url,
                toolName = "web_fetch",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        (step.agsObj("taskBoundary") ?: step.agsObj("updateFocus") ?: step.agsObj("updateSteps"))?.let { tb ->
            val taskName = tb.agsStr("taskName")?.takeIf { it.isNotBlank() }
                ?: tb.agsStr("focus")?.takeIf { it.isNotBlank() }
                ?: tb.agsStr("title").orEmpty()
            val taskStatus = tb.agsStr("taskStatus")?.takeIf { it.isNotBlank() }
                ?: tb.agsStr("taskSummary").orEmpty()
            val stepList = tb.agsArr("steps")?.agsObjects().orEmpty()
            if (stepList.isNotEmpty()) {
                todos.clear()
                stepList.forEach { st ->
                    val content = st.agsStr("title") ?: st.agsStr("content") ?: return@forEach
                    val rawStatus = st.agsStr("status")?.lowercase().orEmpty()
                    val normalized = when {
                        rawStatus.contains("done") || rawStatus.contains("completed") -> "completed"
                        rawStatus.contains("progress") || rawStatus.contains("running") -> "in_progress"
                        else -> "pending"
                    }
                    todos += DshCards.Todo(content = content, status = normalized)
                }
            }
            val detail = listOf(taskName, taskStatus).filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-task-$idx",
                    role = AntigravityRole.TOOL,
                    text = detail,
                    title = taskName.ifBlank { "更新进度" },
                    detail = detail,
                    toolName = "update_goal",
                    running = isRunning,
                    failed = isFailed,
                    stepIndex = idx,
                )
            }
            return@forEachIndexed
        }

        (step.agsObj("browserSubagent") ?: step.agsObj("invokeSubagent") ?: step.agsObj("subagent"))?.let { sa ->
            val desc = sa.agsStr("taskName")?.takeIf { it.isNotBlank() }
                ?: sa.agsStr("role")?.takeIf { it.isNotBlank() }
                ?: sa.agsStr("task")?.takeIf { it.isNotBlank() }
                ?: sa.agsStr("prompt")?.take(160).orEmpty()
            messages += AntigravityMessage(
                id = "agy-step-sub-$idx",
                role = AntigravityRole.TOOL,
                text = desc,
                title = "子智能体",
                detail = desc,
                toolName = "subagent",
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            return@forEachIndexed
        }

        step.agsObj("mcpTool")?.let { mcp ->
            val name = mcp.agsStr("toolName") ?: mcp.agsStr("name") ?: "MCP 工具"
            messages += AntigravityMessage(
                id = "agy-step-mcp-$idx",
                role = AntigravityRole.TOOL,
                title = name,
                detail = mcp.toString().take(600),
                toolName = name,
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
            if (isWaiting) {
                approvals += AntigravityApproval(
                    requestId = JsonPrimitive("agy-int-$idx"),
                    sessionId = snap.cascadeId,
                    toolCallId = "step-$idx",
                    title = "MCP 授权：$name",
                    detail = mcp.toString().take(1000),
                    options = listOf(
                        AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                        AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                    ),
                    trajectoryId = snap.trajectoryId,
                    stepIndex = idx,
                    interactionKind = "mcp",
                )
            }
            return@forEachIndexed
        }

        step.agsObj("errorMessage")?.let { err ->
            val msg = err.agsObj("error")?.agsStr("userErrorMessage")
                ?: err.agsObj("error")?.agsStr("shortError")
                ?: err.toString().take(300)
            if (msg.isNotBlank()) {
                messages += AntigravityMessage(
                    id = "agy-step-err-$idx",
                    role = AntigravityRole.ERROR,
                    text = msg,
                    stepIndex = idx,
                )
            }
            return@forEachIndexed
        }

        if (isWaiting) {
            approvals += AntigravityApproval(
                requestId = JsonPrimitive("agy-int-$idx"),
                sessionId = snap.cascadeId,
                toolCallId = "step-$idx",
                title = "请求授权",
                detail = step.agsStr("type").orEmpty().ifBlank { "Antigravity 需要你的确认" },
                options = listOf(
                    AntigravityPermissionOption("allow_once", "允许一次", "allow_once"),
                    AntigravityPermissionOption("reject_once", "拒绝", "reject_once"),
                ),
                trajectoryId = snap.trajectoryId,
                stepIndex = idx,
                interactionKind = "approval",
            )
            return@forEachIndexed
        }

        // 通用兜底：新版 Antigravity 新增的工具步骤不再静默丢弃，按负载键与摘要展示实时轨迹
        val genericEntry = step.entries.firstOrNull { (k, v) ->
            v is JsonObject && k !in IGNORED_GENERIC_STEP_KEYS
        }
        if (genericEntry != null) {
            val payload = genericEntry.value as JsonObject
            val label = formatGenericStepLabel(genericEntry.key, step.agsStr("type"))
            val summary = extractGenericStepSummary(payload)
            messages += AntigravityMessage(
                id = "agy-step-gen-$idx",
                role = AntigravityRole.TOOL,
                text = summary,
                title = label,
                detail = summary.ifBlank { payload.toString().take(300) },
                toolName = genericEntry.key,
                running = isRunning,
                failed = isFailed,
                stepIndex = idx,
            )
        }
    }

    return ParsedCascadeTrajectory(
        messages = messages,
        approvals = approvals,
        queuedItems = queuedItems,
        todos = todos,
    )
}

private val IGNORED_GENERIC_STEP_KEYS = setOf(
    "metadata",
    "requestedInteraction",
    "checkpoint",
    "conversationHistory",
    "ephemeralMessage",
    "knowledgeArtifacts",
    "systemMessage",
)

private fun formatGenericStepLabel(payloadKey: String, stepType: String?): String {
    val cleanType = stepType?.removePrefix("CORTEX_STEP_TYPE_")?.takeIf { it.isNotBlank() }
    val raw = cleanType ?: payloadKey
    return raw.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
}

private fun extractGenericStepSummary(payload: JsonObject): String {
    val preferredKeys = listOf(
        "description", "title", "taskName", "focus", "commandLine", "command",
        "absolutePathUri", "targetFile", "filePath", "path", "query", "pattern", "url", "name", "toolName",
    )
    for (k in preferredKeys) {
        val v = payload.agsStr(k)?.removePrefix("file://")?.trim()
        if (!v.isNullOrBlank()) return v.take(240)
    }
    return ""
}

internal fun parseAntigravityUserChunkAttachment(
    update: JsonObject,
    idPrefix: String = "agy-att",
): MessageAttachment? {
    val content = update.agsObj("content") ?: return null
    return when (content.agsStr("type")?.lowercase()) {
        "image" -> {
            val mime = content.agsStr("mimeType")?.ifBlank { "image/jpeg" } ?: "image/jpeg"
            val data = content.agsStr("data").orEmpty()
            val uri = content.agsStr("uri").orEmpty()
            val inlineRef = when {
                data.startsWith("data:", ignoreCase = true) -> data
                data.isNotBlank() -> "data:$mime;base64,$data"
                uri.isNotBlank() -> uri
                else -> return null
            }
            val decoded = RemoteAttachmentHelper.decodeDataUrl(inlineRef)
            MessageAttachment(
                isImage = true,
                name = "图片.jpg",
                mediaType = mime,
                bytes = decoded?.size?.toLong() ?: 0L,
                attachmentId = "$idPrefix-${inlineRef.hashCode()}",
                inlineRef = inlineRef,
            )
        }
        else -> null
    }
}
