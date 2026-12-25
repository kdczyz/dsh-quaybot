package com.dsh.remote.gateway

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 连接类型：SSH 托管隧道 / Remote Gateway 直连 / 手机本机自托管 DSH / 远端 Codex CLI / 远端 Antigravity CLI。 */
@Serializable
enum class ConnectionKind {
    @SerialName("ssh") SSH,
    @SerialName("gateway") GATEWAY,
    @SerialName("local") LOCAL,
    @SerialName("codex") CODEX,
    @SerialName("antigravity") ANTIGRAVITY,
    @SerialName("hermes") HERMES,
}

/**
 * 从用户输入自动识别连接类型。
 * - `http://` / `https://` 开头，或形如 host:port/path 且带 URL 特征 → GATEWAY（本地部署版/直连）
 * - `user@host` / `user@host:port`，或纯 host:port / host → SSH（客户端托管隧道）
 * - 显式 scheme `ssh://` → SSH
 */
fun detectConnectionKind(input: String): ConnectionKind {
    val s = input.trim()
    return when {
        s.startsWith("http://", true) || s.startsWith("https://", true) -> ConnectionKind.GATEWAY
        s.startsWith("ssh://", true) -> ConnectionKind.SSH
        // user@host(:port) —— 典型 SSH 记法
        Regex("^[^@\\s/]+@[^@\\s/]+").containsMatchIn(s) -> ConnectionKind.SSH
        // 裸 host:port 或 host（无 scheme、无路径）—— 默认按 SSH 主机处理
        Regex("^[A-Za-z0-9._:-]+(?:/.*)?$").matches(s) && !s.contains("?") -> ConnectionKind.SSH
        else -> ConnectionKind.GATEWAY
    }
}

/**
 * 一条命名网关连接（学 Hermes Desktop 的 Gateway Registry）。
 * name 大小写不敏感唯一。
 */
