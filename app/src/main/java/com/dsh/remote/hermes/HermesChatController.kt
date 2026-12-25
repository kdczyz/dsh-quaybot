package com.dsh.remote.hermes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteGatewaySessionProvider
import com.dsh.remote.gateway.isHermesRelayTransport
import com.dsh.remote.ssh.RemoteAttachmentPayload
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Hermes Dashboard 会话控制器（直连网关 / SSH 隧道共用）。
 *
 * 远端实际跑的是 Hermes 网关 canonical 协议：
 *  - session.list 默认只返回 live 会话，历史会话需要 scope=stored；
 *  - session.create 的 source 只接受 cli/tui/gui/acp/tool/oneshot（webui 是 gui 的别名）；
 *  - 历史展示记录用 session.history 读取（resume 的 messages 对旧会话可能为空）；
 *  - 模型目录用 model.options；切换模型用 session.mutate(operation=model, revision/generation 双栅栏)；
 *  - 审批/提问既可能是 server request 也可能是 approval.request / clarify.request 事件。
 */
class HermesChatController(
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var state by mutableStateOf(HermesUiState())
        private set

    private var client: HermesClient? = null
    private var entry: GatewayEntry? = null
    private var cookieJar: HermesClient.SimpleCookieJar? = null
    private val relayTokens = HermesClient.RelayTokenHolder()
    private var lastFailAt = 0L
    private var activeProfile: String? = null
    private var connectJob: Job? = null
    private var sessionsJob: Job? = null
    private var localSeq = 0
    private var currentAssistantId: String? = null
    private var currentReasoningId: String? = null

    /** 费用/数据策略守卫的确认 token：再次选择同一目标时带上。 */
    private val confirmTokens = HashMap<String, String>()

    private val listener = object : HermesClient.Listener {
        override fun onEvent(type: String, sessionId: String, payload: JsonObject?, params: JsonObject) {
            scope.launch { handleEvent(type, sessionId, payload, params) }
        }

        override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {
            scope.launch { handleServerRequest(requestId, method, params) }
        }

        override fun onDisconnected(reason: String) {
            scope.launch {
                if (state.connected || state.connecting) {
                    state = state.copy(
                        connecting = false,
                        connected = false,
                        loadingSession = false,
                        running = false,
                        status = "连接已断开",
                        error = "与 Hermes 的连接已断开：$reason",
                    )
                }
            }
        }
    }

    fun connect(target: GatewayEntry) {
        val now = System.currentTimeMillis()
        if (!state.connected && now - lastFailAt in 0 until 1500) return
        connectJob?.cancel()
        client?.close()
        client = null
        if (entry?.id != target.id) {
            cookieJar = null
            relayTokens.clear()
            confirmTokens.clear()
            activeProfile = null
        }
        entry = target
        localSeq = 0
        currentAssistantId = null
        currentReasoningId = null
        state = HermesUiState(
            connecting = true,
            status = when {
                target.isHermesRelayTransport() -> "正在经 QuayRemote 网关建立 E2EE 连接…"
                target.hermesMode == "ssh" -> "正在建立 SSH 隧道…"
                else -> "正在连接 Hermes 网关…"
            },
        )
        connectJob = scope.launch {
            val jar = cookieJar ?: HermesClient.SimpleCookieJar().also { cookieJar = it }
            val c = HermesClient(
                entry = target,
                listener = listener,
                cookieJar = jar,
                gatewayProviderFactory = gatewayProviderFactory,
                relayTokens = relayTokens,
            )
            client = c
            try {
                val info = c.connect()
                if (client !== c) return@launch
                state = state.copy(
                    connecting = false,
                    connected = true,
                    error = null,
                    status = info.routeLabel.ifBlank { "已连接" },
                    version = info.version.takeIf { it.isNotBlank() }?.let { "Hermes v$it" } ?: "Hermes",
                )
                val sessionsRes = runCatching { c.listAllSessionsRest() }
                    .recoverCatching { c.listSessions() }
                if (client !== c) return@launch
                state = state.copy(
                    sessions = sessionsRes.getOrDefault(emptyList()),
                    error = sessionsRes.exceptionOrNull()?.let {
                        "读取 Hermes 会话列表失败：${it.message ?: it.javaClass.simpleName}"
                    },
                )
                // 模型目录：不传 session_id 时返回 profile 默认路由与完整 provider 列表。
                val catalog = runCatching { c.modelOptions(state.activeSessionId, activeProfile) }
                if (client !== c) return@launch
                catalog.onSuccess { cat ->
                    state = state.copy(
                        modelProviders = cat.providers,
                        defaultModel = cat.model.takeIf { it.isNotBlank() } ?: state.defaultModel,
                        defaultProvider = cat.provider.takeIf { it.isNotBlank() } ?: state.defaultProvider,
                        model = state.model ?: cat.model.takeIf { it.isNotBlank() },
                        provider = state.provider ?: cat.provider.takeIf { it.isNotBlank() },
                        modelsError = if (cat.providers.isEmpty()) "Hermes 未返回可用模型" else null,
                    )
                }.onFailure {
                    state = state.copy(modelsError = "读取模型列表失败：${it.message ?: it.javaClass.simpleName}")
                }
                val commands = runCatching { c.commandCatalog(state.activeSessionId, profileOf(state.activeSessionId)) }
                if (client !== c) return@launch
                commands.onSuccess { list ->
                    if (list.isNotEmpty()) state = state.copy(slashCommands = list)
                }
                val mode = runCatching { c.configGet("approvals.mode", activeProfile) }.getOrNull()
                if (client === c && !mode.isNullOrBlank()) state = state.copy(approvalMode = mode)
                refreshWorkspaces(c)
            } catch (e: Throwable) {
                if (client !== c) return@launch
                runCatching { c.close() }
                client = null
                lastFailAt = System.currentTimeMillis()
                state = state.copy(
                    connecting = false,
                    connected = false,
                    running = false,
                    status = "连接失败",
                    error = e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    private fun applyOpen(open: HermesSessionOpen) {
        state = state.copy(
            activeSessionId = open.sessionId,
            messages = mapHistory(open.messages),
            approvals = emptyList(),
            running = open.running,
            loadingSession = false,
            model = open.model?.takeIf { it.isNotBlank() } ?: state.model,
            provider = open.provider?.takeIf { it.isNotBlank() } ?: state.provider,
            cwd = open.cwd?.takeIf { it.isNotBlank() } ?: state.cwd,
            revision = open.revision,
            generation = open.generation,
            reasoningEffort = open.reasoningEffort ?: state.reasoningEffort,
            approvalMode = open.approvalMode?.takeIf { it.isNotBlank() } ?: state.approvalMode,
            status = if (open.running) "Hermes 正在工作…" else "已连接",
        )
    }

    /** 会话所属 profile（跨 profile 会话的 RPC 都必须带 profile 才能路由到对应 gateway authority）。 */
    private fun profileOf(sessionId: String?): String? {
        if (!sessionId.isNullOrBlank()) {
            state.sessions.firstOrNull { it.id == sessionId }?.profile?.takeIf { it.isNotBlank() }?.let { return it }
            if (sessionId == state.activeSessionId) activeProfile?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return activeProfile?.takeIf { it.isNotBlank() }
    }

    fun newSession() {
        newSessionInWorkspace(null, null)
    }

    /** 在指定工作区目录/项目下新建 Hermes 会话；cwd 为空时继承当前会话目录。 */
    fun newSessionInWorkspace(cwd: String?, projectId: String? = null) {
        if (!state.connected) return
        val c = client ?: return
        scope.launch {
            state = state.copy(status = "正在创建会话…", error = null)
            try {
                val targetCwd = cwd?.takeIf { it.isNotBlank() }
                val rawProject = projectId?.takeIf { it.isNotBlank() && it != "hermes-sessions" }?.removePrefix("ws:")
                val targetProject = rawProject?.takeIf { id -> state.workspaces.any { it.id == id } }
                    ?: targetCwd?.let { p -> state.workspaces.firstOrNull { it.path == p }?.id }
                val open = c.createSession(cwd = targetCwd, projectId = targetProject, profile = activeProfile)
                currentAssistantId = null
                currentReasoningId = null
                applyOpen(open.copy(messages = emptyList(), running = false))
                refreshSessions(c)
                refreshModelsFor(c, open.sessionId, activeProfile)
            } catch (e: Throwable) {
                state = state.copy(status = "已连接", error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun openSession(sessionId: String) {
        if (!state.connected) return
        val c = client ?: return
        scope.launch {
            state = state.copy(
                status = "正在加载会话…",
                error = null,
                activeSessionId = sessionId,
                messages = emptyList(),
                approvals = emptyList(),
                running = false,
                loadingSession = true,
            )
            currentAssistantId = null
            currentReasoningId = null
            activeProfile = state.sessions.firstOrNull { it.id == sessionId }?.profile?.takeIf { it.isNotBlank() } ?: activeProfile
            val prof = profileOf(sessionId)
            // 1) 先读存续历史：resume 只负责挂载实时会话，历史消息可能不在 resume 的 messages 里。
            val hist = runCatching { c.sessionHistory(sessionId, prof) }
            if (client !== c || state.activeSessionId != sessionId) return@launch
            hist.onSuccess { list ->
                state = state.copy(messages = mapHistory(list), loadingSession = false)
            }
            // 2) 再挂载实时会话：拿到运行状态、模型路由、审批模式与双栅栏版本号。
            try {
                val open = c.resumeSession(sessionId, omitMessages = false, profile = prof)
                if (client !== c || state.activeSessionId != sessionId) return@launch
                val resumeMsgs = mapHistory(open.messages)
                val currentMsgs = state.messages
                val fromResume = when {
                    currentMsgs.isNotEmpty() -> currentMsgs
                    resumeMsgs.isNotEmpty() -> resumeMsgs
                    else -> mapHistory(hist.getOrDefault(emptyList()))
                }
                state = state.copy(
                    loadingSession = false,
                    messages = fromResume,
                    running = open.running,
                    model = open.model?.takeIf { it.isNotBlank() } ?: state.model,
                    provider = open.provider?.takeIf { it.isNotBlank() } ?: state.provider,
                    cwd = open.cwd?.takeIf { it.isNotBlank() } ?: state.cwd,
                    revision = open.revision,
                    generation = open.generation,
                    reasoningEffort = open.reasoningEffort ?: state.reasoningEffort,
                    approvalMode = open.approvalMode?.takeIf { it.isNotBlank() } ?: state.approvalMode,
                    status = if (open.running) "Hermes 正在工作…" else "已连接",
                    error = if (hist.isFailure) null else state.error,
                )
                refreshSessions(c)
                refreshModelsFor(c, open.sessionId, prof)
            } catch (e: Throwable) {
                if (client !== c) return@launch
                state = state.copy(
                    loadingSession = false,
                    status = "已连接",
                    error = if (hist.isSuccess) {
                        "已显示历史记录，实时会话连接失败：${e.message ?: e.javaClass.simpleName}"
                    } else {
                        "读取 Hermes 会话失败：${e.message ?: e.javaClass.simpleName}"
                    },
                )
            }
        }
    }

    private suspend fun refreshModelsFor(c: HermesClient, sessionId: String?, profile: String? = null) {
        val res = runCatching { c.modelOptions(sessionId, profile) }
        if (client !== c) return
        res.onSuccess { cat ->
            val current = cat.provider to cat.model
            state = state.copy(
                modelProviders = cat.providers,
                model = cat.model.takeIf { it.isNotBlank() } ?: state.model,
                provider = cat.provider.takeIf { it.isNotBlank() } ?: state.provider,
                defaultModel = state.defaultModel ?: cat.model.takeIf { it.isNotBlank() },
                defaultProvider = state.defaultProvider ?: cat.provider.takeIf { it.isNotBlank() },
                modelsError = if (cat.providers.isEmpty()) "Hermes 未返回可用模型" else null,
            )
            // 若会话声明的路由与目录不一致，以目录为准（目录带 session 实时信息）。
            if (sessionId != null && current.second.isNotBlank() && current.second != state.model) {
                state = state.copy(model = current.second, provider = current.first.ifBlank { state.provider })
            }
        }.onFailure {
            if (client === c) state = state.copy(modelsError = "读取模型列表失败：${it.message ?: it.javaClass.simpleName}")
        }
    }

    fun selectModel(provider: String, model: String, effort: String? = null) {
        if (model.isBlank()) return
        val c = client ?: return
        scope.launch {
            var sid = state.activeSessionId
            if (sid == null) {
                val open = runCatching { c.createSession(profile = activeProfile) }.getOrElse { e ->
                    state = state.copy(error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                    return@launch
                }
                applyOpen(open.copy(messages = emptyList(), running = false))
                sid = open.sessionId
            }
            val key = "${provider.ifBlank { "_" }}/$model"
            val confirm = confirmTokens[key]
            state = state.copy(status = "正在切换模型…", error = null)
            val outcome = mutateWithFence(c, sid, "model", buildJsonObject {
                put("model", model)
                if (provider.isNotBlank()) put("provider", provider)
                if (!effort.isNullOrBlank()) put("reasoning", effort)
                if (!confirm.isNullOrBlank()) put("confirm", confirm)
            }, state.revision, state.generation, profileOf(sid)) { result ->
                val status = result.hs("status").orEmpty()
                if (status == "confirmation_required") {
                    val token = result.hs("confirm").orEmpty()
                    if (token.isNotBlank()) confirmTokens[key] = token
                    val msg = result.hs("confirm_message")?.takeIf { it.isNotBlank() } ?: "该模型需要额外确认"
                    state = state.copy(status = "已连接", error = "$msg（再次选择同一模型即可确认切换）")
                    return@mutateWithFence true
                }
                confirmTokens.remove(key)
                state = state.copy(
                    status = "已连接",
                    model = result.hs("model")?.takeIf { it.isNotBlank() } ?: model,
                    provider = result.hs("provider")?.takeIf { it.isNotBlank() } ?: provider,
                    revision = result.hl("revision") ?: state.revision,
                    generation = result.hl("execution_generation") ?: state.generation,
                    reasoningEffort = effort ?: state.reasoningEffort,
                    modelProviders = state.modelProviders.map { p ->
                        p.copy(isCurrent = p.slug == (result.hs("provider") ?: provider))
                    },
                    error = null,
                )
                true
            }
            if (!outcome) {
                state = state.copy(status = "已连接")
                return@launch
            }
            refreshModelsFor(c, sid, profileOf(sid))
        }
    }

    fun refreshCommands() {
        val c = client ?: return
        scope.launch {
            runCatching { c.commandCatalog(state.activeSessionId, profileOf(state.activeSessionId)) }
                .onSuccess { list -> if (list.isNotEmpty() && client === c) state = state.copy(slashCommands = list) }
        }
    }

    fun refreshModels() {
        val c = client ?: return
        scope.launch {
            if (state.activeSessionId != null) refreshModelsFor(c, state.activeSessionId, profileOf(state.activeSessionId))
            else {
                val res = runCatching { c.modelOptions(null, activeProfile) }
                res.onSuccess { cat ->
                    state = state.copy(
                        modelProviders = cat.providers,
                        defaultModel = cat.model.takeIf { it.isNotBlank() } ?: state.defaultModel,
                        defaultProvider = cat.provider.takeIf { it.isNotBlank() } ?: state.defaultProvider,
                        modelsError = if (cat.providers.isEmpty()) "Hermes 未返回可用模型" else null,
                    )
                }.onFailure { state = state.copy(modelsError = "读取模型列表失败：${it.message ?: it.javaClass.simpleName}") }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 审批模式（Hermes approvals.mode：manual / smart / off）
    // ---------------------------------------------------------------------

    fun selectApprovalMode(mode: String) {
        if (mode !in setOf("manual", "smart", "off")) return
        val c = client ?: return
        scope.launch {
            try {
                val v = c.configSet("approvals.mode", mode, state.activeSessionId, profileOf(state.activeSessionId))
                if (client === c) state = state.copy(approvalMode = v ?: mode, error = null)
            } catch (e: Throwable) {
                if (client === c) state = state.copy(error = "切换审批模式失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun ensureSessionId(c: HermesClient): String {
        state.activeSessionId?.takeIf { it.isNotBlank() }?.let { return it }
        val open = c.createSession(profile = activeProfile)
        applyOpen(open.copy(messages = emptyList(), running = false))
        refreshModelsFor(c, open.sessionId)
        return open.sessionId
    }

    // ---------------------------------------------------------------------
    // 工作区（Hermes Projects）与远端目录浏览
    // ---------------------------------------------------------------------

    fun refreshWorkspaces() {
        val c = client ?: return
        scope.launch { refreshWorkspaces(c) }
    }

    /** 新建工作区：建 Hermes Project 并在该目录下开新会话。 */
    fun createWorkspace(path: String) {
        val target = path.trim()
        if (target.isEmpty()) return
        val c = client ?: return
        scope.launch {
            try {
                val name = target.trimEnd('/').substringAfterLast('/').ifBlank { "Workspace" }
                c.createProject(name, target)
                refreshWorkspaces(c)
                newSessionInWorkspace(target)
            } catch (e: Throwable) {
                state = state.copy(error = "新建工作区失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun renameWorkspace(workspaceId: String, title: String) {
        val c = client ?: return
        val id = workspaceId.removePrefix("ws:")
        val clean = title.trim()
        if (clean.isEmpty()) return
        scope.launch {
            runCatching { c.updateProject(id, clean) }
                .onSuccess { refreshWorkspaces(c) }
                .onFailure { state = state.copy(error = "重命名工作区失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun archiveWorkspace(workspaceId: String) {
        val c = client ?: return
        val id = workspaceId.removePrefix("ws:")
        scope.launch {
            runCatching { c.archiveProject(id, restore = false) }
                .onSuccess { refreshWorkspaces(c) }
                .onFailure { state = state.copy(error = "归档工作区失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun deleteWorkspace(workspaceId: String) {
        val c = client ?: return
        val id = workspaceId.removePrefix("ws:")
        scope.launch {
            runCatching { c.deleteProject(id) }
                .onSuccess { refreshWorkspaces(c) }
                .onFailure { state = state.copy(error = "删除工作区失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun browseHostDirectories(path: String? = null) {
        val c = client ?: return
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            try {
                val sid = ensureSessionId(c)
                val target = (path?.takeIf { it.isNotBlank() } ?: state.cwd?.takeIf { it.isNotBlank() } ?: "/")
                val dir = target.trimEnd('/').ifBlank { "/" }
                val prefix = if (dir == "/") "/" else "$dir/"
                val items = c.completePath(sid, prefix, dir.ifBlank { "/" }, profileOf(sid))
                val base = if (dir == "/") "" else dir
                val entries = items.filter { it.second }.mapNotNull { (text, _) ->
                    val full = if (text.startsWith("/")) text.trimEnd('/') else "$base/${text.trimEnd('/')}"
                    val name = full.substringAfterLast('/').ifBlank { return@mapNotNull null }
                    LiveSession.HostDirectoryEntry(name = name, path = full, hidden = name.startsWith("."))
                }.distinctBy { it.path }.sortedBy { it.name.lowercase() }
                val crumbs = buildCrumbs(dir)
                if (client === c) {
                    state = state.copy(
                        hostDirectoryListing = LiveSession.HostDirectoryListing(
                            path = dir,
                            home = dir,
                            crumbs = crumbs,
                            entries = entries,
                            truncated = false,
                        ),
                        hostDirectoryLoading = false,
                        hostDirectoryError = null,
                    )
                }
            } catch (e: Throwable) {
                if (client === c) {
                    state = state.copy(
                        hostDirectoryLoading = false,
                        hostDirectoryError = e.message ?: e.javaClass.simpleName,
                    )
                }
            }
        }
    }

    fun createHostDirectory(parentPath: String, name: String) {
        val c = client ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        scope.launch {
            state = state.copy(hostDirectoryLoading = true, hostDirectoryError = null)
            try {
                val sid = ensureSessionId(c)
                val target = if (parentPath.endsWith("/")) "$parentPath$clean" else "$parentPath/$clean"
                val quoted = "'" + target.replace("'", "'\\''") + "'"
                c.shellExec(sid, "mkdir -p $quoted", profileOf(sid))
                if (client === c) {
                    state = state.copy(hostDirectoryLoading = false)
                    browseHostDirectories(target)
                }
            } catch (e: Throwable) {
                if (client === c) {
                    state = state.copy(
                        hostDirectoryLoading = false,
                        hostDirectoryError = e.message ?: e.javaClass.simpleName,
                    )
                }
            }
        }
    }

    private fun buildCrumbs(path: String): List<LiveSession.HostDirectoryCrumb> {
        val out = ArrayList<LiveSession.HostDirectoryCrumb>()
        out += LiveSession.HostDirectoryCrumb(name = "/", path = "/")
        if (path == "/" || path.isBlank()) return out
        var cur = ""
        path.split('/').filter { it.isNotBlank() }.forEach { seg ->
            cur = "$cur/$seg"
            out += LiveSession.HostDirectoryCrumb(name = seg, path = cur, hidden = seg.startsWith("."))
        }
        return out
    }

    /** Hermes 网关不通过 slash.exec 执行 /model，改为解析参数走 session.mutate(operation=model)。 */
    private fun handleModelSlash(line: String) {
        val rest = line.trim().removePrefix("/model").trim()
        if (rest.isEmpty()) {
            state = state.copy(error = "请在 /model 后跟模型名，例如：/model GLM-5.2 --provider meapi")
            return
        }
        var target = ""
        var provider = ""
        var effort: String? = null
        val tokens = rest.split(Regex("\\s+")).filter { it.isNotBlank() }
        var i = 0
        while (i < tokens.size) {
            when (val t = tokens[i]) {
                "--provider", "-p" -> {
                    provider = tokens.getOrNull(i + 1).orEmpty()
                    i += 2
                }
                "--reasoning", "-r" -> {
                    effort = tokens.getOrNull(i + 1)
                    i += 2
                }
                "--global", "--session", "--once" -> i += 1
                else -> {
                    if (target.isEmpty()) target = t
                    i += 1
                }
            }
        }
        if (target.isBlank()) {
            state = state.copy(error = "未识别到模型名，例如：/model GLM-5.2 --provider meapi")
            return
        }
        if (provider.isBlank()) {
            val fromCatalog = state.modelProviders.firstOrNull { target in it.models }?.slug
            provider = fromCatalog ?: state.provider.orEmpty()
        }
        selectModel(provider, target, effort)
    }

    fun executeSlashCommand(line: String) {
        val text = line.trim()
        if (text.isEmpty()) return
        val c = client ?: return
        val lower = text.lowercase()
        if (lower == "/new" || lower.startsWith("/new ")) {
            newSession()
            return
        }
        if (lower == "/fork") {
            state.activeSessionId?.let { forkSession(it) }
            return
        }
        if (lower == "/model" || lower.startsWith("/model ")) {
            handleModelSlash(text)
            return
        }
        scope.launch {
            var sid = state.activeSessionId
            if (sid == null) {
                val open = runCatching { c.createSession(profile = activeProfile) }.getOrElse { e ->
                    state = state.copy(error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                    return@launch
                }
                applyOpen(open.copy(messages = emptyList(), running = false))
                sid = open.sessionId
            }
            try {
                val res = c.slashExec(sid, text, profileOf(sid))
                val type = res.hs("type").orEmpty()
                val message = res.hs("message")
                val output = res.hs("output")
                val display = res.hs("display") ?: output ?: message
                when (type) {
                    "send" -> if (!message.isNullOrBlank()) dispatchPrompt(c, sid, message)
                    else -> if (!display.isNullOrBlank()) {
                        state = state.copy(
                            messages = state.messages + HermesMessage(
                                id = "hermes-slash-${++localSeq}",
                                role = HermesRole.SYSTEM,
                                text = display,
                            ),
                        )
                        refreshModelsFor(c, sid)
                    }
                }
                refreshSessions(c)
            } catch (e: Throwable) {
                state = state.copy(error = "执行命令失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    // ---------------------------------------------------------------------
    // 会话管理（rename / pin / archive / fork / delete）
    // ---------------------------------------------------------------------

    fun renameSession(sessionId: String, title: String) {
        val c = client ?: return
        val clean = title.trim()
        if (clean.isEmpty()) return
        scope.launch {
            mutateWithFence(c, sessionId, "rename", buildJsonObject { put("title", clean) },
                if (sessionId == state.activeSessionId) state.revision else 0L,
                if (sessionId == state.activeSessionId) state.generation else 0L,
                profileOf(sessionId),
            ) { result ->
                state = state.copy(
                    sessions = state.sessions.map { if (it.id == sessionId) it.copy(title = clean) else it },
                    revision = if (sessionId == state.activeSessionId) (result.hl("revision") ?: state.revision) else state.revision,
                )
                true
            }
            refreshSessions(c)
        }
    }

    fun togglePinSession(sessionId: String) {
        val c = client ?: return
        val currentlyPinned = false
        scope.launch {
            mutateWithFence(c, sessionId, "sidebar", buildJsonObject { put("pinned", !currentlyPinned) },
                if (sessionId == state.activeSessionId) state.revision else 0L,
                if (sessionId == state.activeSessionId) state.generation else 0L,
                profileOf(sessionId),
            ) { true }
            refreshSessions(c)
        }
    }

    fun archiveSession(sessionId: String) {
        val c = client ?: return
        scope.launch {
            val ok = mutateWithFence(c, sessionId, "archive", buildJsonObject { put("archived", true) },
                if (sessionId == state.activeSessionId) state.revision else 0L,
                if (sessionId == state.activeSessionId) state.generation else 0L,
                profileOf(sessionId),
            ) { true }
            if (ok) {
                if (sessionId == state.activeSessionId) {
                    state = state.copy(activeSessionId = null, messages = emptyList(), approvals = emptyList())
                }
                refreshSessions(c)
            }
        }
    }

    fun deleteSession(sessionId: String) {
        val c = client ?: return
        scope.launch {
            val ok = mutateWithFence(c, sessionId, "delete", buildJsonObject {},
                if (sessionId == state.activeSessionId) state.revision else 0L,
                if (sessionId == state.activeSessionId) state.generation else 0L,
                profileOf(sessionId),
            ) { result ->
                state = state.copy(
                    revision = if (sessionId == state.activeSessionId) (result.hl("revision") ?: state.revision) else state.revision,
                )
                true
            }
            if (ok) {
                if (sessionId == state.activeSessionId) {
                    state = state.copy(activeSessionId = null, messages = emptyList(), approvals = emptyList())
                }
                refreshSessions(c)
            }
        }
    }

    fun forkSession(sessionId: String) {
        val c = client ?: return
        scope.launch {
            var child: String? = null
            val ok = mutateWithFence(c, sessionId, "branch", buildJsonObject {},
                if (sessionId == state.activeSessionId) state.revision else 0L,
                if (sessionId == state.activeSessionId) state.generation else 0L,
                profileOf(sessionId),
            ) { result ->
                child = result.hs("branched_session_id") ?: result.hs("session_id")?.takeIf { it != sessionId }
                true
            }
            refreshSessions(c)
            child?.takeIf { it.isNotBlank() }?.let { openSession(it) }
        }
    }

    /**
     * revision/generation 双栅栏的变更执行：冲突时用服务端回来的栅栏重试（默认 2 次）。
     * onSuccess 返回 true 表示流程继续；返回 false 表示已消费（如 confirmation_required）。
     */
    private suspend fun mutateWithFence(
        c: HermesClient,
        sessionId: String,
        operation: String,
        payload: JsonObject,
        revision: Long,
        generation: Long,
        profile: String? = null,
        onSuccess: (JsonObject) -> Boolean,
    ): Boolean {
        var rev = revision
        var gen = generation
        var attempt = 0
        while (true) {
            try {
                val result = c.mutateSession(sessionId, operation, payload, rev, gen, profile)
                if (client !== c) return false
                return onSuccess(result)
            } catch (e: HermesRpcException) {
                if (client !== c) return false
                val fenceConflict = e.reason == "revision_conflict" || e.reason == "stale_generation"
                if (fenceConflict && e.revision != null && attempt < 2) {
                    rev = e.revision
                    gen = e.generation ?: gen
                    attempt++
                    continue
                }
                state = state.copy(error = "操作失败（$operation）：${e.message ?: e.reason}")
                return false
            } catch (e: Throwable) {
                if (client !== c) return false
                state = state.copy(error = "操作失败（$operation）：${e.message ?: e.javaClass.simpleName}")
                return false
            }
        }
    }

    fun send(text: String, attachments: List<RemoteAttachmentPayload> = emptyList()) {
        val content = text.trim()
        if ((content.isEmpty() && attachments.isEmpty()) || !state.connected || state.running) return
        val c = client ?: return
        scope.launch {
            var sid = state.activeSessionId
            if (sid == null) {
                val open = runCatching { c.createSession(profile = activeProfile) }.getOrElse { e ->
                    state = state.copy(error = "创建会话失败：${e.message ?: e.javaClass.simpleName}")
                    return@launch
                }
                currentAssistantId = null
                currentReasoningId = null
                applyOpen(open.copy(messages = emptyList(), running = false))
                refreshModelsFor(c, open.sessionId)
                sid = open.sessionId
            }
            dispatchPrompt(c, sid, content, attachments)
        }
    }

    private suspend fun uploadAttachments(
        c: HermesClient,
        sessionId: String,
        attachments: List<RemoteAttachmentPayload>,
    ): Pair<String, List<Pair<String, String>>> {
        val prof = profileOf(sessionId)
        var refs = ""
        val media = ArrayList<Pair<String, String>>()
        for (att in attachments) {
            val bytes = att.bytes
            if (bytes.isEmpty()) continue
            val mime = att.mediaType.ifBlank { "application/octet-stream" }
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val ext = att.name.substringAfterLast('.', "").lowercase()
            try {
                when {
                    mime.startsWith("image/") -> {
                        c.attachImageBytes(sessionId, base64, att.name.ifBlank { "image.jpg" }, ext, prof)
                            ?.let { media += it }
                    }
                    mime.startsWith("audio/") || mime.startsWith("video/") -> {
                        c.attachMediaBytes(sessionId, base64, att.name.ifBlank { "media.bin" }, ext, prof)
                            ?.let { media += it }
                    }
                    else -> {
                        val ref = c.attachFileDataUrl(sessionId, "data:$mime;base64,$base64", att.name.ifBlank { "file.bin" }, prof)
                        if (!ref.isNullOrBlank()) refs = (if (refs.isBlank()) ref else "$refs $ref")
                    }
                }
            } catch (e: Throwable) {
                state = state.copy(error = "上传附件失败（${att.name}）：${e.message ?: e.javaClass.simpleName}")
            }
        }
        if (state.error?.startsWith("上传附件失败") == true) throw IllegalStateException("附件上传失败")
        return refs to media
    }

    private suspend fun dispatchPrompt(
        c: HermesClient,
        sessionId: String,
        content: String,
        attachments: List<RemoteAttachmentPayload> = emptyList(),
    ) {
        currentAssistantId = null
        currentReasoningId = null
        val optimisticId = "hermes-pending-${++localSeq}"
        val bubble = buildString {
            if (content.isNotBlank()) append(content)
            if (attachments.isNotEmpty()) {
                if (isNotBlank()) append("\n")
                attachments.forEach { att -> append(if (att.isImage) "🖼 ${att.name}" else "📎 ${att.name}").append("\n") }
            }
        }.trim()
        state = state.copy(
            running = true,
            error = null,
            status = "Hermes 正在工作…",
            messages = state.messages + HermesMessage(optimisticId, HermesRole.USER, bubble, pending = true),
        )
        try {
            var textToSend = content
            var media: List<Pair<String, String>> = emptyList()
            if (attachments.isNotEmpty()) {
                val (refs, uploaded) = uploadAttachments(c, sessionId, attachments)
                media = uploaded
                if (refs.isNotBlank()) {
                    textToSend = if (textToSend.isBlank()) refs else "$textToSend\n\n$refs"
                }
            }
            if (textToSend.isBlank() && media.isEmpty()) {
                textToSend = "请查看我上传的附件。"
            }
            val prof = profileOf(sessionId)
            val res = try {
                c.submitPrompt(sessionId, textToSend, media, prof)
            } catch (e: HermesRpcException) {
                // 历史会话只在客户端挂了历史记录、但实时订阅丢失时（重连/挂载失败）会 permission_denied：
                // 自动重新 resume 订阅后重试一次。
                if (e.reason == "permission_denied" || e.message?.contains("permission_denied") == true) {
                    c.resumeSession(sessionId, omitMessages = true, profile = prof)
                    c.submitPrompt(sessionId, textToSend, media, prof)
                } else {
                    throw e
                }
            }
            val status = res.hs("status").orEmpty()
            if (status == "error") {
                val msg = res.hs("message") ?: res.hs("error") ?: "Hermes 拒绝了本次发送"
                state = state.copy(
                    running = false,
                    messages = state.messages.map { if (it.id == optimisticId) it.copy(pending = false) else it } +
                        HermesMessage("hermes-err-${System.nanoTime()}", HermesRole.ERROR, msg),
                )
            }
        } catch (e: Throwable) {
            state = state.copy(
                running = false,
                messages = state.messages
                    .filterNot { it.id == optimisticId && it.pending }
                    .map { if (it.running) it.copy(running = false) else it } +
                    HermesMessage("hermes-err-${System.nanoTime()}", HermesRole.ERROR, "发送失败：${e.message ?: e.javaClass.simpleName}"),
            )
        }
    }

    fun interrupt() {
        val c = client ?: return
        val sid = state.activeSessionId ?: return
        if (!state.running) return
        scope.launch {
            runCatching { c.interrupt(sid, state.generation.takeIf { it > 0 }, profileOf(sid)) }
                .onSuccess { state = state.copy(status = "正在停止…") }
                .onFailure { state = state.copy(error = "停止失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun respondApproval(approval: HermesApproval, choice: String) {
        val c = client ?: return
        if (approval.eventBased) {
            val sid = approval.sessionId.ifBlank { state.activeSessionId.orEmpty() }
            state = state.copy(approvals = state.approvals.filterNot { it.approvalId == approval.approvalId })
            scope.launch {
                runCatching { c.respondApproval(sid, approval.generation, approval.approvalId, choice, profileOf(sid)) }
                    .onFailure { state = state.copy(error = "提交审批失败：${it.message ?: it.javaClass.simpleName}") }
            }
            return
        }
        c.respond(approval.requestId, buildJsonObject { put("choice", choice) })
        state = state.copy(approvals = state.approvals.filterNot { it.requestId == approval.requestId })
    }

    fun refreshSessions() {
        val c = client ?: return
        scope.launch { refreshSessions(c) }
    }

    private suspend fun refreshSessions(c: HermesClient) {
        // REST 聚合接口与 Hermes Desktop 侧边栏同源：跨所有 profile、含归档/置顶/隐藏会话。
        val sessions = runCatching { c.listAllSessionsRest() }.getOrNull()
            ?: runCatching { c.listSessions() }.getOrNull()
        if (sessions != null && client === c) state = state.copy(sessions = sessions)
        refreshWorkspaces(c)
    }

    private suspend fun refreshWorkspaces(c: HermesClient) {
        val workspaces = runCatching { c.projectsTreeRest() }.getOrNull()
            ?: runCatching { c.projectsTree() }.getOrNull()
        if (workspaces != null && client === c) state = state.copy(workspaces = workspaces)
        val profiles = runCatching { c.listProfiles() }.getOrNull()
        if (profiles != null && client === c) state = state.copy(profiles = profiles)
    }

    private fun scheduleSessionsRefresh() {
        val c = client ?: return
        sessionsJob?.cancel()
        sessionsJob = scope.launch {
            delay(600)
            refreshSessions(c)
        }
    }

    fun close() {
        connectJob?.cancel()
        sessionsJob?.cancel()
        val c = client
        client = null
        runCatching { c?.close() }
        runCatching { scope.cancel() }
    }

    // ---------------------------------------------------------------------
    // server requests（approval / clarify）
    // ---------------------------------------------------------------------

    private fun handleServerRequest(requestId: JsonElement, method: String, params: JsonObject) {
        val c = client ?: return
        when (method) {
            "approval" -> {
                val approvalId = params.hs("request_id") ?: params.hs("prompt_id") ?: ""
                val kind = params.hs("kind").orEmpty()
                val title = when (kind) {
                    "access" -> "需要授权访问目录"
                    "network" -> "需要授权访问网络"
                    "schedule" -> "需要确认创建定时任务"
                    "schedule_edit" -> "需要确认修改定时任务"
                    else -> "需要批准执行命令"
                }
                val detail = buildString {
                    params.hs("command")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
                    params.hs("description")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
                    params.hs("path")?.takeIf { it.isNotBlank() }?.let { appendLine("目录：$it") }
                    params.hs("host")?.takeIf { it.isNotBlank() }?.let { appendLine("主机：$it") }
                    params.hs("why")?.takeIf { it.isNotBlank() }?.let { appendLine("原因：$it") }
                    params.hs("risk")?.takeIf { it.isNotBlank() }?.let { append("风险：$it") }
                }.trim()
                val choices = params.harr("choices")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty().ifEmpty { listOf("once", "session", "always", "deny") }
                val approval = HermesApproval(
                    requestId = requestId,
                    approvalId = approvalId,
                    title = title,
                    detail = detail,
                    choices = choices,
                )
                state = state.copy(approvals = state.approvals + approval)
            }
            "clarify" -> {
                c.respond(
                    requestId,
                    buildJsonObject { put("outcome", "cancelled") },
                )
            }
            else -> c.respondError(requestId, -32601, "Quay 暂不支持该 Hermes 交互类型：$method")
        }
    }

    // ---------------------------------------------------------------------
    // WebSocket events
    // ---------------------------------------------------------------------

    private fun handleEvent(type: String, sessionId: String, payload: JsonObject?, params: JsonObject) {
        when (type) {
            "sessions.changed" -> {
                scheduleSessionsRefresh()
                return
            }
            "gateway.ready", "platforms.changed", "session.usage", "status.update", "todo.updated",
            "notification.show", "notification.clear", "reaction", "agent.step", "agent.print",
            "tool.progress", "tool.generating" -> return
        }
        val active = state.activeSessionId
        if (active != null && sessionId.isNotBlank() && sessionId != active) {
            if (type == "session.title" || type == "session.info") updateSessionMeta(sessionId, payload)
            if (type == "approval.request" && payload != null) handleApprovalRequest(sessionId, payload)
            return
        }
        when (type) {
            "message.start" -> {
                currentAssistantId = null
            }
            "message.delta" -> {
                if (payload == null) return
                val text = payload.hs("text") ?: return
                if (text.isEmpty()) return
                appendAssistant(text)
            }
            "message.interim" -> if (payload != null) handleInterim(payload)
            "reasoning.delta", "thinking.delta" -> {
                val text = payload?.hs("text") ?: return
                if (text.isEmpty()) return
                appendReasoning(text)
            }
            "reasoning.available" -> {
                val text = payload?.hs("text") ?: return
                if (text.isBlank()) return
                setReasoningBlock(text)
            }
            "message.complete" -> handleMessageComplete(payload)
            "tool.start" -> payload?.let { handleToolStart(it) }
            "tool.complete" -> payload?.let { handleToolComplete(it) }
            "session.title", "session.info" -> updateSessionMeta(sessionId, payload)
            "approval.request" -> if (payload != null) handleApprovalRequest(sessionId, payload)
            "approval.settled" -> {
                val pid = payload?.hs("prompt_id") ?: return
                state = state.copy(approvals = state.approvals.filterNot { it.approvalId == pid })
            }
            "clarify.request" -> {
                if (payload != null) {
                    val pid = payload.hs("prompt_id") ?: return
                    val gen = payload.hl("execution_generation") ?: state.generation
                    val sid = sessionId.ifBlank { state.activeSessionId.orEmpty() }
                    scope.launch { runCatching { client?.respondClarify(sid, gen, pid, "", profileOf(sid)) } }
                }
            }
            "error" -> {
                val msg = payload?.hs("message") ?: payload?.hs("text") ?: return
                if (msg.isNotBlank()) {
                    state = state.copy(
                        messages = state.messages + HermesMessage(
                            "hermes-err-${++localSeq}",
                            HermesRole.ERROR,
                            msg,
                        ),
                    )
                }
            }
            "request.cancel" -> {
                val id = payload?.hs("id") ?: payload?.hs("prompt_id") ?: return
                state = state.copy(
                    approvals = state.approvals.filterNot {
                        ((it.requestId as? JsonPrimitive)?.content ?: it.requestId.toString()) == id ||
                            it.approvalId == id
                    },
                )
            }
        }
    }

    private fun handleApprovalRequest(sessionId: String, payload: JsonObject) {
        val promptId = payload.hs("prompt_id") ?: payload.hs("request_id") ?: return
        val kind = payload.hs("approval_kind") ?: payload.hs("kind").orEmpty()
        val title = when (kind) {
            "access" -> "需要授权访问目录"
            "network" -> "需要授权访问网络"
            "schedule" -> "需要确认创建定时任务"
            "schedule_edit" -> "需要确认修改定时任务"
            else -> "需要批准执行命令"
        }
        val detail = buildString {
            payload.hs("command")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            payload.hs("description")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            payload.hs("why")?.takeIf { it.isNotBlank() }?.let { appendLine("原因：$it") }
            payload.hs("confirm_message")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
        }.trim()
        val choices = payload.harr("choices")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty().ifEmpty { listOf("once", "session", "always", "deny") }
        val gen = payload.hl("execution_generation") ?: state.generation
        val sid = sessionId.ifBlank { state.activeSessionId.orEmpty() }
        val approval = HermesApproval(
            requestId = JsonPrimitive(promptId),
            approvalId = promptId,
            title = title,
            detail = detail,
            choices = choices,
            eventBased = true,
            sessionId = sid,
            generation = gen,
        )
        if (state.approvals.none { it.approvalId == promptId }) {
            state = state.copy(approvals = state.approvals + approval)
        }
    }

    private fun appendAssistant(delta: String) {
        val list = state.messages.toMutableList()
        val id = currentAssistantId
        val idx = if (id != null) list.indexOfFirst { it.id == id } else -1
        if (idx >= 0) {
            val old = list[idx]
            list[idx] = old.copy(text = old.text + delta, running = true, pending = false)
        } else {
            val newId = "hermes-a-${++localSeq}"
            currentAssistantId = newId
            list += HermesMessage(newId, HermesRole.ASSISTANT, text = delta, running = true)
        }
        state = state.copy(messages = list, running = true)
    }

    private fun appendReasoning(delta: String) {
        val list = state.messages.toMutableList()
        val id = currentReasoningId
        val idx = if (id != null) list.indexOfFirst { it.id == id } else -1
        if (idx >= 0) {
            val old = list[idx]
            list[idx] = old.copy(text = old.text + delta, running = true)
        } else {
            val newId = "hermes-r-${++localSeq}"
            currentReasoningId = newId
            list += HermesMessage(newId, HermesRole.REASONING, text = delta, running = true)
        }
        state = state.copy(messages = list)
    }

    private fun setReasoningBlock(text: String) {
        val list = state.messages.toMutableList()
        val id = currentReasoningId
        val idx = if (id != null) list.indexOfFirst { it.id == id } else -1
        if (idx >= 0) {
            list[idx] = list[idx].copy(text = text, running = false)
        } else {
            list += HermesMessage("hermes-r-${++localSeq}", HermesRole.REASONING, text = text, running = false)
        }
        currentReasoningId = null
        state = state.copy(messages = list)
    }

    private fun handleInterim(payload: JsonObject) {
        val text = payload.hs("text").orEmpty()
        val already = payload.hb("already_streamed") == true
        val list = state.messages.toMutableList()
        val id = currentAssistantId
        val idx = if (id != null) list.indexOfFirst { it.id == id } else -1
        if (already) {
            if (idx >= 0) list[idx] = list[idx].copy(running = false)
        } else if (text.isNotBlank()) {
            list += HermesMessage("hermes-a-${++localSeq}", HermesRole.ASSISTANT, text = text, running = false)
        }
        currentAssistantId = null
        state = state.copy(messages = list)
    }

    private fun handleMessageComplete(payload: JsonObject?) {
        if (payload == null) {
            finishTurn()
            return
        }
        val finalText = payload["text"]?.let { el ->
            (el as? JsonPrimitive)?.contentOrNull ?: el.toString()
        }.orEmpty()
        val previewed = payload.hb("response_previewed") == true
        val reused = payload.hb("response_reused") == true
        val status = payload.hs("status").orEmpty()
        val outcome = payload.hs("outcome").orEmpty()
        val errorText = payload.hs("error") ?: payload.hs("failure_reason")
        val list = state.messages.toMutableList()
        val id = currentAssistantId
        val idx = if (id != null) list.indexOfFirst { it.id == id } else -1
        if (!previewed && !reused && finalText.isNotBlank()) {
            if (idx >= 0) {
                list[idx] = list[idx].copy(text = finalText, running = false)
            } else {
                list += HermesMessage("hermes-a-${++localSeq}", HermesRole.ASSISTANT, text = finalText, running = false)
            }
        } else if (idx >= 0) {
            list[idx] = list[idx].copy(running = false)
        }
        if (status == "error" || outcome == "error" || outcome == "failed") {
            val msg = errorText?.takeIf { it.isNotBlank() } ?: finalText.ifBlank { "本轮执行失败" }
            list += HermesMessage("hermes-err-${++localSeq}", HermesRole.ERROR, msg)
        }
        currentAssistantId = null
        currentReasoningId = null
        val cleaned = list.map {
            if (it.pending) it.copy(pending = false)
            else if (it.running && (it.role == HermesRole.REASONING || it.role == HermesRole.TOOL || it.role == HermesRole.ASSISTANT))
                it.copy(running = false)
            else it
        }
        state = state.copy(
            messages = cleaned,
            running = false,
            status = when {
                status == "interrupted" || outcome == "interrupted" -> "已中断"
                else -> "已连接"
            },
        )
        client?.let { c -> scope.launch { refreshSessions(c) } }
    }

    private fun finishTurn() {
        currentAssistantId = null
        currentReasoningId = null
        state = state.copy(
            running = false,
            status = "已连接",
            messages = state.messages.map {
                if (it.pending) it.copy(pending = false)
                else if (it.running) it.copy(running = false)
                else it
            },
        )
    }

    private fun handleToolStart(payload: JsonObject) {
        val toolId = payload.hs("tool_id") ?: payload.hs("tool_call_id") ?: return
        val name = payload.hs("name") ?: payload.hs("tool_name") ?: "tool"
        val args = payload["args"]
        val detail = when {
            args is JsonObject && args.isNotEmpty() -> args.toString()
            args != null && args !is JsonObject && args.toString() != "null" -> args.toString()
            else -> payload.hs("args_text") ?: payload.hs("context") ?: payload.hs("preview") ?: ""
        }
        val id = "hermes-tool:$toolId"
        val list = state.messages.toMutableList()
        val existing = list.indexOfFirst { it.id == id }
        val msg = HermesMessage(
            id = id,
            role = HermesRole.TOOL,
            text = "",
            title = name,
            detail = detail,
            toolName = mapToolName(name),
            running = true,
        )
        if (existing >= 0) list[existing] = msg else list += msg
        state = state.copy(messages = list)
    }

    private fun handleToolComplete(payload: JsonObject) {
        val toolId = payload.hs("tool_id") ?: payload.hs("tool_call_id") ?: return
        val id = "hermes-tool:$toolId"
        val name = payload.hs("name") ?: payload.hs("tool_name")
        val result = payload["result"]
        val resultText = payload.hs("result_text")
            ?: payload.hs("summary")
            ?: payload.hs("inline_diff")
            ?: (result as? JsonObject)?.hs("error")
            ?: result?.let { if (it.toString() != "null") it.toString() else null }
            ?: ""
        var failed = payload.hb("is_error") == true
        if (result is JsonObject) {
            if (!result["error"].hStr().isNullOrBlank()) failed = true
            if (result.hb("success") == false) failed = true
        }
        val list = state.messages.toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val old = list[idx]
            list[idx] = old.copy(
                text = resultText.ifBlank { old.text },
                running = false,
                failed = failed,
                toolName = old.toolName ?: name?.let(::mapToolName),
            )
        } else if (name != null) {
            list += HermesMessage(
                id = id,
                role = HermesRole.TOOL,
                text = resultText,
                title = name,
                detail = payload.hs("context").orEmpty(),
                toolName = mapToolName(name),
                running = false,
                failed = failed,
            )
        }
        state = state.copy(messages = list)
    }

    private fun updateSessionMeta(sessionId: String, payload: JsonObject?) {
        if (payload == null) return
        val title = payload.hs("title")?.takeIf { it.isNotBlank() }
        if (title != null && sessionId.isNotBlank()) {
            state = state.copy(
                sessions = state.sessions.map { if (it.id == sessionId) it.copy(title = title) else it },
            )
        }
        if (sessionId.isBlank() || sessionId == state.activeSessionId) {
            state = state.copy(
                model = payload.hs("model")?.takeIf { it.isNotBlank() } ?: state.model,
                provider = payload.hs("provider")?.takeIf { it.isNotBlank() } ?: state.provider,
                cwd = payload.hs("cwd")?.takeIf { it.isNotBlank() } ?: state.cwd,
                revision = payload.hl("revision") ?: state.revision,
                generation = payload.hl("execution_generation") ?: state.generation,
                reasoningEffort = payload.hs("reasoning_effort")?.takeIf { it.isNotBlank() } ?: state.reasoningEffort,
                approvalMode = payload.hs("approval_mode")?.takeIf { it.isNotBlank() } ?: state.approvalMode,
                running = payload.hb("running") ?: state.running,
            )
        }
    }

    // ---------------------------------------------------------------------
    // 历史消息映射
    // ---------------------------------------------------------------------

    private fun mapHistory(raw: List<JsonElement>): List<HermesMessage> {
        val out = ArrayList<HermesMessage>()
        for (el in raw) {
            val msg = el as? JsonObject ?: continue
            val role = msg.hs("role").orEmpty()
            if (msg.hs("display_kind") == "hidden") continue
            when (role) {
                "user" -> {
                    val text = elementText(msg["text"]) ?: elementText(msg["content"]) ?: ""
                    if (text.isNotBlank()) {
                        out += HermesMessage("hermes-h-${++localSeq}", HermesRole.USER, text)
                    }
                }
                "assistant" -> {
                    val reasoning = msg.hs("reasoning") ?: msg.hs("reasoning_content") ?: ""
                    if (reasoning.isNotBlank()) {
                        out += HermesMessage("hermes-h-${++localSeq}", HermesRole.REASONING, reasoning)
                    }
                    val text = elementText(msg["text"]) ?: elementText(msg["content"]) ?: ""
                    if (text.isNotBlank()) {
                        out += HermesMessage("hermes-h-${++localSeq}", HermesRole.ASSISTANT, text)
                    }
                    // OpenAI 风格 tool_calls：网关历史里可能挂在 assistant 行上。
                    msg.harr("tool_calls")?.hobjects().orEmpty().forEach { call ->
                        val fn = call.hobj("function") ?: call
                        val name = fn.hs("name") ?: "tool"
                        val args = fn["arguments"]
                        out += HermesMessage(
                            id = "hermes-h-${++localSeq}",
                            role = HermesRole.TOOL,
                            text = "",
                            title = name,
                            detail = args?.let { elementText(it) }.orEmpty(),
                            toolName = mapToolName(name),
                            running = false,
                        )
                    }
                }
                "tool" -> {
                    val name = msg.hs("name") ?: msg.hs("tool_name") ?: "tool"
                    val args = msg["args"]
                    val detail = when {
                        args is JsonObject && args.isNotEmpty() -> args.toString()
                        args != null && args !is JsonObject && args.toString() != "null" -> args.toString()
                        else -> msg.hs("context").orEmpty()
                    }
                    val content = elementText(msg["content"]) ?: elementText(msg["text"]) ?: ""
                    out += HermesMessage(
                        id = "hermes-h-${++localSeq}",
                        role = HermesRole.TOOL,
                        text = content,
                        title = name,
                        detail = detail,
                        toolName = mapToolName(name),
                        running = false,
                    )
                }
                "system" -> {
                    val text = elementText(msg["text"]) ?: elementText(msg["content"]) ?: ""
                    if (text.isNotBlank()) out += HermesMessage("hermes-h-${++localSeq}", HermesRole.SYSTEM, text)
                }
            }
        }
        return out
    }

    private fun elementText(el: JsonElement?): String? = when (el) {
        null -> null
        is JsonPrimitive -> el.contentOrNull
        else -> el.toString()
    }

    private fun mapToolName(name: String): String {
        val n = name.lowercase()
        return when {
            n in setOf("bash", "terminal", "run_command", "exec_command", "shell", "execute_command") ||
                n.contains("command") -> "bash"
            n.contains("read") -> "read"
            n in setOf("write_file", "write", "file_write") || n.contains("write_file") -> "write"
            n in setOf("patch", "edit", "apply_patch", "str_replace_editor", "replace_in_file", "multi_edit") ||
                n.contains("patch") || n.contains("edit") -> "apply_patch"
            n.contains("search") || n in setOf("grep", "glob", "find_files") -> "grep"
            n.contains("web_search") -> "web_search"
            n.contains("fetch") || n.contains("browse") -> "web_fetch"
            n.contains("todo") || n.contains("plan") -> "todo_write"
            n.contains("question") || n.contains("clarify") -> "ask_user_question"
            n.contains("subagent") || n == "task" -> "subagent"
            else -> name
        }
    }
}
