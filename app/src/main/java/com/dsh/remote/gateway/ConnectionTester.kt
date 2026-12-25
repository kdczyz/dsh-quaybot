package com.dsh.remote.gateway

import android.content.Context
import com.dsh.remote.antigravity.AntigravityAcpClient
import com.dsh.remote.antigravity.AntigravityConnectClient
import com.dsh.remote.antigravity.AntigravityLanguageServerNotFoundException
import com.dsh.remote.codex.CodexClient
import com.dsh.remote.hermes.HermesClient
import com.dsh.remote.localdsh.LocalDshEnvironment
import com.dsh.remote.localdsh.LocalDshPaths
import com.dsh.remote.localdsh.LocalDshRuntime
import com.dsh.remote.net.E2eSession
import com.dsh.remote.net.GatewayHttpClient
import com.dsh.remote.net.GatewayWebSocket
import com.dsh.remote.net.MemoryCookieJar
import com.dsh.remote.ssh.RemoteDshBootstrap
import android.util.Log
import com.dsh.remote.ssh.SshTunnelConnector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 分层 Test（学 Hermes：Test checks HTTP and WebSocket legs；逐腿呈现）。
 * SSH: SSH 探活 → dsh 解析 → 网关(复用/新启动) → 本地隧道 → token→cookie → WS 腿
 * Gateway: HTTP 腿 → token→cookie → WS 腿
 *
 * 对齐 dsh-Go 的验证语义：
 * - cookie 兑换以「响应带回 dsh-auth-* cookie」为准（303 是正常路径）；
 * - WS 腿用同一个 cookieJar + Host 头，验证 /api/remote.mux 升级。
 */
class ConnectionTester {

    sealed class Leg {
        abstract val name: String
        abstract val ok: Boolean
        abstract val detail: String
        data class Step(override val name: String, override val ok: Boolean, override val detail: String) : Leg()
    }

    data class TestReport(val legs: List<Leg>, val success: Boolean) {
        val summary: String get() = if (success) "全部通过" else "未通过（见分腿结果）"
    }

    private val _lastReport = MutableStateFlow<TestReport?>(null)
    val lastReport: StateFlow<TestReport?> = _lastReport