@Serializable
data class GatewayEntry(
    val id: String,
    val kind: ConnectionKind,
    val name: String,
    // --- SSH 连接字段 ---
    /** user@host:port 形式 */
    val sshHost: String = "",
    /** 远端 dsh 可执行文件全路径；空 = 自动探测（非交互 shell PATH 常不同） */
    val dshPath: String = "",
    /** 远端网关监听端口；0 = 自动挑空闲端口 */
    val remotePort: Int = 0,
    /** 本地转发端口；0 = 自动挑空闲端口（刻意异于远端口，避免撞本机已有实例） */
    val localPort: Int = 0,
    /** SSH 密码认证（可选）；与 keyName 二选一。随注册表一起加密落盘 */
    val password: String = "",
    /** 关联导入的私钥文件名（可选）；空 = 用密码或扫描全部已导入密钥 */
    val keyName: String = "",
    // --- Codex 远程 CLI（SSH）字段 ---
    /** 远端 codex 可执行文件路径；空 = 自动探测 */
    val codexPath: String = "",
    /** 新建 Codex 会话时的远端工作目录；空 = 远端默认 */
    val codexCwd: String = "",
    /** 远端 app-server 监听端口；0 = 自动挑选 */
    val codexPort: Int = 0,
    /** 启动远端 Codex app-server 时注入的环境变量（每行 KEY=VALUE，随注册表加密保存） */
    val codexEnv: String = "",
    // --- Antigravity 远程 CLI（SSH + ACP stdio）字段 ---
    /** 远端 agy 可执行文件路径；空 = 自动探测 */
    val antigravityPath: String = "",
    /** 新建 Antigravity 会话时的远端工作目录；空 = 远端 HOME */
    val antigravityCwd: String = "",
    /**
     * 是否使用 Antigravity 桌面版数据目录（`~/.gemini/antigravity`）。
     * 新版默认 true，优先挂载运行中的桌面版 Hub `language_server`。
     */
    val antigravityUseDesktopData: Boolean = true,
    /**
     * 显式指定的 Antigravity 数据目录名（`antigravity` / `antigravity-ide` / `antigravity-cli`）；
     * 为空时根据 [antigravityUseDesktopData] 决定。
     */
    val antigravityAppDataDir: String = "",
    /**
     * 一次性迁移标记：旧版落盘 `antigravityUseDesktopData = false` 的主机在首次加载注册表时
     * 自动升级为桌面版模式（`antigravity`），此后保留用户手动切换选择。
     */
    val antigravityDesktopMigrated: Boolean = true,
    // --- Hermes Agent 远程连接字段 ---
    /** Hermes 连接方式："relay"（QuayRemote E2EE 网关）、"gateway"（直连 Dashboard）或 "ssh"（SSH 隧道到远端 Dashboard） */
    val hermesMode: String = "gateway",
    /** Hermes 网关直连时的 Dashboard 地址（如 http://host:9119） */
    val hermesGatewayUrl: String = "",
    /** SSH 模式下远端 Dashboard 监听主机（默认 127.0.0.1） */
    val hermesDashboardHost: String = "127.0.0.1",
    /** SSH 模式下远端 Dashboard 监听端口（默认 9119） */
    val hermesDashboardPort: Int = 9119,
    /** Hermes Dashboard 登录用户名 */
    val hermesUsername: String = "",
    /** Hermes Dashboard 登录密码（随加密注册表保存） */
    val hermesPassword: String = "",
    /**
     * Hermes 远程屏幕宿主（acdRemote QuayRemote 账号设备 hostId）。
     * 非空时 Hermes 页面可经同一 QuayRemote 账号绑定该设备的 E2EE 网关查看/接管物理主屏幕；
     * 留空则 Hermes 连接不启用远程屏幕。聊天仍走 Hermes 自身的网关直连 / SSH 隧道。
     */
    val hermesScreenHostId: String = "",
    /**
     * 接管已有实例：远端若存在「用别的命令启动」的 dsh 网关，照样接管复用，
     * 不报错、尽量不重启进程（重启会打断该实例上正在跑的会话）。
     */
    val adopt: Boolean = false,
    /**
     * 远端 Codex / Antigravity 的传输模式：
     * - `"ssh"`（默认，兼容历史配置）：SSH 隧道直连宿主机；
     * - `"gateway"`：经 QuayRemote 网关（同局域网直连优先 + 多中继 E2EE v2 自动容灾）。
     */
    val remoteTransport: String = REMOTE_TRANSPORT_SSH,
    // --- Remote Gateway 连接字段 ---
    /** 对外通告根 URL，可含挂载前缀，如 https://dsh.example.com/dsh/ */
    val url: String = "",
    /** 网关进程启动 token（随加密注册表持久化，供切换网关或重启 App 后复连/重兑） */
    val launchToken: String = "",
    /**
     * 自托管连接密码：非空时优先走 E2EE v2 零知识口令绑定（明文密码永不上网），
     * 仅在旧版未升级网关上兼容回退 `/__dsh/connect`。网关重启后 token 变化无感。
     */
    val connectPassword: String = "",
    /**
     * 端到端加密 PSK（来自 `#k=<psk>` 链接）：非空时强制走 E2EE v2 加密通道，
     * 服务端轮换新 PSK 时通过 `renew` 帧自动更新持久化。
     */
    val e2ePsk: String = "",
    /** 已兑换成功的 dsh-auth-* 会话 Cookie 序列化快照（30 天有效期，随加密注册表持久化） */
    val authCookieJson: String = "",
    /**
     * QuayRemote 账号免密登录关联的设备 hostId（非敏感）。非空时，连接/重连前用账号会话
     * 现场换取一次性免密票据（auth=account），避免一次性 ticket 过期导致重连失败。
     */
    val accountHostId: String = "",
    /**
     * 允许不校验证书的 TLS（自签 / 内网 CA）。默认关闭，只对用户在连接里显式勾选的网关生效，
     * 作用于 HTTP 腿、WebSocket 腿与 Typert RPC。
     */
    val allowInsecureTls: Boolean = false,
    // --- 本机 DSH 自托管字段 ---
    /** 本机 DSH 监听端口；0 = 自动挑空闲端口 */
    val localDshPort: Int = 0,
    /** 本机 DSH 接入模式："managed"（App 内 PRoot 自托管）或 "external"（本机 127.0.0.1 已有实例） */
    val localDshMode: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val lastTestedAt: Long = 0,
    val lastTestSummary: String = "",
)

