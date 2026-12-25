package com.dsh.remote.quayremote

import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * QuayRemote 账号登录与设备发现的纯数据层。
 *
 * QuayRemote（https://quaybot.cc.cd）是 DSH 自建直连中转网关：用户用「中转账号」登录，
 * 一个账号下可绑定多台宿主机设备（hostId 形如 `账号/remoteN`）。本文件只负责：
 * - 解析中转网关返回的登录结果 / 设备列表；
 * - 从 WebView 的 Cookie 串里取出会话令牌 `dsh_hub_user`；
 * - 把一台设备映射为 App 可直接使用的「设备入口 URL」。
 *
 * 这里全部是纯逻辑、无 Android 依赖，便于单测锁定契约。
 */
object QuayRemoteModels {

    const val DEFAULT_BASE_URL = "https://quaybot.cc.cd"
    val BACKUP_BASE_URLS: List<String> = listOf(
        "https://quay.us.ci",
        "https://quay.bot.cd",
        "https://quay.new.tg",
        "https://quay.ccwu.cc",
        "https://quay.kz.ci",
        "https://quay.xyz.ci",
        "https://quay.pc.ci",
        "https://quay.nl0.net",
    )
    val ALL_BASE_URLS: List<String> = listOf(DEFAULT_BASE_URL) + BACKUP_BASE_URLS
    const val SESSION_COOKIE_NAME = "dsh_hub_user"

    /** 会话 Cookie 名（兼容中转网关可能使用的别名）。 */
    private val SESSION_COOKIE_NAMES = listOf(SESSION_COOKIE_NAME, "dsh-auth-gw-user")

    internal val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 宿主机在同账号下上报的局域网候选直连端点（仅同账号可见）。 */
    @Serializable
    data class LanEndpoint(
        val ip: String,
        val port: Int,
        val proto: String = "http",
        val family: Int = 4,
        val cidr: String = "",
        val iface: String = "",
    ) {
        fun baseUrl(): String {
            val host = if (ip.contains(":") && !ip.startsWith("[")) "[$ip]" else ip
            return "${proto.lowercase()}://$host:$port"
        }
    }

    /** 一台中转设备（对应网关 `/api/account/hosts` 返回的一条 host）。 */
    @Serializable
    data class Host(
        val hostId: String,
        @SerialName("deviceName") val deviceName: String = "",
        val label: String = "",
        val agentType: String = "",
        val publicUrl: String = "",
        val entryUrl: String = "",
        val online: Boolean = false,
        val agentConns: Int = 0,
        val disabled: Boolean = false,
        val e2eKid: String = "",
        val e2eFingerprint: String = "",
        val lanEndpoints: List<LanEndpoint> = emptyList(),
    ) {
        /** 设备展示名：优先用户自定义 label，其次 deviceName，最后 hostId。 */
        val displayName: String
            get() = label.ifBlank { deviceName }.ifBlank { hostId }

        /** 规范化后的 Agent 类型（dsh / antigravity / codex / hermes，旧版中继为空）。 */
        val normalizedAgentType: String
            get() = agentType.trim().lowercase()

        /** 仅当远端隧道实际在线且未被禁用时，视为已启动并分配的有效 remote。 */
        val isActiveAssignedRemote: Boolean
            get() = online && !disabled

        /** 对应 Quay 客户端连接类型（未返回 agentType 时默认视为 DSH 网关）。 */
        val connectionKind: ConnectionKind
            get() = when (normalizedAgentType) {
                "antigravity" -> ConnectionKind.ANTIGRAVITY
                "codex" -> ConnectionKind.CODEX
                "hermes" -> ConnectionKind.HERMES
                else -> ConnectionKind.GATEWAY
            }

        /** 用于 UI 角标展示的 Agent 标签。 */
        val agentLabel: String
            get() = when (normalizedAgentType) {
                "dsh" -> "DSH"
                "antigravity" -> "Antigravity"
                "codex" -> "Codex"
                "hermes" -> "Hermes"
                else -> ""
            }

        /** App 连接用的设备入口：中转根 URL + hostId（`<账号>/remoteN`）。 */
        val entryPath: String get() = "/$hostId"
    }

    /**
     * 过滤出当前已启动并由登录账号分配的有效 remote：
     * - 严格只保留 `online && !disabled`；
     * - 若指定 `expectedAgentType`，优先精确匹配，同时兼容未返回 `agentType` 的旧版中继。
     */
    fun filterActiveRemotes(
        hosts: List<Host>,
        expectedAgentType: String = "",
    ): List<Host> {
        val expected = expectedAgentType.trim().lowercase()
        return hosts
            .filter { host ->
                host.isActiveAssignedRemote && (
                    expected.isBlank() ||
                        host.normalizedAgentType.isBlank() ||
                        host.normalizedAgentType == expected
                    )
            }
            .sortedWith(compareBy<Host> { it.displayName.lowercase() }.thenBy { it.hostId.lowercase() })
    }

