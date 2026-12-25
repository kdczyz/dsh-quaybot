package com.dsh.remote.hermes

import com.dsh.remote.BuildConfig
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.RemoteGatewaySessionProvider
import com.dsh.remote.gateway.isHermesRelayTransport
import com.dsh.remote.gateway.parseSshHostParts
import com.dsh.remote.net.E2eWebSocket
import com.dsh.remote.ssh.LocalForwarder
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Hermes Agent 远程客户端：
 *   - QuayRemote 中继（E2EE）：经 [RemoteGatewaySessionProvider] 走 `/__agent/hermes/...`（LAN 直连优先 + 多中继容灾），
 *     外层保持 ECDH P-256 + HKDF-SHA256 + AES-256-GCM 零知识加密，内层仍强制校验 Hermes 账号密码（Bearer + 一次性 ws-ticket）
 *   - 网关（Direct）：HTTP(S) Dashboard + WebSocket `/api/ws`
 *   - SSH：SSH 隧道转发到远端 Dashboard（默认 127.0.0.1:9119），后续同样走 Dashboard HTTP/WS
 *
 * 登录流程：POST /auth/password-login（cookie 或 Bearer access_token）→ POST /api/auth/ws-ticket（一次性 ticket）
 * → WebSocket `/api/ws?ticket=...` → JSON-RPC（session.* / prompt.submit / event）。
 */