const val REMOTE_TRANSPORT_SSH = "ssh"
const val REMOTE_TRANSPORT_GATEWAY = "gateway"

/** 该主机是否具备远程屏幕后端（DSH 走既有 BotMode；Codex/Antigravity 需 QuayRemote 网关；Hermes 中继模式自动复用，直连/SSH 需绑定 acdRemote 屏幕宿主）。 */
fun GatewayEntry.hasRemoteScreenHost(): Boolean = when (kind) {
    ConnectionKind.GATEWAY, ConnectionKind.SSH, ConnectionKind.LOCAL -> true
    ConnectionKind.CODEX, ConnectionKind.ANTIGRAVITY -> isGatewayRemoteTransport()
    ConnectionKind.HERMES -> isHermesRelayTransport() || hermesScreenHostId.isNotBlank()
}

fun GatewayEntry.isGatewayRemoteTransport(): Boolean =
    remoteTransport.equals(REMOTE_TRANSPORT_GATEWAY, ignoreCase = true)

/** Hermes 是否经 QuayRemote E2EE 网关中继（LAN 直连优先 + 多中继容灾，内层仍强制 Hermes 账号密码认证）。 */
fun GatewayEntry.isHermesRelayTransport(): Boolean =
    kind == ConnectionKind.HERMES && (hermesMode.equals("relay", ignoreCase = true) || isGatewayRemoteTransport())

private val TOKEN_PARAM_REGEX = Regex("""(?:[?&]|^)token=([^&#\s]+)""")
private val FRAGMENT_PSK_REGEX = Regex("""(?:#|&)k=([A-Za-z0-9_-]{16,})""")

/** 从 `#k=<psk>` 链接提取端到端加密密钥（fragment 不会发送到网络）。 */
fun extractFragmentPsk(rawUrl: String): String =
    FRAGMENT_PSK_REGEX.find(rawUrl.trim())?.groupValues?.getOrNull(1)?.trim().orEmpty()

/**
 * 规范化 Gateway 直连地址与启动 token：
 * - 支持直接把 `dsh web` 输出的完整带参 URL（如 `http://192.168.1.173:58967/?token=abc`）填入 URL 栏或 token 栏；
 * - 自动剥离 URL 中的 `?token=...` 查询参数与末尾 `/`，避免拼接 `/api/remote.mux` 或 `/?token=` 时产生非法路径；
 * - 若显式填了新 token 则优先使用，否则自动回填从 URL 中提取的 token。
 */
fun normalizeGatewayUrlAndToken(rawUrl: String, rawToken: String = ""): Pair<String, String> {
    val trimmedTokenInput = rawToken.trim()
    val explicitToken = if (trimmedTokenInput.contains("token=")) {
        TOKEN_PARAM_REGEX.find(trimmedTokenInput)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    } else {
        trimmedTokenInput
    }

    var u = rawUrl.trim()
    if (u.isBlank()) return "" to explicitToken
    if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
        u = "http://$u"
    }
    val urlToken = TOKEN_PARAM_REGEX.find(u)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    val beforeHash = u.substringBefore('#')
    val basePart = beforeHash.substringBefore('?').trimEnd('/')
    val queryPart = beforeHash.substringAfter('?', "")
    val remainingQuery = if (queryPart.isBlank()) {
        ""
    } else {
        queryPart.split('&')
            .filter { it.isNotBlank() && !it.startsWith("token=") }
            .joinToString("&")
    }
    val cleanUrl = if (remainingQuery.isBlank()) basePart else "$basePart?$remainingQuery"
    val finalToken = explicitToken.ifBlank { urlToken }
    return cleanUrl to finalToken
}

