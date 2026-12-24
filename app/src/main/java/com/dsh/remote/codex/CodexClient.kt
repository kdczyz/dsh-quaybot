package com.dsh.remote.codex

import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteGatewaySessionProvider
import com.dsh.remote.gateway.normalizeWorkspaceCwd
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.gateway.parseSshHostParts
import com.dsh.remote.net.E2eWebSocket
import com.dsh.remote.ssh.LocalForwarder
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import com.dsh.remote.ssh.RemoteDirectoryBrowser
import com.dsh.remote.ssh.RemoteEnvPrelude
import com.dsh.remote.ssh.RemoteFileEntry
import com.dsh.remote.ssh.RemoteFileListing
import com.dsh.remote.ssh.RemoteFileOps
import com.dsh.remote.ssh.RemoteShell
import com.dsh.remote.ssh.SshExecSocketBridge
import com.dsh.remote.ssh.SshSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 复刻官方 Codex Desktop `ssh-websocket-v0` 协议的远端 SSH 客户端：
 *
 * 1. **优先路径（DESKTOP_SHARED_PROXY）**：
 *    - 探测远端桌面版 / CLI `codex`（含 macOS `.app` 与 Linux `/usr/lib/chatgpt/resources/codex`）；
 *    - 检查 `${CODEX_HOME:-$HOME/.codex}/app-server-control/` 共享控制守护进程；
 *      - **已在运行时绝不重启**，直接挂载复用，与远端 Codex Desktop 100% 共享内存态（实时流、审批、提问、排队、置顶/归档）；
 *      - 未运行时按官方参数启动 `nohup codex -c features.code_mode_host=true app-server --listen unix://`；
 *    - 打开带 8 字节随机帧头的 SSH exec `exec codex app-server proxy`，通过 [SshExecSocketBridge] 桥接给 OkHttp WebSocket（`ws://codex-app-server/rpc`）。
 * 2. **兼容降级路径（LEGACY_TCP_WS）**：
 *    - 仅当远端为不支持 `unix://` / `proxy` 的旧版 CLI 时，自动回落至 `--listen ws://127.0.0.1:<port> --ws-auth capability-token`。
 */
