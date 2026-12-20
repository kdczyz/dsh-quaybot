package com.dsh.remote.gateway

import android.content.Context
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