    /**
     * 构造连接列表实际展示的条目：
     * - 已登录 QuayRemote 账号时，只显示当前账号下已启动且在线（`online && !disabled`）的 remote；
     *   若本地已有同 `accountHostId` 条目则复用（保留 Hermes 账号密码 / 工作目录等配置），
     *   否则按 `agentType` 自动投影出对应类型的条目。
     * - 未登录 QuayRemote 账号时，隐藏遗留的 `accountHostId` 账号条目，保留本机/SSH/手动条目。
     */
    fun buildVisibleConnectionEntries(
        savedEntries: List<GatewayEntry>,
        accountLoggedIn: Boolean,
        accountBaseUrl: String,
        remoteHosts: List<Host>,
        remoteHostsLoaded: Boolean,
    ): List<GatewayEntry> {
        if (!accountLoggedIn) {
            return savedEntries.filter { it.accountHostId.isBlank() }
        }
        if (!remoteHostsLoaded) {
            return emptyList()
        }
        val cleanBase = normalizeBaseUrl(accountBaseUrl)
        val savedByHostId = savedEntries
            .filter { it.accountHostId.isNotBlank() }
            .associateBy { it.accountHostId.trim().trim('/').lowercase() }
        return filterActiveRemotes(remoteHosts).map { host ->
            val key = host.hostId.trim().trim('/').lowercase()
            val existing = savedByHostId[key]
            val deviceUrl = host.entryUrl.ifBlank { host.publicUrl }.ifBlank { buildDeviceUrl(cleanBase, host) }
            if (existing != null) {
                val upgradedKind = if (host.normalizedAgentType.isNotBlank() && existing.kind == ConnectionKind.GATEWAY) {
                    host.connectionKind
                } else {
                    existing.kind
                }
                val upgradedTransport = if (upgradedKind == ConnectionKind.GATEWAY) {
                    existing.remoteTransport
                } else {
                    REMOTE_TRANSPORT_GATEWAY
                }
                existing.copy(
                    kind = upgradedKind,
                    name = existing.name.ifBlank { host.displayName },
                    url = deviceUrl.ifBlank { existing.url },
                    accountHostId = host.hostId,
                    remoteTransport = upgradedTransport,
                    hermesMode = if (upgradedKind == ConnectionKind.HERMES) "relay" else existing.hermesMode,
                    hermesScreenHostId = if (upgradedKind == ConnectionKind.HERMES) {
                        existing.hermesScreenHostId.ifBlank { host.hostId }
                    } else {
                        existing.hermesScreenHostId
                    },
                )
            } else {
                val kind = host.connectionKind
                GatewayEntry(
                    id = "remote:$key",
                    kind = kind,
                    name = host.displayName,
                    url = deviceUrl,
                    accountHostId = host.hostId,
                    remoteTransport = if (kind == ConnectionKind.GATEWAY) "" else REMOTE_TRANSPORT_GATEWAY,
                    hermesMode = if (kind == ConnectionKind.HERMES) "relay" else "",
                    hermesScreenHostId = if (kind == ConnectionKind.HERMES) host.hostId else "",
                )
            }
        }
    }

    /** `GET /api/v1/routing/hosts/{hostId}` 动态网关发现响应。 */
    @Serializable
    data class RoutingHostResponse(
        val ok: Boolean = false,
        val hostId: String = "",
        val gatewayId: String = "self",
        val apiUrl: String = "",
        val wsUrl: String = "",
        val fallbacks: List<String> = emptyList(),
        val turnAvailable: Boolean = false,
        val ttlMs: Long = 300_000L,
    )

    /** `GET /api/v1/turn/credentials` 中的 ICE 服务器配置。 */
    @Serializable
    data class IceServerConfig(
        val urls: List<String> = emptyList(),
        val username: String = "",
        val credential: String = "",
    )

    /** `GET /api/v1/turn/credentials` 短期 TURN 凭证响应。 */
    @Serializable
    data class TurnCredentialsResponse(
        val ok: Boolean = false,
        val username: String = "",
        val credential: String = "",
        val ttlSeconds: Int = 300,
        val expiresAt: Long = 0L,
        val iceServers: List<IceServerConfig> = emptyList(),
    )

