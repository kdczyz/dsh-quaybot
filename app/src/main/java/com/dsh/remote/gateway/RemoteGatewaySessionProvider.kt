package com.dsh.remote.gateway

import android.content.Context
import com.dsh.remote.net.E2eHttpInterceptor
import com.dsh.remote.net.E2eSession
import com.dsh.remote.net.E2eWebSocket
import com.dsh.remote.net.EndpointSelector
import com.dsh.remote.net.HostIdentityPinStore
import com.dsh.remote.net.TlsSupport
import com.dsh.remote.quayremote.QuayRemoteAccountStore
import com.dsh.remote.quayremote.QuayRemoteClient
import com.dsh.remote.quayremote.QuayRemoteModels
import com.dsh.remote.ssh.RemoteDirectoryBrowser
import com.dsh.remote.ssh.RemoteFileEntry
import com.dsh.remote.ssh.RemoteFileListing
import com.dsh.remote.ssh.SshSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主机代理桥接能力快照（来自端到端加密的 GET /__agent/capabilities）。
 */
data class AgentGatewayCapabilities(
    val protocolVersion: Int = 1,
    val platform: String = "",
    val home: String = "",
    val ptyMode: String = "pty",
    val antigravityAvailable: Boolean = false,
    val antigravityRunning: Boolean = false,
    val antigravityTransportMode: String = "",
    val antigravityLsVersion: String = "",
    val codexAvailable: Boolean = false,
    val codexTransportMode: String = "",
    val codexDaemonReused: Boolean = false,
    val hermesAvailable: Boolean = false,
    val hermesRunning: Boolean = false,
    val hermesTransportMode: String = "",
    val hermesCodeVersion: String = "",
    val hermesAuthMode: String = "",
    val hermesAuthConfigured: Boolean = false,
    val hermesUsername: String = "",
    val hostScreenAvailable: Boolean = false,
    val hostScreenEnabled: Boolean = false,
    val virtualScreenAvailable: Boolean = false,
    val dshAvailable: Boolean = false,
)

/**
 * QuayRemote 网关连接提供者（Antigravity 与 Codex 共享）。
 *
 * 严格复用 DSH 现有传输基础设施，不引入任何平行实现：
 * - 同局域网优先直连（[EndpointSelector.selectBestEndpoint] + `/__dsh/health` 身份校验）；
 * - 跨网自动多中继故障转移（[EndpointSelector.selectReachableRelay] + [com.dsh.remote.net.RelayCircuitBreaker]）；
 * - E2EE v2 双向密钥派生与每隧道域分离（[E2eSession] + [E2eHttpInterceptor] + [E2eWebSocket]）；
 * - 账号免密一次性票据自动签发与临期静默续期（[QuayRemoteClient.fetchTicket]）；
 * - 设备身份指纹 TOFU 固定与突变阻断（[HostIdentityPinStore]）。
 */