/**
 * 计算 Gateway URL 对应的 HTTP Host / Cookie authority（含非默认端口，如 `192.168.1.173:58967`）。
 * DSH BrowserAuth 的 `requestAudience` 与 `hostFence` 均校验完整 `host:port`，
 * 若丢掉非默认端口会导致 WebSocket `/api/remote.mux` 与 RPC `/api/...` 被 401/403 拒绝。
 */
fun gatewayAuthority(rawUrl: String): String {
    val (cleanUrl, _) = normalizeGatewayUrlAndToken(rawUrl)
    if (cleanUrl.isBlank()) return ""
    return runCatching {
        val uri = java.net.URI(cleanUrl)
        val scheme = (uri.scheme ?: "http").lowercase()
        val host = uri.host ?: return@runCatching (uri.authority ?: "")
        val port = uri.port
        val isDefaultPort = port <= 0 ||
            ((scheme == "http" || scheme == "ws") && port == 80) ||
            ((scheme == "https" || scheme == "wss") && port == 443)
        if (isDefaultPort) host else "$host:$port"
    }.getOrDefault("")
}

/**
 * 将「用户名 + 主机地址 + 可选端口」组合为标准 `user@host[:port]` SSH 连接串。
 * 容错：若用户在主机栏或用户名栏中直接粘贴了 `ssh://`、`user@host:port` 等完整串，自动拆解合并。
 */
fun buildSshHost(username: String, host: String, port: String = ""): String {
    val cleanInputHost = host.trim().removePrefix("ssh://").substringBefore('/').trim()
    val cleanUser = username.trim().removePrefix("ssh://")
    val explicitPort = port.trim().filter { it.isDigit() }

    val extractedUser = when {
        cleanUser.isNotBlank() && cleanUser.contains('@') -> cleanUser.substringBefore('@').trim()
        cleanUser.isNotBlank() -> cleanUser
        cleanInputHost.contains('@') -> cleanInputHost.substringBefore('@').trim()
        else -> ""
    }
    val hostPortPart = when {
        cleanInputHost.contains('@') -> cleanInputHost.substringAfter('@').trim()
        cleanUser.contains('@') && cleanInputHost.isBlank() -> cleanUser.substringAfter('@').trim()
        else -> cleanInputHost
    }
    if (hostPortPart.isBlank()) return ""

    // 若未指定非空 port，但 hostPortPart 本身已经携带 :port 则保留
    val (bareHost, hostPort) = if (hostPortPart.contains(':') && !hostPortPart.startsWith('[')) {
        hostPortPart.substringBeforeLast(':').trim() to hostPortPart.substringAfterLast(':').trim()
    } else if (hostPortPart.startsWith('[') && hostPortPart.contains("]:")) {
        hostPortPart.substringBefore("]:").trim() + "]" to hostPortPart.substringAfter("]:").trim()
    } else {
        hostPortPart to ""
    }
    val finalPort = explicitPort.ifBlank { hostPort }.takeIf { it.isNotBlank() && it != "22" }.orEmpty()
    val hostWithPort = if (finalPort.isNotBlank()) "$bareHost:$finalPort" else if (hostPort == "22") "$bareHost:22" else bareHost
    return if (extractedUser.isNotBlank()) "$extractedUser@$hostWithPort" else hostWithPort
}

/** 拆解 `user@host:port` 为 `(username, host, port)`，供编辑 SSH 设备表单预填。 */
fun parseSshHostParts(sshHost: String): Triple<String, String, String> {
    val s = sshHost.trim().removePrefix("ssh://").trim()
    val user = if (s.contains('@')) s.substringBefore('@').trim() else ""
    val hostPort = if (s.contains('@')) s.substringAfter('@').trim() else s
    val (host, port) = when {
        hostPort.startsWith('[') && hostPort.contains("]:") ->
            hostPort.substringBefore("]:").trim() + "]" to hostPort.substringAfter("]:").trim()
        hostPort.contains(':') && hostPort.count { it == ':' } == 1 ->
            hostPort.substringBefore(':').trim() to hostPort.substringAfter(':').trim()
        else -> hostPort to ""
    }
    return Triple(user, host, port)
}