    suspend fun testSsh(entry: GatewayEntry): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val connector = SshTunnelConnector(
            sshHost = entry.sshHost,
            dshPath = entry.dshPath,
            remotePortRequested = entry.remotePort,
            password = entry.password,
            keyName = entry.keyName,
            adopt = entry.adopt,
        )
        try {
            // Leg 1+2: SSH 会话 + dsh 解析（connector 内部一条会话完成）
            val logs = mutableListOf<String>()
            val (localPort, remotePort) = connector.establishTunnel { logs += it }
            legs += Leg.Step("SSH 探活", true, entry.sshHost)
            logs.firstOrNull { it.startsWith("dsh resolved") }?.let {
                legs += Leg.Step("远端 dsh 解析", true, it.removePrefix("dsh resolved: "))
            }
            val reused = logs.any { it.contains("reusing existing gateway") }
            legs += Leg.Step(
                "网关进程", true,
                when {
                    // 接管模式：端口是用户手填的，那个实例不是本 App 启动的，
                    // 它的启动 token 我们拿不到 —— 必须如实说明，否则下一步必然失败。
                    connector.attached ->
                        "接管已有实例（端口 $remotePort，非本 App 启动 → 无 token 来源）"
                    reused -> "复用远端实例（端口 $remotePort）"
                    else -> "新启动（本次 Test 在远端拉起了网关，端口 $remotePort）"
                }
            )
            val remoteAuthority = connector.currentAuthority()
            legs += Leg.Step("本地隧道", true, "127.0.0.1:$localPort → 远端 $remoteAuthority")

            // Leg 4: token → cookie（Host 头必须匹配远端 authority）
            val token = connector.fetchLaunchToken(remotePort)
            val cookieJar = MemoryCookieJar()
            val hostHeader = remoteAuthority
            val http = GatewayHttpClient(cookieJar, hostHeader = hostHeader)
            val localUrl = "http://127.0.0.1:$localPort"
            val exchanged = token != null && http.exchangeTokenForCookie(localUrl, token, hostHeader)
            legs += Leg.Step(
                "launch token → cookie", exchanged,
                when {
                    exchanged -> "已兑换 dsh-auth cookie"
                    token == null -> "未取到 token（${connector.lastFetchDebug}）"
                    else -> "token 被拒（401 = token 过期/属于其他进程）"
                }
            )
            if (!exchanged) {
                connector.close()
                return@withContext TestReport(legs, false).also { _lastReport.value = it }
            }

            // Leg 5: WS 腿 —— 共享同一 cookieJar 与 Host 头（此前 bug：新建空 jar 必 401）
                        val wsOk = try {
                probeWs(http, cookieJar, "ws://127.0.0.1:$localPort/api/remote.mux", hostHeader)
            } catch (e: Throwable) {
                android.util.Log.e("DshTest", "probeWs threw", e)
                false
            }
            legs += Leg.Step(
                "WebSocket 腿", wsOk,
                if (wsOk) "/api/remote.mux 升级成功" else "升级失败（cookie 未带上或 fence 拒绝）"
            )
            connector.close()
            TestReport(legs, legs.all { it.ok }).also { _lastReport.value = it }
        } catch (e: Exception) {
            legs += Leg.Step("异常", false, listOfNotNull(e.message, (e as? SshTunnelConnector.SshTunnelException)?.detail).joinToString(" | ").ifEmpty { e.javaClass.simpleName })
            connector.close()
            TestReport(legs, false).also { _lastReport.value = it }
        }
    }

    /** Codex 桌面/远程诊断：支持 QuayRemote 网关 4 腿诊断与 SSH 5 腿诊断。 */
    suspend fun testCodex(
        entry: GatewayEntry,
        gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
    ): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val isGw = entry.isGatewayRemoteTransport()
        val client = CodexClient(entry, object : CodexClient.Listener {
            override fun onNotification(method: String, params: JsonObject) {}
            override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {}
            override fun onDisconnected(reason: String) {}
        }, gatewayProviderFactory)
        var lastProgress = CodexClient.ConnectProgress()
        try {
            val info = client.connect { p -> lastProgress = p }
            if (isGw) {
                legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail.ifBlank { info.transportMode.label })
                legs += Leg.Step("2. 宿主机 Codex 能力探测", true, lastProgress.daemonDetail.ifBlank { info.codexBin })
                legs += Leg.Step("3. E2EE WebSocket 隧道", true, "/__dsh/ws → /__agent/codex/rpc 已建立")
                val models = runCatching { client.listModels() }.getOrDefault(emptyList())
                val threads = runCatching { client.listThreads(includeArchived = false) }.getOrDefault(emptyList())
                legs += Leg.Step("4. JSON-RPC 握手与目录", true, "${info.userAgent.ifBlank { "initialize 成功" }} · ${models.size} 模型 / ${threads.size} 会话")
            } else {
                legs += Leg.Step("1. SSH 认证", true, entry.sshHost)
                legs += Leg.Step("2. 远端 Codex 定位", true, "${info.codexBin} (${info.version.ifBlank { "已就绪" }})")
                legs += Leg.Step("3. 桌面共享守护进程", true, lastProgress.daemonDetail.ifBlank { info.transportMode.label })
                legs += Leg.Step("4. 代理隧道与 WS", true, lastProgress.tunnelDetail.ifBlank { info.transportMode.label })
                val models = runCatching { client.listModels() }.getOrDefault(emptyList())
                val threads = runCatching { client.listThreads(includeArchived = false) }.getOrDefault(emptyList())
                legs += Leg.Step("5. JSON-RPC 握手与目录", true, "${info.userAgent.ifBlank { "initialize 成功" }} · ${models.size} 模型 / ${threads.size} 会话")
            }
            TestReport(legs, true).also { _lastReport.value = it }
        } catch (e: Exception) {
            if (isGw) {
                if (lastProgress.tunnelDetail.isNotBlank()) legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail)
                if (lastProgress.daemonDetail.isNotBlank()) legs += Leg.Step("2. 宿主机 Codex 能力探测", true, lastProgress.daemonDetail)
            } else {
                if (lastProgress.sshAuthenticated) legs += Leg.Step("1. SSH 认证", true, entry.sshHost)
                if (lastProgress.codexBin.isNotBlank()) legs += Leg.Step("2. 远端 Codex 定位", true, "${lastProgress.codexBin} (${lastProgress.codexVersion})")
                if (lastProgress.daemonDetail.isNotBlank()) legs += Leg.Step("3. 桌面共享守护进程", true, lastProgress.daemonDetail)
                if (lastProgress.tunnelDetail.isNotBlank()) legs += Leg.Step("4. 代理隧道与 WS", true, lastProgress.tunnelDetail)
            }
            legs += Leg.Step("诊断失败", false, e.message ?: e.javaClass.simpleName)
            TestReport(legs, false).also { _lastReport.value = it }
        } finally {
            client.close()
        }
    }

    /** Antigravity 桌面/远程诊断：支持 QuayRemote 网关 4 腿诊断与 SSH 5 腿诊断（SSH 模式下无 LS 自动诊断 ACP 降级）。 */
    suspend fun testAntigravity(
        entry: GatewayEntry,
        gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
    ): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val isGw = entry.isGatewayRemoteTransport()
        val cc = AntigravityConnectClient(entry, gatewayProviderFactory)
        var lastProgress = AntigravityConnectClient.ConnectProgress()
        try {
            val info = cc.connect { p -> lastProgress = p }
            if (isGw) {
                legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail.ifBlank { info.transportMode.label })
                legs += Leg.Step("2. 宿主机 Antigravity 探测", true, lastProgress.discoveryDetail.ifBlank { info.transportMode.label })
                legs += Leg.Step("3. 本地 CSRF 注入与 RPC", true, lastProgress.authDetail.ifBlank { "已通过" })
                val sessions = runCatching { cc.listSessions() }.getOrDefault(emptyList())
                val models = runCatching { cc.listModels() }.getOrDefault(emptyList())
                legs += Leg.Step("4. ConnectRPC 会话与模型", true, "读取到 ${sessions.size} 个会话 / ${models.size} 个模型")
            } else {
                legs += Leg.Step("1. SSH 认证", true, entry.sshHost)
                legs += Leg.Step("2. 桌面 language_server 发现", true, lastProgress.discoveryDetail.ifBlank { info.transportMode.label })
                legs += Leg.Step("3. SSH 转发与 /healthz", true, lastProgress.tunnelDetail.ifBlank { "127.0.0.1:${info.httpPort}" })
                legs += Leg.Step("4. CSRF 与登录鉴权", true, lastProgress.authDetail.ifBlank { "已通过" })
                val sessions = runCatching { cc.listSessions() }.getOrDefault(emptyList())
                val models = runCatching { cc.listModels() }.getOrDefault(emptyList())
                legs += Leg.Step("5. ConnectRPC 会话与模型", true, "读取到 ${sessions.size} 个会话 / ${models.size} 个模型")
            }
            TestReport(legs, true).also { _lastReport.value = it }
        } catch (noLs: AntigravityLanguageServerNotFoundException) {
            cc.close()
            if (isGw) {
                legs += Leg.Step("宿主机 Antigravity 探测", false, noLs.message ?: "未检测到 Antigravity language_server")
                return@withContext TestReport(legs, false).also { _lastReport.value = it }
            }
            legs += Leg.Step("1. SSH 认证", true, entry.sshHost)
            legs += Leg.Step("2. 桌面 language_server 发现", true, "远端未安装桌面版，切换 ACP 降级检测")
            val acp = AntigravityAcpClient(entry, object : AntigravityAcpClient.Listener {
                override fun onNotification(method: String, params: JsonObject) {}
                override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {}
                override fun onDisconnected(reason: String) {}
            })
            try {
                val info = acp.connect()
                legs += Leg.Step("3. ACP initialize（降级）", true, "${info.agentName} ${info.version}".trim())
                val sessions = acp.listSessions()
                legs += Leg.Step("4. 会话列表（降级）", true, "读取到 ${sessions.size} 个远端会话")
                TestReport(legs, true).also { _lastReport.value = it }
            } catch (acpErr: Exception) {
                legs += Leg.Step("ACP 降级失败", false, acpErr.message ?: acpErr.javaClass.simpleName)
                TestReport(legs, false).also { _lastReport.value = it }
            } finally {
                acp.close()
            }
        } catch (e: Exception) {
            if (isGw) {
                if (lastProgress.tunnelDetail.isNotBlank()) legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail)
                if (lastProgress.discoveryDetail.isNotBlank()) legs += Leg.Step("2. 宿主机 Antigravity 探测", true, lastProgress.discoveryDetail)
                if (lastProgress.authDetail.isNotBlank()) legs += Leg.Step("3. 本地 CSRF 注入与 RPC", true, lastProgress.authDetail)
            } else {
                if (lastProgress.sshAuthenticated) legs += Leg.Step("1. SSH 认证", true, entry.sshHost)
                if (lastProgress.discoveryDetail.isNotBlank()) legs += Leg.Step("2. 桌面 language_server 发现", true, lastProgress.discoveryDetail)
                if (lastProgress.tunnelDetail.isNotBlank()) legs += Leg.Step("3. SSH 转发与 /healthz", true, lastProgress.tunnelDetail)
                if (lastProgress.authDetail.isNotBlank()) legs += Leg.Step("4. CSRF 与登录鉴权", true, lastProgress.authDetail)
            }
            legs += Leg.Step("诊断失败", false, e.message ?: e.javaClass.simpleName)
            TestReport(legs, false).also { _lastReport.value = it }
        } finally {
            cc.close()
        }
    }

    /** Hermes Agent：支持 QuayRemote E2EE 网关 4 腿诊断，以及直连/SSH Dashboard 3 腿诊断。 */
    suspend fun testHermes(
        entry: GatewayEntry,
        gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
    ): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val isRelay = entry.isHermesRelayTransport()
        val client = HermesClient(
            entry = entry,
            listener = object : HermesClient.Listener {
                override fun onEvent(type: String, sessionId: String, payload: JsonObject?, params: JsonObject) {}
                override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {}
                override fun onDisconnected(reason: String) {}
            },
            gatewayProviderFactory = gatewayProviderFactory,
        )
        var lastProgress = HermesClient.ConnectProgress()
        try {
            val info = client.connect { p -> lastProgress = p }
            if (isRelay) {
                legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail.ifBlank { info.routeLabel })
                legs += Leg.Step("2. 宿主机 Hermes 探测", true, lastProgress.discoveryDetail.ifBlank { info.transportMode })
                legs += Leg.Step("3. Hermes 账号验证与 WS 隧道", true, lastProgress.wsDetail.ifBlank { "密码登录 + ws-ticket + /api/ws 握手成功" })
                val sessions = runCatching { client.listAllSessionsRest() }
                    .recoverCatching { client.listSessions() }
                    .getOrThrow()
                legs += Leg.Step("4. 会话列表", true, "读取到 ${sessions.size} 个 Hermes 会话")
            } else {
                legs += Leg.Step(
                    if (entry.hermesMode == "ssh") "SSH 隧道" else "网关连接",
                    true,
                    if (entry.hermesMode == "ssh") {
                        "${entry.sshHost} → ${entry.hermesDashboardHost.ifBlank { "127.0.0.1" }}:${entry.hermesDashboardPort}"
                    } else entry.hermesGatewayUrl,
                )
                legs += Leg.Step("登录与 WebSocket", true, "密码登录 + ws-ticket + /api/ws 握手成功")
                val sessions = client.listSessions()
                legs += Leg.Step("会话列表", true, "读取到 ${sessions.size} 个 Hermes 会话")
            }
            TestReport(legs, true).also { _lastReport.value = it }
        } catch (e: Exception) {
            if (isRelay) {
                if (lastProgress.tunnelDetail.isNotBlank()) legs += Leg.Step("1. 网关路由与 E2EE 握手", true, lastProgress.tunnelDetail)
                if (lastProgress.discoveryDetail.isNotBlank()) legs += Leg.Step("2. 宿主机 Hermes 探测", true, lastProgress.discoveryDetail)
                if (lastProgress.authDetail.isNotBlank()) legs += Leg.Step("3. Hermes 账号验证", true, lastProgress.authDetail)
                legs += Leg.Step("诊断失败", false, e.message ?: e.javaClass.simpleName)
            } else {
                legs += Leg.Step("Hermes 连接", false, e.message ?: e.javaClass.simpleName)
            }
            TestReport(legs, false).also { _lastReport.value = it }
        } finally {
            client.close()
        }
    }

    suspend fun testGateway(entry: GatewayEntry): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val cookieJar = MemoryCookieJar()
        val (cleanUrl, effectiveToken) = normalizeGatewayUrlAndToken(entry.url, entry.launchToken)
        val effectivePsk = entry.e2ePsk.ifBlank { extractFragmentPsk(entry.url) }
        val authority = gatewayAuthority(cleanUrl)
        if (entry.authCookieJson.isNotBlank()) {
            cookieJar.importJson(entry.authCookieJson, authority)
        }
        val http = GatewayHttpClient(cookieJar, allowInsecureTls = entry.allowInsecureTls, hostHeader = authority)

        // 优先走 E2EE v2（#k= 密钥或零知识连接密码）
        var activeE2e: E2eSession? = null
        var e2eAuthFailed = false
        var e2eFailMsg = ""
        if (effectivePsk.isNotBlank() || entry.connectPassword.isNotBlank()) {
            val cred = if (effectivePsk.isNotBlank()) {
                E2eSession.E2eCredential.Psk(effectivePsk)
            } else {
                E2eSession.E2eCredential.Password(entry.connectPassword)
            }
            val candidate = E2eSession(
                rawBaseUrl = cleanUrl,
                credential = cred,
                hostHeader = authority,
                allowInsecureTls = entry.allowInsecureTls,
            )
            when (val bindRes = candidate.ensureBound()) {
                is E2eSession.BindResult.Success -> {
                    activeE2e = candidate
                    val tid = bindRes.session.tunnelId ?: "v1"
                    val modeText = if (bindRes.session.authMode == "password") "零知识口令 E2EE v2" else "PSK E2EE v2"
                    legs += Leg.Step("端到端加密握手", true, "$modeText 已建立（隧道 $tid）")
                }
                is E2eSession.BindResult.AuthRejected -> {
                    e2eAuthFailed = true
                    e2eFailMsg = bindRes.reason
                    legs += Leg.Step("端到端加密握手", false, bindRes.reason)
                }
                is E2eSession.BindResult.Failed -> {
                    if (effectivePsk.isNotBlank() || candidate.serverStrictMode) {
                        e2eAuthFailed = true
                        e2eFailMsg = bindRes.reason
                        legs += Leg.Step("端到端加密握手", false, bindRes.reason)
                    }
                }
                is E2eSession.BindResult.Unsupported -> {
                    if (effectivePsk.isNotBlank()) {
                        e2eAuthFailed = true
                        e2eFailMsg = "目标网关不支持 E2EE (#k=)"
                        legs += Leg.Step("端到端加密握手", false, e2eFailMsg)
                    }
                }
            }
        }

        if (activeE2e != null) {
            val wsUrl = cleanUrl.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/api/remote.mux"
            val wsOk = probeWs(http, cookieJar, wsUrl, authority, activeE2e)
            legs += Leg.Step(
                "WebSocket 腿 (E2EE)", wsOk,
                if (wsOk) "/__dsh/ws → /api/remote.mux 密文隧道建立成功" else "E2EE 加密 WS 隧道建立失败",
            )
            return@withContext TestReport(legs, legs.all { it.ok }).also { _lastReport.value = it }
        }
        if (e2eAuthFailed) {
            return@withContext TestReport(legs, false).also { _lastReport.value = it }
        }

        val httpLeg = http.probeRoot(cleanUrl, null, authority)
        legs += Leg.Step("HTTP 腿", httpLeg != GatewayHttpClient.HttpLegResult.UNREACHABLE,
            when (httpLeg) {
                GatewayHttpClient.HttpLegResult.OK_WITH_COOKIE -> "已持有效 cookie"
                GatewayHttpClient.HttpLegResult.NEEDS_TOKEN -> "服务在线（等待 token 兑换）"
                GatewayHttpClient.HttpLegResult.REJECTED -> "拒绝（检查 URL 与反代）"
                GatewayHttpClient.HttpLegResult.UNREACHABLE -> "不可达（防火墙/DNS/反代）"
            })
        if (httpLeg == GatewayHttpClient.HttpLegResult.UNREACHABLE)
            return@withContext TestReport(legs, false).also { _lastReport.value = it }

        val exchanged = when {
            entry.connectPassword.isNotBlank() ->
                http.exchangePasswordForCookie(cleanUrl, entry.connectPassword, authority) ||
                    (cookieJar.hasCookieFor(authority) && http.checkHealth(cleanUrl, authority))
            else ->
                (effectiveToken.isNotBlank() && http.exchangeTokenForCookie(cleanUrl, effectiveToken, authority)) ||
                    httpLeg == GatewayHttpClient.HttpLegResult.OK_WITH_COOKIE ||
                    (cookieJar.hasCookieFor(authority) && http.checkHealth(cleanUrl, authority))
        }
        legs += Leg.Step("凭证 → cookie", exchanged,
            when {
                exchanged -> "已持有或成功兑换 dsh-auth cookie"
                entry.connectPassword.isNotBlank() -> "连接密码错误或网关暂不可用"
                effectiveToken.isBlank() -> "未提供 token（输入启动 token 或完整启动 URL）"
                else -> "token 被拒（过期 = 网关重启过，重新获取启动 URL）"
            })

        val wsUrl = cleanUrl.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/api/remote.mux"
        val wsOk = exchanged && probeWs(http, cookieJar, wsUrl, authority)
        legs += Leg.Step("WebSocket 腿", wsOk, when {
            !exchanged -> "跳过（未完成 cookie 兑换）"
            wsOk -> "/api/remote.mux 升级成功"
            else -> "升级失败：HTTP 通但 WS 不通 → 反代未透传 Upgrade；403 → fence 拒绝（trusted-host 未配置）"
        })
        TestReport(legs, legs.all { it.ok }).also { _lastReport.value = it }
    }

    /** 本机 DSH 分腿检测：环境校验 → 进程拉起/复用 → token→cookie → WebSocket 腿。 */
    suspend fun testLocal(context: Context, entry: GatewayEntry): TestReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val legs = mutableListOf<Leg>()
        val isExternal = entry.localDshMode == "external"
        val cookieJar = MemoryCookieJar()
        try {
            val baseUrl: String
            val authority: String
            val token: String
            if (isExternal) {
                val (cleanUrl, cleanToken) = normalizeGatewayUrlAndToken(entry.url, entry.launchToken)
                baseUrl = cleanUrl.ifBlank { "http://127.0.0.1:${entry.localDshPort.takeIf { it > 0 } ?: 3080}" }
                authority = gatewayAuthority(baseUrl)
                token = cleanToken
                val http = GatewayHttpClient(cookieJar, hostHeader = authority)
                val probe = http.probeRoot(baseUrl, null, authority)
                val reachable = probe != GatewayHttpClient.HttpLegResult.UNREACHABLE
                legs += Leg.Step("本机外部实例", reachable, if (reachable) "$baseUrl 在线" else "$baseUrl 不可达")
                if (!reachable) return@withContext TestReport(legs, false).also { _lastReport.value = it }
            } else {
                val paths = LocalDshPaths.from(context)
                val installed = LocalDshEnvironment.isManagedInstalled(paths)
                legs += Leg.Step(
                    "本机 DSH 环境",
                    installed,
                    if (installed) "已部署（${LocalDshEnvironment.readInstalledDshVersion(paths).ifBlank { "ready" }}）" else "尚未安装，请在「添加主机 → 本机 DSH」一键部署",
                )
                if (!installed) return@withContext TestReport(legs, false).also { _lastReport.value = it }

                val ep = LocalDshRuntime.ensureRunning(context, preferredPort = entry.localDshPort)
                baseUrl = ep.baseUrl
                authority = ep.authority
                token = ep.token
                legs += Leg.Step(
                    "本机自托管进程",
                    true,
                    if (ep.reused) "复用已运行实例 127.0.0.1:${ep.port}" else "已拉起 127.0.0.1:${ep.port}",
                )
            }

            val http = GatewayHttpClient(cookieJar, hostHeader = authority)
            val exchanged = if (token.isNotBlank()) {
                http.exchangeTokenForCookie(baseUrl, token, authority)
            } else {
                http.checkHealth(baseUrl, authority)
            }
            legs += Leg.Step(
                "凭证 → cookie",
                exchanged,
                if (exchanged) "已兑换本机 dsh-auth cookie" else "凭证校验失败（请检查启动 token 或重启本机 DSH）",
            )
            if (!exchanged) return@withContext TestReport(legs, false).also { _lastReport.value = it }

            val wsUrl = baseUrl.trimEnd('/').replaceFirst("http://", "ws://") + "/api/remote.mux"
            val wsOk = probeWs(http, cookieJar, wsUrl, authority)
            legs += Leg.Step(
                "WebSocket 腿",
                wsOk,
                if (wsOk) "/api/remote.mux 本地回环升级成功" else "本机 WS 升级失败",
            )
            TestReport(legs, legs.all { it.ok }).also { _lastReport.value = it }
        } catch (e: Exception) {
            legs += Leg.Step("异常", false, e.message ?: e.javaClass.simpleName)
            TestReport(legs, false).also { _lastReport.value = it }
        }
    }

    /**
     * WS 升级探测：复用 HTTP 客户端（同 cookieJar / 同 Host 头拦截器）。
     * 收到 Opened 即成功；失败（IOException/401/403）即失败。8 秒超时。
     */
    private suspend fun probeWs(
        http: GatewayHttpClient,
        jar: MemoryCookieJar,
        wsUrl: String,
        hostHeader: String?,
        e2eSession: E2eSession? = null,
    ): Boolean {
        val client = GatewayWebSocket.httpClientWithCookies(http, jar)
        val ws = GatewayWebSocket(client, wsUrl, hostHeader, e2eSession = e2eSession)
        return try {
            // 注意：collect{} 里的 return@collect 只跳出当前 lambda，不会终止收集 →
            // Opened 之后仍挂到超时。改用 CompletableDeferred：第一个裁定事件即完成。
            val verdict = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                ws.events.collect { ev ->
                    when (ev) {
                        is GatewayWebSocket.WsEvent.Opened -> verdict.complete(true)
                        is GatewayWebSocket.WsEvent.Closed -> verdict.complete(false)
                        is GatewayWebSocket.WsEvent.Failed -> verdict.complete(false)
                        else -> {}
                    }
                }
            }
            try {
                ws.connect()   // 真正发起 WS 升级（此前缺失：只挂监听不连接，必超时）
                kotlinx.coroutines.withTimeoutOrNull(8_000) { verdict.await() } ?: false
            } finally {
                job.cancel()
            }
        } finally {
            ws.close()
        }
    }
}