class CodexClient(
    private val entry: GatewayEntry,
    private val listener: Listener,
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
) {
    interface Listener {
        fun onNotification(method: String, params: JsonObject)
        fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject)
        fun onDisconnected(reason: String)
    }

    data class ConnectProgress(
        val sshAuthenticated: Boolean = false,
        val codexBin: String = "",
        val codexVersion: String = "",
        val transportMode: CodexTransportMode = CodexTransportMode.DESKTOP_SHARED_PROXY,
        val daemonDetail: String = "",
        val tunnelDetail: String = "",
        val handshakeDetail: String = "",
    )

    companion object {
        private const val LEGACY_STATE_DIR = "\$HOME/.quay-codex"
        private const val SHARED_CONTROL_DIR = "\${CODEX_HOME:-\$HOME/.codex}/app-server-control"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
    private val nextId = AtomicLong(1)

    @Volatile private var closed = false
    @Volatile private var ready = false
    @Volatile private var openDeferred: CompletableDeferred<Unit>? = null
    @Volatile private var transportMode = CodexTransportMode.DESKTOP_SHARED_PROXY

    private var ssh: SshSession? = null
    private var proxyBridge: SshExecSocketBridge? = null
    private var forwarder: LocalForwarder? = null
    private var webSocket: WebSocket? = null
    private var e2eWebSocket: E2eWebSocket? = null
    private var gatewayProvider: RemoteGatewaySessionProvider? = null
    private var httpClient: OkHttpClient? = null
    private var codexBin = ""
    private var codexVersion = ""
    private var remoteHome = ""
    private var startupEnv: List<Pair<String, String>> = emptyList()

    suspend fun connect(onProgress: ((ConnectProgress) -> Unit)? = null): CodexConnectionInfo =
        withContext(Dispatchers.IO) {
            if (entry.isGatewayRemoteTransport()) {
                return@withContext connectViaGateway(onProgress)
            }
            startupEnv = parseCodexEnv(entry.codexEnv)
            val (user, host, portRaw) = parseSshHostParts(entry.sshHost)
            val sshPort = portRaw.toIntOrNull() ?: 22
            if (user.isBlank() || host.isBlank()) {
                throw IllegalStateException("SSH 主机格式应为 user@host[:port]")
            }
            val session = SshSession.connect(user, host, sshPort, entry.password, entry.keyName)
            ssh = session
            var progress = ConnectProgress(sshAuthenticated = true)
            onProgress?.invoke(progress)
            try {
                val resolved = resolveCodex(session)
                codexBin = resolved.bin
                codexVersion = resolved.version
                remoteHome = resolved.home
                progress = progress.copy(codexBin = resolved.bin, codexVersion = resolved.version)
                onProgress?.invoke(progress)

                val useSharedProxy = resolved.supportsProxy && entry.codexPort !in 1..65535
                var daemonReused = false
                var notice: String? = null
                val wsRequest: Request

                if (useSharedProxy) {
                    transportMode = CodexTransportMode.DESKTOP_SHARED_PROXY
                    val boot = ensureSharedControlDaemon(session, resolved.bin)
                    daemonReused = boot.reused
                    if (daemonReused && startupEnv.isNotEmpty()) {
                        notice = "已接入运行中的桌面 Codex 守护进程；自定义环境变量仅在 Quay 自行拉起守护进程时生效"
                    }
                    progress = progress.copy(
                        transportMode = transportMode,
                        daemonDetail = if (daemonReused) {
                            "复用远端桌面共享控制套接字（${boot.socketPath.ifBlank { "unix://" }}）"
                        } else {
                            "已拉起共享控制守护进程（unix://）"
                        },
                    )
                    onProgress?.invoke(progress)

                    val prelude = RemoteEnvPrelude.shellSnippet(emptyList())
                    val bridge = SshExecSocketBridge.open(
                        session = session,
                        preludeScript = prelude,
                        remoteExecCommand = "exec ${RemoteShell.shQuote(resolved.bin)} app-server proxy",
                        onClosed = { reason ->
                            if (!closed) {
                                openDeferred?.let { handleDisconnect(reason, it) }
                            }
                        },
                    )
                    proxyBridge = bridge
                    progress = progress.copy(tunnelDetail = "app-server proxy 帧头同步成功（127.0.0.1:${bridge.localPort}）")
                    onProgress?.invoke(progress)

                    wsRequest = Request.Builder()
                        .url("ws://127.0.0.1:${bridge.localPort}/rpc")
                        .header("Host", "codex-app-server")
                        .build()
                } else {
                    transportMode = CodexTransportMode.LEGACY_TCP_WS
                    val boot = startLegacyTcpServer(session, resolved.bin, resolved.version)
                    daemonReused = boot.reused
                    notice = if (!resolved.supportsProxy) {
                        "远端 Codex CLI 版本较旧，当前使用兼容模式；升级 Codex 后可与桌面端实时同步"
                    } else null
                    progress = progress.copy(
                        transportMode = transportMode,
                        daemonDetail = "兼容模式（127.0.0.1:${boot.port}）",
                    )
                    onProgress?.invoke(progress)

                    val forward = LocalForwarder.bind { LocalForwarder.Target(session, "127.0.0.1", boot.port) }
                    forwarder = forward
                    progress = progress.copy(tunnelDetail = "127.0.0.1:${forward.port} → 远端 127.0.0.1:${boot.port}")
                    onProgress?.invoke(progress)

                    wsRequest = Request.Builder()
                        .url("ws://127.0.0.1:${forward.port}/")
                        .header("Authorization", "Bearer ${boot.token}")
                        .build()
                }

                val client = OkHttpClient.Builder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(20, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
                httpClient = client

                val opened = CompletableDeferred<Unit>()
                openDeferred = opened
                webSocket = client.newWebSocket(wsRequest, socketListener(opened))
                withTimeout(15_000) { opened.await() }

                val init = request(
                    "initialize",
                    buildJsonObject {
                        put(
                            "clientInfo",
                            buildJsonObject {
                                put("name", "quay")
                                put("title", "Quay")
                                put("version", "1.2.0")
                            },
                        )
                        put(
                            "capabilities",
                            buildJsonObject {
                                put("experimentalApi", true)
                                put("requestAttestation", false)
                            },
                        )
                    },
                    timeoutMs = 20_000,
                )
                sendNotification("initialized", buildJsonObject {})
                ready = true
                val userAgent = init.str("userAgent").orEmpty()
                progress = progress.copy(handshakeDetail = userAgent.ifBlank { "initialize 成功" })
                onProgress?.invoke(progress)
                CodexConnectionInfo(
                    userAgent = userAgent,
                    codexHome = init.str("codexHome").orEmpty(),
                    version = resolved.version,
                    transportMode = transportMode,
                    daemonReused = daemonReused,
                    codexBin = resolved.bin,
                    remoteHome = resolved.home,
                    notice = notice,
                )
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

    /** 网关模式连接：经 QuayRemote E2EE v2（同局域网直连优先 + 多中继容灾）打开 `/__agent/codex/rpc`。 */
    private suspend fun connectViaGateway(
        onProgress: ((ConnectProgress) -> Unit)?,
    ): CodexConnectionInfo {
        val provider = gatewayProviderFactory?.invoke(entry) ?: RemoteGatewaySessionProvider(entry)
        gatewayProvider = provider
        try {
            val conn = provider.connect()
            val mode = if (conn.isLan) CodexTransportMode.GATEWAY_LAN else CodexTransportMode.GATEWAY_RELAY
            transportMode = mode
            var progress = ConnectProgress(
                sshAuthenticated = true,
                transportMode = mode,
                tunnelDetail = "${conn.routeLabel}（${conn.baseUrl}）",
            )
            onProgress?.invoke(progress)

            val caps = provider.fetchCapabilities()
            if (!caps.codexAvailable) {
                throw IllegalStateException("远端宿主机未检测到 Codex CLI 或桌面版，请确认宿主机已安装 codex")
            }
            remoteHome = caps.home
            codexBin = "gateway:${caps.codexTransportMode.ifBlank { "codex" }}"
            codexVersion = caps.platform
            progress = progress.copy(
                codexBin = codexBin,
                codexVersion = caps.platform,
                daemonDetail = buildString {
                    append(if (caps.codexDaemonReused) "宿主机已复用运行中桌面守护进程" else "宿主机按需连接 Codex app-server")
                    if (caps.platform.isNotBlank()) append(" · ${caps.platform}")
                },
            )
            onProgress?.invoke(progress)

            val opened = CompletableDeferred<Unit>()
            openDeferred = opened
            e2eWebSocket = provider.openWebSocket(
                targetPathAndQuery = "/__agent/codex/rpc",
                compress = true,
                listener = object : E2eWebSocket.Listener {
                    override fun onOpen(response: Response) {
                        opened.complete(Unit)
                    }

                    override fun onText(text: String) {
                        handleIncomingJsonRpcText(text)
                    }

                    override fun onClosed(code: Int, reason: String) {
                        handleDisconnect(reason.ifBlank { "网关 WebSocket 已关闭" }, opened)
                    }

                    override fun onFailure(error: Throwable, response: Response?) {
                        handleDisconnect(error.message ?: "网关 WebSocket 连接失败", opened)
                    }
                },
            )
            withTimeout(15_000) { opened.await() }

            val init = request(
                "initialize",
                buildJsonObject {
                    put(
                        "clientInfo",
                        buildJsonObject {
                            put("name", "quay")
                            put("title", "Quay")
                            put("version", "1.2.0")
                        },
                    )
                    put(
                        "capabilities",
                        buildJsonObject {
                            put("experimentalApi", true)
                            put("requestAttestation", false)
                        },
                    )
                },
                timeoutMs = 20_000,
            )
            sendNotification("initialized", buildJsonObject {})
            ready = true
            val userAgent = init.str("userAgent").orEmpty()
            progress = progress.copy(handshakeDetail = userAgent.ifBlank { "initialize 成功" })
            onProgress?.invoke(progress)
            return CodexConnectionInfo(
                userAgent = userAgent,
                codexHome = init.str("codexHome").orEmpty(),
                version = caps.platform,
                transportMode = mode,
                daemonReused = caps.codexDaemonReused,
                codexBin = codexBin,
                remoteHome = caps.home,
                notice = if (conn.isLan) "当前通过局域网直连 E2EE 网关" else null,
            )
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun handleIncomingJsonRpcText(text: String) {
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        val id = obj["id"]
        val method = obj.str("method")
        when {
            method != null && id != null -> {
                val params = obj.obj("params") ?: buildJsonObject {}
                scope.launch {
                    runCatching { listener.onServerRequest(id, method, params) }.onFailure {
                        respondError(id, -32603, it.message ?: "处理失败")
                    }
                }
            }
            method != null -> {
                val params = obj.obj("params") ?: buildJsonObject {}
                runCatching { listener.onNotification(method, params) }
            }
            id != null -> {
                val num = (id as? JsonPrimitive)?.longOrNull ?: return
                val deferred = pending.remove(num) ?: return
                val error = obj["error"]
                if (error != null) {
                    deferred.completeExceptionally(IllegalStateException(rpcErrorText(error)))
                } else {
                    deferred.complete(obj.obj("result") ?: buildJsonObject {})
                }
            }
        }
    }

    private fun sendRawJson(text: String): Boolean {
        e2eWebSocket?.let { return it.sendText(text) }
        return webSocket?.send(text) ?: false
    }

    private fun socketListener(opened: CompletableDeferred<Unit>) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleIncomingJsonRpcText(text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleDisconnect(reason.ifBlank { "WebSocket 已关闭" }, opened)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            handleDisconnect(t.message ?: "WebSocket 连接失败", opened)
        }
    }

    private fun handleDisconnect(reason: String, opened: CompletableDeferred<Unit>) {
        if (!opened.isCompleted) opened.completeExceptionally(IllegalStateException(reason))
        failPending(reason)
        val wasReady = ready
        ready = false
        if (!closed && wasReady) {
            runCatching { listener.onDisconnected(reason) }
        }
    }

    private fun failPending(reason: String) {
        val keys = pending.keys.toList()
        for (key in keys) {
            pending.remove(key)?.completeExceptionally(IllegalStateException(reason))
        }
    }

    private fun rpcErrorText(error: JsonElement): String {
        val obj = error as? JsonObject
        val message = obj?.str("message") ?: error.toString()
        val code = obj?.long("code")
        return if (code != null) "Codex 返回错误（$code）：$message" else message
    }

    suspend fun request(
        method: String,
        params: JsonObject,
        timeoutMs: Long = 30_000,
    ): JsonObject {
        if (e2eWebSocket == null && webSocket == null) {
            throw IllegalStateException("Codex WebSocket 尚未连接")
        }
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        val payload = buildJsonObject {
            put("id", id)
            put("method", method)
            put("params", params)
        }
        if (!sendRawJson(payload.toString())) {
            pending.remove(id)
            throw IllegalStateException("发送 $method 失败")
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw IllegalStateException("$method 请求超时")
        }
    }

    fun sendNotification(method: String, params: JsonObject = buildJsonObject {}) {
        val payload = buildJsonObject {
            put("method", method)
            put("params", params)
        }
        sendRawJson(payload.toString())
    }

    fun respond(requestId: JsonElement, result: JsonElement) {
        val payload = buildJsonObject {
            put("id", requestId)
            put("result", result)
        }
        sendRawJson(payload.toString())
    }

    fun respondError(requestId: JsonElement, code: Int, message: String) {
        val payload = buildJsonObject {
            put("id", requestId)
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }
        sendRawJson(payload.toString())
    }

    /** 8 秒前台唤醒探活：优先测试 RPC 往返，确认 WebSocket + SSH 通道真实存活。 */
    suspend fun probeAlive(timeoutMs: Long = 8_000L): Boolean {
        if (!isAlive()) return false
        return runCatching {
            request("thread/loaded/list", buildJsonObject {}, timeoutMs = timeoutMs)
            true
        }.getOrElse {
            runCatching {
                request("config/read", buildJsonObject {}, timeoutMs = timeoutMs)
                true
            }.getOrDefault(false)
        }
    }

    // ---------------------------------------------------------------------
    // 远端 codex 解析与官方共享控制守护进程引导
    // ---------------------------------------------------------------------

    private data class ResolvedCodex(
        val bin: String,
        val version: String,
        val home: String,
        val supportsProxy: Boolean,
    )

    private suspend fun resolveCodex(session: SshSession): ResolvedCodex {
        val configured = RemoteShell.shQuote(entry.codexPath.trim())
        val script = buildString {
            append(RemoteEnvPrelude.shellSnippet())
            appendLine("CFG=$configured")
            appendLine("case \"\$CFG\" in")
            appendLine("  \"~\") CFG=\"\$HOME\" ;;")
            appendLine("  \"~/\"*) CFG=\"\$HOME/\${CFG#~/}\" ;;")
            appendLine("esac")
            appendLine("BIN=\"\"")
            appendLine("if [ -n \"\$CFG\" ]; then")
            appendLine("  if [ -x \"\$CFG\" ] && [ ! -d \"\$CFG\" ]; then BIN=\"\$CFG\"")
            appendLine("  elif [ -x \"\$CFG/codex\" ]; then BIN=\"\$CFG/codex\"")
            appendLine("  elif [ -x \"\$CFG/bin/codex\" ]; then BIN=\"\$CFG/bin/codex\"")
            appendLine("  elif [ -x \"\$CFG/Contents/Resources/codex\" ]; then BIN=\"\$CFG/Contents/Resources/codex\"")
            appendLine("  fi")
            appendLine("fi")
            appendLine("if [ -z \"\$BIN\" ] && command -v codex >/dev/null 2>&1; then BIN=\"\$(command -v codex)\"; fi")
            appendLine("if [ -z \"\$BIN\" ]; then")
            appendLine("  for c in \"\$HOME/.local/bin\" \"\$HOME/.npm-global/bin\" \"\$HOME/.npm/bin\" \"\$HOME/.volta/bin\" \"\$HOME/.bun/bin\" \"\$HOME/.local/share/pnpm\" \"\$HOME/Library/pnpm\" \"/usr/local/bin\" \"/opt/homebrew/bin\" \"\$HOME/.nvm/versions/node\"/*/bin \"\$HOME/.local/share/fnm/node-versions\"/*/installation/bin; do")
            appendLine("    if [ -x \"\$c/codex\" ]; then BIN=\"\$c/codex\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            // 扫描 Codex / ChatGPT 桌面版内置二进制（Linux + macOS）
            appendLine("if [ -z \"\$BIN\" ]; then")
            appendLine("  for b in '/usr/lib/chatgpt/resources/codex' '/opt/Codex/resources/codex' '/opt/chatgpt/resources/codex' '/Applications/Codex.app/Contents/Resources/codex' \"\$HOME/Applications/Codex.app/Contents/Resources/codex\" '/Applications/ChatGPT.app/Contents/Resources/codex' \"\$HOME/Applications/ChatGPT.app/Contents/Resources/codex\"; do")
            appendLine("    if [ -f \"\$b\" ] && [ -x \"\$b\" ]; then BIN=\"\$b\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$BIN\" ]; then echo 'QUAYCODEX nocodex'; exit 127; fi")
            appendLine("VER=\"\$(\"\$BIN\" --version 2>/dev/null | head -n 1)\"")
            appendLine("PROXY_OK=0")
            appendLine("if \"\$BIN\" app-server proxy --help >/dev/null 2>&1; then PROXY_OK=1; fi")
            appendLine("printf 'QUAYCODEX bin %s\\n' \"\$BIN\"")
            appendLine("printf 'QUAYCODEX version %s\\n' \"\$VER\"")
            appendLine("printf 'QUAYCODEX home %s\\n' \"\$HOME\"")
            appendLine("printf 'QUAYCODEX proxy %s\\n' \"\$PROXY_OK\"")
        }
        val result = session.run(script, 30_000)
        val lines = result.stdout.lineSequence().toList()
        val bin = lines.firstOrNull { it.startsWith("QUAYCODEX bin ") }
            ?.removePrefix("QUAYCODEX bin ")?.trim().orEmpty()
        if (bin.isBlank()) {
            val detail = listOf(result.stdout, result.stderr).joinToString("\n").trim().takeLast(500)
            throw IllegalStateException("远端未找到 Codex 桌面版或 CLI（可在高级选项填写 codex 路径）${if (detail.isNotBlank()) "：$detail" else ""}")
        }
        val version = lines.firstOrNull { it.startsWith("QUAYCODEX version ") }
            ?.removePrefix("QUAYCODEX version ")?.trim().orEmpty()
        val home = lines.firstOrNull { it.startsWith("QUAYCODEX home ") }
            ?.removePrefix("QUAYCODEX home ")?.trim().orEmpty()
        val supportsProxy = lines.firstOrNull { it.startsWith("QUAYCODEX proxy ") }
            ?.removePrefix("QUAYCODEX proxy ")?.trim() == "1"
        return ResolvedCodex(bin, version, home, supportsProxy)
    }

    private data class SharedDaemonBoot(val reused: Boolean, val socketPath: String)

    /**
     * 对齐官方 Codex Desktop `startRemoteAppServer`：
     * - 探测 `${CODEX_HOME:-$HOME/.codex}/app-server-control/` 中共享控制守护进程是否已在运行；
     * - **绝对不杀或重启正在运行的共享守护进程**（即便用户配置了自定义 `codexEnv`）；
     * - 仅当未运行时，加载用户环境 + `codexEnv` 并启动 `codex -c features.code_mode_host=true app-server --listen unix://`。
     */
    private suspend fun ensureSharedControlDaemon(session: SshSession, bin: String): SharedDaemonBoot {
        val script = buildString {
            appendLine("umask 077")
            append(RemoteEnvPrelude.shellSnippet(startupEnv))
            appendLine("CODEX_BIN=${RemoteShell.shQuote(bin)}")
            appendLine("CTRL_DIR=\"$SHARED_CONTROL_DIR\"")
            appendLine("mkdir -p \"\$CTRL_DIR\" || exit 1")
            appendLine("chmod 700 \"\$CTRL_DIR\" 2>/dev/null || true")
            appendLine("LOG_FILE=\"\$CTRL_DIR/app-server.log\"")
            appendLine("_has_live_sock() {")
            appendLine("  for sf in \"\$CTRL_DIR\"/*.sock; do")
            appendLine("    [ -S \"\$sf\" ] || continue")
            appendLine("    if command -v python3 >/dev/null 2>&1; then")
            appendLine("      if python3 - \"\$sf\" <<'PY' 2>/dev/null")
            appendLine("import socket, sys")
            appendLine("s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)")
            appendLine("s.settimeout(1.5)")
            appendLine("s.connect(sys.argv[1])")
            appendLine("s.close()")
            appendLine("PY")
            appendLine("      then printf '%s\\n' \"\$sf\"; return 0; fi")
            appendLine("    else")
            appendLine("      if pgrep -u \"\$(id -u)\" -f 'codex.*app-server.*--listen' >/dev/null 2>&1; then")
            appendLine("        printf '%s\\n' \"\$sf\"; return 0")
            appendLine("      fi")
            appendLine("    fi")
            appendLine("  done")
            appendLine("  return 1")
            appendLine("}")
            appendLine("EXIST=\$(_has_live_sock)")
            appendLine("if [ -n \"\$EXIST\" ]; then")
            appendLine("  printf 'QUAYCODEX_DAEMON reused %s\\n' \"\$EXIST\"")
            appendLine("  exit 0")
            appendLine("fi")
            // 尝试使用官方 daemon start（如支持），否则按桌面版同款参数直接后台拉起 unix://
            appendLine("if \"\$CODEX_BIN\" app-server daemon start >/dev/null 2>&1; then")
            appendLine("  EXIST=\$(_has_live_sock)")
            appendLine("  if [ -n \"\$EXIST\" ]; then")
            appendLine("    printf 'QUAYCODEX_DAEMON started %s\\n' \"\$EXIST\"")
            appendLine("    exit 0")
            appendLine("  fi")
            appendLine("fi")
            appendLine("nohup \"\$CODEX_BIN\" -c features.code_mode_host=true app-server --listen unix:// </dev/null >>\"\$LOG_FILE\" 2>&1 &")
            appendLine("PID=\$!")
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 30 ]; do")
            appendLine("  EXIST=\$(_has_live_sock)")
            appendLine("  if [ -n \"\$EXIST\" ]; then")
            appendLine("    printf 'QUAYCODEX_DAEMON started %s\\n' \"\$EXIST\"")
            appendLine("    exit 0")
            appendLine("  fi")
            appendLine("  if ! kill -0 \"\$PID\" 2>/dev/null; then")
            appendLine("    echo 'QUAYCODEX_DAEMON failed'")
            appendLine("    tail -n 25 \"\$LOG_FILE\" 2>/dev/null")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  sleep 0.5 2>/dev/null || sleep 1")
            appendLine("  i=\$((i+1))")
            appendLine("done")
            appendLine("echo 'QUAYCODEX_DAEMON timeout'")
            appendLine("tail -n 25 \"\$LOG_FILE\" 2>/dev/null")
            appendLine("exit 1")
        }
        val res = session.run(script, 30_000)
        val lines = res.stdout.lineSequence().toList()
        val okLine = lines.firstOrNull { it.startsWith("QUAYCODEX_DAEMON reused") || it.startsWith("QUAYCODEX_DAEMON started") }
        if (okLine != null) {
            val parts = okLine.trim().split(Regex("\\s+"), limit = 3)
            val reused = parts.getOrNull(1) == "reused"
            val sock = parts.getOrNull(2).orEmpty()
            return SharedDaemonBoot(reused = reused, socketPath = sock)
        }
        val detail = (lines + res.stderr.lines()).filter { it.isNotBlank() }.joinToString("\n").trim().takeLast(600)
        throw IllegalStateException("无法连接或拉起 Codex 共享守护进程${if (detail.isNotBlank()) "：$detail" else ""}")
    }

    private data class LegacyBoot(val port: Int, val token: String, val reused: Boolean)

    private suspend fun startLegacyTcpServer(session: SshSession, bin: String, version: String): LegacyBoot {
        val desiredPort = entry.codexPort.takeIf { it in 1..65535 }
        val candidates = if (desiredPort != null) listOf(desiredPort) else {
            val rnd = SecureRandom()
            (1..4).map { 20000 + rnd.nextInt(24000) }.distinct()
        }
        var lastError = ""
        for (port in candidates) {
            val newToken = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val tokenValue = Base64.getUrlEncoder().withoutPadding().encodeToString(newToken)
            val line = launchLegacyServer(session, bin, version, port, tokenValue) ?: continue
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 5 && (parts[1] == "started" || parts[1] == "reused")) {
                val p = parts[2].toIntOrNull()
                val tok = parts[3]
                if (p != null && tok.isNotBlank()) return LegacyBoot(p, tok, parts[1] == "reused")
                lastError = "远端返回了无法解析的端口/token：$line"
            } else {
                lastError = line
            }
        }
        throw IllegalStateException("无法启动 Codex app-server（兼容模式）：${lastError.ifBlank { "端口不可用或启动失败" }}")
    }

    private suspend fun launchLegacyServer(
        session: SshSession,
        bin: String,
        version: String,
        port: Int,
        tokenValue: String,
    ): String? {
        val envHash = MessageDigest.getInstance("SHA-256")
            .digest(
                startupEnv.sortedBy { it.first }
                    .joinToString("\n") { "${it.first}\u0000${it.second}" }
                    .toByteArray(),
            )
            .joinToString("") { "%02x".format(it) }
            .take(16)
        val sig = "$bin|$version|env:$envHash"
        val script = buildString {
            appendLine("umask 077")
            appendLine("D=$LEGACY_STATE_DIR")
            appendLine("mkdir -p \"\$D\" || exit 1")
            appendLine("chmod 700 \"\$D\" 2>/dev/null || true")
            appendLine("CODEX_BIN=${RemoteShell.shQuote(bin)}")
            appendLine("BASE_SIG=${RemoteShell.shQuote(sig)}")
            appendLine("ENVHASH=\$(cat \"\$HOME/.config/environment.d\"/*.conf 2>/dev/null | cksum | cut -d' ' -f1)")
            appendLine("SIG=\"\$BASE_SIG|envd:\$ENVHASH\"")
            appendLine("PORT=$port")
            appendLine("if [ -f \"\$D/server.pid\" ] && [ -f \"\$D/server.port\" ] && [ -f \"\$D/server.token\" ]; then")
            appendLine("  PID=\$(cat \"\$D/server.pid\" 2>/dev/null)")
            appendLine("  if [ -n \"\$PID\" ] && kill -0 \"\$PID\" 2>/dev/null; then")
            appendLine("    SPD=\$(cat \"\$D/server.port\" 2>/dev/null)")
            appendLine("    STOK=\$(cat \"\$D/server.token\" 2>/dev/null)")
            appendLine("    if [ -n \"\$SPD\" ] && [ -n \"\$STOK\" ]; then")
            appendLine("      printf 'QUAYCODEX reused %s %s %s\\n' \"\$SPD\" \"\$STOK\" \"\$PID\"")
            appendLine("      exit 0")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("fi")
            appendLine("if command -v ss >/dev/null 2>&1; then")
            appendLine("  if ss -lnt 2>/dev/null | grep -q \":\$PORT \"; then echo 'QUAYCODEX portbusy'; exit 2; fi")
            appendLine("elif command -v nc >/dev/null 2>&1; then")
            appendLine("  if nc -z 127.0.0.1 \"\$PORT\" >/dev/null 2>&1; then echo 'QUAYCODEX portbusy'; exit 2; fi")
            appendLine("fi")
            appendLine("TOKEN=${RemoteShell.shQuote(tokenValue)}")
            appendLine("printf '%s' \"\$TOKEN\" > \"\$D/server.token\"")
            appendLine("chmod 600 \"\$D/server.token\" 2>/dev/null || true")
            appendLine(": > \"\$D/server.log\"")
            append(RemoteEnvPrelude.shellSnippet(startupEnv))
            appendLine("nohup \"\$CODEX_BIN\" app-server --listen \"ws://127.0.0.1:\$PORT\" --ws-auth capability-token --ws-token-file \"\$D/server.token\" >\"\$D/server.log\" 2>&1 </dev/null &")
            appendLine("PID=\$!")
            appendLine("printf '%s' \"\$PID\" > \"\$D/server.pid\"")
            appendLine("printf '%s' \"\$PORT\" > \"\$D/server.port\"")
            appendLine("printf '%s' \"\$SIG\" > \"\$D/server.sig\"")
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 15 ]; do")
            appendLine("  if ! kill -0 \"\$PID\" 2>/dev/null; then")
            appendLine("    echo 'QUAYCODEX failed'")
            appendLine("    tail -n 20 \"\$D/server.log\" 2>/dev/null")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  if grep -q 'listening on' \"\$D/server.log\" 2>/dev/null; then")
            appendLine("    printf 'QUAYCODEX started %s %s %s\\n' \"\$PORT\" \"\$TOKEN\" \"\$PID\"")
            appendLine("    exit 0")
            appendLine("  fi")
            appendLine("  sleep 1")
            appendLine("  i=\$((i+1))")
            appendLine("done")
            appendLine("echo 'QUAYCODEX timeout'")
            appendLine("tail -n 20 \"\$D/server.log\" 2>/dev/null")
            appendLine("exit 1")
        }
        val result = session.run(script, 35_000)
        val lines = result.stdout.lineSequence().toList()
        if (lines.any { it.trim() == "QUAYCODEX portbusy" }) return null
        val started = lines.firstOrNull { it.startsWith("QUAYCODEX started ") || it.startsWith("QUAYCODEX reused ") }
        if (started != null) return started.trim()
        val detail = (lines + result.stderr.lines()).filter { it.isNotBlank() }.joinToString("\n").trim().takeLast(600)
        throw IllegalStateException("Codex app-server 启动失败${if (detail.isNotBlank()) "：$detail" else ""}")
    }

    // ---------------------------------------------------------------------
    // Codex app-server JSON-RPC 方法
    // ---------------------------------------------------------------------

    suspend fun listThreads(includeArchived: Boolean = true): List<CodexThreadSummary> {
        val active = fetchThreadListPages(archived = false)
        val archived = if (includeArchived) {
            runCatching { fetchThreadListPages(archived = true) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val merged = LinkedHashMap<String, CodexThreadSummary>()
        for (t in active) merged[t.id] = t
        for (t in archived) if (t.id !in merged) merged[t.id] = t.copy(archived = true)
        return merged.values.sortedWith(
            compareByDescending<CodexThreadSummary> { it.updatedAt }.thenByDescending { it.id },
        )
    }

    private suspend fun fetchThreadListPages(archived: Boolean): List<CodexThreadSummary> {
        val out = LinkedHashMap<String, CodexThreadSummary>()
        var cursor: String? = null
        var useSortParams = true
        var page = 0
        while (page < 20) {
            page++
            val fullParams = buildJsonObject {
                put("limit", 100)
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
                put("sortKey", "recency_at")
                put("sortDirection", "desc")
                put("archived", archived)
            }
            val minimalParams = buildJsonObject {
                put("limit", 100)
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
            }
            val result = if (useSortParams) {
                try {
                    request("thread/list", fullParams)
                } catch (_: Exception) {
                    useSortParams = false
                    request("thread/list", minimalParams)
                }
            } else {
                request("thread/list", minimalParams)
            }
            val data = result.arr("data") ?: break
            for (item in data.objects()) {
                val summary = item.toThreadSummary(archivedOverride = archived) ?: continue
                out[summary.id] = summary
            }
            val next = result.str("nextCursor")
            if (next.isNullOrBlank() || next == cursor) break
            cursor = next
        }
        return out.values.toList()
    }

    /** 读取桌面端置顶分区（`threadSection/list`），返回 `(pinnedSectionId, pinnedThreadIds)`。 */
    suspend fun listPinnedSection(): Pair<String?, Set<String>> {
        val res = runCatching { request("threadSection/list", buildJsonObject {}, 15_000) }.getOrNull()
            ?: return null to emptySet()
        val sections = res.arr("sections")?.objects() ?: res.arr("data")?.objects().orEmpty()
        val pinnedSec = sections.firstOrNull { sec ->
            sec.bool("isPinned") == true ||
                sec.str("kind")?.equals("pinned", ignoreCase = true) == true ||
                sec.str("id")?.contains("pin", ignoreCase = true) == true ||
                sec.str("name")?.equals("Pinned", ignoreCase = true) == true
        }
        val secId = pinnedSec?.str("id")
        val ids = pinnedSec?.arr("threadIds")?.strings()?.toSet()
            ?: pinnedSec?.arr("threads")?.objects()?.mapNotNull { it.str("id") }?.toSet()
            ?: emptySet()
        return secId to ids
    }

    /** 置顶 / 取消置顶线程（与 Codex Desktop 双向同步）。 */
    suspend fun setThreadPinned(threadId: String, pinned: Boolean, pinnedSectionId: String?) {
        var targetSectionId = pinnedSectionId
        if (pinned && targetSectionId.isNullOrBlank()) {
            val created = runCatching {
                request(
                    "threadSection/create",
                    buildJsonObject {
                        put("name", "Pinned")
                        put("isPinned", true)
                    },
                    15_000,
                )
            }.getOrNull()
            targetSectionId = created?.obj("section")?.str("id") ?: created?.str("id")
        }
        request(
            "thread/section/move",
            buildJsonObject {
                put("threadId", threadId)
                if (pinned && !targetSectionId.isNullOrBlank()) {
                    put("sectionId", targetSectionId)
                } else {
                    put("sectionId", JsonPrimitive(null as String?))
                }
            },
            15_000,
        )
    }

    suspend fun renameThread(threadId: String, title: String) {
        request(
            "thread/name/set",
            buildJsonObject {
                put("threadId", threadId)
                put("name", title.trim())
            },
            15_000,
        )
    }

    suspend fun archiveThread(threadId: String, archive: Boolean) {
        request(
            if (archive) "thread/archive" else "thread/unarchive",
            buildJsonObject { put("threadId", threadId) },
            15_000,
        )
    }

    suspend fun forkThread(threadId: String): CodexOpenedThread {
        val res = request(
            "thread/fork",
            buildJsonObject { put("threadId", threadId) },
            25_000,
        )
        val thread = res.obj("thread") ?: throw IllegalStateException("thread/fork 未返回新会话")
        val id = thread.str("id") ?: throw IllegalStateException("thread/fork 未返回会话 id")
        return CodexOpenedThread(
            id = id,
            model = res.str("model") ?: thread.str("model"),
            reasoningEffort = thread.str("reasoningEffort") ?: res.str("reasoningEffort"),
            permissionPreset = res.str("sandbox"),
            status = thread.obj("status")?.str("type").orEmpty(),
        )
    }

    suspend fun deleteThread(threadId: String) {
        request("thread/delete", buildJsonObject { put("threadId", threadId) }, 15_000)
    }

    suspend fun compactThread(threadId: String) {
        request("thread/compact/start", buildJsonObject { put("threadId", threadId) }, 30_000)
    }

    /** 读取 Codex 模型目录（含每个模型支持的推理档位）。 */
    suspend fun listModels(): List<CodexModel> {
        val res = request(
            "model/list",
            buildJsonObject {
                put("limit", 200)
                put("includeHidden", false)
            },
        )
        val data = res.arr("data") ?: return emptyList()
        val seen = LinkedHashMap<String, CodexModel>()
        for (model in data.objects()) {
            if (model.bool("hidden") == true) continue
            val id = model.str("model")?.takeIf { it.isNotBlank() }
                ?: model.str("id")?.takeIf { it.isNotBlank() }
                ?: continue
            if (id in seen) continue
            val efforts = model.arr("supportedReasoningEfforts")?.objects().orEmpty().mapNotNull { effort ->
                val effortId = effort.str("reasoningEffort") ?: effort.str("id") ?: return@mapNotNull null
                CodexEffort(effortId, effort.str("description").orEmpty())
            }
            seen[id] = CodexModel(
                id = id,
                displayName = model.str("displayName")?.takeIf { it.isNotBlank() } ?: id,
                description = model.str("description").orEmpty(),
                efforts = efforts,
                defaultEffort = model.str("defaultReasoningEffort"),
                isDefault = model.bool("isDefault") == true,
            )
        }
        return seen.values.toList()
    }

    suspend fun listProjects(): List<CodexProject> {
        val res = runCatching {
            request(
                "project/list",
                buildJsonObject {
                    put("limit", 100)
                    put("sortKey", "position")
                },
            )
        }.getOrNull() ?: return emptyList()
        return res.arr("data")?.objects().orEmpty().mapNotNull { p ->
            val id = p.str("id") ?: return@mapNotNull null
            CodexProject(
                id = id,
                name = p.str("name")?.takeIf { it.isNotBlank() } ?: id,
                roots = p.arr("roots")?.objects().orEmpty().mapNotNull { it.str("path")?.takeIf { v -> v.isNotBlank() } },
            )
        }
    }

    suspend fun listSkills(cwd: String?): List<CodexSkill> {
        val res = runCatching {
            request(
                "skills/list",
                buildJsonObject {
                    if (!cwd.isNullOrBlank()) {
                        put("cwds", buildJsonArray { add(JsonPrimitive(cwd)) })
                    }
                },
                15_000,
            )
        }.getOrNull() ?: return emptyList()
        val out = LinkedHashMap<String, CodexSkill>()
        res.arr("data")?.objects().orEmpty().forEach { entryObj ->
            val skillsArr = entryObj.arr("skills")?.objects()
            if (skillsArr != null) {
                for (sk in skillsArr) {
                    val name = sk.str("name")?.takeIf { it.isNotBlank() } ?: continue
                    out.putIfAbsent(
                        name,
                        CodexSkill(
                            name = name,
                            description = sk.str("shortDescription")?.takeIf { it.isNotBlank() }
                                ?: sk.str("description").orEmpty(),
                            path = sk.str("path").orEmpty(),
                        ),
                    )
                }
            } else {
                val name = entryObj.str("name")?.takeIf { it.isNotBlank() } ?: return@forEach
                out.putIfAbsent(
                    name,
                    CodexSkill(
                        name = name,
                        description = entryObj.str("description").orEmpty(),
                        path = entryObj.str("path").orEmpty(),
                    ),
                )
            }
        }
        return out.values.toList()
    }

    fun isAlive(): Boolean {
        if (closed || !ready) return false
        if (gatewayProvider != null) return e2eWebSocket?.isOpen == true
        return ssh?.isAlive() == true
    }

    fun currentTransportMode(): CodexTransportMode = transportMode

    fun remoteHome(): String = remoteHome

    suspend fun listHostDirectories(path: String?): LiveSession.HostDirectoryListing {
        gatewayProvider?.let { return it.listHostDirectories(path) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.listDirectories(session, path)
    }

    suspend fun createHostDirectory(parentPath: String, name: String): String {
        gatewayProvider?.let { return it.createHostDirectory(parentPath, name) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.createDirectory(session, parentPath, name)
    }

    /** 列出远端目录文件（优先官方 `fs/readDirectory`，失败自动回落网关 `/__agent/fs/list` 或 SSH `RemoteFileOps`）。 */
    suspend fun listRemoteFiles(path: String?): RemoteFileListing {
        val gw = gatewayProvider
        val target = path?.trim()?.takeIf { it.isNotBlank() } ?: remoteHome.ifBlank { "/" }
        val resolvedTarget = if (target == "~" && remoteHome.isNotBlank()) remoteHome
        else if (target.startsWith("~/") && remoteHome.isNotBlank()) remoteHome.trimEnd('/') + "/" + target.removePrefix("~/")
        else target
        val rpc = runCatching {
            request("fs/readDirectory", buildJsonObject { put("path", resolvedTarget) }, 12_000)
        }.getOrNull()
        if (rpc != null) {
            val rawEntries = rpc.arr("entries")?.objects() ?: rpc.arr("data")?.objects()
            if (rawEntries != null) {
                val base = resolvedTarget.trimEnd('/')
                val entries = rawEntries.mapNotNull { e ->
                    val name = e.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val isDir = e.bool("isDirectory") == true || e.str("type") == "directory"
                    val fullPath = e.str("path")?.takeIf { it.isNotBlank() }
                        ?: if (base.isEmpty()) "/$name" else "$base/$name"
                    RemoteFileEntry(
                        name = name,
                        path = fullPath,
                        isDir = isDir,
                        sizeBytes = e.long("size") ?: e.long("sizeBytes") ?: 0L,
                    )
                }.sortedWith(compareByDescending<RemoteFileEntry> { it.isDir }.thenBy { it.hidden }.thenBy { it.name.lowercase() })
                return RemoteFileListing(path = resolvedTarget, home = remoteHome, entries = entries)
            }
        }
        if (gw != null) return gw.listRemoteFiles(resolvedTarget)
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteFileOps.listFiles(session, resolvedTarget)
    }

    /** 读取远端文件字节（优先 `fs/readFile`，兜底网关 `/__agent/fs/read` 或 SSH `RemoteFileOps`）。 */
    suspend fun readRemoteFileBytes(remotePath: String): ByteArray {
        val gw = gatewayProvider
        val rpc = runCatching {
            request("fs/readFile", buildJsonObject { put("path", remotePath) }, 20_000)
        }.getOrNull()
        if (rpc != null) {
            val b64 = rpc.str("dataBase64") ?: rpc.str("base64")
            if (!b64.isNullOrBlank()) {
                runCatching { Base64.getDecoder().decode(b64) }.getOrNull()?.let { return it }
            }
            val text = rpc.str("content") ?: rpc.str("text")
            if (text != null) return text.toByteArray(Charsets.UTF_8)
        }
        if (gw != null) return gw.readRemoteFileBytes(remotePath)
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteFileOps.readFileBytes(session, remotePath)
    }

    suspend fun openPtyShell(cols: Int = 80, rows: Int = 24, cwd: String? = null): SshSession.PtyShell {
        gatewayProvider?.let { return it.openPtyShell(cols, rows, cwd) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return session.openPtyShell(cols, rows, cwd)
    }

    suspend fun uploadAttachment(fileName: String, bytes: ByteArray): String {
        gatewayProvider?.let { return it.uploadAttachment(".quay-codex/attachments", fileName, bytes) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteAttachmentHelper.uploadToRemote(
            session = session,
            subdir = ".quay-codex/attachments",
            fileName = fileName,
            bytes = bytes,
        )
    }

    suspend fun startThread(
        cwd: String?,
        model: String? = null,
        permissionPreset: String? = null,
    ): CodexOpenedThread {
        val params = buildJsonObject {
            put("ephemeral", false)
            if (!cwd.isNullOrBlank()) put("cwd", cwd)
            if (!model.isNullOrBlank()) put("model", model)
            if (!permissionPreset.isNullOrBlank()) {
                put("approvalPolicy", codexApprovalPolicyFor(permissionPreset))
                put("sandbox", codexSandboxModeFor(permissionPreset))
            }
        }
        val res = request("thread/start", params)
        val thread = res.obj("thread") ?: throw IllegalStateException("thread/start 未返回会话")
        val id = thread.str("id") ?: throw IllegalStateException("thread/start 未返回会话 id")
        return CodexOpenedThread(
            id = id,
            model = res.str("model") ?: thread.str("model"),
            reasoningEffort = thread.str("reasoningEffort") ?: res.str("reasoningEffort"),
            permissionPreset = res.str("sandbox") ?: permissionPreset,
            status = thread.obj("status")?.str("type").orEmpty(),
        )
    }

    suspend fun resumeThread(
        threadId: String,
        permissionPreset: String? = null,
    ): CodexOpenedThread {
        val res = runCatching {
            request(
                "thread/resume",
                buildJsonObject {
                    put("threadId", threadId)
                    put("excludeTurns", true)
                    if (!permissionPreset.isNullOrBlank()) {
                        put("approvalPolicy", codexApprovalPolicyFor(permissionPreset))
                        put("sandbox", codexSandboxModeFor(permissionPreset))
                    }
                },
            )
        }.getOrElse {
            request("thread/resume", buildJsonObject { put("threadId", threadId) })
        }
        val thread = res.obj("thread")
        return CodexOpenedThread(
            id = thread?.str("id") ?: threadId,
            model = res.str("model") ?: thread?.str("model"),
            reasoningEffort = thread?.str("reasoningEffort") ?: res.str("reasoningEffort"),
            permissionPreset = res.str("sandbox") ?: permissionPreset,
            status = thread?.obj("status")?.str("type").orEmpty(),
        )
    }

    suspend fun loadThreadItems(threadId: String): List<JsonObject> =
        loadThreadSnapshot(threadId).items

    suspend fun loadThreadSnapshot(
        threadId: String,
        cursor: String? = null,
        limit: Int = 30,
    ): CodexThreadSnapshot {
        return runCatching {
            val res = request(
                "thread/turns/list",
                buildJsonObject {
                    put("threadId", threadId)
                    put("limit", limit)
                    put("sortDirection", "desc")
                    put("itemsView", "full")
                    if (!cursor.isNullOrBlank()) put("cursor", cursor)
                },
            )
            val turns = res.arr("data") ?: JsonArray(emptyList())
            val out = mutableListOf<JsonObject>()
            var hasActiveTurn = false
            for (turnEl in turns.reversed()) {
                val turn = turnEl as? JsonObject ?: continue
                if (turn.str("status") == "inProgress") hasActiveTurn = true
                turn.arr("items")?.objects()?.let { out += it }
            }
            if (!hasActiveTurn && out.lastOrNull()?.str("status") == "inProgress") {
                hasActiveTurn = true
            }
            val nextCursor = res.str("nextCursor")?.takeIf { it.isNotBlank() && it != cursor }
            CodexThreadSnapshot(
                items = out,
                hasActiveTurn = hasActiveTurn,
                nextCursor = nextCursor,
                hasMore = nextCursor != null,
            )
        }.getOrElse {
            val res = request(
                "thread/read",
                buildJsonObject {
                    put("threadId", threadId)
                    put("includeTurns", true)
                },
            )
            val thread = res.obj("thread") ?: return CodexThreadSnapshot(emptyList())
            val turns = thread.arr("turns") ?: return CodexThreadSnapshot(emptyList())
            val out = mutableListOf<JsonObject>()
            var hasActiveTurn = thread.obj("status")?.str("type") == "active"
            for (turnEl in turns) {
                val turn = turnEl as? JsonObject ?: continue
                if (turn.str("status") == "inProgress") hasActiveTurn = true
                turn.arr("items")?.objects()?.let { out += it }
            }
            if (!hasActiveTurn && out.lastOrNull()?.str("status") == "inProgress") {
                hasActiveTurn = true
            }
            CodexThreadSnapshot(items = out, hasActiveTurn = hasActiveTurn)
        }
    }

    suspend fun startTurn(
        threadId: String,
        text: String,
        attachments: List<RemoteAttachmentPayload> = emptyList(),
        model: String? = null,
        effort: String? = null,
        permissionPreset: String? = null,
    ): String {
        val input = buildCodexTurnInput(text, attachments)
        val params = buildJsonObject {
            put("threadId", threadId)
            put("input", input)
            if (!model.isNullOrBlank()) put("model", model)
            if (!effort.isNullOrBlank()) put("effort", effort)
            if (!permissionPreset.isNullOrBlank()) {
                put("approvalPolicy", codexApprovalPolicyFor(permissionPreset))
                put("sandboxPolicy", codexSandboxPolicyFor(permissionPreset))
            }
        }
        val res = request("turn/start", params, 45_000)
        return res.obj("turn")?.str("id").orEmpty()
    }

    /** 运行中插话 / 排队（官方 `turn/steer`）。 */
    suspend fun steerTurn(
        threadId: String,
        expectedTurnId: String?,
        text: String,
        attachments: List<RemoteAttachmentPayload> = emptyList(),
    ) {
        val input = buildCodexTurnInput(text, attachments)
        val params = buildJsonObject {
            put("threadId", threadId)
            put("input", input)
            if (!expectedTurnId.isNullOrBlank()) put("expectedTurnId", expectedTurnId)
        }
        request("turn/steer", params, 30_000)
    }

    suspend fun updateThreadSettings(threadId: String, model: String?, effort: String?) {
        val params = buildJsonObject {
            put("threadId", threadId)
            if (!model.isNullOrBlank()) put("model", model)
            if (!effort.isNullOrBlank()) put("effort", effort)
        }
        request("thread/settings/update", params, 20_000)
    }

    suspend fun interrupt(threadId: String, turnId: String) {
        request(
            "turn/interrupt",
            buildJsonObject {
                put("threadId", threadId)
                if (turnId.isNotBlank()) put("turnId", turnId)
            },
            15_000,
        )
    }

    fun close() {
        if (closed) return
        closed = true
        ready = false
        failPending("已断开")
        openDeferred?.takeIf { !it.isCompleted }?.completeExceptionally(IllegalStateException("已断开"))
        val ws = webSocket
        webSocket = null
        val gwWs = e2eWebSocket
        e2eWebSocket = null
        val gw = gatewayProvider
        gatewayProvider = null
        val hc = httpClient
        httpClient = null
        val bridge = proxyBridge
        proxyBridge = null
        val fwd = forwarder
        forwarder = null
        val session = ssh
        ssh = null
        runCatching { scope.cancel() }
        if (ws != null || gwWs != null || gw != null || hc != null || bridge != null || fwd != null || session != null) {
            Thread({
                runCatching { ws?.close(1000, "bye") }
                runCatching { gwWs?.close(1000, "bye") }
                runCatching { gw?.close() }
                runCatching { hc?.dispatcher?.executorService?.shutdown() }
                runCatching { hc?.connectionPool?.evictAll() }
                runCatching { bridge?.close() }
                runCatching { fwd?.close() }
                runCatching { session?.disconnect() }
            }, "codex-client-close").apply {
                isDaemon = true
                start()
            }
        }
    }
}

internal fun buildCodexTurnInput(
    text: String,
    attachments: List<RemoteAttachmentPayload>,
): JsonArray = buildJsonArray {
    val composedText = RemoteAttachmentHelper.composePromptText(text, attachments)
    if (composedText.isNotEmpty()) {
        add(
            buildJsonObject {
                put("type", "text")
                put("text", composedText)
                put("text_elements", buildJsonArray {})
            },
        )
    }
    for (att in attachments) {
        if (!att.isImage) continue
        if (att.bytes.isNotEmpty()) {
            add(
                buildJsonObject {
                    put("type", "image")
                    put("url", RemoteAttachmentHelper.buildDataUrl(att.mediaType, att.bytes))
                },
            )
        } else if (!att.remotePath.isNullOrBlank()) {
            add(
                buildJsonObject {
                    put("type", "localImage")
                    put("path", att.remotePath)
                },
            )
        }
    }
}

internal fun codexApprovalPolicyFor(preset: String): String = when (preset) {
    "danger-full-access" -> "never"
    else -> "on-request"
}

internal fun codexSandboxModeFor(preset: String): String = when (preset) {
    "read-only", "workspace-write", "danger-full-access" -> preset
    else -> "workspace-write"
}

internal fun codexSandboxPolicyFor(preset: String): JsonObject = when (preset) {
    "read-only" -> buildJsonObject { put("type", "readOnly") }
    "danger-full-access" -> buildJsonObject { put("type", "dangerFullAccess") }
    else -> buildJsonObject { put("type", "workspaceWrite") }
}

/** 解析连接配置里的环境变量：每行 `KEY=VALUE`（也兼容 `export KEY=VALUE` / 单行注释）。 */
internal fun parseCodexEnv(raw: String): List<Pair<String, String>> {
    if (raw.isBlank()) return emptyList()
    val out = LinkedHashMap<String, String>()
    raw.lines().forEachIndexed { index, line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
        val body = if (trimmed.startsWith("export ")) trimmed.removePrefix("export ").trim() else trimmed
        val eq = body.indexOf('=')
        if (eq <= 0) {
            throw IllegalStateException("环境变量格式错误（第 ${index + 1} 行）：应为 KEY=VALUE")
        }
        val key = body.substring(0, eq).trim()
        if (!Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(key)) {
            throw IllegalStateException("环境变量名称不合法（第 ${index + 1} 行）：$key")
        }
        var value = body.substring(eq + 1).trim()
        if (value.length >= 2 &&
            ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))
        ) {
            value = value.substring(1, value.length - 1)
        }
        out[key] = value
    }
    return out.entries.map { it.key to it.value }
}

internal fun JsonObject.toThreadSummary(archivedOverride: Boolean? = null): CodexThreadSummary? {
    val id = str("id") ?: return null
    val status = obj("status")?.str("type").orEmpty()
    return CodexThreadSummary(
        id = id,
        preview = str("name")?.takeIf { it.isNotBlank() } ?: str("preview").orEmpty(),
        cwd = normalizeWorkspaceCwd(str("cwd").orEmpty()),
        updatedAt = long("updatedAt") ?: long("createdAt") ?: 0L,
        model = str("model"),
        reasoningEffort = str("reasoningEffort"),
        projectId = str("projectId"),
        status = status,
        archived = archivedOverride ?: (bool("archived") ?: false),
    )
}
