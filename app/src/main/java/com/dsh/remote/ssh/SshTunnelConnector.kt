package com.dsh.remote.ssh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * SSH 连接器（对齐 dsh-Go `SshHostLink` 的连接编排，去掉 UI/重连状态机部分）：
 *
 *   connect → 解析 dsh → ensureRunning（复用/启动，端口 0）→ 等端口就绪
 *           → LocalForwarder 绑定本机临时端口 → 返回 (localPort, remotePort)
 *
 * 关键设计（均来自 dsh-Go 实测经验）：
 * 1. 网关照 `--host 127.0.0.1 --port 0 --no-open` 启动，端口由 OS 分配后从启动行读取——
 *    不猜端口、不撞别人的 3080；
 * 2. token 永远从「本次启动的 web.log 最后一行」取，日志每次启动清空，所以不会抓到旧进程的 token；
 * 3. 复用判断绑定 pid 的 start-time（`/proc/<pid>/stat` 第 22 字段），避免 pid 复用误判；
 * 4. 本机监听用自写 LocalForwarder，端口在 SSH 重连前后保持不变；
 * 5. 所有远端脚本走 `sh -lc`（登录 shell），非交互 PATH 缺 dsh 的问题由 _dshSearch 兜底。
 */
class SshTunnelConnector(
    private val sshHost: String,          // user@host:port
    private val dshPath: String = "",     // 显式路径，可空
    private val remotePortRequested: Int = 0, // 0 = 自动（推荐）；>0 表示接管已运行的实例
    private val password: String = "",
    private val keyName: String = "",
    private val launchCommand: String = RemoteDshBootstrap.DEFAULT_LAUNCH_COMMAND,
    private val workingDirectory: String? = null,
    private val forceRestart: Boolean = false,
    /** 接管已有实例：远端那个用别的命令启动的实例也照样复用，不报错、尽量不重启。 */
    private val adopt: Boolean = false,
    /**
     * 是否部署局域网分片桥接（默认关闭）。
     *
     * 桥接服务监听宿主机 0.0.0.0 并以明文 HTTP 转发 cookie，只应在完全可信的内网显式开启；
     * 关闭时全部流量走 SSH direct-tcpip 转发。
     */
    private val lanBridgeEnabled: Boolean = false,
) {
    private var shell: SshSession? = null
    private var forwarder: LocalForwarder? = null
    private var streamForwarder: LocalForwarder? = null
    private var endpoint: RemoteDshBootstrap.Endpoint? = null

    /** 最近一次操作的诊断信息（原文），供 UI 展示。 */
    @Volatile var lastFetchDebug: String = ""
        private set

    class SshTunnelException(message: String, val detail: String? = null) : Exception(message)

    private fun parse(): Triple<String, String, Int> {
        val at = sshHost.indexOf('@')
        val user = if (at >= 0) sshHost.substring(0, at) else System.getProperty("user.name") ?: "root"
        val rest = if (at >= 0) sshHost.substring(at + 1) else sshHost
        val colon = rest.lastIndexOf(':')
        return if (colon >= 0 && !rest.contains(']')) {
            Triple(user, rest.substring(0, colon), rest.substring(colon + 1).toIntOrNull() ?: 22)
        } else Triple(user, rest, 22)
    }

    private suspend fun open(): SshSession {
        val (user, host, port) = parse()
        return SshSession.connect(user, host, port, password, keyName)
    }

    /** 远端 dsh 定位；找不到返回 null。 */
    suspend fun probeRemoteDsh(): String? = withContext(Dispatchers.IO) {
        val s = open()
        try {
            s.resolveDsh(dshPath)
        } finally {
            s.disconnect()
        }
    }

    /** 是否接管了远端已存在的实例（此时没有 token 来源，只能复用其 cookie/日志）。 */
    @Volatile var attached: Boolean = false
        private set

    /** 局域网直连分片桥接端点（同局域网可达时启用，绕开 SSH/TCP 单连接 40KB 断流）。 */
    @Volatile var lanBridge: com.dsh.remote.net.LanBridgeEndpoint? = null
        private set

    private suspend fun setupLanBridge(s: SshSession, host: String, remotePort: Int, onLog: (String) -> Unit) {
        val prev = lanBridge
        if (prev != null && prev.targetPort == remotePort &&
            com.dsh.remote.net.LanMuxSocket.isReachable(prev.baseUrl)
        ) {
            return
        }
        val res = runCatching {
            s.run(com.dsh.remote.net.LanMuxSocket.ensureServerScript(), 10_000)
        }.onFailure {
            android.util.Log.w("DshLan", "ensureServerScript failed: ${it.message}")
        }.getOrNull() ?: return
        val line = res.stdout.lineSequence().firstOrNull { it.startsWith("LAN_BRIDGE=") } ?: run {
            android.util.Log.w("DshLan", "ensureServerScript no LAN_BRIDGE line: rc=${res.exitCode} out=${res.stdout.take(120)} err=${res.stderr.take(120)}")
            return
        }
        val payload = line.removePrefix("LAN_BRIDGE=").trim()
        val idx = payload.indexOf(':')
        if (idx <= 0) {
            lanBridge = null
            return
        }
        val port = payload.substring(0, idx).toIntOrNull() ?: return
        val token = payload.substring(idx + 1).trim()
        if (port <= 0 || token.isEmpty()) return
        val baseUrl = "http://$host:$port"
        if (com.dsh.remote.net.LanMuxSocket.isReachable(baseUrl)) {
            lanBridge = com.dsh.remote.net.LanBridgeEndpoint(baseUrl, token, remotePort)
            onLog("lan bridge ready: $baseUrl -> 127.0.0.1:$remotePort")
            android.util.Log.i("DshLan", "lan bridge ready: $baseUrl -> 127.0.0.1:$remotePort")
        } else {
            lanBridge = null
            android.util.Log.i("DshLan", "lan bridge $baseUrl not directly reachable, using ssh forwarder")
        }
    }

    /**
     * 组装远端启动命令。
     *
     * 关键：只要用默认命令，就**必须**把探测到的绝对路径写进去。
     * 远端登录 shell 的 PATH 经常没有 dsh——macOS 上 dsh 只存在于 .app 包内，
     * `~/.local/bin` 等目录里也没有；此时裸 `dsh web` 会 exit 127（nodsh）。
     * 旧实现只在路径以 `/usr/` 开头时才用绝对路径，导致 macOS 必然失败。
     */
    private fun resolveLaunchCommand(resolved: String): String =
        if (launchCommand.trim() == RemoteDshBootstrap.DEFAULT_LAUNCH_COMMAND) {
            "${RemoteShell.shQuote(resolved)} web"
        } else launchCommand

    /**
     * 建立连接：解析 dsh → 复用或启动网关 → 绑定本地转发。
     * @return (本地端口, 远端端口)
     */
    suspend fun establishTunnel(onLog: (String) -> Unit = {}): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val (_, host, _) = parse()
        val s = open()
        shell = s

        val resolved = s.resolveDsh(dshPath)
            ?: throw SshTunnelException(
                "远端未找到 dsh 可执行文件",
                "试试在远端 npm install -g @deepseek-ai/dsh，或在连接里手填 dsh 路径"
            )
        onLog("dsh resolved: $resolved")

        val ep = if (remotePortRequested > 0) {
            // 接管已有实例：端口固定。该实例的 token 只存在于它自己的启动日志里，
            // 我们无法凭空取得 —— 标记 attached，让上层给出可操作的诊断。
            attached = true
            onLog("attach mode: 127.0.0.1:$remotePortRequested")
            RemoteDshBootstrap.Endpoint(remotePortRequested, token = "")
        } else {
            attached = false
            try {
                RemoteDshBootstrap(
                    shell = s,
                    launchCommand = resolveLaunchCommand(resolved),
                    workingDirectory = workingDirectory,
                ).ensureRunning(forceRestart, adopt) { onLog(it) }
            } catch (e: RemoteDshBootstrap.BootstrapException) {
                throw SshTunnelException(e.message ?: "远端网关启动失败", e.detail)
            }
        }
        endpoint = ep
        onLog(if (ep.reused) "reusing existing gateway on ${ep.authority}" else "gateway started on ${ep.authority}")
        lastFetchDebug = "target=${ep.authority} tokenLen=${ep.token.length}"

        // 本地转发：监听器随 connector 存活，opener 每次读取当前 shell + 当前 endpoint
        // （SSH 重连后 endpoint 会更新，地址与端口跟随新实例，但本地监听端口保持不变）
        suspectDead = false
        val fwd = forwarder ?: LocalForwarder.bind(
            onChannelError = { err ->
                // direct-tcpip 打开失败（常见于退后台后 SSH 半开/远端网关进程重启），标记会话需探测重建
                android.util.Log.w("DshSsh", "direct-tcpip channel error: ${err.message}")
                suspectDead = true
            }
        ) {
            val active = endpoint ?: ep
            LocalForwarder.Target(
                session = shell ?: throw IllegalStateException("ssh closed"),
                host = active.host,
                port = active.port,
            )
        }
        forwarder = fwd
        // 第二条直通：BotScreen Python 网关（6200）。虚拟屏 WS 流走这条，绕开 DSH web(3080)
        // —— 3080 的 upgrade 分派会截断 /botmode/api/screen/ws，浏览器本就是直连网关。
        val sfwd = streamForwarder ?: LocalForwarder.bind(
            onChannelError = { err ->
                android.util.Log.w("DshSsh", "stream channel error: ${err.message}")
                suspectDead = true
            }
        ) {
            LocalForwarder.Target(
                session = shell ?: throw IllegalStateException("ssh closed"),
                host = "127.0.0.1",
                port = BOTSCREEN_GATEWAY_PORT,
            )
        }
        streamForwarder = sfwd
        onLog("stream tunnel up: 127.0.0.1:${sfwd.port} -> 127.0.0.1:$BOTSCREEN_GATEWAY_PORT")
        if (lanBridgeEnabled) setupLanBridge(s, host, ep.port, onLog)
        onLog("tunnel up: 127.0.0.1:${fwd.port} -> ${ep.authority} (via ssh $host)")
        fwd.port to ep.port
    }

    /**
     * 启动行里的 token（进程生命周期有效）。attach 模式下从远端实例日志里找。
     *
     * 修复：原来的 grep 正则 `...[?&]token=` 只匹配到 "token=" 就停，
     * 输出 `http://...?token=`（无值），导致 tokenOf() 永远拿到空串 → (none)。
     * 现在直接抓到完整 token 值（base64url 字符），并兼容 & 后续参数。
     */
    suspend fun fetchLaunchToken(remotePort: Int): String? = withContext(Dispatchers.IO) {
        // 正常启动路径：endpoint 在 establishTunnel 时已从「dsh web:」启动行解析出完整 token。
        endpoint?.token?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val s = shell ?: run {
            lastFetchDebug = "no ssh session"
            return@withContext null
        }
        // attach 模式或 endpoint 无 token：从远端日志里抓完整 URL（含 token 值）。
        // 优先读我们托管实例的 web.log（每次启动清空，最后一行必属当前进程），再退回用户日志。
        val script = buildString {
            append("for f in \"\$HOME/logs/dsh-web.log\" \"\$HOME/.dsh/logs/dsh-web.log\" \"\$HOME/.dsh-app-remote/web.log\" \"\$HOME/dsh-web.log\"; do ")
            append("[ -f \"\$f\" ] || continue; ")
            append("L=\$(grep -aoE 'https?://[^[:space:]]*:$remotePort/[?&]token=[A-Za-z0-9_-]+' \"\$f\" 2>/dev/null | tail -1); ")
            append("[ -n \"\$L\" ] && { printf '%s\\n' \"\$L\"; break; }; ")
            append("done; ")
            append("if [ -z \"\$L\" ]; then ")
            append("for f in \"\$HOME/logs/dsh-web.log\" \"\$HOME/.dsh/logs/dsh-web.log\" \"\$HOME/.dsh-app-remote/web.log\" \"\$HOME/dsh-web.log\"; do ")
            append("[ -f \"\$f\" ] || continue; ")
            append("L=\$(grep -aoE 'https?://[^[:space:]]*[?&]token=[A-Za-z0-9_-]+' \"\$f\" 2>/dev/null | tail -1); ")
            append("[ -n \"\$L\" ] && { printf '%s\\n' \"\$L\"; break; }; ")
            append("done; ")
            append("fi")
        }
        val r = s.run(script, 15_000)
        val line = r.stdout.lineSequence().lastOrNull { it.contains("token=") }
        lastFetchDebug = when {
            line != null -> "scanned logs: ${RemoteShell.redactTokens(line)}"
            attached ->
                "接管模式端口 $remotePort：该实例不是本 App 启动的，拿不到它的启动 token。" +
                    "把「远端端口」改成 0，让 App 自己在远端拉起网关"
            else -> "scanned logs: (none)（$remotePort 上没有找到 dsh web 启动行）"
        }
        line?.let { RemoteShell.tokenOf(it) }
    }

    fun localPort(): Int? = forwarder?.port

    /**
     * SSH 会话与端点是否都还在：WS 断线时据此判断是否需要重建隧道。
     * 纯 WebSocket 断开时 SSH 往往仍有效：此时应沿用现有 cookie，
     * 不要重新兑换 token（会挥霍凭证并可能造成重连死循环）。
     * 但若 LocalForwarder 已观测到 direct-tcpip 打开失败（suspectDead），则视为失效以触发重连。
     */
    fun isAlive(): Boolean = !suspectDead && endpoint != null && shell?.isAlive() == true

    /** 标记当前隧道可疑（例如上层连续收到连接重置或 401/403），下次 ensureAlive 将做真实探活或重连。 */
    fun markSuspectDead() {
        suspectDead = true
    }

    @Volatile private var suspectDead = false
    private val restoreMutex = Mutex()

    /** 本地转发端口（跨 SSH 重连保持不变）。 */
    fun boundLocalPort(): Int = forwarder?.port ?: 0

    /**
     * 链路自愈：SSH 会话在后台被系统回收 / 网络切换后会失效，旧 cookie 也随之作废。
     * 检测会话存活，失效则重新建隧道并刷新 endpoint（端口/token），forwarder 端口不变。
     * 使用 Mutex 保证并发重连请求排队等待同一次恢复结果，而非误判已恢复直接放行。
     * @return true = 链路可用（原本就活着或已恢复）
     */
    suspend fun ensureAlive(onLog: (String) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        if (isAlive()) return@withContext true
        restoreMutex.withLock {
            if (isAlive()) return@withContext true
            // 若仅是 suspectDead 但 jsch session 表面还连着，先用快速 probe 验证是否真的活着且远端网关端口还在
            val existingShell = shell
            val existingEp = endpoint
            if (existingShell != null && existingShell.isAlive() && existingEp != null) {
                val portOk = runCatching { existingShell.probeLocalPort(existingEp.port, existingEp.host) }.getOrDefault(false)
                if (portOk) {
                    suspectDead = false
                    return@withContext true
                }
            }
            try {
                onLog("SSH 会话或远端端口失效，正在重连…")
                // 先斩断所有挂在死会话上的半开连接，让阻塞中的请求立刻唤醒重来
                forwarder?.dropConnections()
                runCatching { shell?.disconnect() }
                shell = null
                val s = open()
                shell = s
                val (_, host, _) = parse()
                val ep = if (remotePortRequested > 0) {
                    attached = true
                    RemoteDshBootstrap.Endpoint(remotePortRequested, token = "")
                } else {
                    attached = false
                    val resolved = s.resolveDsh(dshPath)
                        ?: throw SshTunnelException("远端未找到 dsh 可执行文件")
                    RemoteDshBootstrap(
                        shell = s,
                        launchCommand = resolveLaunchCommand(resolved),
                        workingDirectory = workingDirectory,
                    ).ensureRunning(false, adopt) { onLog(it) }
                }
                endpoint = ep
                suspectDead = false
                lastFetchDebug = "restored port=${ep.port} tokenLen=${ep.token.length}"
                // forwarder 的 opener 闭包会重新读取 shell/endpoint，无需重建监听
                val fwd = forwarder ?: LocalForwarder.bind(
                    onChannelError = { err ->
                        android.util.Log.w("DshSsh", "direct-tcpip channel error: ${err.message}")
                        suspectDead = true
                    }
                ) {
                    val active = endpoint ?: ep
                    LocalForwarder.Target(
                        session = shell ?: throw IllegalStateException("ssh closed"),
                        host = active.host,
                        port = active.port,
                    )
                }
                forwarder = fwd
                if (lanBridgeEnabled) setupLanBridge(s, host, ep.port, onLog)
                onLog("SSH 重连完成: 127.0.0.1:${fwd.port} -> ${ep.authority}")
                true
            } catch (e: Exception) {
                suspectDead = true
                lastFetchDebug = "ensureAlive failed: ${e.message}"
                onLog("SSH 重连失败: ${e.message}")
                false
            }
        }
    }

    /** 取当前网关 host（支持远端非 127.0.0.1 监听地址，如 10.0.0.140）。 */
    fun currentRemoteHost(): String = endpoint?.host?.ifBlank { "127.0.0.1" } ?: "127.0.0.1"

    /** 取当前网关端口（重连后可能变化）；优先用 endpoint，其次请求端口。 */
    fun currentRemotePort(): Int = endpoint?.port ?: remotePortRequested

    /** 取当前网关 authority（`<host>:<port>`，用于 HTTP Host 头与 cookie 绑定）。 */
    fun currentAuthority(): String = "${currentRemoteHost()}:${currentRemotePort()}"

    private fun pluginPrelude(dshResolved: String?): String = buildString {
        append("export PATH=\"")
        dshResolved?.let { append(it.substringBeforeLast('/', "")).append(':') }
        append("/opt/homebrew/bin:/usr/local/bin:\$HOME/.local/bin:\$PATH\"\n")
        append("DSH_BIN=")
        append(if (dshResolved != null) RemoteShell.shQuote(dshResolved) else "dsh")
        append('\n')
        appendLine(
            """
            find_profile() {
              P=${'$'}(ps -eo args= 2>/dev/null | grep -E 'dsh.*web' | grep -v grep | sed -n 's/.*--profile \([^ ]*\).*/\1/p' | head -n 1)
              if [ -n "${'$'}P" ] && [ "${'$'}P" != "desktop" ]; then
                printf '%s' "${'$'}P"
                return 0
              fi
              for name in web remote; do
                if [ -d "${'$'}HOME/.dsh/profiles/${'$'}name" ] || [ -d "${'$'}HOME/dsh-remote-home/profiles/${'$'}name" ]; then
                  printf '%s' "${'$'}name"
                  return 0
                fi
              done
              printf '%s' "web"
            }
            DSH_PROFILE=${'$'}(find_profile)
            find_pdir() {
              for d in "${'$'}HOME/.dsh/profiles/${'$'}DSH_PROFILE" "${'$'}HOME/.dsh/profiles/web" "${'$'}HOME/.dsh/profiles/remote" "${'$'}HOME/dsh-remote-home/profiles/remote" "${'$'}HOME/.dsh/plugins" "${'$'}HOME/.dsh-app-remote/plugins"; do
                if [ -f "${'$'}d/package.json" ] || [ -f "${'$'}d/cordis.patch.yml" ]; then
                  printf '%s' "${'$'}d"
                  return 0
                fi
              done
              printf '%s' "${'$'}HOME/.dsh-app-remote/plugins"
            }
            """.trimIndent()
        )
    }

    /** 通过 SSH 列出远端已安装的第三方插件（直接解析 profile 目录 `package.json`，避免启动 Node CLI 耗时）。 */
    suspend fun listUserPlugins(): List<com.dsh.remote.gateway.LiveSession.UserPluginItem> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext emptyList()
        val s = shell ?: return@withContext emptyList()
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                PDIR=${'$'}(find_pdir)
                [ -d "${'$'}PDIR" ] || { printf '[]'; exit 0; }
                command -v node >/dev/null 2>&1 || { printf '[]'; exit 0; }
                node -e '
                  const fs = require("fs");
                  const path = require("path");
                  const pdir = process.argv[1];
                  const pkgFile = path.join(pdir, "package.json");
                  if (!fs.existsSync(pkgFile)) { console.log("[]"); process.exit(0); }
                  const pkg = JSON.parse(fs.readFileSync(pkgFile, "utf8"));
                  const deps = Object.assign({}, pkg.dependencies || {}, pkg.optionalDependencies || {});
                  const profileBundles = (pkg.dsh && pkg.dsh.profile && pkg.dsh.profile.bundles) || {};
                  const disFile = path.join(pdir, ".dsh-plugins-disabled.json");
                  let disabled = {};
                  try { disabled = JSON.parse(fs.readFileSync(disFile, "utf8")); } catch {}
                  const names = Array.from(new Set([...Object.keys(deps), ...Object.keys(profileBundles)]));
                  const pickZh = (v) => {
                    if (!v) return "";
                    if (typeof v === "string") return v;
                    if (typeof v === "object") return v["zh-CN"] || v["zh"] || v["en"] || Object.values(v)[0] || "";
                    return "";
                  };
                  const out = names.filter((name) => !name.startsWith("@deepseek-ai/")).map((name) => {
                    let ver = String(deps[name] || "");
                    let desc = "";
                    let title = name;
                    try {
                      const mp = JSON.parse(fs.readFileSync(path.join(pdir, "node_modules", name, "package.json"), "utf8"));
                      if (mp.version) ver = String(mp.version);
                      if (mp.description) desc = String(mp.description);
                      const meta = mp.dsh && mp.dsh.bundle && mp.dsh.bundle.meta;
                      if (meta) {
                        const t = pickZh(meta.title);
                        const d = pickZh(meta.description);
                        if (t) title = String(t);
                        if (d) desc = String(d);
                      }
                    } catch {}
                    const pb = profileBundles[name];
                    const enabled = (pb && typeof pb === "object" && typeof pb.enabled === "boolean")
                      ? pb.enabled
                      : !disabled[name];
                    return { id: name, name: title, version: ver, description: desc, enabled, source: "ssh" };
                  });
                  console.log(JSON.stringify(out));
                ' "${'$'}PDIR"
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 10_000) }.getOrNull() ?: return@withContext emptyList()
        android.util.Log.i("DshDebug", "ssh listUserPlugins rc=${res.exitCode} out=${res.stdout.take(400)} err=${res.stderr.take(200)}")
        val line = res.stdout.trim().lineSequence().lastOrNull {
            val t = it.trimStart()
            t.startsWith("[") || t.startsWith("{")
        } ?: return@withContext emptyList()
        runCatching {
            val parsed = kotlinx.serialization.json.Json.parseToJsonElement(line)
            val arr = when (parsed) {
                is kotlinx.serialization.json.JsonArray -> parsed
                is kotlinx.serialization.json.JsonObject ->
                    (parsed["plugins"] ?: parsed["entries"] ?: parsed["items"]) as? kotlinx.serialization.json.JsonArray
                else -> null
            } ?: return@runCatching emptyList()
            arr.mapNotNull { el ->
                val o = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (o["packageName"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: return@mapNotNull null
                val name = (o["displayName"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (o["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: id
                val version = (o["version"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
                val desc = (o["description"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
                val enabled = (o["enabled"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "false"
                val source = (o["source"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "ssh"
                com.dsh.remote.gateway.LiveSession.UserPluginItem(id, name, version, desc, enabled, source)
            }
        }.getOrDefault(emptyList())
    }

    /** 通过 SSH 下载并安装第三方插件（优先 `dsh plugin add`，回退到 `npm install --prefix`）。 */
    suspend fun installUserPlugin(packageSpec: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext Result.failure(IllegalStateException("SSH 连接不可用"))
        val s = shell ?: return@withContext Result.failure(IllegalStateException("SSH 会话未就绪"))
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
        val quotedSpec = RemoteShell.shQuote(packageSpec.trim())
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                if command -v "${'$'}DSH_BIN" >/dev/null 2>&1; then
                  if "${'$'}DSH_BIN" --profile "${'$'}DSH_PROFILE" plugin add $quotedSpec; then
                    exit 0
                  fi
                fi
                command -v npm >/dev/null 2>&1 || { echo "宿主机未找到 npm 命令" >&2; exit 127; }
                PDIR=${'$'}(find_pdir)
                mkdir -p "${'$'}PDIR"
                if [ ! -f "${'$'}PDIR/package.json" ]; then
                  printf '{"name":"dsh-user-plugins","private":true,"dependencies":{}}\n' > "${'$'}PDIR/package.json"
                fi
                npm install --prefix "${'$'}PDIR" --save --no-audit --no-fund $quotedSpec
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 120_000) }.getOrElse { return@withContext Result.failure(it) }
        android.util.Log.i("DshDebug", "ssh installUserPlugin rc=${res.exitCode} out=${res.stdout.take(300)} err=${res.stderr.take(300)}")
        if (res.exitCode == 0) Result.success(Unit)
        else {
            val err = res.stderr.trim().ifBlank { res.stdout.trim() }.ifBlank { "退出码 ${res.exitCode}" }
            Result.failure(IllegalStateException(err.lines().lastOrNull()?.take(180) ?: err))
        }
    }

    /** 通过 SSH 删除（卸载）第三方插件（优先 `dsh plugin remove`，回退到 `npm uninstall --prefix`）。 */
    suspend fun uninstallUserPlugin(pluginId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext Result.failure(IllegalStateException("SSH 连接不可用"))
        val s = shell ?: return@withContext Result.failure(IllegalStateException("SSH 会话未就绪"))
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
        val quotedId = RemoteShell.shQuote(pluginId.trim())
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                if command -v "${'$'}DSH_BIN" >/dev/null 2>&1; then
                  if "${'$'}DSH_BIN" --profile "${'$'}DSH_PROFILE" plugin remove $quotedId; then
                    exit 0
                  fi
                fi
                command -v npm >/dev/null 2>&1 || { echo "宿主机未找到 npm 命令" >&2; exit 127; }
                PDIR=${'$'}(find_pdir)
                npm uninstall --prefix "${'$'}PDIR" $quotedId
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 60_000) }.getOrElse { return@withContext Result.failure(it) }
        if (res.exitCode == 0) Result.success(Unit)
        else {
            val err = res.stderr.trim().ifBlank { res.stdout.trim() }.ifBlank { "退出码 ${res.exitCode}" }
            Result.failure(IllegalStateException(err.lines().lastOrNull()?.take(180) ?: err))
        }
    }

    /** 通过 SSH 启停用第三方插件（直接更新 profile `package.json` 的 `dsh.profile.bundles[id].enabled`）。 */
    suspend fun setUserPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext Result.failure(IllegalStateException("SSH 连接不可用"))
        val s = shell ?: return@withContext Result.failure(IllegalStateException("SSH 会话未就绪"))
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
        val quotedId = RemoteShell.shQuote(pluginId.trim())
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                PDIR=${'$'}(find_pdir)
                command -v node >/dev/null 2>&1 || { echo "宿主机未找到 node" >&2; exit 127; }
                node -e '
                  const fs = require("fs");
                  const path = require("path");
                  const pdir = process.argv[1];
                  const id = process.argv[2];
                  const en = process.argv[3] === "true";
                  const pkgFile = path.join(pdir, "package.json");
                  if (fs.existsSync(pkgFile)) {
                    const pkg = JSON.parse(fs.readFileSync(pkgFile, "utf8"));
                    pkg.dsh = pkg.dsh || {};
                    pkg.dsh.profile = pkg.dsh.profile || {};
                    pkg.dsh.profile.bundles = pkg.dsh.profile.bundles || {};
                    pkg.dsh.profile.bundles[id] = Object.assign({}, pkg.dsh.profile.bundles[id] || {}, { enabled: en });
                    fs.writeFileSync(pkgFile, JSON.stringify(pkg, null, 2) + "\n");
                  }
                  const disFile = path.join(pdir, ".dsh-plugins-disabled.json");
                  let disabled = {};
                  try { disabled = JSON.parse(fs.readFileSync(disFile, "utf8")); } catch {}
                  if (en) delete disabled[id]; else disabled[id] = true;
                  fs.writeFileSync(disFile, JSON.stringify(disabled, null, 2));
                ' "${'$'}PDIR" $quotedId ${if (enabled) "true" else "false"}
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 15_000) }.getOrElse { return@withContext Result.failure(it) }
        if (res.exitCode == 0) Result.success(Unit)
        else Result.failure(IllegalStateException(res.stderr.trim().ifBlank { "切换失败" }))
    }

    /** 探测远端已安装的 `@deepseek-ai/dsh` 暴露的 `account/...` RPC 方法名。 */
    suspend fun discoverAccountEndpoints(): List<String> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext emptyList()
        val s = shell ?: return@withContext emptyList()
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull() ?: return@withContext emptyList()
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                command -v node >/dev/null 2>&1 || exit 0
                node -e '
                  const fs = require("fs");
                  const path = require("path");
                  let bin = process.argv[1];
                  try { bin = fs.realpathSync(bin); } catch {}
                  let dir = path.dirname(bin);
                  for (let i = 0; i < 6; i++) {
                    const nm = path.join(dir, "node_modules", "@deepseek-ai");
                    if (fs.existsSync(nm)) {
                      const hits = new Set();
                      const walk = (d, depth) => {
                        if (depth > 4) return;
                        for (const ent of fs.readdirSync(d, { withFileTypes: true })) {
                          const p = path.join(d, ent.name);
                          if (ent.isDirectory()) walk(p, depth + 1);
                          else if (ent.name.endsWith(".js")) {
                            try {
                              const txt = fs.readFileSync(p, "utf8");
                              const m = txt.match(/["\x27](account\/[a-zA-Z0-9_-]+)["\x27]/g);
                              if (m) m.forEach((x) => hits.add(x.slice(1, -1)));
                            } catch {}
                          }
                        }
                      };
                      walk(nm, 0);
                      console.log(JSON.stringify(Array.from(hits)));
                      process.exit(0);
                    }
                    dir = path.dirname(dir);
                  }
                  console.log("[]");
                ' "${'$'}DSH_BIN"
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 10_000) }.getOrNull() ?: return@withContext emptyList()
        val line = res.stdout.trim().lineSequence().lastOrNull { it.trimStart().startsWith("[") } ?: return@withContext emptyList()
        runCatching {
            val arr = kotlinx.serialization.json.Json.parseToJsonElement(line) as? kotlinx.serialization.json.JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        }.getOrDefault(emptyList())
    }

    /** 当 `dsh web` 未暴露登录 RPC 时，通过 SSH 启动远端 `dsh login` 并抓取授权 URL。 */
    suspend fun startAccountLoginCli(): Result<String> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext Result.failure(IllegalStateException("SSH 连接不可用"))
        val s = shell ?: return@withContext Result.failure(IllegalStateException("SSH 会话未就绪"))
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("远端未找到 dsh 可执行文件"))
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                LOG="${'$'}HOME/.dsh-app-remote/login.log"
                mkdir -p "${'$'}HOME/.dsh-app-remote"
                : > "${'$'}LOG"
                if "${'$'}DSH_BIN" account --help >/dev/null 2>&1; then
                  nohup "${'$'}DSH_BIN" account login --no-open >"${'$'}LOG" 2>&1 </dev/null &
                elif "${'$'}DSH_BIN" login --help >/dev/null 2>&1; then
                  nohup "${'$'}DSH_BIN" login --no-open >"${'$'}LOG" 2>&1 </dev/null &
                else
                  echo "NO_CLI_LOGIN" >&2
                  exit 2
                fi
                i=0
                while [ "${'$'}i" -lt 30 ]; do
                  U=${'$'}(grep -oE 'https://[^[:space:]]+' "${'$'}LOG" 2>/dev/null | head -n 1)
                  if [ -n "${'$'}U" ]; then
                    printf '%s\n' "${'$'}U"
                    exit 0
                  fi
                  sleep 0.5
                  i=${'$'}((i + 1))
                done
                cat "${'$'}LOG" >&2
                exit 1
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 25_000) }.getOrElse { return@withContext Result.failure(it) }
        val url = res.stdout.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("https://") }
        if (!url.isNullOrBlank()) Result.success(url)
        else {
            val detail = res.stderr.trim().ifBlank { res.stdout.trim() }.ifBlank { "未获取到授权链接" }
            Result.failure(IllegalStateException(detail.lines().lastOrNull()?.take(180) ?: detail))
        }
    }

    /** 通过 SSH 执行远端退出 DeepSeek 登录命令。 */
    suspend fun signOutAccountCli(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureAlive()) return@withContext Result.failure(IllegalStateException("SSH 连接不可用"))
        val s = shell ?: return@withContext Result.failure(IllegalStateException("SSH 会话未就绪"))
        val dsh = runCatching { s.resolveDsh(dshPath) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("远端未找到 dsh 可执行文件"))
        val script = buildString {
            append(pluginPrelude(dsh))
            append(
                """
                if "${'$'}DSH_BIN" account --help >/dev/null 2>&1; then
                  "${'$'}DSH_BIN" account logout
                  exit ${'$'}?
                elif "${'$'}DSH_BIN" logout --help >/dev/null 2>&1; then
                  "${'$'}DSH_BIN" logout
                  exit ${'$'}?
                fi
                exit 2
                """.trimIndent()
            )
        }
        val res = runCatching { s.run(script, 15_000) }.getOrElse { return@withContext Result.failure(it) }
        if (res.exitCode == 0) Result.success(Unit)
        else Result.failure(IllegalStateException(res.stderr.trim().ifBlank { "退出登录失败" }))
    }

    /** 在远端 SSH 主机执行轻量脚本并返回标准输出（用于桌面版 DSH 缺少 `directoryPicker/list` 时的目录浏览与建目录）。 */
    suspend fun runHostScript(script: String, timeoutMs: Long = 15_000): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = shell?.takeIf { it.isAlive() }
                ?: run {
                    ensureAlive()
                    shell?.takeIf { it.isAlive() }
                }
                ?: throw IllegalStateException("SSH 通道未就绪")
            val res = s.run(script, timeoutMs)
            if (res.exitCode != 0 && res.stdout.isBlank()) {
                throw IllegalStateException(res.stderr.trim().ifBlank { "远端命令执行失败 (exit=${res.exitCode})" })
            }
            res.stdout
        }
    }

    fun close() {
        streamForwarder?.close()
        streamForwarder = null
        forwarder?.close()
        forwarder = null
        shell?.disconnect()
        shell = null
        endpoint = null
    }

    /** 虚拟屏流直通端口（→ 远端 BotScreen 网关 6200）；隧道未建立时为 null。 */
    fun streamPort(): Int? = streamForwarder?.port

    private companion object {
        /** 我们托管的实例日志（与 RemoteDshBootstrap.STATE_DIR 对应） */
        const val STATE_DIR_LOG = "\$HOME/.dsh-app-remote/web.log"

        /** BotScreen Python 网关默认端口（虚拟屏 WS 直通目标，绕开 DSH web 3080）。 */
        const val BOTSCREEN_GATEWAY_PORT = 6200
    }
}