    /** 简单成败结果（发验证码等）。 */
    data class SimpleResult(val ok: Boolean, val error: String? = null)

    fun parseSimpleResult(httpCode: Int, raw: String?, okMessage: String): SimpleResult {
        if (raw.isNullOrBlank()) return SimpleResult(false, "网络请求失败")
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return SimpleResult(false, "响应格式错误")
        val ok = obj["ok"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true && httpCode in 200..299
        if (ok) return SimpleResult(true, null)
        val msg = obj["message"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val err = obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        return SimpleResult(false, mapError(err, msg) ?: okMessage)
    }

    private fun mapError(err: String?, msg: String?): String? = when (err) {
        "invalid_email" -> "请输入有效的电子邮箱地址"
        "email_exists" -> "该邮箱已注册，请直接登录"
        "email_not_found" -> "该邮箱尚未注册，请先注册"
        "code_cooldown" -> msg ?: "验证码发送过于频繁，请稍后再试"
        "invalid_code", "code_expired" -> "验证码错误或已过期"
        "smtp_not_configured", "smtp_send_failed" -> "邮件服务暂不可用，请稍后重试"
        "password_mismatch" -> "两次输入的密码不一致"
        "invalid_app_key" -> "客户端凭据无效，请更新 App"
        else -> msg ?: err
    }

    /** `/api/auth/app-login` 的登录结果。 */
    data class LoginResult(
        val ok: Boolean,
        val email: String,
        val sessionCookie: String,
        val hosts: List<Host>,
        val error: String? = null,
    )

    /**
     * 解析 `/api/auth/app-login` 的 JSON。
     * 成功时 user.email / user.hosts 有值；失败时带 error + message。
     */
    fun parseLoginResponse(raw: String?, setCookie: String?): LoginResult {
        if (raw.isNullOrBlank()) return LoginResult(false, "", "", emptyList(), "响应为空")
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return LoginResult(false, "", "", emptyList(), "响应格式错误")
        val ok = obj["ok"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
        val error = obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val message = obj["message"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (!ok) {
            val code = when (error) {
                "invalid_app_key" -> "客户端凭据无效，请更新 App"
                "too_many_attempts" -> message ?: "登录失败次数过多，请稍后重试"
                "invalid_credentials" -> "邮箱或密码错误"
                "account_disabled" -> "该账号已被禁用"
                else -> message ?: error ?: "登录失败"
            }
            return LoginResult(false, "", "", emptyList(), code)
        }
        val user = obj["user"] as? JsonObject
        val email = user?.get("email")?.jsonPrimitive?.content.orEmpty()
        // 登录响应里设备列表嵌在 user.hosts，复用的解析函数只读顶层 hosts，这里单独取。
        val hostsObj = kotlinx.serialization.json.buildJsonObject {
            put("ok", kotlinx.serialization.json.JsonPrimitive(true))
            user?.get("hosts")?.let { put("hosts", it) }
        }
        val hosts = parseHostsResponse(hostsObj.toString()).hosts
        val cookie = parseSessionCookie(setCookie)?.let { "$SESSION_COOKIE_NAME=$it" }.orEmpty()
        return LoginResult(true, email, cookie, hosts, null)
    }

    /** `/api/auth/app-ticket` 的票据结果。code/httpStatus 保留服务端语义供上层区分会话失效与瞬时故障。 */
    data class TicketResult(
        val ok: Boolean,
        val ticket: String,
        val error: String? = null,
        val code: String = "",
        val httpStatus: Int = 0,
    )

    /** 明确代表“账号会话失效”的 app-ticket 错误码。 */
    private val ACCOUNT_SESSION_EXPIRED_CODES = setOf(
        "account_session_required",
        "session_expired",
        "invalid_session",
        "not_logged_in",
        "unauthorized",
    )

    /**
     * 判断 app-ticket 失败是否真的由账号会话失效引起。
     * 网络异常（httpStatus=0）、5xx、CDN/WAF 的 403、host_not_owned、票据签发失败等
     * 都不属于账号过期，不能据此拉起重新登录。
     */
    fun isAccountSessionExpired(result: TicketResult): Boolean {
        if (result.ok) return false
        val code = result.code.trim().lowercase()
        if (code in ACCOUNT_SESSION_EXPIRED_CODES) return true
        return result.httpStatus == 401 && code.isBlank()
    }

    fun parseTicketResponse(raw: String?, httpStatus: Int = 0): TicketResult {
        if (raw.isNullOrBlank()) return TicketResult(false, "", "响应为空", httpStatus = httpStatus)
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return TicketResult(false, "", "响应格式错误", httpStatus = httpStatus)
        val ok = obj["ok"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
        if (!ok) {
            val msg = obj["message"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            val err = obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }.orEmpty()
            return TicketResult(
                false,
                "",
                msg ?: err.ifBlank { "获取绑定票据失败" },
                code = err,
                httpStatus = httpStatus,
            )
        }
        val ticket = obj["ticket"]?.jsonPrimitive?.content.orEmpty()
        return if (ticket.isNotBlank()) {
            TicketResult(true, ticket, null, httpStatus = httpStatus)
        } else {
            TicketResult(false, "", "票据为空", code = "empty_ticket", httpStatus = httpStatus)
        }
    }

    /** `/api/account/hosts` 的成功响应。 */
    data class HostsResult(
        val ok: Boolean,
        val email: String,
        val gatewayUrl: String,
        val hosts: List<Host>,
        val error: String? = null,
    )

    /**
     * 解析 `/api/account/hosts` 的 JSON。
     * 无论成功失败都不抛异常；失败时 ok=false 并带上 error 文案。
     */
    fun parseHostsResponse(raw: String?): HostsResult {
        if (raw.isNullOrBlank()) {
            return HostsResult(false, "", "", emptyList(), "响应为空")
        }
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return HostsResult(false, "", "", emptyList(), "响应格式错误")
        val ok = obj["ok"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true
        val error = obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val message = obj["message"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val email = obj["email"]?.jsonPrimitive?.content.orEmpty()
        val gatewayUrl = obj["gatewayUrl"]?.jsonPrimitive?.content.orEmpty()
        val hosts = runCatching {
            (obj["hosts"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { el ->
                val h = el as? JsonObject ?: return@mapNotNull null
                val hid = h["hostId"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (hid.isBlank()) return@mapNotNull null
                val lanEndpoints = (h["lanEndpoints"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { le ->
                    val lo = le as? JsonObject ?: return@mapNotNull null
                    val ip = lo["ip"]?.jsonPrimitive?.content?.trim().orEmpty()
                    val port = lo["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: return@mapNotNull null
                    val proto = lo["proto"]?.jsonPrimitive?.content?.trim()?.lowercase() ?: "http"
                    if (ip.isBlank() || port !in 1..65535 || (proto != "http" && proto != "https")) return@mapNotNull null
                    LanEndpoint(
                        ip = ip,
                        port = port,
                        proto = proto,
                        family = lo["family"]?.jsonPrimitive?.content?.toIntOrNull() ?: if (ip.contains(':')) 6 else 4,
                        cidr = lo["cidr"]?.jsonPrimitive?.content.orEmpty(),
                        iface = lo["iface"]?.jsonPrimitive?.content.orEmpty(),
                    )
                } ?: emptyList()
                Host(
                    hostId = hid,
                    deviceName = h["deviceName"]?.jsonPrimitive?.content.orEmpty(),
                    label = h["label"]?.jsonPrimitive?.content.orEmpty(),
                    agentType = h["agentType"]?.jsonPrimitive?.content.orEmpty(),
                    publicUrl = h["publicUrl"]?.jsonPrimitive?.content.orEmpty(),
                    entryUrl = h["entryUrl"]?.jsonPrimitive?.content.orEmpty(),
                    online = h["online"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true,
                    agentConns = h["agentConns"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    disabled = h["disabled"]?.jsonPrimitive?.content?.equals("true", ignoreCase = true) == true,
                    e2eKid = h["e2eKid"]?.jsonPrimitive?.content.orEmpty(),
                    e2eFingerprint = h["e2eFingerprint"]?.jsonPrimitive?.content.orEmpty(),
                    lanEndpoints = lanEndpoints,
                )
            } ?: emptyList()
        }.getOrDefault(emptyList())
        if (!ok) {
            return HostsResult(
                ok = false,
                email = email,
                gatewayUrl = gatewayUrl,
                hosts = emptyList(),
                error = error?.let { e -> message?.let { "$e: $it" } ?: e } ?: message ?: "获取设备列表失败",
            )
        }
        return HostsResult(true, email, gatewayUrl, hosts, null)
    }

    /** `/api/account/hosts/:hostId` 删除设备的结果；成功时 `hosts` 是删除后剩余的账号设备。 */
    fun parseDeleteHostResponse(raw: String?, httpCode: Int = 200): HostsResult {
        val parsed = parseHostsResponse(raw)
        if (httpCode in 200..299 && parsed.ok) return parsed
        val obj = runCatching { json.parseToJsonElement(raw.orEmpty()) as? JsonObject }.getOrNull()
        val code = obj?.get("error")?.jsonPrimitive?.content.orEmpty()
        val serverMessage = obj?.get("message")?.jsonPrimitive?.content.orEmpty()
        val error = when (code) {
            "account_session_required" -> "登录会话已过期，请重新登录"
            "host_id_required" -> "缺少设备 ID"
            "invalid_json" -> "请求格式错误"
            "account_disabled" -> "该账号已被禁用"
            "host_not_found" -> "设备不存在或不属于当前账号"
            "account_not_found" -> "账号不存在"
            "method_not_allowed" -> "当前网关服务尚未升级删除接口"
            "primary_host" -> "当前网关仅支持旧移除接口，主设备 remote1 暂时无法移除"
            "last_host" -> "当前网关仅支持旧移除接口，最后一台设备暂时无法移除"
            else -> serverMessage.ifBlank { parsed.error ?: code.ifBlank { "删除设备失败" } }
        }
        return HostsResult(
            ok = false,
            email = parsed.email,
            gatewayUrl = parsed.gatewayUrl,
            hosts = emptyList(),
            error = error,
        )
    }

    /**
     * 从 WebView 的 Cookie 串（形如 `a=1; dsh_hub_user=exp.xxx.yyy; b=2`）中取出会话令牌。
     * 只取值，不做解密；令牌本身由中转网关签名校验。
     */
    fun parseSessionCookie(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        for (part in cookieHeader.split(';')) {
            val kv = part.split('=', limit = 2)
            if (kv.size != 2) continue
            if (kv[0].trim() in SESSION_COOKIE_NAMES) {
                return kv[1].trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    /** 规范化中转站根 URL：补 scheme、去尾斜杠。 */
    fun normalizeBaseUrl(raw: String?): String {
        var u = raw?.trim().orEmpty().ifBlank { DEFAULT_BASE_URL }
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) u = "https://$u"
        return u.trimEnd('/')
    }

    /** 拼出某台设备的完整入口 URL（供 App Gateway 连接使用）。 */
    fun buildDeviceUrl(baseUrl: String, host: Host): String =
        "${normalizeBaseUrl(baseUrl)}${host.entryPath}"

    /** 登录页 URL（走网页登录以通过 Turnstile 人机验证）。 */
    fun authUrl(baseUrl: String): String = "${normalizeBaseUrl(baseUrl)}/auth"

    /** 设备页 URL（登录成功后网页会跳转到这里）。 */
    fun devicesUrl(baseUrl: String): String = "${normalizeBaseUrl(baseUrl)}/devices"

    /** 判断 WebView 当前 URL 是否处于「已登录」区域（设备页或设备入口）。 */
    fun isLoggedInUrl(baseUrl: String, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = url.trim()
        val base = normalizeBaseUrl(baseUrl)
        return u.equals(devicesUrl(base), ignoreCase = true) ||
            u.startsWith("$base/devices", ignoreCase = true) ||
            // 设备入口 /<账号>/remoteN，排除 /auth /api /admin 等业务路径
            (u.startsWith("$base/", ignoreCase = true) &&
                !u.startsWith("$base/auth", ignoreCase = true) &&
                !u.startsWith("$base/api", ignoreCase = true) &&
                !u.startsWith("$base/admin", ignoreCase = true) &&
                !u.startsWith("$base/ping", ignoreCase = true) &&
                !u.startsWith("$base/healthz", ignoreCase = true))
    }

    /**
     * 解析网关条目对应的 QuayRemote hostId：优先使用绑定保存的 accountHostId，
     * 旧条目没有该字段时再从设备入口 URL 反推。
     */
    fun hostIdForEntry(accountHostId: String?, url: String?, baseUrl: String): String =
        accountHostId.orEmpty().trim().trim('/').ifBlank {
            extractHostIdFromUrl(baseUrl, url).orEmpty()
        }

    /** 从设备入口 URL 解析出 hostId，用于把浏览器当前地址映射回某台设备。 */
    fun extractHostIdFromUrl(baseUrl: String, url: String?): String? {
        if (url.isNullOrBlank()) return null
        val base = normalizeBaseUrl(baseUrl)
        if (!url.startsWith("$base/", ignoreCase = true)) return null
        val tail = url.substringAfter("$base/").substringBefore('?').substringBefore('#').trim('/')
        if (tail.isBlank()) return null
        if (tail.startsWith("auth") || tail.startsWith("api") || tail.startsWith("admin") ||
            tail == "devices" || tail == "ping" || tail == "healthz") return null
        return tail
    }
}
