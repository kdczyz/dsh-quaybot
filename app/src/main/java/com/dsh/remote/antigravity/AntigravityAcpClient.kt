package com.dsh.remote.antigravity

import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.parseSshHostParts
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import com.dsh.remote.ssh.RemoteDirectoryBrowser
import com.dsh.remote.ssh.RemoteShell
import com.dsh.remote.ssh.SshSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 通过 SSH 启动远端 Antigravity CLI 的 ACP stdio 服务（`agy acp`）。
 *
 * 与 Codex 适配同一条思路：
 *   SSH 认证 → 解析远端 agy → 长驻 exec 通道运行 `agy acp`
 *   → NDJSON / ACP JSON-RPC（initialize / session 方法 / session/update）
 *   → 会话控制器归约为统一聊天页状态。
 */
class AntigravityAcpClient(
    private val entry: GatewayEntry,
    private val listener: Listener,
) {
    interface Listener {
        fun onNotification(method: String, params: JsonObject)
        fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject)
        fun onDisconnected(reason: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val nextId = AtomicLong(1)
    private val writeLock = Any()

    @Volatile private var closed = false
    private var ssh: SshSession? = null
    private var stream: SshSession.ExecStream? = null
    private var agyBin = ""
    private var remoteHome = ""

    suspend fun connect(): AntigravityConnectionInfo = withContext(Dispatchers.IO) {
        val (user, host, portRaw) = parseSshHostParts(entry.sshHost)
        val sshPort = portRaw.toIntOrNull() ?: 22
        if (user.isBlank() || host.isBlank()) {
            throw IllegalStateException("SSH 主机格式应为 user@host[:port]")
        }
        val session = SshSession.connect(user, host, sshPort, entry.password, entry.keyName)
        ssh = session
        try {
            val resolved = resolveAgy(session)
            agyBin = resolved.first
            remoteHome = resolved.third
            val cwd = remoteCwd()
            val script = buildString {
                append(envPrelude())
                appendLine("umask 077")
                appendLine("D=\"\$HOME/.quay-antigravity\"")
                appendLine("mkdir -p \"\$D\" || exit 1")
                appendLine("chmod 700 \"\$D\" 2>/dev/null || true")
                // 每次重连重置日志，避免 acp.log 无限膨胀并保证失败时能精准回传本次报错尾部。
                appendLine(": > \"\$D/acp.log\"")
                appendLine("AGY_BIN=${RemoteShell.shQuote(agyBin)}")
                appendLine("cd ${RemoteShell.shQuote(cwd.ifBlank { "\$HOME" })} 2>/dev/null || cd \"\$HOME\"")
                val dataArg = if (entry.antigravityUseDesktopData) " --app-data-dir antigravity" else ""
                if (entry.antigravityUseDesktopData) {
                    // SSH 会话会强制 agy 使用文件型 token；桌面版数据目录默认可能没有该文件。
                    // 清理失效软链后，尝试从 CLI 目录复用统一/标准 token。
                    appendLine("DESK=\"\$HOME/.gemini/antigravity\"")
                    appendLine("DESK_TOKEN=\"\$DESK/antigravity-oauth-token\"")
                    appendLine("mkdir -p \"\$DESK\" 2>/dev/null || true")
                    appendLine("if [ -L \"\$DESK_TOKEN\" ] && [ ! -e \"\$DESK_TOKEN\" ]; then rm -f \"\$DESK_TOKEN\" 2>/dev/null || true; fi")
                    appendLine("if [ ! -e \"\$DESK_TOKEN\" ]; then")
                    appendLine("  for cand in \"\$HOME/.gemini/antigravity-cli/antigravity-oauth-token-unified\" \"\$HOME/.gemini/antigravity-cli/antigravity-oauth-token\"; do")
                    appendLine("    if [ -f \"\$cand\" ] && [ -s \"\$cand\" ]; then")
                    appendLine("      ln -sf \"\$cand\" \"\$DESK_TOKEN\" 2>/dev/null || cp -p \"\$cand\" \"\$DESK_TOKEN\" 2>/dev/null || true")
                    appendLine("      chmod 600 \"\$DESK_TOKEN\" 2>/dev/null || true")
                    appendLine("      break")
                    appendLine("    fi")
                    appendLine("  done")
                    appendLine("fi")
                }
                appendLine("exec \"\$AGY_BIN\" acp$dataArg 2>>\"\$D/acp.log\"")
            }
            val execStream = session.openExecStream(script)
            stream = execStream
            scope.launch {
                val baseReason = runCatching {
                    execStream.input.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (!closed) {
                            val line = reader.readLine() ?: break
                            if (line.isNotBlank()) handleLine(line)
                        }
                    }
                    "ACP 进程已退出"
                }.getOrElse { it.message ?: "ACP 通道已断开" }
                val reason = if (!closed) {
                    val logTail = readRemoteLogTail(session)
                    if (logTail.isNotBlank()) "$baseReason：$logTail" else baseReason
                } else {
                    baseReason
                }
                handleDisconnect(reason)
            }
            val init = try {
                request(
                    "initialize",
                    buildJsonObject {
                        put("protocolVersion", 1)
                        put(
                            "clientCapabilities",
                            buildJsonObject {
                                put(
                                    "fs",
                                    buildJsonObject {
                                        put("readTextFile", false)
                                        put("writeTextFile", false)
                                    },
                                )
                                put("terminal", false)
                            },
                        )
                    },
                    timeoutMs = 20_000,
                )
            } catch (e: Throwable) {
                val logTail = readRemoteLogTail(session)
                if (logTail.isNotBlank() && e.message?.contains(logTail) != true) {
                    throw IllegalStateException("${e.message ?: "initialize 失败"}：$logTail", e)
                }
                throw e
            }
            notify("initialized", buildJsonObject {})
            val info = init.agsObj("agentInfo")
            AntigravityConnectionInfo(
                agentName = info?.agsStr("name") ?: "Antigravity ACP Server",
                version = info?.agsStr("version") ?: resolved.second,
                userAgent = "${info?.agsStr("name") ?: "antigravity"}/${info?.agsStr("version") ?: resolved.second}",
            )
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun handleLine(line: String) {
        val obj = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return
        val method = obj.agsStr("method")
        val id = obj["id"]
        when {
            method != null && id != null -> {
                val params = obj.agsObj("params") ?: buildJsonObject {}
                runCatching { listener.onServerRequest(id, method, params) }.onFailure {
                    runCatching { respondError(id, -32603, it.message ?: "处理失败") }
                }
            }
            method != null -> {
                val params = obj.agsObj("params") ?: buildJsonObject {}
                runCatching { listener.onNotification(method, params) }
            }
            id != null -> {
                val key = idKey(id)
                val deferred = pending.remove(key) ?: return
                val error = obj["error"]
                if (error != null) {
                    deferred.completeExceptionally(IllegalStateException(acpErrorText(error)))
                } else {
                    deferred.complete(obj.agsObj("result") ?: buildJsonObject {})
                }
            }
        }
    }

    private fun idKey(id: JsonElement): String = (id as? JsonPrimitive)?.content ?: id.toString()

    private fun acpErrorText(error: JsonElement): String {
        val obj = error as? JsonObject
        val message = obj?.agsStr("message") ?: error.toString()
        val code = obj?.agsLong("code")
        return if (code != null) "Antigravity 返回错误（$code）：$message" else message
    }

    private fun handleDisconnect(reason: String) {
        failPending(reason)
        if (!closed) {
            val wasConnected = stream != null
            stream = null
            if (wasConnected) runCatching { listener.onDisconnected(reason) }
        }
    }

    private fun failPending(reason: String) {
        for (key in pending.keys.toList()) {
            pending.remove(key)?.completeExceptionally(IllegalStateException(reason))
        }
    }

    private fun sendJson(obj: JsonObject) {
        if (closed) throw IllegalStateException("ACP 连接已关闭")
        val out = stream?.output ?: throw IllegalStateException("ACP stdio 尚未连接")
        val bytes = (obj.toString() + "\n").toByteArray(Charsets.UTF_8)
        try {
            synchronized(writeLock) {
                out.write(bytes)
                out.flush()
            }
        } catch (e: Throwable) {
            if (!closed && e !is IllegalStateException) {
                handleDisconnect(e.message ?: "写入 ACP 通道失败")
            }
            throw e
        }
    }

    private suspend fun readRemoteLogTail(session: SshSession): String {
        if (!session.isAlive()) return ""
        return runCatching {
            val res = session.run("tail -n 20 \"\$HOME/.quay-antigravity/acp.log\" 2>/dev/null", 4_000)
            res.stdout.trim().takeLast(500)
        }.getOrDefault("")
    }

    fun isAlive(): Boolean = !closed && stream != null && ssh?.isAlive() == true

    suspend fun listHostDirectories(path: String?): LiveSession.HostDirectoryListing {
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.listDirectories(session, path)
    }

    suspend fun createHostDirectory(parentPath: String, name: String): String {
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.createDirectory(session, parentPath, name)
    }

    /**
     * 只读查询远端 Antigravity 本地 SQLite 索引的实时运行态（桌面端 / IDE / CLI 共享）。
     *
     * 为什么不靠反复 `session/list` 或 `session/load` 判断：
     * - ACP `session/list` 不返回 `status` 字段，高频调用还会触发大量 `GetConversationDetail` 磁盘读取；
     * - 对活跃会话再次调用 `session/load` 会直接杀掉旧的流 goroutine，打断正在运行的任务。
     * 返回 null 表示无法读取（如远端无 sqlite3/python3 或 DB 不存在），调用方应保留原有状态。
     */
    suspend fun listRunningSessionIds(): Set<String>? {
        val session = ssh ?: return null
        if (closed || !session.isAlive()) return null
        val dataDir = if (entry.antigravityUseDesktopData) "antigravity" else "antigravity-cli"
        val script = buildString {
            appendLine("DB=\"\$HOME/.gemini/$dataDir/conversation_summaries.db\"")
            appendLine("[ -f \"\$DB\" ] || { echo 'QUAYAGY_NODB'; exit 0; }")
            appendLine("if command -v sqlite3 >/dev/null 2>&1; then")
            appendLine("  sqlite3 -readonly \"\$DB\" \"SELECT conversation_id FROM conversation_summaries WHERE killed = 0 AND (status = 'CASCADE_RUN_STATUS_RUNNING' OR not_fully_idle = 1);\" 2>/dev/null")
            appendLine("elif command -v python3 >/dev/null 2>&1; then")
            appendLine("  python3 - \"\$DB\" <<'PY' 2>/dev/null")
            appendLine("import sqlite3, sys")
            appendLine("con = sqlite3.connect(f'file:{sys.argv[1]}?mode=ro', uri=True, timeout=1.0)")
            appendLine("for (cid,) in con.execute(\"SELECT conversation_id FROM conversation_summaries WHERE killed = 0 AND (status = 'CASCADE_RUN_STATUS_RUNNING' OR not_fully_idle = 1)\"):")
            appendLine("    if cid: print(cid)")
            appendLine("PY")
            appendLine("else")
            appendLine("  echo 'QUAYAGY_NOTOOL'")
            appendLine("fi")
        }
        val res = runCatching { session.run(script, 5_000) }.getOrNull() ?: return null
        if (!res.ok) return null
        val lines = res.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it == "QUAYAGY_NODB" || it == "QUAYAGY_NOTOOL" }) return null
        return lines.filter { !it.startsWith("QUAYAGY_") }.toSet()
    }

    suspend fun uploadAttachment(fileName: String, bytes: ByteArray): String {
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteAttachmentHelper.uploadToRemote(
            session = session,
            subdir = ".quay-antigravity/attachments",
            fileName = fileName,
            bytes = bytes,
        )
    }

    private fun sendJsonAsync(obj: JsonObject) {
        if (closed) return
        scope.launch {
            runCatching { sendJson(obj) }
        }
    }

    suspend fun request(
        method: String,
        params: JsonObject,
        timeoutMs: Long = 30_000,
    ): JsonObject {
        val id = nextId.getAndIncrement()
        val key = id.toString()
        val deferred = CompletableDeferred<JsonObject>()
        pending[key] = deferred
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        try {
            // ExecStream.output is a blocking JSch socket stream; never write on the caller's (e.g. Main) thread.
            withContext(Dispatchers.IO) { sendJson(payload) }
        } catch (e: Throwable) {
            pending.remove(key)
            throw e
        }
        return try {
            if (timeoutMs > 0) withTimeout(timeoutMs) { deferred.await() } else deferred.await()
        } catch (e: TimeoutCancellationException) {
            pending.remove(key)
            throw IllegalStateException("$method 请求超时")
        }
    }

    suspend fun notify(method: String, params: JsonObject = buildJsonObject {}) {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        withContext(Dispatchers.IO) { sendJson(payload) }
    }

    fun respond(requestId: JsonElement, result: JsonObject) {
        sendJsonAsync(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", requestId)
                put("result", result)
            },
        )
    }

    fun respondError(requestId: JsonElement, code: Int, message: String) {
        sendJsonAsync(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", requestId)
                put(
                    "error",
                    buildJsonObject {
                        put("code", code)
                        put("message", message)
                    },
                )
            },
        )
    }

    /** 远端 ACP 服务的认证（keyring token）可能比 initialize 稍晚就绪，遇到 auth required 自动重试。 */
    private suspend fun requestWithAuthRetry(
        method: String,
        params: JsonObject,
        timeoutMs: Long = 30_000,
    ): JsonObject {
        var lastError: Throwable? = null
        for (attempt in 0 until 16) {
            try {
                return request(method, params, timeoutMs)
            } catch (e: Throwable) {
                val msg = e.message.orEmpty()
                val authWait = msg.contains("Authentication required", ignoreCase = true) ||
                    msg.contains("not logged", ignoreCase = true) ||
                    msg.contains("登录", ignoreCase = true)
                if (!authWait) throw e
                lastError = e
                delay(if (attempt < 2) 250 else 500)
            }
        }
        val hint = if (entry.antigravityUseDesktopData) {
            "远端 Antigravity 尚未登录：桌面版数据目录未检测到可用登录凭据，请先在宿主机执行 agy login，或关闭「使用桌面版数据目录」后重试"
        } else {
            "远端 Antigravity 尚未登录，请先在宿主机执行 agy login 后重试"
        }
        throw IllegalStateException(hint)
    }

    // ---------------------------------------------------------------------
    // ACP session 方法
    // ---------------------------------------------------------------------

    suspend fun listSessions(): List<AntigravitySessionSummary> {
        val res = requestWithAuthRetry("session/list", buildJsonObject {})
        return res.agsArr("sessions")?.agsObjects().orEmpty().mapNotNull { s ->
            val id = s.agsStr("sessionId") ?: return@mapNotNull null
            AntigravitySessionSummary(
                id = id,
                cwd = normalizeAntigravityCwd(s.agsStr("cwd").orEmpty(), remoteHome),
                title = s.agsStr("title").orEmpty(),
                updatedAt = parseIsoTime(s.agsStr("updatedAt")),
            )
        }.sortedWith(compareByDescending<AntigravitySessionSummary> { it.updatedAt }.thenByDescending { it.id })
    }

    suspend fun newSession(cwd: String): AntigravitySessionInfo {
        val res = requestWithAuthRetry(
            "session/new",
            buildJsonObject {
                put("cwd", cwd.ifBlank { remoteHome.ifBlank { "/" } })
                put("mcpServers", buildJsonArray {})
            },
        )
        return parseSessionInfo(res, expectedId = null)
    }

    suspend fun loadSession(sessionId: String, cwd: String): AntigravitySessionInfo {
        val res = requestWithAuthRetry(
            "session/load",
            buildJsonObject {
                put("sessionId", sessionId)
                put("cwd", cwd.ifBlank { remoteHome.ifBlank { "/" } })
                put("mcpServers", buildJsonArray {})
            },
        )
        return parseSessionInfo(res, expectedId = sessionId)
    }

    suspend fun prompt(
        sessionId: String,
        text: String,
        attachments: List<RemoteAttachmentPayload> = emptyList(),
    ): JsonObject {
        val prompt = buildAntigravityPromptBlocks(text, attachments)
        return request(
            "session/prompt",
            buildJsonObject {
                put("sessionId", sessionId)
                put("prompt", prompt)
            },
            timeoutMs = 0,
        )
    }

    fun cancel(sessionId: String) {
        sendJsonAsync(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "session/cancel")
                put("params", buildJsonObject { put("sessionId", sessionId) })
            },
        )
    }

    suspend fun setModel(sessionId: String, modelId: String) {
        requestWithAuthRetry(
            "session/set_model",
            buildJsonObject {
                put("sessionId", sessionId)
                put("modelId", modelId)
            },
            timeoutMs = 20_000,
        )
    }

    suspend fun setMode(sessionId: String, modeId: String) {
        requestWithAuthRetry(
            "session/set_mode",
            buildJsonObject {
                put("sessionId", sessionId)
                put("modeId", modeId)
            },
            timeoutMs = 20_000,
        )
    }

    /** 没有活动会话时，通过 `agy models` 先拿到远端可用模型目录。 */
    suspend fun listCliModels(): List<AntigravityModel> {
        val session = ssh ?: return emptyList()
        val script = buildString {
            append(envPrelude())
            appendLine("AGY_BIN=${RemoteShell.shQuote(agyBin.ifBlank { "agy" })}")
            appendLine("\"\$AGY_BIN\" models 2>/dev/null")
        }
        val result = session.run(script, 25_000)
        val seen = LinkedHashMap<String, AntigravityModel>()
        for (line in result.stdout.lineSequence()) {
            val parts = line.trim().split('\t')
            if (parts.size < 2) continue
            val id = parts[0].trim()
            val name = parts[1].trim()
            if (id.isBlank() || id.contains(' ')) continue
            if (id !in seen) seen[id] = AntigravityModel(id = id, name = name.ifBlank { id })
        }
        return groupFlatAntigravityModels(seen.values.toList())
    }

    fun remoteHome(): String = remoteHome

    fun resolveCwd(raw: String): String {
        val normalized = normalizeAntigravityCwd(raw, remoteHome)
        return normalized.ifBlank { normalizeAntigravityCwd(remoteHome) }
    }

    fun remoteCwd(): String = resolveCwd(entry.antigravityCwd)

    internal fun attachStreamForTest(execStream: SshSession.ExecStream) {
        stream = execStream
    }

    fun close() {
        if (closed) return
        closed = true
        failPending("已断开")
        val s = stream
        stream = null
        val session = ssh
        ssh = null
        runCatching { scope.cancel() }
        if (s != null || session != null) {
            // Avoid closing blocking SSH sockets on the caller's (e.g. Compose onDispose Main) thread.
            Thread({
                runCatching { s?.close() }
                runCatching { session?.disconnect() }
            }, "agy-acp-close").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun parseSessionInfo(res: JsonObject, expectedId: String?): AntigravitySessionInfo {
        val sessionId = res.agsStr("sessionId") ?: expectedId
            ?: throw IllegalStateException("session/new 未返回 sessionId")
        val modelsObj = res.agsObj("models")
        val rawModels = modelsObj?.agsArr("availableModels")?.agsObjects().orEmpty().mapNotNull { m ->
            val id = m.agsStr("modelId") ?: return@mapNotNull null
            AntigravityModel(id = id, name = m.agsStr("name")?.takeIf { it.isNotBlank() } ?: id)
        }
        val models = groupFlatAntigravityModels(rawModels)
        val modesObj = res.agsObj("modes")
        val modes = modesObj?.agsArr("availableModes")?.agsObjects().orEmpty().mapNotNull { m ->
            val id = m.agsStr("id") ?: return@mapNotNull null
            AntigravityMode(
                id = id,
                name = m.agsStr("name")?.takeIf { it.isNotBlank() } ?: id,
                description = m.agsStr("description").orEmpty(),
            )
        }
        return AntigravitySessionInfo(
            sessionId = sessionId,
            models = models,
            currentModelId = modelsObj?.agsStr("currentModelId"),
            modes = modes,
            currentModeId = modesObj?.agsStr("currentModeId"),
        )
    }

    private fun parseIsoTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
    }

    // ---------------------------------------------------------------------
    // 远端环境与命令解析
    // ---------------------------------------------------------------------

    private fun envPrelude(): String = buildString {
        appendLine("for pf in \"\$HOME/.profile\" \"\$HOME/.bash_profile\" \"\$HOME/.bashrc\" \"\$HOME/.zprofile\" \"\$HOME/.zshrc\"; do")
        appendLine("  if [ -f \"\$pf\" ]; then . \"\$pf\" >/dev/null 2>&1 || true; fi")
        appendLine("done")
        appendLine("if [ -d \"\$HOME/.config/environment.d\" ]; then")
        appendLine("  for ef in \"\$HOME/.config/environment.d\"/*.conf; do")
        appendLine("    [ -f \"\$ef\" ] || continue")
        appendLine("    while IFS= read -r line || [ -n \"\$line\" ]; do")
        appendLine("      case \"\$line\" in ''|'#'*) continue ;; esac")
        appendLine("      case \"\$line\" in export\\ *) line=\${line#export } ;; esac")
        appendLine("      KEY=\${line%%=*}")
        appendLine("      VAL=\${line#*=}")
        appendLine("      case \"\$KEY\" in ''|*[!A-Za-z0-9_]*) continue ;; esac")
        appendLine("      case \"\$VAL\" in \\\"*\\\") VAL=\${VAL#\\\"}; VAL=\${VAL%\\\"} ;; \\'*\\') VAL=\${VAL#\\'}; VAL=\${VAL%\\'} ;; esac")
        appendLine("      export \"\$KEY=\$VAL\"")
        appendLine("    done < \"\$ef\"")
        appendLine("  done")
        appendLine("fi")
    }

    private suspend fun resolveAgy(session: SshSession): Triple<String, String, String> {
        val configured = RemoteShell.shQuote(entry.antigravityPath.trim())
        val script = buildString {
            append(envPrelude())
            appendLine("CFG=$configured")
            appendLine("case \"\$CFG\" in")
            appendLine("  \"~\") CFG=\"\$HOME\" ;;")
            appendLine("  \"~/\"*) CFG=\"\$HOME/\${CFG#~/}\" ;;")
            appendLine("esac")
            appendLine("BIN=\"\"")
            appendLine("if [ -n \"\$CFG\" ]; then")
            appendLine("  if [ -x \"\$CFG\" ] && [ ! -d \"\$CFG\" ]; then BIN=\"\$CFG\"")
            appendLine("  elif [ -x \"\$CFG/agy\" ]; then BIN=\"\$CFG/agy\"")
            appendLine("  elif [ -x \"\$CFG/bin/agy\" ]; then BIN=\"\$CFG/bin/agy\"")
            appendLine("  fi")
            appendLine("fi")
            appendLine("if [ -z \"\$BIN\" ] && command -v agy >/dev/null 2>&1; then BIN=\"\$(command -v agy)\"; fi")
            appendLine("if [ -z \"\$BIN\" ]; then")
            appendLine("  for c in \"\$HOME/.local/bin\" \"\$HOME/.agy/bin\" \"\$HOME/.gemini/antigravity-cli/bin\" \"/usr/local/bin\" \"/opt/homebrew/bin\"; do")
            appendLine("    if [ -x \"\$c/agy\" ]; then BIN=\"\$c/agy\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$BIN\" ]; then echo 'AGYAPP noagy'; exit 127; fi")
            appendLine("VER=\"\$(\"\$BIN\" --version 2>/dev/null | head -n 1)\"")
            appendLine("printf 'AGYAPP bin %s\\n' \"\$BIN\"")
            appendLine("printf 'AGYAPP version %s\\n' \"\$VER\"")
            appendLine("printf 'AGYAPP home %s\\n' \"\$HOME\"")
        }
        val res = session.run(script, 30_000)
        val lines = res.stdout.lineSequence().toList()
        val bin = lines.firstOrNull { it.startsWith("AGYAPP bin ") }?.removePrefix("AGYAPP bin ")?.trim().orEmpty()
        if (bin.isBlank()) {
            val detail = listOf(res.stdout, res.stderr).joinToString("\n").trim().takeLast(400)
            throw IllegalStateException("远端未找到 Antigravity CLI（agy）${if (detail.isNotBlank()) "：$detail" else ""}")
        }
        val version = lines.firstOrNull { it.startsWith("AGYAPP version ") }?.removePrefix("AGYAPP version ")?.trim().orEmpty()
        val home = lines.firstOrNull { it.startsWith("AGYAPP home ") }?.removePrefix("AGYAPP home ")?.trim().orEmpty()
        return Triple(bin, version, home)
    }
}

internal fun buildAntigravityPromptBlocks(
    text: String,
    attachments: List<RemoteAttachmentPayload>,
): JsonArray = buildJsonArray {
    val composedText = RemoteAttachmentHelper.composePromptText(text, attachments)
    if (composedText.isNotEmpty()) {
        add(
            buildJsonObject {
                put("type", "text")
                put("text", composedText)
            },
        )
    }
    for (att in attachments) {
        if (!att.isImage || att.bytes.isEmpty()) continue
        add(
            buildJsonObject {
                put("type", "image")
                put("mimeType", att.mediaType.ifBlank { "image/jpeg" })
                put("data", RemoteAttachmentHelper.encodeBase64(att.bytes))
            },
        )
    }
}