class RemoteGatewaySessionProvider(
    private val entry: GatewayEntry,
    private val context: Context? = null,
    private val accountStore: QuayRemoteAccountStore? = null,
    private val identityPinStore: HostIdentityPinStore? = null,
    private val onPskRenewed: ((String) -> Unit)? = null,
) {
    data class HttpResult(
        val code: Int,
        val bodyText: String,
    )

    data class ConnectedGateway(
        val baseUrl: String,
        val isLan: Boolean,
        val rttMs: Long,
        val routeReason: String,
        val e2eSession: E2eSession,
        val httpClient: OkHttpClient,
        val wsClient: OkHttpClient,
    ) {
        val routeLabel: String
            get() = if (isLan) "网关 · 局域网直连" else "网关 · 中继 E2EE"
    }

    data class HealthProbe(
        val ok: Boolean,
        val statusCode: Int,
        val service: String = "",
        val agentBridge: Boolean = false,
        val viaLan: Boolean = false,
        val detail: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val connectLock = Any()

    @Volatile
    private var active: ConnectedGateway? = null

    val current: ConnectedGateway? get() = active

    val routeLabel: String
        get() = active?.routeLabel ?: "QuayRemote 网关"

    fun isLanRoute(): Boolean = active?.isLan == true

    /**
     * 解析最优端点（LAN Direct 优先，否则多中继选路或手动 URL）并完成 E2EE v2 绑定。
     */
    suspend fun connect(forceReconnect: Boolean = false): ConnectedGateway = withContext(Dispatchers.IO) {
        if (!forceReconnect) {
            active?.let { if (it.e2eSession.isActive()) return@withContext it }
        }
        val (resolvedBaseUrl, route, rttMs, reason, credential, refresher) = resolveRouteAndCredential()

        val pinStore = identityPinStore ?: context?.let { HostIdentityPinStore.forContext(it) }
        val pinVerifier: ((String?, String?, String, String) -> String?)? = pinStore?.let { store ->
            { tunnelId, fingerprint, spk, kid ->
                val deviceId = entry.accountHostId.ifBlank { tunnelId.orEmpty() }
                if (deviceId.isBlank()) {
                    null
                } else {
                    when (val res = store.verifyOrPin(deviceId = deviceId, fingerprint = fingerprint.orEmpty(), spk = spk, kid = kid)) {
                        is HostIdentityPinStore.PinResult.Trusted -> null
                        is HostIdentityPinStore.PinResult.Mismatch -> res.reason
                        is HostIdentityPinStore.PinResult.Revoked -> res.reason
                        is HostIdentityPinStore.PinResult.Invalid -> null
                    }
                }
            }
        }

        val session = E2eSession(
            rawBaseUrl = resolvedBaseUrl,
            credential = credential,
            allowInsecureTls = entry.allowInsecureTls,
            onPskRenewed = { newPsk, _ -> onPskRenewed?.invoke(newPsk) },
            credentialRefresher = refresher,
            identityPinVerifier = pinVerifier,
        )

        when (val bound = session.ensureBound()) {
            is E2eSession.BindResult.Success -> Unit
            is E2eSession.BindResult.AuthRejected -> {
                throw IOException("网关身份验证被拒绝：${bound.reason}")
            }
            is E2eSession.BindResult.Failed -> {
                throw IOException("网关 E2EE 握手失败：${bound.reason}")
            }
            is E2eSession.BindResult.Unsupported -> {
                throw IOException("远端网关未启用 E2EE v2 通道：${bound.reason}")
            }
        }

        val httpClient = buildHttpClient(session)
        val wsClient = buildWsClient()
        val conn = ConnectedGateway(
            baseUrl = resolvedBaseUrl,
            isLan = route == EndpointSelector.Route.LAN,
            rttMs = rttMs,
            routeReason = reason,
            e2eSession = session,
            httpClient = httpClient,
            wsClient = wsClient,
        )
        synchronized(connectLock) {
            active?.let { prev ->
                if (prev !== conn) shutdownClients(prev)
            }
            active = conn
        }
        conn
    }

    private data class ResolvedRoute(
        val baseUrl: String,
        val route: EndpointSelector.Route,
        val rttMs: Long,
        val reason: String,
        val credential: E2eSession.E2eCredential,
        val refresher: (() -> E2eSession.E2eCredential?)?,
    )

    private suspend fun resolveRouteAndCredential(): ResolvedRoute {
        val hostId = entry.accountHostId.trim().trim('/')
        val storedAccount = accountStore?.load() ?: context?.let { QuayRemoteAccountStore(it).load() }
        val explicitPsk = entry.e2ePsk.trim().ifBlank { extractFragmentPsk(entry.url) }
        val explicitPw = entry.connectPassword.trim()

        // 1. 账号关联设备：自动选 LAN 直连或最优中继，并用登录会话签发短期免密票据
        if (hostId.isNotBlank()) {
            val acct = storedAccount?.takeIf { it.isLoggedIn }
                ?: throw IOException("当前网关绑定了 QuayRemote 账号设备（$hostId），请先在应用内登录 QuayRemote 账号")
            val qrClient = QuayRemoteClient(baseUrl = acct.baseUrl)
            val ticketRes = qrClient.fetchTicket(acct.sessionCookie, hostId)
            if (!ticketRes.ok || ticketRes.ticket.isBlank()) {
                throw IOException(ticketRes.error ?: "获取 QuayRemote 设备绑定票据失败")
            }

            val hostsRes = runCatching { qrClient.fetchHosts(acct.sessionCookie) }.getOrNull()
            val matchedHost = hostsRes?.hosts?.firstOrNull { it.hostId.equals(hostId, ignoreCase = true) }

            val preferredRelayRoot = runCatching {
                val (cleanUrl, _) = normalizeGatewayUrlAndToken(entry.url)
                if (cleanUrl.isNotBlank()) {
                    val uri = URI(cleanUrl)
                    val portPart = if (uri.port > 0) ":${uri.port}" else ""
                    "${uri.scheme}://${uri.host}$portPart"
                } else {
                    acct.baseUrl
                }
            }.getOrDefault(acct.baseUrl)

            val relaySelection = EndpointSelector.selectReachableRelay(preferred = preferredRelayRoot)
            val relayDeviceUrl = "${relaySelection.baseUrl.trimEnd('/')}/$hostId"

            val finalSelection = if (matchedHost != null && matchedHost.lanEndpoints.isNotEmpty() && context != null) {
                val lanNet = EndpointSelector.inspectLanNetwork(context)
                EndpointSelector.selectBestEndpoint(
                    host = matchedHost,
                    relayUrl = relayDeviceUrl,
                    isLanTransportAvailable = lanNet.available,
                    localPrefixes = lanNet.prefixes,
                    socketFactory = lanNet.socketFactory,
                )
            } else {
                EndpointSelector.Selection(
                    route = EndpointSelector.Route.RELAY,
                    baseUrl = relayDeviceUrl,
                    rttMs = relaySelection.rttMs,
                    reason = relaySelection.reason,
                )
            }

            val refresher: () -> E2eSession.E2eCredential? = {
                runCatching {
                    val latestAcct = accountStore?.load() ?: context?.let { QuayRemoteAccountStore(it).load() }
                    if (latestAcct == null || !latestAcct.isLoggedIn) {
                        null
                    } else {
                        val refreshed = runBlocking {
                            QuayRemoteClient(baseUrl = latestAcct.baseUrl).fetchTicket(latestAcct.sessionCookie, hostId)
                        }
                        if (refreshed.ok && refreshed.ticket.isNotBlank()) {
                            E2eSession.E2eCredential.Account(refreshed.ticket)
                        } else {
                            null
                        }
                    }
                }.getOrNull()
            }

            return ResolvedRoute(
                baseUrl = finalSelection.baseUrl.trimEnd('/'),
                route = finalSelection.route,
                rttMs = finalSelection.rttMs,
                reason = finalSelection.reason,
                credential = E2eSession.E2eCredential.Account(ticketRes.ticket),
                refresher = refresher,
            )
        }

        // 2. 手动网关 URL（局域网直连地址或自托管公网中继地址）+ 连接密码 / PSK
        val (cleanUrl, _) = normalizeGatewayUrlAndToken(entry.url)
        if (cleanUrl.isBlank()) {
            throw IOException("未配置网关地址或 QuayRemote 设备")
        }
        val cred: E2eSession.E2eCredential = when {
            explicitPsk.isNotBlank() -> E2eSession.E2eCredential.Psk(explicitPsk)
            explicitPw.isNotBlank() -> E2eSession.E2eCredential.Password(explicitPw)
            else -> throw IOException("网关连接缺少认证凭据：请绑定 QuayRemote 账号设备，或填写连接密码 / E2EE 密钥")
        }
        val hostPart = runCatching { URI(cleanUrl).host.orEmpty() }.getOrDefault("")
        val isLan = hostPart == "127.0.0.1" || hostPart.equals("localhost", ignoreCase = true) || EndpointSelector.isPrivateLanIp(hostPart)
        return ResolvedRoute(
            baseUrl = cleanUrl.trimEnd('/'),
            route = if (isLan) EndpointSelector.Route.LAN else EndpointSelector.Route.RELAY,
            rttMs = -1L,
            reason = if (isLan) "manual-lan" else "manual-relay",
            credential = cred,
            refresher = null,
        )
    }

    private fun buildHttpClient(session: E2eSession): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .addInterceptor(E2eHttpInterceptor(session))
        .apply {
            if (entry.allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    private fun buildWsClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .apply {
            if (entry.allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    /** 探测 `/__dsh/health`（用于连接诊断腿 1）。 */
    suspend fun checkHealth(): HealthProbe = withContext(Dispatchers.IO) {
        val conn = connect()
        val req = Request.Builder()
            .url("${conn.baseUrl}/__dsh/health")
            .get()
            .header("Cache-Control", "no-store")
            .build()
        runCatching {
            conn.e2eSession.rawClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                HealthProbe(
                    ok = resp.isSuccessful && obj?.get("ok")?.jsonPrimitive?.booleanOrNull != false,
                    statusCode = resp.code,
                    service = obj?.get("service")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    agentBridge = obj?.get("agentBridge")?.jsonPrimitive?.booleanOrNull == true,
                    viaLan = obj?.get("viaLan")?.jsonPrimitive?.booleanOrNull == true || conn.isLan,
                    detail = raw.take(160),
                )
            }
        }.getOrElse { e ->
            HealthProbe(ok = false, statusCode = 0, detail = e.message ?: e.javaClass.simpleName)
        }
    }

    /** 发起加密 JSON HTTP 请求（经 `/__dsh/e2e` 自动加密/解密与 401 续绑）。 */
    suspend fun requestJson(
        method: String,
        pathAndQuery: String,
        jsonBody: String? = null,
        bulk: Boolean = false,
        readTimeoutMs: Long = 35_000L,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpResult = withContext(Dispatchers.IO) {
        val conn = connect()
        val normalizedPath = if (pathAndQuery.startsWith("/")) pathAndQuery else "/$pathAndQuery"
        val reqBuilder = Request.Builder()
            .url("${conn.baseUrl}$normalizedPath")
            .header("Accept", "application/json")
        for ((k, v) in extraHeaders) {
            if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
        }
        if (bulk) {
            reqBuilder.header(E2eHttpInterceptor.HEADER_BULK_TRANSFER, "1")
        }
        if (method.equals("GET", ignoreCase = true)) {
            reqBuilder.get()
        } else {
            val payload = (jsonBody ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType())
            reqBuilder.method(method.uppercase(), payload)
        }
        val client = if (readTimeoutMs == 45_000L) {
            conn.httpClient
        } else {
            conn.httpClient.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build()
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            HttpResult(code = resp.code, bodyText = resp.body?.string().orEmpty())
        }
    }

    /** 读取宿主机能力快照（GET /__agent/capabilities）。 */
    suspend fun fetchCapabilities(): AgentGatewayCapabilities {
        val res = requestJson("GET", "/__agent/capabilities", readTimeoutMs = 15_000L)
        if (res.code == 404) {
            throw IOException("宿主机尚未升级支持 Agent 网关桥接（/__agent/capabilities 返回 404），请更新宿主机 dsh-remote 或运行 quayremote agent-host")
        }
        if (res.code !in 200..299) {
            throw IOException("读取宿主机能力失败（HTTP ${res.code}）：${res.bodyText.take(200)}")
        }
        val obj = runCatching { json.parseToJsonElement(res.bodyText).jsonObject }.getOrNull()
            ?: throw IOException("宿主机能力响应格式无效")
        return parseAgentGatewayCapabilities(obj)
    }

    /** 打开一条端到端加密业务 WebSocket（如 `/__agent/codex/rpc`、`/__agent/antigravity/stream`、`/__agent/hermes/api/ws`、`/__agent/pty`）。 */
    suspend fun openWebSocket(
        targetPathAndQuery: String,
        listener: E2eWebSocket.Listener,
        compress: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap(),
    ): E2eWebSocket {
        val conn = connect()
        val ws = E2eWebSocket(
            client = conn.wsClient,
            e2eSession = conn.e2eSession,
            targetPathAndQuery = targetPathAndQuery,
            extraHeaders = extraHeaders,
            listener = listener,
            compress = compress,
        )
        ws.connect()
        return ws
    }

    // ──────────────────────── 共享远端文件系统（支持 Linux / macOS / Windows） ────────────────────────

    suspend fun listHostDirectories(path: String?): LiveSession.HostDirectoryListing {
        val body = buildJsonObject {
            if (!path.isNullOrBlank()) put("path", path.trim())
        }.toString()
        val res = requestJson("POST", "/__agent/fs/dirs", body, readTimeoutMs = 20_000L)
        if (res.code !in 200..299) {
            throw IOException(extractErrorMessage(res.bodyText, "读取目录失败（HTTP ${res.code}）"))
        }
        val obj = json.parseToJsonElement(res.bodyText).jsonObject
        val resolvedPath = obj["path"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "/" }
        val home = obj["home"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val truncated = obj["truncated"]?.jsonPrimitive?.booleanOrNull == true
        val entries = (obj["entries"] as? JsonArray).orEmpty().mapNotNull { item ->
            val e = item as? JsonObject ?: return@mapNotNull null
            val name = e["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val fullPath = e["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (name.isBlank() || fullPath.isBlank()) return@mapNotNull null
            LiveSession.HostDirectoryEntry(
                name = name,
                path = fullPath,
                hidden = e["hidden"]?.jsonPrimitive?.booleanOrNull ?: name.startsWith("."),
            )
        }
        val crumbs = buildCrossPlatformCrumbs(resolvedPath)
        return LiveSession.HostDirectoryListing(
            path = resolvedPath,
            home = home,
            crumbs = crumbs,
            entries = entries,
            truncated = truncated,
        )
    }

    suspend fun createHostDirectory(parentPath: String, name: String): String {
        val body = buildJsonObject {
            put("parentPath", parentPath)
            put("name", name)
        }.toString()
        val res = requestJson("POST", "/__agent/fs/mkdir", body, readTimeoutMs = 20_000L)
        if (res.code !in 200..299) {
            throw IOException(extractErrorMessage(res.bodyText, "创建目录失败（HTTP ${res.code}）"))
        }
        val obj = json.parseToJsonElement(res.bodyText).jsonObject
        return obj["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("创建目录未返回路径")
    }

    suspend fun listRemoteFiles(path: String?): RemoteFileListing {
        val body = buildJsonObject {
            if (!path.isNullOrBlank()) put("path", path.trim())
        }.toString()
        val res = requestJson("POST", "/__agent/fs/list", body, readTimeoutMs = 20_000L)
        if (res.code !in 200..299) {
            throw IOException(extractErrorMessage(res.bodyText, "读取文件列表失败（HTTP ${res.code}）"))
        }
        val obj = json.parseToJsonElement(res.bodyText).jsonObject
        val resolvedPath = obj["path"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "/" }
        val home = obj["home"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val truncated = obj["truncated"]?.jsonPrimitive?.booleanOrNull == true
        val entries = (obj["entries"] as? JsonArray).orEmpty().mapNotNull { item ->
            val e = item as? JsonObject ?: return@mapNotNull null
            val name = e["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val fullPath = e["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (name.isBlank() || fullPath.isBlank()) return@mapNotNull null
            RemoteFileEntry(
                name = name,
                path = fullPath,
                isDir = e["isDir"]?.jsonPrimitive?.booleanOrNull == true,
                sizeBytes = e["sizeBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                modifiedEpochSec = e["modifiedEpochSec"]?.jsonPrimitive?.longOrNull ?: 0L,
                hidden = e["hidden"]?.jsonPrimitive?.booleanOrNull ?: name.startsWith("."),
            )
        }
        return RemoteFileListing(path = resolvedPath, home = home, entries = entries, truncated = truncated)
    }

    suspend fun readRemoteFileBytes(remotePath: String, maxBytes: Int = 512 * 1024): ByteArray = withContext(Dispatchers.IO) {
        val conn = connect()
        val body = buildJsonObject {
            put("path", remotePath)
            put("maxBytes", maxBytes)
        }.toString()
        val req = Request.Builder()
            .url("${conn.baseUrl}/__agent/fs/read")
            .header(E2eHttpInterceptor.HEADER_BULK_TRANSFER, "1")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        conn.httpClient.newCall(req).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) {
                throw IOException(extractErrorMessage(String(bytes, Charsets.UTF_8), "读取文件失败（HTTP ${resp.code}）"))
            }
            bytes
        }
    }

    suspend fun uploadAttachment(subdir: String, fileName: String, bytes: ByteArray): String {
        val body = buildJsonObject {
            put("subdir", subdir)
            put("fileName", fileName)
            put("dataBase64", Base64.getEncoder().encodeToString(bytes))
        }.toString()
        val res = requestJson(
            method = "POST",
            pathAndQuery = "/__agent/fs/upload",
            jsonBody = body,
            bulk = true,
            readTimeoutMs = 90_000L,
        )
        if (res.code !in 200..299) {
            throw IOException(extractErrorMessage(res.bodyText, "上传附件失败（HTTP ${res.code}）"))
        }
        val obj = json.parseToJsonElement(res.bodyText).jsonObject
        return obj["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("上传附件未返回远端路径")
    }

    /**
     * 打开宿主机交互式 PTY 终端（经 `/__dsh/ws` → `/__agent/pty`），返回与 SSH 完全一致的 [SshSession.PtyShell]。
     */
    suspend fun openPtyShell(cols: Int = 80, rows: Int = 24, cwd: String? = null): SshSession.PtyShell {
        val safeCols = cols.coerceIn(20, 300)
        val safeRows = rows.coerceIn(8, 120)
        val encodedCwd = cwd?.trim()?.takeIf { it.isNotBlank() }?.let { URLEncoder.encode(it, "UTF-8") }.orEmpty()
        val targetPath = buildString {
            append("/__agent/pty?cols=").append(safeCols).append("&rows=").append(safeRows)
            if (encodedCwd.isNotBlank()) append("&cwd=").append(encodedCwd)
        }

        val pipeIn = PipedInputStream(64 * 1024)
        val pipeOut = PipedOutputStream(pipeIn)
        val openDeferred = CompletableDeferred<Unit>()
        val closedFlag = AtomicBoolean(false)
        var wsRef: E2eWebSocket? = null

        val ws = openWebSocket(
            targetPathAndQuery = targetPath,
            compress = false,
            listener = object : E2eWebSocket.Listener {
                override fun onOpen(response: Response) {
                    if (!openDeferred.isCompleted) openDeferred.complete(Unit)
                }

                override fun onText(text: String) {
                    if (closedFlag.get()) return
                    runCatching {
                        pipeOut.write(text.toByteArray(Charsets.UTF_8))
                        pipeOut.flush()
                    }
                }

                override fun onBinary(bytes: ByteArray) {
                    if (closedFlag.get()) return
                    runCatching {
                        pipeOut.write(bytes)
                        pipeOut.flush()
                    }
                }

                override fun onClosed(code: Int, reason: String) {
                    closedFlag.set(true)
                    if (!openDeferred.isCompleted) {
                        openDeferred.completeExceptionally(IOException("远端终端已关闭：$reason"))
                    }
                    runCatching { pipeOut.close() }
                }

                override fun onFailure(error: Throwable, response: Response?) {
                    closedFlag.set(true)
                    if (!openDeferred.isCompleted) {
                        openDeferred.completeExceptionally(error)
                    }
                    runCatching { pipeOut.close() }
                }
            },
        )
        wsRef = ws

        withTimeout(15_000L) { openDeferred.await() }

        val writerOut = object : OutputStream() {
            override fun write(b: Int) {
                write(byteArrayOf(b.toByte()), 0, 1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (closedFlag.get() || len <= 0) return
                val slice = b.copyOfRange(off, off + len)
                wsRef?.sendText(String(slice, Charsets.UTF_8))
            }

            override fun close() {
                if (closedFlag.compareAndSet(false, true)) {
                    runCatching { wsRef?.close(1000, "pty-close") }
                    runCatching { pipeOut.close() }
                }
            }
        }

        return SshSession.PtyShell.custom(
            input = pipeIn,
            output = writerOut,
            onResize = { c, r ->
                if (!closedFlag.get()) {
                    wsRef?.sendText("""{"type":"resize","cols":$c,"rows":$r}""")
                }
            },
            isConnected = { !closedFlag.get() && (wsRef?.isOpen == true) },
            onClose = {
                closedFlag.set(true)
                runCatching { wsRef?.close(1000, "pty-close") }
                runCatching { pipeOut.close() }
            },
        )
    }

    fun close() {
        val prev = synchronized(connectLock) {
            val cur = active
            active = null
            cur
        }
        if (prev != null) shutdownClients(prev)
    }

    private fun shutdownClients(conn: ConnectedGateway) {
        runCatching { conn.httpClient.connectionPool.evictAll() }
        runCatching { conn.httpClient.dispatcher.executorService.shutdown() }
        runCatching { conn.wsClient.connectionPool.evictAll() }
        runCatching { conn.wsClient.dispatcher.executorService.shutdown() }
        runCatching { conn.e2eSession.rawClient.connectionPool.evictAll() }
        runCatching { conn.e2eSession.bulkRawClient.connectionPool.evictAll() }
    }

    private fun extractErrorMessage(body: String, fallback: String): String {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        return obj?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: obj?.get("error")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: fallback
    }

    companion object {
        internal fun parseAgentGatewayCapabilities(obj: JsonObject): AgentGatewayCapabilities {
            val agy = obj["antigravity"] as? JsonObject
            val codex = obj["codex"] as? JsonObject
            val hermes = obj["hermes"] as? JsonObject
            val screens = obj["screens"] as? JsonObject
            return AgentGatewayCapabilities(
                protocolVersion = obj["protocolVersion"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1,
                platform = obj["platform"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                home = obj["home"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                ptyMode = obj["ptyMode"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "pty" },
                antigravityAvailable = agy?.get("available")?.jsonPrimitive?.booleanOrNull == true,
                antigravityRunning = agy?.get("running")?.jsonPrimitive?.booleanOrNull == true,
                antigravityTransportMode = agy?.get("transportMode")?.jsonPrimitive?.contentOrNull.orEmpty(),
                antigravityLsVersion = agy?.get("lsVersion")?.jsonPrimitive?.contentOrNull.orEmpty(),
                codexAvailable = codex?.get("available")?.jsonPrimitive?.booleanOrNull == true,
                codexTransportMode = codex?.get("transportMode")?.jsonPrimitive?.contentOrNull.orEmpty(),
                codexDaemonReused = codex?.get("daemonReused")?.jsonPrimitive?.booleanOrNull == true,
                hermesAvailable = hermes?.get("available")?.jsonPrimitive?.booleanOrNull == true,
                hermesRunning = hermes?.get("running")?.jsonPrimitive?.booleanOrNull == true,
                hermesTransportMode = hermes?.get("transportMode")?.jsonPrimitive?.contentOrNull.orEmpty(),
                hermesCodeVersion = hermes?.get("codeVersion")?.jsonPrimitive?.contentOrNull.orEmpty(),
                hermesAuthMode = hermes?.get("authMode")?.jsonPrimitive?.contentOrNull.orEmpty(),
                hermesAuthConfigured = hermes?.get("authConfigured")?.jsonPrimitive?.booleanOrNull == true,
                hermesUsername = hermes?.get("username")?.jsonPrimitive?.contentOrNull.orEmpty(),
                hostScreenAvailable = screens?.get("hostScreen")?.jsonPrimitive?.booleanOrNull == true,
                hostScreenEnabled = screens?.get("hostScreenEnabled")?.jsonPrimitive?.booleanOrNull == true,
                virtualScreenAvailable = screens?.get("virtualScreen")?.jsonPrimitive?.booleanOrNull == true,
                dshAvailable = obj["dshAvailable"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }

        /** 同时兼容 POSIX `/a/b/c` 与 Windows `C:\Users\alice`、`__drives__` 盘符视图的面包屑。 */
        internal fun buildCrossPlatformCrumbs(path: String): List<LiveSession.HostDirectoryCrumb> {
            val p = path.trim()
            if (p.isBlank() || p == "/" || p == "__drives__") {
                return listOf(LiveSession.HostDirectoryCrumb("/", "/"))
            }
            if (p.length >= 2 && p[0].isLetter() && p[1] == ':') {
                val drive = "${p[0].uppercaseChar()}:\\"
                val crumbs = mutableListOf(
                    LiveSession.HostDirectoryCrumb("磁盘", "/"),
                    LiveSession.HostDirectoryCrumb(drive, drive),
                )
                val rest = p.substring(2).trimStart('\\', '/')
                var acc = drive.trimEnd('\\')
                for (seg in rest.split('\\', '/')) {
                    if (seg.isBlank()) continue
                    acc = "$acc\\$seg"
                    crumbs += LiveSession.HostDirectoryCrumb(seg, acc)
                }
                return crumbs
            }
            return RemoteDirectoryBrowser.buildCrumbs(p)
        }
    }
}
