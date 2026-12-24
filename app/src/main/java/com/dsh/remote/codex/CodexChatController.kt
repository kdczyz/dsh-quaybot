package com.dsh.remote.codex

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
import com.dsh.remote.gateway.normalizeWorkspaceCwd
import com.dsh.remote.gateway.RemoteIslandActionHandler
import com.dsh.remote.gateway.RemoteStreamDisplayPump
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.island.ApprovalSeed
import com.dsh.remote.island.PendingKind
import com.dsh.remote.island.PlanStep
import com.dsh.remote.island.QuestionSeed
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Codex 桌面版 SSH 会话控制器：
 * - 支持由 `GatewayViewModel` 全局托管生命周期（退后台不断联、支持流体云一键审批/停止）；
 * - 共享控制守护进程下零轮询实时同步（仅 25s 应用层健康检查 + 8s 唤醒探活）；
 * - 50ms 流式 delta 渲染节流泵 + 本地 Keystore 加密快照秒开；
 * - 完整适配会话 CRUD（置顶/重命名/分支/归档/删除）、排队插话（`turn/steer`）、Skills、文件、PTY 终端、Diff 产物与用量。
 */
class CodexChatController(
    private val hostCallbacks: RemoteAgentHostCallbacks? = null,
    private val snapshotCache: RemoteHostSnapshotCache? = null,
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
) : RemoteIslandActionHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var state by mutableStateOf(CodexUiState())
        private set

    private var client: CodexClient? = null
    private var entry: GatewayEntry? = null
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var healthJob: Job? = null
    private var resumeProbeJob: Job? = null
    private var deltaFlushJob: Job? = null
    private var displayPumpJob: Job? = null
    private var prewarmJob: Job? = null
    private var terminalReadJob: Job? = null
    private var ptyShell: SshSession.PtyShell? = null

    private var reconnectAttempt = 0
    private var connectedAtMs = 0L
    @Volatile private var closedByUser = false
    @Volatile private var isForeground = true
    private var currentTurnId: String? = null
    private var pinnedSectionId: String? = null
    private var olderCursor: String? = null
    private var optimisticSeq = 0
    private val lastThreadUpdatedAt = mutableMapOf<String, Long>()
    private val lastExternalActivityAt = mutableMapOf<String, Long>()
    private var hasInitialThreadsSnapshot = false

    // DSH 同款 60fps 匀速吐字泵 + 本地先行意图层
    private val displayPump = RemoteStreamDisplayPump()
    private val authoritativeAssistantText = HashMap<String, String>()
    private var hostThreadsRaw: List<CodexThreadSummary> = emptyList()
    private val pinnedOverlay = LocalFirstOverlay<String, Boolean>()
    private val titleOverlay = LocalFirstOverlay<String, String>()
    private val archivedOverlay = LocalFirstOverlay<String, Boolean>()
    private val deletedOverlay = LocalFirstOverlay<String, Boolean>()
    private val dismissedApprovalOverlay = LocalFirstOverlay<String, Boolean>()
    private val dismissedQuestionOverlay = LocalFirstOverlay<String, Boolean>()
    private var pendingSendStartedAtMs: Long? = null

    // 非正文流式节流缓冲（reasoning / tool 输出走即时放行）
    private val pendingTextDeltas = LinkedHashMap<String, Pair<CodexRole, StringBuilder>>()
    private val pendingToolDeltas = LinkedHashMap<String, StringBuilder>()
    private val runningSinceByThread = LinkedHashMap<String, Long>()

    private fun createListener(holder: Array<CodexClient?>) = object : CodexClient.Listener {
        override fun onNotification(method: String, params: JsonObject) {
            scope.launch {
                if (client === holder[0]) handleNotification(method, params)
            }
        }

        override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {
            scope.launch {
                if (client === holder[0]) handleServerRequest(requestId, method, params)
            }
        }

        override fun onDisconnected(reason: String) {
            scope.launch {
                if (client !== holder[0]) return@launch
                flushPendingDeltasNow()
                if (state.connected || state.connecting || state.reconnecting) {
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
                        questions = emptyList(),
                        status = "连接已断开",
                        error = "与 Codex 的连接已断开：$reason",
                    )
                    publishHostSnapshot(urgent = true)
                    if (wasEstablished && !closedByUser) {
                        postNotification(
                            kind = NotificationEventKind.GATEWAY_STATUS,
                            sessionId = state.activeThreadId.orEmpty(),
                            title = "Codex 连接中断",
                            body = "正在尝试自动重连…",
                            dedupKey = "codex-disc:${entry?.id.orEmpty()}",
                        )
                        scheduleReconnect(reason)
                    }
                }
            }
        }
    }

    fun connect(target: GatewayEntry, preserveSession: Boolean = false) {
        closedByUser = false
        connectJob?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        healthJob?.cancel()
        healthJob = null
        resumeProbeJob?.cancel()
        resumeProbeJob = null
        prewarmJob?.cancel()
        prewarmJob = null
        displayPumpJob?.cancel()
        displayPumpJob = null
        displayPump.reset()
        authoritativeAssistantText.clear()
        flushPendingDeltasNow()
        if (!preserveSession) {
            pinnedOverlay.clearAll()
            titleOverlay.clearAll()
            archivedOverlay.clearAll()
            deletedOverlay.clearAll()
            dismissedApprovalOverlay.clearAll()
            dismissedQuestionOverlay.clearAll()
            reconnectAttempt = 0
        }
        closeTerminal()
        client?.close()
        client = null
        entry = target

        // 首次进入主机时先秒开本地加密缓存，避免空白与闪烁
        val cached = if (!preserveSession) snapshotCache?.load(target.id) else null
        val prevThreadId = if (preserveSession) state.activeThreadId else cached?.activeSessionId
        val prevCwd = if (preserveSession) state.activeCwd else cached?.activeCwd
        val prevMessages = if (preserveSession) state.messages else cached?.messages?.map { it.toCodexMessage() }.orEmpty()
        val cachedThreads = if (!preserveSession) cached?.sessions?.map { it.toCodexThreadSummary() }.orEmpty() else state.threads
        val prevModel = if (preserveSession) state.model else null
        val prevEffort = if (preserveSession) state.reasoningEffort else null
        val prevPermission = state.permissionPreset
        currentTurnId = null

        val isGw = target.isGatewayRemoteTransport()
        state = if (preserveSession) {
            state.copy(
                phase = RemoteConnectionPhase.RECONNECTING,
                connecting = true,
                connected = false,
                reconnecting = true,
                error = null,
                status = "正在重连 Codex…",
                approvals = emptyList(),
                questions = emptyList(),
            )
        } else {
            CodexUiState(
                phase = RemoteConnectionPhase.SSH_CONNECTING,
                connecting = true,
                status = if (isGw) "正在连接 QuayRemote 网关…" else "正在建立 SSH 通道…",
                permissionPreset = prevPermission,
                threads = cachedThreads,
                activeThreadId = prevThreadId,
                activeCwd = prevCwd,
                messages = prevMessages,
                pinnedThreadIds = cachedThreads.filter { it.pinned }.map { it.id }.toSet(),
            )
        }
        publishHostSnapshot(urgent = false)

        connectJob = scope.launch {
            val holder = arrayOfNulls<CodexClient>(1)
            val c = CodexClient(target, createListener(holder), gatewayProviderFactory)
            holder[0] = c
            client = c
            try {
                val info = c.connect { p ->
                    scope.launch {
                        if (client === c && !state.connected) {
                            val nextPhase = when {
                                p.tunnelDetail.isNotBlank() -> RemoteConnectionPhase.HANDSHAKING
                                p.daemonDetail.isNotBlank() -> RemoteConnectionPhase.TUNNELING
                                p.codexBin.isNotBlank() -> RemoteConnectionPhase.BOOTSTRAPPING
                                else -> RemoteConnectionPhase.SSH_CONNECTING
                            }
                            val nextStatus = if (isGw) {
                                when (nextPhase) {
                                    RemoteConnectionPhase.BOOTSTRAPPING -> "正在探测宿主机 Codex 服务…"
                                    RemoteConnectionPhase.TUNNELING -> "正在建立 E2EE Codex 通道…"
                                    RemoteConnectionPhase.HANDSHAKING -> "正在握手 Codex 协议…"
                                    else -> "正在连接 QuayRemote 网关…"
                                }
                            } else {
                                when (nextPhase) {
                                    RemoteConnectionPhase.BOOTSTRAPPING -> "正在挂载桌面 Codex 守护进程…"
                                    RemoteConnectionPhase.TUNNELING -> "正在建立 app-server 代理通道…"
                                    RemoteConnectionPhase.HANDSHAKING -> "正在握手 Codex 协议…"
                                    else -> "正在建立 SSH 通道…"
                                }
                            }
                            state = state.copy(phase = nextPhase, status = nextStatus)
                        }
                    }
                }
                if (client !== c) return@launch
                reconnectAttempt = 0
                connectedAtMs = System.currentTimeMillis()
                state = state.copy(
                    phase = RemoteConnectionPhase.CONNECTED,
                    connecting = false,
                    connected = true,
                    reconnecting = false,
                    transportMode = info.transportMode,
                    daemonReused = info.daemonReused,
                    transportNotice = info.notice,
                    error = null,
                    status = "已连接",
                    version = info.version.ifBlank { info.userAgent },
                    remoteHome = info.remoteHome,
                    activeThreadId = prevThreadId,
                    activeCwd = prevCwd,
                    messages = prevMessages,
                    model = prevModel ?: state.model,
                    reasoningEffort = prevEffort ?: state.reasoningEffort,
                    permissionPreset = prevPermission,
                )

                val models = runCatching { c.listModels() }.getOrDefault(emptyList())
                val projects = runCatching { c.listProjects() }.getOrDefault(emptyList())
                val (pinSecId, pinnedIds) = runCatching { c.listPinnedSection() }.getOrDefault(null to emptySet())
                pinnedSectionId = pinSecId
                val threadsResult = runCatching { c.listThreads(includeArchived = true) }
                val rawThreads = threadsResult.getOrDefault(emptyList())
                hostThreadsRaw = rawThreads.map { it.copy(pinned = it.id in pinnedIds) }
                val threads = applyThreadOverlays(hostThreadsRaw)
                val skills = runCatching { c.listSkills(prevCwd ?: target.codexCwd.ifBlank { null }) }.getOrDefault(emptyList())
                val defaultModelId = models.firstOrNull { it.isDefault }?.id ?: models.firstOrNull()?.id
                if (client !== c || !state.connected) return@launch
                state = state.copy(
                    threads = threads,
                    projects = projects,
                    models = models,
                    skills = skills,
                    defaultModelId = defaultModelId,
                    pinnedThreadIds = effectivePinnedIds(pinnedIds),
                    runningThreadIds = threads.filter { isCodexActiveStatus(it.status) }.map { it.id }.toSet(),
                    error = threadsResult.exceptionOrNull()?.let {
                        "读取 Codex 会话记录失败：${it.message ?: it.javaClass.simpleName}"
                    },
                )
                saveSnapshotToCache()
                publishHostSnapshot(urgent = true)

                if (!prevThreadId.isNullOrBlank() && threads.any { it.id == prevThreadId }) {
                    val (resumed, snapshot) = loadThreadWithResume(c, prevThreadId)
                    if (client === c && state.connected) {
                        val isRunning = isCodexActiveStatus(resumed?.status) ||
                            isCodexActiveStatus(threads.firstOrNull { it.id == prevThreadId }?.status) ||
                            (snapshot?.hasActiveTurn == true)
                        olderCursor = snapshot?.nextCursor
                        val loadedMsgs = if (snapshot != null) {
                            mergeLoadedMessages(snapshot.items, isRunning)
                        } else state.messages
                        seedDisplayPumpSettled(loadedMsgs)
                        state = state.copy(
                            running = isRunning,
                            runningThreadIds = if (isRunning) state.runningThreadIds + prevThreadId else state.runningThreadIds,
                            status = if (isRunning) "Codex 正在工作…" else "已连接",
                            hasMoreHistory = snapshot?.hasMore == true,
                            messages = loadedMsgs,
                        )
                        saveSnapshotToCache()
                        publishHostSnapshot(urgent = true)
                    }
                }
                if (client === c && state.connected) {
                    startHealthLoop()
                    scheduleTopThreadPrewarm(c)
                }
            } catch (e: Throwable) {
                if (client !== c) return@launch
                runCatching { c.close() }
                client = null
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
        }
    }

    /** 前台/后台切换：前台恢复时先执行 8 秒探活，健康则仅补齐快照，失联才重连。 */
    fun setForeground(inForeground: Boolean) {
        isForeground = inForeground
        if (inForeground) {
            state.activeThreadId?.takeIf { it.isNotBlank() }?.let {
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
        val c = client
        if (c == null || !state.connected || !c.isAlive()) {
            connect(target, preserveSession = state.activeThreadId != null || state.messages.isNotEmpty())
            return
        }
        resumeProbeJob?.cancel()
        resumeProbeJob = scope.launch {
            val alive = c.probeAlive(RemoteReconnectPolicy.RESUME_PROBE_TIMEOUT_MS)
            if (client !== c) return@launch
            if (!alive) {
                connect(target, preserveSession = state.activeThreadId != null || state.messages.isNotEmpty())
            } else {
                refreshThreads()
                val activeId = state.activeThreadId
                if (!activeId.isNullOrBlank() && currentTurnId == null) {
                    syncActiveThreadItems(activeId)
                }
                startHealthLoop()
            }
        }
    }

    /**
     * 共享代理模式下不轮询线程列表（全靠服务端实时推送），仅每 25s 做一次轻量探活；
     * 兼容降级模式下才回落到 4s 轮询以感知外部进程变化。
     */
    private fun startHealthLoop() {
        healthJob?.cancel()
        if (closedByUser) return
        val c = client ?: return
        healthJob = scope.launch {
            while (!closedByUser && client === c && state.connected) {
                val isLegacy = c.currentTransportMode() == CodexTransportMode.LEGACY_TCP_WS
                delay(if (isLegacy) 4_000L else RemoteReconnectPolicy.HEALTH_CHECK_INTERVAL_MS)
                if (closedByUser || client !== c || !state.connected) break
                if (isLegacy && isForeground) {
                    pollLegacyThreads(c)
                } else {
                    val ok = c.probeAlive(RemoteReconnectPolicy.RESUME_PROBE_TIMEOUT_MS)
                    if (!ok && client === c && state.connected && !closedByUser) {
                        val target = entry ?: break
                        connect(target, preserveSession = true)
                        break
                    }
                }
            }
        }
    }

    private suspend fun pollLegacyThreads(c: CodexClient) {
        val threads = runCatching { c.listThreads(true) }.getOrNull() ?: return
        if (client !== c || !state.connected) return
        val decorated = threads.map { it.copy(pinned = it.id in state.pinnedThreadIds) }
        val advanced = recordThreadTimestamps(decorated)
        val activeId = state.activeThreadId
        val activeSummary = if (!activeId.isNullOrBlank()) decorated.firstOrNull { it.id == activeId } else null
        val serverRunning = isCodexActiveStatus(activeSummary?.status) ||
            (!activeId.isNullOrBlank() && activeId in advanced)
        val runningIds = computeRunningThreadIds(decorated, advanced)
        val becameIdle = state.running && activeSummary != null &&
            !isCodexActiveStatus(activeSummary.status) && activeId !in runningIds && currentTurnId == null
        val becameRunning = !state.running && serverRunning
        state = state.copy(
            threads = decorated,
            runningThreadIds = runningIds,
            running = when {
                becameRunning -> true
                becameIdle -> false
                else -> state.running
            },
            status = when {
                becameRunning -> "Codex 正在工作…"
                becameIdle -> if (activeSummary?.status == "systemError") "本轮失败" else "已连接"
                else -> state.status
            },
        )
        if (!activeId.isNullOrBlank() && currentTurnId == null) {
            syncActiveThreadItems(activeId, forceRunning = if (serverRunning) true else null)
        }
    }

    private fun recordThreadTimestamps(threads: List<CodexThreadSummary>): Set<String> {
        val now = System.currentTimeMillis()
        val advanced = mutableSetOf<String>()
        if (hasInitialThreadsSnapshot) {
            for (t in threads) {
                val prev = lastThreadUpdatedAt[t.id]
                if (prev != null && t.updatedAt > prev) {
                    advanced += t.id
                    lastExternalActivityAt[t.id] = now
                } else if (isCodexActiveStatus(t.status)) {
                    lastExternalActivityAt[t.id] = now
                }
            }
        }
        for (t in threads) lastThreadUpdatedAt[t.id] = t.updatedAt
        hasInitialThreadsSnapshot = true
        return advanced
    }

    private fun computeRunningThreadIds(threads: List<CodexThreadSummary>, advanced: Set<String>): Set<String> {
        val now = System.currentTimeMillis()
        val out = mutableSetOf<String>()
        for (t in threads) {
            if (isCodexActiveStatus(t.status) || t.id in advanced) {
                out += t.id
            } else {
                val last = lastExternalActivityAt[t.id] ?: 0L
                if (now - last < 15_000L) out += t.id
            }
        }
        if (state.running) state.activeThreadId?.let { out += it }
        return out
    }

    private fun syncActiveThreadItems(threadId: String, forceRunning: Boolean? = null) {
        val c = client ?: return
        scope.launch {
            val snapshot = runCatching { c.loadThreadSnapshot(threadId) }.getOrNull() ?: return@launch
            if (client !== c || state.activeThreadId != threadId) return@launch
            val isRunning = (forceRunning == true) || snapshot.hasActiveTurn || (state.running && forceRunning != false)
            if (snapshot.hasActiveTurn) lastExternalActivityAt[threadId] = System.currentTimeMillis()
            val merged = mergeLoadedMessages(snapshot.items, isRunning)
            val nextRunningIds = if (isRunning) state.runningThreadIds + threadId else {
                val summary = state.threads.firstOrNull { it.id == threadId }
                if (isCodexActiveStatus(summary?.status)) state.runningThreadIds + threadId
                else state.runningThreadIds - threadId
            }
            olderCursor = snapshot.nextCursor
            state = state.copy(
                messages = if (merged.isNotEmpty() || state.messages.isEmpty()) merged else state.messages,
                running = isRunning,
                runningThreadIds = nextRunningIds,
                hasMoreHistory = snapshot.hasMore,
                status = when {
                    isRunning -> "Codex 正在工作…"
                    state.connected && state.running -> "已连接"
                    else -> state.status
                },
            )
            saveSnapshotToCache()
            publishHostSnapshot(urgent = false)
        }
    }

    private fun mergeLoadedMessages(items: List<JsonObject>, isRunning: Boolean): List<CodexMessage> {
        val mapped = items.mapIndexedNotNull { idx, item ->
            val isLast = idx == items.lastIndex
            itemToMessage(item, final = !(isRunning && isLast))
        }
        val pendingUsers = state.messages.filter { it.pending }
        return if (pendingUsers.isNotEmpty() && mapped.none { it.role == CodexRole.USER && pendingUsers.any { p -> p.text == it.text } }) {
            mapped + pendingUsers
        } else {
            mapped
        }
    }

    private fun isCodexActiveStatus(status: String?): Boolean = status == "active"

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
    // 会话 CRUD（置顶 / 重命名 / 分支 / 归档 / 删除 / 历史分页）
    // ---------------------------------------------------------------------

    /**
     * 新建线程的默认工作目录：优先当前会话 cwd，其次最近一条有效工作区的线程，最后才用连接配置 / 远端默认值。
     * 避免「+」新建落到 $HOME 或默认目录，与桌面工作区出现目录不一致。
     */
    private fun defaultThreadCwd(): String? =
        state.activeCwd?.takeIf { it.isNotBlank() }
            ?: state.threads.firstOrNull { !it.archived && it.cwd.isNotBlank() }?.cwd

    fun newThread(cwdOverride: String? = null) {
        if (!state.connected) return
        val c = client ?: return
        scope.launch {
            val home = state.remoteHome.ifBlank { c.remoteHome() }
            val targetCwd = (
                cwdOverride?.trim()?.takeIf { it.isNotBlank() }
                    ?: defaultThreadCwd()
                    ?: entry?.codexCwd?.trim()?.takeIf { it.isNotBlank() }
                )?.let { normalizeWorkspaceCwd(it, home) }
            state = state.copy(status = "正在创建会话…", error = null)
            try {
                val opened = c.startThread(cwd = targetCwd, model = state.model, permissionPreset = state.permissionPreset)
                val threads = runCatching { c.listThreads(true) }.getOrDefault(state.threads)
                    .map { it.copy(pinned = it.id in state.pinnedThreadIds) }
                currentTurnId = null
                olderCursor = null
                val isRunning = isCodexActiveStatus(opened.status)
                state = state.copy(
                    activeThreadId = opened.id,
                    activeCwd = targetCwd,
                    messages = emptyList(),
                    hasMoreHistory = false,
                    approvals = emptyList(),
                    questions = emptyList(),
                    queuedItems = emptyList(),
                    todos = emptyList(),
                    diffArtifacts = emptyList(),
                    running = isRunning,
                    model = state.model ?: opened.model,
                    reasoningEffort = opened.reasoningEffort ?: state.reasoningEffort,
                    permissionPreset = opened.permissionPreset ?: state.permissionPreset,
                    threads = threads,
                    status = if (isRunning) "Codex 正在工作…" else "已连接",
                )
                refreshSkills(targetCwd)
                saveSnapshotToCache()
                publishHostSnapshot(urgent = false)
            } catch (e: Throwable) {
                state = state.copy(status = "已连接", error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun loadThreadWithResume(
        c: CodexClient,
        threadId: String,
    ): Pair<CodexOpenedThread?, CodexThreadSnapshot?> = coroutineScope {
        val resumeDeferred = async {
            runCatching { c.resumeThread(threadId, permissionPreset = state.permissionPreset) }.getOrNull()
        }
        val snapDeferred = async {
            runCatching { c.loadThreadSnapshot(threadId) }.getOrNull()
        }
        val opened = resumeDeferred.await()
        // 兼容极少数要求先 resume 才允许 read 的旧版 LEGACY_TCP_WS 服务端
        val snap = snapDeferred.await() ?: runCatching { c.loadThreadSnapshot(threadId) }.getOrNull()
        opened to snap
    }

    private fun scheduleTopThreadPrewarm(c: CodexClient) {
        val cache = snapshotCache ?: return
        val hostId = entry?.id ?: return
        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            delay(800L)
            val candidates = state.threads
                .asSequence()
                .filter { !it.archived && it.id != state.activeThreadId }
                .take(3)
                .toList()
            var warmed = 0
            for (cand in candidates) {
                if (closedByUser || client !== c || !state.connected || state.running) break
                if (cache.hasSessionInMemory(hostId, cand.id)) {
                    warmed++
                    continue
                }
                // 仅只读 loadThreadSnapshot，绝不调用 resumeThread，不干扰桌面端
                val snap = runCatching { c.loadThreadSnapshot(cand.id, limit = 30) }.getOrNull()
                if (snap != null && snap.items.isNotEmpty()) {
                    val msgs = snap.items.mapNotNull { itemToMessage(it, final = true) }
                    if (msgs.isNotEmpty()) {
                        cache.saveSession(
                            hostId,
                            RemoteHostSnapshotCache.SessionTranscriptSnapshot(
                                sessionId = cand.id,
                                cwd = cand.cwd,
                                hasMoreHistory = snap.hasMore,
                                olderCursor = snap.nextCursor,
                                messages = msgs.map { it.toCachedMessage() },
                            ),
                        )
                        warmed++
                    }
                }
                delay(300L)
            }
            if (warmed > 0 && client === c && state.connected) {
                scope.launch {
                    state = state.copy(latencyMetrics = state.latencyMetrics.copy(prewarmedCount = warmed))
                }
            }
        }
    }

    private fun seedDisplayPumpSettled(messages: List<CodexMessage>) {
        authoritativeAssistantText.clear()
        val lastAssistant = messages.lastOrNull { it.role == CodexRole.ASSISTANT }
        if (lastAssistant != null) {
            authoritativeAssistantText[lastAssistant.id] = lastAssistant.text
        }
        displayPump.seedSettled(lastAssistant?.id, lastAssistant?.text.orEmpty())
    }

    fun openThread(threadId: String) {
        if (!state.connected) return
        val c = client ?: return
        prewarmJob?.cancel()
        prewarmJob = null
        scope.launch {
            flushPendingDeltasNow()
            displayPumpJob?.cancel()
            displayPumpJob = null
            displayPump.reset()
            authoritativeAssistantText.clear()
            pendingSendStartedAtMs = null

            val hostId = entry?.id.orEmpty()
            val openedAt = System.currentTimeMillis()
            val summary = state.threads.firstOrNull { it.id == threadId }
            val cachedSession = snapshotCache?.loadSessionFromMemory(hostId, threadId)
                ?: withContext(Dispatchers.IO) { snapshotCache?.loadSession(hostId, threadId) }
            val cachedMessages = cachedSession?.messages?.map { it.toCodexMessage() }.orEmpty()
            val resolvedCwd = summary?.cwd?.takeIf { it.isNotBlank() }
                ?: cachedSession?.cwd?.takeIf { it.isNotBlank() }
                ?: state.activeCwd
            val cacheHit = cachedMessages.isNotEmpty()
            currentTurnId = null
            olderCursor = cachedSession?.olderCursor
            hostCallbacks?.onClearSessionNotifications(threadId)

            // 立即切会话并渲染热缓存（0ms 秒开），绝不阻塞等远端 3 次串行 RPC
            if (cacheHit) {
                seedDisplayPumpSettled(cachedMessages)
                val openMs = (System.currentTimeMillis() - openedAt).coerceAtLeast(0L)
                state = state.copy(
                    activeThreadId = threadId,
                    activeCwd = resolvedCwd,
                    messages = cachedMessages,
                    hasMoreHistory = cachedSession?.hasMoreHistory == true,
                    approvals = emptyList(),
                    questions = emptyList(),
                    queuedItems = emptyList(),
                    status = if (isCodexActiveStatus(summary?.status)) "Codex 正在工作…" else "已连接",
                    error = null,
                    latencyMetrics = state.latencyMetrics.copy(
                        lastSessionOpenMs = openMs,
                        lastSessionOpenFromCache = true,
                    ),
                )
            } else {
                state = state.copy(
                    activeThreadId = threadId,
                    activeCwd = resolvedCwd,
                    messages = emptyList(),
                    hasMoreHistory = false,
                    approvals = emptyList(),
                    questions = emptyList(),
                    queuedItems = emptyList(),
                    status = "正在加载会话…",
                    error = null,
                )
            }

            try {
                // 并发执行 resumeThread + loadThreadSnapshot，彻底移除对 listThreads 的同步阻塞
                val (opened, snapshot) = loadThreadWithResume(c, threadId)
                if (client !== c || state.activeThreadId != threadId) return@launch
                if (snapshot == null) {
                    if (!cacheHit) {
                        state = state.copy(status = "已连接", error = "加载会话失败：未返回会话内容")
                    }
                    return@launch
                }
                val isThreadRunning = isCodexActiveStatus(opened?.status) ||
                    isCodexActiveStatus(summary?.status) ||
                    snapshot.hasActiveTurn
                if (isThreadRunning) {
                    lastExternalActivityAt[threadId] = System.currentTimeMillis()
                    runningSinceByThread.putIfAbsent(threadId, System.currentTimeMillis())
                }
                val messages = mergeLoadedMessages(snapshot.items, isThreadRunning)
                seedDisplayPumpSettled(messages)
                val runningIds = if (isThreadRunning) state.runningThreadIds + threadId else state.runningThreadIds - threadId
                olderCursor = snapshot.nextCursor
                val nextMetrics = if (cacheHit) state.latencyMetrics else state.latencyMetrics.copy(
                    lastSessionOpenMs = (System.currentTimeMillis() - openedAt).coerceAtLeast(0L),
                    lastSessionOpenFromCache = false,
                )
                state = state.copy(
                    activeThreadId = threadId,
                    activeCwd = resolvedCwd,
                    messages = messages,
                    hasMoreHistory = snapshot.hasMore,
                    running = isThreadRunning,
                    runningThreadIds = runningIds,
                    model = opened?.model ?: summary?.model ?: state.model,
                    reasoningEffort = opened?.reasoningEffort ?: summary?.reasoningEffort ?: state.reasoningEffort,
                    permissionPreset = opened?.permissionPreset ?: state.permissionPreset,
                    status = if (isThreadRunning) "Codex 正在工作…" else "已连接",
                    latencyMetrics = nextMetrics,
                )
                refreshSkills(resolvedCwd)
                saveSnapshotToCache()
                publishHostSnapshot(urgent = false)
            } catch (e: Throwable) {
                if (!cacheHit) {
                    state = state.copy(status = "已连接", error = "加载会话失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun loadOlderHistory() {
        val c = client ?: return
        val threadId = state.activeThreadId ?: return
        val cursor = olderCursor ?: return
        if (state.loadingOlderHistory) return
        scope.launch {
            state = state.copy(loadingOlderHistory = true)
            runCatching { c.loadThreadSnapshot(threadId, cursor = cursor, limit = 30) }
                .onSuccess { snap ->
                    if (client === c && state.activeThreadId == threadId) {
                        olderCursor = snap.nextCursor
                        val older = snap.items.mapNotNull { itemToMessage(it, final = true) }
                        val existingIds = state.messages.map { it.id }.toHashSet()
                        val prepend = older.filterNot { it.id in existingIds }
                        state = state.copy(
                            messages = prepend + state.messages,
                            hasMoreHistory = snap.hasMore,
                            loadingOlderHistory = false,
                        )
                    }
                }
                .onFailure {
                    state = state.copy(loadingOlderHistory = false)
                }
        }
    }

    private fun applyThreadOverlays(raw: List<CodexThreadSummary>): List<CodexThreadSummary> =
        mergeCodexThreadsWithOverlay(
            host = raw,
            pinned = pinnedOverlay.snapshot(),
            titles = titleOverlay.snapshot(),
            archived = archivedOverlay.snapshot(),
            deletedIds = deletedOverlay.snapshot().keys,
        )

    private fun effectivePinnedIds(base: Set<String>): Set<String> {
        val out = base.toMutableSet()
        for ((id, want) in pinnedOverlay.snapshot()) {
            if (want) out += id else out -= id
        }
        return out
    }

    fun togglePinThread(threadId: String) {
        val c = client ?: return
        val nextPinned = threadId !in state.pinnedThreadIds
        val seq = pinnedOverlay.put(threadId, nextPinned)
        val baseThreads = hostThreadsRaw.ifEmpty { state.threads }
        state = state.copy(
            pinnedThreadIds = effectivePinnedIds(state.pinnedThreadIds),
            threads = applyThreadOverlays(baseThreads),
        )
        scope.launch {
            runCatching {
                c.setThreadPinned(threadId, nextPinned, pinnedSectionId)
                val (secId, ids) = c.listPinnedSection()
                pinnedSectionId = secId
                hostThreadsRaw = baseThreads.map { it.copy(pinned = it.id in ids) }
                pinnedOverlay.clear(threadId, seq)
                state = state.copy(
                    pinnedThreadIds = effectivePinnedIds(ids),
                    threads = applyThreadOverlays(hostThreadsRaw),
                )
            }.onFailure {
                pinnedOverlay.clear(threadId, seq)
                state = state.copy(
                    pinnedThreadIds = effectivePinnedIds(baseThreads.filter { it.pinned }.map { it.id }.toSet()),
                    threads = applyThreadOverlays(baseThreads),
                    error = "置顶同步失败：${it.message ?: it.javaClass.simpleName}",
                )
            }
        }
    }

    fun renameThread(threadId: String, title: String) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val c = client ?: return
        val seq = titleOverlay.put(threadId, clean)
        val baseThreads = hostThreadsRaw.ifEmpty { state.threads }
        state = state.copy(threads = applyThreadOverlays(baseThreads))
        scope.launch {
            runCatching { c.renameThread(threadId, clean) }
                .onSuccess {
                    hostThreadsRaw = baseThreads.map { if (it.id == threadId) it.copy(preview = clean) else it }
                    titleOverlay.clear(threadId, seq)
                    state = state.copy(threads = applyThreadOverlays(hostThreadsRaw))
                }
                .onFailure {
                    titleOverlay.clear(threadId, seq)
                    state = state.copy(
                        threads = applyThreadOverlays(baseThreads),
                        error = "重命名失败：${it.message ?: it.javaClass.simpleName}",
                    )
                }
        }
    }

    fun forkThread(threadId: String) {
        val c = client ?: return
        scope.launch {
            state = state.copy(status = "正在创建分支会话…", error = null)
            runCatching { c.forkThread(threadId) }
                .onSuccess { forked ->
                    refreshThreads()
                    openThread(forked.id)
                }
                .onFailure {
                    state = state.copy(status = "已连接", error = "创建分支失败：${it.message ?: it.javaClass.simpleName}")
                }
        }
    }

    fun archiveThread(threadId: String) {
        val c = client ?: return
        val currentArchived = state.threads.firstOrNull { it.id == threadId }?.archived == true
        val targetArchive = !currentArchived
        val seq = archivedOverlay.put(threadId, targetArchive)
        val baseThreads = hostThreadsRaw.ifEmpty { state.threads }
        state = state.copy(threads = applyThreadOverlays(baseThreads))
        scope.launch {
            runCatching { c.archiveThread(threadId, targetArchive) }
                .onSuccess {
                    hostThreadsRaw = baseThreads.map { if (it.id == threadId) it.copy(archived = targetArchive) else it }
                    archivedOverlay.clear(threadId, seq)
                    state = state.copy(threads = applyThreadOverlays(hostThreadsRaw))
                    saveSnapshotToCache()
                }
                .onFailure {
                    archivedOverlay.clear(threadId, seq)
                    state = state.copy(
                        threads = applyThreadOverlays(baseThreads),
                        error = "${if (targetArchive) "归档" else "取消归档"}失败：${it.message ?: it.javaClass.simpleName}",
                    )
                }
        }
    }

    fun deleteThread(threadId: String) {
        val c = client ?: return
        val seq = deletedOverlay.put(threadId, true)
        val baseThreads = hostThreadsRaw.ifEmpty { state.threads }
        val clearedActive = state.activeThreadId == threadId
        if (clearedActive) {
            displayPump.reset()
            authoritativeAssistantText.clear()
        }
        state = state.copy(
            threads = applyThreadOverlays(baseThreads),
            pinnedThreadIds = state.pinnedThreadIds - threadId,
            activeThreadId = if (clearedActive) null else state.activeThreadId,
            messages = if (clearedActive) emptyList() else state.messages,
        )
        scope.launch {
            runCatching { c.deleteThread(threadId) }
                .onSuccess {
                    hostThreadsRaw = baseThreads.filterNot { it.id == threadId }
                    deletedOverlay.clear(threadId, seq)
                    entry?.id?.let { hid -> scope.launch(Dispatchers.IO) { snapshotCache?.deleteSession(hid, threadId) } }
                    state = state.copy(threads = applyThreadOverlays(hostThreadsRaw))
                    saveSnapshotToCache()
                }
                .onFailure {
                    deletedOverlay.clear(threadId, seq)
                    state = state.copy(
                        threads = applyThreadOverlays(baseThreads),
                        error = "删除会话失败：${it.message ?: it.javaClass.simpleName}",
                    )
                }
        }
    }

    // ---------------------------------------------------------------------
    // 发送 / 运行中排队插话 (`turn/steer`) / `/` 指令与 Skills
    // ---------------------------------------------------------------------

    suspend fun uploadAttachment(fileName: String, bytes: ByteArray): String {
        val c = client ?: throw IllegalStateException("Codex 尚未连接")
        return c.uploadAttachment(fileName, bytes)
    }

    fun send(text: String, attachments: List<RemoteAttachmentPayload> = emptyList()) {
        val content = text.trim()
        if ((content.isEmpty() && attachments.isEmpty()) || !state.connected) return
        val c = client ?: return
        val activeThread = state.activeThreadId
        // 运行中支持官方 `turn/steer` 插话/排队，不再直接阻断！
        if (state.running && activeThread != null) {
            scope.launch {
                val qId = "steer-${optimisticSeq++}"
                state = state.copy(
                    queuedItems = state.queuedItems + LiveSession.QueuedMessageItem(id = qId, text = content),
                )
                runCatching { c.steerTurn(activeThread, currentTurnId, content, attachments) }
                    .onFailure { e ->
                        state = state.copy(
                            queuedItems = state.queuedItems.filterNot { it.id == qId },
                            error = "插话/排队失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
            }
            return
        }
        if (activeThread == null) {
            newThreadAndSend(c, content, attachments)
            return
        }
        scope.launch { dispatchTurn(c, activeThread, content, attachments) }
    }

    fun executeSlashCommand(line: String) {
        val trimmed = line.trim()
        val cmd = trimmed.substringBefore(' ').lowercase()
        val c = client ?: return
        val activeId = state.activeThreadId
        when (cmd) {
            "/new", "/clear" -> newThread(state.activeCwd)
            "/compact" -> {
                if (activeId != null) {
                    scope.launch {
                        state = state.copy(status = "正在压缩上下文…")
                        runCatching { c.compactThread(activeId) }
                            .onSuccess { state = state.copy(status = "已触发上下文压缩") }
                            .onFailure { state = state.copy(status = "已连接", error = "压缩失败：${it.message}") }
                    }
                }
            }
            "/fork" -> if (activeId != null) forkThread(activeId)
            else -> send(trimmed)
        }
    }

    fun refreshSkills(cwdOverride: String? = null) {
        val c = client ?: return
        scope.launch {
            val skills = runCatching { c.listSkills(cwdOverride ?: state.activeCwd) }.getOrDefault(emptyList())
            if (client === c && skills.isNotEmpty()) {
                state = state.copy(skills = skills)
            }
        }
    }

    private fun newThreadAndSend(
        c: CodexClient,
        content: String,
        attachments: List<RemoteAttachmentPayload>,
    ) {
        scope.launch {
            state = state.copy(status = "正在创建会话…", error = null)
            val home = state.remoteHome.ifBlank { c.remoteHome() }
            val targetCwd = (
                defaultThreadCwd()
                    ?: entry?.codexCwd?.trim()?.takeIf { it.isNotBlank() }
                )?.let { normalizeWorkspaceCwd(it, home) }
            val threadId = try {
                val opened = c.startThread(cwd = targetCwd, model = state.model, permissionPreset = state.permissionPreset)
                val threads = runCatching { c.listThreads(true) }.getOrDefault(state.threads)
                    .map { it.copy(pinned = it.id in state.pinnedThreadIds) }
                state = state.copy(
                    activeThreadId = opened.id,
                    activeCwd = targetCwd,
                    messages = emptyList(),
                    approvals = emptyList(),
                    questions = emptyList(),
                    model = state.model ?: opened.model,
                    reasoningEffort = opened.reasoningEffort ?: state.reasoningEffort,
                    permissionPreset = opened.permissionPreset ?: state.permissionPreset,
                    threads = threads,
                    status = "已连接",
                )
                opened.id
            } catch (e: Throwable) {
                state = state.copy(status = "已连接", error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                return@launch
            }
            dispatchTurn(c, threadId, content, attachments)
        }
    }

    private suspend fun dispatchTurn(
        c: CodexClient,
        threadId: String,
        content: String,
        attachments: List<RemoteAttachmentPayload>,
    ) {
        prewarmJob?.cancel()
        prewarmJob = null
        pendingSendStartedAtMs = System.currentTimeMillis()
        val optimisticId = "pending-${optimisticSeq++}"
        val bubbleAttachments = RemoteAttachmentHelper.toMessageAttachments(attachments)
        runningSinceByThread[threadId] = System.currentTimeMillis()
        state = state.copy(
            running = true,
            runningThreadIds = state.runningThreadIds + threadId,
            error = null,
            status = "Codex 正在工作…",
            ownSendEpoch = state.ownSendEpoch + 1L,
            messages = state.messages + CodexMessage(
                id = optimisticId,
                role = CodexRole.USER,
                text = RemoteAttachmentHelper.displayTextForBubble(content, attachments),
                pending = true,
                attachments = bubbleAttachments,
            ),
        )
        publishHostSnapshot(urgent = true)
        try {
            val turnId = c.startTurn(
                threadId = threadId,
                text = content,
                attachments = attachments,
                model = state.model,
                effort = state.reasoningEffort,
                permissionPreset = state.permissionPreset,
            )
            if (turnId.isNotBlank() && state.running) currentTurnId = turnId
        } catch (e: Throwable) {
            pendingSendStartedAtMs = null
            currentTurnId = null
            state = state.copy(
                running = false,
                runningThreadIds = state.runningThreadIds - threadId,
                status = "已连接",
                messages = state.messages.filterNot { it.id == optimisticId } +
                    CodexMessage("send-error-${System.nanoTime()}", CodexRole.ERROR, "发送失败：${e.message ?: e.javaClass.simpleName}"),
            )
            publishHostSnapshot(urgent = true)
        }
    }

    fun interrupt() {
        val c = client ?: return
        val threadId = state.activeThreadId ?: return
        val turnId = currentTurnId.orEmpty()
        scope.launch {
            runCatching { c.interrupt(threadId, turnId) }
                .onFailure { state = state.copy(error = "停止失败：${it.message ?: it.javaClass.simpleName}") }
            state = state.copy(status = "正在停止…")
        }
    }

    fun respondApproval(approval: CodexApproval, decision: String) {
        val c = client ?: return
        val payload = when (approval.method) {
            "item/permissions/requestApproval" -> when (decision) {
                "accept", "acceptForSession" -> buildJsonObject {
                    put("permissions", approval.permissionsJson ?: buildJsonObject {})
                    put("scope", if (decision == "acceptForSession") "session" else "turn")
                }
                else -> buildJsonObject {
                    put("permissions", buildJsonObject {})
                    put("scope", "turn")
                }
            }
            "mcpServer/elicitation/request" -> buildJsonObject {
                put("action", if (decision == "decline") "decline" else "accept")
            }
            else -> buildJsonObject { put("decision", decision) }
        }
        val seq = dismissedApprovalOverlay.put(approval.stableId, true)
        state = state.copy(approvals = state.approvals.filterNot { it.requestId == approval.requestId })
        publishHostSnapshot(urgent = true)
        runCatching { c.respond(approval.requestId, payload) }
            .onFailure {
                dismissedApprovalOverlay.clear(approval.stableId, seq)
                state = state.copy(
                    approvals = (state.approvals + approval).distinctBy { it.stableId },
                    error = "提交审批失败：${it.message ?: it.javaClass.simpleName}",
                )
                publishHostSnapshot(urgent = true)
            }
    }

    fun respondQuestion(request: CodexQuestionRequest, answers: List<DshCards.AnswerItem>) {
        val c = client ?: return
        val answerMap = buildJsonObject {
            for (q in request.card.questions) {
                val item = answers.firstOrNull { it.id == q.id }
                val values = buildList {
                    if (item != null) {
                        addAll(item.selected.filter { it.isNotBlank() })
                        item.custom?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
                put(
                    q.id,
                    buildJsonObject {
                        put("answers", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
                    },
                )
            }
        }
        val seq = dismissedQuestionOverlay.put(request.stableId, true)
        state = state.copy(questions = state.questions.filterNot { it.requestId == request.requestId })
        publishHostSnapshot(urgent = true)
        runCatching { c.respond(request.requestId, buildJsonObject { put("answers", answerMap) }) }
            .onFailure {
                dismissedQuestionOverlay.clear(request.stableId, seq)
                state = state.copy(
                    questions = (state.questions + request).distinctBy { it.stableId },
                    error = "提交回答失败：${it.message ?: it.javaClass.simpleName}",
                )
                publishHostSnapshot(urgent = true)
            }
    }

    fun selectPermission(preset: String) {
        val normalized = when (preset) {
            "read-only", "workspace-write", "danger-full-access" -> preset
            else -> "workspace-write"
        }
        state = state.copy(permissionPreset = normalized, error = null)
    }

    fun selectModel(modelId: String, effort: String?) {
        state = state.copy(model = modelId, reasoningEffort = effort, error = null)
        val c = client ?: return
        val threadId = state.activeThreadId ?: return
        scope.launch { runCatching { c.updateThreadSettings(threadId, modelId, effort) } }
    }

    fun refreshModels() {
        val c = client ?: return
        scope.launch {
            runCatching { c.listModels() }
                .onSuccess { models ->
                    val defaultModelId = models.firstOrNull { it.isDefault }?.id ?: models.firstOrNull()?.id
                    state = state.copy(models = models, defaultModelId = defaultModelId)
                }
                .onFailure {
                    state = state.copy(error = "读取 Codex 模型目录失败：${it.message ?: it.javaClass.simpleName}")
                }
        }
    }

    // ---------------------------------------------------------------------
    // 目录浏览 / 右侧文件浏览 / SSH PTY 终端
    // ---------------------------------------------------------------------

    fun browseHostDirectories(path: String?) {
        val c = client ?: return
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            runCatching { c.listHostDirectories(path) }
                .onSuccess { listing ->
                    if (client === c) {
                        state = state.copy(hostDirectoryListing = listing, hostDirectoryLoading = false, hostDirectoryError = null)
                    }
                }
                .onFailure { e ->
                    if (client === c) {
                        state = state.copy(hostDirectoryLoading = false, hostDirectoryError = e.message ?: "读取目录失败")
                    }
                }
        }
    }

    fun createHostDirectoryAndEnter(parentPath: String, name: String) {
        val c = client ?: return
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            runCatching {
                val created = c.createHostDirectory(parentPath, name)
                c.listHostDirectories(created)
            }.onSuccess { listing ->
                if (client === c) {
                    state = state.copy(hostDirectoryListing = listing, hostDirectoryLoading = false, hostDirectoryError = null)
                }
            }.onFailure { e ->
                if (client === c) {
                    state = state.copy(hostDirectoryLoading = false, hostDirectoryError = e.message ?: "创建文件夹失败")
                }
            }
        }
    }

    fun browseRemoteFiles(path: String? = null) {
        val c = client ?: return
        scope.launch {
            val target = path ?: state.activeCwd?.takeIf { it.isNotBlank() } ?: state.remoteHome.ifBlank { null }
            state = state.copy(remoteFilesLoading = true, remoteFilesError = null)
            runCatching { c.listRemoteFiles(target) }
                .onSuccess { listing ->
                    if (client === c) {
                        state = state.copy(remoteFiles = listing, remoteFilesLoading = false, remoteFilesError = null)
                    }
                }
                .onFailure { e ->
                    if (client === c) {
                        state = state.copy(remoteFilesLoading = false, remoteFilesError = e.message ?: "读取远端文件失败")
                    }
                }
        }
    }

    suspend fun readRemoteFileBytes(path: String): ByteArray {
        val c = client ?: throw IllegalStateException("Codex 尚未连接")
        return c.readRemoteFileBytes(path)
    }

    fun openTerminal(cwd: String? = null) {
        val c = client ?: return
        if (ptyShell?.isConnected == true) return
        closeTerminal()
        scope.launch {
            state = state.copy(terminalError = null, terminalRunning = true)
            runCatching {
                c.openPtyShell(cols = 96, rows = 28, cwd = cwd ?: state.activeCwd)
            }.onSuccess { shell ->
                ptyShell = shell
                terminalReadJob = scope.launch(Dispatchers.IO) {
                    val buf = ByteArray(4096)
                    val acc = StringBuilder()
                    try {
                        while (shell.isConnected) {
                            val n = shell.input.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                val chunk = String(buf, 0, n, Charsets.UTF_8)
                                acc.append(chunk)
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
            }.onFailure { e ->
                state = state.copy(terminalRunning = false, terminalError = e.message ?: "打开远端终端失败")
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
    // RemoteIslandActionHandler（流体云 / 实况通知一键操作）
    // ---------------------------------------------------------------------

    override fun handleApprove(eventId: String, approved: Boolean) {
        scope.launch {
            val target = state.approvals.firstOrNull { it.stableId == eventId }
                ?: state.approvals.firstOrNull()
                ?: return@launch
            respondApproval(target, if (approved) "accept" else "decline")
        }
    }

    override fun handleAnswer(callId: String, questionId: String, optionIndex: Int) {
        scope.launch {
            val req = state.questions.firstOrNull { it.card.callId == callId || it.stableId == callId }
                ?: state.questions.firstOrNull()
                ?: return@launch
            val q = req.card.questions.firstOrNull { it.id == questionId } ?: req.card.questions.firstOrNull() ?: return@launch
            val selected = if (optionIndex in q.options.indices) listOf(q.options[optionIndex].label) else emptyList()
            respondQuestion(req, listOf(DshCards.AnswerItem(id = q.id, selected = selected)))
        }
    }

    override fun handleStop(sessionId: String) {
        scope.launch {
            if (sessionId.isBlank() || sessionId == state.activeThreadId) interrupt()
        }
    }

    override fun handleOpenSession(sessionId: String) {
        scope.launch {
            if (sessionId.isNotBlank() && sessionId != state.activeThreadId) openThread(sessionId)
        }
    }

    fun close() {
        closedByUser = true
        saveSnapshotToCache()
        closeTerminal()
        prewarmJob?.cancel()
        displayPumpJob?.cancel()
        displayPump.reset()
        deltaFlushJob?.cancel()
        healthJob?.cancel()
        healthJob = null
        resumeProbeJob?.cancel()
        resumeProbeJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        client?.close()
        client = null
        runCatching { scope.cancel() }
    }

    // ---------------------------------------------------------------------
    // 服务端请求（审批 / 权限 / 提问 / MCP Elicitation）
    // ---------------------------------------------------------------------

    private fun handleServerRequest(requestId: JsonElement, method: String, params: JsonObject) {
        val c = client ?: return
        val tid = params.str("threadId") ?: state.activeThreadId.orEmpty()
        when (method) {
            "item/commandExecution/requestApproval", "execCommandApproval" -> {
                val command = params.str("command").orEmpty()
                val cwd = params.str("cwd").orEmpty()
                val reason = params.str("reason").orEmpty()
                val detail = buildString {
                    if (command.isNotBlank()) appendLine(command)
                    if (cwd.isNotBlank()) appendLine("目录：$cwd")
                    if (reason.isNotBlank()) append("原因：$reason")
                }.trim()
                val approval = CodexApproval(requestId, method, "执行命令", detail, command, threadId = tid)
                state = state.copy(approvals = state.approvals + approval)
                notifyApproval(approval)
            }
            "item/fileChange/requestApproval", "applyPatchApproval" -> {
                val grantRoot = params.str("grantRoot").orEmpty()
                val reason = params.str("reason").orEmpty()
                val detail = buildString {
                    if (grantRoot.isNotBlank()) appendLine("写入目录：$grantRoot")
                    if (reason.isNotBlank()) append("原因：$reason")
                }.trim().ifBlank { "Codex 请求应用文件修改" }
                val approval = CodexApproval(requestId, method, "修改文件", detail, threadId = tid)
                state = state.copy(approvals = state.approvals + approval)
                notifyApproval(approval)
            }
            "item/permissions/requestApproval" -> {
                val cwd = params.str("cwd").orEmpty()
                val reason = params.str("reason").orEmpty()
                val permissions = params["permissions"]
                val detail = buildString {
                    if (reason.isNotBlank()) appendLine(reason)
                    if (cwd.isNotBlank()) appendLine("目录：$cwd")
                    if (permissions != null) append("权限请求：").append(permissions.toString())
                }.trim().ifBlank { "Codex 请求扩展执行权限" }
                val approval = CodexApproval(
                    requestId = requestId,
                    method = method,
                    title = "扩展权限",
                    detail = detail,
                    permissionsJson = permissions,
                    threadId = tid,
                )
                state = state.copy(approvals = state.approvals + approval)
                notifyApproval(approval)
            }
            "mcpServer/elicitation/request" -> {
                val server = params.str("serverName").orEmpty()
                val msg = params.str("message").orEmpty()
                val url = params.str("url").orEmpty()
                val detail = buildString {
                    if (server.isNotBlank()) appendLine("MCP：$server")
                    if (msg.isNotBlank()) appendLine(msg)
                    if (url.isNotBlank()) append("链接：$url")
                }.trim().ifBlank { "MCP 工具请求确认" }
                val approval = CodexApproval(requestId, method, "MCP 确认", detail, threadId = tid)
                state = state.copy(approvals = state.approvals + approval)
                notifyApproval(approval)
            }
            "item/tool/requestUserInput" -> {
                val itemId = params.str("itemId").orEmpty().ifBlank { "codex-q-$requestId" }
                val secretMap = mutableMapOf<String, Boolean>()
                val questions = params.arr("questions")?.objects().orEmpty().mapIndexed { idx, q ->
                    val qid = q.str("id").orEmpty().ifBlank { "q-$idx" }
                    val header = q.str("header").orEmpty()
                    val prompt = q.str("question").orEmpty()
                    val options = q.arr("options")?.objects().orEmpty().mapNotNull { o ->
                        val label = o.str("label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        DshCards.Option(label = label, description = o.str("description").orEmpty())
                    }
                    secretMap[qid] = q.bool("isSecret") == true
                    DshCards.Question(
                        id = qid,
                        question = prompt.ifBlank { header.ifBlank { "请回答" } },
                        header = header,
                        options = options,
                        multiSelect = false,
                    )
                }
                if (questions.isNotEmpty()) {
                    val card = DshCards.Card(
                        callId = itemId,
                        kind = DshCards.Kind.QUESTION,
                        title = questions.firstOrNull()?.header?.ifBlank { "需要你回答" } ?: "需要你回答",
                        questions = questions,
                    )
                    val qReq = CodexQuestionRequest(
                        requestId = requestId,
                        card = card,
                        isSecretByQuestionId = secretMap,
                        threadId = tid,
                    )
                    state = state.copy(questions = state.questions + qReq)
                    postNotification(
                        kind = NotificationEventKind.QUESTION,
                        sessionId = tid,
                        title = "Codex 需要你回答",
                        body = questions.first().question.take(120),
                        dedupKey = "codex-q:${qReq.stableId}",
                    )
                    publishHostSnapshot(urgent = true)
                } else {
                    c.respondError(requestId, -32602, "提问请求缺少 questions")
                }
            }
            else -> c.respondError(requestId, -32601, "Quay 暂不支持该交互类型：$method")
        }
    }

    private fun notifyApproval(approval: CodexApproval) {
        postNotification(
            kind = NotificationEventKind.APPROVAL,
            sessionId = approval.threadId,
            title = "Codex 请求授权：${approval.title}",
            body = approval.detail.lineSequence().firstOrNull().orEmpty().take(120),
            dedupKey = "codex-appr:${approval.stableId}",
        )
        publishHostSnapshot(urgent = true)
    }

    // ---------------------------------------------------------------------
    // 通知事件归约（含 50ms 渲染节流泵 + 完整桌面端事件同步）
    // ---------------------------------------------------------------------

    private fun handleNotification(method: String, params: JsonObject) {
        when (method) {
            "turn/started" -> {
                val tid = params.str("threadId")
                if (!tid.isNullOrBlank()) {
                    runningSinceByThread[tid] = System.currentTimeMillis()
                    if (tid != state.activeThreadId) {
                        state = state.copy(runningThreadIds = state.runningThreadIds + tid)
                        publishHostSnapshot(urgent = false)
                        return
                    }
                }
                params.obj("turn")?.str("id")?.let { currentTurnId = it }
                state = state.copy(
                    running = true,
                    runningThreadIds = if (!tid.isNullOrBlank()) state.runningThreadIds + tid else state.runningThreadIds,
                    status = "Codex 正在工作…",
                )
                publishHostSnapshot(urgent = true)
            }
            "item/started" -> {
                if (!belongsToActiveThread(params)) return
                flushPendingDeltasNow()
                params.obj("item")?.let { upsertItem(it, final = false) }
                if (!state.running) state = state.copy(running = true, status = "Codex 正在工作…")
            }
            "item/completed" -> {
                if (!belongsToActiveThread(params)) return
                flushPendingDeltasNow()
                params.obj("item")?.let { upsertItem(it, final = true) }
            }
            "item/agentMessage/delta" -> {
                if (!belongsToActiveThread(params)) return
                val itemId = params.str("itemId") ?: return
                enqueueTextDelta(itemId, CodexRole.ASSISTANT, params.str("delta").orEmpty())
            }
            "item/reasoning/summaryTextDelta", "item/reasoning/textDelta" -> {
                if (!belongsToActiveThread(params)) return
                val itemId = params.str("itemId") ?: return
                enqueueTextDelta(itemId, CodexRole.REASONING, params.str("delta").orEmpty())
            }
            "item/plan/delta" -> {
                if (!belongsToActiveThread(params)) return
                val itemId = params.str("itemId") ?: return
                enqueueTextDelta(itemId, CodexRole.ASSISTANT, params.str("delta").orEmpty())
            }
            "item/commandExecution/outputDelta", "item/fileChange/outputDelta", "item/mcpToolCall/progress" -> {
                if (!belongsToActiveThread(params)) return
                val itemId = params.str("itemId") ?: return
                val delta = params.str("delta") ?: params.str("message").orEmpty()
                enqueueToolDelta(itemId, delta)
            }
            "turn/plan/updated" -> {
                if (!belongsToActiveThread(params)) return
                val steps = params.arr("plan")?.objects().orEmpty().mapNotNull { step ->
                    val content = step.str("step")?.takeIf { it.isNotBlank() }
                        ?: step.str("content")?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val rawStatus = step.str("status").orEmpty().lowercase()
                    val status = when {
                        rawStatus.contains("complete") || rawStatus == "done" -> "completed"
                        rawStatus.contains("progress") -> "in_progress"
                        else -> "pending"
                    }
                    DshCards.Todo(content = content, status = status)
                }
                state = state.copy(todos = steps)
                publishHostSnapshot(urgent = false)
            }
            "turn/diff/updated" -> {
                if (!belongsToActiveThread(params)) return
                val rawDiff = params.str("diff").orEmpty()
                if (rawDiff.isNotBlank()) {
                    val parsed = parseUnifiedDiffArtifacts(rawDiff)
                    if (parsed.isNotEmpty()) state = state.copy(diffArtifacts = parsed)
                }
            }
            "thread/queue/changed" -> {
                if (!belongsToActiveThread(params)) return
                val items = (params.arr("items") ?: params.arr("queue"))?.objects().orEmpty().mapIndexed { idx, q ->
                    LiveSession.QueuedMessageItem(
                        id = q.str("id").orEmpty().ifBlank { "q-$idx" },
                        text = q.str("text") ?: q.str("preview").orEmpty(),
                    )
                }
                state = state.copy(queuedItems = items)
            }
            "thread/tokenUsage/updated" -> {
                if (!belongsToActiveThread(params)) return
                val usage = params.obj("tokenUsage") ?: params
                val last = usage.obj("last") ?: usage.obj("total") ?: usage
                val inputTokens = last.long("inputTokens") ?: last.long("input_tokens") ?: 0L
                val cachedInput = last.long("cachedInputTokens") ?: last.long("cached_input_tokens") ?: 0L
                val outputTokens = last.long("outputTokens") ?: last.long("output_tokens") ?: 0L
                val totalTokens = last.long("totalTokens") ?: last.long("total_tokens") ?: (inputTokens + outputTokens)
                val ctxWindow = usage.long("modelContextWindow") ?: usage.long("contextWindow") ?: 0L
                val uncached = (inputTokens - cachedInput).coerceAtLeast(0L)
                val cachePct = if (inputTokens > 0L) ((cachedInput * 100L) / inputTokens).toInt().coerceIn(0, 100) else null
                val turnsCount = state.messages.count { it.role == CodexRole.USER }
                state = state.copy(
                    usageStats = LiveSession.SessionUsageStats(
                        turns = turnsCount,
                        steps = state.messages.size,
                        speedText = null,
                        cacheHitText = cachePct?.let { "$it%" },
                        totalText = if (totalTokens >= 1000L) String.format(java.util.Locale.US, "%.1fk", totalTokens / 1000.0) else "$totalTokens",
                        cacheHitPercent = cachePct,
                        totalTokens = totalTokens,
                        uncachedInputTokens = uncached,
                        cacheReadTokens = cachedInput,
                        outputTokens = outputTokens,
                        contextUsedTokens = totalTokens,
                        contextWindowTokens = ctxWindow,
                    ),
                )
            }
            "turn/completed" -> {
                val tid = params.str("threadId")
                if (!tid.isNullOrBlank() && tid != state.activeThreadId) {
                    runningSinceByThread.remove(tid)
                    state = state.copy(runningThreadIds = state.runningThreadIds - tid)
                    publishHostSnapshot(urgent = false)
                    return
                }
                flushPendingDeltasNow()
                val turn = params.obj("turn")
                currentTurnId = null
                turn?.arr("items")?.objects()?.forEach { upsertItem(it, final = true) }
                // 若匀速吐字队列仍有尾字，让队列 8× 平滑吐空（最长 800ms 自动 settle）
                if (displayPump.hasPendingWork()) {
                    displayPump.markRunFinished()
                    ensureDisplayPumpRunning()
                }
                val turnStatus = turn?.str("status").orEmpty()
                val turnError = turn?.obj("error")?.str("message").orEmpty()
                val messages = if (turnStatus == "failed" && turnError.isNotBlank()) {
                    val errId = "turn-error-${turn?.str("id").orEmpty()}"
                    if (state.messages.any { it.id == errId }) state.messages
                    else state.messages + CodexMessage(errId, CodexRole.ERROR, turnError)
                } else state.messages
                val activeId = state.activeThreadId.orEmpty()
                runningSinceByThread.remove(activeId)
                state = state.copy(
                    running = false,
                    runningThreadIds = state.runningThreadIds - activeId,
                    queuedItems = emptyList(),
                    messages = messages.map { if (it.running) it.copy(running = false) else it },
                    status = when (turnStatus) {
                        "failed" -> "本轮失败"
                        "interrupted" -> "已中断"
                        else -> "已连接"
                    },
                )
                saveSnapshotToCache()
                publishHostSnapshot(urgent = true)
                when (turnStatus) {
                    "failed" -> postNotification(
                        NotificationEventKind.ERROR, activeId, "Codex 任务失败",
                        turnError.ifBlank { "执行出错" }.take(120), "codex-done:$activeId:${turn?.str("id").orEmpty()}",
                    )
                    "interrupted" -> postNotification(
                        NotificationEventKind.INTERRUPTED, activeId, "Codex 已中断",
                        activeThreadTitle(), "codex-done:$activeId:${turn?.str("id").orEmpty()}",
                    )
                    else -> postNotification(
                        NotificationEventKind.COMPLETED, activeId, "Codex 已完成回复",
                        activeThreadTitle(), "codex-done:$activeId:${turn?.str("id").orEmpty()}",
                    )
                }
                refreshThreads()
            }
            "error" -> {
                if (!belongsToActiveThread(params)) return
                val willRetry = params.bool("willRetry") == true
                val message = params.obj("error")?.str("message").orEmpty()
                if (message.isNotBlank() && !willRetry) {
                    val errId = "notice-${System.nanoTime()}"
                    state = state.copy(messages = state.messages + CodexMessage(errId, CodexRole.ERROR, message))
                }
            }
            "serverRequest/resolved" -> {
                val requestId = params["requestId"] ?: return
                state = state.copy(
                    approvals = state.approvals.filterNot { it.requestId == requestId },
                    questions = state.questions.filterNot { it.requestId == requestId },
                )
                publishHostSnapshot(urgent = true)
            }
            "thread/started" -> {
                val thread = params.obj("thread")?.toThreadSummary() ?: return
                if (state.threads.none { it.id == thread.id }) {
                    state = state.copy(threads = listOf(thread) + state.threads)
                }
            }
            "thread/name/updated" -> {
                val threadId = params.str("threadId") ?: return
                val name = params.str("threadName")?.takeIf { it.isNotBlank() } ?: return
                state = state.copy(threads = state.threads.map { if (it.id == threadId) it.copy(preview = name) else it })
            }
            "thread/archived" -> {
                val threadId = params.str("threadId") ?: return
                state = state.copy(threads = state.threads.map { if (it.id == threadId) it.copy(archived = true) else it })
            }
            "thread/unarchived" -> {
                val threadId = params.str("threadId") ?: return
                state = state.copy(threads = state.threads.map { if (it.id == threadId) it.copy(archived = false) else it })
            }
            "thread/deleted" -> {
                val threadId = params.str("threadId") ?: return
                state = state.copy(threads = state.threads.filterNot { it.id == threadId })
            }
            "thread/settings/updated" -> {
                if (!belongsToActiveThread(params)) return
                val m = params.str("model")
                val eff = params.str("reasoningEffort") ?: params.str("effort")
                state = state.copy(model = m ?: state.model, reasoningEffort = eff ?: state.reasoningEffort)
            }
            "skills/changed" -> refreshSkills()
            "thread/status/changed" -> {
                val threadId = params.str("threadId") ?: return
                val status = params.obj("status")?.str("type").orEmpty()
                val isRunning = isCodexActiveStatus(status)
                if (isRunning) runningSinceByThread.putIfAbsent(threadId, System.currentTimeMillis())
                else runningSinceByThread.remove(threadId)
                val updatedThreads = state.threads.map { if (it.id == threadId) it.copy(status = status) else it }
                val nextRunningIds = if (isRunning) state.runningThreadIds + threadId else state.runningThreadIds - threadId
                if (threadId == state.activeThreadId) {
                    val wasRunning = state.running
                    state = state.copy(
                        threads = updatedThreads,
                        running = isRunning,
                        runningThreadIds = nextRunningIds,
                        status = when {
                            isRunning -> "Codex 正在工作…"
                            status == "systemError" -> "本轮失败"
                            else -> "已连接"
                        },
                    )
                    if (!isRunning && wasRunning) {
                        syncActiveThreadItems(threadId, forceRunning = false)
                    }
                } else {
                    state = state.copy(threads = updatedThreads, runningThreadIds = nextRunningIds)
                }
                publishHostSnapshot(urgent = false)
            }
        }
    }

    private fun ensureDisplayPumpRunning() {
        if (displayPumpJob?.isActive == true) return
        if (!displayPump.hasPendingWork()) return
        displayPumpJob = scope.launch {
            while (!closedByUser && state.connected) {
                delay(16L)
                val step = displayPump.stepFrame()
                val targetId = step.targetId
                if ((step.changed || step.settled) && targetId != null) {
                    val list = state.messages.toMutableList()
                    val idx = list.indexOfFirst { it.id == targetId }
                    if (idx >= 0) {
                        val old = list[idx]
                        if (old.text != step.visibleText) {
                            list[idx] = old.copy(text = step.visibleText)
                            state = state.copy(messages = list)
                        }
                    } else if (step.visibleText.isNotEmpty()) {
                        list += CodexMessage(targetId, CodexRole.ASSISTANT, step.visibleText, running = state.running)
                        state = state.copy(messages = list)
                    }
                    if (step.settled) {
                        saveSnapshotToCache()
                    }
                }
                if (!step.hasMoreWork) break
            }
            displayPumpJob = null
        }
    }

    private fun enqueueTextDelta(itemId: String, role: CodexRole, delta: String) {
        if (delta.isEmpty()) return
        if (role == CodexRole.ASSISTANT) {
            val sendStart = pendingSendStartedAtMs
            if (sendStart != null) {
                pendingSendStartedAtMs = null
                state = state.copy(
                    latencyMetrics = state.latencyMetrics.copy(
                        lastFirstTokenMs = (System.currentTimeMillis() - sendStart).coerceAtLeast(0L),
                    ),
                )
            }
            val nextFull = (authoritativeAssistantText[itemId] ?: state.messages.firstOrNull { it.id == itemId }?.text.orEmpty()) + delta
            authoritativeAssistantText[itemId] = nextFull
            if (state.messages.none { it.id == itemId }) {
                state = state.copy(
                    messages = state.messages + CodexMessage(itemId, CodexRole.ASSISTANT, "", running = true),
                    running = true,
                    status = if (!state.running) "Codex 正在工作…" else state.status,
                )
            } else if (!state.running) {
                state = state.copy(running = true, status = "Codex 正在工作…")
            }
            displayPump.pushDelta(itemId, delta)
            ensureDisplayPumpRunning()
            return
        }
        displayPump.markUrgent()
        val existing = pendingTextDeltas[itemId]
        if (existing != null) existing.second.append(delta)
        else pendingTextDeltas[itemId] = role to StringBuilder(delta)
        scheduleDeltaFlush()
    }

    private fun enqueueToolDelta(itemId: String, delta: String) {
        if (delta.isEmpty()) return
        displayPump.markUrgent()
        pendingToolDeltas.getOrPut(itemId) { StringBuilder() }.append(delta)
        scheduleDeltaFlush()
    }

    private fun scheduleDeltaFlush() {
        if (deltaFlushJob?.isActive == true) return
        deltaFlushJob = scope.launch {
            delay(50L)
            flushPendingDeltasNow()
        }
    }

    private fun flushPendingDeltasNow() {
        deltaFlushJob?.cancel()
        deltaFlushJob = null
        if (pendingTextDeltas.isEmpty() && pendingToolDeltas.isEmpty()) return
        val list = state.messages.toMutableList()
        var touchedRunning = false
        for ((itemId, pair) in pendingTextDeltas) {
            val (role, sb) = pair
            val delta = sb.toString()
            if (delta.isEmpty()) continue
            val idx = list.indexOfFirst { it.id == itemId }
            if (idx >= 0) {
                val old = list[idx]
                list[idx] = old.copy(text = old.text + delta, running = true)
            } else {
                list += CodexMessage(itemId, role, delta, running = true)
            }
            touchedRunning = true
        }
        pendingTextDeltas.clear()
        for ((itemId, sb) in pendingToolDeltas) {
            val delta = sb.toString()
            if (delta.isEmpty()) continue
            val idx = list.indexOfFirst { it.id == itemId }
            if (idx >= 0) {
                val old = list[idx]
                list[idx] = old.copy(text = old.text + delta, running = true)
            } else {
                list += CodexMessage(itemId, CodexRole.TOOL, text = delta, title = "运行命令", running = true)
            }
            touchedRunning = true
        }
        pendingToolDeltas.clear()
        state = state.copy(
            messages = list,
            running = if (touchedRunning) true else state.running,
            status = if (touchedRunning && !state.running) "Codex 正在工作…" else state.status,
        )
    }

    private fun belongsToActiveThread(params: JsonObject): Boolean {
        val tid = params.str("threadId") ?: return true
        val active = state.activeThreadId ?: return true
        return tid == active
    }

    fun refreshThreads() {
        val c = client ?: return
        scope.launch {
            val threads = runCatching { c.listThreads(true) }.getOrNull() ?: return@launch
            if (client === c) {
                val base = threads.map { it.copy(pinned = it.id in state.pinnedThreadIds) }
                hostThreadsRaw = base
                val decorated = applyThreadOverlays(base)
                val advanced = recordThreadTimestamps(decorated)
                val runningIds = computeRunningThreadIds(decorated, advanced)
                val activeId = state.activeThreadId
                val activeSummary = if (!activeId.isNullOrBlank()) decorated.firstOrNull { it.id == activeId } else null
                val serverRunning = isCodexActiveStatus(activeSummary?.status)
                state = state.copy(
                    threads = decorated,
                    runningThreadIds = runningIds,
                    running = if (activeSummary != null && currentTurnId == null && serverRunning) true else state.running,
                    status = if (activeSummary != null && serverRunning) "Codex 正在工作…" else state.status,
                )
                saveSnapshotToCache()
            }
        }
    }

    private fun upsertItem(item: JsonObject, final: Boolean) {
        val rawMapped = itemToMessage(item, final) ?: return
        var list = state.messages
        val mapped = if (rawMapped.role == CodexRole.USER) {
            val pending = list.firstOrNull { it.role == CodexRole.USER && it.pending }
            list = list.filterNot { it.pending }
            if (pending != null) {
                val mergedAttachments = when {
                    rawMapped.attachments.isNotEmpty() && pending.attachments.isNotEmpty() -> {
                        val serverImages = rawMapped.attachments.filter { it.isImage }
                        val localFiles = pending.attachments.filterNot { it.isImage }
                        val images = if (serverImages.any { it.inlineRef.startsWith("data:") }) {
                            serverImages
                        } else {
                            pending.attachments.filter { it.isImage }.ifEmpty { serverImages }
                        }
                        images + localFiles
                    }
                    rawMapped.attachments.isNotEmpty() -> rawMapped.attachments
                    else -> pending.attachments
                }
                val displayText = if (pending.attachments.any { !it.isImage } && pending.text.isNotBlank()) {
                    pending.text
                } else {
                    rawMapped.text
                }
                rawMapped.copy(text = displayText, attachments = mergedAttachments)
            } else {
                rawMapped
            }
        } else {
            rawMapped
        }
        val idx = list.indexOfFirst { it.id == mapped.id }
        if (idx >= 0) {
            val old = list[idx]
            val merged = when {
                !final && mapped.text.isEmpty() && (mapped.role == CodexRole.ASSISTANT || mapped.role == CodexRole.REASONING || mapped.role == CodexRole.TOOL) ->
                    old.copy(running = true)
                final && mapped.role == CodexRole.ASSISTANT && displayPump.activeTargetId() == mapped.id && mapped.text.isNotEmpty() -> {
                    authoritativeAssistantText[mapped.id] = mapped.text
                    displayPump.pushFullText(mapped.id, mapped.text, isRunning = false)
                    displayPump.markRunFinished()
                    ensureDisplayPumpRunning()
                    mapped.copy(text = displayPump.visibleTextFor(mapped.id, mapped.text))
                }
                mapped.detail.isNullOrBlank() && old.detail != null && mapped.role == CodexRole.TOOL ->
                    mapped.copy(text = mapped.text.ifEmpty { old.text }, detail = old.detail)
                mapped.role == CodexRole.USER && mapped.attachments.isEmpty() && old.attachments.isNotEmpty() ->
                    mapped.copy(attachments = old.attachments)
                else -> mapped
            }
            list = list.toMutableList().also { it[idx] = merged }
        } else {
            list = list + mapped
        }
        state = state.copy(messages = list)
    }

    private fun itemToMessage(item: JsonObject, final: Boolean): CodexMessage? {
        val id = item.str("id") ?: return null
        return when (item.str("type")) {
            "userMessage" -> {
                val (text, attachments) = parseCodexUserContent(item)
                CodexMessage(id, CodexRole.USER, text, attachments = attachments)
            }
            "agentMessage" -> CodexMessage(
                id = id,
                role = CodexRole.ASSISTANT,
                text = item.str("text").orEmpty(),
                running = !final,
            )
            "reasoning" -> {
                val summary = item.arr("summary")?.strings().orEmpty().filter { it.isNotBlank() }
                val content = item.arr("content")?.strings().orEmpty().filter { it.isNotBlank() }
                CodexMessage(
                    id = id,
                    role = CodexRole.REASONING,
                    text = (summary + content).joinToString("\n\n"),
                    running = !final,
                )
            }
            "commandExecution" -> {
                val command = item.str("command").orEmpty()
                val output = item.str("aggregatedOutput").orEmpty()
                val status = item.str("status").orEmpty()
                CodexMessage(
                    id = id,
                    role = CodexRole.TOOL,
                    text = output,
                    title = "运行命令",
                    detail = command,
                    toolName = "exec_command",
                    running = !final && status == "inProgress",
                    failed = status == "failed" || status == "declined",
                )
            }
            "fileChange" -> {
                val status = item.str("status").orEmpty()
                val changes = item.arr("changes")?.objects().orEmpty()
                if (changes.isNotEmpty()) {
                    val arts = changes.mapNotNull { ch ->
                        val p = ch.str("path")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        CodexDiffArtifact(path = p, diff = ch.str("diff").orEmpty())
                    }
                    if (arts.isNotEmpty()) {
                        val merged = LinkedHashMap<String, CodexDiffArtifact>()
                        state.diffArtifacts.forEach { merged[it.path] = it }
                        arts.forEach { merged[it.path] = it }
                        state = state.copy(diffArtifacts = merged.values.toList())
                    }
                }
                CodexMessage(
                    id = id,
                    role = CodexRole.TOOL,
                    text = fileChangeText(item),
                    title = "修改文件",
                    toolName = "apply_patch",
                    running = !final && status == "inProgress",
                    failed = status == "failed" || status == "declined",
                )
            }
            "mcpToolCall" -> {
                val title = "MCP · " + listOfNotNull(item.str("server"), item.str("tool")).joinToString("/")
                val detail = listOfNotNull(
                    item["arguments"]?.toString(),
                    item["result"]?.toString(),
                    item["error"]?.toString(),
                ).filter { it.isNotBlank() && it != "null" }.joinToString("\n")
                val status = item.str("status").orEmpty()
                CodexMessage(
                    id = id,
                    role = CodexRole.TOOL,
                    text = detail.take(8000),
                    title = title,
                    toolName = title,
                    running = !final && status == "inProgress",
                    failed = status == "failed",
                )
            }
            "plan" -> CodexMessage(id, CodexRole.ASSISTANT, item.str("text").orEmpty())
            else -> null
        }
    }

    private fun fileChangeText(item: JsonObject): String {
        val changes = item.arr("changes")?.objects().orEmpty()
        return changes.joinToString("\n\n") { change ->
            val path = change.str("path").orEmpty()
            val diff = change.str("diff").orEmpty()
            when {
                path.isBlank() -> ""
                diff.isBlank() -> path
                else -> "$path\n${diff.take(2000)}"
            }
        }
    }

    // ---------------------------------------------------------------------
    // 系统状态桥接（Island / 通知 / 加密缓存）
    // ---------------------------------------------------------------------

    private fun activeThreadTitle(): String {
        val sid = state.activeThreadId ?: return "Codex 会话"
        return state.threads.firstOrNull { it.id == sid }?.preview?.takeIf { it.isNotBlank() } ?: "Codex 会话"
    }

    private fun publishHostSnapshot(urgent: Boolean) {
        val cb = hostCallbacks ?: return
        val e = entry ?: return
        val now = System.currentTimeMillis()
        val runningSeeds = state.runningThreadIds.map { tid ->
            val title = state.threads.firstOrNull { it.id == tid }?.preview?.ifBlank { "Codex 会话" } ?: "Codex 会话"
            RunningSeed(sid = tid, title = title, sinceMs = runningSinceByThread[tid] ?: (now - 1000L))
        }
        val othersBase = runningSeeds.size
        val approvalSeeds = state.approvals.map { a ->
            ApprovalSeed(
                sid = a.threadId.ifBlank { state.activeThreadId.orEmpty() },
                eventId = a.stableId,
                callId = a.stableId,
                toolName = a.title,
                reason = a.detail.lineSequence().firstOrNull().orEmpty().take(120),
                othersRunning = (othersBase - 1).coerceAtLeast(0),
            )
        }
        val questionSeeds = state.questions.map { qReq ->
            val q = qReq.card.questions.firstOrNull()
            QuestionSeed(
                sid = qReq.threadId.ifBlank { state.activeThreadId.orEmpty() },
                callId = qReq.card.callId,
                kind = PendingKind.QUESTION,
                title = qReq.card.title.ifBlank { "Codex 提问" },
                body = q?.question.orEmpty(),
                questionId = q?.id.orEmpty(),
                options = q?.options?.map { it.label }.orEmpty(),
                multiSelect = false,
                othersRunning = (othersBase - 1).coerceAtLeast(0),
            )
        }
        val planSteps = state.todos.mapIndexed { idx, t -> PlanStep(t.content, t.status, idx + 1) }
        cb.onSnapshotChanged(
            RemoteAgentLiveSnapshot(
                hostId = e.id,
                hostName = e.name.ifBlank { e.sshHost },
                kind = ConnectionKind.CODEX,
                connected = state.connected,
                activeSessionId = state.activeThreadId.orEmpty(),
                activeSessionTitle = activeThreadTitle(),
                running = state.running,
                runningSessions = runningSeeds,
                approvals = approvalSeeds,
                questions = questionSeeds,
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
                sessionTitle = activeThreadTitle(),
                title = title,
                body = body,
                dedupKey = dedupKey,
                entryId = e.id,
                hostName = e.name.ifBlank { e.sshHost },
            ),
        )
    }

    private fun saveSnapshotToCache() {
        val cache = snapshotCache ?: return
        val hostId = entry?.id ?: return
        val cachedMessages = state.messages.filterNot { it.pending }.map { msg ->
            val authText = authoritativeAssistantText[msg.id]?.takeIf { it.length >= msg.text.length } ?: msg.text
            msg.copy(text = authText).toCachedMessage()
        }
        val snap = RemoteHostSnapshotCache.HostSnapshot(
            activeSessionId = state.activeThreadId,
            activeCwd = state.activeCwd,
            sessions = state.threads.map {
                RemoteHostSnapshotCache.CachedSessionItem(
                    id = it.id,
                    title = it.preview,
                    cwd = it.cwd,
                    updatedAt = it.updatedAt,
                    archived = it.archived,
                    pinned = it.pinned,
                    status = it.status,
                    model = it.model,
                    reasoningEffort = it.reasoningEffort,
                    projectId = it.projectId,
                )
            },
            messages = cachedMessages,
        )
        val tid = state.activeThreadId?.takeIf { it.isNotBlank() }
        val sessionSnap = if (tid != null && cachedMessages.isNotEmpty()) {
            RemoteHostSnapshotCache.SessionTranscriptSnapshot(
                sessionId = tid,
                cwd = state.activeCwd.orEmpty(),
                hasMoreHistory = state.hasMoreHistory,
                olderCursor = olderCursor,
                messages = cachedMessages,
            )
        } else null
        scope.launch(Dispatchers.IO) {
            cache.save(hostId, snap)
            if (sessionSnap != null) cache.saveSession(hostId, sessionSnap)
        }
    }
}

internal fun mergeCodexThreadsWithOverlay(
    host: List<CodexThreadSummary>,
    pinned: Map<String, Boolean>,
    titles: Map<String, String>,
    archived: Map<String, Boolean>,
    deletedIds: Set<String>,
): List<CodexThreadSummary> {
    if (pinned.isEmpty() && titles.isEmpty() && archived.isEmpty() && deletedIds.isEmpty()) return host
    return host.mapNotNull { t ->
        if (t.id in deletedIds) return@mapNotNull null
        var cur = t
        pinned[t.id]?.let { if (cur.pinned != it) cur = cur.copy(pinned = it) }
        titles[t.id]?.let { if (cur.preview != it) cur = cur.copy(preview = it) }
        archived[t.id]?.let { if (cur.archived != it) cur = cur.copy(archived = it) }
        cur
    }
}

private fun CodexMessage.toCachedMessage() = RemoteHostSnapshotCache.CachedMessageItem(
    id = id,
    role = role.name,
    text = text.take(RemoteHostSnapshotCache.MAX_MESSAGE_TEXT_CHARS),
    title = title,
    detail = detail?.take(4_000),
    toolName = toolName,
    failed = failed,
)

private fun RemoteHostSnapshotCache.CachedSessionItem.toCodexThreadSummary() = CodexThreadSummary(
    id = id,
    preview = title,
    cwd = cwd,
    updatedAt = updatedAt,
    model = model,
    reasoningEffort = reasoningEffort,
    projectId = projectId,
    status = status,
    archived = archived,
    pinned = pinned,
)

private fun RemoteHostSnapshotCache.CachedMessageItem.toCodexMessage() = CodexMessage(
    id = id,
    role = runCatching { CodexRole.valueOf(role) }.getOrDefault(CodexRole.ASSISTANT),
    text = text,
    title = title,
    detail = detail,
    toolName = toolName,
    running = false,
    failed = failed,
)

internal fun parseUnifiedDiffArtifacts(rawDiff: String): List<CodexDiffArtifact> {
    val out = mutableListOf<CodexDiffArtifact>()
    var curPath = ""
    val curBuf = StringBuilder()
    fun flush() {
        if (curPath.isNotBlank()) {
            out += CodexDiffArtifact(path = curPath, diff = curBuf.toString().trim().take(8000))
        }
        curPath = ""
        curBuf.setLength(0)
    }
    for (line in rawDiff.lineSequence()) {
        if (line.startsWith("diff --git ")) {
            flush()
            val afterB = line.substringAfter(" b/", "").trim()
            curPath = afterB.ifBlank { line.removePrefix("diff --git ").trim() }
            curBuf.appendLine(line)
        } else if (curPath.isEmpty() && line.startsWith("+++ b/")) {
            curPath = line.removePrefix("+++ b/").trim()
            curBuf.appendLine(line)
        } else if (curPath.isNotEmpty()) {
            curBuf.appendLine(line)
        }
    }
    flush()
    return out
}

internal fun parseCodexUserContent(item: JsonObject): Pair<String, List<MessageAttachment>> {
    val content = item.arr("content") ?: return "" to emptyList()
    val parts = mutableListOf<String>()
    val attachments = mutableListOf<MessageAttachment>()
    val msgId = item.str("id").orEmpty()
    content.forEachIndexed { idx, el ->
        val obj = el as? JsonObject ?: return@forEachIndexed
        when (obj.str("type")) {
            "text" -> obj.str("text")?.let { if (it.isNotEmpty()) parts += it }
            "image" -> {
                val url = obj.str("url").orEmpty()
                if (url.startsWith("data:", ignoreCase = true)) {
                    val mime = url.substringAfter("data:").substringBefore(';').ifBlank { "image/jpeg" }
                    val decoded = RemoteAttachmentHelper.decodeDataUrl(url)
                    attachments += MessageAttachment(
                        isImage = true,
                        name = "图片_${idx + 1}.jpg",
                        mediaType = mime,
                        bytes = decoded?.size?.toLong() ?: 0L,
                        attachmentId = if (msgId.isNotBlank()) "codex-img-$msgId-$idx" else "",
                        inlineRef = url,
                    )
                } else if (url.isNotBlank()) {
                    attachments += MessageAttachment(
                        isImage = true,
                        name = url.substringAfterLast('/').ifBlank { "图片_${idx + 1}" },
                        attachmentId = if (msgId.isNotBlank()) "codex-img-$msgId-$idx" else "",
                        inlineRef = url,
                    )
                } else {
                    parts += "[图片]"
                }
            }
            "localImage" -> {
                val path = obj.str("path").orEmpty()
                if (path.isNotBlank()) {
                    attachments += MessageAttachment(
                        isImage = true,
                        name = path.substringAfterLast('/').ifBlank { "图片_${idx + 1}" },
                        attachmentId = if (msgId.isNotBlank()) "codex-limg-$msgId-$idx" else "",
                        inlineRef = path,
                    )
                } else {
                    parts += "[图片]"
                }
            }
            else -> Unit
        }
    }
    return parts.joinToString("\n") to attachments
}
