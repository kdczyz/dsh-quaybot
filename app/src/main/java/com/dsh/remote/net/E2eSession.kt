package com.dsh.remote.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.SecretKeySpec

/**
 * 单个远程网关的端到端加密（E2EE v2）会话管理器。
 *
 * 特性：
 * - 自动探测 `/__dsh/handshake`，支持 PSK（`#k=`）与零知识连接密码（PBKDF2+HMAC，明文密码永不上网）；
 * - 强制绑定每网关唯一 `tunnelId`（v2 域分离），不同网关间密文与密钥完全隔离；
 * - 线程安全：双检锁避免并发请求重复握手，401 时按 sid 原子失效并自动重绑；
 * - 支持服务端 PSK 轮换 `renew` 回调持久化。
 */
class E2eSession(
    rawBaseUrl: String,
    @Volatile var credential: E2eCredential,
    private val hostHeader: String? = null,
    private val allowInsecureTls: Boolean = false,
    private val onPskRenewed: ((newPsk: String, kid: String?) -> Unit)? = null,
    /**
     * 凭据续期回调（例如 QuayRemote 账号免密一次性 ticket 过期时自动换取新票据）。
     * 在账号票据临期或 `/__dsh/bind` 返回 `invalid_account_ticket` 时由底层自动调用，
     * 避免重连与 HTTP 401 续绑死循环。
     */
    private val credentialRefresher: (() -> E2eCredential?)? = null,
    /**
     * 可选的远端设备身份固定（Pinning）校验器。
     * 返回 null 表示信任；返回非空错误文案时立即拒绝握手绑定（PEER_IDENTITY_MISMATCH / DEVICE_REVOKED）。
     */
    private val identityPinVerifier: ((tunnelId: String?, fingerprint: String?, spk: String, kid: String) -> String?)? = null,
) {
    sealed class E2eCredential {
        data class Psk(val psk: String) : E2eCredential()
        data class Password(val password: String) : E2eCredential()
        /** 账号免密绑定：ticket 由 quayremote 登录后签发，bindKey = SHA256(ticket)。 */
        data class Account(val ticket: String) : E2eCredential()
    }

    sealed class BindResult {
        data class Success(val session: ActiveSession) : BindResult()
        /** 远端不是 dsh-remote（或不支持零知识口令且非严格模式），允许兼容回退。 */
        data class Unsupported(val reason: String) : BindResult()
        data class AuthRejected(val reason: String) : BindResult()
        data class Failed(val reason: String) : BindResult()
    }

    class ActiveSession(
        val sid: String,
        val sidBytes: ByteArray,
        val tunnelId: String?,
        val protoVersion: Int,
        val authMode: String,
        val c2sKey: ByteArray,
        val s2cKey: ByteArray,
        val pskKid: String?,
    ) {
        private val c2sSeq = AtomicLong(0L)
        // 同一 E2EE 会话下 HTTP 大文件下载流与 DshMux WebSocket 共享服务端单调 s2c 序号；
        // 旧值 1024 仅容忍 ~16MB 并发帧，下载 APK/ZIP 时极易把并发 WS 帧顶出窗口触发误断连。
        // 扩大到 65536（仅占 64KB 内存，可容忍 >1GB 并发在途帧）彻底消除大文件下载引发的假重放断连。
        private val s2cWindow = E2eCrypto.ReplayWindow(65536)
        private val c2sKeySpec = SecretKeySpec(c2sKey, "AES")
        private val s2cKeySpec = SecretKeySpec(s2cKey, "AES")
        private val c2sAad: ByteArray = E2eCrypto.frameAadExtra(
            "c2s",
            if (protoVersion >= E2eCrypto.PROTO_VERSION_V2) tunnelId else null,
        )
        private val s2cAad: ByteArray = E2eCrypto.frameAadExtra(
            "s2c",
            if (protoVersion >= E2eCrypto.PROTO_VERSION_V2) tunnelId else null,
        )

        fun nextSeq(): Long = c2sSeq.getAndIncrement()

        fun sealC2s(type: Byte, plaintext: ByteArray): ByteArray =
            E2eCrypto.sealFrame(
                key = c2sKey,
                sid = sidBytes,
                seq = nextSeq(),
                type = type,
                plaintext = plaintext,
                aadExtra = c2sAad,
                keySpec = c2sKeySpec,
            )

        fun openS2c(frame: ByteArray): E2eCrypto.OpenedFrame {
            val opened = E2eCrypto.openFrame(
                key = s2cKey,
                sid = sidBytes,
                frame = frame,
                aadExtra = s2cAad,
                keySpec = s2cKeySpec,
            )
            if (!s2cWindow.accept(opened.seq)) {
                throw SecurityException("replayed or out-of-window s2c frame seq=${opened.seq}")
            }
            return opened
        }
    }

    val baseUrl: String = rawBaseUrl.trimEnd('/')
    val origin: String = computeOrigin(baseUrl)
    val basePathPrefix: String = computePathPrefix(baseUrl)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    @Volatile
    private var active: ActiveSession? = null

    /** 会话成功换绑新 sid 时的通知钩子（用于同步唤醒 DshMux 切离旧 sid 的僵尸 WS）。 */
    @Volatile
    var onSessionRebound: ((oldSid: String?, newSid: String) -> Unit)? = null

    @Volatile
    var lastTunnelId: String? = null
        private set

    @Volatile
    var lastFingerprint: String? = null
        private set

    @Volatile
    var serverStrictMode: Boolean = false
        private set

    /** 专用于 E2E 控制面与交互式 `/__dsh/e2e` RPC 的底层客户端（高并发上限，与大文件下载完全隔离）。 */
    val rawClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 32
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        // 总超时：握手/绑定是同步调用，必须硬性封顶；否则一次卡死会把上层重连循环整体钉住。
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .apply {
            if (allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    /**
     * 专用于大文件/文件夹 ZIP 传输的独立底层客户端：
     * 拥有独立的 Dispatcher 与 ConnectionPool（独立 TCP/HTTP2 物理连接），
     * 避免下载流占满交互式 RPC 与握手请求的 HTTP/2 连接流控窗口。
     */
    val bulkRawClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        })
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(0L, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .apply {
            if (allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    fun current(): ActiveSession? = active

    fun isActive(): Boolean = active != null

    fun invalidate(expectedSid: String? = null) {
        synchronized(lock) {
            if (expectedSid == null || active?.sid == expectedSid) {
                active = null
            }
        }
    }

    fun applyRenewal(newPsk: String, kid: String?) {
        if (newPsk.isBlank()) return
        if (credential is E2eCredential.Psk) {
            credential = E2eCredential.Psk(newPsk)
        }
        runCatching { onPskRenewed?.invoke(newPsk, kid) }
    }

    fun ensureBound(client: OkHttpClient = rawClient): BindResult {
        active?.let { return BindResult.Success(it) }
        synchronized(lock) {
            active?.let { return BindResult.Success(it) }
            return handshakeAndBindLocked(client)
        }
    }

    fun rebind(failedSid: String?, client: OkHttpClient = rawClient): BindResult {
        var oldSid: String? = null
        val res = synchronized(lock) {
            if (failedSid != null && active != null && active?.sid != failedSid) {
                return BindResult.Success(active!!)
            }
            oldSid = active?.sid ?: failedSid
            active = null
            handshakeAndBindLocked(client, allowCredentialRefresh = true)
        }
        if (res is BindResult.Success && res.session.sid != oldSid) {
            runCatching { onSessionRebound?.invoke(oldSid, res.session.sid) }
        }
        return res
    }

    private fun handshakeAndBindLocked(
        client: OkHttpClient,
        allowCredentialRefresh: Boolean = true,
    ): BindResult {
        // 账号票据临近过期（剩余不足 2 分钟）时提前静默换票，避免握手/重连撞上 401
        val initialCred = credential
        if (allowCredentialRefresh &&
            initialCred is E2eCredential.Account &&
            isAccountTicketNearExpiry(initialCred.ticket)
        ) {
            val refreshed = runCatching { credentialRefresher?.invoke() }.getOrNull()
            if (refreshed != null) {
                credential = refreshed
            }
        }
        val hsReq = Request.Builder()
            .url("$baseUrl/__dsh/handshake")
            .get()
            .header("Cache-Control", "no-store")
            .also { if (!hostHeader.isNullOrBlank()) it.header("Host", hostHeader) }
            .build()

        val challenge: JsonObject = try {
            client.newCall(hsReq).execute().use { resp ->
                if (resp.code == 404 || resp.code == 405) {
                    return BindResult.Unsupported("gateway does not expose /__dsh/handshake (${resp.code})")
                }
                if (!resp.isSuccessful) {
                    return BindResult.Failed("handshake HTTP ${resp.code}")
                }
                val text = resp.body?.string().orEmpty()
                json.parseToJsonElement(text).jsonObject
            }
        } catch (e: Exception) {
            return BindResult.Failed("handshake failed: ${e.message ?: e.javaClass.simpleName}")
        }

        val kid = challenge["kid"]?.jsonPrimitive?.content.orEmpty()
        val spk = challenge["spk"]?.jsonPrimitive?.content.orEmpty()
        val nonce = challenge["nonce"]?.jsonPrimitive?.content.orEmpty()
        if (kid.isBlank() || spk.isBlank() || nonce.isBlank()) {
            return BindResult.Unsupported("invalid handshake payload")
        }

        val protoMax = challenge["protoMax"]?.jsonPrimitive?.intOrNull ?: 1
        val tunnelId = challenge["tunnelId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val strict = challenge["e2eStrict"]?.jsonPrimitive?.booleanOrNull ?: false
        val fingerprint = challenge["fingerprint"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        // 新版宿主机在握手响应里声明支持的认证模式；缺省视为老版本宿主机，不据此拦截。
        val authModes: List<String>? = (challenge["authModes"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it.isNotEmpty() }
        identityPinVerifier?.invoke(tunnelId, fingerprint, spk, kid)?.let { pinError ->
            return BindResult.AuthRejected(pinError)
        }
        serverStrictMode = strict
        lastTunnelId = tunnelId
        lastFingerprint = fingerprint

        val useV2 = protoMax >= E2eCrypto.PROTO_VERSION_V2 && !tunnelId.isNullOrBlank()
        val cred = credential
        val authMode: String
        val secretKey: ByteArray

        when (cred) {
            is E2eCredential.Psk -> {
                authMode = "psk"
                secretKey = try {
                    E2eCrypto.unb64u(cred.psk)
                } catch (e: Exception) {
                    return BindResult.AuthRejected("无效的端到端密钥 (#k=)")
                }
            }
            is E2eCredential.Password -> {
                val pwKdf = challenge["pwKdf"] as? JsonObject
                if (!useV2 || pwKdf == null) {
                    return if (strict) {
                        BindResult.Failed("网关开启了严格零知识模式但未启用零知识密码认证")
                    } else {
                        BindResult.Unsupported("gateway does not advertise v2 password E2EE")
                    }
                }
                authMode = "password"
                val iterations = pwKdf["iterations"]?.jsonPrimitive?.intOrNull ?: E2eCrypto.DEFAULT_PW_KDF_ITERATIONS
                val saltOverride = pwKdf["salt"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                secretKey = E2eCrypto.derivePasswordKey(cred.password, tunnelId!!, iterations, saltOverride)
            }
            is E2eCredential.Account -> {
                // 账号票据绑定：必须用 v2（绑定 hostId），bindKey = SHA256(ticket ASCII)
                if (!useV2) {
                    return BindResult.Unsupported("gateway does not support v2 account binding")
                }
                // 宿主机未配置 accountTicketSecret 时不会声明 account 模式。
                // 此时继续 bind 只会收到 401 invalid_account_ticket，并被误报成账号登录过期。
                if (authModes != null && "account" !in authModes) {
                    return BindResult.Unsupported("宿主机未启用账号免密绑定，请在宿主机更新插件并重新绑定账号")
                }
                authMode = "account"
                secretKey = E2eCrypto.sha256(cred.ticket.toByteArray(Charsets.US_ASCII))
            }
        }

        val keyPair = E2eCrypto.generateEcKeyPair()
        val cpk = E2eCrypto.spkiB64u(keyPair)
        val proof = E2eCrypto.bindProof(
            secretKey = secretKey,
            kid = kid,
            spk = spk,
            cpk = cpk,
            nonceB64 = nonce,
            tunnelId = if (useV2) tunnelId else null,
            auth = authMode,
        )

        val bindBodyJson = buildJsonObject {
            put("v", if (useV2) E2eCrypto.PROTO_VERSION_V2 else E2eCrypto.PROTO_VERSION_V1)
            if (useV2) {
                put("auth", authMode)
                put("tunnelId", tunnelId!!)
            }
            if (cred is E2eCredential.Account) put("ticket", cred.ticket)
            put("kid", kid)
            put("cpk", cpk)
            put("nonce", nonce)
            put("proof", E2eCrypto.b64u(proof))
        }.toString()

        val bindReq = Request.Builder()
            .url("$baseUrl/__dsh/bind")
            .post(bindBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Origin", origin)
            .header("Cache-Control", "no-store")
            .also { if (!hostHeader.isNullOrBlank()) it.header("Host", hostHeader) }
            .build()

        val bindRespJson: JsonObject = try {
            client.newCall(bindReq).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 429) {
                    val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    val sec = obj?.get("retryAfterSec")?.jsonPrimitive?.intOrNull ?: 30
                    val hint = obj?.get("hint")?.jsonPrimitive?.content ?: "密码错误次数过多，请等待 ${sec} 秒后再试"
                    return BindResult.AuthRejected(hint)
                }
                if (resp.code == 401) {
                    val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    val errCode = obj?.get("error")?.jsonPrimitive?.content
                    val hint = obj?.get("hint")?.jsonPrimitive?.content
                    // 握手挑战是一次性的：抖动导致响应丢失/重试时重新握手即可，与账号认证无关。
                    if (errCode == "challenge_expired") {
                        if (allowCredentialRefresh) {
                            return handshakeAndBindLocked(client, allowCredentialRefresh = false)
                        }
                        return BindResult.Failed("握手挑战已过期，请稍后重试")
                    }
                    if (cred is E2eCredential.Account && errCode == "invalid_account_ticket") {
                        // 先透明换一次新票；若新票仍被宿主机拒绝，说明是宿主机验票配置不匹配，
                        // 不是手机账号会话过期，不能返回 AuthRejected 触发“重新登录”弹窗。
                        if (allowCredentialRefresh) {
                            val refreshed = runCatching { credentialRefresher?.invoke() }.getOrNull()
                            if (refreshed != null) {
                                credential = refreshed
                                return handshakeAndBindLocked(client, allowCredentialRefresh = false)
                            }
                        }
                        return BindResult.Failed(
                            "宿主机拒绝了账号票据（invalid_account_ticket），请确认宿主机已重新绑定账号并配置验票密钥",
                        )
                    }
                    val msg = when {
                        !hint.isNullOrBlank() -> hint
                        errCode == "bad_connect_password" -> "连接密码错误"
                        errCode == "invalid_account_ticket" -> "账号票据无效或已过期"
                        else -> "端到端加密密钥被拒绝（可能已轮换）"
                    }
                    return BindResult.AuthRejected(msg)
                }
                if (resp.code == 403) {
                    val errCode = runCatching { json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
                    val msg = when (errCode) {
                        "tunnel_mismatch" -> "隧道身份不匹配，已拦截跨隧道连接"
                        "account_ticket_host_mismatch" -> "账号票据与设备不匹配，请重新选择设备"
                        else -> "绑定被策略拒绝 (403)"
                    }
                    return BindResult.Failed(msg)
                }
                if (!resp.isSuccessful) {
                    return BindResult.Failed("bind HTTP ${resp.code}: ${text.take(120)}")
                }
                json.parseToJsonElement(text).jsonObject
            }
        } catch (e: Exception) {
            return BindResult.Failed("bind failed: ${e.message ?: e.javaClass.simpleName}")
        }

        val sid = bindRespJson["sid"]?.jsonPrimitive?.content.orEmpty()
        if (sid.isBlank()) return BindResult.Failed("bind response missing sid")
        val sidBytes = E2eCrypto.unb64u(sid)
        val negotiatedTunnelId = if (useV2) (bindRespJson["tunnelId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: tunnelId) else null
        val negotiatedProto = if (useV2) E2eCrypto.PROTO_VERSION_V2 else E2eCrypto.PROTO_VERSION_V1
        val pskKid = bindRespJson["pskKid"]?.jsonPrimitive?.content

        val shared = E2eCrypto.sharedSecret(keyPair.private, spk)
        val derived = E2eCrypto.deriveKeys(
            secret = shared,
            salt = E2eCrypto.unb64u(nonce),
            kid = kid,
            spk = spk,
            cpk = cpk,
            sessionId = sidBytes,
            tunnelId = negotiatedTunnelId,
        )

        val session = ActiveSession(
            sid = sid,
            sidBytes = sidBytes,
            tunnelId = negotiatedTunnelId,
            protoVersion = negotiatedProto,
            authMode = authMode,
            c2sKey = derived.c2s,
            s2cKey = derived.s2c,
            pskKid = pskKid,
        )
        active = session
        return BindResult.Success(session)
    }

    /** 检查一个完整 HTTP(S) URL 是否属于本 E2EE 网关（且不是 `/__dsh/` 控制面）。 */
    fun shouldEncryptUrl(rawUrl: String): Boolean {
        val u = rawUrl.trim()
        if (!u.startsWith(baseUrl, ignoreCase = true)) return false
        val rel = relativePathAndQuery(u) ?: return false
        return !rel.startsWith("/__dsh/") && rel != "/__dsh"
    }

    /** 将完整 URL 转换为相对网关根的路径 + query（如 `/botmode/api/state?x=1`）。 */
    fun relativePathAndQuery(rawUrl: String): String? {
        val u = rawUrl.trim()
        if (!u.startsWith(baseUrl, ignoreCase = true)) return null
        val rest = u.substring(baseUrl.length)
        if (rest.isEmpty()) return "/"
        if (rest.startsWith("/")) return rest
        if (rest.startsWith("?")) return "/$rest"
        return null
    }

    fun wsEndpointUrl(): String {
        val wsBase = when {
            baseUrl.startsWith("https://", ignoreCase = true) -> "wss://" + baseUrl.substring(8)
            baseUrl.startsWith("http://", ignoreCase = true) -> "ws://" + baseUrl.substring(7)
            else -> baseUrl
        }
        return "$wsBase/__dsh/ws"
    }

    fun wsRelativePath(wsUrl: String): String? {
        val httpEquiv = when {
            wsUrl.startsWith("wss://", ignoreCase = true) -> "https://" + wsUrl.substring(6)
            wsUrl.startsWith("ws://", ignoreCase = true) -> "http://" + wsUrl.substring(5)
            else -> wsUrl
        }
        return relativePathAndQuery(httpEquiv)
    }

    companion object {
        /**
         * 判断账号免密票据（`<base64url(email|hostId|expMs|nonce)>.<sig>`）是否已过期或临近过期。
         * 解析失败时返回 false（交由远端 bind 校验）。
         */
        internal fun isAccountTicketNearExpiry(
            ticket: String,
            nowMs: Long = System.currentTimeMillis(),
            skewMs: Long = 120_000L,
        ): Boolean {
            val payloadB64 = ticket.substringBefore('.', "")
            if (payloadB64.isBlank()) return true
            val decoded = runCatching { String(E2eCrypto.unb64u(payloadB64), Charsets.UTF_8) }.getOrNull() ?: return false
            val expMs = decoded.split('|').getOrNull(2)?.toLongOrNull() ?: return false
            return expMs - nowMs <= skewMs
        }

        private fun computeOrigin(baseUrl: String): String = runCatching {
            val uri = URI(baseUrl)
            val scheme = (uri.scheme ?: "https").lowercase()
            val host = uri.host ?: return@runCatching baseUrl
            val port = uri.port
            val isDefault = port <= 0 || (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            if (isDefault) "$scheme://$host" else "$scheme://$host:$port"
        }.getOrDefault(baseUrl)

        private fun computePathPrefix(baseUrl: String): String = runCatching {
            val path = URI(baseUrl).rawPath.orEmpty().trimEnd('/')
            path
        }.getOrDefault("")
    }
}