private val PASSWORD_PARAM_REGEX = Regex("""(?:[?&]|^)password=([^&#\s]+)""")

/**
 * 解析自托管 connect 链接：`https://TUNNEL/__dsh/connect?password=XXX`
 * 返回 Pair(根 URL, 密码)。根 URL 去掉 `__dsh/connect` 路径与所有查询参数，
 * 因为后续业务 API（remote.mux、botmode 下的接口）都挂在同一 authority 的根路径下。
 *
 * 非 connect 链接返回 null，交给常规 [normalizeGatewayUrlAndToken] 处理。
 */
fun parseConnectLink(raw: String): Pair<String, String>? {
    val trimmed = raw.trim()
    if (!trimmed.contains("/__dsh/connect")) return null
    var scheme = "https"
    var authority = ""
    runCatching {
        val uri = java.net.URI(trimmed)
        uri.scheme?.let { scheme = it.lowercase() }
        authority = uri.authority ?: ""
    }.onFailure { return null }
    if (authority.isBlank()) {
        // 兜底：手工截取 authority
        val body = trimmed.substringAfter("://")
        authority = body.substringBefore('/').substringBefore('?').substringBefore('#')
    }
    if (authority.isBlank()) return null
    val rawPassword = PASSWORD_PARAM_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    val password = runCatching { java.net.URLDecoder.decode(rawPassword, "UTF-8") }.getOrDefault(rawPassword)
    // 保留 `/__dsh/connect` 之前的挂载路径前缀（例如自建通道 2 的 `https://meapi.cc.cd:8444/<hostId>`）
    val pathBeforeConnect = runCatching {
        val rawPath = java.net.URI(trimmed).rawPath.orEmpty()
        val idx = rawPath.indexOf("/__dsh/connect")
        if (idx > 0) rawPath.substring(0, idx).trimEnd('/') else ""
    }.getOrDefault("")
    val rootUrl = "$scheme://$authority$pathBeforeConnect"
    return rootUrl to password
}

/** 解析 Antigravity 条目最终应使用的远端 `--app_data_dir` 名称。 */
fun GatewayEntry.resolvedAntigravityAppDataDir(): String {
    val explicit = antigravityAppDataDir.trim()
    if (explicit.isNotEmpty()) return explicit
    return if (antigravityUseDesktopData) "antigravity" else "antigravity-cli"
}

/** 客户端网关注册表。 */
@Serializable
data class GatewayRegistry(val entries: List<GatewayEntry> = emptyList()) {
    fun find(id: String): GatewayEntry? = entries.firstOrNull { it.id == id }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(text: String): GatewayRegistry {
            val raw = runCatching { json.decodeFromString<GatewayRegistry>(text) }
                .getOrDefault(GatewayRegistry())
            return migrateLegacyEntries(raw, text)
        }

        /**
         * 旧版注册表没有 `antigravityDesktopMigrated` 字段，且默认把 `antigravityUseDesktopData` 写成了 `false`。
         * 升级首次解码时自动把旧 Antigravity 主机迁移到桌面版模式（`antigravity`）；
         * 迁移完成后字段 `antigravityDesktopMigrated = true` 会随下次保存落盘，后续用户若手动切回 CLI 不会被覆盖。
         */
        internal fun migrateLegacyEntries(registry: GatewayRegistry, rawJson: String): GatewayRegistry {
            if (rawJson.contains("\"antigravityDesktopMigrated\"")) return registry
            var changed = false
            val migrated = registry.entries.map { entry ->
                if (entry.kind == ConnectionKind.ANTIGRAVITY && entry.antigravityAppDataDir.isBlank()) {
                    changed = true
                    entry.copy(
                        antigravityUseDesktopData = true,
                        antigravityAppDataDir = "antigravity",
                        antigravityDesktopMigrated = true,
                    )
                } else {
                    entry
                }
            }
            return if (changed) GatewayRegistry(migrated) else registry
        }
    }

    fun encode(): String = json.encodeToString(this)
}