class HermesClient(
    private val entry: GatewayEntry,
    private val listener: Listener,
    private val cookieJar: CookieJar = SimpleCookieJar(),
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
    private val relayTokens: RelayTokenHolder = RelayTokenHolder(),
) {
    /** 同一连接周期内缓存 Hermes Bearer 令牌，避免重连频繁触发 scrypt 登录限流；凭据变更会自动失效。 */
    class RelayTokenHolder {
        private var credentialKey: String = ""
        private var accessToken: String = ""
        private var refreshToken: String = ""

        @Synchronized
        fun getAccessToken(key: String): String =
            if (credentialKey == key) accessToken else ""

        @Synchronized
        fun getRefreshToken(key: String): String =
            if (credentialKey == key) refreshToken else ""

        @Synchronized
        fun store(key: String, access: String, refresh: String) {
            credentialKey = key
            accessToken = access
            refreshToken = refresh
        }

        @Synchronized
        fun clear() {
            credentialKey = ""
            accessToken = ""
            refreshToken = ""
        }
    }

    /** 连接诊断进度快照（供 ConnectionTester 分腿展示）。 */
    data class ConnectProgress(
        val routeLabel: String = "",
        val tunnelDetail: String = "",
        val discoveryDetail: String = "",
        val authDetail: String = "",
        val wsDetail: String = "",
    )

    interface Listener {
        fun onEvent(type: String, sessionId: String, payload: JsonObject?, params: JsonObject)
        fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject)
        fun onDisconnected(reason: String)
    }

    private val isRelayMode = entry.isHermesRelayTransport()
    private val relayCredentialKey = listOf(
        entry.id,
        entry.accountHostId.trim().trim('/'),
        entry.url.trim().trimEnd('/'),
        entry.hermesUsername.trim(),
        entry.hermesPassword,
    ).joinToString("|")

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .cookieJar(cookieJar)
        .build()
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .cookieJar(cookieJar)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val nextId = AtomicLong(1)
    private val writeLock = Any()

    @Volatile private var closed = false
    private var ssh: SshSession? = null
    private var forwarder: LocalForwarder? = null
    private var baseUrl = ""
    private var ws: WebSocket? = null
    private var relayProvider: RemoteGatewaySessionProvider? = null
    private var e2eWs: E2eWebSocket? = null
    private var openDeferred: CompletableDeferred<Unit>? = null
    private var readyDeferred: CompletableDeferred<Unit>? = null

    suspend fun connect(onProgress: ((ConnectProgress) -> Unit)? = null): HermesConnectionInfo = withContext(Dispatchers.IO) {
        try {
            if (isRelayMode) {
                return@withContext connectRelay(onProgress)
            }
            if (entry.hermesMode == "ssh") {
                val (user, host, portRaw) = parseSshHostParts(entry.sshHost)
                val sshPort = portRaw.toIntOrNull() ?: 22
                if (user.isBlank() || host.isBlank()) {
                    throw IllegalStateException("SSH 主机格式应为 user@host[:port]")
                }
                val session = SshSession.connect(user, host, sshPort, entry.password, entry.keyName)
                ssh = session
                val dashHost = entry.hermesDashboardHost.trim().ifBlank { "127.0.0.1" }
                val dashPort = entry.hermesDashboardPort.takeIf { it in 1..65535 } ?: 9119
                val forward = LocalForwarder.bind { LocalForwarder.Target(session, dashHost, dashPort) }
                forwarder = forward
                baseUrl = "http://127.0.0.1:${forward.port}"
            } else {
                val raw = entry.hermesGatewayUrl.trim().ifBlank { entry.url.trim() }
                if (raw.isBlank()) throw IllegalStateException("Hermes 网关地址为空")
                baseUrl = (if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "http://$raw")
                    .trimEnd('/')
            }

            // 1) 先尝试用已有 cookie 换 WS ticket；未登录（401/403）才做密码登录。
            //    重连时复用同一 cookie，避免每次重连都算一次密码登录触发服务端限流。
            var ticket = mintWsTicket()
            if (ticket == null) {
                val hasCreds = entry.hermesUsername.isNotBlank() || entry.hermesPassword.isNotBlank()
                if (!hasCreds) throw IllegalStateException("Hermes 未登录或登录已过期，请检查用户名和密码")
                passwordLogin()
                ticket = mintWsTicket()
                    ?: throw IllegalStateException("Hermes 未登录或登录已过期，请检查用户名和密码")
            }

            // 3) 建立 Dashboard WebSocket
            val httpUrl = baseUrl.toHttpUrlOrNull() ?: throw IllegalStateException("Hermes 地址无效：$baseUrl")
            // OkHttp 的 HttpUrl 只接受 http/https，不能直接改成 ws/wss；
            // 先用 http(s) 拼好路径和 ticket，再把 scheme 前缀换成 ws(s)。
            val httpWsUrl = httpUrl.newBuilder()
                .addPathSegment("api")
                .addPathSegment("ws")
                .addQueryParameter("ticket", ticket)
                .build()
                .toString()
            val wsUrl = if (httpUrl.isHttps) "wss${httpWsUrl.removePrefix("https")}" else "ws${httpWsUrl.removePrefix("http")}"
            val opened = CompletableDeferred<Unit>()
            val ready = CompletableDeferred<Unit>()
            openDeferred = opened
            readyDeferred = ready
            ws = wsClient.newWebSocket(
                Request.Builder().url(wsUrl).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened.complete(Unit)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleFrame(text, ready)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        handleDisconnect(reason.ifBlank { "WebSocket 已关闭" }, opened, ready)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        handleDisconnect(t.message ?: "WebSocket 连接失败", opened, ready)
                    }
                },
            )
            withTimeout(15_000) { opened.await() }
            withTimeout(15_000) { ready.await() }

            runCatching {
                request(
                    "client.capabilities",
                    buildJsonObject {
                        put("server_requests", true)
                        put(
                            "client",
                            buildJsonObject {
                                put("name", "quay")
                                put("version", BuildConfig.VERSION_NAME)
                                put("kind", "mobile")
                            },
                        )
                    },
                    timeoutMs = 10_000,
                )
            }
            HermesConnectionInfo()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private suspend fun connectRelay(onProgress: ((ConnectProgress) -> Unit)?): HermesConnectionInfo {
        val factory = gatewayProviderFactory
            ?: throw IllegalStateException("未配置 QuayRemote 网关连接提供者")
        val provider = factory(entry)
        relayProvider = provider

        val conn = provider.connect()
        val rttText = if (conn.rttMs >= 0) " · ${conn.rttMs}ms" else ""
        val tunnelDetail = "${conn.routeLabel}（${conn.routeReason}$rttText）"
        var progress = ConnectProgress(routeLabel = conn.routeLabel, tunnelDetail = tunnelDetail)
        onProgress?.invoke(progress)

        val caps = provider.fetchCapabilities()
        if (!caps.hermesAvailable && !caps.hermesRunning) {
            throw IllegalStateException(
                if (caps.hermesAuthMode.isBlank()) {
                    "宿主机尚未支持 Hermes 中继（请升级并重启 acdRemote 或确认 Hermes Gateway 已运行）"
                } else {
                    "宿主机尚未检测到可用的 Hermes 服务（请确认已安装或启动 Hermes Gateway）"
                },
            )
        }
        if (!caps.hermesAuthConfigured) {
            throw IllegalStateException(
                "宿主机 Hermes 尚未配置账号密码，请在 acdRemote 控制台「账号与中继」页或运行 hermes webapp password 设置",
            )
        }
        val verText = caps.hermesCodeVersion.takeIf { it.isNotBlank() }?.let { "v$it · " }.orEmpty()
        val discoveryDetail = "${verText}${caps.hermesTransportMode.ifBlank { "ONLINE" }} · basic_auth 已启用"
        progress = progress.copy(discoveryDetail = discoveryDetail)
        onProgress?.invoke(progress)

        // 1) 在 E2EE 通道内复用/刷新 Bearer 或执行 Hermes 账号密码登录，然后签发一次性 ws-ticket
        var ticket = mintRelayWsTicket(provider)
        var authSource = "复用已有 Hermes 会话"
        if (ticket == null) {
            if (tryRefreshRelayToken(provider)) {
                ticket = mintRelayWsTicket(provider)
                if (ticket != null) authSource = "已刷新 Hermes 会话令牌"
            }
        }
        if (ticket == null) {
            if (entry.hermesUsername.isBlank() || entry.hermesPassword.isBlank()) {
                throw IllegalStateException("请填写 Hermes 账号和密码以通过中继身份验证")
            }
            relayPasswordLogin(provider)
            ticket = mintRelayWsTicket(provider)
                ?: throw IllegalStateException("Hermes 未返回 WebSocket ticket，请检查账号密码")
            authSource = "Hermes 账号密码（${entry.hermesUsername.trim()}）验证通过"
        }

        // 2) 建立端到端加密 WebSocket：/__dsh/ws -> /__agent/hermes/api/ws?ticket=...
        val opened = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()
        openDeferred = opened
        readyDeferred = ready
        e2eWs = provider.openWebSocket(
            targetPathAndQuery = "$RELAY_PREFIX/api/ws?ticket=${enc(ticket)}",
            listener = object : E2eWebSocket.Listener {
                override fun onOpen(response: Response) {
                    opened.complete(Unit)
                }

                override fun onText(text: String) {
                    handleFrame(text, ready)
                }

                override fun onClosed(code: Int, reason: String) {
                    handleDisconnect(reason.ifBlank { "WebSocket 已关闭" }, opened, ready)
                }

                override fun onFailure(error: Throwable, response: Response?) {
                    handleDisconnect(error.message ?: "WebSocket 连接失败", opened, ready)
                }
            },
        )
        withTimeout(15_000) { opened.await() }
        withTimeout(15_000) { ready.await() }

        val wsDetail = "$authSource · /__agent/hermes/api/ws 密文隧道已就绪"
        progress = progress.copy(authDetail = authSource, wsDetail = wsDetail)
        onProgress?.invoke(progress)

        sendClientCapabilities()
        return HermesConnectionInfo(
            version = caps.hermesCodeVersion,
            routeLabel = conn.routeLabel,
            isLan = conn.isLan,
            transportMode = caps.hermesTransportMode,
        )
    }

    private suspend fun sendClientCapabilities() {
        runCatching {
            request(
                "client.capabilities",
                buildJsonObject {
                    put("server_requests", true)
                    put(
                        "client",
                        buildJsonObject {
                            put("name", "quay")
                            put("version", BuildConfig.VERSION_NAME)
                            put("kind", "mobile")
                        },
                    )
                },
                timeoutMs = 10_000,
            )
        }
    }

    private fun relayAuthHeaders(): Map<String, String> {
        val token = relayTokens.getAccessToken(relayCredentialKey)
        return if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()
    }

    private suspend fun mintRelayWsTicket(provider: RemoteGatewaySessionProvider): String? {
        val token = relayTokens.getAccessToken(relayCredentialKey)
        if (token.isBlank()) return null
        val resp = provider.requestJson(
            method = "POST",
            pathAndQuery = "$RELAY_PREFIX/api/auth/ws-ticket",
            jsonBody = "{}",
            readTimeoutMs = 15_000L,
            extraHeaders = mapOf("Authorization" to "Bearer $token"),
        )
        if (resp.code == 401 || resp.code == 403) return null
        if (resp.code !in 200..299) {
            val detail = resp.bodyText.take(200)
            throw IllegalStateException(
                "Hermes 获取 WebSocket 凭证失败（HTTP ${resp.code}）${if (detail.isNotBlank()) "：$detail" else ""}",
            )
        }
        val obj = runCatching { Json.parseToJsonElement(resp.bodyText) as? JsonObject }.getOrNull()
        return obj?.hs("ticket")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Hermes 未返回 WebSocket ticket")
    }

    private suspend fun tryRefreshRelayToken(provider: RemoteGatewaySessionProvider): Boolean {
        val rt = relayTokens.getRefreshToken(relayCredentialKey)
        if (rt.isBlank()) return false
        val body = buildJsonObject {
            put("refresh_token", rt)
            put("provider", "basic")
        }.toString()
        val resp = runCatching {
            provider.requestJson(
                method = "POST",
                pathAndQuery = "$RELAY_PREFIX/auth/native/refresh",
                jsonBody = body,
                readTimeoutMs = 15_000L,
            )
        }.getOrNull() ?: return false
        if (resp.code !in 200..299) return false
        val obj = runCatching { Json.parseToJsonElement(resp.bodyText) as? JsonObject }.getOrNull() ?: return false
        val nextAt = obj.hs("access_token")?.takeIf { it.isNotBlank() } ?: return false
        val nextRt = obj.hs("refresh_token")?.takeIf { it.isNotBlank() } ?: rt
        relayTokens.store(relayCredentialKey, nextAt, nextRt)
        return true
    }

    private suspend fun relayPasswordLogin(provider: RemoteGatewaySessionProvider) {
        val provResp = runCatching {
            provider.requestJson("GET", "$RELAY_PREFIX/api/auth/providers", readTimeoutMs = 15_000L)
        }.getOrNull()
        if (provResp != null && provResp.code == 503) {
            throw IllegalStateException("宿主机 Hermes 尚未配置账号密码（dashboard.basic_auth），请先在 acdRemote 或运行 hermes webapp password 设置")
        }
        val provName = provResp?.takeIf { it.code in 200..299 }?.let { r ->
            val obj = runCatching { Json.parseToJsonElement(r.bodyText) as? JsonObject }.getOrNull()
            obj?.harr("providers")?.hobjects()
                ?.firstOrNull { it.hb("supports_password") == true }
                ?.hs("name")
        }?.takeIf { it.isNotBlank() } ?: "basic"

        val body = buildJsonObject {
            put("provider", provName)
            put("username", entry.hermesUsername.trim())
            put("password", entry.hermesPassword)
            put("next", "")
        }.toString()
        val resp = provider.requestJson(
            method = "POST",
            pathAndQuery = "$RELAY_PREFIX/auth/password-login",
            jsonBody = body,
            readTimeoutMs = 20_000L,
        )
        if (resp.code !in 200..299) {
            val detail = resp.bodyText.take(300)
            throw IllegalStateException(
                when (resp.code) {
                    401 -> "Hermes 用户名或密码错误"
                    404 -> "Hermes 密码登录不可用（provider 未找到）"
                    429 -> "Hermes 登录失败次数过多，请稍后再试"
                    503 -> "宿主机 Hermes 尚未配置账号密码，请先在 acdRemote 设置"
                    else -> "Hermes 登录失败（HTTP ${resp.code}）${if (detail.isNotBlank()) "：$detail" else ""}"
                },
            )
        }
        val obj = runCatching { Json.parseToJsonElement(resp.bodyText) as? JsonObject }.getOrNull()
        val access = obj?.hs("access_token")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Hermes 登录响应未包含 access_token")
        val refresh = obj.hs("refresh_token").orEmpty()
        relayTokens.store(relayCredentialKey, access, refresh)
    }

    /** 用当前 cookie 兑换一次性 WS ticket；返回 null 表示尚未登录（401/403）。 */
    private fun mintWsTicket(): String? {
        val ticketResp = httpClient.newCall(
            Request.Builder().url("$baseUrl/api/auth/ws-ticket").post(ByteArray(0).toRequestBody(null)).build(),
        ).execute()
        return ticketResp.use { r ->
            if (r.code == 401 || r.code == 403) return@use null
            if (!r.isSuccessful) {
                val detail = r.body?.string().orEmpty().take(200)
                throw IllegalStateException(
                    "Hermes 获取 WebSocket 凭证失败（HTTP ${r.code}）${if (detail.isNotBlank()) "：$detail" else ""}",
                )
            }
            val obj = runCatching { Json.parseToJsonElement(r.body?.string().orEmpty()) as? JsonObject }.getOrNull()
            obj?.hs("ticket")?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Hermes 未返回 WebSocket ticket")
        }
    }

    private fun passwordLogin() {
        val provider = findPasswordProvider()
        val body = buildJsonObject {
            put("provider", provider)
            put("username", entry.hermesUsername)
            put("password", entry.hermesPassword)
            put("next", "")
        }.toString().toRequestBody(JSON_MEDIA)
        val resp = httpClient.newCall(
            Request.Builder().url("$baseUrl/auth/password-login").post(body).build(),
        ).execute()
        resp.use {
            if (!it.isSuccessful) {
                val detail = it.body?.string().orEmpty().take(300)
                throw IllegalStateException(
                    when (it.code) {
                        401 -> "Hermes 用户名或密码错误"
                        404 -> "Hermes 密码登录不可用（provider 未找到）"
                        429 -> "Hermes 登录失败次数过多，请稍后再试"
                        else -> "Hermes 登录失败（HTTP ${it.code}）${if (detail.isNotBlank()) "：$detail" else ""}"
                    },
                )
            }
        }
    }

    private fun findPasswordProvider(): String {
        return runCatching {
            val resp = httpClient.newCall(Request.Builder().url("$baseUrl/api/auth/providers").get().build()).execute()
            val text = resp.use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            obj?.harr("providers")?.hobjects()
                ?.firstOrNull { it.hb("supports_password") == true }
                ?.hs("name")
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "basic"
    }

    private fun handleFrame(text: String, ready: CompletableDeferred<Unit>) {
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        val method = obj.hs("method")
        val id = obj["id"]
        when {
            method == "event" -> {
                val params = obj.hobj("params") ?: return
                val type = params.hs("type").orEmpty()
                if (type == "gateway.ready" && !ready.isCompleted) ready.complete(Unit)
                val sessionId = params.hs("session_id").orEmpty()
                val payload = params.hobj("payload")
                runCatching { listener.onEvent(type, sessionId, payload, params) }
            }
            method != null && id != null -> {
                val params = obj.hobj("params") ?: buildJsonObject {}
                runCatching { listener.onServerRequest(id, method, params) }.onFailure {
                    runCatching { respondError(id, -32603, it.message ?: "处理失败") }
                }
            }
            id != null -> {
                val key = idKey(id)
                val deferred = pending.remove(key) ?: return
                val error = obj["error"]
                if (error != null) {
                    deferred.completeExceptionally(rpcException(error))
                } else {
                    deferred.complete(obj.hobj("result") ?: buildJsonObject {})
                }
            }
        }
    }

    private fun idKey(id: JsonElement): String = (id as? JsonPrimitive)?.content ?: id.toString()

    private fun rpcException(error: JsonElement): HermesRpcException {
        val obj = error as? JsonObject
        val msg = obj?.hs("message") ?: error.toString()
        val code = obj?.hl("code")
        val data = obj?.hobj("data")
        return HermesRpcException(
            message = if (code != null) "Hermes 返回错误（$code）：$msg" else msg,
            reason = data?.hs("reason") ?: msg,
            revision = data?.hl("revision"),
            generation = data?.hl("execution_generation"),
            data = data,
        )
    }

    private fun handleDisconnect(
        reason: String,
        opened: CompletableDeferred<Unit>,
        ready: CompletableDeferred<Unit>,
    ) {
        if (!opened.isCompleted) opened.completeExceptionally(IllegalStateException(reason))
        if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException(reason))
        failPending(reason)
        if (!closed) runCatching { listener.onDisconnected(reason) }
    }

    private fun failPending(reason: String) {
        for (key in pending.keys.toList()) {
            pending.remove(key)?.completeExceptionally(IllegalStateException(reason))
        }
    }

    private fun sendJson(obj: JsonObject) {
        if (closed) throw IllegalStateException("Hermes 连接已关闭")
        val raw = obj.toString()
        if (isRelayMode) {
            val socket = e2eWs ?: throw IllegalStateException("Hermes 加密 WebSocket 尚未连接")
            synchronized(writeLock) {
                if (!socket.sendText(raw)) throw IllegalStateException("发送 Hermes 加密请求失败")
            }
            return
        }
        val socket = ws ?: throw IllegalStateException("Hermes WebSocket 尚未连接")
        synchronized(writeLock) {
            if (!socket.send(raw)) throw IllegalStateException("发送 Hermes 请求失败")
        }
    }

    suspend fun request(
        method: String,
        params: JsonObject = buildJsonObject {},
        timeoutMs: Long = 30_000,
    ): JsonObject {
        val id = nextId.getAndIncrement()
        val key = id.toString()
        val deferred = CompletableDeferred<JsonObject>()
        pending[key] = deferred
        sendJson(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            },
        )
        return try {
            if (timeoutMs > 0) withTimeout(timeoutMs) { deferred.await() } else deferred.await()
        } catch (e: TimeoutCancellationException) {
            pending.remove(key)
            throw IllegalStateException("$method 请求超时")
        }
    }

    fun respond(requestId: JsonElement, result: JsonObject) {
        sendJson(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", requestId)
                put("result", result)
            },
        )
    }

    fun respondError(requestId: JsonElement, code: Int, message: String) {
        sendJson(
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

    // ---------------------------------------------------------------------
    // Hermes JSON-RPC session 方法
    // ---------------------------------------------------------------------

    suspend fun listSessions(): List<HermesSessionSummary> {
        // 网关的 session.list 默认只列内存里的 live 会话（scope=live），历史会话要用 scope=stored
        // 并按 next_cursor 翻页；两者合并才是完整会话列表（含正在运行的会话）。
        val byId = LinkedHashMap<String, HermesSessionSummary>()
        // 1) stored 分页
        var cursor: String? = null
        var guard = 0
        while (guard++ < 50) {
            val params = buildJsonObject {
                put("limit", 200)
                put("scope", "stored")
                put("include_hidden", true)
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
            }
            val res = try {
                request("session.list", params, timeoutMs = 60_000)
            } catch (e: Throwable) {
                // 老版本/进程内网关不认识 scope/include_hidden：退回无 scope 的单页形式。
                runCatching { request("session.list", buildJsonObject { put("limit", 200) }) }
                    .getOrNull() ?: throw e
            }
            res.harr("sessions")?.hobjects().orEmpty().forEach { row ->
                mapSummary(row)?.let { byId[it.id] = it }
            }
            cursor = res.hs("next_cursor")
            if (cursor.isNullOrBlank()) break
        }
        // 2) live 会话（含运行中/未落盘）
        runCatching { request("session.list", buildJsonObject { put("limit", 200); put("scope", "live") }, timeoutMs = 60_000) }
            .getOrNull()?.harr("sessions")?.hobjects().orEmpty().forEach { row ->
                val live = mapSummary(row) ?: return@forEach
                val prev = byId[live.id]
                byId[live.id] = live.copy(
                    title = live.title.ifBlank { prev?.title.orEmpty() },
                    preview = live.preview.ifBlank { prev?.preview.orEmpty() },
                    updatedAt = maxOf(live.updatedAt, prev?.updatedAt ?: 0L),
                    messageCount = maxOf(live.messageCount, prev?.messageCount ?: 0),
                    source = live.source.ifBlank { prev?.source.orEmpty() },
                    model = live.model.ifBlank { prev?.model.orEmpty() },
                    running = live.running || prev?.running == true,
                )
            }
        return byId.values.sortedWith(
            compareByDescending<HermesSessionSummary> { it.running }
                .thenByDescending { it.updatedAt }
                .thenByDescending { it.id },
        )
    }

    private fun mapSummary(row: JsonObject): HermesSessionSummary? {
        val id = row.hs("session_id") ?: row.hs("id") ?: return null
        val started = row.hd("last_active") ?: row.hd("last_active_at") ?: row.hd("started_at") ?: 0.0
        return HermesSessionSummary(
            id = id,
            title = row.hs("title").orEmpty(),
            preview = row.hs("preview").orEmpty(),
            updatedAt = (started * 1000.0).toLong(),
            source = row.hs("source").orEmpty(),
            messageCount = row.hi("message_count") ?: 0,
            model = row.hs("model").orEmpty(),
            running = row.hb("running") == true,
            profile = row.hs("profile") ?: row.hs("profile_name").orEmpty(),
            archived = row.hb("archived") == true,
            pinned = row.hb("pinned") == true,
            cwd = row.hs("cwd").orEmpty(),
            projectId = row.hs("project_id").orEmpty(),
        )
    }

    // ---------------------------------------------------------------------
    // REST：Dashboard 聚合接口（跨所有 profile，含归档/完整工作区树）
    // Hermes Desktop 侧边栏同样使用 /api/profiles/sessions 与 /api/profiles/projects/tree。
    // ---------------------------------------------------------------------

    private suspend fun getJson(pathAndQuery: String): JsonObject = withContext(Dispatchers.IO) {
        if (isRelayMode) {
            val provider = relayProvider ?: throw IllegalStateException("Hermes 中继尚未连接")
            val fullPath = "$RELAY_PREFIX$pathAndQuery"
            var resp = provider.requestJson(
                method = "GET",
                pathAndQuery = fullPath,
                readTimeoutMs = 30_000L,
                extraHeaders = relayAuthHeaders(),
            )
            if (resp.code == 401) {
                val refreshed = tryRefreshRelayToken(provider) || runCatching {
                    if (entry.hermesUsername.isNotBlank() && entry.hermesPassword.isNotBlank()) {
                        relayPasswordLogin(provider)
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (refreshed) {
                    resp = provider.requestJson(
                        method = "GET",
                        pathAndQuery = fullPath,
                        readTimeoutMs = 30_000L,
                        extraHeaders = relayAuthHeaders(),
                    )
                }
            }
            if (resp.code == 304) return@withContext buildJsonObject {}
            if (resp.code !in 200..299) {
                throw IllegalStateException("GET $pathAndQuery 失败（HTTP ${resp.code}）")
            }
            return@withContext runCatching { Json.parseToJsonElement(resp.bodyText) as? JsonObject }.getOrNull()
                ?: throw IllegalStateException("GET $pathAndQuery 返回非 JSON")
        }
        val resp = httpClient.newCall(
            Request.Builder().url("$baseUrl$pathAndQuery").get().build(),
        ).execute()
        resp.use { r ->
            if (r.code == 304) return@use buildJsonObject {}
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("GET $pathAndQuery 失败（HTTP ${r.code}）")
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: throw IllegalStateException("GET $pathAndQuery 返回非 JSON")
        }
    }

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    suspend fun listProfiles(): List<HermesProfile> {
        val res = getJson("/api/profiles")
        return res.harr("profiles")?.hobjects().orEmpty().map { p ->
            val name = p.hs("name").orEmpty()
            val uiMeta = p.hobj("ui_meta")
            val bots = uiMeta?.hobj("hermes-bots")
            HermesProfile(
                name = name,
                displayName = p.hs("display_name")?.takeIf { it.isNotBlank() }
                    ?: p.hs("bot_title")?.takeIf { it.isNotBlank() }
                    ?: bots?.hs("title")?.takeIf { it.isNotBlank() }
                    ?: p.hs("description")?.takeIf { it.isNotBlank() }
                    ?: name,
                model = p.hs("model").orEmpty(),
                provider = p.hs("provider").orEmpty(),
            )
        }
    }

    /** 跨 profile 全量会话（含归档、置顶、隐藏），按 last_active 倒序分页读取。 */
    suspend fun listAllSessionsRest(): List<HermesSessionSummary> {
        val out = ArrayList<HermesSessionSummary>()
        var offset = 0
        var total = Int.MAX_VALUE
        var guard = 0
        while (offset < total && guard++ < 30) {
            val page = getJson("/api/profiles/sessions?archived=include&limit=500&offset=$offset&profile=all&order=recent")
            val rows = page.harr("sessions")?.hobjects().orEmpty()
            total = page.hi("total") ?: rows.size
            rows.forEach { row ->
                val id = row.hs("id") ?: row.hs("session_id") ?: return@forEach
                val started = row.hd("last_active") ?: row.hd("last_active_at") ?: row.hd("started_at") ?: 0.0
                out += HermesSessionSummary(
                    id = id,
                    title = row.hs("title").orEmpty(),
                    preview = row.hs("preview").orEmpty(),
                    updatedAt = (started * 1000.0).toLong(),
                    source = row.hs("source").orEmpty(),
                    messageCount = row.hi("message_count") ?: 0,
                    model = row.hs("model").orEmpty(),
                    running = row.hb("is_active") == true,
                    profile = row.hs("profile") ?: row.hs("profile_name").orEmpty(),
                    archived = row.hb("archived") == true,
                    pinned = row.hb("pinned") == true,
                    cwd = row.hs("cwd").orEmpty(),
                    projectId = row.hs("project_id").orEmpty(),
                )
            }
            offset += rows.size
            if (rows.isEmpty()) break
        }
        return out
    }

    /** 跨 profile 合并后的工作区树（同一目录在多个 profile 下合并为一个工作区）。 */
    suspend fun projectsTreeRest(): List<HermesWorkspace> {
        val res = getJson("/api/profiles/projects/tree?session_limit=2000")
        return res.harr("projects")?.hobjects().orEmpty().mapNotNull { p ->
            val id = p.hs("id") ?: return@mapNotNull null
            val label = p.hs("label")?.takeIf { it.isNotBlank() }
                ?: p.hs("name")?.takeIf { it.isNotBlank() }
                ?: p.hs("path")?.substringAfterLast('/')?.ifBlank { null }
                ?: id
            val paths = LinkedHashSet<String>()
            p.hs("path")?.takeIf { it.isNotBlank() }?.let { paths += it }
            p.harr("repos")?.hobjects().orEmpty().forEach { repo ->
                repo.hs("path")?.takeIf { it.isNotBlank() }?.let { paths += it }
                repo.harr("groups")?.hobjects().orEmpty().forEach { g ->
                    g.hs("path")?.takeIf { it.isNotBlank() }?.let { paths += it }
                }
            }
            val ids = LinkedHashSet<String>()
            p.harr("sessionIds")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.let { ids += it }
            p.harr("previewSessions")?.hobjects().orEmpty().forEach { s ->
                (s.hs("id") ?: s.hs("session_id"))?.let { ids += it }
            }
            p.harr("repos")?.hobjects().orEmpty().forEach { repo ->
                repo.harr("groups")?.hobjects().orEmpty().forEach { g ->
                    g.harr("sessions")?.hobjects().orEmpty().forEach { s ->
                        (s.hs("id") ?: s.hs("session_id"))?.let { ids += it }
                    }
                }
            }
            HermesWorkspace(
                id = id,
                name = label,
                path = p.hs("path") ?: paths.firstOrNull { it != "__no_project__" }.orEmpty(),
                sessionIds = ids.toList(),
                archived = p.hb("archived") == true,
                paths = paths.filter { it != "__no_project__" && it.isNotBlank() },
            )
        }
    }

    // ---------------------------------------------------------------------
    // 工作区（Hermes Projects）
    // ---------------------------------------------------------------------

    suspend fun projectsTree(): List<HermesWorkspace> {
        val res = request("projects.tree", buildJsonObject {}, timeoutMs = 60_000)
        return res.harr("projects")?.hobjects().orEmpty().mapNotNull { p ->
            val id = p.hs("id") ?: return@mapNotNull null
            val label = p.hs("label")?.takeIf { it.isNotBlank() }
                ?: p.hs("name")?.takeIf { it.isNotBlank() }
                ?: p.hs("path")?.substringAfterLast('/')?.ifBlank { null }
                ?: id
            val sessionIds = p.harr("sessionIds")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val path = p.hs("path").orEmpty()
            HermesWorkspace(
                id = id,
                name = label,
                path = path,
                sessionIds = sessionIds,
                archived = p.hb("archived") == true,
            )
        }
    }

    suspend fun createProject(name: String, path: String): String {
        val res = request(
            "projects.create",
            buildJsonObject {
                put("name", name)
                put("folders", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive(path)) })
                put("primary_path", path)
                put("use", true)
            },
            timeoutMs = 60_000,
        )
        return res.hobj("project")?.hs("id").orEmpty()
    }

    suspend fun updateProject(id: String, name: String) {
        request("projects.update", buildJsonObject { put("id", id); put("name", name) }, timeoutMs = 30_000)
    }

    suspend fun archiveProject(id: String, restore: Boolean) {
        request("projects.archive", buildJsonObject { put("id", id); put("restore", restore) }, timeoutMs = 30_000)
    }

    suspend fun deleteProject(id: String) {
        request("projects.delete", buildJsonObject { put("id", id) }, timeoutMs = 30_000)
    }

    // ---------------------------------------------------------------------
    // 目录浏览 / 审批模式 / 命令执行
    // ---------------------------------------------------------------------

    /** 远端路径补全：meta=="dir"（或带 / 后缀）的条目视为目录。 */
    suspend fun completePath(sessionId: String, word: String, cwd: String? = null, profile: String? = null): List<Pair<String, Boolean>> {
        val params = buildJsonObject {
            put("session_id", sessionId)
            put("word", word)
            if (!cwd.isNullOrBlank()) put("cwd", cwd)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        val res = request("complete.path", params, timeoutMs = 30_000)
        return res.harr("items")?.hobjects().orEmpty().mapNotNull { item ->
            val text = item.hs("text") ?: return@mapNotNull null
            val isDir = item.hs("meta") == "dir" || text.endsWith("/")
            text to isDir
        }
    }

    suspend fun shellExec(sessionId: String, command: String, profile: String? = null): String {
        val res = request(
            "shell.exec",
            buildJsonObject {
                put("session_id", sessionId)
                put("command", command)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 60_000,
        )
        return res.hs("stdout").orEmpty()
    }

    suspend fun configGet(key: String, profile: String? = null): String? {
        val res = request("config.get", buildJsonObject {
            put("key", key)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }, timeoutMs = 30_000)
        return res.hs("value")
    }

    suspend fun configSet(key: String, value: String, sessionId: String? = null, profile: String? = null): String? {
        val params = buildJsonObject {
            put("key", key)
            put("value", value)
            if (!sessionId.isNullOrBlank()) put("session_id", sessionId)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        val res = request("config.set", params, timeoutMs = 30_000)
        return res.hs("value") ?: value
    }

    // ---------------------------------------------------------------------
    // 附件上传（图片/音视频/普通文件）
    // ---------------------------------------------------------------------

    /** 图片：返回 (staged path, mime)，随后作为 prompt.submit attachments 或自动暂存队列提交。 */
    suspend fun attachImageBytes(sessionId: String, base64: String, filename: String, ext: String, profile: String? = null): Pair<String, String>? {
        val res = request(
            "image.attach_bytes",
            buildJsonObject {
                put("session_id", sessionId)
                put("content_base64", base64)
                put("filename", filename)
                if (ext.isNotBlank()) put("ext", ext)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 120_000,
        )
        val path = res.hs("path") ?: return null
        return path to res.hs("mime").orEmpty().ifBlank { "image/jpeg" }
    }

    suspend fun attachMediaBytes(sessionId: String, base64: String, filename: String, ext: String, profile: String? = null): Pair<String, String>? {
        val res = request(
            "media.attach_bytes",
            buildJsonObject {
                put("session_id", sessionId)
                put("content_base64", base64)
                put("filename", filename)
                if (ext.isNotBlank()) put("ext", ext)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 120_000,
        )
        val path = res.hs("path") ?: return null
        return path to res.hs("mime").orEmpty()
    }

    /** 普通文件：返回可插入 prompt 的 @file: 引用。 */
    suspend fun attachFileDataUrl(sessionId: String, dataUrl: String, name: String, profile: String? = null): String? {
        val res = request(
            "file.attach",
            buildJsonObject {
                put("session_id", sessionId)
                put("data_url", dataUrl)
                put("name", name)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 120_000,
        )
        return res.hs("ref_text")?.takeIf { it.isNotBlank() }
    }

    suspend fun createSession(cwd: String? = null, projectId: String? = null, profile: String? = null): HermesSessionOpen {
        // 网关 session.create 只接受 cli/tui/gui/acp/tool/oneshot（desktop/webui 是 gui 的别名）。
        val full = buildJsonObject {
            put("source", "webui")
            put("client", buildJsonObject {
                put("name", "quay")
                put("version", BuildConfig.VERSION_NAME)
                put("kind", "mobile")
            })
            if (!cwd.isNullOrBlank()) {
                put("cwd", cwd)
                put("cwd_explicit", true)
            }
            if (!projectId.isNullOrBlank()) put("project_id", projectId)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        val res = try {
            request("session.create", full, timeoutMs = 60_000)
        } catch (e: HermesRpcException) {
            if (e.reason == "invalid_params") {
                // 老版本/进程内网关不认识 client 或 webui 别名：退回最小参数再试一次。
                runCatching {
                    request("session.create", buildJsonObject { put("source", "gui") }, timeoutMs = 60_000)
                }.getOrElse {
                    request("session.create", buildJsonObject { put("source", "tui") }, timeoutMs = 60_000)
                }
            } else {
                throw e
            }
        }
        return parseOpen(res, fallbackId = null)
    }

    suspend fun resumeSession(sessionId: String, omitMessages: Boolean = false, profile: String? = null): HermesSessionOpen {
        val res = request(
            "session.resume",
            buildJsonObject {
                put("session_id", sessionId)
                put("omit_messages", omitMessages)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 60_000,
        )
        return parseOpen(res, fallbackId = sessionId)
    }

    /** 持久化展示记录（含历史压缩段）；resume 的 messages 对历史会话可能为空。 */
    suspend fun sessionHistory(sessionId: String, profile: String? = null): List<JsonElement> {
        val primary = runCatching {
            request("session.history", buildJsonObject {
                put("session_id", sessionId)
                if (!profile.isNullOrBlank()) put("profile", profile)
            }, timeoutMs = 60_000)
        }.getOrNull()
        val msgs = primary?.harr("messages")?.toList().orEmpty()
        if (msgs.isNotEmpty()) return msgs
        // 部分网关只提供 canonical 的 session.transcript（rows 按页、order=latest 为新→旧）。
        val rows = ArrayList<JsonElement>()
        var cursor: String? = null
        var guard = 0
        while (guard++ < 20) {
            val params = buildJsonObject {
                put("session_id", sessionId)
                put("limit", 200)
                put("order", "latest")
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
                if (!profile.isNullOrBlank()) put("profile", profile)
            }
            val res = runCatching { request("session.transcript", params, timeoutMs = 60_000) }.getOrNull() ?: break
            val page = res.harr("rows")?.toList().orEmpty()
            if (page.isEmpty()) break
            rows.addAll(page)
            cursor = res.hs("next_cursor")
            if (cursor.isNullOrBlank()) break
        }
        return rows.reversed()
    }

    suspend fun submitPrompt(
        sessionId: String,
        text: String,
        attachments: List<Pair<String, String>> = emptyList(),
        @Suppress("UNUSED_PARAMETER") profile: String? = null,
    ): JsonObject {
        val params = buildPromptSubmitParams(sessionId, text, attachments)
        return request("prompt.submit", params, timeoutMs = 60_000)
    }

    suspend fun interrupt(sessionId: String, generation: Long? = null, profile: String? = null) {
        val params = buildJsonObject {
            put("session_id", sessionId)
            if (generation != null && generation > 0) put("execution_generation", generation)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        request("session.interrupt", params, timeoutMs = 20_000)
    }

    suspend fun slashExec(sessionId: String?, line: String, profile: String? = null): JsonObject {
        val params = buildJsonObject {
            if (!sessionId.isNullOrBlank()) put("session_id", sessionId)
            put("command", line)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        return request("slash.exec", params, timeoutMs = 120_000)
    }

    suspend fun commandCatalog(sessionId: String?, profile: String? = null): List<Pair<String, String>> {
        val params = buildJsonObject {
            if (!sessionId.isNullOrBlank()) put("session_id", sessionId)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        val res = request("commands.catalog", params, timeoutMs = 30_000)
        val pairs = res.harr("pairs")?.mapNotNull { el ->
            val arr = el as? kotlinx.serialization.json.JsonArray ?: return@mapNotNull null
            val name = (arr.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val desc = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
            name to desc
        }.orEmpty()
        if (pairs.isNotEmpty()) return pairs
        // 部分版本 pairs 为空，commands 是 map<name, meta>；只有名字时也列出。
        return res.hobj("commands")?.keys?.map { it to "" }.orEmpty()
    }

    suspend fun modelOptions(sessionId: String?, profile: String? = null): HermesModelCatalog {
        val params = buildJsonObject {
            if (!sessionId.isNullOrBlank()) put("session_id", sessionId)
            if (!profile.isNullOrBlank()) put("profile", profile)
        }
        val res = request("model.options", params, timeoutMs = 90_000)
        val providers = res.harr("providers")?.hobjects().orEmpty().mapNotNull { row ->
            val slug = row.hs("slug") ?: return@mapNotNull null
            val models = row.harr("models")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            HermesModelProvider(
                slug = slug,
                name = row.hs("name")?.takeIf { it.isNotBlank() } ?: slug,
                models = models,
                isCurrent = row.hb("is_current") == true,
            )
        }
        return HermesModelCatalog(
            model = res.hs("model").orEmpty(),
            provider = res.hs("provider").orEmpty(),
            providers = providers,
        )
    }

    /**
     * 切换会话模型：网关的规范化入口是 session.mutate operation=model
     * （revision/generation 双栅栏，payload {model, provider, reasoning?}，确认费用类守卫带 confirm token）。
     */
    suspend fun switchModel(
        sessionId: String,
        model: String,
        provider: String,
        revision: Long,
        generation: Long,
        reasoning: String? = null,
        confirm: String? = null,
        profile: String? = null,
    ): JsonObject {
        val payload = buildJsonObject {
            put("model", model)
            if (provider.isNotBlank()) put("provider", provider)
            if (!reasoning.isNullOrBlank()) put("reasoning", reasoning)
            if (!confirm.isNullOrBlank()) put("confirm", confirm)
        }
        val params = buildJsonObject {
            put("session_id", sessionId)
            put("request_id", UUID.randomUUID().toString())
            put("expected_revision", revision)
            put("expected_generation", generation)
            put("operation", "model")
            put("payload", payload)
            // canonical session.mutate 契约不包含 profile 字段，传入会被 4001 invalid_params 拒绝
        }
        return try {
            request("session.mutate", params, timeoutMs = 90_000)
        } catch (e: Throwable) {
            // 进程内网关（未走 relay）没有 mutate 时退回 /model 斜杠命令。
            if (e.message?.contains("method", true) == true && e.message?.contains("not found", true) == true) {
                val arg = if (provider.isNotBlank()) "$model --provider $provider" else model
                val res = request(
                    "command.dispatch",
                    buildJsonObject {
                        put("name", "model")
                        put("arg", arg)
                        put("session_id", sessionId)
                        if (!profile.isNullOrBlank()) put("profile", profile)
                    },
                    timeoutMs = 90_000,
                )
                return buildJsonObject {
                    put("model", model)
                    put("provider", provider)
                    if (res.hs("output")?.isNotBlank() == true) put("output", res.hs("output")!!)
                }
            }
            throw e
        }
    }

    /** 会话控制：rename / archive / sidebar(pin) / delete / branch。 */
    suspend fun mutateSession(
        sessionId: String,
        operation: String,
        payload: JsonObject,
        revision: Long,
        generation: Long,
        @Suppress("UNUSED_PARAMETER") profile: String? = null,
    ): JsonObject {
        val params = buildJsonObject {
            put("session_id", sessionId)
            put("request_id", UUID.randomUUID().toString())
            put("expected_revision", revision)
            put("expected_generation", generation)
            put("operation", operation)
            put("payload", payload)
        }
        return request("session.mutate", params, timeoutMs = 60_000)
    }

    suspend fun respondApproval(
        sessionId: String,
        generation: Long,
        promptId: String,
        choice: String,
        profile: String? = null,
    ): JsonObject {
        return request(
            "approval.respond",
            buildJsonObject {
                put("session_id", sessionId)
                put("execution_generation", generation)
                put("prompt_id", promptId)
                put("choice", choice)
                if (!profile.isNullOrBlank()) put("profile", profile)
            },
            timeoutMs = 30_000,
        )
    }

    suspend fun respondClarify(
        sessionId: String,
        generation: Long,
        promptId: String,
        answer: String,
        @Suppress("UNUSED_PARAMETER") profile: String? = null,
    ): JsonObject {
        return request(
            "clarify.respond",
            buildJsonObject {
                put("session_id", sessionId)
                put("execution_generation", generation)
                put("prompt_id", promptId)
                put("answer", answer)
            },
            timeoutMs = 30_000,
        )
    }

    private fun parseOpen(res: JsonObject, fallbackId: String?): HermesSessionOpen {
        val sessionId = res.hs("session_id") ?: res.hs("id") ?: fallbackId
            ?: throw IllegalStateException("Hermes session.create 未返回 session_id")
        val info = res.hobj("info")
        val route = info?.hobj("launch_request")?.hobj("model") ?: info?.hobj("model")
        return HermesSessionOpen(
            sessionId = sessionId,
            messages = res.harr("messages")?.toList().orEmpty(),
            model = info?.hs("model") ?: res.hs("model") ?: route?.hs("model"),
            provider = info?.hs("provider") ?: res.hs("provider") ?: route?.hs("provider"),
            cwd = info?.hs("cwd") ?: res.hs("cwd"),
            running = res.hb("running") == true,
            revision = res.hl("revision") ?: 0L,
            generation = res.hl("execution_generation") ?: 0L,
            reasoningEffort = info?.hs("reasoning_effort") ?: info?.hs("reasoning_effort_wire"),
            title = info?.hs("title"),
            approvalMode = info?.hs("approval_mode"),
        )
    }

    fun close() {
        if (closed) return
        closed = true
        failPending("已断开")
        openDeferred?.takeIf { !it.isCompleted }?.completeExceptionally(IllegalStateException("已断开"))
        readyDeferred?.takeIf { !it.isCompleted }?.completeExceptionally(IllegalStateException("已断开"))
        runCatching { e2eWs?.close(1000, "bye") }
        runCatching { relayProvider?.close() }
        runCatching { ws?.close(1000, "bye") }
        runCatching { wsClient.dispatcher.executorService.shutdown() }
        runCatching { httpClient.dispatcher.executorService.shutdown() }
        runCatching { forwarder?.close() }
        runCatching { ssh?.disconnect() }
        runCatching { scope.cancel() }
    }

    class SimpleCookieJar : CookieJar {
        private val store = LinkedHashMap<String, Cookie>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(store) {
                for (cookie in cookies) {
                    store["${cookie.name}|${cookie.domain}|${cookie.path}"] = cookie
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            synchronized(store) {
                store.entries.removeIf { it.value.expiresAt < now }
                return store.values.filter { it.matches(url) }
            }
        }
    }

    companion object {
        private const val RELAY_PREFIX = "/__agent/hermes"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /**
         * 构造符合 Hermes canonical `prompt.submit` 契约的参数：
         * - 必须包含非空 `input_id`（`gateway/session_controls.py` 校验 `submission_id` 或 `input_id`）；
         * - 禁止携带 `profile`（`session_controls.py` 闭集白名单会直接返回 `4001 invalid_params`）。
         */
        internal fun buildPromptSubmitParams(
            sessionId: String,
            text: String,
            attachments: List<Pair<String, String>> = emptyList(),
            inputId: String = UUID.randomUUID().toString(),
        ): JsonObject = buildJsonObject {
            put("session_id", sessionId)
            put("text", text)
            put("input_id", inputId)
            if (attachments.isNotEmpty()) {
                put("attachments", kotlinx.serialization.json.buildJsonArray {
                    attachments.forEach { (path, mime) ->
                        add(buildJsonObject {
                            put("path", path)
                            put("mime", mime)
                        })
                    }
                })
            }
        }
    }
}

/** Hermes JSON-RPC 错误：reason 与冲突栅栏（revision / execution_generation）供上层重试。 */
class HermesRpcException(
    message: String,
    val reason: String = "",
    val revision: Long? = null,
    val generation: Long? = null,
    val data: JsonObject? = null,
) : IllegalStateException(message)
