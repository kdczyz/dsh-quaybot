package com.dsh.remote.ui

import android.app.Application
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dsh.remote.BuildConfig
import com.dsh.remote.SshKeyStore
import com.dsh.remote.antigravity.AntigravityChatController
import com.dsh.remote.codex.CodexChatController
import com.dsh.remote.download.DownloadFormat
import com.dsh.remote.download.DownloadHistoryStore
import com.dsh.remote.download.DownloadPhase
import com.dsh.remote.download.DownloadPreferences
import com.dsh.remote.download.DownloadPrefsStore
import com.dsh.remote.download.DownloadRateEstimator
import com.dsh.remote.download.DownloadTaskState
import com.dsh.remote.download.BUNDLE_DOWNLOAD_KEY
import com.dsh.remote.download.artifactDownloadKey
import com.dsh.remote.download.homeFileDownloadKey
import com.dsh.remote.download.presentedDownloadKey
import com.dsh.remote.download.LocalDownloadStore
import com.dsh.remote.gateway.BotModeClient
import com.dsh.remote.gateway.BotModeModelSync
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.ConnectionTester
import com.dsh.remote.gateway.VaultClient
import com.dsh.remote.gateway.detectConnectionKind
import com.dsh.remote.net.DshRpc
import com.dsh.remote.gateway.DshAccountSnapshot
import com.dsh.remote.gateway.DshDeliverables
import com.dsh.remote.gateway.DshSettingsSnapshot
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.GatewayRegistry
import com.dsh.remote.gateway.hasRemoteScreenHost
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.gateway.isHermesRelayTransport
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteAgentHostCallbacks
import com.dsh.remote.gateway.RemoteAgentLiveSnapshot
import com.dsh.remote.gateway.RemoteHostSnapshotCache
import com.dsh.remote.gateway.TerminalWsCallbacks
import com.dsh.remote.gateway.TerminalWsStream
import com.dsh.remote.gateway.LocalFirstOverlay
import com.dsh.remote.gateway.filterBotSuppression
import com.dsh.remote.gateway.filterRoomSuppression
import com.dsh.remote.gateway.filterRoutineSuppression
import com.dsh.remote.gateway.gatewayAuthority
import com.dsh.remote.gateway.normalizeGatewayUrlAndToken
import com.dsh.remote.island.DailyUsageTracker
import com.dsh.remote.island.IslandActionReceiver
import com.dsh.remote.island.IslandPublisher
import com.dsh.remote.island.IslandSource
import com.dsh.remote.gateway.extractFragmentPsk
import com.dsh.remote.localdsh.LocalDshInstaller
import com.dsh.remote.localdsh.LocalDshDeployManager
import com.dsh.remote.localdsh.LocalDshMeta
import com.dsh.remote.localdsh.LocalDshPrefs
import com.dsh.remote.localdsh.LocalDshRuntime
import com.dsh.remote.localdsh.LocalDshService
import com.dsh.remote.localdsh.LocalDshUpdateCheckResult
import com.dsh.remote.localdsh.LocalDshUpdateSource
import com.dsh.remote.net.E2eSession
import com.dsh.remote.net.GatewayHttpClient
import com.dsh.remote.net.MemoryCookieJar
import com.dsh.remote.notify.DshKeepAliveService
import com.dsh.remote.notify.DshNotificationEvent
import com.dsh.remote.notify.DshNotificationManager
import com.dsh.remote.notify.NotificationEventKind
import com.dsh.remote.notify.NotificationPreferences
import com.dsh.remote.ssh.KnownHostsStore
import com.dsh.remote.ssh.SshTunnelConnector
import com.dsh.remote.store.SecureGatewayStore
import com.dsh.remote.ui.screens.chat.AttachmentUploadStatus
import com.dsh.remote.ui.screens.chat.ChatMode
import com.dsh.remote.ui.screens.chat.PendingComposerAttachment
import com.dsh.remote.ui.screens.chat.SlashDispatch
import com.dsh.remote.ui.screens.chat.SlashRoute
import com.dsh.remote.ui.screens.chat.enrichMembers
import com.dsh.remote.ui.screens.chat.toAvatarConfig
import com.dsh.remote.ui.screens.chat.toPrefs
import com.dsh.remote.update.AppReleaseInfo
import com.dsh.remote.update.AppUpdateDownloader
import com.dsh.remote.update.AppUpdatePreferences
import com.dsh.remote.update.AppUpdatePrefsStore
import com.dsh.remote.update.AppUpdateStatus
import com.dsh.remote.update.AppUpdateUiState
import com.dsh.remote.update.GitHubReleaseChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val CHAT_MODE_PREF_KEY = "chat_mode"

/** 解析持久化模式：兼容枚举名（BOT / HARNESS）与旧标签（bot / harness），无效值回落到标准模式。 */
internal fun parseSavedChatMode(raw: String?): ChatMode =
    raw?.let { saved ->
        ChatMode.entries.firstOrNull {
            it.name.equals(saved, ignoreCase = true) || it.label.equals(saved, ignoreCase = true)
        }
    } ?: ChatMode.HARNESS

class GatewayViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SecureGatewayStore(app)
    private val quayAccountStore = com.dsh.remote.quayremote.QuayRemoteAccountStore(app)
    private val tester = ConnectionTester()
    private val prefs = app.getSharedPreferences("dsh-remote", android.content.Context.MODE_PRIVATE)

    /**
     * QuayRemote 中继服务根地址（自托管必需）。默认 quaybot.cc.cd，
     * 用户可在设置页修改；所有 QuayRemoteClient 构造与设备入口 URL 都读这里。
     */
    fun getQuayBaseUrl(): String =
        com.dsh.remote.quayremote.QuayRemoteModels.normalizeBaseUrl(
            prefs.getString("quay_remote_base_url", null),
        )

    fun setQuayBaseUrl(url: String) {
        prefs.edit().putString(
            "quay_remote_base_url",
            com.dsh.remote.quayremote.QuayRemoteModels.normalizeBaseUrl(url),
        ).apply()
    }

    /** QuayRemote 中转账号会话（响应式快照，供侧栏底部胶囊展示当前登录的 Remote 账号）。 */
    var quayAccountSession by mutableStateOf(quayAccountStore.load())
        private set

    data class PinMismatchPrompt(
        val entry: GatewayEntry,
        val deviceId: String,
        val pinnedFingerprint: String,
        val remoteFingerprint: String,
        val remoteSpk: String,
        val remoteKid: String,
        val accountTicket: String,
        val reason: String,
    )

    var pinMismatchPrompt by mutableStateOf<PinMismatchPrompt?>(null)
        private set

    fun dismissPinMismatchPrompt() {
        pinMismatchPrompt = null
    }

    fun confirmTrustNewFingerprint() {
        val prompt = pinMismatchPrompt ?: return
        pinMismatchPrompt = null
        val pinStore = com.dsh.remote.net.HostIdentityPinStore.forContext(getApplication())
        val res = pinStore.repin(
            deviceId = prompt.deviceId,
            fingerprint = prompt.remoteFingerprint,
            spk = prompt.remoteSpk,
            kid = prompt.remoteKid,
        )
        if (res is com.dsh.remote.net.HostIdentityPinStore.PinResult.Trusted) {
            connectAndChat(prompt.entry, freshSession = false, accountTicket = prompt.accountTicket)
        } else if (res is com.dsh.remote.net.HostIdentityPinStore.PinResult.Revoked) {
            showErrorBanner("连接失败，设备已撤销")
            actionMessage = res.reason
        } else if (res is com.dsh.remote.net.HostIdentityPinStore.PinResult.Invalid) {
            showErrorBanner("重置指纹失败")
            actionMessage = res.reason
        }
    }

    /**
     * 账号下各宿主机远程网关服务的在线状态（key = hostId 小写）。
     * 数据来自 QuayRemote `/api/account/hosts` 的 online && !disabled 状态，而不是本机是否连着该设备。
     */
    var remoteGatewayOnline by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set
    /** 账号下 `/api/account/hosts` 返回的完整节点快照（供连接列表实时过滤与投影）。 */
    var remoteAccountHosts by mutableStateOf<List<com.dsh.remote.quayremote.QuayRemoteModels.Host>>(emptyList())
        private set
    var remoteAccountHostsLoaded by mutableStateOf(false)
        private set
    private var remoteGatewayPollJob: Job? = null

    /** 立即拉取一次远程网关在线状态，随后每 15 秒刷新；退出账号时停掉。 */
    fun refreshRemoteGatewayStatus() {
        // 每次展开设备面板 / 回到前台都丢弃旧轮询，立刻重新请求，避免展示过期的在线状态。
        remoteGatewayPollJob?.cancel()
        remoteGatewayPollJob = null
        val session = quayAccountStore.load()
        if (!session.isLoggedIn) {
            remoteGatewayOnline = emptyMap()
            remoteAccountHosts = emptyList()
            remoteAccountHostsLoaded = false
            return
        }
        remoteGatewayPollJob = viewModelScope.launch {
            while (isActive) {
                val current = quayAccountStore.load()
                if (!current.isLoggedIn) {
                    remoteGatewayOnline = emptyMap()
                    remoteAccountHosts = emptyList()
                    remoteAccountHostsLoaded = false
                    break
                }
                val result = com.dsh.remote.quayremote.QuayRemoteClient(current.baseUrl)
                    .fetchHosts(current.sessionCookie)
                if (result.ok && quayAccountSession.sessionCookie == current.sessionCookie) {
                    applyRemoteAccountHosts(result.hosts, current.sessionCookie)
                }
                delay(15_000)
            }
        }
    }

    /** 同步弹窗/OAuth 回调已拿到的账号 remote 列表，避免侧栏等待额外轮询。 */
    fun applyRemoteAccountHosts(
        hosts: List<com.dsh.remote.quayremote.QuayRemoteModels.Host>,
        sessionCookie: String = quayAccountSession.sessionCookie,
    ) {
        if (sessionCookie.isBlank() || quayAccountSession.sessionCookie != sessionCookie) return
        remoteAccountHosts = hosts
        remoteAccountHostsLoaded = true
        val latest = hosts.associate {
            it.hostId.trim().lowercase() to it.isActiveAssignedRemote
        }
        if (latest != remoteGatewayOnline) remoteGatewayOnline = latest
    }

    /** 连接列表实际展示的条目：已登录账号时仅显示已启动并由当前账号分配的在线 remote。 */
    fun visibleConnectionHosts(): List<GatewayEntry> =
        com.dsh.remote.quayremote.QuayRemoteModels.buildVisibleConnectionEntries(
            savedEntries = registry.entries,
            accountLoggedIn = quayAccountSession.isLoggedIn,
            accountBaseUrl = quayAccountSession.baseUrl,
            remoteHosts = remoteAccountHosts,
            remoteHostsLoaded = remoteAccountHostsLoaded,
        )

    /** 某台已添加设备的 DSH 远程网关服务是否在线（不表示当前 App 已连上它）。 */
    fun isRemoteGatewayOnline(entry: GatewayEntry): Boolean {
        val live = activeLive
        if (live?.entryId == entry.id && live.status.value.startsWith("ready", ignoreCase = true)) {
            return true
        }
        val hostId = com.dsh.remote.quayremote.QuayRemoteModels.hostIdForEntry(
            accountHostId = entry.accountHostId,
            url = entry.url,
            baseUrl = quayAccountSession.baseUrl,
        ).lowercase()
        if (hostId.isNotBlank()) remoteGatewayOnline[hostId]?.let { return it }
        return false
    }

    fun refreshQuayAccountSession() {
        val previousCookie = quayAccountSession.sessionCookie
        val next = quayAccountStore.load()
        quayAccountSession = next
        if (next.sessionCookie != previousCookie) {
            if (next.isLoggedIn) lastReloginPromptAtMs = 0L
            remoteGatewayOnline = emptyMap()
            remoteAccountHosts = emptyList()
            remoteAccountHostsLoaded = false
        }
        refreshRemoteGatewayStatus()
    }

    fun signOutQuayAccount() {
        quayAccountStore.clear()
        remoteGatewayPollJob?.cancel()
        remoteGatewayPollJob = null
        remoteGatewayOnline = emptyMap()
        remoteAccountHosts = emptyList()
        remoteAccountHostsLoaded = false
        quayAccountSession = com.dsh.remote.quayremote.QuayRemoteAccountStore.Session()
        actionMessage = "已退出 Remote 账号"
        actionUndo = null
    }

    /**
     * 局域网分片桥接开关（默认关闭）。
     *
     * 桥接在宿主机 0.0.0.0 上以明文 HTTP 转发 dsh-auth cookie，只适合完全可信的局域网；
     * 默认关闭时所有流量走 SSH 隧道 / TLS 直连。
     */
    var lanBridgeEnabled by mutableStateOf(prefs.getBoolean("lan_bridge_enabled", false))
        private set

    /**
     * 本机 DSH 省电模式开关（默认关闭）：
     * - 关闭（默认）：退出 App 或划掉后台卡片不会停止本机 DSH 运行；
     * - 开启：退出 App 或划掉后台卡片时自动停止本机 DSH，减少后台耗电。
     */
    var localDshPowerSave by mutableStateOf(LocalDshPrefs.isPowerSaveEnabled(app))
        private set
    /** 点击本机 DSH 常驻通知后弹出的关闭确认弹窗。 */
    var localDshControlDialogVisible by mutableStateOf(false)
        private set

    /** 本机 DSH 预构建整包自定义加速镜像基址（留空时自动走大陆多镜像源 + GitHub Releases）。 */
    var localDshBundleMirror by mutableStateOf(LocalDshPrefs.getBundleMirrorBase(app))
        private set

    /** 本机 DSH 无损增量更新运行态。 */
    var localDshUpdating by mutableStateOf(false)
        private set
    var localDshUpdateProgressText by mutableStateOf("")
        private set
    var localDshUpdateFraction by mutableStateOf<Float?>(null)
        private set
    var localDshUpdateCheck by mutableStateOf<LocalDshUpdateCheckResult?>(null)
        private set
    private var localDshUpdateJob: Job? = null
    /** 已自动绑定过的后台部署批次，避免同一批完成结果重复切换主机。 */
    private var lastBoundLocalDeployGeneration = 0L

    /** 手机原生系统通知偏好设置（默认全开，实时持久化）。 */
    var notificationPrefs by mutableStateOf(DshNotificationManager.loadPrefs(app))
        private set

    /** 当前系统是否已授予本应用通知权限。 */
    var hasNotificationPermission by mutableStateOf(DshNotificationManager.hasNotificationPermission(app))
        private set

    private var notificationCollectJob: Job? = null
    private var sessionTrackJob: Job? = null
    private var connectionStateJob: Job? = null
    /** 手动点顶部重连后，若 10s 内仍未 READY，重新把横幅切回可点击的失败态。 */
    private var manualReconnectBannerJob: Job? = null
    @Volatile private var pendingNotificationSessionId: String? = null

    // ── 系统网络状态监听（Wi-Fi ↔ 4G/5G 切换、断网恢复毫秒级感知） ──
    private var connectivityManager: android.net.ConnectivityManager? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastNetworkHandle: Long = -1L
    @Volatile private var networkWasLost: Boolean = false

    // ── 流体云/灵动岛 ──────────────────────────────────────────────
    private var islandPublisher: IslandPublisher? = null
    private var islandCollectJob: Job? = null

    init {
        DshNotificationManager.ensureChannels(app)
        // 上次进程被杀时可能留下常驻的下载进度通知，启动时清理
        DshNotificationManager.clearStaleDownloads(app)
        // 恢复今日统计（含进程被杀时未结算的运行区间）
        runCatching { DailyUsageTracker.onAppStart(app, System.currentTimeMillis()) }
        // 岛动作回调注入：live 提供者 / 远端桌面多态分发器 / 打开会话 / 划掉冷却
        IslandActionReceiver.liveProvider = { activeLive }
        IslandActionReceiver.remoteActionHandlerProvider = { activeCodexController ?: activeAntigravityController }
        IslandActionReceiver.openSession = { sid ->
            if (sid.isNotBlank()) {
                val remote = activeCodexController ?: activeAntigravityController
                if (remote != null) remote.handleOpenSession(sid) else openHistorical(sid)
            }
        }
        IslandActionReceiver.onDismiss = { islandPublisher?.onDismissed() }
        registerNetworkMonitor(app)
        startAppUpdatePolling()
        if (quayAccountSession.isLoggedIn) refreshRemoteGatewayStatus()
        // 后台部署完成（即便部署页面已关闭）后自动绑定并连接本机 DSH。
        viewModelScope.launch {
            LocalDshDeployManager.state.collect { st ->
                if (st.phase != LocalDshDeployManager.Phase.SUCCESS) return@collect
                if (st.generation == lastBoundLocalDeployGeneration) return@collect
                val endpoint = st.endpoint ?: return@collect
                lastBoundLocalDeployGeneration = st.generation
                val existing = registry.entries.firstOrNull {
                    it.kind == ConnectionKind.LOCAL && (it.localDshMode.ifBlank { "managed" }) == "managed"
                }
                val alive = LocalDshRuntime.currentEndpointIfAlive()
                if (existing != null && activeLive?.entryId == existing.id && alive?.port == endpoint.port) {
                    return@collect
                }
                addOrConnectLocalDsh(
                    name = existing?.name?.takeIf { it.isNotBlank() } ?: "本机 DSH",
                    port = endpoint.port,
                    mode = "managed",
                )
            }
        }
    }

    private fun registerNetworkMonitor(app: Application) {
        runCatching {
            val cm = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    val handle = network.networkHandle
                    val changed = networkWasLost || (lastNetworkHandle != -1L && lastNetworkHandle != handle)
                    networkWasLost = false
                    lastNetworkHandle = handle
                    if (!changed) return
                    android.util.Log.i("DshVM", "network available/switched (handle=$handle)")
                    val live = activeLive
                    refreshRemoteGatewayStatus()
                    checkAppUpdateIfDue()
                    if (live != null) {
                        live.onNetworkChanged()
                    } else if (!connectionBannerBusy && _lastEntry != null && inChat) {
                        viewModelScope.launch(Dispatchers.Main) {
                            if (activeLive == null && !connectionBannerBusy) {
                                retryConnection()
                            }
                        }
                    }
                }

                override fun onLost(network: android.net.Network) {
                    val curActive = runCatching { cm.activeNetwork }.getOrNull()
                    if (curActive == null || curActive.networkHandle == network.networkHandle) {
                        networkWasLost = true
                        android.util.Log.i("DshVM", "network lost")
                        activeLive?.onNetworkLost()
                        viewModelScope.launch(Dispatchers.Main) {
                            if (inChat) {
                                showErrorBanner("网络已断开，等待恢复…")
                            }
                        }
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            connectivityManager = cm
            networkCallback = cb
        }.onFailure { e ->
            android.util.Log.w("DshVM", "registerNetworkMonitor skipped: ${e.message}")
        }
    }

    /** 订阅活跃会话的真实 Mux 状态：网关断开立即在顶部展示重连状态，恢复后自动刷新会话与 BOT 状态。 */
    private fun bindLiveConnectionState(live: LiveSession, hostName: String) {
        connectionStateJob?.cancel()
        connectionStateJob = viewModelScope.launch(Dispatchers.IO) {
            var disconnectBannerJob: Job? = null
            var escalateErrorJob: Job? = null
            var showedDisconnect = false
            live.muxState.collect { st ->
                when (st) {
                    com.dsh.remote.net.DshMux.State.CONNECTING,
                    com.dsh.remote.net.DshMux.State.RECONNECTING -> {
                        disconnectBannerJob?.cancel()
                        escalateErrorJob?.cancel()
                        disconnectBannerJob = launch {
                            delay(1_500)
                            val cur = live.muxState.value
                            if (cur == com.dsh.remote.net.DshMux.State.RECONNECTING ||
                                cur == com.dsh.remote.net.DshMux.State.CONNECTING
                            ) {
                                showedDisconnect = true
                                withContext(Dispatchers.Main) {
                                    showConnectingBanner("网关连接已断开，正在自动重连…")
                                }
                            }
                        }
                        escalateErrorJob = launch {
                            delay(10_000)
                            val cur = live.muxState.value
                            if (cur == com.dsh.remote.net.DshMux.State.RECONNECTING ||
                                cur == com.dsh.remote.net.DshMux.State.CONNECTING
                            ) {
                                showedDisconnect = true
                                withContext(Dispatchers.Main) {
                                    showErrorBanner("网关已断开，自动重连中（点击立即重试）")
                                }
                            }
                        }
                    }
                    com.dsh.remote.net.DshMux.State.READY -> {
                        disconnectBannerJob?.cancel()
                        disconnectBannerJob = null
                        escalateErrorJob?.cancel()
                        escalateErrorJob = null
                        manualReconnectBannerJob?.cancel()
                        manualReconnectBannerJob = null
                        if (showedDisconnect) {
                            showedDisconnect = false
                            withContext(Dispatchers.Main) {
                                showConnectedBanner(if (hostName.isNotBlank()) "$hostName · 已恢复" else "已恢复")
                            }
                            if (selectedMode == ChatMode.BOT) {
                                runCatching { refreshBotMode() }
                            }
                        }
                    }
                    com.dsh.remote.net.DshMux.State.CLOSED -> {
                        disconnectBannerJob?.cancel()
                        escalateErrorJob?.cancel()
                        manualReconnectBannerJob?.cancel()
                        manualReconnectBannerJob = null
                    }
                    else -> Unit
                }
            }
        }
    }

    /** 统一使用自动四级选路策略（LAN → P2P → TURN → Relay）；新装与旧包升级均不锚定中继。 */
    internal var connectionMode by mutableStateOf(com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO)
        private set

    init {
        if (prefs.getString(com.dsh.remote.net.EndpointSelector.ConnectionMode.PREF_KEY, null) !=
            com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO.prefValue
        ) {
            prefs.edit()
                .putString(
                    com.dsh.remote.net.EndpointSelector.ConnectionMode.PREF_KEY,
                    com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO.prefValue,
                )
                .apply()
        }
    }

    /** 兼容旧调用点：连接方式已固定为自动四级选路。 */
    fun updateConnectionMode(@Suppress("UNUSED_PARAMETER") rawMode: String) {
        connectionMode = com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO
        lanCooldownUntilMs.clear()
    }

    /** 当前活跃连接路由标签（如 "局域网直连 · 4ms" / "中继"），供 UI 与诊断日志展示。 */
    var activeRouteLabel by mutableStateOf("")
        private set
    @Volatile private var activeRoute: com.dsh.remote.net.EndpointSelector.Route =
        com.dsh.remote.net.EndpointSelector.Route.RELAY
    /** LAN 断流熔断冷却表（entryId -> 冷却截止 epochMs）：避免 health 可通但数据流黑洞的 Wi-Fi 反复死循环重连。 */
    private val lanCooldownUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lanFallbackInProgress = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 已连接设备在设备列表/底部胶囊展示的连接方式文案。 */
    fun activeConnectionModeLabel(): String = when (activeRoute) {
        com.dsh.remote.net.EndpointSelector.Route.LAN -> "同域网连接"
        com.dsh.remote.net.EndpointSelector.Route.RELAY -> "中继连接"
    }

    /**
     * 同账号自动四级连接路由解析（LAN → P2P (WebRTC) → TURN → Relay）：
     * 1. 若处于 Wi-Fi/以太网且未命中 120s LAN 黑洞冷却，优先探测同域网直连（强校验 hostId/fingerprint）；
     * 2. 同域网不可用时按 9 域名池自动选出最快可达中继入口；
     * 3. 完整打印四级传输计划便于诊断（WebRTC/TURN 在服务端启用后按信令协商接入）。
     */
    private suspend fun resolveConnectionRoute(
        entry: GatewayEntry,
        relayUrl: String,
        @Suppress("UNUSED_PARAMETER") mode: com.dsh.remote.net.EndpointSelector.ConnectionMode = com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO,
    ): com.dsh.remote.net.EndpointSelector.Selection {
        val plan = com.dsh.remote.net.EndpointSelector.buildTransportPlan(
            lanAvailable = true,
            hasLanCandidates = true,
            webrtcEnabled = true,
            forceRelay = false,
            turnAvailable = false,
            relayFallbacks = com.dsh.remote.quayremote.QuayRemoteModels.ALL_BASE_URLS,
        )
        android.util.Log.i("DshVM", "Auto transport plan: ${plan.tiers.joinToString(" -> ")} (relays=${plan.relayFallbacks.size})")

        suspend fun pickRelay(reason: String): com.dsh.remote.net.EndpointSelector.Selection {
            val relayUri = runCatching { android.net.Uri.parse(relayUrl) }.getOrNull()
            val preferredOrigin = if (relayUri != null && !relayUri.scheme.isNullOrBlank() && !relayUri.host.isNullOrBlank()) {
                val portPart = if (relayUri.port > 0) ":${relayUri.port}" else ""
                "${relayUri.scheme}://${relayUri.host}$portPart"
            } else {
                com.dsh.remote.quayremote.QuayRemoteModels.DEFAULT_BASE_URL
            }
            val best = com.dsh.remote.net.EndpointSelector.selectReachableRelay(
                candidates = com.dsh.remote.net.RelayCircuitBreaker.buildCandidateList(preferredOrigin),
                preferred = preferredOrigin,
                totalTimeoutMs = 3_000L,
            )
            val resolvedUrl = if (relayUri != null && !relayUri.encodedPath.isNullOrBlank() && best.baseUrl != preferredOrigin) {
                "${best.baseUrl.trimEnd('/')}${relayUri.encodedPath}"
            } else {
                relayUrl
            }
            val relayReason = if (best.baseUrl != preferredOrigin) "$reason+relay-failover(${best.baseUrl})" else reason
            return com.dsh.remote.net.EndpointSelector.Selection(
                com.dsh.remote.net.EndpointSelector.Route.RELAY,
                resolvedUrl,
                rttMs = best.rttMs,
                reason = relayReason,
            )
        }

        val cooldownUntil = lanCooldownUntilMs[entry.id] ?: 0L
        if (System.currentTimeMillis() < cooldownUntil) {
            return pickRelay("lan-blackhole-cooldown")
        }
        val lanInfo = com.dsh.remote.net.EndpointSelector.inspectLanNetwork(getApplication())
        if (!lanInfo.available) {
            return pickRelay("non-lan-network")
        }
        val session = com.dsh.remote.quayremote.QuayRemoteAccountStore(getApplication()).load()
        if (!session.isLoggedIn || session.sessionCookie.isBlank()) {
            return pickRelay("no-account-session")
        }
        val hostsRes = kotlinx.coroutines.withTimeoutOrNull(1_500L) {
            com.dsh.remote.quayremote.QuayRemoteClient(session.baseUrl).fetchHosts(session.sessionCookie)
        }
        val target = hostsRes?.takeIf { it.ok }?.hosts?.firstOrNull { h ->
            h.hostId.equals(entry.accountHostId, ignoreCase = true)
        } ?: return pickRelay("no-lan-candidates")
        val selected = com.dsh.remote.net.EndpointSelector.selectBestEndpoint(
            host = target,
            relayUrl = relayUrl,
            isLanTransportAvailable = true,
            localPrefixes = lanInfo.prefixes,
            socketFactory = lanInfo.socketFactory,
        )
        return if (selected.route == com.dsh.remote.net.EndpointSelector.Route.LAN) {
            selected
        } else {
            pickRelay(selected.reason.ifBlank { "lan-unreachable" })
        }
    }

    /**
     * 为关联了 QuayRemote 账号的网关条目现场换取新的一次性免密票据（auth=account）。
     * 用于首次连接、断线自动重连（refreshLink）以及 HTTP 401 透明换绑（E2eSession.credentialRefresher）。
     */
    private sealed interface AccountTicketRenewal {
        data class Ok(val ticket: String) : AccountTicketRenewal
        /** 只有服务端明确判定账号会话失效时才允许拉起重新登录。 */
        data class SessionExpired(val message: String) : AccountTicketRenewal
        /** 网络、5xx、网关限流等瞬时/宿主机侧错误：保留展示，不触发重新登录。 */
        data class Failed(val message: String) : AccountTicketRenewal
    }

    private suspend fun renewAccountTicket(entry: GatewayEntry): AccountTicketRenewal {
        val latest = registry.find(entry.id) ?: entry
        return try {
            val session = com.dsh.remote.quayremote.QuayRemoteAccountStore(getApplication()).load()
            if (!session.isLoggedIn || session.sessionCookie.isBlank()) {
                return AccountTicketRenewal.SessionExpired("账号登录已过期，请重新登录以恢复连接")
            }
            val client = com.dsh.remote.quayremote.QuayRemoteClient(session.baseUrl)
            var hostId = latest.accountHostId
            if (hostId.isBlank()) {
                val hostsRes = client.fetchHosts(session.sessionCookie)
                if (!hostsRes.ok) {
                    val error = hostsRes.error.orEmpty()
                    return if (error.contains("account_session_required", ignoreCase = true) ||
                        error.contains("登录会话已过期", ignoreCase = true) ||
                        error.contains("请先登录账号", ignoreCase = true)
                    ) {
                        AccountTicketRenewal.SessionExpired("账号登录已过期，请重新登录以恢复连接")
                    } else {
                        AccountTicketRenewal.Failed(error.ifBlank { "读取账号设备失败，请稍后重试" })
                    }
                }
                hostId = hostsRes.hosts.firstOrNull { h ->
                    h.entryUrl.equals(latest.url, ignoreCase = true) ||
                        h.publicUrl.equals(latest.url, ignoreCase = true) ||
                        latest.url.equals(
                            "${com.dsh.remote.quayremote.QuayRemoteModels.normalizeBaseUrl(session.baseUrl)}${h.entryPath}",
                            ignoreCase = true,
                        ) ||
                        latest.url.endsWith("/${h.hostId}", ignoreCase = true)
                }?.hostId.orEmpty()
            }
            if (hostId.isBlank()) {
                android.util.Log.w("DshVM", "account ticket renew: no hostId matched for ${latest.url}")
                return AccountTicketRenewal.Failed("未找到对应的账号设备，请重新选择设备")
            }
            val res = client.fetchTicket(session.sessionCookie, hostId)
            if (res.ok) {
                if (latest.accountHostId.isBlank()) {
                    withContext(Dispatchers.Main) {
                        upsert(latest.copy(accountHostId = hostId))
                    }
                }
                return AccountTicketRenewal.Ok(res.ticket)
            }
            val summary = "http=${res.httpStatus} code=${res.code} err=${res.error.orEmpty()}"
            if (com.dsh.remote.quayremote.QuayRemoteModels.isAccountSessionExpired(res)) {
                android.util.Log.w("DshVM", "account session expired while renewing ticket: $summary")
                AccountTicketRenewal.SessionExpired("账号登录已过期，请重新登录以恢复连接")
            } else {
                // 网络超时、5xx、限流、403 权限/风控、票据签发失败都不是账号过期。
                android.util.Log.w("DshVM", "account ticket renew failed transiently: $summary")
                AccountTicketRenewal.Failed(res.error?.takeIf { it.isNotBlank() } ?: "获取账号票据失败，请稍后重试")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("DshVM", "account ticket renew exception: ${e.message}")
            AccountTicketRenewal.Failed("获取账号票据失败：${e.message ?: "网络异常"}")
        }
    }

    /** E2eSession 在临期或 401 时同步换票：仅真正会话失效才提示重新登录。 */
    private fun renewAccountCredential(entry: GatewayEntry): E2eSession.E2eCredential? {
        val outcome = try {
            kotlinx.coroutines.runBlocking { renewAccountTicket(entry) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("DshVM", "account credential refresh exception: ${e.message}")
            return null
        }
        return when (outcome) {
            is AccountTicketRenewal.Ok -> E2eSession.E2eCredential.Account(outcome.ticket)
            is AccountTicketRenewal.SessionExpired -> {
                notifyAccountSessionExpired(outcome.message)
                null
            }
            is AccountTicketRenewal.Failed -> {
                android.util.Log.w("DshVM", "account credential refresh failed: ${outcome.message}")
                null
            }
        }
    }

    /** 账号会话确实失效：清掉过期本地会话（弹窗直接显示登录表单）并节流提示一次。 */
    private fun notifyAccountSessionExpired(message: String) {
        promptQuayRelogin(message)
        viewModelScope.launch(Dispatchers.Main) {
            quayAccountStore.clear()
            refreshQuayAccountSession()
        }
    }

    fun refreshNotificationPermission() {
        hasNotificationPermission = DshNotificationManager.hasNotificationPermission(getApplication())
    }

    fun updateNotificationPrefs(transform: (NotificationPreferences) -> NotificationPreferences) {
        val next = transform(notificationPrefs)
        notificationPrefs = next
        DshNotificationManager.savePrefs(getApplication(), next)
        if (!next.enabled || !next.backgroundKeepAlive) {
            DshKeepAliveService.stop(getApplication())
        }
    }

    fun sendTestNotification() {
        val app = getApplication<Application>()
        refreshNotificationPermission()
        if (!hasNotificationPermission) {
            actionMessage = "尚未开启系统通知权限，请先点击上方按钮授权"
            actionUndo = null
            return
        }
        val sid = activeLive?.sessionId.orEmpty()
        val host = _lastEntry?.name.orEmpty()
        val ok = DshNotificationManager.sendTestNotification(app, sessionId = sid, hostName = host)
        actionMessage = if (ok) "已发送测试通知，请查看手机通知栏" else "测试通知发送失败，请检查系统通知设置"
        actionUndo = null
    }

    fun openSystemNotificationSettings() {
        DshNotificationManager.openSystemNotificationSettings(getApplication())
    }

    /** 处理点击系统通知栏跳转回 App 的 Intent，直达对应会话并清理该会话通知。 */
    /** GitHub OAuth 深链回调带来的临时票据，等待 QuayRemote 登录弹窗消费。 */
    var pendingGithubTicket by mutableStateOf<String?>(null)
        private set

    fun consumeGithubTicket(): String? {
        val t = pendingGithubTicket
        pendingGithubTicket = null
        return t
    }

    /** 仅清掉已经处理完的那张票据，避免处理期间新到的回调票据被误清。 */
    fun clearGithubTicket(ticket: String) {
        if (pendingGithubTicket == ticket) pendingGithubTicket = null
    }

    /** 账号会话失效需要重新登录的一次性事件：续票失败时发射，UI 收集后弹出 QuayRemote 登录框自愈。 */
    private val _reLoginPrompt = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)
    val reLoginPrompt: kotlinx.coroutines.flow.SharedFlow<String> get() = _reLoginPrompt

    @Volatile private var lastReloginPromptAtMs = 0L
    private val reloginPromptCooldownMs = 30_000L

    @Synchronized
    fun promptQuayRelogin(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (lastReloginPromptAtMs != 0L && now - lastReloginPromptAtMs in 0 until reloginPromptCooldownMs) return
        lastReloginPromptAtMs = now
        _reLoginPrompt.tryEmit(reason)
    }

    /** 点击 BOT 通知后要落地的目标，等 botModeState 拉到手后再选中。 */
    private var pendingBotNotificationTarget: Pair<String, String>? = null // botId to roomId

    fun handleNotificationIntent(intent: Intent?) {
        // 点击本机 DSH 常驻通知：弹出可关闭本机 DSH 的确认弹窗。
        if (intent?.action == LocalDshService.ACTION_OPEN_CONTROL) {
            localDshControlDialogVisible = true
            return
        }
        // 客户端版本更新通知点击：立即弹出更新提示对话框（冷启动时自动拉取最新 Release）。
        if (intent?.action == DshNotificationManager.ACTION_OPEN_APP_UPDATE) {
            DshNotificationManager.cancelAppUpdateNotification(getApplication())
            openAppUpdateFromNotification()
            return
        }
        // QuayRemote GitHub 授权回调：quaybot://auth/callback?ticket=...&email=...
        val data = intent?.data
        if (data?.scheme == "quaybot" && data.host == "auth" && data.path == "/callback") {
            data.getQueryParameter("ticket")?.takeIf { it.isNotBlank() }?.let { pendingGithubTicket = it }
            return
        }
        // BOT 专属通知：切到 BOT 模式并选中对应 BOT / 群聊。
        val botId = intent?.getStringExtra(DshNotificationManager.EXTRA_BOT_ID).orEmpty()
        val roomId = intent?.getStringExtra(DshNotificationManager.EXTRA_ROOM_ID).orEmpty()
        if (botId.isNotBlank() || roomId.isNotBlank()) {
            if (activeLive != null) {
                setChatMode(ChatMode.BOT)
                pendingBotNotificationTarget = botId to roomId
                applyPendingBotNotificationTarget()
            } else {
                pendingBotNotificationTarget = botId to roomId
            }
            return
        }
        val sid = intent?.getStringExtra(DshNotificationManager.EXTRA_SESSION_ID)
            ?.takeIf { it.isNotBlank() } ?: return
        DshNotificationManager.clearSessionNotifications(getApplication(), sid)
        val live = activeLive
        if (live != null) {
            pendingNotificationSessionId = null
            openHistorical(sid)
        } else {
            pendingNotificationSessionId = sid
        }
    }

    /** 把通知指定的 BOT / 群聊落地到界面；state 尚未就绪时保存目标等待下次快照。 */
    private fun applyPendingBotNotificationTarget() {
        val target = pendingBotNotificationTarget ?: return
        val state = botModeState
        if (state == null || !state.supported) return
        val (botId, roomId) = target
        if (roomId.isNotBlank() && state.rooms.any { it.id == roomId }) {
            selectRoom(roomId)
            pendingBotNotificationTarget = null
        } else if (botId.isNotBlank()) {
            val bot = state.visibleBots.firstOrNull { it.id == botId }
            if (bot != null) {
                activeRoomId = null
                activeBotId = bot.id
                if (bot.sessionId.isNotBlank()) openBotSession(bot)
                pendingBotNotificationTarget = null
            }
        } else if (roomId.isBlank() && botId.isBlank()) {
            pendingBotNotificationTarget = null
        }
    }

    private fun bindLiveNotifications(live: LiveSession, hostName: String) {
        notificationCollectJob?.cancel()
        sessionTrackJob?.cancel()
        val app = getApplication<Application>()
        notificationCollectJob = viewModelScope.launch(Dispatchers.IO) {
            live.notificationEvents.collect { ev ->
                DshNotificationManager.postEvent(
                    context = app,
                    event = ev.copy(hostName = ev.hostName.ifBlank { hostName }),
                )
            }
        }
        sessionTrackJob = viewModelScope.launch(Dispatchers.IO) {
            live.sessionIdFlow.collect { sid ->
                DshNotificationManager.activeSessionId = sid
                if (DshNotificationManager.isAppInForeground && sid.isNotBlank()) {
                    DshNotificationManager.clearSessionNotifications(app, sid)
                }
            }
        }
    }

    /** 流体云：随 activeLive 建立岛发布器，订阅运行/审批/卡片/动作变化决定何时刷新。 */
    private fun bindIsland(live: LiveSession, hostName: String) {
        islandPublisher?.stop()
        islandCollectJob?.cancel()
        val app = getApplication<Application>()
        val source = IslandSource(app, viewModelScope, live)
        source.activeSid = live.sessionId
        source.appForeground = DshNotificationManager.isAppInForeground
        source.deviceName = hostName
        val publisher = IslandPublisher(app, viewModelScope, source)
        islandPublisher = publisher

        // 绑定悬浮窗控机会话归属解析器：精准定位哪一个会话正在调用 mcp__android__* 工具
        com.dsh.remote.device.DeviceControlOverlay.sessionOwnerResolver = {
            val curLive = activeLive
            if (curLive == null) {
                null
            } else {
                val curSid = curLive.sessionId
                val sessions = curLive.sessionsFlow.value
                val titleOf: (String) -> String = { sid ->
                    sessions.firstOrNull { it.sessionId == sid }?.title.orEmpty()
                }
                val hasActiveAndroidTool = curLive.itemsFlow.value.any { item ->
                    item.kind == com.dsh.remote.gateway.ChatTranscript.Kind.Tool &&
                        item.tool?.name?.startsWith("mcp__android__") == true &&
                        (item.toolStatus == com.dsh.remote.gateway.ChatTranscript.ToolStatus.RUNNING ||
                            item.toolStatus == com.dsh.remote.gateway.ChatTranscript.ToolStatus.STREAMING)
                }
                val existingOwner = com.dsh.remote.device.DeviceControlOverlay.controllingSessionId()
                val existingStillRunning = !existingOwner.isNullOrBlank() &&
                    sessions.any { it.sessionId == existingOwner && it.running }
                val runningSessions = sessions.filter { it.running }
                val resolvedSid = when {
                    hasActiveAndroidTool && curSid.isNotBlank() -> curSid
                    existingStillRunning -> existingOwner!!
                    runningSessions.size == 1 -> runningSessions.first().sessionId
                    curLive.runningFlow.value && curSid.isNotBlank() -> curSid
                    !existingOwner.isNullOrBlank() -> existingOwner
                    else -> curSid.takeIf { it.isNotBlank() }
                }
                resolvedSid?.let { sid ->
                    com.dsh.remote.device.DeviceControlOverlay.SessionRef(sid, titleOf(sid))
                }
            }
        }

        // 绑定悬浮急停按钮回调：仅精准终止持有手机操控权的会话（绝不误杀其他并发 Agent 会话）
        com.dsh.remote.device.DeviceControlOverlay.onEmergencyStopListener = { controllingSid ->
            if (!controllingSid.isNullOrBlank()) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { activeLive?.cancelSessionById(controllingSid) }
                }
            }
        }

        // 绑定悬浮恢复按钮回调：解除急停后自动向原控机会话发送「请继续完成未完成的操作」
        com.dsh.remote.device.DeviceControlOverlay.onResumeControlListener = { controllingSid, continueText ->
            if (controllingSid.isNotBlank() && continueText.isNotBlank()) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { activeLive?.sendPromptToSession(controllingSid, continueText) }
                }
            }
        }

        // 运行 / 审批 / 卡片 / token / 当前会话 id 变化 → 决定穿透或合并刷新
        islandCollectJob = viewModelScope.launch(Dispatchers.IO) {
            launch {
                // 仅同步「持有手机操控权的会话」最新 Agent 回复到悬浮窗，多 Agent 并发绝不串台
                var lastPushMs = 0L
                live.itemsFlow.collect { items ->
                    val sid = live.sessionId
                    if (sid.isBlank()) return@collect
                    val sessionTitle = live.sessionsFlow.value.firstOrNull { it.sessionId == sid }?.title.orEmpty()

                    // 一旦观测到本会话正在调用 mcp__android__* 工具，立即锁定本会话为手机操控权归属
                    val activeAndroidTool = items.lastOrNull {
                        it.kind == com.dsh.remote.gateway.ChatTranscript.Kind.Tool &&
                            it.tool?.name?.startsWith("mcp__android__") == true &&
                            (it.toolStatus == com.dsh.remote.gateway.ChatTranscript.ToolStatus.RUNNING ||
                                it.toolStatus == com.dsh.remote.gateway.ChatTranscript.ToolStatus.STREAMING)
                    }
                    if (activeAndroidTool != null) {
                        com.dsh.remote.device.DeviceControlOverlay.bindControllingSession(sid, sessionTitle)
                    }

                    // 严格会话隔离：非控机会话的回复与工具状态绝不写入悬浮窗
                    if (com.dsh.remote.device.DeviceControlOverlay.controllingSessionId() != sid) {
                        return@collect
                    }

                    val now = System.currentTimeMillis()
                    val latestAssistant = items.lastOrNull {
                        it.kind == com.dsh.remote.gateway.ChatTranscript.Kind.Assistant &&
                            (it.text.isNotBlank() || it.reasoning.isNotBlank())
                    }
                    val isStreaming = latestAssistant?.streaming == true
                    if (isStreaming && now - lastPushMs < 120L) return@collect
                    lastPushMs = now
                    val replyText = latestAssistant?.text?.takeIf { it.isNotBlank() }
                        ?: latestAssistant?.reasoning?.takeIf { it.isNotBlank() }?.let { "思考中：$it" }
                        ?: ""
                    val runningTool = activeAndroidTool?.tool?.name?.removePrefix("mcp__android__")
                    com.dsh.remote.device.DeviceControlOverlay.updateAgentProgress(
                        sourceSessionId = sid,
                        replyText = replyText,
                        streaming = isStreaming,
                        running = live.runningFlow.value,
                        activeToolLabel = runningTool,
                        sessionTitle = sessionTitle,
                    )
                }
            }
            launch {
                var first = true
                live.runningFlow.collect { running ->
                    val sid = live.sessionId
                    if (sid.isNotBlank() && com.dsh.remote.device.DeviceControlOverlay.controllingSessionId() == sid) {
                        com.dsh.remote.device.DeviceControlOverlay.updateAgentProgress(
                            sourceSessionId = sid,
                            replyText = com.dsh.remote.device.DeviceControlOverlay.latestAgentReply(),
                            streaming = running,
                            running = running,
                        )
                    }
                    if (first) { first = false; return@collect }
                    publisher.flushNow()
                }
            }
            launch {
                live.approvalsFlow.collect { publisher.flushNow() }
            }
            launch {
                live.cardsFlow.collect { publisher.flushNow() }
            }
            launch {
                // 任务计划（todos 投影）变化 → 更新展开态计划进度
                live.todosFlow.collect { publisher.scheduleMerge() }
            }
            launch {
                live.activityFlow.collect { publisher.scheduleMerge() }
            }
            launch {
                live.sessionIdFlow.collect { sid ->
                    source.activeSid = sid
                    publisher.scheduleMerge()
                }
            }
            launch {
                // sessionsFlow 变化：多任务计数 / today + 同步后台控机会话运行态（切去聊别的会话也能准确收起）
                var first = true
                live.sessionsFlow.collect { sessions ->
                    val ownerSid = com.dsh.remote.device.DeviceControlOverlay.controllingSessionId()
                    if (!ownerSid.isNullOrBlank() && ownerSid != live.sessionId) {
                        val ownerSummary = sessions.firstOrNull { it.sessionId == ownerSid }
                        if (ownerSummary != null) {
                            com.dsh.remote.device.DeviceControlOverlay.updateControllingSessionRunning(
                                sourceSessionId = ownerSid,
                                running = ownerSummary.running,
                                sessionTitle = ownerSummary.title,
                            )
                        }
                    }
                    if (first) { first = false; return@collect }
                    publisher.scheduleMerge()
                }
            }
            launch {
                // 连接状态变化 → 静止态胶囊/面板的"在线/离线"实时更新。
                // status 以 "ready" 开头表示网关就绪（在线），其余（connecting/重连/离线/超时）为离线。
                live.status.collect { status ->
                    val online = status.startsWith("ready", ignoreCase = true)
                    publisher.setDevice(_lastEntry?.name.orEmpty(), online)
                }
            }
        }
        // 初始在线状态以当前 status 为准，而非恒定 true
        publisher.setDevice(
            hostName,
            live.status.value.startsWith("ready", ignoreCase = true),
        )
        publisher.start()
    }

    fun refreshIslandNow() {
        islandPublisher?.flushNow()
    }

    fun updateLanBridgeEnabled(enabled: Boolean) {
        if (lanBridgeEnabled == enabled) return
        lanBridgeEnabled = enabled
        prefs.edit().putBoolean("lan_bridge_enabled", enabled).apply()
    }

    fun updateLocalDshPowerSave(enabled: Boolean) {
        if (localDshPowerSave == enabled) return
        localDshPowerSave = enabled
        LocalDshPrefs.setPowerSaveEnabled(getApplication(), enabled)
    }

    fun updateLocalDshBundleMirror(url: String) {
        val clean = url.trim()
        if (localDshBundleMirror == clean) return
        localDshBundleMirror = clean
        LocalDshPrefs.setBundleMirrorBase(getApplication(), clean)
    }

    val isActiveLocalManagedDsh: Boolean
        get() = _lastEntry?.kind == ConnectionKind.LOCAL && _lastEntry?.localDshMode != "external"

    /**
     * 本机托管 DSH 的插件管理器依赖 PATH 上的 pnpm（`pnpm add/view`），而 npm 直装的
     * `@deepseek-ai/dsh` 不带 pnpm。插件安装/启用前先补齐运行时，避免 App 端一键安装
     * 得到 `spawn pnpm ENOENT`；远程或外部网关不做改动，保留原有行为。
     */
    private suspend fun ensureLocalPluginManagerRuntime(): Result<Unit> {
        if (!isActiveLocalManagedDsh) return Result.success(Unit)
        return LocalDshInstaller.ensurePnpm(getApplication())
    }

    /** 仅在本机托管 DSH 上展示插件运行时准备提示，不覆盖远程网关的安装进度。 */
    private suspend fun localPluginRuntimeHint(message: String) {
        if (!isActiveLocalManagedDsh) return
        withContext(Dispatchers.Main) {
            if (botPluginInstall.phase == BotModeModels.BotPluginInstallPhase.Checking) {
                botPluginInstall = botPluginInstall.copy(message = message)
            }
        }
    }

    /** 独立检查本机 DSH 是否有可用更新（不依赖当前活跃主机是否是本机 DSH）。 */
    fun checkLocalDshUpdate(onResult: (Result<LocalDshUpdateCheckResult>) -> Unit = {}) {
        dshUpdateJob?.cancel()
        dshUpdateState = "checking"
        dshUpdateError = null
        dshUpdateJob = viewModelScope.launch(Dispatchers.IO) {
            val res = LocalDshInstaller.checkUpdate(getApplication())
            withContext(Dispatchers.Main) {
                res.onSuccess { info ->
                    localDshUpdateCheck = info
                    dshLatestVersion = info.latestVersion
                    dshUpdateState = if (info.hasUpdate) "available" else "upToDate"
                }.onFailure { err ->
                    dshUpdateState = "error"
                    dshUpdateError = err.message?.takeIf { it.isNotBlank() } ?: "检查更新失败"
                }
                onResult(res)
            }
        }
    }

    /** 执行本机 DSH 无损增量更新（失败自动回滚旧版，成功后自动重启并重连当前会话）。 */
    fun performLocalDshUpdate(onDone: () -> Unit = {}) {
        if (localDshUpdating) return
        localDshUpdateJob?.cancel()
        localDshUpdating = true
        localDshUpdateProgressText = "正在准备本机 DSH 无损增量更新…"
        localDshUpdateFraction = 0.05f
        localDshUpdateJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val outcome = LocalDshInstaller.updateEngine(
                    context = getApplication(),
                    onProgress = { p ->
                        viewModelScope.launch(Dispatchers.Main) {
                            localDshUpdateProgressText = p.detail
                            localDshUpdateFraction = p.fraction
                        }
                    },
                )
                withContext(Dispatchers.Main) {
                    localDshUpdating = false
                    localDshUpdateProgressText = ""
                    localDshUpdateFraction = null
                    dshLatestVersion = outcome.meta.dshVersion
                    dshUpdateState = "upToDate"
                    localDshUpdateCheck = LocalDshUpdateCheckResult(
                        currentVersion = outcome.meta.dshVersion,
                        latestVersion = outcome.meta.dshVersion,
                        hasUpdate = false,
                        source = outcome.source,
                    )
                    val srcText = if (outcome.source == LocalDshUpdateSource.BUNDLE) "预构建增量包" else "官方 npm 源"
                    actionMessage = "本机 DSH 已无损更新至 v${outcome.meta.dshVersion}（$srcText），正在重连…"
                    actionUndo = null
                    onDone()
                    val localEntry = _lastEntry?.takeIf { it.kind == ConnectionKind.LOCAL && it.localDshMode != "external" }
                        ?: registry.entries.firstOrNull { it.kind == ConnectionKind.LOCAL && it.localDshMode != "external" }
                    if (localEntry != null) {
                        closeActiveOnly()
                        connectAndChat(localEntry, freshSession = false, forceRestart = true)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(Dispatchers.Main) {
                    localDshUpdating = false
                    localDshUpdateProgressText = ""
                    localDshUpdateFraction = null
                }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    localDshUpdating = false
                    localDshUpdateProgressText = ""
                    localDshUpdateFraction = null
                    dshUpdateState = "error"
                    dshUpdateError = e.message ?: "更新失败"
                    actionMessage = e.message ?: "本机 DSH 更新失败（已自动回滚旧版）"
                    actionUndo = null
                }
            }
        }
    }

    /** 已固定（TOFU）的 SSH 主机密钥条目数。 */
    fun knownHostsCount(): Int = runCatching { KnownHostsStore.lines().size }.getOrDefault(0)

    /**
     * 清空已固定的主机密钥：所有 SSH 主机下次连接将重新走 TOFU。
     * 仅用于主机确实重装/换钥后的人工重置。
     */
    fun resetKnownHosts(): Boolean = runCatching { KnownHostsStore.clear() }.getOrDefault(false)

    /** 会话消息本地缓存（设置页可开关/改上限/清除） */
    val sessionCache = com.dsh.remote.gateway.SessionCache(app.applicationContext)

    var registry by mutableStateOf(store.load())
        private set

    var testReport by mutableStateOf<Map<String, ConnectionTester.TestReport>>(emptyMap())
        private set

    var testing by mutableStateOf<String?>(null)   // 正在测试的 entryId
        private set

    /** 账号免密绑定的一次性票据（仅本次连接使用，用后即清，不持久化）。 */
    private var pendingAccountTicket: String = ""

    /** 聊天页的活跃会话（隧道/登录/ready 全部完成） */
    var activeLive by mutableStateOf<LiveSession?>(null)
        private set

    /** 当前选中的 Codex 桌面/远程主机（与 activeLive 互斥）。 */
    var activeCodexEntry by mutableStateOf<GatewayEntry?>(null)
        private set

    /** 全局托管的 Codex 控制器（退后台不断联、支持流体云一键操作）。 */
    var activeCodexController by mutableStateOf<CodexChatController?>(null)
        private set

    /** 当前选中的 Antigravity 桌面/远程主机（与 activeLive / activeCodexEntry 互斥）。 */
    var activeAntigravityEntry by mutableStateOf<GatewayEntry?>(null)
        private set

    /** 全局托管的 Antigravity 控制器（退后台不断联、支持流体云一键操作）。 */
    var activeAntigravityController by mutableStateOf<AntigravityChatController?>(null)
        private set

    /** 当前选中的 Hermes 远程主机（与 activeLive / Codex / Antigravity 互斥）。 */
    var activeHermesEntry by mutableStateOf<GatewayEntry?>(null)
        private set

    private val remoteSnapshotCache by lazy { RemoteHostSnapshotCache(getApplication()) }
    @Volatile private var latestRemoteAgentSnapshot: RemoteAgentLiveSnapshot? = null

    /** 当前聊天页对应的连接名 */
    var activeEntryName by mutableStateOf("")
        private set

    /** 聊天页是否可见（移除单独网关首页，始终留在主聊天视图） */
    var inChat by mutableStateOf(true)
        private set

    /** 会话选择页可见 */
    var showPicker by mutableStateOf(false)
        private set

    /** 连接中的状态提示 */
    var connectingStatus by mutableStateOf<String?>(null)
        private set

    /** 主页面顶部胶囊状态提示（正在连接中 / 连接成功 / 失败重试） */
    var connectionBannerText by mutableStateOf<String?>(null)
        private set
    var connectionBannerBusy by mutableStateOf(false)
        private set
    var connectionBannerSuccess by mutableStateOf(false)
        private set
    var connectionBannerError by mutableStateOf(false)
        private set
    private var bannerDismissJob: Job? = null

    /** 启动进入模式："resume"（默认，自动同步并恢复主机最近活跃会话） / "new"（每次重进新开一页） */
    var startupSessionMode by mutableStateOf(
        prefs.getString("startup_session_mode_v2", "resume")?.takeIf { it == "new" || it == "resume" } ?: "resume",
    )
        private set

    fun updateStartupSessionMode(mode: String) {
        val norm = if (mode == "new") "new" else "resume"
        startupSessionMode = norm
        prefs.edit()
            .putString("startup_session_mode_v2", norm)
            .putString("startup_session_mode", norm)
            .apply()
    }

    /** 右侧边栏当前激活页签："trajectory"（轨迹） / "usage"（性能用量），关闭侧边栏与重启均记住上次页面。 */
    var rightSidebarTab by mutableStateOf(
        prefs.getString("right_sidebar_tab", "trajectory")?.takeIf { it == "trajectory" || it == "usage" } ?: "trajectory",
    )
        private set

    fun updateRightSidebarTab(tab: String) {
        val norm = if (tab == "usage") "usage" else "trajectory"
        if (rightSidebarTab == norm) return
        rightSidebarTab = norm
        prefs.edit().putString("right_sidebar_tab", norm).apply()
    }

    private fun showConnectingBanner(text: String) {
        bannerDismissJob?.cancel()
        connectingStatus = text
        connectionBannerText = text
        connectionBannerBusy = true
        connectionBannerSuccess = false
        connectionBannerError = false
    }

    private fun showConnectedBanner(name: String) {
        bannerDismissJob?.cancel()
        connectingStatus = null
        connectionBannerText = if (name.isNotBlank()) "连接成功 · $name" else "连接成功"
        connectionBannerBusy = false
        connectionBannerSuccess = true
        connectionBannerError = false
        bannerDismissJob = viewModelScope.launch {
            delay(2400)
            if (connectionBannerSuccess) {
                connectionBannerText = null
                connectionBannerSuccess = false
            }
        }
    }

    private fun showErrorBanner(text: String) {
        bannerDismissJob?.cancel()
        connectingStatus = text
        connectionBannerText = text
        connectionBannerBusy = false
        connectionBannerSuccess = false
        connectionBannerError = true
    }

    fun addSsh(
        name: String,
        sshHost: String,
        dshPath: String,
        remotePort: Int,
        localPort: Int,
        password: String = "",
        keyName: String = "",
        adopt: Boolean = false,
    ): GatewayEntry {
        val entry = GatewayEntry(
            id = UUID.randomUUID().toString(),
            kind = ConnectionKind.SSH,
            name = name.trim().ifBlank { sshHost.trim() },
            sshHost = sshHost.trim(),
            dshPath = dshPath.trim(),
            remotePort = remotePort,
            localPort = localPort,
            password = password,
            keyName = keyName,
            adopt = adopt,
        )
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) connectAndChat(entry, freshSession = startupSessionMode == "new")
        return entry
    }

    /** 为 Codex / Antigravity 网关模式构造共享的 QuayRemote E2EE 传输提供者（复用账号登录态、LAN 探测与指纹固定）。 */
    fun createRemoteGatewaySessionProvider(entry: GatewayEntry): com.dsh.remote.gateway.RemoteGatewaySessionProvider =
        com.dsh.remote.gateway.RemoteGatewaySessionProvider(
            entry = entry,
            context = getApplication(),
            accountStore = quayAccountStore,
            identityPinStore = com.dsh.remote.net.HostIdentityPinStore.forContext(getApplication()),
            onPskRenewed = { newPsk ->
                viewModelScope.launch {
                    val latest = registry.entries.firstOrNull { it.id == entry.id } ?: entry
                    if (latest.e2ePsk != newPsk) {
                        upsert(latest.copy(e2ePsk = newPsk))
                    }
                }
            },
        )

    /** 读取当前已登录 QuayRemote 账号下已启动且在线的宿主机列表（供网关表单与选择器绑定）。 */
    suspend fun loadQuayAccountHosts(expectedAgentType: String = ""): List<com.dsh.remote.quayremote.QuayRemoteModels.Host> {
        val session = quayAccountStore.load()
        if (!session.isLoggedIn) {
            remoteAccountHosts = emptyList()
            remoteAccountHostsLoaded = false
            remoteGatewayOnline = emptyMap()
            return emptyList()
        }
        val client = com.dsh.remote.quayremote.QuayRemoteClient(baseUrl = session.baseUrl)
        val res = client.fetchHosts(session.sessionCookie)
        if (res.ok && quayAccountSession.sessionCookie == session.sessionCookie) {
            applyRemoteAccountHosts(res.hosts, session.sessionCookie)
            return com.dsh.remote.quayremote.QuayRemoteModels.filterActiveRemotes(res.hosts, expectedAgentType)
        }
        return emptyList()
    }

    /**
     * 从账号设备列表直接选中某个在线 remote：
     * - 复用已有同 `accountHostId` 条目或按 `agentType` 创建对应类型条目；
     * - 若目标为 Hermes 且本地尚无保存的 Hermes 账号密码，返回 false 交由 UI 弹出表单补全。
     */
    fun connectRemoteHost(
        host: com.dsh.remote.quayremote.QuayRemoteModels.Host,
        ticket: String = "",
    ): Boolean {
        val deviceUrl = host.entryUrl.ifBlank { host.publicUrl }.ifBlank {
            com.dsh.remote.quayremote.QuayRemoteModels.buildDeviceUrl(getQuayBaseUrl(), host)
        }
        val normalizedHostId = host.hostId.trim().trim('/')
        val existing = registry.entries.firstOrNull {
            it.accountHostId.equals(normalizedHostId, ignoreCase = true)
        }
        return when (host.connectionKind) {
            ConnectionKind.ANTIGRAVITY -> {
                val target = if (existing != null && existing.kind == ConnectionKind.ANTIGRAVITY) {
                    existing.copy(url = deviceUrl, remoteTransport = com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY)
                        .also { upsert(it) }
                } else {
                    addAntigravity(
                        name = host.displayName.ifBlank { normalizedHostId },
                        remoteTransport = com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY,
                        url = deviceUrl,
                        accountHostId = normalizedHostId,
                    )
                }
                openAntigravity(target)
                true
            }
            ConnectionKind.CODEX -> {
                val target = if (existing != null && existing.kind == ConnectionKind.CODEX) {
                    existing.copy(url = deviceUrl, remoteTransport = com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY)
                        .also { upsert(it) }
                } else {
                    addCodex(
                        name = host.displayName.ifBlank { normalizedHostId },
                        remoteTransport = com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY,
                        url = deviceUrl,
                        accountHostId = normalizedHostId,
                    )
                }
                openCodex(target)
                true
            }
            ConnectionKind.HERMES -> {
                if (existing != null && existing.kind == ConnectionKind.HERMES &&
                    existing.hermesUsername.isNotBlank() && existing.hermesPassword.isNotBlank()
                ) {
                    openHermes(existing)
                    true
                } else {
                    false
                }
            }
            else -> {
                addGatewayWithAccountTicket(
                    name = host.displayName.ifBlank { normalizedHostId },
                    url = deviceUrl,
                    ticket = ticket,
                    accountHostId = normalizedHostId,
                )
                true
            }
        }
    }

    /**
     * 添加 Codex 远程主机：支持 QuayRemote 网关（LAN 直连 / 多中继 E2EE）与 SSH 隧道双模式。
     */
    fun addCodex(
        name: String,
        sshHost: String = "",
        codexPath: String = "",
        codexCwd: String = "",
        codexPort: Int = 0,
        codexEnv: String = "",
        password: String = "",
        keyName: String = "",
        remoteTransport: String = com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
        url: String = "",
        accountHostId: String = "",
        connectPassword: String = "",
        e2ePsk: String = "",
        allowInsecureTls: Boolean = false,
    ): GatewayEntry {
        val extractedPsk = e2ePsk.trim().ifBlank { com.dsh.remote.gateway.extractFragmentPsk(url) }
        val (cleanUrl, _) = com.dsh.remote.gateway.normalizeGatewayUrlAndToken(url)
        val isGw = remoteTransport.equals(com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY, ignoreCase = true)
        val fallbackName = if (isGw) {
            accountHostId.trim().ifBlank { cleanUrl.ifBlank { "Codex 网关" } }
        } else {
            sshHost.trim()
        }
        val entry = GatewayEntry(
            id = UUID.randomUUID().toString(),
            kind = ConnectionKind.CODEX,
            name = name.trim().ifBlank { fallbackName },
            sshHost = if (isGw) "" else sshHost.trim(),
            codexPath = if (isGw) "" else codexPath.trim(),
            codexCwd = codexCwd.trim(),
            codexPort = if (isGw) 0 else codexPort.coerceAtLeast(0),
            codexEnv = if (isGw) "" else codexEnv.trim(),
            password = if (isGw) "" else password,
            keyName = if (isGw) "" else keyName,
            remoteTransport = if (isGw) com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY else com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
            url = if (isGw) cleanUrl else "",
            accountHostId = if (isGw) accountHostId.trim().trim('/') else "",
            connectPassword = if (isGw) connectPassword else "",
            e2ePsk = if (isGw) extractedPsk else "",
            allowInsecureTls = if (isGw) allowInsecureTls else false,
        )
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) {
            openCodex(entry)
        }
        return entry
    }

    /** 添加 Antigravity 桌面/远程主机：支持 QuayRemote 网关（LAN 直连 / 多中继 E2EE）与 SSH 隧道双模式。 */
    fun addAntigravity(
        name: String,
        sshHost: String = "",
        antigravityPath: String = "",
        antigravityCwd: String = "",
        useDesktopData: Boolean = true,
        password: String = "",
        keyName: String = "",
        remoteTransport: String = com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
        url: String = "",
        accountHostId: String = "",
        connectPassword: String = "",
        e2ePsk: String = "",
        allowInsecureTls: Boolean = false,
    ): GatewayEntry {
        val extractedPsk = e2ePsk.trim().ifBlank { com.dsh.remote.gateway.extractFragmentPsk(url) }
        val (cleanUrl, _) = com.dsh.remote.gateway.normalizeGatewayUrlAndToken(url)
        val isGw = remoteTransport.equals(com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY, ignoreCase = true)
        val fallbackName = if (isGw) {
            accountHostId.trim().ifBlank { cleanUrl.ifBlank { "Antigravity 网关" } }
        } else {
            sshHost.trim()
        }
        val entry = GatewayEntry(
            id = UUID.randomUUID().toString(),
            kind = ConnectionKind.ANTIGRAVITY,
            name = name.trim().ifBlank { fallbackName },
            sshHost = if (isGw) "" else sshHost.trim(),
            antigravityPath = if (isGw) "" else antigravityPath.trim(),
            antigravityCwd = antigravityCwd.trim(),
            antigravityUseDesktopData = useDesktopData,
            antigravityAppDataDir = if (useDesktopData) "antigravity" else "antigravity-cli",
            antigravityDesktopMigrated = true,
            password = if (isGw) "" else password,
            keyName = if (isGw) "" else keyName,
            remoteTransport = if (isGw) com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY else com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
            url = if (isGw) cleanUrl else "",
            accountHostId = if (isGw) accountHostId.trim().trim('/') else "",
            connectPassword = if (isGw) connectPassword else "",
            e2ePsk = if (isGw) extractedPsk else "",
            allowInsecureTls = if (isGw) allowInsecureTls else false,
        )
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) {
            openAntigravity(entry)
        }
        return entry
    }

    fun addGateway(
        name: String,
        url: String,
        launchToken: String,
        connectPassword: String = "",
        e2ePsk: String = "",
    ): GatewayEntry {
        val extractedPsk = e2ePsk.trim().ifBlank { extractFragmentPsk(url) }
        val (cleanUrl, cleanToken) = normalizeGatewayUrlAndToken(url, launchToken)
        val entry = GatewayEntry(
            id = UUID.randomUUID().toString(),
            kind = ConnectionKind.GATEWAY,
            name = name.trim().ifBlank { cleanUrl },
            url = cleanUrl,
            launchToken = if (extractedPsk.isNotBlank()) "" else cleanToken,
            connectPassword = connectPassword,
            e2ePsk = extractedPsk,
        )
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) connectAndChat(entry, freshSession = startupSessionMode == "new")
        return entry
    }

    /** 添加 Hermes Agent 远程主机（QuayRemote E2EE 中继 / 网关直连 / SSH 隧道到远端 Dashboard）。 */
    fun addHermes(
        name: String,
        mode: String,
        gatewayUrl: String = "",
        sshHost: String = "",
        password: String = "",
        keyName: String = "",
        dashboardHost: String = "127.0.0.1",
        dashboardPort: Int = 9119,
        hermesUsername: String = "",
        hermesPassword: String = "",
        screenHostId: String = "",
        remoteTransport: String = com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
        url: String = "",
        accountHostId: String = "",
        connectPassword: String = "",
        e2ePsk: String = "",
        allowInsecureTls: Boolean = false,
    ): GatewayEntry {
        val cleanMode = when {
            mode.equals("relay", ignoreCase = true) ||
                remoteTransport.equals(com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY, ignoreCase = true) -> "relay"
            mode.equals("ssh", ignoreCase = true) -> "ssh"
            else -> "gateway"
        }
        val isRelay = cleanMode == "relay"
        val extractedPsk = e2ePsk.trim().ifBlank { com.dsh.remote.gateway.extractFragmentPsk(url) }
        val (cleanRelayUrl, _) = com.dsh.remote.gateway.normalizeGatewayUrlAndToken(url)
        val cleanHostId = accountHostId.trim().trim('/')
        val rawUrl = gatewayUrl.trim()
        val normalizedUrl = if (cleanMode == "gateway" && rawUrl.isNotBlank()) {
            (if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) rawUrl else "http://$rawUrl")
                .trimEnd('/')
        } else ""
        val fallbackName = when (cleanMode) {
            "relay" -> cleanHostId.ifBlank { cleanRelayUrl.ifBlank { "Hermes 中继" } }
            "ssh" -> sshHost.trim()
            else -> normalizedUrl.ifBlank { "Hermes" }
        }
        val entry = GatewayEntry(
            id = UUID.randomUUID().toString(),
            kind = ConnectionKind.HERMES,
            name = name.trim().ifBlank { fallbackName },
            hermesMode = cleanMode,
            hermesGatewayUrl = normalizedUrl,
            sshHost = if (cleanMode == "ssh") sshHost.trim() else "",
            password = if (cleanMode == "ssh") password else "",
            keyName = if (cleanMode == "ssh") keyName else "",
            hermesDashboardHost = dashboardHost.trim().ifBlank { "127.0.0.1" },
            hermesDashboardPort = dashboardPort.takeIf { it in 1..65535 } ?: 9119,
            hermesUsername = hermesUsername.trim(),
            hermesPassword = hermesPassword,
            hermesScreenHostId = if (isRelay) cleanHostId else screenHostId.trim().trim('/'),
            remoteTransport = if (isRelay) com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY else com.dsh.remote.gateway.REMOTE_TRANSPORT_SSH,
            url = if (isRelay) cleanRelayUrl else "",
            accountHostId = if (isRelay) cleanHostId else "",
            connectPassword = if (isRelay) connectPassword else "",
            e2ePsk = if (isRelay) extractedPsk else "",
            allowInsecureTls = if (isRelay) allowInsecureTls else false,
        )
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) {
            openHermes(entry)
        }
        return entry
    }

    /**
     * 自动识别连接：填入一个地址，按形态判断是 SSH 网关还是 GATEWAY 直连，
     * 构造对应条目并持久化。返回新建条目，UI 可据此立即测试/连接。
     *
     * - http(s)://… / host:port/path       → GATEWAY（本地部署版）
     * - user@host[:port] / ssh://… / host  → SSH（客户端托管隧道版）
     */
    /** 账号免密绑定：建或复用 Gateway 条目并带一次性票据连接（票据不持久化；仅持久化非敏感的 hostId 供重连续票）。 */
    fun addGatewayWithAccountTicket(name: String, url: String, ticket: String, accountHostId: String = ""): GatewayEntry {
        val (cleanUrl, _) = normalizeGatewayUrlAndToken(url, "")
        val cleanHostId = accountHostId.trim().trim('/')
        val existing = if (cleanHostId.isNotBlank()) {
            registry.entries.firstOrNull {
                it.kind == ConnectionKind.GATEWAY && it.accountHostId.equals(cleanHostId, ignoreCase = true)
            }
        } else {
            null
        }
        val entry = if (existing != null) {
            existing.copy(
                name = name.trim().ifBlank { existing.name },
                url = cleanUrl,
                accountHostId = cleanHostId,
            )
        } else {
            GatewayEntry(
                id = UUID.randomUUID().toString(),
                kind = ConnectionKind.GATEWAY,
                name = name.trim().ifBlank { cleanUrl },
                url = cleanUrl,
                accountHostId = cleanHostId,
            )
        }
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) {
            connectAndChat(entry, freshSession = startupSessionMode == "new", accountTicket = ticket)
        } else {
            switchHost(entry, accountTicket = ticket)
        }
        return entry
    }

    /**
     * 添加或复用「本机 DSH」主机并立即自托管绑定连接。
     * 若注册表已存在同模式本机 DSH 条目，直接更新并切过去，避免产生重复的本机条目。
     */
    fun addOrConnectLocalDsh(
        name: String = "本机 DSH",
        port: Int = 0,
        mode: String = "managed",
        externalUrl: String = "",
        externalToken: String = "",
    ): GatewayEntry {
        val cleanMode = if (mode == "external") "external" else "managed"
        val (cleanUrl, cleanToken) = if (cleanMode == "external") {
            normalizeGatewayUrlAndToken(externalUrl.ifBlank { "http://127.0.0.1:${port.takeIf { it > 0 } ?: LocalDshMeta.DEFAULT_LOCAL_DSH_PORT}" }, externalToken)
        } else {
            val p = port.takeIf { it in 1024..65535 } ?: 0
            (if (p > 0) "http://127.0.0.1:$p" else "http://127.0.0.1") to ""
        }
        val existing = registry.entries.firstOrNull {
            it.kind == ConnectionKind.LOCAL && (it.localDshMode.ifBlank { "managed" }) == cleanMode
        }
        val entry = if (existing != null) {
            existing.copy(
                name = name.trim().ifBlank { existing.name },
                url = cleanUrl,
                launchToken = cleanToken,
                localDshPort = port.coerceAtLeast(0),
                localDshMode = cleanMode,
                authCookieJson = "",
            )
        } else {
            GatewayEntry(
                id = UUID.randomUUID().toString(),
                kind = ConnectionKind.LOCAL,
                name = name.trim().ifBlank { "本机 DSH" },
                url = cleanUrl,
                launchToken = cleanToken,
                localDshPort = port.coerceAtLeast(0),
                localDshMode = cleanMode,
            )
        }
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) {
            connectAndChat(entry, freshSession = startupSessionMode == "new")
        } else if (activeLive?.entryId == entry.id) {
            closeActiveOnly()
            connectAndChat(entry, freshSession = false)
        } else {
            switchHost(entry)
        }
        return entry
    }

    /** 停止本机托管 DSH 服务（不会删除主机条目或已部署环境）。 */
    fun stopLocalDsh() {
        viewModelScope.launch {
            if (_lastEntry?.kind == ConnectionKind.LOCAL && _lastEntry?.localDshMode != "external") {
                closeActiveOnly()
                connectionBannerText = "本机 DSH 已停止"
                connectionBannerBusy = false
                connectionBannerSuccess = false
                connectionBannerError = false
            }
            LocalDshRuntime.stop(getApplication())
            actionMessage = "已停止本机 DSH 服务"
            actionUndo = null
        }
    }

    fun dismissLocalDshControlDialog() {
        localDshControlDialogVisible = false
    }

    fun stopLocalDshFromNotification() {
        localDshControlDialogVisible = false
        stopLocalDsh()
    }

    /** 清理本机已部署的 DSH 运行环境（释放存储空间，可随时重新一键部署）。 */
    fun uninstallLocalDsh(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            if (_lastEntry?.kind == ConnectionKind.LOCAL && _lastEntry?.localDshMode != "external") {
                closeActiveOnly()
            }
            LocalDshInstaller.uninstall(getApplication())
            actionMessage = "已清理本机 DSH 环境"
            actionUndo = null
            onDone()
        }
    }

    fun addAuto(name: String, input: String, launchToken: String = "", adopt: Boolean = false): GatewayEntry {
        val raw = input.trim()
        val kind = detectConnectionKind(raw)
        val entry = when (kind) {
            ConnectionKind.GATEWAY -> {
                val (cleanUrl, cleanToken) = normalizeGatewayUrlAndToken(raw, launchToken)
                GatewayEntry(
                    id = UUID.randomUUID().toString(),
                    kind = ConnectionKind.GATEWAY,
                    name = name.trim().ifBlank { cleanUrl },
                    url = cleanUrl,
                    launchToken = cleanToken,
                )
            }
            ConnectionKind.SSH -> {
                var s = raw.removePrefix("ssh://")
                // 分离可选的用户名/主机/端口；保留 user@host:port 原样给 sshHost
                val sshHost = s
                GatewayEntry(
                    id = UUID.randomUUID().toString(),
                    kind = ConnectionKind.SSH,
                    name = name.trim().ifBlank { sshHost },
                    sshHost = sshHost,
                    adopt = adopt,
                )
            }
            ConnectionKind.CODEX -> {
                val sshHost = raw.removePrefix("ssh://")
                GatewayEntry(
                    id = UUID.randomUUID().toString(),
                    kind = ConnectionKind.CODEX,
                    name = name.trim().ifBlank { sshHost },
                    sshHost = sshHost,
                )
            }
            ConnectionKind.ANTIGRAVITY -> {
                val sshHost = raw.removePrefix("ssh://")
                GatewayEntry(
                    id = UUID.randomUUID().toString(),
                    kind = ConnectionKind.ANTIGRAVITY,
                    name = name.trim().ifBlank { sshHost },
                    sshHost = sshHost,
                )
            }
            ConnectionKind.HERMES -> GatewayEntry(
                id = UUID.randomUUID().toString(),
                kind = ConnectionKind.HERMES,
                name = name.trim().ifBlank { "Hermes" },
                hermesGatewayUrl = raw,
            )
            ConnectionKind.LOCAL -> GatewayEntry(
                id = UUID.randomUUID().toString(),
                kind = ConnectionKind.LOCAL,
                name = name.trim().ifBlank { "本机 DSH" },
                localDshMode = "managed",
            )
        }
        upsert(entry)
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null) connectAndChat(entry, freshSession = startupSessionMode == "new")
        return entry
    }

    fun update(entry: GatewayEntry) = upsert(entry)

    fun delete(id: String) {
        val removed = registry.find(id)
        registry = GatewayRegistry(registry.entries.filterNot { it.id == id })
        persist()
        if (removed?.kind == ConnectionKind.LOCAL && registry.entries.none { it.kind == ConnectionKind.LOCAL }) {
            viewModelScope.launch { LocalDshRuntime.stop(getApplication()) }
        }
        if (activeLive?.entryId == id || _lastEntry?.id == id) {
            closeActiveOnly()
            val next = registry.entries.firstOrNull()
            if (next != null) {
                connectAndChat(next, freshSession = startupSessionMode == "new")
            } else {
                _lastEntry = null
                activeEntryName = ""
                prefs.edit().remove("lastEntryId").apply()
                bannerDismissJob?.cancel()
                connectionBannerText = "未配置主机，点左上角添加"
                connectionBannerBusy = false
                connectionBannerSuccess = false
                connectionBannerError = false
            }
        }
    }

    fun runTest(entry: GatewayEntry) {
        viewModelScope.launch {
            testing = entry.id
            val report = when (entry.kind) {
                ConnectionKind.SSH -> tester.testSsh(entry)
                ConnectionKind.GATEWAY -> tester.testGateway(entry)
                ConnectionKind.LOCAL -> tester.testLocal(getApplication(), entry)
                ConnectionKind.CODEX -> tester.testCodex(entry, ::createRemoteGatewaySessionProvider)
                ConnectionKind.ANTIGRAVITY -> tester.testAntigravity(entry, ::createRemoteGatewaySessionProvider)
                ConnectionKind.HERMES -> tester.testHermes(entry, ::createRemoteGatewaySessionProvider)
            }
            testReport = testReport + (entry.id to report)
            testing = null
            upsert(entry.copy(lastTestedAt = System.currentTimeMillis(), lastTestSummary = report.summary))
        }
    }

    /**
     * 连接并进入聊天：SSH → 隧道+token→cookie；Gateway → token→cookie。
     * 全部成功后建 LiveSession（mux ready + follow）。
     */
    fun connectAndChat(
        entry: GatewayEntry,
        freshSession: Boolean = startupSessionMode == "new",
        forceRestart: Boolean = false,
        /** 账号免密绑定票据：一次性即时连接用，不持久化（过期作废）。 */
        accountTicket: String = "",
    ) {
        if (entry.kind == ConnectionKind.CODEX) {
            openCodex(entry)
            return
        }
        if (entry.kind == ConnectionKind.ANTIGRAVITY) {
            openAntigravity(entry)
            return
        }
        if (entry.kind == ConnectionKind.HERMES) {
            openHermes(entry)
            return
        }
        // 已连上就不重复连；但只有「已就绪」才算，正在连/连接卡死时允许重入
        if (activeLive != null) return
        if (activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) closeActiveOnly()
        connectJob?.cancel()
        showConnectingBanner("正在连接中…")
        activeEntryName = entry.name
        _lastEntry = entry
        pendingAccountTicket = accountTicket
        prefs.edit().putString("lastEntryId", entry.id).apply()
        inChat = true
        connectJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // 本次自动恢复开始时的用户导航代号；期间用户点新建/切会话/切模式后，自动恢复不再抢页面。
            val navGenAtConnect = sessionNavigationGeneration
            try {
                // 账号免密连续票：未显式传 ticket 但条目关联了 QuayRemote 账号设备时，
                // 用加密保存的账号会话换取本次绑定票据；失败原因由结果类型区分，不能一律当成登录过期。
                var preRenewedTicketOutcome: AccountTicketRenewal? = null
                if (entry.kind == ConnectionKind.GATEWAY && entry.accountHostId.isNotBlank() && pendingAccountTicket.isBlank()) {
                    val renewed = renewAccountTicket(entry)
                    preRenewedTicketOutcome = renewed
                    if (renewed is AccountTicketRenewal.Ok) pendingAccountTicket = renewed.ticket
                }
                var localPort = 0
                var hostHeader = ""
                var baseUrl: String? = null
                val cookieJar = MemoryCookieJar()
                cookieJarHolder = cookieJar
                var tunnel: SshTunnelConnector? = null
                var e2eSession: E2eSession? = null
                var accountCleanUrl = ""
                var accountModeAtConnect = connectionMode
                when (entry.kind) {
                    ConnectionKind.CODEX -> return@launch
                    ConnectionKind.ANTIGRAVITY -> return@launch
                    ConnectionKind.HERMES -> return@launch
                    ConnectionKind.SSH -> {
                        val connector = SshTunnelConnector(
                            sshHost = entry.sshHost,
                            dshPath = entry.dshPath,
                            remotePortRequested = entry.remotePort,
                            password = entry.password,
                            keyName = entry.keyName,
                            forceRestart = forceRestart,
                            adopt = entry.adopt,
                            lanBridgeEnabled = lanBridgeEnabled,
                        )
                        tunnel = connector
                        showConnectingBanner("正在建立 SSH 隧道…")
                        val (lp, remotePort) = connector.establishTunnel()
                        localPort = lp
                        hostHeader = connector.currentAuthority()
                        showConnectingBanner("正在连接中…")
                        var token = connector.fetchLaunchToken(remotePort)
                        val http = GatewayHttpClient(cookieJar, hostHeader = hostHeader)
                        var exchanged = token != null && http.exchangeTokenForCookie("http://127.0.0.1:$lp", token, hostHeader)
                        if (!exchanged) {
                            // 局域网首次连入时若对端桌面端刚唤醒或旧进程刚清理，静默重试一次，避免首包报错中断
                            kotlinx.coroutines.delay(500)
                            token = connector.fetchLaunchToken(remotePort)
                            exchanged = token != null && http.exchangeTokenForCookie("http://127.0.0.1:$lp", token, hostHeader)
                        }
                        if (!exchanged) {
                            connector.close()
                            showErrorBanner("连接失败，点击重试")
                            actionMessage = "凭证兑换失败：${connector.lastFetchDebug}"
                            return@launch
                        }
                    }
                    ConnectionKind.GATEWAY -> {
                        val currentEntry = registry.find(entry.id) ?: entry
                        if (currentEntry.accountHostId.isNotBlank()) {
                            val (relayUrl, _) = normalizeGatewayUrlAndToken(currentEntry.url, "")
                            if (relayUrl.isBlank()) {
                                showErrorBanner("连接失败，点击重试")
                                actionMessage = "设备地址为空，请重新登录 QuayRemote 账号选择设备"
                                return@launch
                            }
                            showConnectingBanner("正在连接中…")
                            var ticket = pendingAccountTicket
                            pendingAccountTicket = ""
                            if (ticket.isBlank()) {
                                when (val renewed = preRenewedTicketOutcome ?: renewAccountTicket(currentEntry)) {
                                    is AccountTicketRenewal.Ok -> ticket = renewed.ticket
                                    is AccountTicketRenewal.SessionExpired -> {
                                        showErrorBanner("连接失败，点击重试")
                                        actionMessage = renewed.message
                                        notifyAccountSessionExpired(renewed.message)
                                        return@launch
                                    }
                                    is AccountTicketRenewal.Failed -> {
                                        // 网络抖动/中转 5xx 等只显示失败原因，不拉起登录框。
                                        showErrorBanner("连接失败，点击重试")
                                        actionMessage = renewed.message
                                        return@launch
                                    }
                                }
                            }

                            // 按用户「连接设置」解析路由：默认中继连接；自动模式优先同域网并在异常时熔断降级到中继；手动同域网模式不自动回退。
                            val modeAtConnect = connectionMode
                            accountModeAtConnect = modeAtConnect
                            var routeSelection = resolveConnectionRoute(currentEntry, relayUrl, mode = modeAtConnect)
                            if (modeAtConnect == com.dsh.remote.net.EndpointSelector.ConnectionMode.LAN &&
                                routeSelection.route != com.dsh.remote.net.EndpointSelector.Route.LAN
                            ) {
                                val reasonLabel = when (routeSelection.reason) {
                                    "non-lan-network" -> "当前未连接 Wi-Fi 或以太网"
                                    "no-lan-candidates" -> "宿主机未上报可用的同域网地址"
                                    else -> "同域网地址探测超时或校验失败"
                                }
                                showErrorBanner("同域网连接失败，点击重试")
                                actionMessage = "$reasonLabel，可在设置中切换为「自动」或「中继连接」"
                                return@launch
                            }
                            var cleanUrl = routeSelection.baseUrl
                            var authority = gatewayAuthority(cleanUrl)
                            if (routeSelection.route == com.dsh.remote.net.EndpointSelector.Route.LAN) {
                                android.util.Log.i("DshVM", "LAN direct candidate selected (mode=${modeAtConnect.prefValue}): $cleanUrl (${routeSelection.rttMs}ms)")
                            } else {
                                android.util.Log.i("DshVM", "Relay route selected (mode=${modeAtConnect.prefValue}): ${routeSelection.reason}")
                            }

                            val pinStore = com.dsh.remote.net.HostIdentityPinStore.forContext(getApplication())
                            var lastPinMismatch: com.dsh.remote.net.HostIdentityPinStore.PinResult.Mismatch? = null
                            fun buildE2e(targetUrl: String, targetAuthority: String, initialTicket: String): E2eSession =
                                E2eSession(
                                    rawBaseUrl = targetUrl,
                                    credential = E2eSession.E2eCredential.Account(initialTicket),
                                    hostHeader = targetAuthority,
                                    allowInsecureTls = currentEntry.allowInsecureTls,
                                    credentialRefresher = {
                                        renewAccountCredential(registry.find(entry.id) ?: currentEntry)
                                    },
                                    identityPinVerifier = { tunnelId, fingerprint, spk, kid ->
                                        val deviceId = currentEntry.accountHostId.ifBlank { tunnelId.orEmpty() }
                                        if (deviceId.isBlank()) {
                                            null
                                        } else {
                                            when (val res = pinStore.verifyOrPin(deviceId, fingerprint.orEmpty(), spk, kid)) {
                                                is com.dsh.remote.net.HostIdentityPinStore.PinResult.Trusted -> {
                                                    lastPinMismatch = null
                                                    null
                                                }
                                                is com.dsh.remote.net.HostIdentityPinStore.PinResult.Mismatch -> {
                                                    lastPinMismatch = res
                                                    res.reason
                                                }
                                                is com.dsh.remote.net.HostIdentityPinStore.PinResult.Revoked -> {
                                                    lastPinMismatch = null
                                                    res.reason
                                                }
                                                is com.dsh.remote.net.HostIdentityPinStore.PinResult.Invalid -> null
                                            }
                                        }
                                    },
                                )

                            var activeE2e = buildE2e(cleanUrl, authority, ticket)
                            var bindRes = activeE2e.ensureBound()
                            val parsedRelayForFailover = runCatching { android.net.Uri.parse(relayUrl) }.getOrNull()
                            val relayOriginForFailover = if (parsedRelayForFailover != null &&
                                !parsedRelayForFailover.scheme.isNullOrBlank() &&
                                !parsedRelayForFailover.host.isNullOrBlank()
                            ) {
                                val portPart = if (parsedRelayForFailover.port > 0) ":${parsedRelayForFailover.port}" else ""
                                "${parsedRelayForFailover.scheme}://${parsedRelayForFailover.host}$portPart"
                            } else {
                                com.dsh.remote.quayremote.QuayRemoteModels.DEFAULT_BASE_URL
                            }
                            val relayPathForFailover = parsedRelayForFailover?.encodedPath.orEmpty()
                            val triedRelayOrigins = mutableSetOf<String>()
                            fun originOf(raw: String): String {
                                val u = runCatching { android.net.Uri.parse(raw) }.getOrNull() ?: return ""
                                if (u.scheme.isNullOrBlank() || u.host.isNullOrBlank()) return ""
                                val portPart = if (u.port > 0) ":${u.port}" else ""
                                return "${u.scheme}://${u.host}$portPart".trimEnd('/')
                            }
                            fun isPinSecurityFailure(reason: String): Boolean {
                                val r = reason.lowercase()
                                return r.contains("指纹") || r.contains("中间人") || r.contains("撤销") ||
                                    r.contains("fingerprint") || r.contains("revoked") || r.contains("mismatch")
                            }
                            if (routeSelection.route == com.dsh.remote.net.EndpointSelector.Route.RELAY) {
                                originOf(cleanUrl).takeIf { it.isNotBlank() }?.let { triedRelayOrigins += it }
                            }
                            if (routeSelection.route == com.dsh.remote.net.EndpointSelector.Route.LAN &&
                                bindRes !is E2eSession.BindResult.Success &&
                                bindRes !is E2eSession.BindResult.AuthRejected
                            ) {
                                android.util.Log.w("DshVM", "LAN E2EE bind failed ($bindRes), falling back to multi-domain relay: $relayUrl")
                                val relayBest = com.dsh.remote.net.EndpointSelector.selectReachableRelay(
                                    candidates = com.dsh.remote.net.RelayCircuitBreaker.buildCandidateList(relayOriginForFailover),
                                    preferred = relayOriginForFailover,
                                    totalTimeoutMs = 3_000L,
                                )
                                val fallbackUrl = if (relayPathForFailover.isNotBlank()) {
                                    "${relayBest.baseUrl.trimEnd('/')}$relayPathForFailover"
                                } else {
                                    relayUrl
                                }
                                routeSelection = com.dsh.remote.net.EndpointSelector.Selection(
                                    com.dsh.remote.net.EndpointSelector.Route.RELAY,
                                    fallbackUrl,
                                    rttMs = relayBest.rttMs,
                                    reason = "lan-bind-failed",
                                )
                                cleanUrl = fallbackUrl
                                authority = gatewayAuthority(cleanUrl)
                                originOf(cleanUrl).takeIf { it.isNotBlank() }?.let { triedRelayOrigins += it }
                                activeE2e = buildE2e(cleanUrl, authority, ticket)
                                bindRes = activeE2e.ensureBound()
                            }
                            // RELAY 路线绑定失败（非鉴权拒绝、非不支持、非指纹安全拦截）时，自动熔断当前域名并依次切换其余备用域名重试
                            if (routeSelection.route == com.dsh.remote.net.EndpointSelector.Route.RELAY) {
                                val relayCandidates = com.dsh.remote.net.RelayCircuitBreaker.buildCandidateList(relayOriginForFailover)
                                if (bindRes is E2eSession.BindResult.Success) {
                                    originOf(cleanUrl).takeIf { it.isNotBlank() }?.let {
                                        com.dsh.remote.net.RelayCircuitBreaker.shared.recordSuccess(it)
                                    }
                                } else if (bindRes is E2eSession.BindResult.Failed && !isPinSecurityFailure(bindRes.reason)) {
                                    val firstFailedOrigin = originOf(cleanUrl)
                                    if (firstFailedOrigin.isNotBlank()) {
                                        com.dsh.remote.net.RelayCircuitBreaker.shared.recordFailure(
                                            firstFailedOrigin,
                                            bindRes.reason,
                                            immediateOpen = true,
                                        )
                                    }
                                    val nextOrigins = com.dsh.remote.net.RelayCircuitBreaker.shared
                                        .orderCandidates(relayCandidates)
                                        .filter { it !in triedRelayOrigins }
                                    for (candOrigin in nextOrigins) {
                                        if (relayPathForFailover.isBlank()) break
                                        triedRelayOrigins += candOrigin
                                        val candUrl = "${candOrigin.trimEnd('/')}$relayPathForFailover"
                                        val candAuthority = gatewayAuthority(candUrl)
                                        android.util.Log.w("DshVM", "Relay E2EE bind failed on $cleanUrl (${(bindRes as? E2eSession.BindResult.Failed)?.reason}), retrying failover: $candUrl")
                                        val candE2e = buildE2e(candUrl, candAuthority, ticket)
                                        val candRes = candE2e.ensureBound()
                                        if (candRes is E2eSession.BindResult.Success) {
                                            com.dsh.remote.net.RelayCircuitBreaker.shared.recordSuccess(candOrigin)
                                            routeSelection = routeSelection.copy(
                                                baseUrl = candUrl,
                                                reason = "${routeSelection.reason}+bind-failover($candOrigin)",
                                            )
                                            cleanUrl = candUrl
                                            authority = candAuthority
                                            activeE2e = candE2e
                                            bindRes = candRes
                                            break
                                        }
                                        if (candRes is E2eSession.BindResult.AuthRejected || candRes is E2eSession.BindResult.Unsupported) {
                                            bindRes = candRes
                                            break
                                        }
                                        if (candRes is E2eSession.BindResult.Failed && isPinSecurityFailure(candRes.reason)) {
                                            bindRes = candRes
                                            break
                                        }
                                        val errReason = (candRes as? E2eSession.BindResult.Failed)?.reason ?: "bind_failed"
                                        com.dsh.remote.net.RelayCircuitBreaker.shared.recordFailure(
                                            candOrigin,
                                            errReason,
                                            immediateOpen = true,
                                        )
                                        bindRes = candRes
                                    }
                                }
                            }
                            when (bindRes) {
                                is E2eSession.BindResult.Success -> {
                                    pinMismatchPrompt = null
                                    activeRoute = routeSelection.route
                                    activeRouteLabel = if (routeSelection.route == com.dsh.remote.net.EndpointSelector.Route.LAN) {
                                        "局域网直连 · ${routeSelection.rttMs}ms"
                                    } else {
                                        "中继"
                                    }
                                    android.util.Log.i(
                                        "DshVM",
                                        "E2EE v${bindRes.session.protoVersion} bound via $activeRouteLabel (auth=${bindRes.session.authMode}, tunnel=${bindRes.session.tunnelId})",
                                    )
                                    e2eSession = activeE2e
                                    baseUrl = cleanUrl
                                    hostHeader = authority
                                    accountCleanUrl = cleanUrl
                                    // 持久化存储仍保留中继 relayUrl（局域网 IP 可能变化，绝不覆盖条目 URL）。
                                    val normalizedEntry = currentEntry.copy(
                                        kind = ConnectionKind.GATEWAY,
                                        url = relayUrl,
                                    )
                                    if (normalizedEntry != currentEntry) update(normalizedEntry)
                                }
                                is E2eSession.BindResult.AuthRejected -> {
                                    showErrorBanner("连接失败，点击重试")
                                    actionMessage = bindRes.reason
                                    lastPinMismatch?.let { mismatch ->
                                        pinMismatchPrompt = PinMismatchPrompt(
                                            entry = currentEntry,
                                            deviceId = mismatch.deviceId,
                                            pinnedFingerprint = mismatch.pinnedFingerprint,
                                            remoteFingerprint = mismatch.remoteFingerprint,
                                            remoteSpk = mismatch.remoteSpk,
                                            remoteKid = mismatch.remoteKid,
                                            accountTicket = ticket,
                                            reason = mismatch.reason,
                                        )
                                    }
                                    return@launch
                                }
                                is E2eSession.BindResult.Failed -> {
                                    showErrorBanner("连接失败，点击重试")
                                    actionMessage = bindRes.reason
                                    lastPinMismatch?.let { mismatch ->
                                        pinMismatchPrompt = PinMismatchPrompt(
                                            entry = currentEntry,
                                            deviceId = mismatch.deviceId,
                                            pinnedFingerprint = mismatch.pinnedFingerprint,
                                            remoteFingerprint = mismatch.remoteFingerprint,
                                            remoteSpk = mismatch.remoteSpk,
                                            remoteKid = mismatch.remoteKid,
                                            accountTicket = ticket,
                                            reason = mismatch.reason,
                                        )
                                    }
                                    return@launch
                                }
                                is E2eSession.BindResult.Unsupported -> {
                                    showErrorBanner("连接失败，点击重试")
                                    actionMessage = bindRes.reason.ifBlank {
                                        "目标设备未启用账号免密登录（宿主机插件版本过旧）"
                                    }
                                    return@launch
                                }
                            }
                        } else {
                        val effectivePsk = currentEntry.e2ePsk.ifBlank { extractFragmentPsk(currentEntry.url) }
                        val (cleanUrl, effectiveToken) = normalizeGatewayUrlAndToken(currentEntry.url, currentEntry.launchToken)
                        val authority = gatewayAuthority(cleanUrl)
                        hostHeader = authority
                        baseUrl = cleanUrl
                        if (currentEntry.authCookieJson.isNotBlank()) {
                            cookieJar.importJson(currentEntry.authCookieJson, authority)
                        }
                        val http = GatewayHttpClient(cookieJar, allowInsecureTls = currentEntry.allowInsecureTls, hostHeader = authority)
                        showConnectingBanner("正在连接中…")
                        var authed = false

                        // 0) 端到端加密（E2EE v2）优先：
                        //    账号票据 > `#k=<psk>` > 零知识连接密码（明文密码永不上网）
                        val ticketForBind = pendingAccountTicket
                        pendingAccountTicket = "" // 一次性，用后即清
                        val accountBind = ticketForBind.isNotBlank()
                        if (accountBind || effectivePsk.isNotBlank() || currentEntry.connectPassword.isNotBlank()) {
                            val cred = when {
                                ticketForBind.isNotBlank() -> E2eSession.E2eCredential.Account(ticketForBind)
                                effectivePsk.isNotBlank() -> E2eSession.E2eCredential.Psk(effectivePsk)
                                else -> E2eSession.E2eCredential.Password(currentEntry.connectPassword)
                            }
                            val candidateE2e = E2eSession(
                                rawBaseUrl = cleanUrl,
                                credential = cred,
                                hostHeader = authority,
                                allowInsecureTls = currentEntry.allowInsecureTls,
                                onPskRenewed = { newPsk, _ ->
                                    val latestNow = registry.find(entry.id) ?: return@E2eSession
                                    if (latestNow.e2ePsk != newPsk) {
                                        update(latestNow.copy(e2ePsk = newPsk))
                                    }
                                },
                                credentialRefresher = {
                                    renewAccountCredential(registry.find(entry.id) ?: currentEntry)
                                },
                            )
                            when (val bindRes = candidateE2e.ensureBound()) {
                                is E2eSession.BindResult.Success -> {
                                    e2eSession = candidateE2e
                                    authed = true
                                    android.util.Log.i("DshVM", "E2EE v${bindRes.session.protoVersion} bound (auth=${bindRes.session.authMode}, tunnel=${bindRes.session.tunnelId})")
                                }
                                is E2eSession.BindResult.AuthRejected -> {
                                    showErrorBanner("连接失败，点击重试")
                                    actionMessage = bindRes.reason
                                    return@launch
                                }
                                is E2eSession.BindResult.Failed -> {
                                    if (accountBind || effectivePsk.isNotBlank() || candidateE2e.serverStrictMode) {
                                        showErrorBanner("连接失败，点击重试")
                                        actionMessage = bindRes.reason
                                        return@launch
                                    }
                                    android.util.Log.w("DshVM", "E2EE bind failed in compat mode, trying fallback: ${bindRes.reason}")
                                }
                                is E2eSession.BindResult.Unsupported -> {
                                    if (accountBind || effectivePsk.isNotBlank()) {
                                        showErrorBanner("连接失败，点击重试")
                                        actionMessage = if (accountBind) {
                                            bindRes.reason.ifBlank { "目标设备未启用账号免密登录（宿主机插件版本过旧）" }
                                        } else {
                                            "目标网关未启用 E2EE，无法使用 #k= 加密链接"
                                        }
                                        return@launch
                                    }
                                    android.util.Log.i("DshVM", "gateway has no v2 E2EE password bind (${bindRes.reason}), falling back to legacy connect")
                                }
                            }
                        }

                        // 1) 兼容模式：若未启用 E2EE，复用 30 天有效期的 dsh-auth-* cookie
                        if (!authed && cookieJar.hasCookieFor(authority) && http.checkHealth(cleanUrl, authority)) {
                            authed = true
                        }
                        // 2a) 兼容旧版自托管网关：明文 /__dsh/connect（仅在 E2EE 探测为 Unsupported 时触达）
                        if (!authed && currentEntry.connectPassword.isNotBlank()) {
                            cookieJar.clear()
                            authed = http.exchangePasswordForCookie(cleanUrl, currentEntry.connectPassword, authority)
                            if (!authed) {
                                actionMessage = "连接密码错误或网关暂不可用"
                            }
                        }
                        // 2b) 若尚无 cookie 或旧 cookie 校验未通过，使用保存的 launchToken 兑换新 cookie
                        if (!authed && currentEntry.connectPassword.isBlank() && effectiveToken.isNotBlank()) {
                            cookieJar.clear()
                            authed = http.exchangeTokenForCookie(cleanUrl, effectiveToken, authority)
                        }
                        if (!authed) {
                            showErrorBanner("连接失败，点击重试")
                            if (actionMessage.isNullOrBlank()) actionMessage = "凭证兑换失败（过期请更新启动 token、连接密码或加密链接）"
                            return@launch
                        }
                        val exportedCookies = cookieJar.exportJson()
                        // secret_* 是桌面客户端的 browser-session 主密钥：只在内存使用，
                        // 绝不写进（即使已加密的）注册表，避免手机成为长期可伪造的会话来源。
                        val isSecretToken = effectiveToken.startsWith("secret_")
                        val persistedToken = if (isSecretToken || effectivePsk.isNotBlank()) "" else effectiveToken
                        val persistedCookies = if (isSecretToken || e2eSession != null) "" else {
                            exportedCookies.ifBlank { currentEntry.authCookieJson }
                        }
                        val updatedEntry = currentEntry.copy(
                            url = cleanUrl,
                            launchToken = persistedToken,
                            e2ePsk = effectivePsk,
                            authCookieJson = persistedCookies,
                        )
                        if (updatedEntry != currentEntry) {
                            update(updatedEntry)
                        }
                        runtimeLaunchToken = effectiveToken
                        }
                    }
                    ConnectionKind.LOCAL -> {
                        val currentEntry = registry.find(entry.id) ?: entry
                        val isExternal = currentEntry.localDshMode == "external"
                        if (isExternal) {
                            val (cleanUrl, effectiveToken) = normalizeGatewayUrlAndToken(currentEntry.url, currentEntry.launchToken)
                            val targetUrl = cleanUrl.ifBlank { "http://127.0.0.1:${currentEntry.localDshPort.takeIf { it > 0 } ?: LocalDshMeta.DEFAULT_LOCAL_DSH_PORT}" }
                            val authority = gatewayAuthority(targetUrl)
                            baseUrl = targetUrl
                            hostHeader = authority
                            if (currentEntry.authCookieJson.isNotBlank()) {
                                cookieJar.importJson(currentEntry.authCookieJson, authority)
                            }
                            val http = GatewayHttpClient(cookieJar, hostHeader = authority)
                            showConnectingBanner("正在连接本机 DSH…")
                            var authed = cookieJar.hasCookieFor(authority) && http.checkHealth(targetUrl, authority)
                            if (!authed && effectiveToken.isNotBlank()) {
                                cookieJar.clear()
                                authed = http.exchangeTokenForCookie(targetUrl, effectiveToken, authority)
                            }
                            if (!authed && http.checkHealth(targetUrl, authority)) {
                                authed = true
                            }
                            if (!authed) {
                                showErrorBanner("连接失败，点击重试")
                                actionMessage = "本机 DSH（$targetUrl）凭证兑换失败，请检查启动 token 或改用 App 内置部署"
                                return@launch
                            }
                            val exported = cookieJar.exportJson()
                            val updated = currentEntry.copy(
                                url = targetUrl,
                                launchToken = effectiveToken,
                                authCookieJson = exported.ifBlank { currentEntry.authCookieJson },
                            )
                            if (updated != currentEntry) update(updated)
                            runtimeLaunchToken = effectiveToken
                        } else {
                            showConnectingBanner("正在启动本机 DSH…")
                            val ep = LocalDshRuntime.ensureRunning(
                                context = getApplication(),
                                preferredPort = currentEntry.localDshPort,
                                forceRestart = forceRestart,
                                onDetail = { detail ->
                                    viewModelScope.launch(Dispatchers.Main) {
                                        showConnectingBanner(detail)
                                    }
                                },
                            )
                            baseUrl = ep.baseUrl
                            hostHeader = ep.authority
                            var activeEp = ep
                            var activeToken = ep.token
                            var http = GatewayHttpClient(cookieJar, hostHeader = ep.authority)
                            // 凭证优先用已持久化的 dsh-auth cookie（30 天有效），避免每次冷启动都去消费
                            // 一次性 launch token；只有 cookie 缺失/失效时才用 token 兑换。
                            var exchanged = false
                            if (currentEntry.authCookieJson.isNotBlank()) {
                                cookieJar.importJson(currentEntry.authCookieJson, ep.authority)
                                exchanged = cookieJar.hasCookieFor(ep.authority) && http.checkHealth(ep.baseUrl, ep.authority)
                            }
                            if (!exchanged) {
                                showConnectingBanner("正在绑定本机 DSH…")
                                cookieJar.clear()
                                exchanged = http.exchangeTokenForCookie(ep.baseUrl, ep.token, ep.authority)
                            }
                            // 复用进程场景下 DSH 可能已轮换启动 token，缓存的旧 token 会持续 401。
                            // 此时强制重启一次拿全新 token 再兑换，避免"一直提示凭证过期"。
                            if (!exchanged && ep.reused && !forceRestart) {
                                showConnectingBanner("本机凭证已失效，正在重启网关…")
                                val fresh = runCatching {
                                    LocalDshRuntime.ensureRunning(
                                        context = getApplication(),
                                        preferredPort = currentEntry.localDshPort,
                                        forceRestart = true,
                                    )
                                }.getOrNull()
                                if (fresh != null) {
                                    activeEp = fresh
                                    activeToken = fresh.token
                                    baseUrl = fresh.baseUrl
                                    hostHeader = fresh.authority
                                    http = GatewayHttpClient(cookieJar, hostHeader = fresh.authority)
                                    cookieJar.clear()
                                    exchanged = http.exchangeTokenForCookie(fresh.baseUrl, fresh.token, fresh.authority)
                                }
                            }
                            if (!exchanged) {
                                kotlinx.coroutines.delay(500)
                                exchanged = http.exchangeTokenForCookie(activeEp.baseUrl, activeToken, activeEp.authority)
                            }
                            if (!exchanged) {
                                showErrorBanner("连接失败，点击重试")
                                actionMessage = "本机 DSH 凭证兑换失败（端口 ${activeEp.port}）"
                                return@launch
                            }
                            val exportedCookies = cookieJar.exportJson()
                            val updated = currentEntry.copy(
                                url = activeEp.baseUrl,
                                localDshPort = currentEntry.localDshPort.takeIf { it > 0 } ?: activeEp.port,
                                localDshMode = "managed",
                                launchToken = "",
                                // 持久化已兑换的 cookie，冷启动免兑换；不再清空导致每次都重新消费 token。
                                authCookieJson = exportedCookies.ifBlank { currentEntry.authCookieJson },
                            )
                            if (updated != currentEntry) update(updated)
                            runtimeLaunchToken = activeToken
                        }
                    }
                }
                showConnectingBanner("正在连接中…")
                val lanReconnectTimes = java.util.ArrayDeque<Long>()
                val lanReconnectLock = Any()
                lanFallbackInProgress.set(false)
                // 先声明再赋值：refreshLink 里需要回头更新 live.hostHeader（端口变化时）
                lateinit var live: LiveSession
                live = LiveSession(
                    entry.id, localPort, hostHeader, cookieJar, tunnel, baseUrl, sessionCache,
                    allowInsecureTls = entry.allowInsecureTls,
                    e2eSession = e2eSession,
                    // 排队项被服务端丢弃 / 发送迟迟没有回执：聊天流里那条假气泡已撤下，
                    // 这里把原文交回输入框，用户回车即可重发（服务端并没有这条消息，不会重复）。
                    onOrphanedDraft = { text, reason ->
                        viewModelScope.launch(Dispatchers.Main) {
                            if (_composerDraft.value.isNullOrBlank()) {
                                _composerDraft.value = text
                                actionMessage = "$reason，原文已放回输入框"
                            } else {
                                actionMessage = "$reason（原文：${text.take(20)}${if (text.length > 20) "…" else ""}）"
                            }
                            actionUndo = null
                        }
                    },
                    refreshLink = refreshLink@{
                        when (entry.kind) {
                            ConnectionKind.CODEX -> false
                            ConnectionKind.ANTIGRAVITY -> false
                            ConnectionKind.HERMES -> false
                            ConnectionKind.SSH -> {
                                val connector = tunnel ?: return@refreshLink false
                                val authorityBefore = connector.currentAuthority()
                                // 只有 SSH 会话真的死了才需要重建隧道 + 重新拿 token。
                                // 纯 WS 断开（EOF/ping 超时）情况下 SSH 和 cookie 都还有效，
                                // 此时再兑换一次 token 反而会挥霍凭证 → beforeReconnect 失败 → 重连死循环。
                                val wasAlive = connector.isAlive()
                                if (!connector.ensureAlive { /* 状态由 status 流展示 */ }) {
                                    return@refreshLink false
                                }
                                // 网关可能已经重启并换了地址或端口（旧 cookie 绑定的 authority 随之失效）。
                                // authority 变了 → 必须重新拉 token 并用新的 Host 头兑换 cookie。
                                val newHostHeader = connector.currentAuthority()
                                val endpointChanged = newHostHeader != authorityBefore
                                if (wasAlive && !endpointChanged) return@refreshLink true   // SSH 没死且端点没变：沿用现有 cookie
                                val token = connector.fetchLaunchToken(connector.currentRemotePort())
                                if (token.isNullOrBlank()) {
                                    // 拿不到新 token 时不要贸然继续：沿用旧 cookie 只会得到 403
                                    connectingStatus = "网关 token 不可用，正在重试…"
                                    return@refreshLink endpointChanged.not()
                                }
                                // hostHeader 是构造参数（val），端点变了要用新的 authority 头
                                val http = GatewayHttpClient(cookieJar, hostHeader = newHostHeader)
                                if (!http.exchangeTokenForCookie(
                                        "http://127.0.0.1:${connector.boundLocalPort()}",
                                        token, newHostHeader,
                                    )
                                ) {
                                    return@refreshLink false
                                }
                                // mux/rpc 每次建连都读 hostHeader，端口变了必须同步，
                                // 否则 Host fence 会用旧 authority 校验 → 403
                                if (live.hostHeader != newHostHeader) {
                                    android.util.Log.i("DshVM", "remote port changed → hostHeader=$newHostHeader")
                                    live.hostHeader = newHostHeader
                                }
                                true
                            }
                            ConnectionKind.GATEWAY -> {
                                val latest = registry.find(entry.id) ?: entry
                                val (u, tok) = normalizeGatewayUrlAndToken(latest.url, runtimeLaunchToken ?: latest.launchToken)
                                val auth = if (accountCleanUrl.isNotBlank() && activeRoute == com.dsh.remote.net.EndpointSelector.Route.LAN) {
                                    gatewayAuthority(accountCleanUrl)
                                } else {
                                    gatewayAuthority(u)
                                }
                                if (live.hostHeader != auth) {
                                    live.hostHeader = auth
                                }
                                // E2EE 模式重连：直接重新握手/绑定（账号票据过期自动现场续票，零知识密码或 PSK 均无感恢复）
                                val activeE2e = live.e2eSession
                                if (activeE2e != null) {
                                    val latestPsk = latest.e2ePsk.ifBlank { extractFragmentPsk(latest.url) }
                                    if (activeE2e.credential is E2eSession.E2eCredential.Account) {
                                        // 自动模式下走同域网：先直接探活已缓存的 LAN /__dsh/health，
                                        // 且若 45s 内出现 ≥2 次重连/重置（典型「health 可通但数据流被 Wi-Fi/AP 黑洞」），
                                        // 立即熔断该设备的 LAN 路由 120s 并无缝回退到中继连接。
                                        if (accountModeAtConnect == com.dsh.remote.net.EndpointSelector.ConnectionMode.AUTO &&
                                            activeRoute == com.dsh.remote.net.EndpointSelector.Route.LAN &&
                                            accountCleanUrl.isNotBlank()
                                        ) {
                                            val nowMs = System.currentTimeMillis()
                                            val recentCount = synchronized(lanReconnectLock) {
                                                lanReconnectTimes.addLast(nowMs)
                                                while (lanReconnectTimes.isNotEmpty() && nowMs - lanReconnectTimes.first() > 45_000L) {
                                                    lanReconnectTimes.removeFirst()
                                                }
                                                lanReconnectTimes.size
                                            }
                                            val lanInfo = com.dsh.remote.net.EndpointSelector.inspectLanNetwork(getApplication())
                                            val lanHealthy = if (!lanInfo.available) {
                                                false
                                            } else {
                                                com.dsh.remote.net.EndpointSelector.probeCachedEndpoint(
                                                    baseUrl = accountCleanUrl,
                                                    expectedHostId = latest.accountHostId,
                                                    expectedFingerprint = activeE2e.lastFingerprint.orEmpty(),
                                                    socketFactory = lanInfo.socketFactory,
                                                )
                                            }
                                            val shouldFallback = !lanHealthy || recentCount >= 2
                                            if (shouldFallback) {
                                                val fallbackReason = if (!lanHealthy) "lan-health-unreachable" else "lan-unstable-reconnects($recentCount/45s)"
                                                lanCooldownUntilMs[entry.id] = nowMs + 120_000L
                                                if (lanFallbackInProgress.compareAndSet(false, true)) {
                                                    when (val fresh = renewAccountTicket(latest)) {
                                                        is AccountTicketRenewal.Ok -> {
                                                            android.util.Log.w("DshVM", "LAN degraded ($fallbackReason), falling back to relay for 120s")
                                                            val freshTicket = fresh.ticket
                                                            viewModelScope.launch(Dispatchers.Main) {
                                                                try {
                                                                    if (activeLive === live) {
                                                                        closeActiveOnly()
                                                                        connectAndChat(latest, freshSession = false, accountTicket = freshTicket)
                                                                    }
                                                                } finally {
                                                                    lanFallbackInProgress.set(false)
                                                                }
                                                            }
                                                        }
                                                        is AccountTicketRenewal.SessionExpired -> {
                                                            lanFallbackInProgress.set(false)
                                                            connectingStatus = fresh.message
                                                            notifyAccountSessionExpired(fresh.message)
                                                        }
                                                        is AccountTicketRenewal.Failed -> {
                                                            lanFallbackInProgress.set(false)
                                                            connectingStatus = fresh.message
                                                        }
                                                    }
                                                }
                                                return@refreshLink false
                                            }
                                        }
                                        // 重连先复用现有账号票据；仅临期或宿主机明确返回 invalid_account_ticket 时
                                        // 才由 E2eSession.credentialRefresher 换票，避免网络抖动时把重连卡在一次额外换票请求上。
                                    } else if (latestPsk.isNotBlank()) {
                                        activeE2e.credential = E2eSession.E2eCredential.Psk(latestPsk)
                                    } else if (latest.connectPassword.isNotBlank()) {
                                        activeE2e.credential = E2eSession.E2eCredential.Password(latest.connectPassword)
                                    }
                                    return@refreshLink when (val re = activeE2e.rebind(activeE2e.current()?.sid)) {
                                        is E2eSession.BindResult.Success -> true
                                        is E2eSession.BindResult.AuthRejected -> {
                                            connectingStatus = re.reason
                                            false
                                        }
                                        is E2eSession.BindResult.Failed -> {
                                            connectingStatus = re.reason
                                            false
                                        }
                                        is E2eSession.BindResult.Unsupported -> {
                                            connectingStatus = re.reason
                                            false
                                        }
                                    }
                                }
                                val http = GatewayHttpClient(cookieJar, allowInsecureTls = latest.allowInsecureTls, hostHeader = auth)
                                if (cookieJar.hasCookieFor(auth) && http.checkHealth(u, auth)) {
                                    return@refreshLink true
                                }
                                cookieJar.clear()
                                // 自托管模式：用连接密码重连（网关重启后 launch token 变化无感）
                                if (latest.connectPassword.isNotBlank()) {
                                    if (http.exchangePasswordForCookie(u, latest.connectPassword, auth)) {
                                        val exported = cookieJar.exportJson()
                                        if (exported.isNotBlank()) update(latest.copy(url = u, authCookieJson = exported))
                                        return@refreshLink true
                                    }
                                } else if (tok.isNotBlank()) {
                                    if (http.exchangeTokenForCookie(u, tok, auth)) {
                                        val exported = cookieJar.exportJson()
                                        val isSecretToken = tok.startsWith("secret_")
                                        if (!isSecretToken && exported.isNotBlank()) {
                                            update(latest.copy(url = u, launchToken = tok, authCookieJson = exported))
                                        } else if (isSecretToken) {
                                            update(latest.copy(url = u, launchToken = "", authCookieJson = ""))
                                        }
                                        return@refreshLink true
                                    }
                                }
                                connectingStatus = if (latest.connectPassword.isNotBlank()) "连接密码已失效，请重新输入" else "会话凭证已失效，请重新获取 token"
                                false
                            }
                            ConnectionKind.LOCAL -> {
                                val latest = registry.find(entry.id) ?: entry
                                if (latest.localDshMode == "external") {
                                    val (u, tok) = normalizeGatewayUrlAndToken(latest.url, runtimeLaunchToken ?: latest.launchToken)
                                    val auth = gatewayAuthority(u)
                                    if (live.hostHeader != auth) live.hostHeader = auth
                                    val http = GatewayHttpClient(cookieJar, hostHeader = auth)
                                    if (cookieJar.hasCookieFor(auth) && http.checkHealth(u, auth)) return@refreshLink true
                                    cookieJar.clear()
                                    if (tok.isNotBlank() && http.exchangeTokenForCookie(u, tok, auth)) return@refreshLink true
                                    connectingStatus = "本机外部 DSH 暂不可达，请确认服务正在运行"
                                    false
                                } else {
                                    val ep = runCatching {
                                        LocalDshRuntime.ensureRunning(getApplication(), preferredPort = latest.localDshPort)
                                    }.getOrNull() ?: return@refreshLink false
                                    if (live.remoteBaseUrl != null && live.remoteBaseUrl != ep.baseUrl) {
                                        // 端口发生变化（原端口被占而重分配）：重建会话切换到新端点
                                        viewModelScope.launch(Dispatchers.Main) {
                                            closeActiveOnly()
                                            connectAndChat(latest.copy(url = ep.baseUrl, localDshPort = ep.port), freshSession = false)
                                        }
                                        return@refreshLink false
                                    }
                                    if (live.hostHeader != ep.authority) live.hostHeader = ep.authority
                                    val http = GatewayHttpClient(cookieJar, hostHeader = ep.authority)
                                    if (cookieJar.hasCookieFor(ep.authority) && http.checkHealth(ep.baseUrl, ep.authority)) {
                                        return@refreshLink true
                                    }
                                    cookieJar.clear()
                                    var okExchange = http.exchangeTokenForCookie(ep.baseUrl, ep.token, ep.authority)
                                    if (okExchange) {
                                        runtimeLaunchToken = ep.token
                                    }
                                    // 复用进程但 token 已被轮换 → token 被拒（401）。
                                    // 强制重启拿新 token，再兑换一次，打破"一直凭证过期"的重连死循环。
                                    if (!okExchange && ep.reused) {
                                        val fresh = runCatching {
                                            LocalDshRuntime.ensureRunning(
                                                getApplication(), preferredPort = latest.localDshPort, forceRestart = true,
                                            )
                                        }.getOrNull()
                                        if (fresh != null) {
                                            if (live.hostHeader != fresh.authority) live.hostHeader = fresh.authority
                                            val http2 = GatewayHttpClient(cookieJar, hostHeader = fresh.authority)
                                            cookieJar.clear()
                                            okExchange = http2.exchangeTokenForCookie(fresh.baseUrl, fresh.token, fresh.authority)
                                            if (okExchange) runtimeLaunchToken = fresh.token
                                        }
                                    }
                                    okExchange
                                }
                            }
                        }
                    },
                )
                live.promptMode = promptMode
                // 由 LiveSession.startReady 统一按 baseUrl 构造 rpc（GATEWAY 直连需保留挂载前缀）
                // 仅建 ready 代际（不打开具体会话）：mux.start + ready 等待
                // startReady 失败自动重试一次（mux 刚起时偶发未就绪），再失败才退出
                var ok = live.startReady()
                if (!ok) {
                    showConnectingBanner("连接重试中…")
                    kotlinx.coroutines.delay(2000)
                    ok = live.startReady()
                }
                if (!ok) {
                    live.close()
                    showErrorBanner("连接失败，点击重试")
                    actionMessage = live.status.value
                    return@launch
                }
                activeLive = live
                // 开发者包专用：把 logcat 的公网回传通道挂到当前连接上（产物上传，随连接过中继，
                // 不依赖局域网/额外隧道；正式包不会启动 DevLogUploader，这里等于空挂）。
                com.dsh.remote.dev.DevLogUploader.relaySink = {
                    if (activeLive == null) {
                        null
                    } else {
                        object : com.dsh.remote.dev.DevLogUploader.RelaySink {
                            override suspend fun publish(name: String, bytes: ByteArray): Boolean {
                                val client = botClient() ?: return false
                                var bid = activeBotId ?: ""
                                if (bid.isBlank()) {
                                    bid = client.fetchState().getOrNull()
                                        ?.visibleBots?.firstOrNull()?.id ?: ""
                                }
                                if (bid.isBlank()) return false
                                return client.publishArtifactBytes(
                                    botId = bid,
                                    filename = name,
                                    bytes = bytes,
                                    mimeType = "text/plain; charset=utf-8",
                                    title = name,
                                    kind = "devlog",
                                ).isSuccess
                            }
                        }
                    }
                }
                bindLiveNotifications(live, entry.name)
                bindLiveConnectionState(live, entry.name)
                bindIsland(live, entry.name)
                // 预设目录常驻同步：不依赖设置页是否打开（选择器打开时要看到网关最新状态）
                startAgentPresetSync()
                prefs.edit().putString("lastEntryId", entry.id).apply()
                _lastEntry = entry
                showPicker = false
                showConnectedBanner(entry.name)

                // 冷启动由 BOT 通知拉起：连上后切到 BOT 模式，applyBotModeSnapshot 会落地目标。
                if (pendingBotNotificationTarget != null) {
                    setChatMode(ChatMode.BOT)
                }

                val notifSid = pendingNotificationSessionId?.takeIf { it.isNotBlank() }
                if (notifSid != null) {
                    pendingNotificationSessionId = null
                    val openedTarget = withTimeoutOrNull(45_000) {
                        live.openSession(notifSid, onLocalReady = { connectingStatus = null })
                    } ?: false
                    if (openedTarget && live.sessionId.isNotBlank()) {
                        // 通知目标优先于加载期间的普通导航意图，避免它在下次连接时又冒出来。
                        pendingNewSessionRequest = null
                        pendingHistoricalSessionId = null
                        sessionNavigationGeneration++
                        prefs.edit().putString("lastSessionId_${entry.id}", live.sessionId).apply()
                        refreshPermission()
                        flushQueuedComposerInput()
                        return@launch
                    }
                }

                // 加载完成前用户点下的导航意图优先于自动恢复：直接执行用户最后的选择。
                pendingNewSessionRequest?.let { queued ->
                    pendingNewSessionRequest = null
                    connectingStatus = null
                    startNewSessionWithOptions(queued.cwd, queued.workspaceId, queued.agentPreset)
                    return@launch
                }
                pendingHistoricalSessionId?.let { queuedSid ->
                    pendingHistoricalSessionId = null
                    connectingStatus = null
                    openHistorical(queuedSid)
                    return@launch
                }
                // 加载中已切到 BOT：交给 BOT 目录/会话流程，绝不再自动打开普通会话把用户拉回去。
                if (selectedMode == ChatMode.BOT) {
                    connectingStatus = null
                    startBotModePolling()
                    refreshBotMode(autoOpenFirstBot = true)
                    refreshBotModels(force = false)
                    refreshBotAvatarCatalog()
                    refreshBotAvatars()
                    refreshBotArtifacts()
                    return@launch
                }
                if (navGenAtConnect != sessionNavigationGeneration) {
                    // 用户已经通过其它入口发起了新的会话操作，交给那个操作收尾。
                    connectingStatus = null
                    return@launch
                }
                val defaultWs = if (entry.kind == ConnectionKind.LOCAL || live.workspaceState.value.workspaces.isEmpty()) {
                    runCatching { live.ensureDefaultWorkspace() }.getOrNull()
                } else {
                    live.workspaceState.value.workspaces.firstOrNull { it.title == "default-workspace" }
                }
                if (navGenAtConnect != sessionNavigationGeneration) {
                    connectingStatus = null
                    return@launch
                }

                val savedSid = prefs.getString("lastSessionId_${entry.id}", null)
                if (freshSession) {
                    // 按启动设置新开一个会话页：优先归属默认工作区，避免落进未分组
                    val activePreset = uiPrefs.defaultPreset.takeIf { it.isNotBlank() }
                    val openedNew = withTimeoutOrNull(45_000) {
                        live.openSession(
                            sid = null,
                            cwd = defaultWs?.path,
                            workspaceId = defaultWs?.workspaceId,
                            onLocalReady = { connectingStatus = null },
                            agentPreset = activePreset,
                        )
                    } ?: false
                    if (navGenAtConnect != sessionNavigationGeneration) {
                        connectingStatus = null
                        return@launch
                    }
                    if (openedNew && live.sessionId.isNotBlank()) {
                        prefs.edit().putString("lastSessionId_${entry.id}", live.sessionId).apply()
                        refreshPermission()
                        flushQueuedComposerInput()
                    } else {
                        android.util.Log.w("DshVM", "connectAndChat: freshSession openSession failed status=${live.status.value}")
                        showErrorBanner("会话加载超时，点击重试")
                        actionMessage = "新建会话失败：${live.status.value}"
                    }
                } else {
                    var openedValid = false
                    if (!savedSid.isNullOrBlank() && live.hasCachedSession(savedSid)) {
                        // 恢复上次退出页：先秒开本地缓存，后台增量校验
                        val openedCached = withTimeoutOrNull(45_000) {
                            live.openSession(savedSid, onLocalReady = { connectingStatus = null })
                        } ?: false
                        if (navGenAtConnect != sessionNavigationGeneration) {
                            connectingStatus = null
                            return@launch
                        }
                        val hasAssistantReply = live.itemsFlow.value.any {
                            it.kind == com.dsh.remote.gateway.ChatTranscript.Kind.Assistant
                        }
                        if (openedCached && live.sessionId.isNotBlank() && hasAssistantReply) {
                            openedValid = true
                            refreshPermission()
                            flushQueuedComposerInput()
                        }
                    }
                    if (!openedValid) {
                        var list = runCatching { live.listSessions() }
                            .onFailure { e -> android.util.Log.w("DshVM", "listSessions #1 failed: ${e.message}") }
                            .getOrDefault(emptyList())
                        if (list.isEmpty()) {
                            kotlinx.coroutines.delay(500)
                            list = runCatching { live.listSessions() }
                                .onFailure { e -> android.util.Log.w("DshVM", "listSessions #2 failed: ${e.message}") }
                                .getOrDefault(emptyList())
                        }
                        if (navGenAtConnect != sessionNavigationGeneration) {
                            connectingStatus = null
                            return@launch
                        }
                        val archivedIds = live.workspaceState.value.archivedIds
                        val activeList = list.filter { it.sessionId !in archivedIds }
                        val savedSummary = if (!savedSid.isNullOrBlank()) list.firstOrNull { it.sessionId == savedSid } else null
                        val targetSid = when {
                            savedSummary != null && !savedSummary.blank && savedSummary.turns > 0 -> savedSid
                            else -> activeList.firstOrNull { !it.blank && it.turns > 0 }?.sessionId
                                ?: activeList.firstOrNull { !it.blank }?.sessionId
                                ?: activeList.firstOrNull()?.sessionId
                                ?: list.firstOrNull()?.sessionId
                        }
                        android.util.Log.i("DshVM", "connectAndChat: list=${list.size} targetSid=$targetSid")
                        val opened = withTimeoutOrNull(45_000) {
                            live.openSession(
                                sid = targetSid,
                                cwd = if (targetSid == null) defaultWs?.path else null,
                                workspaceId = if (targetSid == null) defaultWs?.workspaceId else null,
                                onLocalReady = { connectingStatus = null },
                            )
                        } ?: false
                        if (navGenAtConnect != sessionNavigationGeneration) {
                            connectingStatus = null
                            return@launch
                        }
                        if (opened && live.sessionId.isNotBlank()) {
                            prefs.edit().putString("lastSessionId_${entry.id}", live.sessionId).apply()
                            refreshPermission()
                            flushQueuedComposerInput()
                        } else {
                            android.util.Log.w("DshVM", "connectAndChat: openSession failed targetSid=$targetSid status=${live.status.value}")
                            showErrorBanner("会话加载失败，点击重试")
                            actionMessage = "加载会话失败：${live.status.value}"
                        }
                    }
                }
                connectingStatus = null
                // 模型目录、权限预设与服务端会话配置在后台静默拉取
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    if (live.fetchModelCatalog()) {
                        modelCatalog.value = live.modelCatalog.value
                        defaultModel.value = live.defaultModel.value
                        currentModel.value = live.currentModel.value
                    }
                    runCatching { live.fetchPermissionCatalog() }
                    // 预设目录由 startAgentPresetSync 统一负责（连接成功即拉一次 + 常驻订阅变更），此处不重复拉
                    val parsed = live.fetchDshSettings()?.let { DshSettingsSnapshot.parse(it) }
                    if (parsed != null) {
                        applyServerSettingsPreservingSyncing(parsed)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showErrorBanner("连接失败，点击重试")
                actionMessage = "连接失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                gatewayRestarting = false
            }
        }
    }

    var gatewayRestarting by mutableStateOf(false)
        private set

    val canRestartGateway: Boolean
        get() = _lastEntry?.kind == ConnectionKind.SSH ||
            (_lastEntry?.kind == ConnectionKind.LOCAL && _lastEntry?.localDshMode != "external")

    // ---- DSH 引擎版本检查（设置页「检查更新」按钮） ----

    /** 检查更新进度：idle / checking / upToDate / available / error。 */
    var dshUpdateState by mutableStateOf("idle")
        private set
    /** 检查到的最新版本号（available/upToDate 时有值）。 */
    var dshLatestVersion by mutableStateOf<String?>(null)
        private set
    /** 检查失败的可读原因。 */
    var dshUpdateError by mutableStateOf<String?>(null)
        private set
    private var dshUpdateJob: Job? = null

    /** 当前引擎版本（设置页展示与版本比较基准）。 */
    val dshCurrentVersion: String = "0.2.2-rc.1"

    // ---- 客户端应用版本检查与 GitHub Release 更新 ----

    var appUpdatePrefs by mutableStateOf(AppUpdatePrefsStore.load(app))
        private set

    var appUpdateState by mutableStateOf(
        AppUpdateUiState(
            currentVersion = BuildConfig.VERSION_NAME,
            buildType = BuildConfig.BUILD_TYPE,
            lastCheckedAt = appUpdatePrefs.lastCheckedAt,
        ),
    )
        private set

    private var appUpdateCheckJob: Job? = null
    private var appUpdateDownloadJob: Job? = null
    private var appUpdatePeriodicJob: Job? = null
    /** 本次进程内已自动弹过更新提示的版本号，防止切前后台反复弹窗打扰。 */
    private var autoPromptedUpdateVersion: String = ""

    private fun startAppUpdatePolling() {
        appUpdatePeriodicJob?.cancel()
        appUpdatePeriodicJob = viewModelScope.launch {
            // 错开冷启动高峰期，2.5 秒后执行首次静默检查
            delay(2_500L)
            checkAppUpdateIfDue()
            while (isActive) {
                delay(GitHubReleaseChecker.PERIODIC_CHECK_INTERVAL_MS)
                checkAppUpdateIfDue()
            }
        }
    }

    /** 到达冷却时间且开启自动检查时静默检查 GitHub 新版本。 */
    fun checkAppUpdateIfDue() {
        val p = appUpdatePrefs
        if (!p.autoCheckEnabled) return
        val elapsed = System.currentTimeMillis() - p.lastCheckedAt
        if (p.lastCheckedAt > 0L && elapsed < GitHubReleaseChecker.AUTO_CHECK_MIN_INTERVAL_MS) {
            return
        }
        checkAppUpdate(manual = false)
    }

    /**
     * 检查 GitHub Releases 是否有最新客户端安装包。
     * @param manual true 表示用户主动点击「检查更新」（跳过冷却与忽略版本，检查失败也会给出明确错误）。
     * @param openDialogOnAvailable 发现新版本时是否立即弹出应用内更新提示框。
     */
    fun checkAppUpdate(manual: Boolean = true, openDialogOnAvailable: Boolean = manual) {
        val currentStatus = appUpdateState.status
        if (currentStatus == AppUpdateStatus.DOWNLOADING) {
            if (manual) {
                appUpdateState = appUpdateState.copy(showPromptDialog = true)
            }
            return
        }
        if (currentStatus == AppUpdateStatus.CHECKING) {
            if (openDialogOnAvailable && appUpdateState.hasUpdate && appUpdateState.latestRelease != null) {
                appUpdateState = appUpdateState.copy(showPromptDialog = true)
            }
            return
        }
        if (!manual && !appUpdatePrefs.autoCheckEnabled) return

        appUpdateCheckJob?.cancel()
        val prevState = appUpdateState
        if (manual || currentStatus == AppUpdateStatus.IDLE || currentStatus == AppUpdateStatus.ERROR) {
            appUpdateState = appUpdateState.copy(
                status = AppUpdateStatus.CHECKING,
                errorMessage = null,
            )
        }
        val appCtx = getApplication<Application>()
        appUpdateCheckJob = viewModelScope.launch(Dispatchers.IO) {
            val result = GitHubReleaseChecker.checkLatestRelease(
                currentVersion = BuildConfig.VERSION_NAME,
                currentBuildType = BuildConfig.BUILD_TYPE,
            )
            withContext(Dispatchers.Main) {
                result.onSuccess { checkRes ->
                    val now = System.currentTimeMillis()
                    var nextPrefs = appUpdatePrefs.copy(lastCheckedAt = now)
                    val release = checkRes.latestRelease
                    if (checkRes.hasUpdate && release != null) {
                        val cachedApk = release.apkAsset?.let { AppUpdateDownloader.findCachedApk(appCtx, it) }
                        val isIgnored = !manual &&
                            nextPrefs.ignoredVersion.equals(release.versionName, ignoreCase = true)

                        // 发送系统通知：自动检查发现新版本且未被忽略、且该版本尚未通知过时推送
                        if (!isIgnored && !nextPrefs.lastNotifiedVersion.equals(release.versionName, ignoreCase = true)) {
                            val delivered = DshNotificationManager.postAppUpdateAvailable(
                                context = appCtx,
                                release = release,
                                currentVersion = BuildConfig.VERSION_NAME,
                            )
                            if (delivered) {
                                nextPrefs = nextPrefs.copy(lastNotifiedVersion = release.versionName)
                            }
                        }

                        val shouldShowDialog = when {
                            openDialogOnAvailable -> true
                            !manual && !isIgnored &&
                                DshNotificationManager.isAppInForeground &&
                                !autoPromptedUpdateVersion.equals(release.versionName, ignoreCase = true) -> {
                                autoPromptedUpdateVersion = release.versionName
                                true
                            }
                            else -> appUpdateState.showPromptDialog
                        }

                        appUpdatePrefs = nextPrefs
                        AppUpdatePrefsStore.save(appCtx, nextPrefs)
                        appUpdateState = appUpdateState.copy(
                            status = if (cachedApk != null) AppUpdateStatus.READY_TO_INSTALL else AppUpdateStatus.AVAILABLE,
                            latestRelease = release,
                            hasUpdate = true,
                            downloadedApkPath = cachedApk?.absolutePath,
                            downloadProgress = if (cachedApk != null) 100 else 0,
                            downloadedBytes = cachedApk?.length() ?: 0L,
                            totalBytes = release.apkAsset?.sizeBytes ?: -1L,
                            lastCheckedAt = now,
                            errorMessage = null,
                            showPromptDialog = shouldShowDialog,
                            needsUnknownSourcePermission = false,
                        )
                    } else {
                        DshNotificationManager.cancelAppUpdateNotification(appCtx)
                        appUpdatePrefs = nextPrefs
                        AppUpdatePrefsStore.save(appCtx, nextPrefs)
                        appUpdateState = appUpdateState.copy(
                            status = AppUpdateStatus.UP_TO_DATE,
                            latestRelease = release,
                            hasUpdate = false,
                            downloadedApkPath = null,
                            lastCheckedAt = now,
                            errorMessage = null,
                        )
                        if (manual) {
                            showNotice("当前已是最新版本 v${BuildConfig.VERSION_NAME}")
                        }
                    }
                }.onFailure { err ->
                    android.util.Log.w("AppUpdate", "checkAppUpdate failed: ${err.message}")
                    if (manual) {
                        val reason = err.message?.takeIf { it.isNotBlank() } ?: "检查更新失败，请检查网络连接"
                        appUpdateState = appUpdateState.copy(
                            status = AppUpdateStatus.ERROR,
                            errorMessage = reason,
                        )
                        showNotice(reason)
                    } else {
                        // 静默自动检查失败时保留原有已知状态，避免冲掉已发现的新版本提示
                        appUpdateState = prevState
                    }
                }
            }
        }
    }

    /** 点击系统通知进入更新提示：已有 release 直接弹窗，冷启动则立刻拉取后弹窗。 */
    private fun openAppUpdateFromNotification() {
        val state = appUpdateState
        if (state.hasUpdate && state.latestRelease != null) {
            appUpdateState = state.copy(showPromptDialog = true)
        } else {
            checkAppUpdate(manual = true, openDialogOnAvailable = true)
        }
    }

    /** 主动打开应用内更新详情弹窗。 */
    fun openAppUpdateDialog() {
        if (appUpdateState.latestRelease != null && appUpdateState.hasUpdate) {
            appUpdateState = appUpdateState.copy(showPromptDialog = true)
        } else {
            checkAppUpdate(manual = true, openDialogOnAvailable = true)
        }
    }

    /** 关闭更新弹窗（如果正在下载安装包，下载会在后台继续并在通知栏显示进度）。 */
    fun dismissAppUpdateDialog() {
        appUpdateState = appUpdateState.copy(showPromptDialog = false)
    }

    /** 忽略当前发现的版本：不再自动弹窗或推送通知，但仍可在设置中手动检查。 */
    fun ignoreLatestAppUpdate() {
        val ver = appUpdateState.latestRelease?.versionName?.trim().orEmpty()
        val appCtx = getApplication<Application>()
        if (ver.isNotBlank()) {
            val next = appUpdatePrefs.copy(ignoredVersion = ver)
            appUpdatePrefs = next
            AppUpdatePrefsStore.save(appCtx, next)
            DshNotificationManager.cancelAppUpdateNotification(appCtx)
            showNotice("已忽略 v$ver 更新提醒，可随时在设置中手动检查")
        }
        appUpdateState = appUpdateState.copy(showPromptDialog = false)
    }

    /** 清除已忽略版本号，恢复对该版本的自动提醒。 */
    fun clearIgnoredAppUpdateVersion() {
        val next = appUpdatePrefs.copy(ignoredVersion = "", lastNotifiedVersion = "")
        appUpdatePrefs = next
        AppUpdatePrefsStore.save(getApplication(), next)
        showNotice("已恢复版本更新提醒")
    }

    /** 更新并持久化应用更新偏好设置。 */
    fun updateAppUpdatePrefs(transform: (AppUpdatePreferences) -> AppUpdatePreferences) {
        val next = transform(appUpdatePrefs)
        appUpdatePrefs = next
        AppUpdatePrefsStore.save(getApplication(), next)
    }

    /** 下载最新客户端 APK 并在完成后自动调起系统安装器。 */
    fun downloadAndInstallAppUpdate() {
        val release = appUpdateState.latestRelease ?: return
        val existingPath = appUpdateState.downloadedApkPath
        if (!existingPath.isNullOrBlank()) {
            val existingFile = java.io.File(existingPath)
            if (existingFile.exists() && AppUpdateDownloader.hasZipMagic(existingFile)) {
                installDownloadedAppUpdate()
                return
            }
        }
        if (release.apkAsset == null) {
            openAppUpdateReleasePage()
            return
        }
        if (appUpdateState.status == AppUpdateStatus.DOWNLOADING) return

        val appCtx = getApplication<Application>()
        DshNotificationManager.cancelAppUpdateNotification(appCtx)
        appUpdateDownloadJob?.cancel()
        appUpdateState = appUpdateState.copy(
            status = AppUpdateStatus.DOWNLOADING,
            downloadProgress = 0,
            downloadedBytes = 0L,
            totalBytes = release.apkAsset.sizeBytes,
            downloadSourceLabel = "连接下载源…",
            errorMessage = null,
            needsUnknownSourcePermission = false,
        )

        appUpdateDownloadJob = viewModelScope.launch(Dispatchers.IO) {
            val res = AppUpdateDownloader.downloadApk(
                context = appCtx,
                release = release,
                onProgress = { received, total, sourceLabel ->
                    val pct = if (total > 0L) ((received * 100L) / total).toInt().coerceIn(0, 100) else 0
                    DshNotificationManager.postAppUpdateDownloadProgress(
                        context = appCtx,
                        versionName = release.versionName,
                        received = received,
                        total = total,
                        sourceLabel = sourceLabel,
                    )
                    viewModelScope.launch(Dispatchers.Main) {
                        if (appUpdateState.status == AppUpdateStatus.DOWNLOADING) {
                            appUpdateState = appUpdateState.copy(
                                downloadProgress = pct,
                                downloadedBytes = received,
                                totalBytes = total,
                                downloadSourceLabel = sourceLabel,
                            )
                        }
                    }
                },
            )
            withContext(Dispatchers.Main) {
                res.onSuccess { apkFile ->
                    appUpdateState = appUpdateState.copy(
                        status = AppUpdateStatus.READY_TO_INSTALL,
                        downloadedApkPath = apkFile.absolutePath,
                        downloadProgress = 100,
                        downloadedBytes = apkFile.length(),
                        totalBytes = apkFile.length(),
                        errorMessage = null,
                    )
                    DshNotificationManager.postAppUpdateReadyToInstall(
                        context = appCtx,
                        versionName = release.versionName,
                        apkFile = apkFile,
                    )
                    if (DshNotificationManager.isAppInForeground) {
                        installDownloadedAppUpdate()
                    }
                }.onFailure { err ->
                    if (err is CancellationException) return@onFailure
                    DshNotificationManager.cancelAppUpdateDownloadNotification(appCtx)
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: "下载安装包失败"
                    appUpdateState = appUpdateState.copy(
                        status = AppUpdateStatus.AVAILABLE,
                        errorMessage = reason,
                    )
                    showNotice(reason)
                }
            }
        }
    }

    /** 取消正在进行的 APK 更新包下载。 */
    fun cancelAppUpdateDownload() {
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        DshNotificationManager.cancelAppUpdateDownloadNotification(getApplication())
        if (appUpdateState.status == AppUpdateStatus.DOWNLOADING) {
            appUpdateState = appUpdateState.copy(
                status = AppUpdateStatus.AVAILABLE,
                downloadProgress = 0,
                downloadedBytes = 0L,
                downloadSourceLabel = "",
            )
        }
    }

    /** 调起系统软件包安装器安装已下载完成的 APK。 */
    fun installDownloadedAppUpdate() {
        val path = appUpdateState.downloadedApkPath ?: return
        val appCtx = getApplication<Application>()
        val file = java.io.File(path)
        when (val result = AppUpdateDownloader.launchApkInstaller(appCtx, file)) {
            AppUpdateDownloader.InstallLaunchResult.Launched -> {
                DshNotificationManager.cancelAppUpdateNotification(appCtx)
                DshNotificationManager.cancelAppUpdateDownloadNotification(appCtx)
                appUpdateState = appUpdateState.copy(
                    needsUnknownSourcePermission = false,
                    errorMessage = null,
                )
            }
            AppUpdateDownloader.InstallLaunchResult.NeedsUnknownSourcesPermission -> {
                appUpdateState = appUpdateState.copy(
                    needsUnknownSourcePermission = true,
                    errorMessage = "请先在系统设置中开启「允许来自此来源的应用」，授权后返回即可自动安装",
                )
                showNotice("请开启「允许安装未知应用」权限后返回继续安装")
            }
            is AppUpdateDownloader.InstallLaunchResult.Failed -> {
                appUpdateState = appUpdateState.copy(
                    downloadedApkPath = if (file.exists()) path else null,
                    status = if (file.exists()) AppUpdateStatus.READY_TO_INSTALL else AppUpdateStatus.AVAILABLE,
                    errorMessage = result.reason,
                )
                showNotice(result.reason)
            }
        }
    }

    /** 使用系统浏览器打开该版本的 GitHub Releases 页面。 */
    fun openAppUpdateReleasePage() {
        val url = appUpdateState.latestRelease?.htmlUrl ?: GitHubReleaseChecker.RELEASES_PAGE_URL
        if (!AppUpdateDownloader.openReleasePage(getApplication(), url)) {
            showNotice("无法打开浏览器，请手动访问 GitHub Releases")
        }
    }

    /**
     * 通过 LiveSession 直连 npm registry 查询 DSH 引擎在注册表里的最新稳定版本，与当前版本比较。
     * 结果写入状态供设置页渲染；重复点击会取消上一次，避免旧结果覆盖。
     */
    fun checkDshUpdate() {
        if (dshUpdateState == "checking") return
        if (isActiveLocalManagedDsh) {
            dshUpdateJob?.cancel()
            dshUpdateState = "checking"
            dshUpdateError = null
            dshUpdateJob = viewModelScope.launch(Dispatchers.IO) {
                val res = LocalDshInstaller.checkUpdate(getApplication())
                withContext(Dispatchers.Main) {
                    res.onSuccess { info ->
                        localDshUpdateCheck = info
                        dshLatestVersion = info.latestVersion
                        dshUpdateState = if (info.hasUpdate) "available" else "upToDate"
                    }.onFailure { err ->
                        dshUpdateState = "error"
                        dshUpdateError = err.message?.takeIf { it.isNotBlank() } ?: "检查更新失败"
                    }
                }
            }
            return
        }
        val live = activeLive
        if (live == null) {
            dshUpdateState = "error"
            dshUpdateError = "请先连接 DSH 网关，再检查更新"
            return
        }
        dshUpdateJob?.cancel()
        dshUpdateState = "checking"
        dshUpdateError = null
        dshUpdateJob = viewModelScope.launch(Dispatchers.IO) {
            val result = live.checkDshLatestVersion()
            withContext(Dispatchers.Main) {
                result.onSuccess { latest ->
                    dshLatestVersion = latest
                    dshUpdateState = if (isNewerVersion(latest, dshCurrentVersion)) "available" else "upToDate"
                }.onFailure { err ->
                    dshUpdateState = "error"
                    dshUpdateError = err.message?.takeIf { it.isNotBlank() } ?: "检查更新失败"
                }
            }
        }
    }

    /**
     * 语义化版本比较：先比数值段，再比预发布后缀。
     * 规则：正式版 > 同号预发布版；两个预发布版之间，把标识拆成
     * "rc / beta / alpha / 数字"逐段比（数字 > 非数字，非数字按字典序），
     * 因此 0.2.2-rc.5 > 0.2.2-rc.1、0.2.2 > 0.2.2-rc.5。
     */
    private fun isNewerVersion(candidate: String, current: String): Boolean {
        data class Parsed(val core: List<Int>, val pre: List<String>)
        fun parse(v: String): Parsed {
            val trimmed = v.trim().trimStart('v', 'V')
            val core = trimmed.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
            val preRaw = trimmed.substringAfter('-', "")
            val pre = if (preRaw.isEmpty() || preRaw == trimmed) emptyList()
                      else preRaw.split('.').map { it.trim() }
            return Parsed(core, pre)
        }
        val a = parse(candidate)
        val b = parse(current)
        // 1) 主版本数值段
        for (i in 0 until maxOf(a.core.size, b.core.size)) {
            val x = a.core.getOrElse(i) { 0 }
            val y = b.core.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        // 2) 预发布：均无 → 相等；仅一方有 → 无预发布的更新
        if (a.pre.isEmpty() && b.pre.isEmpty()) return false
        if (a.pre.isEmpty()) return true   // candidate 是正式版，更新
        if (b.pre.isEmpty()) return false  // candidate 仍是预发布，更旧
        // 3) 两个预发布逐段比
        for (i in 0 until maxOf(a.pre.size, b.pre.size)) {
            val x = a.pre.getOrElse(i) { "" }
            val y = b.pre.getOrElse(i) { "" }
            if (x == y) continue
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            return when {
                xn != null && yn != null -> xn > yn
                xn != null -> true    // 数字段 > 非数字段
                yn != null -> false
                else -> x > y         // 字典序
            }
        }
        return false
    }

    /** 重启远端/本机 DSH 网关（SSH 与本机自托管支持），完成后自动重连并恢复当前会话。 */
    fun restartGateway() {
        val entry = _lastEntry ?: return
        val canRestart = entry.kind == ConnectionKind.SSH ||
            (entry.kind == ConnectionKind.LOCAL && entry.localDshMode != "external")
        if (!canRestart) {
            actionMessage = "仅 SSH 连接或本机自托管 DSH 支持重启网关"
            actionUndo = null
            return
        }
        if (gatewayRestarting) return
        gatewayRestarting = true
        connectJob?.cancel()
        resetBotModeState()
        stopAgentPresetSync()
        activeLive?.close()
        activeLive = null
        showConnectingBanner("正在重启 DSH 网关…")
        connectAndChat(entry, freshSession = false, forceRestart = true)
    }

    @Volatile private var cookieJarHolder: MemoryCookieJar? = null
    /** 当前连接尝试的 job：重复点“连接”时取消上一次，避免旧尝试把状态写回去。 */
    private var connectJob: Job? = null
    /** GATEWAY 启动 token 的内存副本（仅本次会话，绝不落盘）：断线重连时重兑 cookie 用。 */
    @Volatile private var runtimeLaunchToken: String? = null

    /** 菜单动作的一次性反馈（成功/失败原因），选择页以 toast 显示。 */
    var actionMessage by mutableStateOf<String?>(null)
        private set
    /** 反馈里带「撤销」时指向的会话 id（归档后恢复用）。 */
    var actionUndo by mutableStateOf<String?>(null)
        private set

    /** 归档被「仍有工作在跑」拒绝时，交给选择页弹「停止并归档」确认。 */
    var archiveConfirm by mutableStateOf<LiveSession.ActiveArchive?>(null)
        private set
    var archiveConfirmBusy by mutableStateOf(false)
        private set

    fun clearActionMessage() { actionMessage = null; actionUndo = null }

    /** 全局轻量操作加载提示（如「正在新建会话…」「正在创建 BOT…」「正在终止会话…」），支持并发操作栈。 */
    var pendingActionLabel by mutableStateOf<String?>(null)
        private set
    private val pendingActionsLock = Any()
    private var pendingActionSeq = 0L
    private val pendingActionStack = LinkedHashMap<Long, String>()

    private fun beginPendingAction(label: String): Long {
        val token: Long
        val latest: String?
        synchronized(pendingActionsLock) {
            token = ++pendingActionSeq
            pendingActionStack[token] = label
            latest = pendingActionStack.values.lastOrNull()
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
            pendingActionLabel = latest
        }
        return token
    }

    private fun endPendingAction(token: Long) {
        val latest: String?
        synchronized(pendingActionsLock) {
            pendingActionStack.remove(token)
            latest = pendingActionStack.values.lastOrNull()
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
            pendingActionLabel = latest
        }
    }

    /** 用户手动关闭（或随后重新发言覆盖）的 BOT 最近错误卡片（botId -> 已忽略的 lastError 文本）。 */
    private val dismissedBotErrors = mutableStateMapOf<String, String>()

    fun dismissBotLastError(botId: String, errorText: String) {
        if (botId.isNotBlank() && errorText.isNotBlank()) {
            dismissedBotErrors[botId] = errorText
        }
    }

    fun isBotLastErrorDismissed(botId: String, errorText: String): Boolean =
        botId.isNotBlank() && errorText.isNotBlank() && dismissedBotErrors[botId] == errorText

    /** 关闭底部「发送失败」红条。 */
    fun dismissFailedNotice(localKey: String) {
        activeLive?.dismissFailedNotice(localKey)
    }

    /** 点击底部「发送失败」红条的「填入重发」：撤下红条并将原文放回输入框。 */
    fun retryFailedNotice(localKey: String) {
        val text = activeLive?.dismissFailedNotice(localKey)
        if (!text.isNullOrBlank()) {
            _composerDraft.value = text
        }
    }

    // 发送极短防抖：避免隧道卡顿/手指误触连点在 500ms 内把同一句发出两遍
    @Volatile private var lastSendFingerprint: String = ""
    @Volatile private var lastSendAtMs: Long = 0L

    private fun isRapidDuplicateSend(fingerprint: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (fingerprint == lastSendFingerprint && now - lastSendAtMs < 500L) return true
        lastSendFingerprint = fingerprint
        lastSendAtMs = now
        return false
    }

    /** 轻提示（沿用顶层 Toast 通道）。 */
    fun showToast(message: String) {
        actionMessage = message
        actionUndo = null
    }

    fun showCopiedSessionId() { actionMessage = "Session ID 已复制"; actionUndo = null }

    /** 统一处理 Host 返回的 ActionResult（失败提示 / 活动确认）。 */
    private fun report(
        result: LiveSession.ActionResult,
        okMessage: String? = null,
        undoSessionId: String? = null,
    ) {
        when (result) {
            is LiveSession.ActionResult.Ok -> {
                actionMessage = okMessage
                actionUndo = if (okMessage != null) undoSessionId else null
            }
            is LiveSession.ActionResult.Fail -> {
                actionMessage = result.text
                actionUndo = null
            }
            is LiveSession.ActionResult.Active -> archiveConfirm = result.info
        }
    }

    fun renameSession(sid: String, title: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.renameSession(sid, title))
        }
    }

    fun setPinned(sid: String, pin: Boolean) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.pinSession(sid, pin), if (pin) "已置顶" else "已取消置顶")
        }
    }

    /** 归档当前查看会话后自动切离：优先选下一个未归档的活跃会话，否则切到空白态。 */
    private fun switchAwayFromArchivedSession(live: LiveSession, archivedSid: String) {
        if (live.sessionId != archivedSid) return
        val archivedNow = live.workspaceState.value.archivedIds + archivedSid
        val next = live.sessionsFlow.value.firstOrNull {
            it.sessionId != archivedSid && it.sessionId !in archivedNow && !it.blank
        }
        if (next != null) {
            openHistorical(next.sessionId)
        } else {
            live.resetToEmptySession()
        }
    }

    /** 普通归档不带 stopActivity：Host 列出仍在跑的工作时由 UI 询问后再提交。 */
    fun archiveSession(sid: String, title: String) {
        val live = activeLive ?: return
        val wasCurrent = live.sessionId == sid
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val result = live.archiveSession(sid, stopActivity = false)
            if (result is LiveSession.ActionResult.Active) {
                archiveConfirm = result.info.copy(sessionId = sid, title = title)
            } else {
                if (result is LiveSession.ActionResult.Ok && wasCurrent) {
                    withContext(Dispatchers.Main) { switchAwayFromArchivedSession(live, sid) }
                }
                report(result, "会话已归档", sid)
            }
        }
    }

    /** 「停止并归档」确认：Host 先停工作再落归档集合。 */
    fun confirmStopAndArchive() {
        val info = archiveConfirm ?: return
        val live = activeLive ?: return
        archiveConfirmBusy = true
        val token = beginPendingAction("正在停止并归档…")
        val wasCurrent = live.sessionId == info.sessionId
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val result = live.archiveSession(info.sessionId, stopActivity = true)
                archiveConfirmBusy = false
                if (result !is LiveSession.ActionResult.Active) archiveConfirm = null
                if (result is LiveSession.ActionResult.Ok && wasCurrent) {
                    withContext(Dispatchers.Main) { switchAwayFromArchivedSession(live, info.sessionId) }
                }
                report(result, "已停止并归档", info.sessionId)
            } finally {
                endPendingAction(token)
            }
        }
    }

    fun dismissArchiveConfirm() { archiveConfirm = null; archiveConfirmBusy = false }

    /** 归档成功后的「撤销」。 */
    fun undoArchive(sid: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.unarchiveSession(sid), "已恢复会话")
        }
    }

    fun unarchiveSession(sid: String) = undoArchive(sid)

    fun forkSession(sid: String) {
        val live = activeLive ?: return
        val token = beginPendingAction("正在分叉会话…")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                report(live.forkSession(sid), "已创建分支会话")
            } finally {
                endPendingAction(token)
            }
        }
    }

    /**
     * 「新建分叉分支会话并发送」：从当前会话 fork 出子会话，切到子会话后再把文本发出。
     * 同步返回是否受理（activeLive 存在即 true），真正的 fork / 切会话 / 发送在协程里完成。
     */
    fun sendForkAndSend(
        rawText: String,
        onPickFile: () -> Unit,
        onOpenModel: () -> Unit,
        onOpenPermission: () -> Unit,
        onOpenFeedback: () -> Unit,
    ): Boolean {
        val source = activeLive ?: return false
        val sid = source.sessionId
        // 运行中会话没有新的完成回合，fork 会因 "no completed turn to fork from" 失败；
        // 带上最后一个已完成回合的边界作为 atSeq，从上一个完成点分叉。
        val boundary = source.transcript.lastCompletedTurnBoundary.takeIf { it >= 0 }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val result = source.forkSession(sid, atSeq = boundary)
                val childId = (result as? LiveSession.ActionResult.Ok)?.value?.takeIf { it.isNotBlank() }
                if (childId == null) {
                    val detail = if (result is LiveSession.ActionResult.Fail) {
                        val code = result.code
                        if (code.contains("fork-unavailable", ignoreCase = true) ||
                            result.message.contains("completed turn", ignoreCase = true)
                        ) "当前会话还没有已完成的回合，无法分叉。请稍等本轮结束后再试。" else result.text
                    } else "分叉会话失败：未获得新会话 id"
                    showNotice(detail)
                    return@launch
                }
                val opened = source.openSession(childId, onLocalReady = { })
                if (!opened) {
                    showNotice("切换到分支会话失败")
                    return@launch
                }
                sendComposerInput(
                    rawText = rawText,
                    onPickFile = onPickFile,
                    onOpenModel = onOpenModel,
                    onOpenPermission = onOpenPermission,
                    onOpenFeedback = onOpenFeedback,
                    modeOverride = null,
                )
            } catch (e: Exception) {
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    showNotice("分叉发送失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        return true
    }

    fun openInApp(cwd: String, app: LiveSession.OpenApp) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.openInApp(cwd, app), "已在 ${app.name} 中打开")
        }
    }
    private var _lastEntry: GatewayEntry? = null

    init {
        inChat = true
        refreshRemoteGatewayStatus()
        val lastId = prefs.getString("lastEntryId", null)
        val entry = registry.entries.firstOrNull { it.id == lastId } ?: registry.entries.firstOrNull()
        if (entry != null) {
            _lastEntry = entry
            activeEntryName = entry.name
            connectAndChat(entry, freshSession = startupSessionMode == "new")
        } else {
            connectionBannerText = "未配置主机，点击左侧添加"
        }
    }

    private fun closeActiveOnly() {
        connectJob?.cancel()
        debounceFlushJob?.cancel()
        synchronized(pendingDebounceLock) {
            pendingDebounceMap.clear()
            syncingSettingMap.clear()
        }
        syncingInventoryPlugins.clear()
        syncingUserPlugins.clear()
        accountPollJob?.cancel()
        accountPollJob = null
        resetBotModeState()
        closeHostScreenWs()
        resetHostScreenRemoteBackend()
        hostScreenInfo = null
        hostScreenActionError = null
        accountSignOutJob?.cancel()
        accountSignOutJob = null
        accountAuthBusy = false
        accountAuthStatus = null
        val prev = activeLive
        val prevCodex = activeCodexController
        val prevAgy = activeAntigravityController
        activeCodexEntry = null
        activeCodexController = null
        activeAntigravityEntry = null
        activeAntigravityController = null
        activeHermesEntry = null
        latestRemoteAgentSnapshot = null
        stopAgentPresetSync()
        cancelAllActiveDownloads()
        activeLive = null
        notificationCollectJob?.cancel()
        notificationCollectJob = null
        sessionTrackJob?.cancel()
        sessionTrackJob = null
        connectionStateJob?.cancel()
        connectionStateJob = null
        manualReconnectBannerJob?.cancel()
        manualReconnectBannerJob = null
        islandCollectJob?.cancel()
        islandCollectJob = null
        islandPublisher?.stop()
        islandPublisher = null
        DshNotificationManager.activeSessionId = ""
        DshKeepAliveService.stop(getApplication())
        prev?.close()
        prevCodex?.close()
        prevAgy?.close()
        runtimeLaunchToken = null
        modelCatalog.value = null
        defaultModel.value = null
        currentModel.value = null
        permission.value = null
    }

    private fun createRemoteHostCallbacks(): RemoteAgentHostCallbacks = object : RemoteAgentHostCallbacks {
        override fun onSnapshotChanged(snapshot: RemoteAgentLiveSnapshot, urgent: Boolean) {
            latestRemoteAgentSnapshot = snapshot
            if (snapshot.activeSessionId.isNotBlank()) {
                DshNotificationManager.activeSessionId = snapshot.activeSessionId
            }
            val pub = islandPublisher ?: return
            pub.setDevice(snapshot.hostName, online = snapshot.connected)
            if (urgent) pub.flushNow() else pub.scheduleMerge()
        }

        override fun onNotificationEvent(event: DshNotificationEvent) {
            DshNotificationManager.postEvent(getApplication(), event)
        }

        override fun onClearSessionNotifications(sessionId: String) {
            if (sessionId.isNotBlank()) {
                DshNotificationManager.clearSessionNotifications(getApplication(), sessionId)
            }
        }
    }

    private fun bindRemoteIsland(hostName: String) {
        islandPublisher?.stop()
        islandCollectJob?.cancel()
        val app = getApplication<Application>()
        val source = IslandSource(
            context = app,
            scope = viewModelScope,
            live = null,
            remoteSnapshotProvider = { latestRemoteAgentSnapshot },
        )
        source.appForeground = DshNotificationManager.isAppInForeground
        source.deviceName = hostName
        val publisher = IslandPublisher(app, viewModelScope, source)
        islandPublisher = publisher
        publisher.start()
    }

    /** 进入 Codex 桌面/远程会话页（控制器由 ViewModel 全局托管）。 */
    fun openCodex(entry: GatewayEntry) {
        if (activeLive == null && activeCodexEntry?.id == entry.id && activeCodexController != null) {
            activeCodexEntry = entry
            _lastEntry = entry
            activeEntryName = entry.name
            return
        }
        if (activeLive != null || activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) closeActiveOnly()
        pendingAccountTicket = ""
        activeCodexEntry = entry
        activeEntryName = entry.name
        _lastEntry = entry
        prefs.edit().putString("lastEntryId", entry.id).apply()
        inChat = true
        bannerDismissJob?.cancel()
        connectionBannerText = null
        connectionBannerBusy = false
        connectionBannerSuccess = false
        connectionBannerError = false
        val controller = CodexChatController(
            hostCallbacks = createRemoteHostCallbacks(),
            snapshotCache = remoteSnapshotCache,
            gatewayProviderFactory = ::createRemoteGatewaySessionProvider,
        )
        activeCodexController = controller
        bindRemoteIsland(entry.name.ifBlank { entry.accountHostId.ifBlank { entry.url.ifBlank { entry.sshHost } } })
        controller.setForeground(DshNotificationManager.isAppInForeground)
        controller.connect(entry)
        refreshHostScreenState()
    }

    /** 进入 Antigravity 桌面/远程会话页（控制器由 ViewModel 全局托管）。 */
    fun openAntigravity(entry: GatewayEntry) {
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry?.id == entry.id && activeAntigravityController != null) {
            activeAntigravityEntry = entry
            _lastEntry = entry
            activeEntryName = entry.name
            return
        }
        if (activeLive != null || activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) closeActiveOnly()
        pendingAccountTicket = ""
        activeAntigravityEntry = entry
        activeEntryName = entry.name
        _lastEntry = entry
        prefs.edit().putString("lastEntryId", entry.id).apply()
        inChat = true
        bannerDismissJob?.cancel()
        connectionBannerText = null
        connectionBannerBusy = false
        connectionBannerSuccess = false
        connectionBannerError = false
        val controller = AntigravityChatController(
            hostCallbacks = createRemoteHostCallbacks(),
            snapshotCache = remoteSnapshotCache,
            gatewayProviderFactory = ::createRemoteGatewaySessionProvider,
        )
        activeAntigravityController = controller
        bindRemoteIsland(entry.name.ifBlank { entry.accountHostId.ifBlank { entry.url.ifBlank { entry.sshHost } } })
        controller.setForeground(DshNotificationManager.isAppInForeground)
        controller.connect(entry)
        refreshHostScreenState()
    }

    /** 进入 Hermes 远程会话页（页面内控制器由 Composable 生命周期托管）。 */
    fun openHermes(entry: GatewayEntry) {
        if (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry?.id == entry.id) {
            activeHermesEntry = entry
            _lastEntry = entry
            activeEntryName = entry.name
            return
        }
        if (activeLive != null || activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) closeActiveOnly()
        pendingAccountTicket = ""
        activeHermesEntry = entry
        activeEntryName = entry.name
        _lastEntry = entry
        prefs.edit().putString("lastEntryId", entry.id).apply()
        inChat = true
        bannerDismissJob?.cancel()
        connectionBannerText = null
        connectionBannerBusy = false
        connectionBannerSuccess = false
        connectionBannerError = false
        refreshHostScreenState()
    }

    /** 切换主机：不退回网关列表，直接重连目标主机并沿用启动会话策略。 */
    fun switchHost(entry: GatewayEntry, accountTicket: String = "") {
        val target = if (entry.id.startsWith("remote:") && entry.accountHostId.isNotBlank()) {
            val saved = registry.entries.firstOrNull {
                it.accountHostId.equals(entry.accountHostId, ignoreCase = true)
            }
            saved ?: entry.copy(id = UUID.randomUUID().toString()).also { upsert(it) }
        } else {
            entry
        }
        if (target.kind == ConnectionKind.CODEX) {
            pendingNewSessionRequest = null
            pendingHistoricalSessionId = null
            queuedComposerInput = null
            sessionNavigationGeneration++
            openCodex(target)
            return
        }
        if (target.kind == ConnectionKind.ANTIGRAVITY) {
            pendingNewSessionRequest = null
            pendingHistoricalSessionId = null
            queuedComposerInput = null
            sessionNavigationGeneration++
            openAntigravity(target)
            return
        }
        if (target.kind == ConnectionKind.HERMES) {
            pendingNewSessionRequest = null
            pendingHistoricalSessionId = null
            queuedComposerInput = null
            sessionNavigationGeneration++
            openHermes(target)
            return
        }
        if (activeLive?.entryId == target.id) return
        // 换主机后旧的会话导航意图失效，新主机按自己的恢复策略进入。
        pendingNewSessionRequest = null
        pendingHistoricalSessionId = null
        queuedComposerInput = null
        sessionNavigationGeneration++
        closeActiveOnly()
        connectAndChat(target, freshSession = startupSessionMode == "new", accountTicket = accountTicket)
    }

    /** 点击失败状态胶囊时重试上次设备连接。 */
    fun retryConnection() {
        val target = _lastEntry
            ?: registry.entries.firstOrNull { it.id == prefs.getString("lastEntryId", null) }
            ?: registry.entries.firstOrNull()
        if (target != null) {
            closeActiveOnly()
            connectAndChat(target, freshSession = startupSessionMode == "new")
        }
    }

    /** 点击断连/重连横幅时立刻强制重连当前活跃网关，若尚无活跃会话则走 retryConnection。 */
    fun forceReconnectActive() {
        cancelAllActiveDownloads()
        val live = activeLive
        if (live != null) {
            manualReconnectBannerJob?.cancel()
            showConnectingBanner("正在重新连接网关…")
            live.forceReconnectNow()
            // muxState 往往已经停在 RECONNECTING，再次 forceReconnect 不会产生新的 StateFlow 发射；
            // 若这里不自行兜底，横幅会永远停在「正在重新连接网关…」，失败后也无法再点。
            manualReconnectBannerJob = viewModelScope.launch {
                delay(10_000)
                if (activeLive === live && live.muxState.value != com.dsh.remote.net.DshMux.State.READY) {
                    showErrorBanner("网关已断开，自动重连中（点击立即重试）")
                }
            }
        } else {
            retryConnection()
        }
    }

    /** 更新条目并无缝重连（供编辑主机弹窗调用）。 */
    fun updateLive(entry: GatewayEntry) {
        val normalized = if (entry.kind == ConnectionKind.GATEWAY) {
            val prev = registry.find(entry.id)
            val (cleanUrl, extractedToken) = normalizeGatewayUrlAndToken(entry.url, entry.launchToken)
            val resolvedToken = extractedToken.ifBlank { prev?.launchToken.orEmpty() }
            val clearOldCookie = prev == null ||
                prev.url != cleanUrl ||
                (extractedToken.isNotBlank() && extractedToken != prev.launchToken)
            entry.copy(
                url = cleanUrl,
                launchToken = resolvedToken,
                authCookieJson = if (clearOldCookie) "" else prev?.authCookieJson.orEmpty(),
            )
        } else {
            entry
        }
        if (normalized.kind == ConnectionKind.CODEX) {
            update(normalized)
            if (activeCodexEntry?.id == normalized.id) {
                _lastEntry = normalized
                activeEntryName = normalized.name
                activeCodexEntry = normalized
                closeHostScreenWs()
                resetHostScreenRemoteBackend()
                activeCodexController?.connect(normalized, preserveSession = true)
                refreshHostScreenState()
            }
            return
        }
        if (normalized.kind == ConnectionKind.ANTIGRAVITY) {
            update(normalized)
            if (activeAntigravityEntry?.id == normalized.id) {
                _lastEntry = normalized
                activeEntryName = normalized.name
                activeAntigravityEntry = normalized
                closeHostScreenWs()
                resetHostScreenRemoteBackend()
                activeAntigravityController?.connect(normalized, preserveSession = true)
                refreshHostScreenState()
            }
            return
        }
        if (normalized.kind == ConnectionKind.HERMES) {
            update(normalized)
            if (activeHermesEntry?.id == normalized.id) {
                _lastEntry = normalized
                activeEntryName = normalized.name
                activeHermesEntry = normalized
                closeHostScreenWs()
                resetHostScreenRemoteBackend()
                refreshHostScreenState()
            }
            return
        }
        update(normalized)
        if (activeLive?.entryId == normalized.id ||
            (activeLive == null && activeCodexEntry == null && activeAntigravityEntry == null && activeHermesEntry == null)
        ) {
            closeActiveOnly()
            connectAndChat(normalized, freshSession = false)
        }
    }

    /** 手动断开连接（保持在主聊天页并允许从左侧重新选择或添加主机）。 */
    fun disconnectAndReturn() {
        showPicker = false
        connectingStatus = null
        // 手动断开时撤销未执行的加载期导航意图，避免下次连接突然新建/跳转会话。
        pendingNewSessionRequest = null
        pendingHistoricalSessionId = null
        queuedComposerInput = null
        sessionNavigationGeneration++
        clearPendingAttachments()
        closeActiveOnly()
        bannerDismissJob?.cancel()
        connectionBannerText = "已断开连接 · 左侧可重连"
        connectionBannerBusy = false
        connectionBannerSuccess = false
        connectionBannerError = true
    }

    /** 聊天页返回 = 回到会话选择页（保持连接）。 */
    fun leaveChat() {
        showPicker = true
    }

    /**
     * 应用回到前台：对活跃会话做无感链路自愈。
     * 退后台期间 WebSocket 被系统断开、SSH 会话可能被回收，回到前台主动在后台静默探测并恢复；
     * 重连过程完全静默，不弹报错 Toast 打扰用户（DshMux 后台重连循环会持续自愈并自动 resync）。
     */
    private var resumeJob: kotlinx.coroutines.Job? = null
    fun onAppResumed() {
        val app = getApplication<Application>()
        refreshRemoteGatewayStatus()
        DshNotificationManager.isAppInForeground = true
        com.dsh.remote.device.DeviceControlOverlay.setAppInForeground(app, true)
        val activeSidForIsland = activeLive?.sessionId
            ?: activeCodexController?.state?.activeThreadId
            ?: activeAntigravityController?.state?.activeSessionId
            ?: ""
        islandPublisher?.setForeground(true, activeSidForIsland)
        refreshNotificationPermission()
        DshKeepAliveService.stop(app)
        activeCodexController?.setForeground(true)
        activeAntigravityController?.setForeground(true)
        // 用户从系统「允许安装未知应用」授权页返回后，自动续接调起安装器
        if (appUpdateState.needsUnknownSourcePermission &&
            AppUpdateDownloader.canRequestPackageInstalls(app) &&
            !appUpdateState.downloadedApkPath.isNullOrBlank()
        ) {
            installDownloadedAppUpdate()
        }
        checkAppUpdateIfDue()
        val live = activeLive
        if (live == null) {
            // 此前因网络断开/超时导致未建连，回到前台时自动重试连接上次主机
            if (connectionBannerError && !connectionBannerBusy && _lastEntry != null) {
                retryConnection()
            }
            return
        }
        if (live.sessionId.isNotBlank()) {
            DshNotificationManager.activeSessionId = live.sessionId
            DshNotificationManager.clearSessionNotifications(app, live.sessionId)
        }
        if (!inChat) return
        // 合并短时间内多次 resume，避免重复自愈
        resumeJob?.cancel()
        resumeJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { live.resumeHealthy() }
        }
    }

    /** 退后台或系统准备回收前，立刻把当前未结算交互卡片、待办清单与会话消息落盘，并按需挂载后台连接保活服务。 */
    fun onAppBackgrounded() {
        val app = getApplication<Application>()
        DshNotificationManager.isAppInForeground = false
        com.dsh.remote.device.DeviceControlOverlay.setAppInForeground(app, false)
        val activeSidForBg = activeLive?.sessionId
            ?: activeCodexController?.state?.activeThreadId
            ?: activeAntigravityController?.state?.activeSessionId
            ?: ""
        val remoteConnected = activeCodexController?.state?.connected == true ||
            activeAntigravityController?.state?.connected == true
        islandPublisher?.setForeground(false, activeSidForBg)
        islandPublisher?.setDevice(
            _lastEntry?.name.orEmpty(),
            online = (activeLive?.status?.value?.startsWith("ready", ignoreCase = true) == true) || remoteConnected,
        )
        activeCodexController?.setForeground(false)
        activeAntigravityController?.setForeground(false)
        val codexCtrl = activeCodexController
        val agyCtrl = activeAntigravityController
        if (codexCtrl != null && codexCtrl.state.connected) {
            val runningCount = codexCtrl.state.runningThreadIds.size
                .coerceAtLeast(if (codexCtrl.state.running) 1 else 0)
            DshKeepAliveService.startOrUpdate(
                context = app,
                hostName = activeCodexEntry?.name.orEmpty().ifBlank { "Codex 桌面" },
                runningCount = runningCount,
            )
            return
        }
        if (agyCtrl != null && agyCtrl.state.connected) {
            val runningCount = agyCtrl.state.runningSessionIds.size
                .coerceAtLeast(if (agyCtrl.state.running) 1 else 0)
            DshKeepAliveService.startOrUpdate(
                context = app,
                hostName = activeAntigravityEntry?.name.orEmpty().ifBlank { "Antigravity 桌面" },
                runningCount = runningCount,
            )
            return
        }
        val live = activeLive ?: return
        val runningCount = live.sessionsFlow.value.count { it.running }
            .coerceAtLeast(if (live.runningFlow.value) 1 else 0)
        DshKeepAliveService.startOrUpdate(
            context = app,
            hostName = _lastEntry?.name.orEmpty(),
            runningCount = runningCount,
        )
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { live.saveCache() }
        }
    }

    /** 从 picker 打开历史会话（含历史回放） */
    // 切会话串行化：用户快速点多个会话时，只保留最后一次，取消正在进行的旧切换，
    // 否则两个 openSession 并发会互相取消对方的 follow、抢 sessionId，页面卡住没反应
    private var switchJob: kotlinx.coroutines.Job? = null
    /** 切换代际：每次点会话 +1；被更新的切换取代的旧任务直接返回，不动任何状态，
     *  避免旧任务的 finally 把新切换的加载提示清掉、或把用户带回选择页 */
    private var switchGeneration = 0
    /** 模型列表（DSH modelCatalog），点「选择模型」时拉取 */
    val modelCatalog = kotlinx.coroutines.flow.MutableStateFlow<List<LiveSession.ModelOption>?>(null)
    /** 服务端默认模型（DSH modelCatalog.default） */
    val defaultModel = kotlinx.coroutines.flow.MutableStateFlow<LiveSession.ModelSelection?>(null)
    /** 当前模型（默认取 catalog 的 default，切换后更新） */
    val currentModel = kotlinx.coroutines.flow.MutableStateFlow<LiveSession.ModelSelection?>(null)
    /** 收藏模型列表（provider/modelId），本地持久化 */
    var favouriteModelIds by mutableStateOf<Set<String>>(
        prefs.getStringSet("favourite_models", emptySet())?.toSet().orEmpty()
    )
        private set
    /** 会话模式：queue 排队 / steer 打断（prompt 投递方式） */
    var promptMode by mutableStateOf(prefs.getString("ui_busy_enter", "queue") ?: "queue")
        private set

    fun toggleFavouriteModel(provider: String, modelId: String) {
        val key = "$provider/$modelId"
        val next = if (key in favouriteModelIds) favouriteModelIds - key else favouriteModelIds + key
        favouriteModelIds = next
        prefs.edit().putStringSet("favourite_models", next).apply()
    }

    fun loadModelCatalog() {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (live.fetchModelCatalog()) {
                modelCatalog.value = live.modelCatalog.value
                defaultModel.value = live.defaultModel.value
                currentModel.value = live.currentModel.value
            } else {
                val err = live.lastModelError
                if (!err.isNullOrBlank()) {
                    actionMessage = "加载模型列表失败：$err"
                    actionUndo = null
                }
            }
            runCatching { live.fetchPermissionCatalog() }
            live.fetchDshSettings()?.let { raw ->
                val parsed = DshSettingsSnapshot.parse(raw)
                applyServerSettingsPreservingSyncing(parsed)
            }
        }
    }

    private var modelSelectGen = 0
    private var modelSyncJob: Job? = null
    private var permSelectGen = 0
    private var permSyncJob: Job? = null

    fun selectModel(provider: String, model: String, reasoningEffort: String? = null) {
        val live = activeLive ?: return
        val gen = ++modelSelectGen
        val matched = (modelCatalog.value ?: live.modelCatalog.value)
            ?.firstOrNull { it.provider == provider && it.modelId == model }
        val resolvedName = matched?.modelName ?: model
        val resolvedEffort = reasoningEffort ?: matched?.defaultEffort

        // 1) 本地即时生效与落盘持久化：零等待跟手切换，退卡片/关弹窗也保留
        val liveGen = live.setOptimisticModel(provider, model, resolvedName, resolvedEffort)
        currentModel.value = live.currentModel.value
        prefs.edit()
            .putString("last_model_provider_${live.entryId}", provider)
            .putString("last_model_id_${live.entryId}", model)
            .apply {
                if (!resolvedEffort.isNullOrBlank()) putString("last_model_effort_${live.entryId}", resolvedEffort)
                else remove("last_model_effort_${live.entryId}")
            }
            .apply()

        // 2) 后台无感同步到云端（短暂合并连续拖动，旧返回不覆盖新代际）
        modelSyncJob?.cancel()
        modelSyncJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(50)
            if (gen != modelSelectGen) return@launch
            val ok = live.selectModel(provider, model, resolvedEffort, expectedGen = liveGen)
            if (gen != modelSelectGen) return@launch
            if (ok) {
                currentModel.value = live.currentModel.value
            } else {
                val err = live.lastModelError.orEmpty()
                if (err.isNotBlank() && !err.contains("未打开会话")) {
                    actionMessage = "切换模型云端同步失败：$err"
                    actionUndo = null
                }
            }
        }
    }

    /** 供设置页“获取可用模型”实时探测上游/适配器支持的所有模型。 */
    suspend fun discoverProviderModels(
        settingsNs: String,
        provider: String? = null,
        baseURL: String? = null,
        api: String? = null,
        apiKey: String? = null,
    ): Result<List<LiveSession.DiscoveredModel>> {
        val live = activeLive ?: return Result.failure(IllegalStateException("当前未连接网关"))
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            live.discoverModels(settingsNs, provider, baseURL, api, apiKey)
        }
    }

    /** 切换服务器端投递方式（ui-conversation.busyEnter: queue / steer）。 */
    fun togglePromptMode() {
        val next = if (promptMode == "steer") "queue" else "steer"
        setPromptMode(next)
    }

    @JvmName("applyPromptMode")
    fun setPromptMode(mode: String) {
        val live = activeLive ?: return
        val normalized = if (mode == "steer") "steer" else "queue"
        val prev = promptMode
        promptMode = normalized
        live.promptMode = normalized
        prefs.edit().putString("ui_busy_enter", normalized).apply()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val rev = dshSettings?.find("ui-conversation")?.revision
            val ok = live.setBusyEnterMode(normalized, rev)
            if (ok) {
                refreshDshSettings(announceChange = false)
            } else {
                // 若远端未挂载 ui-conversation namespace 则仍保留本次连接级 mode，仅在真正写拒时提示
                live.fetchDshSettings()?.let { raw ->
                    val parsed = DshSettingsSnapshot.parse(raw)
                    dshSettings = parsed
                    if (parsed.find("ui-conversation") != null) {
                        promptMode = parsed.busyEnterMode() ?: prev
                        live.promptMode = promptMode
                        actionMessage = "投递方式写入服务端失败"
                        actionUndo = null
                    }
                }
            }
        }
    }

    /** 当前会话权限（DSH permission preset），GatewayApp 收集 live.permissionFlow 后同步到这里 */
    val permission = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** 切换当前会话权限：本地立即生效与持久化，后台无感提交服务器端并校验投影。 */
    fun setPermission(preset: String) {
        val live = activeLive ?: return
        val gen = ++permSelectGen
        val liveGen = live.setOptimisticPermission(preset)
        permission.value = preset
        prefs.edit().putString("last_perm_${live.entryId}", preset).apply()
        permSyncJob?.cancel()
        permSyncJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (gen != permSelectGen) return@launch
            val ok = live.setPermission(preset, expectedGen = liveGen)
            if (gen != permSelectGen) return@launch
            if (ok) {
                permission.value = live.permissionFlow.value ?: preset
            } else {
                actionMessage = "切换权限失败，请确认会话已就绪"
                actionUndo = null
            }
        }
    }

    /** 同步当前权限到 permission 流（切会话后 GatewayApp 调用） */
    fun refreshPermission() {
        permission.value = activeLive?.permissionFlow?.value
    }

    // ---- 缓存设置（设置页“缓存”分组用） ----
    var cacheEnabled by mutableStateOf(sessionCache.isEnabled)
        private set
    var cacheMaxSessions by mutableStateOf(sessionCache.maxSessions)
        private set
    var cacheUsageText by mutableStateOf(sessionCache.usageText())
        private set

    fun updateCacheEnabled(enabled: Boolean) {
        sessionCache.isEnabled = enabled
        cacheEnabled = enabled
        if (!enabled) sessionCache.clearAll()
        cacheUsageText = sessionCache.usageText()
    }

    fun updateCacheMaxSessions(max: Int) {
        sessionCache.maxSessions = max
        cacheMaxSessions = max
        cacheUsageText = sessionCache.usageText()
    }

    fun clearCache() {
        sessionCache.clearAll()
        cacheUsageText = sessionCache.usageText()
    }

    fun refreshCacheUsage() {
        cacheUsageText = sessionCache.usageText()
    }

    // ---- DSH 设置 / 账号：实时网关同步 ----
    /** settings/describe 的原始投影；每次 describe / 远端文档变更都会替换。 */
    var dshSettings by mutableStateOf<DshSettingsSnapshot.Value?>(null)
        private set
    /** account/getState + getProfile + getBalance 合并后的客户端安全投影。 */
    var dshAccount by mutableStateOf<DshAccountSnapshot.Value?>(null)
        private set
    /** 设置页拉取状态：idle / 同步中… / 已同步 HH:mm / 离线（…） */
    var settingsSyncStatus by mutableStateOf("未连接网关")
        private set
    /** 远端设置被别处修改时展示的横幅，用户点“重新加载”后清除。 */
    var settingsChangedElsewhere by mutableStateOf(false)
        private set
    private var settingsWatchDispose: (() -> Unit)? = null
    private var settingsWatchDebounceJob: Job? = null
    private var settingsFetchJob: Job? = null
    @Volatile private var settingsFetchGeneration = 0

    /** 进入设置页：静默保活同步 + 防抖订阅 `settings/document-updated` 等事件，避免刷新闪烁。 */
    fun startSettingsSync() {
        val live = activeLive ?: run {
            settingsSyncStatus = "离线（显示本地快照，可能过期）"
            return
        }
        settingsWatchDispose?.invoke()
        settingsWatchDebounceJob?.cancel()
        settingsWatchDispose = live.watchSettingsChanges {
            // 远端事件常成批到达（settings/document-updated + credentials + adapters），合并防抖且无感刷新
            settingsWatchDebounceJob?.cancel()
            settingsWatchDebounceJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.delay(90)
                settingsChangedElsewhere = false
                refreshDshSettings(announceChange = false, silent = dshSettings != null)
                refreshDshAccount()
                loadModelCatalog()
            }
        }
        refreshDshSettings(announceChange = true, silent = dshSettings != null)
        refreshDshAccount()
    }

    fun stopSettingsSync() {
        flushPendingSettingsNow()
        settingsWatchDebounceJob?.cancel()
        settingsWatchDebounceJob = null
        settingsWatchDispose?.invoke()
        settingsWatchDispose = null
    }

    // ---- Agent 预设：常驻实时同步网关目录 ----
    /**
     * 连接建立后常驻订阅网关的预设目录变更（新增/删除自定义预设、插件启停、别处切换默认预设）。
     * 与设置页的 `startSettingsSync` 相互独立：用户不打开设置页时预设也必须保持同步。
     */
    fun startAgentPresetSync() {
        val live = activeLive ?: return
        presetWatchDispose?.invoke()
        presetWatchDispose = live.watchAgentPresetChanges {
            presetWatchDebounceJob?.cancel()
            presetWatchDebounceJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                // 网关常常连发多条（selected + plugin-manager/changed），合并成一次拉取
                kotlinx.coroutines.delay(120)
                refreshAgentPresets()
            }
        }
        refreshAgentPresets()
    }

    fun stopAgentPresetSync() {
        presetWatchDebounceJob?.cancel()
        presetWatchDebounceJob = null
        presetWatchDispose?.invoke()
        presetWatchDispose = null
        presetFetchJob?.cancel()
        presetFetchJob = null
        agentPresetsSyncing = false
    }

    /**
     * 从网关拉一次预设目录并覆盖本地缓存（`agentPresets/list` 真值优先）。
     *
     * 成功时连空列表也接受：网关删掉全部自定义预设后选择器必须跟着清空；
     * 失败保留上一份可用列表，只在用户主动刷新时报错，避免侧栏抖动。
     */
    fun refreshAgentPresets(announce: Boolean = false) {
        val live = activeLive ?: run {
            if (announce) {
                actionMessage = "未连接网关，无法同步预设"
                actionUndo = null
            }
            return
        }
        val gen = ++presetFetchGeneration
        presetFetchJob?.cancel()
        presetFetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            agentPresetsSyncing = true
            val res = live.fetchAgentPresetsResult()
            if (gen != presetFetchGeneration) return@launch
            agentPresetsSyncing = false
            res.onSuccess { list ->
                agentPresets = list
                agentPresetsSyncedAt = System.currentTimeMillis()
                agentPresetsSyncError = null
                // 网关的 selectedDefault 是新会话的默认预设：同步到本地偏好，胶囊文案才不会过期。
                // 本地刚点过切换、写入还在防抖队列里时不要被旧值盖回去。
                val pendingLocalWrite = synchronized(pendingDebounceLock) {
                    syncingSettingMap.keys.any { it.ns == "agent-preset-registry" }
                }
                val gatewayDefault = list.firstOrNull { it.isDefault }?.id
                if (!pendingLocalWrite && !gatewayDefault.isNullOrBlank() && uiPrefs.defaultPreset != gatewayDefault) {
                    uiPrefs = uiPrefs.copy(defaultPreset = gatewayDefault)
                    saveUiPrefsLocal(uiPrefs)
                }
            }.onFailure { e ->
                val msg = e.message ?: e.javaClass.simpleName
                agentPresetsSyncError = msg
                if (announce) {
                    actionMessage = "同步预设失败：$msg"
                    actionUndo = null
                }
            }
        }
    }

    var providerDirectory by mutableStateOf<List<LiveSession.ProviderDirectoryItem>>(emptyList())
        private set
    var pluginInventory by mutableStateOf<LiveSession.PluginInventoryData?>(null)
        private set
    var officialBundles by mutableStateOf<List<LiveSession.UserPluginItem>>(emptyList())
        private set
    var userPlugins by mutableStateOf<List<LiveSession.UserPluginItem>>(emptyList())
        private set
    var userPluginsBusy by mutableStateOf(false)
        private set
    var marketPlugins by mutableStateOf<List<LiveSession.MarketPluginItem>>(emptyList())
        private set
    var marketPluginsLoading by mutableStateOf(false)
        private set
    var agentPresets by mutableStateOf<List<LiveSession.AgentPresetItem>>(emptyList())
        private set
    /** 预设目录是否正在从网关同步（选择器头部显示「同步中」）。 */
    var agentPresetsSyncing by mutableStateOf(false)
        private set
    /** 最近一次成功同步网关预设目录的时间（毫秒）；null 表示还没同步过。 */
    var agentPresetsSyncedAt by mutableStateOf<Long?>(null)
        private set
    /** 最近一次同步失败的原始信息；成功后清空。 */
    var agentPresetsSyncError by mutableStateOf<String?>(null)
        private set
    /** 正在切换的预设 id：选择器里该行显示进度，并挡住重复点击。 */
    var presetSwitchingId by mutableStateOf<String?>(null)
        private set
    private var presetWatchDispose: (() -> Unit)? = null
    private var presetWatchDebounceJob: Job? = null
    private var presetFetchJob: Job? = null
    @Volatile private var presetFetchGeneration = 0
    var accountAuthBusy by mutableStateOf(false)
        private set
    var accountAuthStatus by mutableStateOf<String?>(null)
        private set
    private var accountPollJob: Job? = null
    private var accountSignOutJob: Job? = null

    var uiPrefs by mutableStateOf(loadSavedUiPrefs())
        private set

    private fun loadSavedUiPrefs(): DshSettingsSnapshot.UiPreferences {
        // 0.1.9 及更早把「浅色」当成默认值写进本地，老用户因此永远跟不上系统深浅色。
        // 这里一次性迁移（只动「没存过」或「还是默认浅色」的存量值），迁移标记保证只做一次。
        if (!prefs.getBoolean("ui_appearance_migrated_system_v1", false)) {
            val migrated = DshSettingsSnapshot.migrateLegacyAppearance(prefs.getString("ui_appearance", null))
            prefs.edit()
                .putString("ui_appearance", migrated)
                .putBoolean("ui_appearance_migrated_system_v1", true)
                .apply()
        }
        return DshSettingsSnapshot.UiPreferences(
            // 外观默认跟随系统：新装/未设置时手机切深浅色，App 就应该跟着变。
            appearance = DshSettingsSnapshot.normalizeAppearance(prefs.getString("ui_appearance", null)),
            fontSize = prefs.getInt("ui_font_size", 14).coerceIn(10, 22),
            codeFontSize = prefs.getInt("ui_code_font_size", 12).coerceIn(10, 20),
            terminalFontSize = prefs.getInt("ui_terminal_font_size", 13).coerceIn(10, 20),
            textFontFamily = prefs.getString("ui_text_font_family", "").orEmpty(),
            transcriptView = DshSettingsSnapshot.normalizeTranscriptView(prefs.getString("ui_transcript_view", "partial")),
            collapseTiming = prefs.getString("ui_collapse_timing", "completion") ?: "completion",
            foldedReplies = prefs.getString("ui_folded_replies", "all") ?: "all",
            performanceUsage = prefs.getString("ui_perf_usage", "detailed") ?: "detailed",
            showCodeView = prefs.getBoolean("ui_show_code_view", true),
            busyEnter = prefs.getString("ui_busy_enter", "queue") ?: "queue",
            defaultPermission = prefs.getString("ui_default_perm", "workspace-write") ?: "workspace-write",
            language = prefs.getString("ui_language", "zh") ?: "zh",
            uploadSessionLog = prefs.getBoolean("ui_upload_session_log", false),
            defaultPreset = prefs.getString("ui_default_preset", "standard") ?: "standard",
        )
    }

    private fun saveUiPrefsLocal(p: DshSettingsSnapshot.UiPreferences) {
        uiPrefs = p
        prefs.edit()
            .putString("ui_appearance", p.appearance)
            .putInt("ui_font_size", p.fontSize)
            .putInt("ui_code_font_size", p.codeFontSize)
            .putInt("ui_terminal_font_size", p.terminalFontSize)
            .putString("ui_text_font_family", p.textFontFamily)
            .putString("ui_transcript_view", p.transcriptView)
            .putString("ui_collapse_timing", p.collapseTiming)
            .putString("ui_folded_replies", p.foldedReplies)
            .putString("ui_perf_usage", p.performanceUsage)
            .putBoolean("ui_show_code_view", p.showCodeView)
            .putString("ui_busy_enter", p.busyEnter)
            .putString("ui_default_perm", p.defaultPermission)
            .putString("ui_language", p.language)
            .putBoolean("ui_upload_session_log", p.uploadSessionLog)
            .putString("ui_default_preset", p.defaultPreset)
            .apply()
    }

    private fun syncUiPrefsFromSnapshot(parsed: DshSettingsSnapshot.Value) {
        val server = DshSettingsSnapshot.extractUiPreferences(parsed)
        val themeVal = parsed.find("ui-theme")?.value
        val hasThemeNs = themeVal != null
        // 外观单独走合并策略：DSH 服务端会把 ui-theme.preference 反复广播回来（设置变更回声），
        // 之前直接以服务端为准，导致本机选了「跟随系统」又被旧值改回浅色/深色 —— 表现就是
        // 「用着 App 时系统深浅色切不动」。现在只有服务端值真的变了（桌面端改过）才采纳。
        val serverAppearance = if (hasThemeNs && themeVal.containsKey("preference")) {
            server.appearance
        } else {
            null
        }
        val appearance = DshSettingsSnapshot.mergeAppearance(
            localAppearance = uiPrefs.appearance,
            serverAppearance = serverAppearance,
            lastServerSeen = prefs.getString("ui_appearance_server_seen", null),
        )
        if (serverAppearance != null &&
            serverAppearance != prefs.getString("ui_appearance_server_seen", null)
        ) {
            prefs.edit().putString("ui_appearance_server_seen", serverAppearance).apply()
        }
        val merged = server.copy(
            appearance = appearance,
            fontSize = if (hasThemeNs && themeVal.containsKey("fontSize")) {
                server.fontSize
            } else uiPrefs.fontSize,
            codeFontSize = if (hasThemeNs && themeVal.containsKey("codeFontSize")) {
                server.codeFontSize
            } else uiPrefs.codeFontSize,
            terminalFontSize = if (hasThemeNs && themeVal.containsKey("terminalFontSize")) {
                server.terminalFontSize
            } else uiPrefs.terminalFontSize,
            textFontFamily = if (hasThemeNs && themeVal.containsKey("textFontFamily")) {
                server.textFontFamily
            } else uiPrefs.textFontFamily,
        )
        saveUiPrefsLocal(merged)
        parsed.busyEnterMode()?.let {
            promptMode = it
            activeLive?.promptMode = it
        }
    }

    private fun applyOptimisticUiPrefMutation(ns: String, path: List<String>, value: kotlinx.serialization.json.JsonElement?) {
        val p = uiPrefs
        val strVal = (value as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        val boolVal = (value as? kotlinx.serialization.json.JsonPrimitive)?.let {
            runCatching { it.content == "true" }.getOrNull()
        }
        val intVal = (value as? kotlinx.serialization.json.JsonPrimitive)?.let {
            runCatching { it.content.toDouble().toInt() }.getOrNull()
        }
        val key = path.singleOrNull() ?: return
        val next = when (ns) {
            "ui-theme" -> when (key) {
                "preference" -> strVal?.let { p.copy(appearance = DshSettingsSnapshot.normalizeAppearance(it)) } ?: p
                "fontSize" -> intVal?.let { p.copy(fontSize = it.coerceIn(10, 22)) } ?: p
                "codeFontSize" -> intVal?.let { p.copy(codeFontSize = it.coerceIn(10, 20)) } ?: p
                "terminalFontSize" -> intVal?.let { p.copy(terminalFontSize = it.coerceIn(10, 20)) } ?: p
                "textFontFamily" -> strVal?.let { p.copy(textFontFamily = it) } ?: p
                else -> p
            }
            "ui-chat" -> when (key) {
                "transcriptView" -> strVal?.let { p.copy(transcriptView = DshSettingsSnapshot.normalizeTranscriptView(it)) } ?: p
                "collapseTiming" -> strVal?.let { p.copy(collapseTiming = it) } ?: p
                "foldedReplies" -> strVal?.let { p.copy(foldedReplies = it) } ?: p
                "performanceUsage" -> strVal?.let { p.copy(performanceUsage = it) } ?: p
                else -> p
            }
            "ui-settings", "developer-tools" -> if (key == "enabled" && boolVal != null) p.copy(showCodeView = boolVal) else p
            "ui-conversation" -> if (key == "busyEnter" && strVal != null) {
                promptMode = strVal
                p.copy(busyEnter = strVal)
            } else p
            "permission", "permission-presets" -> if (key == "defaultPreset" && strVal != null) p.copy(defaultPermission = strVal) else p
            "locale" -> if (key == "preference" && strVal != null) p.copy(language = strVal) else p
            "session-log-deepseek" -> if (key == "enabled" && boolVal != null) p.copy(uploadSessionLog = boolVal) else p
            "agent-preset-registry" -> if ((key == "selectedDefault" || key == "default") && strVal != null) p.copy(defaultPreset = strVal) else p
            else -> p
        }
        saveUiPrefsLocal(next)
    }

    private fun resolveSettingsNamespace(requestedNs: String, snap: DshSettingsSnapshot.Value?): String = when (requestedNs) {
        "permission", "permission-presets" ->
            snap?.find("permission")?.ns ?: snap?.find("permission-presets")?.ns ?: "permission"
        "ui-settings", "developer-tools" ->
            snap?.find("ui-settings")?.ns ?: snap?.find("developer-tools")?.ns ?: requestedNs
        else -> requestedNs
    }

    private fun resolveSettingsPath(
        resolvedNs: String,
        path: List<String>,
        snap: DshSettingsSnapshot.Value?,
    ): List<String> {
        if (resolvedNs == "agent-preset-registry" && path == listOf("selectedDefault")) {
            val schemaKeys = snap?.find(resolvedNs)?.rootSchema?.children?.keys.orEmpty()
            val valueKeys = snap?.find(resolvedNs)?.value?.keys.orEmpty()
            if ("selectedDefault" !in schemaKeys && ("default" in schemaKeys || "default" in valueKeys)) {
                return listOf("default")
            }
        }
        return path
    }

    private data class SettingSyncKey(val ns: String, val path: List<String>)

    private data class PendingSettingMutation(
        val ns: String,
        val path: List<String>,
        val op: String,
        val value: kotlinx.serialization.json.JsonElement?,
        val seqGen: Long,
        val isExplicitUnsetToast: Boolean = false,
    )

    private val settingsWriteMutex = Mutex()
    private val dshSettingEpoch = java.util.concurrent.atomic.AtomicInteger(0)
    private val settingMutationSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val pendingDebounceLock = Any()
    private val pendingDebounceMap = LinkedHashMap<SettingSyncKey, PendingSettingMutation>()
    private val syncingSettingMap = java.util.concurrent.ConcurrentHashMap<SettingSyncKey, PendingSettingMutation>()
    private var debounceFlushJob: Job? = null

    /**
     * 方案二（局部更新 + 脏数据保护）：
     * 合并远端返回/推送的全量设置快照时，跳过所有仍处于防抖队列或同步飞行中的键 (`syncingSettingMap`)，
     * 保证已点的 B/C 绝不会被 A 的旧快照覆盖回跳。
     */
    private fun applyServerSettingsPreservingSyncing(parsed: DshSettingsSnapshot.Value) {
        val dirtySnapshot: List<DshSettingsSnapshot.DirtySettingOp> = synchronized(pendingDebounceLock) {
            val combined = LinkedHashMap<SettingSyncKey, PendingSettingMutation>()
            combined.putAll(syncingSettingMap)
            combined.putAll(pendingDebounceMap)
            combined.values.map {
                DshSettingsSnapshot.DirtySettingOp(ns = it.ns, path = it.path, op = it.op, value = it.value)
            }
        }
        val merged = DshSettingsSnapshot.mergePreservingDirty(parsed, dirtySnapshot)
        dshSettings = merged
        syncUiPrefsFromSnapshot(merged)
    }

    /** 立即冲刷待防抖队列（关闭设置页或批量提交同命名空间前调用）。 */
    fun flushPendingSettingsNow() {
        debounceFlushJob?.cancel()
        val hasPending = synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
        if (!hasPending) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            flushPendingSettingsToGateway()
        }
    }

    /** 用户点横幅“重新加载”或下拉刷新：先拉主配置并按 `syncingKeys` 保护合并，再并行拉目录。 */
    fun refreshDshSettings(announceChange: Boolean = true, silent: Boolean = false): Boolean {
        val live = activeLive ?: run {
            settingsSyncStatus = "离线（显示本地快照）"
            return false
        }
        settingsFetchJob?.cancel()
        val gen = ++settingsFetchGeneration
        settingsFetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!silent || dshSettings == null) {
                settingsSyncStatus = "同步中…"
            }
            val raw = withTimeoutOrNull(8_000) { live.fetchDshSettings() }
            if (gen != settingsFetchGeneration) return@launch
            val parsed = raw?.let { DshSettingsSnapshot.parse(it) }
            if (parsed == null) {
                if (!silent || dshSettings == null) {
                    settingsSyncStatus = "已连接（部分配置仅本地生效）"
                }
            } else {
                applyServerSettingsPreservingSyncing(parsed)
                val hasDirty = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                if (!hasDirty) {
                    settingsSyncStatus = "已同步 · ${java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())}"
                }
                if (announceChange) settingsChangedElsewhere = false
            }

            // 并行拉取提供商目录、内置插件清单、插件包（带 syncingKeys 保护）、Agent 预设与凭据状态
            coroutineScope {
                val dirDef = async { withTimeoutOrNull(6_000) { live.fetchProviderDirectory() } }
                val invDef = async { withTimeoutOrNull(6_000) { live.fetchPluginInventory() } }
                val bundlesDef = async { withTimeoutOrNull(10_000) { live.fetchPluginBundles() } }
                val preDef = async { withTimeoutOrNull(6_000) { live.fetchAgentPresetsResult() } }

                val dir = dirDef.await()
                val inv = invDef.await()
                val bundles = bundlesDef.await()
                val presets = preDef.await()
                if (gen != settingsFetchGeneration) return@coroutineScope
                if (dir != null) providerDirectory = dir
                if (inv != null) pluginInventory = mergeInventoryPreservingSyncing(inv)
                if (bundles != null) {
                    if (bundles.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                        officialBundles = mergeUserPluginsPreservingSyncing(bundles.officialBundles)
                    }
                    userPlugins = mergeUserPluginsPreservingSyncing(bundles.userPlugins)
                }
                presets?.onSuccess { list ->
                    agentPresets = list
                    agentPresetsSyncedAt = System.currentTimeMillis()
                    agentPresetsSyncError = null
                }?.onFailure { e ->
                    agentPresetsSyncError = e.message ?: e.javaClass.simpleName
                }

                val extraRefs = buildList {
                    dir.orEmpty().forEach { p ->
                        val derived = p.provider.uppercase().replace(Regex("[^A-Z0-9]+"), "_") + "_API_KEY"
                        add(derived)
                    }
                    addAll(listOf("DEEPSEEK_API_KEY", "OPENAI_API_KEY", "ANTHROPIC_API_KEY", "GEMINI_API_KEY", "MOONSHOT_API_KEY", "OPENROUTER_API_KEY"))
                }
                val refs = (parsed?.namespaces.orEmpty().flatMap { ns ->
                    ns.value.entries.mapNotNull { (_, v) ->
                        (v as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                    }.filter { it.matches(Regex("^[A-Za-z_][A-Za-z0-9_]{2,}$")) }
                } + extraRefs).distinct()
                if (refs.isNotEmpty()) {
                    val creds = withTimeoutOrNull(5_000) { live.describeCredentials(refs) }.orEmpty()
                    if (gen == settingsFetchGeneration && creds.isNotEmpty()) {
                        dshCredentials = creds
                    }
                }
            }
        }
        return true
    }

    var dshCredentials by mutableStateOf<Map<String, LiveSession.CredentialStatus>>(emptyMap())
        private set
    var settingsSaving by mutableStateOf(false)
        private set

    /**
     * 写单条设置（方案一 350ms 防抖批量合并 + 方案二 `syncingKeys` 脏保护 + 方案三 FIFO 串行互斥提交）：
     * - 每次点击立即乐观更新 `uiPrefs` 与 `dshSettings`，并将 `(ns, path)` 加入 `syncingSettingMap` 与防抖合并池；
     * - 连续快速点击多个设置项时，350ms 后按命名空间合并成最少批次数，串行发往网关；
     * - 同步或推送回来的快照会跳过所有仍在同步队列内的字段，彻底杜绝状态跳回。
     */
    fun mutateDshSetting(
        ns: String,
        path: List<String>,
        value: kotlinx.serialization.json.JsonElement? = null,
        unset: Boolean = false,
    ) {
        val snapBefore = dshSettings
        val resolvedNs = resolveSettingsNamespace(ns, snapBefore)
        val resolvedPath = resolveSettingsPath(resolvedNs, path, snapBefore)
        val seq = settingMutationSeq.incrementAndGet()
        dshSettingEpoch.incrementAndGet()

        if (unset) {
            dshSettings = DshSettingsSnapshot.withUnsetValue(snapBefore, resolvedNs, resolvedPath, bumpRevision = true)
        } else {
            applyOptimisticUiPrefMutation(ns, path, value)
            if (value != null) {
                dshSettings = DshSettingsSnapshot.withUpdatedValue(
                    snapBefore, resolvedNs, resolvedPath, value, bumpRevision = true,
                )
            }
        }

        if (activeLive == null) return
        val key = SettingSyncKey(resolvedNs, resolvedPath)
        val entry = PendingSettingMutation(
            ns = resolvedNs,
            path = resolvedPath,
            op = if (unset) "unset" else "set",
            value = value,
            seqGen = seq,
            isExplicitUnsetToast = unset,
        )
        synchronized(pendingDebounceLock) {
            syncingSettingMap[key] = entry
            pendingDebounceMap[key] = entry
        }
        settingsSyncStatus = "待同步…"

        debounceFlushJob?.cancel()
        debounceFlushJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            delay(350)
            flushPendingSettingsToGateway()
        }
    }

    private suspend fun flushPendingSettingsToGateway() {
        val live = activeLive ?: return
        val batchEntries: List<PendingSettingMutation> = synchronized(pendingDebounceLock) {
            if (pendingDebounceMap.isEmpty()) return
            pendingDebounceMap.values.toList().also { pendingDebounceMap.clear() }
        }

        settingsSaving = true
        try {
            settingsWriteMutex.withLock {
                var snap = dshSettings ?: withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                    DshSettingsSnapshot.parse(raw).also { applyServerSettingsPreservingSyncing(it) }
                }
                val byNs = batchEntries.groupBy { it.ns }
                var anyUnsetSucceeded = false

                for ((reqNs, entriesInNs) in byNs) {
                    val actualNs = resolveSettingsNamespace(reqNs, snap)
                    val nsEntry = snap?.find(actualNs)
                    if (snap != null && nsEntry == null) {
                        for (e in entriesInNs) {
                            syncingSettingMap.entries.removeAll { it.key == SettingSyncKey(e.ns, e.path) && it.value.seqGen <= e.seqGen }
                        }
                        settingsSyncStatus = "已应用（服务端未启用该偏好项）"
                        continue
                    }

                    val ops = entriesInNs.map { e ->
                        val p = resolveSettingsPath(actualNs, e.path, snap)
                        Triple(e.op, p, e.value)
                    }
                    var rev = nsEntry?.revision
                    var r = live.mutateSettings(actualNs, ops, rev)
                    val errStr = r.exceptionOrNull()?.message.orEmpty()
                    if (r.isFailure && errStr.contains("conflict", ignoreCase = true)) {
                        val latestSnap = withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                            DshSettingsSnapshot.parse(raw)
                        }
                        rev = latestSnap?.find(actualNs)?.revision
                        r = live.mutateSettings(actualNs, ops, rev)
                    }

                    if (r.isSuccess) {
                        if (entriesInNs.any { it.isExplicitUnsetToast }) anyUnsetSucceeded = true
                        for (e in entriesInNs) {
                            syncingSettingMap.entries.removeAll { it.key == SettingSyncKey(e.ns, e.path) && it.value.seqGen <= e.seqGen }
                        }
                        // 只推进本地该命名空间 revision，避免等待全量拉取阻塞队列
                        r.getOrNull()?.let { resObj ->
                            val newRev = (resObj["revision"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
                            if (newRev != null) {
                                snap = snap?.let { cur ->
                                    cur.copy(namespaces = cur.namespaces.map { if (it.ns == actualNs) it.copy(revision = newRev) else it })
                                }
                            }
                        }
                    } else {
                        val err = r.exceptionOrNull()
                        for (e in entriesInNs) {
                            syncingSettingMap.entries.removeAll { it.key == SettingSyncKey(e.ns, e.path) && it.value.seqGen <= e.seqGen }
                        }
                        val msg = err?.message.orEmpty()
                        if (msg.contains("No configurable plugin entry", ignoreCase = true) ||
                            msg.contains("namespace", ignoreCase = true) ||
                            msg.contains("unknown", ignoreCase = true)
                        ) {
                            settingsSyncStatus = "已本地保存"
                        } else {
                            // 仅对失败项从网关拉取真相并局部还原，其余未失败且排队中的项受 syncingSettingMap 保护不受影响
                            withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                                applyServerSettingsPreservingSyncing(DshSettingsSnapshot.parse(raw))
                            }
                            actionMessage = "保存失败：${msg.ifBlank { err?.javaClass?.simpleName ?: "未知错误" }}"
                            actionUndo = null
                        }
                    }
                }

                val hasMorePending = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                if (!hasMorePending) {
                    settingsSyncStatus = "已同步 · ${java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())}"
                    if (anyUnsetSucceeded) {
                        actionMessage = "已恢复默认配置"
                        actionUndo = null
                    }
                }
            }
        } finally {
            val stillDirty = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
            if (!stillDirty) settingsSaving = false
        }
    }

    fun mutateDshSettingsBatch(
        ns: String,
        ops: List<Triple<String, List<String>, kotlinx.serialization.json.JsonElement?>>,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        val snapBefore = dshSettings
        val preNs = resolveSettingsNamespace(ns, snapBefore)
        val seq = settingMutationSeq.incrementAndGet()
        dshSettingEpoch.incrementAndGet()

        var optimisticSnap = snapBefore
        val keysAndEntries = mutableListOf<Pair<SettingSyncKey, PendingSettingMutation>>()
        ops.forEach { (kind, p, v) ->
            val resolvedP = resolveSettingsPath(preNs, p, optimisticSnap)
            val key = SettingSyncKey(preNs, resolvedP)
            val entry = PendingSettingMutation(preNs, resolvedP, kind, v, seq)
            keysAndEntries += key to entry
            if (kind == "set" && v != null) {
                applyOptimisticUiPrefMutation(ns, p, v)
                optimisticSnap = DshSettingsSnapshot.withUpdatedValue(
                    optimisticSnap, preNs, resolvedP, v, bumpRevision = true,
                )
            } else if (kind == "unset") {
                optimisticSnap = DshSettingsSnapshot.withUnsetValue(
                    optimisticSnap, preNs, resolvedP, bumpRevision = true,
                )
            }
        }
        dshSettings = optimisticSnap
        val live = activeLive ?: run {
            onDone?.invoke(false)
            return
        }
        synchronized(pendingDebounceLock) {
            for ((k, e) in keysAndEntries) {
                syncingSettingMap[k] = e
                pendingDebounceMap.remove(k) // 显式批量提交接管这些路径
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            settingsSaving = true
            try {
                // 若此前还有防抖未发的其他改动，先串行冲刷再写本批，严格保证 FIFO 顺序
                flushPendingSettingsToGateway()
                settingsWriteMutex.withLock {
                    var snap = dshSettings ?: withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                        DshSettingsSnapshot.parse(raw).also { applyServerSettingsPreservingSyncing(it) }
                    }
                    val resolvedNs = resolveSettingsNamespace(ns, snap)
                    var rev = snap?.find(resolvedNs)?.revision
                    var r = live.mutateSettings(resolvedNs, ops, rev)
                    val errStr = r.exceptionOrNull()?.message.orEmpty()
                    if (r.isFailure && errStr.contains("conflict", ignoreCase = true)) {
                        val latestSnap = withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                            DshSettingsSnapshot.parse(raw)
                        }
                        rev = latestSnap?.find(resolvedNs)?.revision
                        r = live.mutateSettings(resolvedNs, ops, rev)
                    }
                    for ((k, e) in keysAndEntries) {
                        syncingSettingMap.entries.removeAll { it.key == k && it.value.seqGen <= e.seqGen }
                    }
                    r.onSuccess {
                        val hasMorePending = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                        if (!hasMorePending) {
                            refreshDshSettings(announceChange = false, silent = true)
                            loadModelCatalog()
                        }
                        actionMessage = "配置已保存"
                        actionUndo = null
                        onDone?.invoke(true)
                    }.onFailure { e ->
                        withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                            applyServerSettingsPreservingSyncing(DshSettingsSnapshot.parse(raw))
                        }
                        actionMessage = "保存失败：${e.message ?: e.javaClass.simpleName}"
                        actionUndo = null
                        onDone?.invoke(false)
                    }
                }
            } finally {
                val stillDirty = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                if (!stillDirty) settingsSaving = false
            }
        }
    }

    /**
     * 串行保存提供商配置与 API 凭据，防止凭据写入与 `settings/mutate` 并发竞态。
     */
    fun saveProviderConfig(
        ns: String,
        ops: List<Triple<String, List<String>, kotlinx.serialization.json.JsonElement?>>,
        credRef: String = "",
        newKey: String = "",
        clearKey: Boolean = false,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        val snapBefore = dshSettings
        val preNs = if (ns.isNotBlank()) resolveSettingsNamespace(ns, snapBefore) else ""
        val seq = settingMutationSeq.incrementAndGet()
        dshSettingEpoch.incrementAndGet()

        var optimisticSnap = snapBefore
        val keysAndEntries = mutableListOf<Pair<SettingSyncKey, PendingSettingMutation>>()
        if (preNs.isNotBlank() && ops.isNotEmpty()) {
            ops.forEach { (kind, p, v) ->
                val resolvedP = resolveSettingsPath(preNs, p, optimisticSnap)
                val key = SettingSyncKey(preNs, resolvedP)
                val entry = PendingSettingMutation(preNs, resolvedP, kind, v, seq)
                keysAndEntries += key to entry
                if (kind == "set" && v != null) {
                    optimisticSnap = DshSettingsSnapshot.withUpdatedValue(
                        optimisticSnap, preNs, resolvedP, v, bumpRevision = true,
                    )
                } else if (kind == "unset") {
                    optimisticSnap = DshSettingsSnapshot.withUnsetValue(
                        optimisticSnap, preNs, resolvedP, bumpRevision = true,
                    )
                }
            }
            dshSettings = optimisticSnap
        }

        val live = activeLive ?: run {
            onDone?.invoke(false)
            return
        }
        synchronized(pendingDebounceLock) {
            for ((k, e) in keysAndEntries) {
                syncingSettingMap[k] = e
                pendingDebounceMap.remove(k)
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            settingsSaving = true
            try {
                flushPendingSettingsToGateway()
                settingsWriteMutex.withLock {
                    if (clearKey && credRef.isNotBlank()) {
                        live.unsetCredential(credRef).onFailure { e ->
                            actionMessage = "凭据清除失败：${e.message}"
                            actionUndo = null
                        }
                    } else if (newKey.isNotBlank() && credRef.isNotBlank()) {
                        val credRes = live.setCredential(credRef, newKey.trim())
                        if (credRes.isFailure) {
                            for ((k, e) in keysAndEntries) {
                                syncingSettingMap.entries.removeAll { it.key == k && it.value.seqGen <= e.seqGen }
                            }
                            actionMessage = "凭据保存失败：${credRes.exceptionOrNull()?.message}"
                            actionUndo = null
                            onDone?.invoke(false)
                            return@withLock
                        }
                    }

                    var allOk = true
                    if (preNs.isNotBlank() && ops.isNotEmpty()) {
                        var snap = dshSettings ?: withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                            DshSettingsSnapshot.parse(raw).also { applyServerSettingsPreservingSyncing(it) }
                        }
                        val resolvedNs = resolveSettingsNamespace(ns, snap)
                        var rev = snap?.find(resolvedNs)?.revision
                        var r = live.mutateSettings(resolvedNs, ops, rev)
                        val errStr = r.exceptionOrNull()?.message.orEmpty()
                        if (r.isFailure && errStr.contains("conflict", ignoreCase = true)) {
                            val latestSnap = withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                                DshSettingsSnapshot.parse(raw)
                            }
                            rev = latestSnap?.find(resolvedNs)?.revision
                            r = live.mutateSettings(resolvedNs, ops, rev)
                        }
                        r.onFailure { e ->
                            allOk = false
                            withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                                applyServerSettingsPreservingSyncing(DshSettingsSnapshot.parse(raw))
                            }
                            actionMessage = "保存失败：${e.message ?: e.javaClass.simpleName}"
                            actionUndo = null
                        }
                    }

                    for ((k, e) in keysAndEntries) {
                        syncingSettingMap.entries.removeAll { it.key == k && it.value.seqGen <= e.seqGen }
                    }
                    if (credRef.isNotBlank()) {
                        val updatedCred = withTimeoutOrNull(4_000) { live.describeCredentials(listOf(credRef)) }.orEmpty()
                        if (updatedCred.isNotEmpty()) dshCredentials = dshCredentials + updatedCred
                    }
                    if (allOk) {
                        refreshDshSettings(announceChange = false, silent = true)
                        loadModelCatalog()
                        actionMessage = "配置已保存"
                        actionUndo = null
                    }
                    onDone?.invoke(allOk)
                }
            } finally {
                val stillDirty = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                if (!stillDirty) settingsSaving = false
            }
        }
    }

    /**
     * 串行移除模型提供商：先清除配置路由，再清除凭据，最后刷新目录与可用模型列表，避免已删渠道模型残留。
     */
    fun removeProviderConfig(
        provider: String,
        settingsNs: String,
        settingsPath: List<String>,
        credRef: String,
    ) {
        val snapBefore = dshSettings
        val preNs = if (settingsNs.isNotBlank()) resolveSettingsNamespace(settingsNs, snapBefore) else ""
        val seq = settingMutationSeq.incrementAndGet()
        dshSettingEpoch.incrementAndGet()

        val resolvedPath = if (preNs.isNotBlank() && settingsPath.isNotEmpty()) {
            resolveSettingsPath(preNs, settingsPath, snapBefore)
        } else {
            settingsPath
        }
        val syncKey = if (preNs.isNotBlank() && resolvedPath.isNotEmpty()) SettingSyncKey(preNs, resolvedPath) else null
        val pendingEntry = syncKey?.let { PendingSettingMutation(preNs, resolvedPath, "unset", null, seq) }

        if (preNs.isNotBlank() && resolvedPath.isNotEmpty()) {
            dshSettings = DshSettingsSnapshot.withUnsetValue(snapBefore, preNs, resolvedPath, bumpRevision = true)
        }
        if (credRef.isNotBlank()) {
            dshCredentials = dshCredentials.toMutableMap().apply {
                val cur = get(credRef)
                if (cur != null) put(credRef, cur.copy(configured = false, masked = ""))
            }
        }
        if (provider.isNotBlank()) {
            providerDirectory = providerDirectory.map { item ->
                if (item.provider == provider) item.copy(active = false) else item
            }
            modelCatalog.value = modelCatalog.value?.filterNot { it.provider == provider }
        }

        val live = activeLive ?: return
        if (syncKey != null && pendingEntry != null) {
            synchronized(pendingDebounceLock) {
                syncingSettingMap[syncKey] = pendingEntry
                pendingDebounceMap.remove(syncKey)
            }
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            settingsSaving = true
            try {
                flushPendingSettingsToGateway()
                settingsWriteMutex.withLock {
                    if (preNs.isNotBlank() && resolvedPath.isNotEmpty()) {
                        var snap = dshSettings ?: withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                            DshSettingsSnapshot.parse(raw).also { applyServerSettingsPreservingSyncing(it) }
                        }
                        val resolvedNs = resolveSettingsNamespace(settingsNs, snap)
                        var rev = snap?.find(resolvedNs)?.revision
                        val unsetOps = listOf(Triple("unset", resolvedPath, null))
                        var r = live.mutateSettings(resolvedNs, unsetOps, rev)
                        if (r.isFailure && r.exceptionOrNull()?.message.orEmpty().contains("conflict", ignoreCase = true)) {
                            val latestSnap = withTimeoutOrNull(5_000) { live.fetchDshSettings() }?.let { raw ->
                                DshSettingsSnapshot.parse(raw)
                            }
                            rev = latestSnap?.find(resolvedNs)?.revision
                            r = live.mutateSettings(resolvedNs, unsetOps, rev)
                        }
                        r.onFailure { e ->
                            actionMessage = "删除提供商失败：${e.message ?: e.javaClass.simpleName}"
                            actionUndo = null
                        }
                    }
                    if (credRef.isNotBlank()) {
                        live.unsetCredential(credRef)
                        val updated = withTimeoutOrNull(4_000) { live.describeCredentials(listOf(credRef)) }.orEmpty()
                        if (updated.isNotEmpty()) dshCredentials = dshCredentials + updated
                    }
                    if (syncKey != null && pendingEntry != null) {
                        syncingSettingMap.entries.removeAll { it.key == syncKey && it.value.seqGen <= pendingEntry.seqGen }
                    }
                    refreshDshSettings(announceChange = false, silent = true)
                    loadModelCatalog()
                    actionMessage = "已移除提供商"
                    actionUndo = null
                }
            } finally {
                val stillDirty = syncingSettingMap.isNotEmpty() || synchronized(pendingDebounceLock) { pendingDebounceMap.isNotEmpty() }
                if (!stillDirty) settingsSaving = false
            }
        }
    }

    fun saveCredential(ref: String, secret: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.setCredential(ref, secret).onSuccess {
                dshCredentials = dshCredentials + live.describeCredentials(listOf(ref))
                refreshDshSettings(announceChange = false, silent = true)
                loadModelCatalog()
                actionMessage = "凭据 $ref 已保存"
                actionUndo = null
            }.onFailure { e ->
                actionMessage = "凭据保存失败：${e.message}"
                actionUndo = null
            }
        }
    }

    fun clearCredential(ref: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.unsetCredential(ref).onSuccess {
                dshCredentials = dshCredentials + live.describeCredentials(listOf(ref))
                refreshDshSettings(announceChange = false, silent = true)
                loadModelCatalog()
                actionMessage = "凭据 $ref 已清除"
                actionUndo = null
            }.onFailure { e ->
                actionMessage = "凭据清除失败：${e.message}"
                actionUndo = null
            }
        }
    }

    fun refreshDshAccount() {
        val live = activeLive ?: return
        settingsChangedElsewhere = false
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val state = live.fetchAccountState()
            val (profile, balance) = live.fetchAccountDetails()
            val parsed = DshAccountSnapshot.parse(state, profile, balance)
            dshAccount = parsed
            if (parsed.signedIn && accountAuthBusy) {
                accountPollJob?.cancel()
                accountAuthBusy = false
                accountAuthStatus = null
            }
        }
    }

    /** 发起远程 DeepSeek 账号登录授权：获取授权链接并回调打开手机浏览器，同时轮询授权状态。 */
    fun startDeepSeekAccountLogin(onOpenUrl: (String) -> Unit) {
        val live = activeLive ?: return
        if (accountAuthBusy) return
        accountAuthBusy = true
        accountAuthStatus = "正在获取授权链接…"
        accountPollJob?.cancel()
        accountPollJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // 若刚刚执行退出登录且尚未完全落盘，等待退出完成再发起新登录，避免服务端串行锁/状态竞争
            runCatching { accountSignOutJob?.join() }
            live.startAccountLogin().onSuccess { authorizeUrl ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    onOpenUrl(authorizeUrl)
                }
                accountAuthStatus = "请在浏览器中完成 DeepSeek 授权登录…"
                repeat(120) {
                    kotlinx.coroutines.delay(1_500)
                    val st = live.fetchAccountState()
                    val status = st?.get("status")?.let { runCatching { (it as kotlinx.serialization.json.JsonPrimitive).content }.getOrNull() }
                    if (status == "credential-stored") {
                        val (profile, balance) = live.fetchAccountDetails()
                        dshAccount = DshAccountSnapshot.parse(st, profile, balance)
                        live.stopAccountRelay()
                        accountAuthBusy = false
                        accountAuthStatus = null
                        actionMessage = "DeepSeek 账号已登录"
                        actionUndo = null
                        return@launch
                    }
                    val attempt = live.parseAccountAttempt(st)
                    val phase = attempt?.phase.orEmpty()
                    if (phase in setOf("failed", "error", "cancelled", "expired")) {
                        live.stopAccountRelay()
                        accountAuthBusy = false
                        accountAuthStatus = null
                        actionMessage = attempt?.error?.takeIf { it.isNotBlank() } ?: "授权登录未完成"
                        actionUndo = null
                        return@launch
                    }
                }
                live.stopAccountRelay()
                accountAuthBusy = false
                accountAuthStatus = null
                actionMessage = "授权等待超时，请重试"
                actionUndo = null
            }.onFailure { e ->
                if (e.message == "ACCOUNT_ALREADY_SIGNED_IN") {
                    val st = live.fetchAccountState()
                    val (profile, balance) = live.fetchAccountDetails()
                    dshAccount = DshAccountSnapshot.parse(st, profile, balance)
                    live.stopAccountRelay()
                    accountAuthBusy = false
                    accountAuthStatus = null
                    actionMessage = "DeepSeek 账号已登录"
                    actionUndo = null
                } else {
                    live.stopAccountRelay()
                    accountAuthBusy = false
                    accountAuthStatus = null
                    actionMessage = "发起登录失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    /** 取消正在进行的 DeepSeek 账号登录授权轮询。 */
    fun cancelDeepSeekAccountLogin() {
        accountPollJob?.cancel()
        accountPollJob = null
        accountAuthBusy = false
        accountAuthStatus = null
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.cancelAccountLogin()
            live.stopAccountRelay()
        }
    }

    /** 退出当前 DeepSeek 账号登录。 */
    fun signOutDeepSeekAccount() {
        val live = activeLive ?: return
        accountPollJob?.cancel()
        accountPollJob = null
        accountAuthBusy = false
        accountAuthStatus = null
        live.clearSignInAttemptCache()
        accountSignOutJob?.cancel()
        accountSignOutJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.signOutAccount().onSuccess {
                live.clearSignInAttemptCache()
                val st = live.fetchAccountState()
                val (profile, balance) = live.fetchAccountDetails()
                dshAccount = DshAccountSnapshot.parse(st, profile, balance)
                refreshDshSettings(announceChange = false)
                loadModelCatalog()
                actionMessage = "已退出 DeepSeek 账号"
                actionUndo = null
            }.onFailure { e ->
                actionMessage = "退出登录失败：${e.message ?: "未知错误"}"
                actionUndo = null
            }
        }
    }

    /** 读取插件介绍文档（`pluginManager/readBundleDetail`）。 */
    suspend fun loadPluginBundleDetail(bundleName: String, fromNpm: Boolean = false): Result<LiveSession.PluginBundleDetail> {
        val live = activeLive ?: return Result.failure(IllegalStateException("网关未连接"))
        return live.fetchPluginBundleDetail(bundleName, fromNpm)
    }

    private val pluginToggleMutex = Mutex()
    private val pluginToggleSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val syncingInventoryPlugins = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private val syncingUserPlugins = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Boolean>>()

    private fun mergeInventoryPreservingSyncing(inv: LiveSession.PluginInventoryData): LiveSession.PluginInventoryData {
        if (syncingInventoryPlugins.isEmpty()) return inv
        return inv.copy(
            entries = inv.entries.map { row ->
                val over = syncingInventoryPlugins["${row.entryId}|${row.moduleName}"]?.second
                    ?: syncingInventoryPlugins["|${row.moduleName}"]?.second
                if (over != null) row.copy(enabled = over) else row
            },
            agentPresets = inv.agentPresets.map { grp ->
                grp.copy(rows = grp.rows.map { row ->
                    val over = syncingInventoryPlugins["${row.entryId}|${row.moduleName}"]?.second
                        ?: syncingInventoryPlugins["|${row.moduleName}"]?.second
                    if (over != null) row.copy(enabled = over) else row
                })
            },
        )
    }

    private fun mergeUserPluginsPreservingSyncing(list: List<LiveSession.UserPluginItem>): List<LiveSession.UserPluginItem> {
        if (syncingUserPlugins.isEmpty()) return list
        return list.map { item ->
            val over = syncingUserPlugins[item.id]?.second
            if (over != null) item.copy(enabled = over) else item
        }
    }

    /** 启停用实验性或清单插件（方案二 syncingKeys 保护 + 方案三 FIFO 串行队列）。 */
    fun toggleInventoryPlugin(entryId: String, moduleName: String, enabled: Boolean) {
        val live = activeLive ?: return
        val key = "$entryId|$moduleName"
        val mySeq = pluginToggleSeq.incrementAndGet()
        syncingInventoryPlugins[key] = mySeq to enabled
        pluginInventory = pluginInventory?.let { prev ->
            prev.copy(
                entries = prev.entries.map { if (it.entryId == entryId || it.moduleName == moduleName) it.copy(enabled = enabled) else it },
                agentPresets = prev.agentPresets.map { grp ->
                    grp.copy(rows = grp.rows.map { if (it.entryId == entryId || it.moduleName == moduleName) it.copy(enabled = enabled) else it })
                },
            )
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            pluginToggleMutex.withLock {
                val res = live.setInventoryPluginEnabled(entryId, moduleName, enabled)
                syncingInventoryPlugins.compute(key) { _, cur ->
                    if (cur != null && cur.first <= mySeq) null else cur
                }
                res.onSuccess {
                    if (syncingInventoryPlugins.isEmpty() && syncingUserPlugins.isEmpty()) {
                        refreshDshSettings(announceChange = false)
                    }
                    actionMessage = if (enabled) "已启用插件" else "已停用插件"
                    actionUndo = null
                }.onFailure { e ->
                    // 仅回滚本项，不动其余仍在排队/刚切过的插件
                    val freshInv = live.fetchPluginInventory()
                    if (freshInv != null) {
                        pluginInventory = mergeInventoryPreservingSyncing(freshInv)
                    } else {
                        pluginInventory = pluginInventory?.let { prev ->
                            prev.copy(
                                entries = prev.entries.map { if (it.entryId == entryId || it.moduleName == moduleName) it.copy(enabled = !enabled) else it },
                                agentPresets = prev.agentPresets.map { grp ->
                                    grp.copy(rows = grp.rows.map { if (it.entryId == entryId || it.moduleName == moduleName) it.copy(enabled = !enabled) else it })
                                },
                            )
                        }
                    }
                    actionMessage = "切换插件状态失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    /** 启停用插件包（官方实验扩展包或用户已安装第三方插件包，方案二 syncingKeys 保护 + 方案三 FIFO 串行队列）。 */
    fun toggleUserPlugin(pluginId: String, enabled: Boolean) {
        val live = activeLive ?: return
        val mySeq = pluginToggleSeq.incrementAndGet()
        syncingUserPlugins[pluginId] = mySeq to enabled
        val target = officialBundles.firstOrNull { it.id == pluginId }
            ?: userPlugins.firstOrNull { it.id == pluginId }
        val displayTitle = target?.name?.ifBlank { pluginId } ?: pluginId
        userPlugins = userPlugins.map { if (it.id == pluginId) it.copy(enabled = enabled) else it }
        officialBundles = officialBundles.map { if (it.id == pluginId) it.copy(enabled = enabled) else it }

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (enabled) {
                val runtime = ensureLocalPluginManagerRuntime()
                if (runtime.isFailure) {
                    syncingUserPlugins.compute(pluginId) { _, cur ->
                        if (cur != null && cur.first <= mySeq) null else cur
                    }
                    userPlugins = userPlugins.map { if (it.id == pluginId) it.copy(enabled = false) else it }
                    officialBundles = officialBundles.map { if (it.id == pluginId) it.copy(enabled = false) else it }
                    actionMessage = "准备本机 DSH 插件运行时失败：${runtime.exceptionOrNull()?.message ?: "未知错误"}"
                    actionUndo = null
                    return@launch
                }
            }
            pluginToggleMutex.withLock {
                val res = live.setUserPluginEnabled(
                    pluginId = pluginId,
                    enabled = enabled,
                    availability = target?.availability ?: "profile",
                    installTargetSpec = target?.installTargetSpec,
                )
                syncingUserPlugins.compute(pluginId) { _, cur ->
                    if (cur != null && cur.first <= mySeq) null else cur
                }
                res.onSuccess {
                    val refreshed = live.fetchPluginBundles()
                    if (refreshed != null) {
                        if (refreshed.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                            officialBundles = mergeUserPluginsPreservingSyncing(refreshed.officialBundles)
                        }
                        userPlugins = mergeUserPluginsPreservingSyncing(refreshed.userPlugins)
                    }
                    if (syncingUserPlugins.isEmpty() && syncingInventoryPlugins.isEmpty()) {
                        refreshDshSettings(announceChange = false)
                    }
                    actionMessage = if (enabled) "已启用插件 $displayTitle" else "已停用插件 $displayTitle"
                    actionUndo = null
                }.onFailure { e ->
                    val refreshed = live.fetchPluginBundles()
                    if (refreshed != null) {
                        officialBundles = mergeUserPluginsPreservingSyncing(refreshed.officialBundles)
                        userPlugins = mergeUserPluginsPreservingSyncing(refreshed.userPlugins)
                    } else {
                        userPlugins = userPlugins.map { if (it.id == pluginId) it.copy(enabled = !enabled) else it }
                        officialBundles = officialBundles.map { if (it.id == pluginId) it.copy(enabled = !enabled) else it }
                    }
                    actionMessage = "切换插件状态失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    /** 下载并安装第三方插件（支持可选的指定源仓库，兼容 SSH 与 Gateway 直连）。 */
    fun installUserPlugin(packageSpec: String, preferredRegistry: String? = null) {
        val live = activeLive ?: return
        val spec = packageSpec.trim()
        if (spec.isBlank() || userPluginsBusy) return
        userPluginsBusy = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val runtime = ensureLocalPluginManagerRuntime()
            if (runtime.isFailure) {
                actionMessage = "准备本机 DSH 插件运行时失败：${runtime.exceptionOrNull()?.message ?: "未知错误"}"
                actionUndo = null
                userPluginsBusy = false
                return@launch
            }
            live.installUserPlugin(spec, preferredRegistry = preferredRegistry).onSuccess {
                val refreshed = live.fetchPluginBundles()
                if (refreshed != null) {
                    if (refreshed.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                        officialBundles = refreshed.officialBundles
                    }
                    userPlugins = refreshed.userPlugins
                }
                if (marketPlugins.isNotEmpty()) {
                    marketPlugins = live.fetchAvailablePlugins("")
                }
                refreshDshSettings(announceChange = false)
                actionMessage = "插件 $spec 已下载并安装"
                actionUndo = null
            }.onFailure { e ->
                actionMessage = "下载安装插件失败：${e.message ?: "未知错误"}"
                actionUndo = null
            }
            userPluginsBusy = false
        }
    }

    /**
     * 检查并更新一个已安装的第三方插件到 npm 最新版。
     * 本机托管 DSH 先确保 pnpm 可用；成功后刷新插件清单，BOT 插件还会立刻刷新 BOT 状态。
     */
    fun updateUserPlugin(pluginId: String) {
        val live = activeLive ?: return
        val id = pluginId.trim()
        if (id.isBlank() || userPluginsBusy) return
        userPluginsBusy = true
        actionMessage = "正在检查插件 $id 的最新版本…"
        actionUndo = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val runtime = ensureLocalPluginManagerRuntime()
            if (runtime.isFailure) {
                actionMessage = "准备本机 DSH 插件运行时失败：${runtime.exceptionOrNull()?.message ?: "未知错误"}"
                userPluginsBusy = false
                return@launch
            }
            live.updateUserPlugin(id).onSuccess { info ->
                val refreshed = live.fetchPluginBundles()
                if (refreshed != null) {
                    if (refreshed.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                        officialBundles = refreshed.officialBundles
                    }
                    userPlugins = refreshed.userPlugins
                }
                if (marketPlugins.isNotEmpty()) {
                    marketPlugins = live.fetchAvailablePlugins("")
                }
                refreshDshSettings(announceChange = false)
                actionMessage = if (info.alreadyLatest) {
                    "插件 $id 已是最新版本${info.latestVersion?.takeIf { it.isNotBlank() }?.let { " v$it" }.orEmpty()}"
                } else {
                    "插件 $id 已更新到 v${info.latestVersion.orEmpty()}"
                }
                actionUndo = null
                if (id == BotModeModels.PLUGIN_PACKAGE) {
                    botModeError = null
                    refreshBotMode()
                }
            }.onFailure { e ->
                actionMessage = "更新插件失败：${e.message ?: "未知错误"}"
                actionUndo = null
            }
            userPluginsBusy = false
        }
    }

    /** 删除（卸载）已安装的第三方插件。 */
    fun uninstallUserPlugin(pluginId: String) {
        val live = activeLive ?: return
        if (userPluginsBusy) return
        userPluginsBusy = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.uninstallUserPlugin(pluginId).onSuccess {
                val refreshed = live.fetchPluginBundles()
                if (refreshed != null) {
                    if (refreshed.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                        officialBundles = refreshed.officialBundles
                    }
                    userPlugins = refreshed.userPlugins
                }
                if (marketPlugins.isNotEmpty()) {
                    marketPlugins = live.fetchAvailablePlugins("")
                }
                refreshDshSettings(announceChange = false)
                actionMessage = "插件 $pluginId 已删除"
                actionUndo = null
            }.onFailure { e ->
                actionMessage = "删除插件失败：${e.message ?: "未知错误"}"
                actionUndo = null
            }
            userPluginsBusy = false
        }
    }

    /** 搜索或拉取可下载的插件市场列表。 */
    fun searchMarketPlugins(query: String = "") {
        val live = activeLive ?: return
        marketPluginsLoading = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                marketPlugins = live.fetchAvailablePlugins(query)
            } finally {
                marketPluginsLoading = false
            }
        }
    }

    /** 用户已看到“别处已更新”提示：清横幅，下次事件再亮。 */
    fun clearSettingsChangeNotice() {
        settingsChangedElsewhere = false
    }

    /** 通用一次性提示（toast），复用 GatewayApp 的 actionMessage 通道。 */
    fun toast(text: String) {
        actionMessage = text
        actionUndo = null
    }

    fun openDshSettingsDocument() {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = live.openDshSettingsDocument()
            actionMessage = if (ok) "已在宿主机打开设置文档" else "打开设置文档失败（宿主机没有可用编辑器？）"
            actionUndo = null
        }
    }

    override fun onCleared() {
        stopSettingsSync()
        runCatching {
            val cb = networkCallback
            if (cb != null) connectivityManager?.unregisterNetworkCallback(cb)
        }
        networkCallback = null
        connectivityManager = null
        notificationCollectJob?.cancel()
        sessionTrackJob?.cancel()
        connectionStateJob?.cancel()
        appUpdateCheckJob?.cancel()
        appUpdateDownloadJob?.cancel()
        appUpdatePeriodicJob?.cancel()
        manualReconnectBannerJob?.cancel()
        manualReconnectBannerJob = null
        islandCollectJob?.cancel()
        // 退出 App：保留岛（前台服务常驻），仅停止内存收集
        islandPublisher?.detach()
        islandPublisher = null
        DshKeepAliveService.stop(getApplication())
        // 仅当用户手动开启「本机 DSH 省电模式」时，退出 App 同步停止本机 DSH；
        // 默认关闭，平时退出或划掉 App 保持本机 DSH 在后台持续运行。
        if (LocalDshPrefs.shouldStopOnAppExit(LocalDshPrefs.isPowerSaveEnabled(getApplication()))) {
            LocalDshRuntime.stopNow(getApplication())
        }
        closeHostScreenWs()
        super.onCleared()
    }

    /** 正在切换到的会话 id：点下行立刻高亮+转圈（先反馈），切完/失败后清掉 */
    var switchingSessionId by mutableStateOf<String?>(null)
        private set

    private data class PendingNewSessionRequest(
        val cwd: String?,
        val workspaceId: String?,
        val agentPreset: String?,
    )

    /**
     * 加载完成前用户点下的页面意图。连接流程必须先消费它们，自动恢复旧会话要让位于用户操作。
     * [sessionNavigationGeneration] 每次用户切/新建会话或切换模式自增，用于让正在进行的自动恢复失效。
     */
    private var pendingNewSessionRequest: PendingNewSessionRequest? = null
    private var pendingHistoricalSessionId: String? = null
    private var sessionNavigationGeneration = 0L
    /** 加载期间点了发送：先留在本地，等首个目标会话真正打开后再派发，不重启连接也不吞输入。 */
    private var queuedComposerInput: String? = null

    fun hasQueuedComposerInput(): Boolean = queuedComposerInput != null

    fun queueComposerInputForAfterLoad(rawText: String): Boolean {
        if (activeLive != null) return false
        if (rawText.trim().isEmpty() && stagedAttachments.isEmpty()) return false
        queuedComposerInput = rawText
        return true
    }

    private fun flushQueuedComposerInput() {
        val text = queuedComposerInput ?: return
        val live = activeLive ?: return
        if (switchingSessionId != null) return
        val ready = if (selectedMode == ChatMode.BOT) {
            val bot = activeBot() ?: return
            live.sessionId.isNotBlank() && live.sessionId == bot.sessionId
        } else {
            live.sessionId.isNotBlank()
        }
        if (!ready) return
        queuedComposerInput = null
        // `/model` 这类纯客户端弹窗指令没有可用的 UI 回调，不直接派发；回填到输入框让用户确认，
        // 避免加载期点发送后指令被静默吞掉。
        if (text.trim().startsWith("/") &&
            SlashDispatch.classify(text.trim(), live.commandNames(), live.skillNames()).route == SlashRoute.LOCAL_UI
        ) {
            _composerDraft.value = text.trim()
            return
        }
        val sent = if (selectedMode == ChatMode.BOT) {
            sendBotMessage(text, {}, {}, {}, {}, modeOverride = null)
        } else {
            sendComposerInput(text, {}, {}, {}, {}, modeOverride = null)
        }
        if (!sent) queuedComposerInput = text
    }

    fun openHistorical(sessionId: String) {
        sessionNavigationGeneration++
        val live = activeLive
        if (live == null) {
            // 冷启动/重连中仍可先记下用户要打开的会话，连上后直接打开，不吃回自动恢复结果。
            pendingHistoricalSessionId = sessionId
            pendingNewSessionRequest = null
            return
        }
        pendingHistoricalSessionId = null
        pendingNewSessionRequest = null
        showPicker = false
        // 已在当前会话且内容非空：无需重置重建，仅后台静默确保链路健康
        if (sessionId == live.sessionId && live.itemsFlow.value.isNotEmpty() && switchingSessionId == null) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { live.resumeHealthy() }
            }
            return
        }
        val hasCached = live.hasCachedSession(sessionId)
        clearPendingAttachments()
        if (!hasCached) {
            switchingSessionId = sessionId
        }
        val loadingToken = if (!hasCached) beginPendingAction("正在加载会话…") else null
        switchJob?.cancel()
        val gen = ++switchGeneration
        switchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            connectingStatus = null
            try {
                val ok = withTimeoutOrNull(60_000) {
                    live.openSession(
                        sid = sessionId,
                        onLocalReady = {
                            if (gen == switchGeneration) {
                                switchingSessionId = null
                                connectingStatus = null
                                loadingToken?.let(::endPendingAction)
                            }
                        },
                    )
                } ?: false
                if (gen != switchGeneration) return@launch
                connectingStatus = null
                switchingSessionId = null
                if (!ok && !hasCached) {
                    actionMessage = "加载会话失败：${live.status.value}（可点左侧会话重试）"
                    actionUndo = null
                } else {
                    prefs.edit().putString("lastSessionId_${live.entryId}", sessionId).apply()
                    refreshPermission()
                    flushQueuedComposerInput()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == switchGeneration) {
                    android.util.Log.e("DshVM", "openHistorical failed", e)
                    if (!hasCached) {
                        actionMessage = "加载会话失败：${e.message ?: e.javaClass.simpleName}"
                        actionUndo = null
                    }
                }
            } finally {
                loadingToken?.let(::endPendingAction)
                // 只有当前这一代切换才清状态（被取代的旧任务不动，避免抹掉新切换的提示）
                if (gen == switchGeneration) {
                    switchingSessionId = null
                    connectingStatus = null
                }
            }
        }
    }

    var hostDirectoryListing by mutableStateOf<LiveSession.HostDirectoryListing?>(null)
        private set
    var hostDirectoryLoading by mutableStateOf(false)
        private set
    var hostDirectoryError by mutableStateOf<String?>(null)
        private set

    /** 浏览电脑宿主机的目录列表（`directoryPicker/list`）。 */
    fun loadHostDirectories(path: String? = null) {
        val live = activeLive ?: run {
            hostDirectoryError = "未连接网关"
            return
        }
        hostDirectoryLoading = true
        hostDirectoryError = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.listHostDirectories(path).onSuccess { listing ->
                hostDirectoryListing = listing
                hostDirectoryError = null
            }.onFailure { e ->
                hostDirectoryError = e.message ?: "读取电脑目录失败"
            }
            hostDirectoryLoading = false
        }
    }

    /** 在电脑宿主机当前浏览目录下创建新文件夹并自动进入该目录。 */
    fun createHostDirectoryAndEnter(parentPath: String, folderName: String, onCreatedPath: ((String) -> Unit)? = null) {
        val live = activeLive ?: return
        val name = folderName.trim()
        if (name.isEmpty()) return
        hostDirectoryLoading = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            live.createHostDirectory(parentPath, name).onSuccess { createdPath ->
                live.listHostDirectories(createdPath).onSuccess { listing ->
                    hostDirectoryListing = listing
                }
                hostDirectoryError = null
                onCreatedPath?.invoke(createdPath)
            }.onFailure { e ->
                hostDirectoryError = e.message ?: "创建文件夹失败"
                actionMessage = "新建文件夹失败：${e.message}"
                actionUndo = null
            }
            hostDirectoryLoading = false
        }
    }

    /** 添加宿主机工作区（`workspace/create`）。 */
    fun createWorkspace(path: String, onDone: ((LiveSession.WorkspaceFolder?) -> Unit)? = null) {
        val live = activeLive ?: return
        val clean = path.trim()
        if (clean.isBlank()) return
        val token = beginPendingAction("正在添加工作区…")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                live.createWorkspace(clean).onSuccess { folder ->
                    actionMessage = "已添加工作区：${folder?.title ?: clean.substringAfterLast('/')}"
                    actionUndo = null
                    onDone?.invoke(folder)
                }.onFailure { e ->
                    actionMessage = "添加工作区失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 修改工作区名称（`workspace/rename`）。 */
    fun renameWorkspace(workspaceId: String, title: String) {
        val live = activeLive ?: return
        val clean = title.trim()
        if (clean.isBlank()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.renameWorkspace(workspaceId, clean), "工作区已重命名")
        }
    }

    /** 删除工作区入口（`workspace/delete`）。 */
    fun deleteWorkspace(workspaceId: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            report(live.deleteWorkspace(workspaceId), "已移除工作区")
        }
    }

    /** 一键归档工作区内所有活跃会话。 */
    fun archiveWorkspaceSessions(sessionIds: List<String>, workspaceTitle: String) {
        val live = activeLive ?: return
        if (sessionIds.isEmpty()) {
            actionMessage = "该工作区暂无可归档会话"
            actionUndo = null
            return
        }
        val wasCurrentArchived = live.sessionId in sessionIds
        val token = beginPendingAction("正在归档「$workspaceTitle」会话…")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val res = live.archiveWorkspaceSessions(sessionIds, stopActivity = false)
                when (res) {
                    is LiveSession.ActionResult.Ok -> {
                        if (wasCurrentArchived && live.sessionId in live.workspaceState.value.archivedIds) {
                            withContext(Dispatchers.Main) { switchAwayFromArchivedSession(live, live.sessionId) }
                        }
                        actionMessage = res.value?.takeIf { it.isNotBlank() } ?: "已一键归档「$workspaceTitle」会话"
                        actionUndo = null
                    }
                    is LiveSession.ActionResult.Active -> {
                        // 工作区有运行中会话：询问用户确认停止并归档
                        archiveConfirm = res.info.copy(title = "$workspaceTitle（含运行中任务）")
                    }
                    is LiveSession.ActionResult.Fail -> {
                        actionMessage = "归档失败：${res.message}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 切换当前（或空白新）会话工作区路径。 */
    fun selectNewSessionWorkspace(cwd: String) {
        val live = activeLive ?: return
        val target = cwd.trim()
        if (target.isBlank()) return
        switchJob?.cancel()
        val gen = ++switchGeneration
        val token = beginPendingAction("正在切换工作区…")
        switchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                // 同时注册工作区分组（若已存在服务端会幂等返回）并用新 cwd 建空白会话。
                // 关键：必须拿到 workspaceId 传给 session/create，服务端才会 attachSession 让会话真正归入该分组；
                // 只传 cwd 会让会话落在 Ungrouped（手机端此前靠本地 cwd 兜底显示，制造假象）。
                val folder = runCatching { live.createWorkspace(target).getOrNull() }.getOrNull()
                val resolvedWorkspaceId = folder?.workspaceId?.takeIf { it.isNotBlank() }
                    ?: live.workspaceState.value.workspaces
                        .firstOrNull { it.path.trimEnd('/') == target.trimEnd('/') }
                        ?.workspaceId
                val activePreset = live.agentPresetFlow.value ?: uiPrefs.defaultPreset
                val ok = live.openSession(null, cwd = target, workspaceId = resolvedWorkspaceId, agentPreset = activePreset)
                if (gen != switchGeneration) return@launch
                if (ok && live.sessionId.isNotBlank()) {
                    prefs.edit().putString("lastSessionId_${live.entryId}", live.sessionId).apply()
                    refreshPermission()
                } else if (!ok) {
                    actionMessage = "切换工作区失败：${live.status.value}"
                    actionUndo = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == switchGeneration) {
                    actionMessage = "切换工作区失败：${e.message ?: e.javaClass.simpleName}"
                    actionUndo = null
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /**
     * 切换工作模式（Agent 预设），完全对齐网关语义：
     *
     * 1. 先把 `agent-preset-registry.selectedDefault` 写回网关 —— 新任务默认预设，与桌面端设置同源；
     * 2. 当前打开的会话还没开始第一轮（blank）时，直调 `agentPresets/select`，原地换组合，不打断工作区；
     * 3. 会话已经跑过一轮（网关会回 `agent-preset/locked`）或当前没有会话时，用该预设新建会话，
     *    并沿用当前会话所属工作区，避免会话掉进「未分组」；
     * 4. 成功/失败都给用户明确反馈，成功后刷新预设目录（`isDefault` 徽标与胶囊文案一起更新）。
     */
    fun selectNewSessionPreset(presetId: String) {
        val live = activeLive ?: run {
            actionMessage = "未连接网关，无法切换模式"
            actionUndo = null
            return
        }
        val target = presetId.trim()
        if (target.isBlank()) return
        val preset = agentPresets.firstOrNull { it.id == target }
        val presetName = preset?.name?.takeIf { it.isNotBlank() } ?: target
        if (preset != null && preset.broken.isNotBlank()) {
            actionMessage = "「$presetName」不可用：${preset.broken}"
            actionUndo = null
            return
        }
        if (presetSwitchingId != null) return
        presetSwitchingId = target
        val token = beginPendingAction("正在切换模式「$presetName」…")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                // ① 网关侧默认预设：失败不致命（后续新建会话仍会显式带 preset）
                mutateDshSetting(
                    "agent-preset-registry",
                    listOf("selectedDefault"),
                    kotlinx.serialization.json.JsonPrimitive(target),
                )

                val sid = live.sessionId
                val summary = live.sessionsFlow.value.firstOrNull { it.sessionId == sid }
                val isBlank = sid.isNotBlank() &&
                    (summary?.blank ?: live.itemsFlow.value.isEmpty())

                var applied = false
                var reason = ""
                if (isBlank) {
                    val res = live.selectAgentPreset(target, sid)
                    applied = res.isSuccess
                    if (!applied) reason = res.exceptionOrNull()?.message.orEmpty()
                }

                if (!applied) {
                    // 已开始的会话：select 会被网关拒绝（agent-preset/locked），按官方语义改为新任务
                    val state = live.workspaceState.value
                    val workspace = state.workspaces.firstOrNull { sid.isNotBlank() && it.sessionIds.contains(sid) }
                        ?: state.workspaces.firstOrNull {
                            live.sessionCwd.isNotBlank() && it.path.trimEnd('/') == live.sessionCwd.trimEnd('/')
                        }
                    val cwd = workspace?.path ?: live.sessionCwd.takeIf { it.isNotBlank() }
                    val ok = withTimeoutOrNull(45_000) {
                        live.openSession(
                            sid = null,
                            cwd = cwd,
                            workspaceId = workspace?.workspaceId,
                            agentPreset = target,
                        )
                    } ?: false
                    applied = ok && live.sessionId.isNotBlank()
                    if (applied) {
                        prefs.edit().putString("lastSessionId_${live.entryId}", live.sessionId).apply()
                    } else {
                        reason = reason.ifBlank { live.status.value }
                    }
                }

                if (applied) {
                    refreshPermission()
                    actionMessage = "已切换为「$presetName」"
                    actionUndo = null
                } else {
                    actionMessage = "切换「$presetName」失败：${reason.ifBlank { "网关未接受该预设" }}"
                    actionUndo = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                actionMessage = "切换「$presetName」失败：${e.message ?: e.javaClass.simpleName}"
                actionUndo = null
            } finally {
                presetSwitchingId = null
                endPendingAction(token)
                refreshAgentPresets()
            }
        }
    }

    /**
     * 新建会话并进入聊天：绑定到当前会话所属的工作区。
     * 与桌面端「新建会话」胶囊一致——当前打开的是 Quay 工作区的会话，
     * 点新建就落回 Quay；当前会话不在任何工作区时维持原行为（服务端默认目录）。
     */
    fun startNewSession() {
        val currentLive = activeLive
        if (currentLive == null) {
            startNewSessionWithOptions(cwd = null, agentPreset = null)
            return
        }
        val state = currentLive.workspaceState.value
        val currentSid = currentLive.sessionId
        val currentCwd = currentLive.sessionCwd.trimEnd('/')
        // 优先按当前 Session 归属查工作区（对应桌面端 currentWorkspaceId）；
        // 归属尚未随 workspace/follow 同步到位时，用当前会话 cwd 兜底匹配工作区 path。
        val currentWorkspace = state.workspaces.firstOrNull { wid ->
            currentSid.isNotBlank() && wid.sessionIds.contains(currentSid)
        } ?: state.workspaces.firstOrNull { wid ->
            currentCwd.isNotBlank() && wid.path.trimEnd('/') == currentCwd
        } ?: state.workspaces.firstOrNull { wid ->
            wid.title == "default-workspace"
        } ?: state.workspaces.firstOrNull()
        startNewSessionWithOptions(
            cwd = currentWorkspace?.path,
            workspaceId = currentWorkspace?.workspaceId,
            agentPreset = null,
        )
    }

    /** 新建会话并进入聊天（可选指定工作区目录/工作区 id 与预设，默认沿用已选预设）。 */
    fun startNewSessionWithOptions(cwd: String? = null, workspaceId: String? = null, agentPreset: String? = null) {
        sessionNavigationGeneration++
        pendingHistoricalSessionId = null
        val live = activeLive
        if (live == null) {
            // 加载中点击新建：记录意图，连上后优先建新会话，不再自动打开上次会话。
            pendingNewSessionRequest = PendingNewSessionRequest(cwd, workspaceId, agentPreset)
            return
        }
        pendingNewSessionRequest = null
        showPicker = false
        clearPendingAttachments()
        switchJob?.cancel()
        val gen = ++switchGeneration
        val token = beginPendingAction("正在新建会话…")
        // 本地先行清空旧聊天画面：点击「新建会话」0ms 进入空白态，再同步远端 session/create + follow
        live.resetToEmptySession()
        switchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            connectingStatus = null
            try {
                val resolvedPreset = agentPreset ?: uiPrefs.defaultPreset.takeIf { it.isNotBlank() }
                // 校验 workspaceId 是否真实存在于 Host 工作区注册表：
                // 避免把未分组伪文件夹的路径当成 workspaceId 发给服务端导致 session/create 报错。
                val cleanWid = workspaceId?.trim()?.takeIf { it.isNotBlank() }
                val cleanCwd = cwd?.trim()?.takeIf { it.isNotBlank() }
                val knownWorkspaces = live.workspaceState.value.workspaces
                var effectiveWorkspaceId: String? = cleanWid?.takeIf { id ->
                    knownWorkspaces.any { it.workspaceId == id }
                }
                if (effectiveWorkspaceId == null && cleanCwd != null) {
                    val byPath = knownWorkspaces.firstOrNull { it.path.trimEnd('/') == cleanCwd.trimEnd('/') }
                    effectiveWorkspaceId = byPath?.workspaceId
                        ?: runCatching { live.createWorkspace(cleanCwd).getOrNull()?.workspaceId }.getOrNull()
                }
                val ok = withTimeoutOrNull(45_000) {
                    live.openSession(
                        sid = null,
                        cwd = cleanCwd,
                        workspaceId = effectiveWorkspaceId,
                        agentPreset = resolvedPreset,
                        onLocalReady = {
                            if (gen == switchGeneration) endPendingAction(token)
                        },
                    )
                } ?: false
                if (gen != switchGeneration) return@launch
                if (!ok) {
                    actionMessage = "新建会话失败：${live.status.value}"
                    actionUndo = null
                } else if (live.sessionId.isNotBlank()) {
                    prefs.edit().putString("lastSessionId_${live.entryId}", live.sessionId).apply()
                    refreshPermission()
                    flushQueuedComposerInput()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == switchGeneration) {
                    android.util.Log.e("DshVM", "startNewSession failed", e)
                    actionMessage = "新建会话失败：${e.message ?: e.javaClass.simpleName}"
                    actionUndo = null
                }
            } finally {
                endPendingAction(token)
                if (gen == switchGeneration) {
                    switchingSessionId = null
                    connectingStatus = null
                }
            }
        }
    }

    // ---- 输入栏附件暂存与斜杠命令调度 ----

    private data class StagedAttachment(
        val ui: PendingComposerAttachment,
        val image: LiveSession.OutImage? = null,
        val file: LiveSession.OutFile? = null,
        val rawBytes: ByteArray? = null,
    )

    private val stagedAttachments = mutableListOf<StagedAttachment>()
    var pendingAttachments by mutableStateOf<List<PendingComposerAttachment>>(emptyList())
        private set

    private fun publishAttachments() {
        pendingAttachments = stagedAttachments.map { it.ui }
    }

    fun clearPendingAttachments() {
        stagedAttachments.clear()
        publishAttachments()
    }

    fun createCameraOutputUri(): Uri {
        val ctx = getApplication<Application>()
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "shot_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    }

    fun addImageFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = readCompressedImage(uri) ?: return@launch
            withContext(Dispatchers.Main) {
                val id = "img-${UUID.randomUUID()}"
                val ui = PendingComposerAttachment(
                    id = id,
                    isImage = true,
                    name = loaded.name ?: "图片.jpg",
                    mediaType = loaded.mediaType,
                    sizeBytes = loaded.bytes.size.toLong(),
                    previewBytes = loaded.bytes,
                    status = AttachmentUploadStatus.READY,
                )
                stagedAttachments.add(StagedAttachment(ui = ui, image = loaded))
                publishAttachments()
            }
        }
    }

    fun addFileFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            if (mime.startsWith("image/")) {
                val loaded = readCompressedImage(uri) ?: return@launch
                withContext(Dispatchers.Main) {
                    val id = "img-${UUID.randomUUID()}"
                    val ui = PendingComposerAttachment(
                        id = id,
                        isImage = true,
                        name = loaded.name ?: "图片.jpg",
                        mediaType = loaded.mediaType,
                        sizeBytes = loaded.bytes.size.toLong(),
                        previewBytes = loaded.bytes,
                        status = AttachmentUploadStatus.READY,
                    )
                    stagedAttachments.add(StagedAttachment(ui = ui, image = loaded))
                    publishAttachments()
                }
                return@launch
            }
            val raw = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (raw == null || raw.isEmpty()) {
                withContext(Dispatchers.Main) {
                    actionMessage = "读取文件失败或文件为空"
                    actionUndo = null
                }
                return@launch
            }
            val displayName = resolveDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
            val id = "file-${UUID.randomUUID()}"
            withContext(Dispatchers.Main) {
                stagedAttachments.add(
                    StagedAttachment(
                        ui = PendingComposerAttachment(
                            id = id,
                            isImage = false,
                            name = displayName,
                            mediaType = mime,
                            sizeBytes = raw.size.toLong(),
                            status = AttachmentUploadStatus.UPLOADING,
                        ),
                        rawBytes = raw,
                    ),
                )
                publishAttachments()
            }
            uploadStagedFile(id, displayName, raw)
        }
    }

    fun retryPendingAttachment(id: String) {
        val entry = stagedAttachments.firstOrNull { it.ui.id == id } ?: return
        val raw = entry.rawBytes ?: return
        val idx = stagedAttachments.indexOfFirst { it.ui.id == id }
        if (idx < 0) return
        stagedAttachments[idx] = entry.copy(
            ui = entry.ui.copy(status = AttachmentUploadStatus.UPLOADING, errorMessage = null),
        )
        publishAttachments()
        viewModelScope.launch(Dispatchers.IO) {
            uploadStagedFile(id, entry.ui.name, raw)
        }
    }

    fun removePendingAttachment(id: String) {
        if (stagedAttachments.removeAll { it.ui.id == id }) {
            publishAttachments()
        }
    }

    /**
     * 附件预览里的「用其他应用打开」：把本地暂存字节写进 cache/preview 的临时文件，
     * 经 FileProvider 交给系统已安装应用（doc/pdf/zip 这类没有内建渲染器，只能外部打开）。
     */
    fun openPendingAttachmentExternally(id: String) {
        val entry = stagedAttachments.firstOrNull { it.ui.id == id } ?: return
        val bytes = entry.rawBytes ?: entry.image?.bytes
        if (bytes == null || bytes.isEmpty()) {
            actionMessage = "附件内容尚未就绪，请稍后重试"
            actionUndo = null
            return
        }
        val ctx = getApplication<Application>()
        val name = entry.ui.name.ifBlank { if (entry.ui.isImage) "image.jpg" else "attachment.bin" }
        val mime = entry.ui.mediaType.ifBlank {
            if (entry.ui.isImage) "image/jpeg" else "application/octet-stream"
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(ctx.cacheDir, "preview").apply { mkdirs() }
                val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
                    .ifBlank { "attachment_${System.currentTimeMillis()}" }
                val target = File(dir, safe)
                target.writeBytes(bytes)
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", target)
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(view, "打开附件").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(chooser)
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    actionMessage = "无法打开附件：${err.message ?: err.javaClass.simpleName}"
                    actionUndo = null
                }
            }
        }
    }

    private suspend fun uploadStagedFile(id: String, name: String, raw: ByteArray) {
        val live = activeLive
        if (live == null) {
            withContext(Dispatchers.Main) {
                val idx = stagedAttachments.indexOfFirst { it.ui.id == id }
                if (idx >= 0) {
                    val cur = stagedAttachments[idx]
                    stagedAttachments[idx] = cur.copy(
                        ui = cur.ui.copy(status = AttachmentUploadStatus.ERROR, errorMessage = "网关未连接"),
                    )
                    publishAttachments()
                }
            }
            return
        }
        val res = live.uploadFile(name, raw)
        withContext(Dispatchers.Main) {
            val idx = stagedAttachments.indexOfFirst { it.ui.id == id }
            if (idx < 0) return@withContext
            val cur = stagedAttachments[idx]
            res.onSuccess { out ->
                stagedAttachments[idx] = cur.copy(
                    ui = cur.ui.copy(status = AttachmentUploadStatus.READY, errorMessage = null),
                    file = out,
                )
            }.onFailure { err ->
                stagedAttachments[idx] = cur.copy(
                    ui = cur.ui.copy(status = AttachmentUploadStatus.ERROR, errorMessage = err.message ?: "上传失败"),
                )
            }
            publishAttachments()
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)?.takeIf { it.isNotBlank() }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun readCompressedImage(uri: Uri): LiveSession.OutImage? {
        val ctx = getApplication<Application>()
        return runCatching {
            val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
            val raw = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
            if (raw.isEmpty()) return null
            val name = resolveDisplayName(uri)
            val compressed = runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                var sample = 1
                val maxSide = maxOf(opts.outWidth, opts.outHeight)
                while (maxSide / sample > 1568) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts)
                if (bmp == null) raw else {
                    val out = java.io.ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                    bmp.recycle()
                    out.toByteArray()
                }
            }.getOrDefault(raw)
            val finalMime = if (compressed === raw) {
                when (mime.lowercase()) {
                    "image/png", "image/jpeg", "image/webp", "image/gif" -> mime.lowercase()
                    else -> "image/jpeg"
                }
            } else "image/jpeg"
            LiveSession.OutImage(finalMime, name, compressed)
        }.getOrNull()
    }

    /**
     * 执行服务端斜杠指令（浮层点击「无需参数」的条目、内置快捷入口都走这里）。
     * 失败时若报错像是「缺参数 / 用法」，把 `/名称 ` 回填到输入框，用户补完参数直接回车即可，
     * 不用重新手打整行（浮层点击 → 回填 → 发送 的闭环）。
     */
    fun executeSlashCommand(line: String) {
        val live = activeLive ?: return
        val decision = SlashDispatch.classify(line, live.commandNames(), live.skillNames())
        val canonical = decision.line
        viewModelScope.launch(Dispatchers.IO) {
            live.executeCommand(canonical)
                .onSuccess { msg ->
                    actionMessage = com.dsh.remote.gateway.CommandResultText.humanizeSuccess(canonical, msg)
                    actionUndo = null
                    // /skills import、/rules … 这类会改变目录的指令执行完立刻让浮层失效
                    live.invalidateSlashCatalog()
                    runCatching { live.refreshSlashCatalog(force = true) }
                }
                .onFailure { err ->
                    val rawText = (err as? LiveSession.CommandRejected)?.text ?: err.message.orEmpty()
                    actionMessage = commandFailureMessage(err)
                    actionUndo = null
                    if (SlashDispatch.wantsArgumentCompletion(rawText)) {
                        _composerDraft.value = canonical.substringBefore(' ').trimEnd() + " "
                    }
                }
        }
    }

    /** 输入框草稿回填（指令缺参数时用）：GatewayApp 观察后写入输入框并清空。 */
    private val _composerDraft = MutableStateFlow<String?>(null)
    val composerDraft: StateFlow<String?> = _composerDraft
    fun clearComposerDraft() { _composerDraft.value = null }

    /**
     * 指令失败提示：区分「没发出去」与「服务端执行后给了失败结论」。
     * - [LiveSession.CommandRejected]：指令已送达、handler 报错 → 只展示它的结论（已知文案汉化）；
     * - 其它（RpcError / ProtocolException / 网络）：才是真正的发送失败。
     */
    private fun commandFailureMessage(err: Throwable): String = when (err) {
        is LiveSession.CommandRejected -> com.dsh.remote.gateway.CommandResultText.humanize(err.text)
        else -> "指令发送失败：${err.message ?: err.javaClass.simpleName}"
    }

    /** 打开 `/` 浮层时刷新服务端目录（命令 + 用户可调用 skills，1.2s 节流）。 */
    fun refreshSlashCatalog() {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) { runCatching { live.refreshSlashCatalog() } }
    }

    fun submitSessionFeedback(category: String, note: String) {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) {
            live.submitFeedback(category, note)
                .onSuccess {
                    actionMessage = "反馈已记录"
                    actionUndo = null
                }
                .onFailure { err ->
                    actionMessage = "反馈提交失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
        }
    }

    /** 发送复刻输入栏消息或斜杠指令（支持图片/文件附件、`/` 命令分派与本次排队/插话模式覆写）。 */
    /**
     * 失败提示要带上本次 attempt 的 requestId。
     *
     * 只有带着它，[LiveSession.notifySendFailed] 才能判断“这条其实已经落地”——
     * 否则 RPC 报错（超时 / 会话已切换）但 Host 已经收下的消息，会在真实气泡下面
     * 再挂一条「⚠ 发送失败」，用户据此重发就真的发出两条。
     */
    private fun requestIdOf(e: Throwable): String =
        (e as? LiveSession.SendAttemptFailed)?.requestId.orEmpty()

    fun sendComposerInput(
        rawText: String,
        onPickFile: () -> Unit,
        onOpenModel: () -> Unit,
        onOpenPermission: () -> Unit,
        onOpenFeedback: () -> Unit,
        modeOverride: String? = null,
    ): Boolean {
        val live = activeLive ?: return false
        val trimmed = rawText.trim()
        val images = stagedAttachments.mapNotNull { it.image }
        val files = stagedAttachments.mapNotNull { it.file }

        if (trimmed.startsWith("/")) {
            // 分派规则对齐官方两个 `/` 来源：本地弹窗 → 服务端指令 → 其余按普通消息发送
            // （含用户可调用 skill 与目录里没有的 token，见 SlashDispatch 文档）。
            val decision = SlashDispatch.classify(trimmed, live.commandNames(), live.skillNames())
            if (decision.route == SlashRoute.LOCAL_UI && !decision.hasArgs) {
                when (decision.name) {
                    "file" -> { onPickFile(); return true }
                    "model" -> { onOpenModel(); return true }
                    "permission" -> { onOpenPermission(); return true }
                    "feedback" -> { onOpenFeedback(); return true }
                }
            }
            if (decision.route == SlashRoute.LOCAL_UI) {
                // `/permission read-only` 这种带参数的本地指令直接执行，不弹窗
                clearPendingAttachments()
                viewModelScope.launch(Dispatchers.IO) {
                    live.executeCommand(decision.line, files)
                        .onSuccess { msg -> if (msg.isNotBlank()) { actionMessage = msg; actionUndo = null } }
                        .onFailure { err -> actionMessage = commandFailureMessage(err); actionUndo = null }
                }
                return true
            }
            if (decision.route == SlashRoute.COMMAND) {
                val acceptsAttachments = decision.name == "goal" || decision.name == "plan" ||
                    live.commandsFlow.value.firstOrNull { it.name == decision.name }?.supportsAttachments == true
                if ((images.isNotEmpty() || files.isNotEmpty()) && (!acceptsAttachments || images.isNotEmpty())) {
                    actionMessage = "/${decision.name} 不支持当前附件，请先移除附件"
                    actionUndo = null
                    return false
                }
                clearPendingAttachments()
                viewModelScope.launch(Dispatchers.IO) {
                    // 目录可能是空的（首次连接还没打开过浮层）：先补一次目录再重判，
                    // 避免把真指令误当消息发出去。
                    if (live.commandNames().isEmpty()) {
                        runCatching { live.refreshSlashCatalog(force = true) }
                    }
                    val fresh = SlashDispatch.classify(trimmed, live.commandNames(), live.skillNames())
                    if (fresh.route == SlashRoute.COMMAND) {
                        live.executeCommand(fresh.line, files)
                            .onSuccess { msg ->
                                if (msg.isNotBlank()) {
                                    actionMessage = com.dsh.remote.gateway.CommandResultText.humanizeSuccess(fresh.line, msg)
                                    actionUndo = null
                                }
                                live.invalidateSlashCatalog()
                            }
                            .onFailure { err ->
                                val rawText = (err as? LiveSession.CommandRejected)?.text ?: err.message.orEmpty()
                                actionMessage = commandFailureMessage(err)
                                actionUndo = null
                                if (SlashDispatch.wantsArgumentCompletion(rawText)) {
                                    _composerDraft.value = fresh.line.substringBefore(' ').trimEnd() + " "
                                }
                            }
                    } else {
                        // 补完目录发现它不是指令（skill / 普通文本）：按消息发送，而不是卡住。
                        runCatching { live.prompt(fresh.line, images, files, modeOverride = modeOverride) }
                            .onFailure { e ->
                                android.util.Log.e("DshPrompt", "prompt failed", e)
                                live.notifySendFailed(fresh.line, images, e.message ?: e.javaClass.simpleName, files, requestIdOf(e))
                            }
                    }
                }
                return true
            }
            // route == MESSAGE：skill 引用或未知 token → 作为普通消息发送（官方语义：
            // 服务端把用户消息里词边界的 `/name` 识别为 skill 手势并注入 <skill_content>）
            clearPendingAttachments()
            viewModelScope.launch(Dispatchers.IO) {
                var line = decision.line
                // 目录还没加载（首次连接、没开过浮层）：补一次再判，避免把真指令当消息发给模型
                if (live.commandNames().isEmpty() && live.skillNames().isEmpty()) {
                    runCatching { live.refreshSlashCatalog(force = true) }
                    val fresh = SlashDispatch.classify(trimmed, live.commandNames(), live.skillNames())
                    if (fresh.route == SlashRoute.COMMAND) {
                        live.executeCommand(fresh.line, files)
                            .onSuccess { msg ->
                                if (msg.isNotBlank()) {
                                    actionMessage = com.dsh.remote.gateway.CommandResultText.humanizeSuccess(fresh.line, msg)
                                    actionUndo = null
                                }
                            }
                            .onFailure { err ->
                                val rawText = (err as? LiveSession.CommandRejected)?.text ?: err.message.orEmpty()
                                actionMessage = commandFailureMessage(err)
                                actionUndo = null
                                if (SlashDispatch.wantsArgumentCompletion(rawText)) {
                                    _composerDraft.value = fresh.line.substringBefore(' ').trimEnd() + " "
                                }
                            }
                        return@launch
                    }
                    line = fresh.line
                }
                runCatching { live.prompt(line, images, files, modeOverride = modeOverride) }
                    .onFailure { e ->
                        android.util.Log.e("DshPrompt", "prompt failed", e)
                        live.notifySendFailed(line, images, e.message ?: e.javaClass.simpleName, files, requestIdOf(e))
                    }
            }
            return true
        }

        if (trimmed.isEmpty() && images.isEmpty() && files.isEmpty()) return false
        val fp = "h:${live.sessionId}:$trimmed:${images.size}:${files.size}:${modeOverride.orEmpty()}"
        if (isRapidDuplicateSend(fp)) return true
        clearPendingAttachments()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { live.prompt(trimmed, images, files, modeOverride = modeOverride) }
                .onFailure { e ->
                    android.util.Log.e("DshPrompt", "prompt failed", e)
                    live.notifySendFailed(trimmed, images, e.message ?: e.javaClass.simpleName, files, requestIdOf(e))
                }
        }
        return true
    }

    private suspend fun ensureQueueSessionReady(live: LiveSession) {
        if (selectedMode == ChatMode.BOT && activeRoom() == null) {
            val sid = activeBot()?.sessionId.orEmpty()
            if (sid.isNotBlank() && live.sessionId != sid) {
                live.openSession(sid, clearOptimistic = false)
            }
        }
    }

    fun editQueuedMessage(itemId: String, newText: String) {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) {
            ensureQueueSessionReady(live)
            live.updateQueueItem(itemId, "edit", newText)
                .onFailure { e ->
                    actionMessage = "修改排队消息失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
        }
    }

    fun removeQueuedMessage(itemId: String) {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) {
            ensureQueueSessionReady(live)
            live.updateQueueItem(itemId, "remove")
                .onFailure { e ->
                    actionMessage = "移除排队消息失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
        }
    }

    fun steerQueuedMessage(itemId: String) {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) {
            ensureQueueSessionReady(live)
            live.updateQueueItem(itemId, "steer")
                .onFailure { e ->
                    actionMessage = "立即插话失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
        }
    }

    fun steerAllQueuedMessages() {
        val live = activeLive ?: return
        viewModelScope.launch(Dispatchers.IO) {
            ensureQueueSessionReady(live)
            live.steerAllQueued()
                .onFailure { e ->
                    actionMessage = "全部插话失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
        }
    }

    fun sendPrompt(text: String, images: List<LiveSession.OutImage> = emptyList()) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { live.prompt(text, images) }
                .onFailure { e ->
                    android.util.Log.e("DshPrompt", "prompt failed", e)
                    // 发送失败 → 聊天流里可见的错误提示 + 保留原文供重发
                    live.notifySendFailed(text, images, e.message ?: e.javaClass.simpleName, requestId = requestIdOf(e))
                }
        }
    }

    fun cancelRun() {
        val live = activeLive ?: return
        val token = beginPendingAction("正在终止会话…")
        live.applyLocalCancelState()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                live.cancelOptimistic().onFailure { e ->
                    actionMessage = "终止会话失败：${e.message ?: "请检查网络连接"}"
                    actionUndo = null
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 中断运行中的外部进程：后台作业调 `job/kill`，前台正在执行的 Shell 调 `session/cancel`（带即时 stopping 反馈）。 */
    fun interruptRunningCommand(cmd: LiveSession.RunningCommandItem) {
        val live = activeLive ?: return
        if (cmd.source != "job") {
            live.markCommandStopping(cmd.id, true)
            live.applyLocalCancelState()
        }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (cmd.source == "job") {
                live.killJob(cmd.id).onSuccess {
                    actionMessage = "已请求中断：${cmd.label}"
                    actionUndo = null
                }.onFailure { e ->
                    actionMessage = "中断进程失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            } else {
                live.cancelOptimistic().onSuccess {
                    actionMessage = "已中断当前命令"
                    actionUndo = null
                }.onFailure { e ->
                    live.markCommandStopping(cmd.id, false)
                    actionMessage = "中断失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    // ---- 官方交互卡片（提问 / 计划审查 / 审批 / 行动卡） ----
    // UI 直接从 activeLive.cardsFlow 订阅：卡片投影随会话走，不另存副本。

    /** 回答一张提问卡。 */
    fun answerCard(callId: String, items: List<com.dsh.remote.gateway.DshCards.AnswerItem>) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = live.answerQuestion(callId, items)
            if (!ok) {
                actionMessage = "回答提交失败，请重试"
                actionUndo = null
            }
        }
    }

    /** 执行行动卡动作（接受 / 忽略等）。 */
    fun actOnCard(callId: String, verb: String) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = live.actOnCard(callId, verb)
            if (!ok) {
                actionMessage = "操作失败，请重试"
                actionUndo = null
            }
        }
    }

    /** 回答工具越权审批请求（允许一次 / 拒绝）。 */
    fun respondApproval(eventId: String, allow: Boolean) {
        val live = activeLive ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = live.respondApproval(eventId, allow)
            if (!ok) {
                actionMessage = "审批提交失败，请重试"
                actionUndo = null
            }
        }
    }

    fun importSshKey(name: String, pem: String): Boolean {
        return runCatching { SshKeyStore.importKey(name, pem) }.isSuccess
    }

    fun listSshKeys(): List<String> = SshKeyStore.listKeys().map { it.name }

    private fun upsert(entry: GatewayEntry) {
        val others = registry.entries.filterNot { existing ->
            existing.id == entry.id ||
                (entry.accountHostId.isNotBlank() && existing.accountHostId.equals(entry.accountHostId, ignoreCase = true)) ||
                (entry.accountHostId.isBlank() && existing.accountHostId.isBlank() && existing.name.equals(entry.name, ignoreCase = true))
        }
        registry = GatewayRegistry(others + entry)
        persist()
    }

    private fun persist() { store.save(registry) }

    // =========================================================================
    // BOT 模式（通过 DSH 网关 /botmode/api/* 转发控制、消息与虚拟屏幕）
    // =========================================================================

    // 上次退出时的模式（BOT / 标准）持久化：进程重启后直接恢复；切换主机时也沿用该模式
    var selectedMode by mutableStateOf(
        parseSavedChatMode(prefs.getString(CHAT_MODE_PREF_KEY, null))
    )
        private set
    var botModeState by mutableStateOf<BotModeModels.BotModeSnapshot?>(null)
        private set
    var botModeLoading by mutableStateOf(false)
        private set
    var botModeError by mutableStateOf<String?>(null)
        private set

    // ---- BOT 模式的本地先行意图层（LocalFirstOverlay） ----
    // BOT 状态来自 3 秒轮询快照，所有写操作（删除/停止/清空聊天/编辑/群聊/例程/审批卡片）在 RPC 确认前
    // 都由代际精确的 LocalFirstOverlay 保护：点击 0ms 生效、不因慢网超时提前过期复活，失败按代次精准回滚。
    private val botDeleteIntent = LocalFirstOverlay<String, Boolean>()
    private val botStopIntent = LocalFirstOverlay<String, Boolean>()
    private val botClearChatIntent = LocalFirstOverlay<String, Boolean>()
    private val botEditIntent = LocalFirstOverlay<String, BotModeModels.BotDraft>()
    private val roomDeleteIntent = LocalFirstOverlay<String, Boolean>()
    private val roomStatusIntent = LocalFirstOverlay<String, String>()
    private val routineDeleteIntent = LocalFirstOverlay<String, Boolean>()
    private val routineToggleIntent = LocalFirstOverlay<String, Boolean>()
    private val botApprovalDismissIntent = LocalFirstOverlay<String, Boolean>()
    private val botQuestionDismissIntent = LocalFirstOverlay<String, Boolean>()
    private val botScreenHelpDismissIntent = LocalFirstOverlay<String, Boolean>()
    /** 最近一次服务端原始快照（用于本地意图变更/回滚时 0ms 重建视图，不丢 Host 真值）。 */
    private var lastRawBotModeSnapshot: BotModeModels.BotModeSnapshot? = null
    /** 新建 BOT / 新建群聊防并发连点锁。 */
    @Volatile private var creatingBotInFlight = false
    @Volatile private var creatingRoomInFlight = false

    private fun clearAllBotLocalIntents() {
        botDeleteIntent.clearAll()
        botStopIntent.clearAll()
        botClearChatIntent.clearAll()
        botEditIntent.clearAll()
        roomDeleteIntent.clearAll()
        roomStatusIntent.clearAll()
        routineDeleteIntent.clearAll()
        routineToggleIntent.clearAll()
        botApprovalDismissIntent.clearAll()
        botQuestionDismissIntent.clearAll()
        botScreenHelpDismissIntent.clearAll()
        dismissedBotErrors.clear()
        seenBotApprovalIds.clear()
        seenBotQuestionIds.clear()
        seenBotTakeoverIds.clear()
        botPendingSeeded = false
        lastRawBotModeSnapshot = null
        creatingBotInFlight = false
        creatingRoomInFlight = false
    }

    /** 抑制窗口内的 BOT 视图：已请求删除的不出现，已请求停止/清空聊天/编辑的按本地意图渲染。 */
    private fun applyBotSuppressWindows(bots: List<BotModeModels.BotInfo>): List<BotModeModels.BotInfo> {
        val deleted = botDeleteIntent.snapshot().filterValues { it }.keys
        val stopped = botStopIntent.snapshot().filterValues { it }.keys
        val cleared = botClearChatIntent.snapshot().filterValues { it }.keys
        val edited = botEditIntent.snapshot()
        if (deleted.isEmpty() && stopped.isEmpty() && cleared.isEmpty() && edited.isEmpty()) return bots
        return filterBotSuppression(
            bots = bots,
            deletedIds = deleted,
            stoppedIds = stopped,
            clearedChatBotIds = cleared,
            editedBots = edited,
        )
    }

    /** 仅基于当前已有的服务端快照重新应用本地先行意图，0ms 更新 UI。 */
    private fun reapplyBotModeOverlay() {
        val raw = lastRawBotModeSnapshot ?: botModeState ?: return
        applyBotModeSnapshot(raw, saveRaw = false)
    }

    /** BOT 模式插件（`dsh-quay-bot`）缺失时的一键安装进度，驱动 BOT 页安装卡片。 */
    var botPluginInstall by mutableStateOf(BotModeModels.BotPluginInstall())
        private set
    var activeBotId by mutableStateOf<String?>(null)
        private set
    var activeRoomId by mutableStateOf<String?>(null)
        private set
    var openRightSidebarNonce by mutableStateOf(0)
        private set
    var pendingAutoFullscreenScreen by mutableStateOf(false)
        private set

    fun requestOpenRightSidebar(autoFullscreen: Boolean = false) {
        if (autoFullscreen) pendingAutoFullscreenScreen = true
        openRightSidebarNonce++
    }

    fun consumeAutoFullscreenScreen() {
        pendingAutoFullscreenScreen = false
    }
    var botModelCatalog by mutableStateOf<BotModeModels.BotModelCatalog?>(null)
        private set
    var botAvatarCatalog by mutableStateOf<BotModeModels.BotAvatarCatalogInfo?>(null)
        private set
    var botAvatarSyncing by mutableStateOf(false)
        private set
    var botArtifacts by mutableStateOf<List<BotModeModels.BotArtifact>>(emptyList())
        private set
    var botArtifactsLoading by mutableStateOf(false)
        private set
    var botArtifactsError by mutableStateOf<String?>(null)
        private set
    var botArtifactBusyId by mutableStateOf<String?>(null)
        private set
    var botScreenFiles by mutableStateOf<List<BotModeModels.BotScreenFile>>(emptyList())
        private set
    var botScreenActionBusy by mutableStateOf(false)
        private set
    var botScreenError by mutableStateOf<String?>(null)
        private set

    private val perBotAvatarStore by lazy {
        com.dsh.remote.ui.screens.chat.PerBotAvatarStore(getApplication())
    }
    private var botModePollJob: Job? = null
    private var botPluginProbeJob: Job? = null
    /** 切换 BOT 时等待 Host 回填 `sessionId` 的短轮询；新一次选择/已切到别的 BOT 时作废。 */
    private var botSessionWaitJob: Job? = null
    /** 空窗等待参数：16 × 400ms ≈ 6.4s，足够覆盖 Host 惰性建会话与多进程写 state 的窗口。 */
    private val BOT_SESSION_WAIT_ATTEMPTS = 16
    private val BOT_SESSION_WAIT_INTERVAL_MS = 400L
    /** 上次从 `/botmode/api/avatar` 同步形象的时间戳（ms），轮询里按分钟级节流。 */
    private var lastBotAvatarSyncAt = 0L
    private var lastHarnessSessionId: String? = null
    private var botClientCache: Pair<LiveSession, BotModeClient>? = null

    /**
     * BOT 三类待办（审批 / 提问 / 申请接管）的已通知去重集合。
     * 首次进入 BOT 模式先播种当前 id，避免把历史积压一次性全弹出来；此后只对新出现的 id 发系统通知。
     * 条目在处理掉（从 state 消失）后移除，下次再出现可再次提醒。
     */
    private val seenBotApprovalIds = ConcurrentHashMap.newKeySet<String>()
    private val seenBotQuestionIds = ConcurrentHashMap.newKeySet<String>()
    private val seenBotTakeoverIds = ConcurrentHashMap.newKeySet<String>()
    private var botPendingSeeded = false

    /** 首次进入 BOT 模式时把当前待办 id 记为已见，历史和刚处理的不再打扰。 */
    private fun seedBotPendingIds(snap: BotModeModels.BotModeSnapshot) {
        seenBotApprovalIds.clear(); seenBotApprovalIds.addAll(snap.approvals.map { it.id })
        seenBotQuestionIds.clear(); seenBotQuestionIds.addAll(snap.questions.map { it.id })
        seenBotTakeoverIds.clear()
        seenBotTakeoverIds.addAll(snap.screenHelps.filter { isTakeoverRequest(it) }.map { it.id })
        botPendingSeeded = true
    }

    /** 申请接管类求助：NEED_HUMAN（等待人工接管）/ HUMAN_TAKEOVER（已接管中）。已处理掉的其它 state 不再提醒。 */
    private fun isTakeoverRequest(help: BotModeModels.BotScreenHelp): Boolean =
        help.state == "NEED_HUMAN" || help.state == "HUMAN_TAKEOVER"

    /** BOT 待办 Seen-set 差分：返回 (新出现的 id, 已消失的 id)。 */
    private fun diffBotIds(seen: MutableSet<String>, current: List<String>): Pair<List<String>, List<String>> {
        val currentSet = current.toSet()
        val gone = seen.filter { it !in currentSet }
        gone.forEach { seen.remove(it) }
        val fresh = current.filter { seen.add(it) }
        return fresh to gone
    }

    private fun hostNameForBotNotification(): String = _lastEntry?.name.orEmpty()

    private fun postBotNotification(
        kind: NotificationEventKind,
        botId: String,
        botName: String,
        roomId: String,
        roomName: String,
        title: String,
        body: String,
        dedupKey: String,
    ) {
        val context = getApplication<Application>()
        val target = if (roomId.isNotBlank()) roomName.ifBlank { "群聊" } else botName.ifBlank { "BOT" }
        DshNotificationManager.postEvent(
            context = context,
            event = DshNotificationEvent(
                kind = kind,
                sessionId = "",
                sessionTitle = "BOT · $target",
                title = title,
                body = body.trim().take(240),
                dedupKey = dedupKey,
                entryId = "",
                hostName = hostNameForBotNotification(),
                botId = botId,
                roomId = roomId,
            ),
        )
    }

    /** 从 BOT 快照里比对出新增待办并逐条推送高优系统通知；已处理掉的待办顺带清除其通知。 */
    private fun notifyNewBotPending(snap: BotModeModels.BotModeSnapshot) {
        if (!botPendingSeeded) { seedBotPendingIds(snap); return }
        val app = getApplication<Application>()
        if (!DshNotificationManager.hasNotificationPermission(app)) return
        val prefsNow = DshNotificationManager.loadPrefs(app)
        fun clear(kind: NotificationEventKind, id: String) =
            DshNotificationManager.clearBotPendingNotification(app, kind, id)

        // 审批
        run {
            val (fresh, gone) = diffBotIds(seenBotApprovalIds, snap.approvals.map { it.id })
            val byId = snap.approvals.associateBy { it.id }
            gone.forEach { clear(NotificationEventKind.BOT_APPROVAL, it) }
            if (!prefsNow.notifyBotApproval) return@run
            fresh.forEach { id ->
                val a = byId[id] ?: return@forEach
                val where = a.roomId.ifBlank { a.botId }
                val body = buildString {
                    if (a.botName.isNotBlank()) append(a.botName)
                    if (a.toolName.isNotBlank()) append(if (isNotEmpty()) " · " else "").append(a.toolName)
                    if (a.reason.isNotBlank()) append(if (isNotEmpty()) " · " else "").append(a.reason.take(120))
                    if (isBlank()) append("BOT 请求工具审批，点击前往处理")
                }
                postBotNotification(
                    kind = NotificationEventKind.BOT_APPROVAL,
                    botId = a.botId, botName = a.botName, roomId = a.roomId,
                    roomName = "", title = "BOT 需要审批确认", body = body,
                    dedupKey = "bot:approval:$where:$id",
                )
            }
        }

        // 提问
        run {
            val (fresh, gone) = diffBotIds(seenBotQuestionIds, snap.questions.map { it.id })
            val byId = snap.questions.associateBy { it.id }
            gone.forEach { clear(NotificationEventKind.BOT_QUESTION, it) }
            if (!prefsNow.notifyBotQuestion) return@run
            fresh.forEach { id ->
                val q = byId[id] ?: return@forEach
                val firstQ = q.questions.firstOrNull()
                val question = firstQ?.question?.ifBlank { firstQ.header }.orEmpty()
                    .ifBlank { q.questions.firstOrNull()?.detail }.orEmpty()
                val body = buildString {
                    if (q.botName.isNotBlank()) append(q.botName)
                    if (question.isNotBlank()) append(if (isNotEmpty()) "：" else "").append(question.take(120))
                    if (isBlank()) append("BOT 向你提出了问题，点击前往回复")
                }
                val where = q.roomId.ifBlank { q.botId }
                postBotNotification(
                    kind = NotificationEventKind.BOT_QUESTION,
                    botId = q.botId, botName = q.botName, roomId = q.roomId,
                    roomName = "", title = "BOT 向你提问", body = body,
                    dedupKey = "bot:question:$where:$id",
                )
            }
        }

        // 申请人工接管
        run {
            val helpsNeedingHuman = snap.screenHelps.filter { isTakeoverRequest(it) }
            val (fresh, gone) = diffBotIds(seenBotTakeoverIds, helpsNeedingHuman.map { it.id })
            val byId = helpsNeedingHuman.associateBy { it.id }
            gone.forEach { clear(NotificationEventKind.BOT_TAKEOVER, it) }
            if (!prefsNow.notifyBotTakeover) return@run
            fresh.forEach { id ->
                val h = byId[id] ?: return@forEach
                val body = buildString {
                    if (h.botName.isNotBlank()) append(h.botName)
                    if (h.reason.isNotBlank()) append(if (isNotEmpty()) " · " else "").append(h.reason.take(120))
                    if (isBlank()) append("BOT 申请接管虚拟屏，点击前往处理")
                }
                val where = h.roomId.ifBlank { h.botId }
                postBotNotification(
                    kind = NotificationEventKind.BOT_TAKEOVER,
                    botId = h.botId, botName = h.botName, roomId = h.roomId,
                    roomName = "", title = "BOT 申请人工接管",
                    body = body, dedupKey = "bot:takeover:$where:$id",
                )
            }
        }
    }

    private fun botClient(): BotModeClient? {
        val live = activeLive ?: return null
        val cached = botClientCache
        if (cached != null && cached.first === live) {
            cached.second.streamUrlProvider = { id -> live.screenStreamUrl(id) }
            return cached.second
        }
        val created = BotModeClient(live.rpc)
        created.streamUrlProvider = { id -> live.screenStreamUrl(id) }
        botClientCache = live to created
        return created
    }

    private fun resetBotModeState() {
        botModePollJob?.cancel()
        botModePollJob = null
        botSessionWaitJob?.cancel()
        botSessionWaitJob = null
        botModelSyncJob?.cancel()
        botModelSyncJob = null
        botPluginProbeJob?.cancel()
        botPluginProbeJob = null
        // 注意：selectedMode 是跨主机/跨重启保留的用户页面偏好，不随单次连接关闭而重置
        botModeState = null
        botModeLoading = false
        botModeError = null
        botPluginInstall = BotModeModels.BotPluginInstall()
        activeBotId = null
        activeRoomId = null
        botModelCatalog = null
        botAvatarCatalog = null
        botSystemConfig = null
        botSystemConfigLoading = false
        botSystemConfigSaving = false
        botSystemConfigError = null
        vaultEntries = emptyList()
        vaultEntriesLoading = false
        vaultEntriesError = null
        vaultRevokingId = null
        vaultAudit = emptyMap()
        vaultAuditLoading = emptySet()
        vaultAuditError = emptyMap()
        botAvatarSyncing = false
        botArtifacts = emptyList()
        botArtifactsLoading = false
        botArtifactsError = null
        botArtifactBusyId = null
        botScreenFiles = emptyList()
        botScreenActionBusy = false
        botScreenError = null
        closeBotTerminalWs()
        lastHarnessSessionId = null
        botClientCache = null
        lastBotAvatarSyncAt = 0L
        clearAllBotLocalIntents()
    }

    fun activeBot(): BotModeModels.BotInfo? {
        if (activeRoomId != null) return null
        val bots = botModeState?.visibleBots.orEmpty()
        val id = activeBotId ?: return bots.firstOrNull()
        return bots.firstOrNull { it.id == id } ?: bots.firstOrNull()
    }

    fun activeRoom(): BotModeModels.BotRoomInfo? {
        val rid = activeRoomId ?: return null
        return botModeState?.rooms?.firstOrNull { it.id == rid }
    }

    fun setChatMode(mode: ChatMode) {
        if (selectedMode == mode) return
        // 切模式是用户更新的页面意图：正在进行的自动恢复/队列中的旧会话操作必须让位。
        sessionNavigationGeneration++
        pendingNewSessionRequest = null
        pendingHistoricalSessionId = null
        val live = activeLive
        if (mode == ChatMode.BOT) {
            if (live != null) {
                val curSid = live.sessionId
                val knownBotSids = botModeState?.bots?.map { it.sessionId }.orEmpty().toSet()
                if (curSid.isNotBlank() && curSid !in knownBotSids) {
                    lastHarnessSessionId = curSid
                }
            }
            selectedMode = ChatMode.BOT
            closeHostScreenWs()
            clearPendingAttachments()
            startBotModePolling()
            refreshBotMode(autoOpenFirstBot = true)
            refreshBotModels(force = false)
            refreshBotAvatarCatalog()
            refreshBotAvatars()
            refreshBotArtifacts()
        } else {
            selectedMode = ChatMode.HARNESS
            botModePollJob?.cancel()
            botModePollJob = null
            botScreenError = null
            clearPendingAttachments()
            val restoreSid = lastHarnessSessionId?.takeIf { it.isNotBlank() }
                ?: live?.let { prefs.getString("lastSessionId_${it.entryId}", null) }
            if (live != null && !restoreSid.isNullOrBlank() && live.sessionId != restoreSid) {
                openHistorical(restoreSid)
            }
        }
        // 记住用户选择：退出重进 / 切换服务器主机后继续保持该模式
        prefs.edit().putString(CHAT_MODE_PREF_KEY, mode.name).apply()
    }

    fun toggleChatMode() {
        setChatMode(selectedMode.toggle())
    }

    /**
     * 对服务端下发的 BOT 快照做按 `botId` 独立形象补齐与缓存同步（与普通模式 `dsh_bot_avatar` 完全隔离）：
     * - 服务端已带 `bot.avatar` 时立即写入该 `botId` 的本地独立缓存
     * - 旧网关未返回 `bot.avatar` 时从该 `botId` 独立缓存恢复，绝不串用普通模式形象
     */
    private fun applyBotModeSnapshot(
        snap: BotModeModels.BotModeSnapshot,
        saveRaw: Boolean = true,
    ): BotModeModels.BotModeSnapshot {
        if (saveRaw) {
            lastRawBotModeSnapshot = snap
            // 每次拿到服务端原始快照都做一次待办对比；首次先播种，避免历史积压刷屏。
            notifyNewBotPending(snap)
        }
        val hydratedBots = applyBotSuppressWindows(snap.bots.map { b ->
            val av = b.avatar
            if (av != null) {
                perBotAvatarStore.save(b.id, av.toPrefs())
                b
            } else {
                val cached = perBotAvatarStore.load(b.id)
                if (cached != null) {
                    val cfg = cached.toAvatarConfig()
                    b.copy(avatar = cfg, color = cfg.color)
                } else {
                    b
                }
            }
        })
        // 群聊成员补全：网关可能只给 memberIds 或 members 缺 avatar，用 BOT 名单 + 本地缓存补齐，
        // 保证消息列表里每条 BOT 回复都能显示头像与名字（见 BotRoomTranscriptView）。
        val enrichedRooms = snap.rooms.map { r ->
            r.enrichMembers(hydratedBots) { id -> perBotAvatarStore.load(id) }
        }
        val filteredRooms = filterRoomSuppression(
            rooms = enrichedRooms,
            deletedIds = roomDeleteIntent.snapshot().filterValues { it }.keys,
            statusOverrides = roomStatusIntent.snapshot(),
        )
        val filteredRoutines = filterRoutineSuppression(
            routines = snap.routines,
            deletedIds = routineDeleteIntent.snapshot().filterValues { it }.keys,
            enabledOverrides = routineToggleIntent.snapshot(),
        )
        val dismissedApprovals = botApprovalDismissIntent.snapshot().filterValues { it }.keys
        val dismissedQuestions = botQuestionDismissIntent.snapshot().filterValues { it }.keys
        val dismissedHelps = botScreenHelpDismissIntent.snapshot().filterValues { it }.keys
        val effective = snap.copy(
            bots = hydratedBots,
            rooms = filteredRooms,
            routines = filteredRoutines,
            approvals = if (dismissedApprovals.isEmpty()) snap.approvals else snap.approvals.filterNot { it.id in dismissedApprovals },
            questions = if (dismissedQuestions.isEmpty()) snap.questions else snap.questions.filterNot { it.id in dismissedQuestions },
            screenHelps = if (dismissedHelps.isEmpty()) snap.screenHelps else snap.screenHelps.filterNot { it.id in dismissedHelps },
        )
        botModeState = effective
        if (snap.artifacts.isNotEmpty()) {
            botArtifacts = snap.artifacts
        }
        if (pendingBotNotificationTarget != null) applyPendingBotNotificationTarget()
        return effective
    }

    private fun startBotModePolling() {
        botModePollJob?.cancel()
        botModePollJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive && selectedMode == ChatMode.BOT) {
                delay(3_000L)
                if (selectedMode != ChatMode.BOT || activeLive == null) break
                val client = botClient() ?: break
                client.fetchState().onSuccess { snap ->
                    withContext(Dispatchers.Main) {
                        val effective = applyBotModeSnapshot(snap)
                        botModeError = if (effective.supported) null else effective.error
                        val roomStillExists = activeRoomId != null && effective.rooms.any { it.id == activeRoomId }
                        if (!roomStillExists) {
                            val roomJustClosed = activeRoomId != null
                            if (activeRoomId != null) activeRoomId = null
                            val savedBotId = activeLive?.let { prefs.getString("lastBotId_${it.entryId}", null) }
                            // 归档/删除后该 BOT 仍在列表里，但 sessionId 被清空后由 Host 惰性换新。
                            // 必须基于过滤后的 effective.visibleBots 做决策，绝不能用原始 snap 把正在删除的 BOT 选回来。
                            val active = effective.visibleBots.firstOrNull { it.id == activeBotId }
                            if (active != null && active.sessionId.isNotBlank() && activeLive?.sessionId != active.sessionId) {
                                openBotSession(active)
                            } else if (activeBotId == null || effective.visibleBots.none { it.id == activeBotId } || roomJustClosed) {
                                val chosen = effective.visibleBots.firstOrNull { it.id == savedBotId }
                                    ?: effective.visibleBots.firstOrNull()
                                if (chosen != null) {
                                    activeBotId = chosen.id
                                    if (chosen.sessionId.isNotBlank() && activeLive?.sessionId != chosen.sessionId) {
                                        openBotSession(chosen)
                                    }
                                } else if (activeBotId != null) {
                                    activeBotId = null
                                    activeLive?.resetToEmptySession()
                                }
                            }
                        }
                    }
                    // 形象独立接口兜底同步：state 里没带 avatar 或新加 BOT 时，靠它补齐群聊/单聊头像
                    val now = System.currentTimeMillis()
                    if (now - lastBotAvatarSyncAt >= 60_000L) {
                        lastBotAvatarSyncAt = now
                        client.fetchAvatars().onSuccess { avatarMap ->
                            withContext(Dispatchers.Main) { mergeBotAvatars(avatarMap) }
                        }
                    }
                }
            }
        }
    }

    fun refreshBotMode(autoOpenFirstBot: Boolean = false) {
        val client = botClient() ?: run {
            botModeError = "请先连接 DSH 网关"
            return
        }
        botModeLoading = true
        botModeError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchState().onSuccess { snap ->
                withContext(Dispatchers.Main) {
                    val effective = applyBotModeSnapshot(snap)
                    botModeLoading = false
                    botModeError = if (effective.supported) null else effective.error
                    if (!effective.supported) {
                        // 插件若在安装后被卸载/停用，把「已完成」退回未安装，重新给出一键安装入口。
                        if (botPluginInstall.phase == BotModeModels.BotPluginInstallPhase.Done) {
                            botPluginInstall = botPluginInstall.copy(
                                phase = BotModeModels.BotPluginInstallPhase.Idle,
                                message = null,
                                error = null,
                            )
                        }
                        probeBotPluginLatest(force = true)
                    }
                    if (effective.supported && selectedMode == ChatMode.BOT) {
                        val roomStillExists = activeRoomId != null && effective.rooms.any { it.id == activeRoomId }
                        if (!roomStillExists) {
                            if (activeRoomId != null) activeRoomId = null
                            val bots = effective.visibleBots
                            val savedBotId = activeLive?.let { prefs.getString("lastBotId_${it.entryId}", null) }
                            val target = bots.firstOrNull { it.id == activeBotId }
                                ?: bots.firstOrNull { it.id == savedBotId }
                                ?: bots.firstOrNull()
                            if (target != null) {
                                val changed = activeBotId != target.id
                                activeBotId = target.id
                                if ((autoOpenFirstBot || changed || activeLive?.sessionId != target.sessionId) &&
                                    target.sessionId.isNotBlank()
                                ) {
                                    openBotSession(target)
                                } else if (target.sessionId.isBlank() &&
                                    (changed || autoOpenFirstBot || activeLive?.sessionId != target.sessionId) &&
                                    activeLive?.sessionId?.isNotBlank() == true
                                ) {
                                    // 该 BOT 还没有会话（Host 惰性创建前的空窗）：先把画布清空，
                                    // 否则 BOT 页会继续显示上一个 BOT / 普通模式的会话内容。
                                    botSessionWaitJob?.cancel()
                                    activeLive?.resetToEmptySession()
                                }
                            } else {
                                activeBotId = null
                                activeLive?.resetToEmptySession()
                            }
                        }
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botModeLoading = false
                    botModeError = err.message ?: "读取 BOT 列表失败"
                }
            }
        }
    }

    /**
     * 后台解析一次 BOT 插件的最新版本，让 BOT 页的安装按钮在点击前就显示确切版本号。
     * 仅在「插件缺失 + 尚未发起安装」时运行；探测失败静默退化为「最新版」文案，不打扰用户。
     */
    fun probeBotPluginLatest(force: Boolean = false) {
        if (botPluginInstall.phase != BotModeModels.BotPluginInstallPhase.Idle) return
        if (force && botPluginInstall.latestVersion != null) {
            // 重新进入/刷新 BOT 页时丢弃旧版本号，按钮与点击安装都以本次查询为准。
            botPluginInstall = botPluginInstall.copy(latestVersion = null)
        }
        if (botPluginInstall.latestVersion != null) return
        val live = activeLive ?: return
        if (botPluginProbeJob?.isActive == true) return
        botPluginProbeJob = viewModelScope.launch(Dispatchers.IO) {
            val resolved = runCatching { live.resolvePluginSpec(BotModeModels.PLUGIN_PACKAGE) }
                .getOrNull()?.getOrNull()
            val version = resolved?.version?.takeIf { it.isNotBlank() } ?: return@launch
            withContext(Dispatchers.Main) {
                if (botPluginInstall.phase == BotModeModels.BotPluginInstallPhase.Idle &&
                    botPluginInstall.latestVersion == null
                ) {
                    botPluginInstall = botPluginInstall.copy(latestVersion = version)
                }
            }
        }
    }

    /**
     * 一键安装 BOT 模式插件（`dsh-quay-bot`）最新版 —— BOT 页「网关未启用 BOT 模式」卡片内的入口。
     *
     * 1. `pluginManager/inspect` 解析注册表最新版本并优选源仓库（旧网关不支持该端点时退化为 `latest`）；
     * 2. 已安装却未启用时走 `setBundleEnabled`，否则 `installBundle` 下载、安装并启用；
     * 3. 轮询 `/botmode/api/state` 直到插件生效，随后刷新 BOT 团队与插件清单。
     *
     * 安装全程在网关宿主机执行，手机端只发一条 RPC，无需登录宿主机或暴露额外端口。
     */
    fun installBotModePlugin() {
        if (botPluginInstall.busy) return
        val live = activeLive
        if (live == null) {
            botPluginInstall = BotModeModels.BotPluginInstall(
                phase = BotModeModels.BotPluginInstallPhase.Failed,
                error = "请先连接 DSH 网关，再安装 BOT 模式插件",
            )
            return
        }
        val packageName = BotModeModels.PLUGIN_PACKAGE
        botPluginInstall = botPluginInstall.copy(
            phase = BotModeModels.BotPluginInstallPhase.Checking,
            message = "正在向网关查询 npm 上 $packageName 的最新版本…",
            error = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            localPluginRuntimeHint("正在准备本机 DSH 插件运行时（pnpm）…")
            val runtime = ensureLocalPluginManagerRuntime()
            if (runtime.isFailure) {
                val detail = runtime.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                withContext(Dispatchers.Main) {
                    botPluginInstall = BotModeModels.BotPluginInstall(
                        phase = BotModeModels.BotPluginInstallPhase.Failed,
                        latestVersion = botPluginInstall.latestVersion,
                        error = detail ?: "准备本机 DSH 插件运行时失败",
                    )
                }
                return@launch
            }
            val resolution = runCatching { live.resolvePluginSpec(packageName) }
                .getOrElse { Result.failure(it) }
            if (resolution.isFailure) {
                val detail = resolution.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                withContext(Dispatchers.Main) {
                    botPluginInstall = BotModeModels.BotPluginInstall(
                        phase = BotModeModels.BotPluginInstallPhase.Failed,
                        latestVersion = botPluginInstall.latestVersion,
                        error = detail ?: "无法解析 $packageName 的安装来源",
                    )
                }
                return@launch
            }
            val resolved = resolution.getOrNull()
            val version = resolved?.version ?: botPluginInstall.latestVersion
            withContext(Dispatchers.Main) {
                botPluginInstall = BotModeModels.BotPluginInstall(
                    phase = BotModeModels.BotPluginInstallPhase.Installing,
                    latestVersion = version,
                    message = if (resolved?.alreadyInstalled == true) {
                        "$packageName 已在网关宿主机上，正在启用…"
                    } else {
                        "正在网关宿主机从 npm 下载并安装 $packageName 最新版…"
                    },
                )
            }

            val installSpec = resolved?.spec?.takeIf { it.isNotBlank() } ?: packageName
            val installResult = runCatching {
                if (resolved?.alreadyInstalled == true) {
                    live.setUserPluginEnabled(packageName, enabled = true)
                } else {
                    live.installUserPlugin(installSpec, preferredRegistry = resolved?.registry)
                }
            }.getOrElse { Result.failure(it) }
            if (installResult.isFailure) {
                val detail = installResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                withContext(Dispatchers.Main) {
                    botPluginInstall = BotModeModels.BotPluginInstall(
                        phase = BotModeModels.BotPluginInstallPhase.Failed,
                        latestVersion = version,
                        error = detail ?: "安装 $packageName 失败",
                    )
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                botPluginInstall = BotModeModels.BotPluginInstall(
                    phase = BotModeModels.BotPluginInstallPhase.Verifying,
                    latestVersion = version,
                    message = "插件已安装，正在等待网关加载 BOT 服务…",
                )
            }
            val client = botClient()
            var applied = false
            if (client != null) {
                for (attempt in 0 until 15) {
                    if (attempt > 0) delay(1_500L)
                    val snap = client.fetchState().getOrNull() ?: continue
                    if (snap.supported) {
                        applied = true
                        withContext(Dispatchers.Main) { applyBotModeSnapshot(snap) }
                        break
                    }
                }
            }

            // 插件清单同步：设置页的「已安装插件」与新装插件应立刻可见。
            runCatching { live.fetchPluginBundles() }.getOrNull()?.let { bundles ->
                withContext(Dispatchers.Main) {
                    if (bundles.officialBundles.isNotEmpty() || officialBundles.isEmpty()) {
                        officialBundles = bundles.officialBundles
                    }
                    userPlugins = bundles.userPlugins
                }
            }

            withContext(Dispatchers.Main) {
                if (applied) {
                    botModeError = null
                    botPluginInstall = BotModeModels.BotPluginInstall(
                        phase = BotModeModels.BotPluginInstallPhase.Done,
                        latestVersion = version,
                        message = "已安装并启用 $packageName " + (version?.let { "v$it" } ?: "最新版"),
                    )
                    actionMessage = "$packageName 已安装并启用"
                } else {
                    botPluginInstall = BotModeModels.BotPluginInstall(
                        phase = BotModeModels.BotPluginInstallPhase.Failed,
                        latestVersion = version,
                        message = "$packageName 已安装，但网关尚未提供 BOT 服务",
                        error = "请在网关宿主机重启 dsh web（或刷新网关页面）后点「重试连接」",
                    )
                    actionMessage = "插件已安装，网关重启后即可使用 BOT"
                }
                actionUndo = null
            }
            refreshBotMode()
        }
    }

    fun refreshBotModels(force: Boolean = false) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchModels(force).onSuccess { catalog ->
                withContext(Dispatchers.Main) {
                    botModelCatalog = catalog
                }
            }
        }
    }

    fun refreshBotAvatarCatalog() {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchAvatarCatalog().onSuccess { catalog ->
                withContext(Dispatchers.Main) {
                    botAvatarCatalog = catalog
                }
            }
        }
    }

    fun refreshBotAvatars() {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchAvatars().onSuccess { avatarMap ->
                withContext(Dispatchers.Main) {
                    mergeBotAvatars(avatarMap)
                }
            }
        }
    }

    /**
     * 把 `/botmode/api/avatar` 拉到的按 botId 形象表合并进当前快照：
     * 网关把形象放在独立接口（而不是 `state.bots[].avatar` / `state.rooms[].members[].avatar`）时，
     * 群聊消息也能拿到正确头像。
     */
    private fun mergeBotAvatars(avatarMap: Map<String, BotModeModels.BotAvatarConfig>) {
        if (avatarMap.isEmpty()) return
        val cur = botModeState ?: return
        botModeState = cur.copy(
            bots = cur.bots.map { b ->
                val av = avatarMap[b.id] ?: return@map b
                b.copy(avatar = av, color = av.color.ifBlank { b.color })
            },
            rooms = cur.rooms.map { r ->
                val members = r.members.map { m ->
                    val av = avatarMap[m.id] ?: return@map m
                    m.copy(avatar = av, color = av.color.ifBlank { m.color })
                }
                // 只补成员形象；成员缺失 / 名字为空仍交给 enrichMembers 在下次快照应用时处理
                r.copy(members = members)
            },
        )
    }

    private fun patchLocalBotAvatar(botId: String, avatar: BotModeModels.BotAvatarConfig) {
        val normalized = BotModeClient.normalizeAvatar(avatar)
        perBotAvatarStore.save(botId, normalized.toPrefs())
        val cur = botModeState ?: return
        botModeState = cur.copy(
            bots = cur.bots.map { b ->
                if (b.id == botId) b.copy(avatar = normalized, color = normalized.color) else b
            },
            rooms = cur.rooms.map { r ->
                r.copy(
                    members = r.members.map { m ->
                        if (m.id == botId) m.copy(avatar = normalized, color = normalized.color) else m
                    },
                )
            },
        )
    }

    fun saveBotAvatar(botId: String, avatar: BotModeModels.BotAvatarConfig) {
        val client = botClient() ?: return
        val normalized = BotModeClient.normalizeAvatar(avatar)
        patchLocalBotAvatar(botId, normalized)
        botAvatarSyncing = true
        viewModelScope.launch(Dispatchers.IO) {
            client.saveAvatar(botId, normalized).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    botAvatarSyncing = false
                    perBotAvatarStore.save(res.botId, res.avatar.toPrefs())
                    if (res.state != null) {
                        applyBotModeSnapshot(res.state)
                    } else {
                        patchLocalBotAvatar(res.botId, res.avatar)
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botAvatarSyncing = false
                    actionMessage = err.message ?: "同步 BOT 形象失败"
                    actionUndo = null
                }
            }
        }
    }

    fun randomizeBotAvatar(botId: String) {
        val client = botClient() ?: return
        botAvatarSyncing = true
        viewModelScope.launch(Dispatchers.IO) {
            client.randomizeAvatar(botId).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    botAvatarSyncing = false
                    perBotAvatarStore.save(res.botId, res.avatar.toPrefs())
                    if (res.state != null) {
                        applyBotModeSnapshot(res.state)
                    } else {
                        patchLocalBotAvatar(res.botId, res.avatar)
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botAvatarSyncing = false
                    actionMessage = err.message ?: "随机 BOT 形象失败"
                    actionUndo = null
                }
            }
        }
    }

    private var botModelSyncGen = 0
    private var botModelSyncJob: Job? = null

    /**
     * BOT 模式专用模型切换（彻底对齐 `dsh-bot`）：
     * 1) 乐观更新 `botModeState` 中当前 BOT 的 `model` 绑定与当前会话展示，零延迟响应；
     * 2) 通过 `bot.save` 持久化到 `dsh-bot` `state.json`（`followDefault = true` 时三字段显式写空，跟随 DSH 默认）；
     * 3) 若该 BOT 已有主会话打开，同步刷新 `live.selectModel` 保证内存态与下次 `bot.dispatch` 一致；
     * 4) 失败时回滚该 BOT 的 `model` 并给出明确错误提示。
     */
    fun selectBotModel(
        provider: String,
        model: String,
        reasoningEffort: String? = null,
        followDefault: Boolean = false,
    ) {
        val client = botClient() ?: run {
            actionMessage = "请先连接 DSH 网关"
            actionUndo = null
            return
        }
        val bot = activeBot() ?: run {
            actionMessage = if (activeRoom() != null) {
                "群聊内各 BOT 分别使用自己的模型，请切到对应 BOT 修改"
            } else {
                "请先选择一个 BOT"
            }
            actionUndo = null
            return
        }
        val previousBinding = bot.model
        val nextBinding = if (followDefault) {
            BotModeModels.BotModelBinding()
        } else {
            val cleanProvider = provider.trim()
            val cleanModel = model.trim()
            if (cleanProvider.isEmpty() || cleanModel.isEmpty()) {
                actionMessage = "请选择完整的提供方与模型"
                actionUndo = null
                return
            }
            BotModeModels.BotModelBinding(
                provider = cleanProvider,
                model = cleanModel,
                reasoningEffort = reasoningEffort?.trim().orEmpty(),
            )
        }

        val gen = ++botModelSyncGen
        patchLocalBotModel(bot.id, nextBinding)
        syncLiveModelProjectionForBot(bot.copy(model = nextBinding))

        botModelSyncJob?.cancel()
        botModelSyncJob = viewModelScope.launch(Dispatchers.IO) {
            delay(50)
            if (gen != botModelSyncGen) return@launch
            val res = client.saveBotModel(
                bot = bot,
                provider = nextBinding.provider,
                model = nextBinding.model,
                reasoningEffort = nextBinding.reasoningEffort,
                followDefault = followDefault,
            )
            if (gen != botModelSyncGen) return@launch
            val cmd = res.getOrNull()
            if (cmd != null) {
                val savedBot = cmd.bot ?: cmd.state.bots.firstOrNull { it.id == bot.id }
                val effective = BotModeModelSync.resolveEffectiveModel(
                    bot = savedBot ?: bot.copy(model = nextBinding),
                    botCatalog = botModelCatalog,
                    liveCatalog = modelCatalog.value ?: activeLive?.modelCatalog?.value,
                    liveDefault = defaultModel.value ?: activeLive?.defaultModel?.value,
                )
                val live = activeLive
                if (live != null && savedBot != null && savedBot.sessionId.isNotBlank() && live.sessionId == savedBot.sessionId) {
                    effective.selection?.let { sel ->
                        runCatching { live.selectModel(sel.provider, sel.model, sel.reasoningEffort) }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (gen != botModelSyncGen) return@withContext
                    applyBotModeSnapshot(cmd.state)
                    savedBot?.let { syncLiveModelProjectionForBot(it) }
                }
            } else {
                val err = res.exceptionOrNull()
                withContext(Dispatchers.Main) {
                    if (gen != botModelSyncGen) return@withContext
                    patchLocalBotModel(bot.id, previousBinding)
                    syncLiveModelProjectionForBot(bot.copy(model = previousBinding))
                    actionMessage = "切换 BOT 模型失败：${err?.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    /** 供 UI 展示轻提示（如群聊不支持直接切换单模型时的说明）。 */
    fun showNotice(message: String) {
        actionMessage = message
        actionUndo = null
    }

    /** 切换当前 BOT 的工具审批策略（`ask` / `always` / `never`）并持久化到 `dsh-bot`。 */
    fun setBotApprovalPolicy(policy: String) {
        val client = botClient() ?: return
        val bot = activeBot() ?: return
        val normalized = BotModeModelSync.normalizeApprovalPolicy(policy)
        val previous = bot.approvalPolicy
        if (normalized == previous) return
        patchLocalBotApprovalPolicy(bot.id, normalized)
        viewModelScope.launch(Dispatchers.IO) {
            client.saveBotApprovalPolicy(bot, normalized).onSuccess { cmd ->
                withContext(Dispatchers.Main) {
                    applyBotModeSnapshot(cmd.state)
                    actionMessage = "已将「${bot.name}」审批策略设为：${BotModeModelSync.approvalPolicyLabel(normalized)}"
                    actionUndo = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    patchLocalBotApprovalPolicy(bot.id, previous)
                    actionMessage = "保存 BOT 审批策略失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    private fun patchLocalBotModel(botId: String, binding: BotModeModels.BotModelBinding) {
        val cur = botModeState ?: return
        botModeState = cur.copy(
            bots = cur.bots.map { b -> if (b.id == botId) b.copy(model = binding) else b },
        )
    }

    private fun patchLocalBotApprovalPolicy(botId: String, policy: String) {
        val cur = botModeState ?: return
        botModeState = cur.copy(
            bots = cur.bots.map { b -> if (b.id == botId) b.copy(approvalPolicy = policy) else b },
        )
    }

    private fun syncLiveModelProjectionForBot(bot: BotModeModels.BotInfo) {
        val live = activeLive ?: return
        val effective = BotModeModelSync.resolveEffectiveModel(
            bot = bot,
            botCatalog = botModelCatalog,
            liveCatalog = modelCatalog.value ?: live.modelCatalog.value,
            liveDefault = defaultModel.value ?: live.defaultModel.value,
        )
        effective.selection?.let { sel ->
            live.setOptimisticModel(sel.provider, sel.model, sel.modelName, sel.reasoningEffort)
            currentModel.value = live.currentModel.value
        }
    }

    fun selectBot(botId: String) {
        val bot = botModeState?.visibleBots?.firstOrNull { it.id == botId } ?: return
        activeRoomId = null
        activeBotId = bot.id
        botScreenError = null
        botScreenFiles = emptyList()
        clearPendingAttachments()
        activeLive?.let { prefs.edit().putString("lastBotId_${it.entryId}", bot.id).apply() }
        syncLiveModelProjectionForBot(bot)
        if (bot.sessionId.isNotBlank()) {
            botSessionWaitJob?.cancel()
            botSessionWaitJob = null
            openBotSession(bot)
        } else {
            // 服务端快照里该 BOT 还没有 sessionId（Host 只会在首次 dispatch 时惰性创建，
            // 多进程写 state 的窗口期也可能把它写成空）。此前这里只弹一条提示就结束：
            // 画布停留在上一个 BOT 的会话、提示语反复出现，看起来就是「一直正在加载」。
            // 现在先就地清屏（绝不把上一个 BOT 的记录挂在新 BOT 名下），再短轮回状态。
            activeLive?.resetToEmptySession()
            awaitBotSessionThenOpen(bot)
        }
    }

    /**
     * Host 尚未给 BOT 绑定会话时的救场：短轮询 `state`，一旦 `sessionId` 回填就立即切入。
     * 轮询期间用加载胶囊给出可见进度；仍然拿不到会话时给一句可执行的提示
     * （发送首条消息会由 Host 惰性创建会话，见 `sendBotMessage` 里同样的回填逻辑）。
     */
    private fun awaitBotSessionThenOpen(bot: BotModeModels.BotInfo) {
        val client = botClient() ?: run {
            actionMessage = "请先连接 DSH 网关"
            actionUndo = null
            return
        }
        botSessionWaitJob?.cancel()
        val token = beginPendingAction("正在同步「${bot.name}」会话…")
        botSessionWaitJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                var opened = false
                for (attempt in 0 until BOT_SESSION_WAIT_ATTEMPTS) {
                    if (!isActive || activeBotId != bot.id || selectedMode != ChatMode.BOT) break
                    val fresh = client.fetchState().getOrNull()
                    val freshBot = fresh?.bots?.firstOrNull { it.id == bot.id }
                    if (fresh != null) {
                        withContext(Dispatchers.Main) { applyBotModeSnapshot(fresh) }
                    }
                    if (freshBot != null && freshBot.sessionId.isNotBlank()) {
                        withContext(Dispatchers.Main) {
                            if (activeBotId == bot.id) openBotSession(freshBot)
                        }
                        opened = true
                        break
                    }
                    if (attempt < BOT_SESSION_WAIT_ATTEMPTS - 1) delay(BOT_SESSION_WAIT_INTERVAL_MS)
                }
                if (!opened && isActive && activeBotId == bot.id) {
                    withContext(Dispatchers.Main) {
                        actionMessage = "「${bot.name}」还没有会话，发送一条消息会自动创建"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    fun selectRoom(roomId: String) {
        val room = botModeState?.rooms?.firstOrNull { it.id == roomId } ?: return
        activeRoomId = room.id
        activeBotId = null
        botScreenError = null
        botScreenFiles = emptyList()
        clearPendingAttachments()
    }

    fun saveRoom(
        roomId: String? = null,
        draft: BotModeModels.BotRoomDraft,
        onDone: () -> Unit = {},
    ) {
        val client = botClient() ?: return
        if (roomId.isNullOrBlank() && creatingRoomInFlight) {
            actionMessage = "正在创建群聊，请稍候"
            actionUndo = null
            return
        }
        if (roomId.isNullOrBlank()) creatingRoomInFlight = true
        val token = beginPendingAction(if (roomId.isNullOrBlank()) "正在创建群聊「${draft.name.trim()}」…" else "正在保存群聊设置…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.saveRoom(roomId, draft).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        val effective = applyBotModeSnapshot(res.state)
                        botModeError = null
                        val createdId = res.result?.get("id")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                            ?: effective.rooms.lastOrNull { it.name == draft.name.trim() }?.id
                        val targetId = roomId ?: createdId
                        if (!targetId.isNullOrBlank()) {
                            activeRoomId = targetId
                            activeBotId = null
                        }
                        actionMessage = if (roomId.isNullOrBlank()) "已创建群聊「${draft.name.trim()}」" else "已保存群聊设置"
                        actionUndo = null
                        onDone()
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        actionMessage = err.message ?: "保存群聊失败"
                        actionUndo = null
                    }
                }
            } finally {
                if (roomId.isNullOrBlank()) creatingRoomInFlight = false
                endPendingAction(token)
            }
        }
    }

    /** 删除群聊（本地先行）：列表立即消失并切回首个 BOT，失败按代次精准回滚。 */
    fun deleteRoom(roomId: String) {
        val client = botClient() ?: return
        val beforeActiveRoomId = activeRoomId
        val beforeActiveBotId = activeBotId
        val seq = roomDeleteIntent.put(roomId, true)
        reapplyBotModeOverlay()
        if (activeRoomId == roomId) {
            activeRoomId = null
            val nextBot = botModeState?.visibleBots?.firstOrNull()
            activeBotId = nextBot?.id
            if (nextBot != null && nextBot.sessionId.isNotBlank()) {
                openBotSession(nextBot)
            } else {
                activeLive?.resetToEmptySession()
            }
        }
        val token = beginPendingAction("正在删除群聊…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.deleteRoom(roomId).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        roomDeleteIntent.clear(roomId, seq)
                        val effective = applyBotModeSnapshot(res.state)
                        if (activeRoomId == roomId) {
                            activeRoomId = null
                            val nextBot = effective.visibleBots.firstOrNull()
                            activeBotId = nextBot?.id
                            if (nextBot != null && nextBot.sessionId.isNotBlank()) {
                                openBotSession(nextBot)
                            }
                        }
                        actionMessage = "已删除群聊"
                        actionUndo = null
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        roomDeleteIntent.clear(roomId, seq)
                        reapplyBotModeOverlay()
                        activeRoomId = beforeActiveRoomId
                        activeBotId = beforeActiveBotId
                        actionMessage = "删除群聊失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 控制群聊（pause / resume / stop）：本地先行变更状态，第一时间同步服务端，失败精确回滚。 */
    fun controlRoom(roomId: String, action: String) {
        val client = botClient() ?: return
        val targetStatus = when (action.lowercase()) {
            "stop" -> "stopped"
            "pause" -> "paused"
            "resume", "start" -> "running"
            else -> null
        }
        val seq = targetStatus?.let { roomStatusIntent.put(roomId, it) }
        if (seq != null) reapplyBotModeOverlay()
        val label = when (action.lowercase()) {
            "stop" -> "正在停止群聊…"
            "pause" -> "正在暂停群聊…"
            "resume", "start" -> "正在恢复群聊…"
            else -> "正在同步群聊控制…"
        }
        val token = beginPendingAction(label)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.controlRoom(roomId, action).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        if (seq != null) roomStatusIntent.clear(roomId, seq)
                        applyBotModeSnapshot(res.state)
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        if (seq != null) roomStatusIntent.clear(roomId, seq)
                        reapplyBotModeOverlay()
                        actionMessage = err.message ?: "群聊控制失败"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    private fun openBotSession(bot: BotModeModels.BotInfo, clearOptimistic: Boolean = true) {
        val live = activeLive ?: return
        val sid = bot.sessionId
        if (sid.isBlank()) return
        // 明确切入某个 BOT 时，空窗等待轮询就该让位给这次真正的打开动作。
        botSessionWaitJob?.cancel()
        botSessionWaitJob = null
        val hasCached = live.hasCachedSession(sid)
        switchJob?.cancel()
        val gen = ++switchGeneration
        switchingSessionId = sid
        val loadToken = if (!hasCached) beginPendingAction("正在加载「${bot.name}」会话…") else null
        switchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val ok = withTimeoutOrNull(45_000) {
                    live.openSession(sid, clearOptimistic = clearOptimistic, onLocalReady = {
                        if (gen == switchGeneration) {
                            switchingSessionId = null
                            loadToken?.let(::endPendingAction)
                        }
                    })
                } ?: false
                if (gen == switchGeneration) {
                    switchingSessionId = null
                    if (ok) {
                        refreshPermission()
                        flushQueuedComposerInput()
                        withContext(Dispatchers.Main) {
                            val latest = botModeState?.bots?.firstOrNull { it.id == bot.id } ?: bot
                            syncLiveModelProjectionForBot(latest)
                        }
                    } else {
                        // 打开失败/超时：屏幕上绝不能继续挂着上一个 BOT 的记录
                        //（这正是「切了 BOT 但页面不刷新」的观感），清成空白页并给可执行提示。
                        withContext(Dispatchers.Main) {
                            if (activeLive?.sessionId != sid) activeLive?.resetToEmptySession()
                            actionMessage = "「${bot.name}」会话加载超时，已切到空白对话；可重试或直接发送消息"
                            actionUndo = null
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == switchGeneration) {
                    switchingSessionId = null
                    actionMessage = "打开 BOT 对话失败：${e.message ?: e.javaClass.simpleName}"
                    actionUndo = null
                }
            } finally {
                loadToken?.let(::endPendingAction)
            }
        }
    }

    /**
     * 创建/保存 BOT：
     * - 编辑已有 BOT：本地先行更新列表与标题，失败按代次精确回滚；
     * - 新建 BOT：加防连点锁并立刻展示「正在创建 BOT「xxx」…」加载提示，成功后自动切入该 BOT。
     */
    fun saveBot(
        botId: String? = null,
        draft: BotModeModels.BotDraft,
        onDone: () -> Unit = {},
    ) {
        val client = botClient() ?: return
        val isCreate = botId.isNullOrBlank()
        if (isCreate && creatingBotInFlight) {
            actionMessage = "正在创建 BOT，请稍候"
            actionUndo = null
            return
        }
        if (isCreate) creatingBotInFlight = true
        val editSeq = if (!isCreate) {
            botEditIntent.put(botId!!, draft).also { reapplyBotModeOverlay() }
        } else null
        val displayName = draft.name.trim().ifBlank { "BOT" }
        val token = beginPendingAction(if (isCreate) "正在创建 BOT「$displayName」…" else "正在保存 BOT 设置…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.saveBot(botId, draft).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        if (!isCreate && editSeq != null) botEditIntent.clear(botId!!, editSeq)
                        val effective = applyBotModeSnapshot(res.state)
                        botModeError = null
                        val savedBot = res.bot ?: effective.visibleBots.lastOrNull { it.name == draft.name.trim() }
                        if (savedBot != null) {
                            activeRoomId = null
                            activeBotId = savedBot.id
                            activeLive?.let { prefs.edit().putString("lastBotId_${it.entryId}", savedBot.id).apply() }
                            syncLiveModelProjectionForBot(savedBot)
                            if (savedBot.sessionId.isNotBlank() && activeLive?.sessionId != savedBot.sessionId) {
                                openBotSession(savedBot)
                            } else if (savedBot.sessionId.isBlank()) {
                                activeLive?.resetToEmptySession()
                            }
                        }
                        actionMessage = if (isCreate) "已创建 BOT「$displayName」" else "已保存 BOT 设置"
                        actionUndo = null
                        onDone()
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        if (!isCreate && editSeq != null) {
                            botEditIntent.clear(botId!!, editSeq)
                            reapplyBotModeOverlay()
                        }
                        actionMessage = err.message ?: if (isCreate) "创建 BOT 失败" else "保存 BOT 失败"
                        actionUndo = null
                    }
                }
            } finally {
                if (isCreate) creatingBotInFlight = false
                endPendingAction(token)
            }
        }
    }

    /**
     * 删除 BOT（本地先行）：列表里立刻消失并切到下一个 BOT（若删的是最后一个则立即清屏），
     * 在途期间持续抑制 3 秒轮询旧快照不复活；失败按代次精准回滚并恢复原会话。
     */
    fun deleteBot(botId: String) {
        val client = botClient() ?: return
        val beforeActiveId = activeBotId
        val beforeBot = botModeState?.bots?.firstOrNull { it.id == botId }
        val seq = botDeleteIntent.put(botId, true)
        reapplyBotModeOverlay()
        val next = botModeState?.visibleBots?.firstOrNull { it.id != botId }
        if (activeBotId == botId) {
            activeBotId = next?.id
            if (next != null && next.sessionId.isNotBlank()) {
                openBotSession(next)
            } else {
                activeLive?.resetToEmptySession()
            }
        }
        val token = beginPendingAction("正在删除 BOT…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.deleteBot(botId).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        perBotAvatarStore.remove(botId)
                        val effective = applyBotModeSnapshot(res.state)
                        if (activeBotId == botId) {
                            val nextBot = effective.visibleBots.firstOrNull()
                            activeBotId = nextBot?.id
                            if (nextBot != null && nextBot.sessionId.isNotBlank()) {
                                openBotSession(nextBot)
                            } else {
                                activeLive?.resetToEmptySession()
                            }
                        }
                        actionMessage = "已删除 BOT"
                        actionUndo = null
                    }
                    // 成功后保留短暂缓冲（3s）吸收可能乱序晚到的旧轮询包，再释放意图
                    delay(3_000L)
                    botDeleteIntent.clear(botId, seq)
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        botDeleteIntent.clear(botId, seq)
                        reapplyBotModeOverlay()
                        activeBotId = beforeActiveId
                        if (beforeActiveId == botId && beforeBot != null && beforeBot.sessionId.isNotBlank()) {
                            openBotSession(beforeBot)
                        }
                        actionMessage = "删除 BOT 失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 归档指定 BOT 的聊天内容（本地先行清屏）：History 存到宿主 archives/，BOT 记忆与技能保留。 */
    fun archiveBotChat(botId: String, chatId: String = "primary") {
        val client = botClient() ?: return
        val beforeBot = botModeState?.bots?.firstOrNull { it.id == botId }
        val isActiveBot = activeRoomId == null && activeBotId == botId
        val seq = botClearChatIntent.put(botId, true)
        reapplyBotModeOverlay()
        if (isActiveBot) {
            activeLive?.resetToEmptySession()
        }
        val token = beginPendingAction("正在归档聊天内容…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.archiveChat(botId, chatId).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        botClearChatIntent.clear(botId, seq)
                        val effective = applyBotModeSnapshot(res.state)
                        actionMessage = "聊天内容已归档（记忆保留）"
                        actionUndo = null
                        if (activeBotId == botId) reopenActiveBotSession(effective)
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        botClearChatIntent.clear(botId, seq)
                        reapplyBotModeOverlay()
                        if (isActiveBot && beforeBot != null && beforeBot.sessionId.isNotBlank()) {
                            openBotSession(beforeBot)
                        }
                        actionMessage = "归档失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /** 删除指定 BOT 的聊天内容（本地先行清屏）：不可恢复，但 BOT 记忆与技能保留。 */
    fun deleteBotChat(botId: String, chatId: String = "primary") {
        val client = botClient() ?: return
        val beforeBot = botModeState?.bots?.firstOrNull { it.id == botId }
        val isActiveBot = activeRoomId == null && activeBotId == botId
        val seq = botClearChatIntent.put(botId, true)
        reapplyBotModeOverlay()
        if (isActiveBot) {
            activeLive?.resetToEmptySession()
        }
        val token = beginPendingAction("正在删除聊天内容…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.deleteChat(botId, chatId).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        botClearChatIntent.clear(botId, seq)
                        val effective = applyBotModeSnapshot(res.state)
                        actionMessage = "聊天内容已删除（记忆保留）"
                        actionUndo = null
                        if (activeBotId == botId) reopenActiveBotSession(effective)
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        botClearChatIntent.clear(botId, seq)
                        reapplyBotModeOverlay()
                        if (isActiveBot && beforeBot != null && beforeBot.sessionId.isNotBlank()) {
                            openBotSession(beforeBot)
                        }
                        actionMessage = "删除聊天内容失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    /**
     * 清空聊天后该 BOT 的 sessionId 被置空，下一次发言会换一个全新空 Session。
     * 若新快照 sessionId 仍为空，必须立即清屏并取消旧流，不能让旧聊天记录继续挂在屏幕上。
     */
    private fun reopenActiveBotSession(snap: BotModeModels.BotModeSnapshot) {
        val live = activeLive
        val fresh = snap.bots.firstOrNull { it.id == activeBotId } ?: return
        if (fresh.sessionId.isBlank()) {
            if (live != null) {
                val oldSid = live.sessionId
                live.resetToEmptySession()
                if (oldSid.isNotBlank()) {
                    viewModelScope.launch(Dispatchers.IO) { runCatching { live.cancel() } }
                }
            }
            return
        }
        openBotSession(fresh)
    }

    fun sendBotMessage(
        rawText: String,
        onPickFile: () -> Unit,
        onOpenModel: () -> Unit,
        onOpenPermission: () -> Unit,
        onOpenFeedback: () -> Unit,
        modeOverride: String? = null,
    ): Boolean {
        val live = activeLive ?: return false
        val client = botClient() ?: return false
        val room = activeRoom()
        if (room != null) {
            val trimmedRoom = rawText.trim()
            val hadAttachments = stagedAttachments.isNotEmpty()
            if (trimmedRoom.isEmpty()) {
                if (hadAttachments) {
                    actionMessage = "群聊暂不支持发送图片或文件附件，请输入文字消息"
                    actionUndo = null
                }
                return false
            }
            if (hadAttachments) {
                actionMessage = "群聊暂不支持发送附件，已仅发送文字消息"
                actionUndo = null
            }
            clearPendingAttachments()
            viewModelScope.launch(Dispatchers.IO) {
                client.sendRoom(room.id, trimmedRoom).onSuccess { res ->
                    withContext(Dispatchers.Main) { applyBotModeSnapshot(res.state) }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        actionMessage = "发送群消息失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            }
            return true
        }
        val bot = activeBot()
        if (bot == null) {
            actionMessage = "请先新建或选择一个 BOT"
            actionUndo = null
            return false
        }
        val trimmed = rawText.trim()
        val images = stagedAttachments.mapNotNull { it.image }
        val files = stagedAttachments.mapNotNull { it.file }

        if (trimmed.startsWith("/")) {
            val decision = SlashDispatch.classify(trimmed, live.commandNames(), live.skillNames())
            if (decision.route == SlashRoute.LOCAL_UI) {
                when (decision.name) {
                    "file" -> if (!decision.hasArgs) { onPickFile(); return true }
                    "model" -> {
                        if (!decision.hasArgs) {
                            onOpenModel()
                            return true
                        }
                        val arg = decision.line.removePrefix("/model").trim()
                        val options = BotModeModelSync.toModelOptions(botModelCatalog, modelCatalog.value ?: live.modelCatalog.value).orEmpty()
                        when (val parsed = BotModeModelSync.parseModelSlashArg(arg, options)) {
                            BotModeModelSync.ParsedModelSlashArg.FollowDefault -> {
                                selectBotModel("", "", null, followDefault = true)
                                return true
                            }
                            is BotModeModelSync.ParsedModelSlashArg.Exact -> {
                                selectBotModel(parsed.provider, parsed.model, parsed.effort, followDefault = false)
                                return true
                            }
                            null -> {
                                onOpenModel()
                                return true
                            }
                        }
                    }
                    "permission" -> {
                        if (!decision.hasArgs) {
                            onOpenPermission()
                            return true
                        }
                        val arg = decision.line.removePrefix("/permission").trim()
                        setBotApprovalPolicy(arg)
                        return true
                    }
                    "feedback" -> if (!decision.hasArgs) { onOpenFeedback(); return true }
                }
            }
            if (decision.route == SlashRoute.LOCAL_UI || decision.route == SlashRoute.COMMAND) {
                if (decision.route == SlashRoute.COMMAND) {
                    val acceptsAttachments = decision.name == "goal" || decision.name == "plan" ||
                        live.commandsFlow.value.firstOrNull { it.name == decision.name }?.supportsAttachments == true
                    if ((images.isNotEmpty() || files.isNotEmpty()) && (!acceptsAttachments || images.isNotEmpty())) {
                        actionMessage = "/${decision.name} 不支持当前附件，请先移除附件"
                        actionUndo = null
                        return false
                    }
                }
                clearPendingAttachments()
                viewModelScope.launch(Dispatchers.IO) {
                    if (bot.sessionId.isNotBlank() && live.sessionId != bot.sessionId) {
                        live.openSession(bot.sessionId)
                    }
                    live.executeCommand(decision.line, files)
                        .onSuccess { msg ->
                            if (msg.isNotBlank()) {
                                actionMessage = com.dsh.remote.gateway.CommandResultText.humanizeSuccess(decision.line, msg)
                                actionUndo = null
                            }
                        }
                        .onFailure { err ->
                            val rawText = (err as? LiveSession.CommandRejected)?.text ?: err.message.orEmpty()
                            actionMessage = commandFailureMessage(err)
                            actionUndo = null
                            if (SlashDispatch.wantsArgumentCompletion(rawText)) {
                                _composerDraft.value = decision.line.substringBefore(' ').trimEnd() + " "
                            }
                        }
                }
                return true
            }
        }

        if (trimmed.isEmpty() && images.isEmpty()) {
            if (files.isNotEmpty()) {
                actionMessage = "BOT 对话当前仅支持文本与图片附件"
                actionUndo = null
            }
            return false
        }
        if (files.isNotEmpty()) {
            actionMessage = "BOT 对话当前仅支持文本与图片附件，已忽略普通文件附件"
            actionUndo = null
        }
        val effectiveMode = (modeOverride ?: promptMode).let { if (it == "steer") "steer" else "queue" }
        val fp = "b:${bot.id}:$trimmed:${images.size}:$effectiveMode"
        if (isRapidDuplicateSend(fp)) return true
        if (bot.lastError.isNotBlank()) {
            dismissBotLastError(bot.id, bot.lastError)
        }
        clearPendingAttachments()
        val requestId = "bot-req-${UUID.randomUUID()}"
        val botBusy = bot.running || live.runningFlow.value
        val useQueuePending = botBusy && bot.sessionId.isNotBlank()
        // 空闲态立即渲染乐观 User 气泡；运行中走 QueueDock 占位（由服务端 inbox 投影接管），
        // 避免插话/排队消息在聊天流底部卡出重复假气泡。
        val rollbackOptimistic = if (useQueuePending) {
            live.showBotQueuePending(
                requestId = requestId,
                text = trimmed,
                mode = effectiveMode,
                imageCount = images.size,
                fileCount = 0,
            )
        } else {
            live.showBotOptimistic(trimmed, images.size, 0, requestId = requestId)
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (bot.sessionId.isNotBlank() && live.sessionId != bot.sessionId) {
                    live.openSession(bot.sessionId, clearOptimistic = false)
                }
                val uploadedImages = mutableListOf<BotModeModels.UploadedBotImage>()
                for (img in images) {
                    val up = client.uploadImage(img.bytes, img.mediaType, img.name ?: "image.jpg").getOrThrow()
                    uploadedImages.add(up)
                }
                val res = client.dispatchBot(
                    botId = bot.id,
                    text = trimmed,
                    images = uploadedImages,
                    mode = effectiveMode,
                    requestId = requestId,
                    source = "chat",
                ).getOrThrow()
                if (useQueuePending) {
                    live.confirmBotQueueSubmitted(requestId, effectiveMode)
                }
                withContext(Dispatchers.Main) {
                    applyBotModeSnapshot(res.state)
                }
                // 归档/删除后 bot.sessionId 为空：本次 dispatch 让 Host 惰性创建了新 Session，
                // 但 dispatch 是 fire-and-forget（result 不含 sessionId），且新 Session 由异步
                // 队列创建，返回瞬间 state 里可能仍是空。短重试拉 state，把 live 流挂到新
                // Session，用户消息与回复才能实时回灌，而不是等输出完成才显示。
                if (bot.sessionId.isBlank()) {
                    var attached = false
                    for (attempt in 0 until 12) {
                        if (!isActive) break
                        val fresh = client.fetchState().getOrNull()
                        val newBot = fresh?.bots?.firstOrNull { it.id == bot.id }
                        if (newBot != null && newBot.sessionId.isNotBlank()) {
                            withContext(Dispatchers.Main) {
                                applyBotModeSnapshot(fresh)
                                // 新会话首帧 snapshot 会回灌这条 user/message；保留乐观气泡，
                                // 让 follow 按内容配对清除，避免切换瞬间气泡闪掉。
                                if (activeBotId == bot.id) openBotSession(newBot, clearOptimistic = false)
                            }
                            attached = true
                            break
                        }
                        kotlinx.coroutines.delay(250)
                    }
                    if (!attached) {
                        withContext(Dispatchers.Main) {
                            actionMessage = "正在为 ${bot.name} 创建新会话，请稍候"
                            actionUndo = null
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    rollbackOptimistic()
                    actionMessage = "发送给 ${bot.name} 失败：${e.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
        return true
    }

    /** 精准停止指定 BOT 的运行（供侧边栏长按任意 BOT 停止使用，不误停其它活跃 BOT）。 */
    /**
     * 停止 BOT（本地先行）：运行标记立刻熄灭 + 聊天运行态 0ms 切为停止，
     * 在途期间持续抑制旧快照不点亮，失败按代次精准回滚并提示。
     */
    fun stopBot(botId: String) {
        val client = botClient() ?: return
        val live = activeLive
        val isCurrentActive = activeRoom() == null && activeBot()?.id == botId
        val seq = botStopIntent.put(botId, true)
        reapplyBotModeOverlay()
        if (isCurrentActive) {
            live?.applyLocalCancelState()
        }
        val token = beginPendingAction("正在停止 BOT…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = client.stopBot(botId)
                if (isCurrentActive && live != null) {
                    runCatching { live.cancelOptimistic() }
                }
                res.onSuccess { cmd ->
                    withContext(Dispatchers.Main) {
                        applyBotModeSnapshot(cmd.state)
                        actionMessage = "已请求停止 BOT"
                        actionUndo = null
                    }
                    // 若 Host 快照已确认停机则立即释放；否则留 3s 缓冲防止旧轮询回弹
                    if (cmd.state.bots.firstOrNull { it.id == botId }?.running == true) {
                        delay(3_000L)
                    }
                    botStopIntent.clear(botId, seq)
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        botStopIntent.clear(botId, seq)
                        reapplyBotModeOverlay()
                        actionMessage = "停止 BOT 失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    fun cancelBotRun() {
        val room = activeRoom()
        if (room != null) {
            controlRoom(room.id, "stop")
            return
        }
        val bot = activeBot()
        if (bot != null) {
            stopBot(bot.id)
            return
        }
        cancelRun()
    }

    // ---- 虚拟屏幕与 BOT 例程 / 审批 / 文件 ----

    private fun runScreenCommand(
        botId: String,
        action: suspend (BotModeClient) -> Result<BotModeModels.BotCommandResult>,
    ) {
        val client = botClient() ?: return
        botScreenActionBusy = true
        botScreenError = null
        viewModelScope.launch(Dispatchers.IO) {
            action(client).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    applyBotModeSnapshot(res.state)
                    botScreenActionBusy = false
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenActionBusy = false
                    botScreenError = err.message ?: "虚拟屏幕操作失败"
                    actionMessage = botScreenError
                    actionUndo = null
                }
            }
        }
    }

    fun startBotScreen(botId: String) = runScreenCommand(botId) { it.screenStart(botId) }
    fun stopBotScreen(botId: String) = runScreenCommand(botId) { it.screenStop(botId) }
    fun freezeBotScreen(botId: String) = runScreenCommand(botId) { it.screenFreeze(botId) }
    fun thawBotScreen(botId: String) = runScreenCommand(botId) { it.screenThaw(botId) }
    fun takeoverBotScreen(botId: String, reason: String = "human") =
        runScreenCommand(botId) { it.screenTakeover(botId, reason) }
    fun releaseBotScreen(botId: String) = runScreenCommand(botId) { it.screenRelease(botId) }
    fun brakeBotScreen(botId: String) = runScreenCommand(botId) { it.screenBrake(botId) }

    var botScreenMirrorProbing by mutableStateOf(false)
        private set
    var botScreenVmSetupBusy by mutableStateOf(false)
        private set

    fun probeBotScreenMirrors() {
        val client = botClient() ?: return
        if (botScreenMirrorProbing) return
        botScreenMirrorProbing = true
        botScreenError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.probeScreenMirrors().onSuccess { res ->
                withContext(Dispatchers.Main) {
                    applyBotModeSnapshot(res.state)
                    botScreenMirrorProbing = false
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenMirrorProbing = false
                    botScreenError = err.message ?: "镜像源测速失败"
                    actionMessage = botScreenError
                    actionUndo = null
                }
            }
        }
    }

    fun setupBotScreenVm() {
        val client = botClient() ?: return
        if (botScreenVmSetupBusy) return
        botScreenVmSetupBusy = true
        botScreenError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.setupScreenVm().onSuccess { res ->
                val msg = (res.result?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content
                withContext(Dispatchers.Main) {
                    applyBotModeSnapshot(res.state)
                    botScreenVmSetupBusy = false
                    if (!msg.isNullOrBlank()) {
                        actionMessage = msg
                        actionUndo = null
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenVmSetupBusy = false
                    botScreenError = err.message ?: "自动启用 Windows WSL2 失败"
                    actionMessage = botScreenError
                    actionUndo = null
                }
            }
        }
    }

    /** 虚拟屏画质档位（high / balanced / low）：网关全局设置，dsh 端设置面板与本 App 共用同一份值。 */
    var screenQuality by mutableStateOf(BotModeClient.DEFAULT_SCREEN_QUALITY)
        private set

    /** 虚拟屏帧率上限（60 / 30 / 15）：网关全局设置。 */
    var screenFrameRate by mutableStateOf(BotModeClient.DEFAULT_SCREEN_FRAME_RATE)
        private set

    /** 进入 BOT 模式时从网关拉一次当前画质档位与帧率上限。 */
    fun refreshScreenQuality() {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchScreenQuality().onSuccess { mode ->
                withContext(Dispatchers.Main) { screenQuality = mode }
            }
            client.fetchScreenFrameRate().onSuccess { fps ->
                withContext(Dispatchers.Main) { screenFrameRate = fps }
            }
        }
    }

    /** 切换帧率上限：乐观更新，网关回包校准，失败回滚。 */
    fun applyScreenFrameRate(fps: Int) {
        val normalized = BotModeClient.normalizeScreenFrameRate(fps)
        val client = botClient() ?: return
        val previous = screenFrameRate
        if (normalized == previous) return
        screenFrameRate = normalized
        viewModelScope.launch(Dispatchers.IO) {
            client.setScreenFrameRate(normalized).onSuccess { confirmed ->
                withContext(Dispatchers.Main) { screenFrameRate = confirmed }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    screenFrameRate = previous
                    botScreenError = err.message ?: "切换帧率失败"
                    actionMessage = botScreenError
                    actionUndo = null
                }
            }
        }
    }

    /** 切换画质档位：先乐观更新，网关回包确认后校准，失败回滚并提示。 */
    fun applyScreenQuality(mode: String) {
        val normalized = BotModeClient.normalizeScreenQuality(mode)
        val client = botClient() ?: return
        val previous = screenQuality
        if (normalized == previous) return
        screenQuality = normalized
        viewModelScope.launch(Dispatchers.IO) {
            client.setScreenQuality(normalized).onSuccess { confirmed ->
                withContext(Dispatchers.Main) { screenQuality = confirmed }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    screenQuality = previous
                    botScreenError = err.message ?: "切换画质失败"
                    actionMessage = botScreenError
                    actionUndo = null
                }
            }
        }
    }

    /** BOT 设置页使用的 dsh-quay-bot 系统配置；与普通模式的 DSH 设置完全分开。 */
    var botSystemConfig by mutableStateOf<BotModeModels.BotSystemConfig?>(null)
        private set
    var botSystemConfigLoading by mutableStateOf(false)
        private set
    var botSystemConfigSaving by mutableStateOf(false)
        private set
    var botSystemConfigError by mutableStateOf<String?>(null)
        private set

    fun refreshBotSystemConfig(silent: Boolean = false) {
        val client = botClient() ?: return
        if (!silent) botSystemConfigLoading = true
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchSystemConfig().onSuccess { config ->
                withContext(Dispatchers.Main) {
                    botSystemConfig = config
                    botSystemConfigError = config.gatewayError.ifBlank { null }
                    screenQuality = config.qualityMode
                    screenFrameRate = config.frameRate
                    botSystemConfigLoading = false
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botSystemConfigLoading = false
                    if (!silent) botSystemConfigError = err.message ?: "读取 BOT 系统设置失败"
                }
            }
        }
    }

    fun saveBotSystemConfig(config: BotModeModels.BotSystemConfig) {
        val client = botClient() ?: return
        if (botSystemConfigSaving) return
        botSystemConfigSaving = true
        botSystemConfigError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.saveSystemConfig(config).onSuccess { saved ->
                withContext(Dispatchers.Main) {
                    botSystemConfigSaving = false
                    botSystemConfig = saved
                    screenQuality = saved.qualityMode
                    screenFrameRate = saved.frameRate
                    botSystemConfigError = saved.gatewayError.ifBlank { null }
                    actionMessage = if (saved.gatewayError.isBlank()) "BOT 系统设置已保存" else "设置已保存，但网关同步未完成"
                    actionUndo = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botSystemConfigSaving = false
                    botSystemConfigError = err.message ?: "保存 BOT 系统设置失败"
                    actionMessage = botSystemConfigError
                    actionUndo = null
                }
            }
        }
    }

    var vaultEntries by mutableStateOf<List<BotModeModels.VaultEntrySummary>>(emptyList())
        private set
    var vaultEntriesLoading by mutableStateOf(false)
        private set
    var vaultEntriesError by mutableStateOf<String?>(null)
        private set
    var vaultRevokingId by mutableStateOf<String?>(null)
        private set

    fun refreshVaultEntries() {
        val client = botClient() ?: return
        vaultEntriesLoading = true
        vaultEntriesError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchVaultEntries().onSuccess { entries ->
                withContext(Dispatchers.Main) {
                    vaultEntries = entries
                    vaultEntriesLoading = false
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    vaultEntriesLoading = false
                    vaultEntriesError = err.message ?: "读取密码箱失败"
                }
            }
        }
    }

    fun revokeVaultEntry(entryId: String) {
        val client = botClient() ?: return
        if (vaultRevokingId != null) return
        vaultRevokingId = entryId
        viewModelScope.launch(Dispatchers.IO) {
            client.revokeVaultEntry(entryId).onSuccess {
                withContext(Dispatchers.Main) {
                    vaultRevokingId = null
                    vaultEntries = vaultEntries.filterNot { it.entryId == entryId }
                    actionMessage = "密码箱记录已删除"
                    actionUndo = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    vaultRevokingId = null
                    vaultEntriesError = err.message ?: "删除密码箱记录失败"
                }
            }
        }
    }

    /** 每条记录的调用轨迹缓存：entryId → records（新→旧）。 */
    var vaultAudit by mutableStateOf<Map<String, List<BotModeModels.VaultAuditRecord>>>(emptyMap())
        private set
    var vaultAuditLoading by mutableStateOf<Set<String>>(emptySet())
        private set
    var vaultAuditError by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** 拉一条记录的调用轨迹；已缓存时不重复拉，force 用于填入/改号后的刷新。 */
    fun loadVaultAudit(entryId: String, force: Boolean = false) {
        val client = botClient() ?: return
        if (!force && vaultAudit.containsKey(entryId)) return
        if (vaultAuditLoading.contains(entryId)) return
        vaultAuditLoading = vaultAuditLoading + entryId
        vaultAuditError = vaultAuditError - entryId
        viewModelScope.launch(Dispatchers.IO) {
            client.fetchVaultAudit(entryId).onSuccess { records ->
                withContext(Dispatchers.Main) {
                    vaultAudit = vaultAudit + (entryId to records)
                    vaultAuditLoading = vaultAuditLoading - entryId
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    vaultAuditLoading = vaultAuditLoading - entryId
                    vaultAuditError = vaultAuditError + (entryId to (err.message ?: "读取调用记录失败"))
                }
            }
        }
    }

    /** 修改账号与可选登录方式（用户名与登录方式是明文展示元数据；密码不经过这里）。 */
    fun updateVaultUsername(
        entryId: String,
        username: String,
        loginMethod: String? = null,
        loginMethodCustom: String? = null,
        onDone: (String?) -> Unit,
    ) {
        val client = botClient()
        val clean = username.trim()
        if (client == null) { onDone("未连接网关"); return }
        if (clean.isEmpty()) { onDone("账号不能为空"); return }
        viewModelScope.launch(Dispatchers.IO) {
            client.updateVaultUsername(entryId, clean, loginMethod, loginMethodCustom).onSuccess {
                withContext(Dispatchers.Main) {
                    val cleanMethod = loginMethod?.trim().orEmpty()
                    val cleanCustom = if (cleanMethod == "other") loginMethodCustom?.trim().orEmpty() else ""
                    vaultEntries = vaultEntries.map {
                        if (it.entryId == entryId) {
                            val nextMethod = cleanMethod.ifBlank { it.loginMethod }
                            val nextCustom = if (cleanMethod.isNotBlank()) cleanCustom else it.loginMethodCustom
                            val nextHasPass = if (nextMethod == "verification_code") false else it.hasPassword
                            it.copy(
                                username = clean,
                                loginMethod = nextMethod,
                                loginMethodCustom = nextCustom,
                                loginMethodLabel = com.dsh.remote.gateway.VaultLoginMethod.formatLabel(nextMethod, nextCustom),
                                hasPassword = nextHasPass,
                                updatedAt = java.time.Instant.now().toString(),
                            )
                        } else it
                    }
                    vaultFillNoticeOk = true
                    vaultFillNotice = "账号与登录方式已更新"
                    loadVaultAudit(entryId, force = true)
                    onDone(null)
                }
                client.fetchVaultEntries().onSuccess { refreshed ->
                    withContext(Dispatchers.Main) { vaultEntries = refreshed }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) { onDone(err.message ?: "修改账号失败") }
            }
        }
    }

    /** 密码卡片加密提交用的 RPC 通道（与聊天里的存卡卡片同一条）。 */
    fun vaultRpc(): DshRpc? = activeLive?.rpc

    /** App 自助补卡：卡片钉住这条记录，重新存入即覆盖这条的密码与登录方式。 */
    suspend fun mintVaultEditCard(
        entry: BotModeModels.VaultEntrySummary,
        usernamePrefill: String,
        loginMethodPrefill: String = entry.loginMethod,
        loginMethodCustomPrefill: String = entry.loginMethodCustom,
    ): Result<VaultClient.Card> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return client.mintVaultCard(
            origin = entry.origin,
            originKind = entry.originKind,
            usernamePrefill = usernamePrefill,
            targetEntryId = entry.entryId,
            loginMethodPrefill = loginMethodPrefill,
            loginMethodCustomPrefill = loginMethodCustomPrefill,
        )
    }

    /** App 设置页新增登录：mint 一张不钉住旧记录的新存卡。 */
    suspend fun mintVaultNewCard(
        origin: String,
        originKind: String,
        title: String,
        usernamePrefill: String,
        loginMethodPrefill: String,
        loginMethodCustomPrefill: String,
    ): Result<VaultClient.Card> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return client.mintVaultCard(
            origin = origin,
            originKind = originKind,
            usernamePrefill = usernamePrefill,
            targetEntryId = "",
            title = title,
            loginMethodPrefill = loginMethodPrefill,
            loginMethodCustomPrefill = loginMethodCustomPrefill,
        )
    }

    /** 重新存入成功后：刷新列表与这条记录的调用轨迹。 */
    fun onVaultSecretStored(entryId: String, stored: VaultClient.Stored, username: String) {
        vaultFillNoticeOk = true
        vaultFillNotice = if (stored.hasPassword) "凭据已更新" else "已更新为验证码登录（无需密码）"
        vaultEntries = vaultEntries.map {
            if (it.entryId == entryId) {
                it.copy(
                    username = username.ifBlank { stored.username.ifBlank { it.username } },
                    loginMethod = stored.loginMethod.ifBlank { it.loginMethod },
                    loginMethodCustom = stored.loginMethodCustom,
                    loginMethodLabel = stored.loginMethodLabel.ifBlank { it.loginMethodLabel },
                    hasPassword = stored.hasPassword,
                    loginPrompt = stored.loginPrompt.ifBlank { it.loginPrompt },
                    updatedAt = java.time.Instant.now().toString(),
                )
            } else it
        }
        loadVaultAudit(entryId, force = true)
        refreshVaultEntries()
    }

    /** 设置页新增登录成功后：提示并刷新密码箱列表。 */
    fun onVaultEntryAdded(stored: VaultClient.Stored) {
        vaultFillNoticeOk = true
        vaultFillNotice = "已保存到密码箱（${stored.loginMethodLabel}）"
        refreshVaultEntries()
    }

    /** 正在手动填入的条目（按钮转圈）与上一次填入结果。 */
    var vaultFillingEntryId by mutableStateOf<String?>(null)
        private set
    var vaultFillNotice by mutableStateOf<String?>(null)
        private set
    var vaultFillNoticeOk by mutableStateOf(true)
        private set

    fun clearVaultFillNotice() {
        vaultFillNotice = null
    }

    /**
     * 手动填入：先 `vault/status` 核对来源仍在库，再 `vault/fill` 让 vault 进程
     * 把密码直接打进目标 BOT 的虚拟屏（走 `secret_type` 通道，不经过剪贴板与日志）。
     */
    fun fillVaultEntry(
        entryId: String,
        origin: String,
        botId: String,
        botName: String,
        pressEnter: Boolean,
    ) {
        val client = botClient() ?: return
        if (vaultFillingEntryId != null) return
        if (origin.isBlank()) {
            vaultFillNoticeOk = false
            vaultFillNotice = "这条记录缺少来源，无法填入"
            return
        }
        vaultFillingEntryId = entryId
        vaultFillNotice = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val presence = client.vaultStatus(origin).getOrThrow()
                if (!presence.present) {
                    throw IllegalStateException("库里已没有这个来源的记录，列表已刷新")
                }
                val outcome = client.vaultFill(origin, botId, pressEnter, entryId = entryId).getOrThrow()
                withContext(Dispatchers.Main) {
                    vaultFillingEntryId = null
                    vaultFillNoticeOk = true
                    vaultFillNotice = "已填入「$botName」的虚拟屏" +
                        if (outcome.fingerprint.isNotBlank()) "（指纹 ${outcome.fingerprint}）" else ""
                    vaultEntries = vaultEntries.map {
                        if (it.entryId == entryId) {
                            it.copy(useCount = it.useCount + 1, lastUsedAt = java.time.Instant.now().toString())
                        } else it
                    }
                    loadVaultAudit(entryId, force = true)
                }
            } catch (err: Exception) {
                withContext(Dispatchers.Main) {
                    vaultFillingEntryId = null
                    vaultFillNoticeOk = false
                    vaultFillNotice = err.message ?: "填入失败"
                }
                client.fetchVaultEntries().onSuccess { entries ->
                    withContext(Dispatchers.Main) { vaultEntries = entries }
                }
            }
        }
    }

    suspend fun fetchBotScreenPreview(botId: String, cached: Boolean = true): Result<BotModeModels.BotScreenPreviewFrame> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return client.screenPreview(botId, cached)
    }

    /** 打开虚拟屏脏块增量流；返回的是长驻响应，调用方读完必须 close。 */
    suspend fun openBotTileStream(botId: String): okhttp3.Response? {
        val client = botClient() ?: return null
        return client.screenTileStream(botId)
    }

    /** 统一经由网关系统信息接口获取宿主机实时硬件状态（CPU / 内存 / 磁盘 / 启动时间）。 */
    suspend fun fetchGatewaySystemStats(diskPath: String? = null): Result<com.dsh.remote.ui.screens.chat.DeviceSystemStats> {
        botClient()?.let { return it.fetchSystemInfo(diskPath) }
        val remote = hostScreenRemoteBackend()
            ?: return Result.failure(IllegalStateException("当前连接未绑定 acdRemote 网关，无法读取主机信息"))
        return remote.fetchHostSystemStats(diskPath)
    }

    /** 到网关的纯网络往返延迟（毫秒），失败返回 null。 */
    suspend fun pingGateway(): Long? {
        val client = botClient() ?: return null
        return client.pingGateway()
    }

    /** 当前虚拟屏 WS 双向流（画面下行 + 输入上行同一条连接）。 */
    @Volatile private var screenWsStream: com.dsh.remote.gateway.ScreenWsStream? = null
    /** 本机自托管 DSH 时的进程内直通订阅（跳过 WebP 编解码与回环 WS，端到端 < 16ms）。 */
    @Volatile private var directScreenUnsubscribe: (() -> Unit)? = null

    private fun isConnectedToManagedLocalDsh(): Boolean {
        val id = activeLive?.entryId ?: return false
        val entry = registry.find(id) ?: return false
        return entry.kind == ConnectionKind.LOCAL &&
            entry.localDshMode != "external" &&
            com.dsh.remote.botscreen.AndroidBotScreenGateway.isRunning()
    }

    /** 当前连接的是否为本机自托管 Android 内置 Chromium Bot 浏览器模式（远端主机仍走虚拟屏）。 */
    fun isNativeAndroidBrowserAvailable(): Boolean = isConnectedToManagedLocalDsh()

    /** 获取并确保指定 Bot 的应用内原生 Chromium 浏览器控制器就绪（与 Agent 共享同一 WebView 实例）。 */
    fun obtainNativeBotBrowser(botId: String): com.dsh.remote.botscreen.BotBrowserController? {
        if (!isConnectedToManagedLocalDsh() || botId.isBlank()) return null
        val mgr = com.dsh.remote.botscreen.AndroidBotScreenGateway.currentManager() ?: return null
        return mgr.ensure(botId).obtainBrowserController()
    }

    /**
     * 打开虚拟屏流；成功回调逐帧 [onFrame]。会先关闭上一条，避免重连叠加。
     * 连接本机自托管 DSH 时自动走进程内零编解码直通快路径；连接远端主机时走 WS DSH1 流。
     */
    fun openBotScreenWs(
        botId: String,
        onFrame: (com.dsh.remote.gateway.Dsh1.Frame) -> Unit,
        onState: (Boolean) -> Unit = {},
        onError: (String) -> Unit = {},
    ): Boolean {
        val client = botClient() ?: return false
        if (botId.isBlank()) return false
        closeBotScreenWs()
        if (isConnectedToManagedLocalDsh()) {
            val mgr = com.dsh.remote.botscreen.AndroidBotScreenGateway.currentManager()
            if (mgr != null) {
                val worker = mgr.ensure(botId)
                val listener = com.dsh.remote.botscreen.AndroidBotScreenManager.DirectFrameListener { bmp, w, h, _ ->
                    val tile = com.dsh.remote.gateway.Dsh1.TileMeta(x = 0, y = 0, w = w, h = h, o = 0, l = 0)
                    onFrame(com.dsh.remote.gateway.Dsh1.Frame(full = true, width = w, height = h, tiles = listOf(tile to bmp)))
                }
                directScreenUnsubscribe = { worker.unsubscribeDirect(listener) }
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        worker.subscribeDirect(listener)
                        onState(true)
                    }.onFailure { err ->
                        onState(false)
                        onError(err.message ?: "本机虚拟屏直通订阅失败")
                    }
                }
                return true
            }
        }
        screenWsStream = client.openScreenWs(botId, onFrame, onState, onError)
        return true
    }

    fun closeBotScreenWs() {
        runCatching { directScreenUnsubscribe?.invoke() }
        directScreenUnsubscribe = null
        screenWsStream?.close()
        screenWsStream = null
    }

    // ---- 物理主屏幕（边桌模式右侧栏顶部：显示 / 横屏 / 接管） ----

    private val hostScreenClientId: String = "android_${java.util.UUID.randomUUID().toString().take(8)}"
    @Volatile private var hostScreenWsStream: com.dsh.remote.gateway.HostScreenWsStream? = null
    @Volatile private var hostScreenSurface: android.view.Surface? = null
    @Volatile private var hostScreenRemoteBackend: com.dsh.remote.gateway.RemoteGatewayHostScreen? = null
    @Volatile private var hostScreenRemoteBackendKey: String = ""
    @Volatile private var hostScreenOpenJob: Job? = null

    var hostScreenInfo by mutableStateOf<BotModeModels.HostScreenInfo?>(null)
        private set
    var hostScreenStreamState by mutableStateOf(com.dsh.remote.gateway.HostScreenStreamState())
        private set
    private val _hostScreenCursorPos = kotlinx.coroutines.flow.MutableStateFlow(com.dsh.remote.gateway.HostScreenCursorPos())
    val hostScreenCursorPos: kotlinx.coroutines.flow.StateFlow<com.dsh.remote.gateway.HostScreenCursorPos> = _hostScreenCursorPos
    private val _hostScreenCursorShape = kotlinx.coroutines.flow.MutableStateFlow(com.dsh.remote.gateway.HostScreenCursorShape())
    val hostScreenCursorShape: kotlinx.coroutines.flow.StateFlow<com.dsh.remote.gateway.HostScreenCursorShape> = _hostScreenCursorShape
    private val _hostScreenStats = kotlinx.coroutines.flow.MutableStateFlow(com.dsh.remote.gateway.HostScreenStats())
    val hostScreenStats: kotlinx.coroutines.flow.StateFlow<com.dsh.remote.gateway.HostScreenStats> = _hostScreenStats
    private var hostScreenFlowJob: Job? = null
    private var hostScreenIdleWatchJob: Job? = null
    /** 是否由用户显式请求打开远程屏幕流（开启侧边栏默认 false，不会自动建连）。 */
    var hostScreenStreamRequested by mutableStateOf(false)
        private set
    @Volatile private var hostScreenStreamPaused: Boolean = false
    @Volatile private var hostScreenLastActiveAtMs: Long = 0L
    @Volatile private var appInForeground: Boolean = true
    @Volatile private var appBackgroundSinceMs: Long = 0L
    @Volatile private var hostScreenPausedSinceMs: Long = 0L
    var hostScreenToggleBusy by mutableStateOf(false)
        private set
    var hostScreenActionError by mutableStateOf<String?>(null)
        private set

    /** 当前活跃连接是否具备远程屏幕后端（DSH 全模式 / Codex、Antigravity 网关模式 / 绑定 acdRemote 的 Hermes）。 */
    fun supportsHostScreenForActive(): Boolean = activeLive != null || remoteHostScreenEntry() != null

    private fun remoteHostScreenEntry(): GatewayEntry? {
        if (activeLive != null) return null
        val entry = when {
            activeCodexEntry != null -> activeCodexEntry
            activeAntigravityEntry != null -> activeAntigravityEntry
            activeHermesEntry != null -> activeHermesEntry
            else -> null
        } ?: return null
        return entry.takeIf { it.hasRemoteScreenHost() }
    }

    private fun hostScreenTransportKey(entry: GatewayEntry): String = listOf(
        entry.id,
        entry.kind.name,
        entry.remoteTransport,
        entry.accountHostId,
        entry.url,
        entry.connectPassword,
        entry.e2ePsk,
        entry.allowInsecureTls.toString(),
        entry.hermesScreenHostId,
    ).joinToString("|")

    @Synchronized
    private fun hostScreenRemoteBackend(): com.dsh.remote.gateway.RemoteGatewayHostScreen? {
        val entry = remoteHostScreenEntry() ?: run {
            resetHostScreenRemoteBackend()
            return null
        }
        val key = hostScreenTransportKey(entry)
        hostScreenRemoteBackend?.let { if (hostScreenRemoteBackendKey == key) return it }
        resetHostScreenRemoteBackend()
        val isHermesRelay = entry.isHermesRelayTransport()
        val screenEntry = if (entry.kind == ConnectionKind.HERMES && !isHermesRelay) entry.copy(
            remoteTransport = com.dsh.remote.gateway.REMOTE_TRANSPORT_GATEWAY,
            accountHostId = entry.hermesScreenHostId.trim().trim('/'),
            // Hermes 直连/SSH 聊天仍走 Dashboard；屏幕仅绑定 acdRemote 设备，统一由账号票据寻路。
            url = "",
            connectPassword = "",
            e2ePsk = "",
            allowInsecureTls = false,
        ) else entry
        val provider = com.dsh.remote.gateway.RemoteGatewaySessionProvider(
            entry = screenEntry,
            context = getApplication(),
            accountStore = quayAccountStore,
            identityPinStore = com.dsh.remote.net.HostIdentityPinStore.forContext(getApplication()),
            onPskRenewed = { newPsk ->
                if (entry.kind != ConnectionKind.HERMES || isHermesRelay) {
                    viewModelScope.launch {
                        val latest = registry.entries.firstOrNull { it.id == entry.id } ?: entry
                        if (latest.e2ePsk != newPsk) upsert(latest.copy(e2ePsk = newPsk))
                    }
                }
            },
        )
        val backend = com.dsh.remote.gateway.RemoteGatewayHostScreen(provider)
        hostScreenRemoteBackend = backend
        hostScreenRemoteBackendKey = key
        return backend
    }

    private fun resetHostScreenRemoteBackend() {
        hostScreenOpenJob?.cancel()
        hostScreenOpenJob = null
        hostScreenRemoteBackend?.close()
        hostScreenRemoteBackend = null
        hostScreenRemoteBackendKey = ""
    }

    fun onAppForegroundChanged(inForeground: Boolean) {
        appInForeground = inForeground
        if (inForeground) {
            appBackgroundSinceMs = 0L
            hostScreenLastActiveAtMs = System.currentTimeMillis()
        } else {
            appBackgroundSinceMs = System.currentTimeMillis()
            if (hostScreenWsStream != null) ensureHostScreenIdleWatcher()
        }
    }

    fun requestOpenHostScreen() {
        hostScreenStreamRequested = true
        hostScreenLastActiveAtMs = System.currentTimeMillis()
        hostScreenPausedSinceMs = 0L
        openHostScreenWs()
        setHostScreenStreamPaused(false)
    }

    private fun ensureHostScreenIdleWatcher() {
        if (hostScreenIdleWatchJob?.isActive == true) return
        hostScreenIdleWatchJob = viewModelScope.launch(Dispatchers.Default) {
            while (hostScreenWsStream != null) {
                kotlinx.coroutines.delay(5_000L)
                val now = System.currentTimeMillis()
                val pipOrFloat = com.dsh.remote.ui.screens.chat.HostScreenPipController.isInPip ||
                    com.dsh.remote.ui.screens.chat.HostScreenPipController.inAppFloatingVisible
                val bgTooLong = !appInForeground && !pipOrFloat &&
                    appBackgroundSinceMs > 0L && now - appBackgroundSinceMs >= 15_000L
                val pausedTooLong = hostScreenStreamPaused && !pipOrFloat &&
                    hostScreenPausedSinceMs > 0L && now - hostScreenPausedSinceMs >= 30_000L
                val idleTooLong = !pipOrFloat &&
                    hostScreenLastActiveAtMs > 0L && now - hostScreenLastActiveAtMs >= 180_000L &&
                    hostScreenStreamPaused
                if (bgTooLong || pausedTooLong || idleTooLong) {
                    val reason = when {
                        bgTooLong -> "app-background-15s"
                        pausedTooLong -> "hidden-paused-30s"
                        else -> "idle-180s"
                    }
                    android.util.Log.i("DshVM", "Auto-closing unused host screen stream ($reason)")
                    withContext(Dispatchers.Main) {
                        closeHostScreenWs()
                    }
                    break
                }
            }
        }
    }

    fun refreshHostScreenState() {
        val client = botClient()
        val remote = if (client == null) hostScreenRemoteBackend() else null
        if (client == null && remote == null) {
            if (activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) {
                hostScreenActionError = "当前连接未绑定 acdRemote 远程屏幕"
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = if (client != null) client.fetchHostScreenState() else remote!!.fetchHostScreenState()
            res.onSuccess { info ->
                withContext(Dispatchers.Main) {
                    hostScreenInfo = info
                    hostScreenActionError = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    hostScreenActionError = err.message ?: "读取主屏幕状态失败"
                }
            }
        }
    }

    fun setHostScreenEnabled(enabled: Boolean) {
        val client = botClient()
        val remote = if (client == null) hostScreenRemoteBackend() else null
        if (client == null && remote == null) {
            if (activeCodexEntry != null || activeAntigravityEntry != null || activeHermesEntry != null) {
                hostScreenActionError = "当前连接未绑定 acdRemote 远程屏幕"
            }
            return
        }
        if (hostScreenToggleBusy) return
        hostScreenToggleBusy = true
        hostScreenActionError = null
        viewModelScope.launch(Dispatchers.IO) {
            val res = if (client != null) client.setHostScreenEnabled(enabled) else remote!!.setHostScreenEnabled(enabled)
            res
                .onSuccess { info ->
                    withContext(Dispatchers.Main) {
                        hostScreenInfo = info
                        hostScreenToggleBusy = false
                        if (!info.enabled) {
                            closeHostScreenWs()
                        } else if (enabled) {
                            hostScreenStreamRequested = true
                            hostScreenLastActiveAtMs = System.currentTimeMillis()
                        }
                    }
                }
                .onFailure { err ->
                    withContext(Dispatchers.Main) {
                        hostScreenToggleBusy = false
                        hostScreenActionError = err.message ?: if (enabled) "开启屏幕失败" else "关闭屏幕失败"
                    }
                }
        }
    }

    private val hostScreenSurfaces = ArrayList<android.view.Surface>()

    fun attachHostScreenSurface(surface: android.view.Surface?) {
        if (surface == null) return
        synchronized(hostScreenSurfaces) {
            hostScreenSurfaces.remove(surface)
            hostScreenSurfaces.add(surface)
            hostScreenSurface = surface
        }
        hostScreenWsStream?.attachSurface(surface)
    }

    fun detachHostScreenSurface(surface: android.view.Surface) {
        var fallback: android.view.Surface? = null
        synchronized(hostScreenSurfaces) {
            hostScreenSurfaces.remove(surface)
            if (hostScreenSurface === surface) {
                fallback = hostScreenSurfaces.lastOrNull()
                hostScreenSurface = fallback
            }
        }
        if (fallback != null) {
            // PiP 关闭后把解码输出切回底层预览/全屏的 Surface，避免黑屏或停止渲染。
            hostScreenWsStream?.attachSurface(fallback)
        } else {
            hostScreenWsStream?.detachSurface(surface)
        }
    }

    fun openHostScreenWs() {
        val now = System.currentTimeMillis()
        hostScreenStreamRequested = true
        hostScreenLastActiveAtMs = now
        hostScreenPausedSinceMs = 0L
        val existing = hostScreenWsStream
        if (existing != null) {
            if (existing.isUsable()) {
                hostScreenSurface?.let { existing.attachSurface(it) }
                ensureHostScreenIdleWatcher()
                return
            }
            existing.close()
            hostScreenWsStream = null
        }
        fun onState(next: com.dsh.remote.gateway.HostScreenStreamState) {
            viewModelScope.launch(Dispatchers.Main) {
                if (hostScreenStreamState != next) hostScreenStreamState = next
            }
        }
        val client = botClient()
        if (client != null) {
            adoptHostScreenStream(client.openHostScreenWs(clientId = hostScreenClientId, onStateChange = ::onState))
            return
        }
        val remote = hostScreenRemoteBackend() ?: return
        hostScreenOpenJob?.cancel()
        hostScreenOpenJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                remote.openHostScreenWs(
                    clientId = hostScreenClientId,
                    label = android.os.Build.MODEL ?: "Android",
                    onStateChange = ::onState,
                )
            }.onSuccess { stream ->
                withContext(Dispatchers.Main) {
                    if (!hostScreenStreamRequested) {
                        stream.close()
                        return@withContext
                    }
                    hostScreenWsStream?.close()
                    adoptHostScreenStream(stream)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    hostScreenActionError = err.message ?: "打开主屏幕流失败"
                }
            }
        }
    }

    private fun adoptHostScreenStream(stream: com.dsh.remote.gateway.HostScreenWsStream) {
        hostScreenWsStream = stream
        hostScreenFlowJob?.cancel()
        hostScreenFlowJob = viewModelScope.launch(Dispatchers.Default) {
            launch { stream.cursorPosFlow.collect { _hostScreenCursorPos.value = it } }
            launch { stream.cursorShapeFlow.collect { _hostScreenCursorShape.value = it } }
            launch { stream.statsFlow.collect { _hostScreenStats.value = it } }
        }
        hostScreenSurface?.let { stream.attachSurface(it) }
        ensureHostScreenIdleWatcher()
    }

    fun closeHostScreenWs() {
        hostScreenOpenJob?.cancel()
        hostScreenOpenJob = null
        hostScreenIdleWatchJob?.cancel()
        hostScreenIdleWatchJob = null
        hostScreenFlowJob?.cancel()
        hostScreenFlowJob = null
        hostScreenStreamRequested = false
        hostScreenStreamPaused = false
        hostScreenPausedSinceMs = 0L
        hostScreenWsStream?.close()
        hostScreenWsStream = null
        hostScreenStreamState = com.dsh.remote.gateway.HostScreenStreamState()
        _hostScreenCursorPos.value = com.dsh.remote.gateway.HostScreenCursorPos()
        _hostScreenCursorShape.value = com.dsh.remote.gateway.HostScreenCursorShape()
        _hostScreenStats.value = com.dsh.remote.gateway.HostScreenStats()
    }

    fun setHostScreenStreamPaused(paused: Boolean) {
        hostScreenStreamPaused = paused
        if (paused) {
            if (hostScreenPausedSinceMs == 0L) hostScreenPausedSinceMs = System.currentTimeMillis()
        } else {
            hostScreenPausedSinceMs = 0L
            hostScreenLastActiveAtMs = System.currentTimeMillis()
        }
        hostScreenWsStream?.setStreamPaused(paused)
        if (hostScreenWsStream != null) ensureHostScreenIdleWatcher()
    }

    fun takeoverHostScreen(force: Boolean = false) {
        val stream = hostScreenWsStream
        if (stream != null) {
            stream.requestTakeover(force = force)
            return
        }
        val client = botClient()
        val remote = if (client == null) hostScreenRemoteBackend() else null
        if (client == null && remote == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = if (client != null) {
                client.takeoverHostScreen(hostScreenClientId, force = force)
            } else {
                remote!!.takeoverHostScreen(
                    clientId = hostScreenClientId,
                    label = android.os.Build.MODEL ?: "Android",
                    force = force,
                )
            }
            res
                .onSuccess { info ->
                    withContext(Dispatchers.Main) {
                        hostScreenInfo = info
                        val next = hostScreenStreamState.copy(
                            takenOver = info.holderClientId == hostScreenClientId,
                            holderLabel = info.holderLabel,
                            conflictHolderLabel = null,
                        )
                        hostScreenStreamState = next
                    }
                }
                .onFailure { err ->
                    if (err is com.dsh.remote.gateway.BotModeClient.ScreenStatusException && err.statusCode == 409) {
                        withContext(Dispatchers.Main) {
                            hostScreenStreamState = hostScreenStreamState.copy(
                                conflictHolderLabel = err.message ?: "其他端",
                            )
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            hostScreenActionError = err.message ?: "接管主屏幕失败"
                        }
                    }
                }
        }
    }

    fun releaseHostScreen() {
        val stream = hostScreenWsStream
        if (stream != null) {
            stream.releaseTakeover()
            return
        }
        val client = botClient()
        val remote = if (client == null) hostScreenRemoteBackend() else null
        if (client == null && remote == null) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = if (client != null) {
                client.releaseHostScreen(hostScreenClientId)
            } else {
                remote!!.releaseHostScreen(hostScreenClientId)
            }
            res.onSuccess { info ->
                    withContext(Dispatchers.Main) {
                        hostScreenInfo = info
                        val next = hostScreenStreamState.copy(
                            takenOver = false,
                            holderLabel = "",
                            conflictHolderLabel = null,
                        )
                        hostScreenStreamState = next
                    }
            }
        }
    }

    /**
     * 非 DSH 会话页点击「显示屏幕」时调用：读取状态 → 必要时开启 acdRemote 主屏共享 →
     * 建立屏幕流并恢复播放。DSH 页面沿用原有 PiP 快捷路径。
     */
    fun prepareHostScreenForViewing() {
        if (!supportsHostScreenForActive()) return
        val client = botClient()
        val remote = if (client == null) hostScreenRemoteBackend() else null
        if (client == null && remote == null) return
        hostScreenActionError = null
        viewModelScope.launch(Dispatchers.IO) {
            var info = runCatching {
                if (client != null) client.fetchHostScreenState().getOrThrow()
                else remote!!.fetchHostScreenState().getOrThrow()
            }.getOrNull()
            if (info?.enabled != true) {
                val enabled = runCatching {
                    if (client != null) client.setHostScreenEnabled(true).getOrThrow()
                    else remote!!.setHostScreenEnabled(true).getOrThrow()
                }.getOrNull()
                if (enabled != null) info = enabled
            }
            withContext(Dispatchers.Main) {
                if (info != null) hostScreenInfo = info
                hostScreenStreamRequested = true
                hostScreenLastActiveAtMs = System.currentTimeMillis()
                hostScreenPausedSinceMs = 0L
                openHostScreenWs()
                setHostScreenStreamPaused(false)
            }
        }
    }

    fun dismissHostScreenConflict() {
        hostScreenWsStream?.dismissConflict()
        hostScreenStreamState = hostScreenStreamState.copy(conflictHolderLabel = null)
    }

    fun sendHostScreenInput(input: JsonObject, overwriteMove: Boolean = false) {
        hostScreenLastActiveAtMs = System.currentTimeMillis()
        hostScreenWsStream?.sendInput(input, overwriteMove = overwriteMove)
    }

    // ---- Bot 工作区终端（独立 PTY WebSocket，不经过虚拟屏画面流） ----

    @Volatile private var terminalWsStream: TerminalWsStream? = null

    /** 启动宿主 PTY 会话；suspend 供终端页在 IO 协程里直接等待宿主返回 sessionId/cwd。 */
    suspend fun startBotTerminal(
        botId: String,
        cols: Int,
        rows: Int,
    ): Result<BotModeModels.BotTerminalSession> {
        val client = botClient() ?: return Result.failure(IllegalStateException("请先连接 DSH 网关"))
        if (botId.isBlank()) return Result.failure(IllegalStateException("缺少 BOT ID"))
        return client.terminalStart(botId, cols, rows)
    }

    /** 关闭当前终端 WebSocket；宿主在没有观看者时会自动销毁对应 PTY。 */
    fun closeBotTerminalWs() {
        terminalWsStream?.close()
        terminalWsStream = null
    }

    /** 打开指定 PTY 会话的 WebSocket 文本流，先关闭上一条避免重连叠加。 */
    fun openBotTerminalWs(
        botId: String,
        sessionId: String,
        cols: Int,
        rows: Int,
        callbacks: TerminalWsCallbacks,
    ): Boolean {
        val client = botClient() ?: return false
        if (botId.isBlank() || sessionId.isBlank()) return false
        closeBotTerminalWs()
        terminalWsStream = client.openTerminalWs(botId, sessionId, cols, rows, callbacks)
        return true
    }

    fun sendBotTerminalInput(data: String): Boolean {
        val stream = terminalWsStream ?: return false
        return stream.sendInput(data)
    }

    fun sendBotTerminalResize(cols: Int, rows: Int): Boolean {
        val stream = terminalWsStream ?: return false
        return stream.sendResize(cols, rows)
    }

    /** 显式结束一个终端会话（退出终端页或重启会话时调用）；失败不阻塞界面返回。 */
    fun stopBotTerminal(botId: String, sessionId: String? = null) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { client.terminalStop(botId, sessionId) }
        }
    }

    /** 优先经 WS 上行输入（跟手）；WS 不可用时回退 HTTP POST。 */
    fun sendBotScreenInput(botId: String, input: JsonObject) {
        val ws = screenWsStream
        if (ws != null) {
            // 原样透传输入 JSON（服务端 screen.human_input 解析），无需在客户端逐字段拆类型。
            val kind = (input["kind"] as? JsonPrimitive)?.content ?: ""
            ws.sendRaw(input.toString(), overwriteMove = kind == "move" || kind == "move_batch")
            return
        }
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.screenHumanInput(botId, input).onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenError = err.message ?: "发送屏幕交互失败"
                }
            }
        }
    }

    fun refreshBotScreenFiles(botId: String) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.screenListFiles(botId).onSuccess { list ->
                withContext(Dispatchers.Main) { botScreenFiles = list }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenError = err.message ?: "读取屏内文件失败"
                }
            }
        }
    }

    fun uploadUriToBotScreen(botId: String, uri: Uri) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            val name = resolveDisplayName(uri) ?: "upload_${System.currentTimeMillis()}"
            val bytes = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                withContext(Dispatchers.Main) {
                    actionMessage = "读取文件失败或文件为空"
                    actionUndo = null
                }
                return@launch
            }
            client.screenUploadFile(botId, name, bytes, mime).onSuccess {
                client.screenListFiles(botId).onSuccess { list ->
                    withContext(Dispatchers.Main) {
                        botScreenFiles = list
                        actionMessage = "已上传到虚拟屏：$name"
                        actionUndo = null
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    actionMessage = "上传到虚拟屏失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    fun deleteBotScreenFile(botId: String, name: String) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.screenDeleteFile(botId, name).onSuccess {
                client.screenListFiles(botId).onSuccess { list ->
                    withContext(Dispatchers.Main) { botScreenFiles = list }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    actionMessage = "删除文件失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    fun downloadAndShareBotScreenFile(botId: String, name: String) {
        val client = botClient() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            client.screenDownloadFile(botId, name).onSuccess { bytes ->
                val app = getApplication<Application>()
                val dir = File(app.cacheDir, "botscreen-downloads").apply { mkdirs() }
                val safeName = name.substringAfterLast('/').ifBlank { "download.bin" }
                val out = File(dir, safeName)
                out.writeBytes(bytes)
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", out)
                withContext(Dispatchers.Main) {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, app.contentResolver.getType(uri) ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { app.startActivity(intent) }.onFailure {
                        actionMessage = "已保存到缓存：${out.name}"
                        actionUndo = null
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    actionMessage = "下载失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    // =========================================================================
    // Agent 回复产物网关收发（`/botmode/api/artifacts*`）
    // =========================================================================

    fun refreshBotArtifacts(botId: String? = null, roomId: String? = null) {
        val client = botClient() ?: return
        botArtifactsLoading = true
        botArtifactsError = null
        viewModelScope.launch(Dispatchers.IO) {
            client.listArtifacts(botId = botId, roomId = roomId, limit = 200).onSuccess { list ->
                withContext(Dispatchers.Main) {
                    botArtifacts = list
                    botArtifactsLoading = false
                    botArtifactsError = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botArtifactsLoading = false
                    botArtifactsError = err.message ?: "读取网关产物列表失败"
                }
            }
        }
    }

    suspend fun downloadBotArtifactBytes(
        artifactId: String,
        botId: String? = null,
        inline: Boolean = false,
    ): Result<BotModeModels.DownloadedArtifact> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return client.downloadArtifact(artifactId = artifactId, botId = botId, inline = inline)
    }

    // =========================================================================
    // 产物下载：进度 / 通知 / 打开 / 下载目录偏好
    // =========================================================================

    /** 产物下载偏好（目录、通知开关），设置页修改后立即持久化。 */
    var downloadPrefs by mutableStateOf(DownloadPrefsStore.load(app))
        private set

    /**
     * 进行中与已完成的下载任务表：key = `artifact:<id>` / `bundle` / `presented:<path>`。
     * 完成态初始化时从本地索引恢复，切会话、页面重建或进程重启后仍保留「已保存 / 打开」。
     */
    var downloadTasks by mutableStateOf<Map<String, DownloadTaskState>>(DownloadHistoryStore.load(app))
        private set

    /** 活跃下载任务协程表：支持手动取消以及切换主机/断连重连时立即中止残留下载流。 */
    private val activeDownloadJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /** 取消指定的进行中下载任务，立刻中止底层 TCP/HTTP 流并清理状态。 */
    fun cancelDownloadTask(key: String) {
        val job = activeDownloadJobs.remove(key)
        job?.cancel()
        val cur = downloadTasks[key]
        if (cur != null && cur.isRunning) {
            downloadTasks = downloadTasks - key
        }
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            DshNotificationManager.cancelDownload(app, key)
        }
    }

    /** 切换主机、主动断开或强制重连时中止所有旧连接上的进行中下载，防止僵尸流拖垮新握手。 */
    private fun cancelAllActiveDownloads() {
        if (activeDownloadJobs.isEmpty()) return
        val keys = activeDownloadJobs.keys.toList()
        for (key in keys) {
            activeDownloadJobs.remove(key)?.cancel()
        }
        val cleaned = downloadTasks.filterValues { !it.isRunning }
        if (cleaned.size != downloadTasks.size) {
            downloadTasks = cleaned
        }
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            for (key in keys) {
                DshNotificationManager.cancelDownload(app, key)
            }
        }
    }

    fun updateDownloadPrefs(transform: (DownloadPreferences) -> DownloadPreferences) {
        val next = transform(downloadPrefs)
        downloadPrefs = next
        DownloadPrefsStore.save(getApplication(), next)
    }

    /** 设置页选定自定义下载目录（SAF 持久授权）。 */
    fun selectDownloadDirectory(uri: Uri) {
        val adopted = DownloadPrefsStore.adoptTree(getApplication(), uri)
        actionMessage = if (adopted != null) {
            downloadPrefs = adopted
            "下载目录已切换为：${adopted.directoryLabel}"
        } else {
            "该目录不可写入，仍使用系统下载目录"
        }
        actionUndo = null
    }

    /** 恢复为系统下载目录。 */
    fun resetDownloadDirectory() {
        downloadPrefs = DownloadPrefsStore.clearTree(getApplication())
        actionMessage = "下载目录已恢复为系统下载目录（Download）"
        actionUndo = null
    }

    fun openDownloadDirectory() {
        val app = getApplication<Application>()
        LocalDownloadStore.openDirectory(app, downloadPrefs).onFailure {
            actionMessage = "当前下载目录：${downloadPrefs.directoryLabel}"
            actionUndo = null
        }
    }

    fun downloadTask(key: String): DownloadTaskState? = downloadTasks[key]

    /** 关闭/清除某个已结束的下载任务卡片。 */
    fun dismissDownloadTask(key: String) {
        val task = downloadTasks[key] ?: return
        if (task.isRunning) return
        downloadTasks = downloadTasks - key
    }

    /** 打开已下载好的产物（下载完成后的「打开」按钮与完成通知共用）。 */
    fun openDownloadedFile(key: String) {
        val task = downloadTasks[key]
        if (task == null) {
            actionMessage = "找不到这条下载记录，请重新下载"
            actionUndo = null
            return
        }
        val saved = task.saved
        if (saved == null) {
            actionMessage = if (task.isFailed) {
                "这条文件的下载失败了，请重新下载"
            } else {
                "文件还未下载完成"
            }
            actionUndo = null
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            LocalDownloadStore.openAsync(app, saved).onSuccess {
                withContext(Dispatchers.IO) {
                    DshNotificationManager.cancelDownload(app, key)
                }
            }.onFailure { err ->
                actionMessage = "打开文件失败：${err.message ?: "请到 ${saved.location} 查看"}"
                actionUndo = null
            }
        }
    }

    /**
     * 通用下载流程：拉流（实时进度）→ 落盘（遵循设置里的下载目录）→ 完成通知 + 「打开」。
     */
    private fun startDownloadTask(
        key: String,
        fileName: String,
        busyId: String? = null,
        /** 下载前已知的真实总长（来自产物元数据）；HTTP 未给 Content-Length 时用它算百分比。 */
        expectedTotal: Long = 0L,
        fetch: suspend (onProgress: suspend (Long, Long) -> Unit) -> Result<BotModeModels.DownloadedArtifact>,
    ) {
        if (downloadTasks[key]?.isRunning == true) return
        val app = getApplication<Application>()
        val safeName = fileName.ifBlank { "artifact.bin" }
        botArtifactBusyId = busyId
        // 新任务只覆盖同 key 的旧状态；其它完成记录继续保留并持久化。
        // 旧逻辑每下载一个文件就只留最近 6 条完成态，会让仍在本地的文件重新显示成未下载。
        downloadTasks = downloadTasks + (
            key to DownloadTaskState(key = key, fileName = safeName, bytesTotal = expectedTotal)
            )
        DshNotificationManager.postDownloadProgress(app, key, safeName, 0L, expectedTotal)

        val job = viewModelScope.launch(Dispatchers.IO) {
            var lastNotifyAt = 0L
            var lastPercent = -2
            var lastHadSpeed = false
            val rateEstimator = DownloadRateEstimator()
            try {
            val result = fetch { received, rawTotal ->
                // HTTP 没给 Content-Length（chunked/兜底路径）时用元数据总长兜底，保证百分比可见
                val total = rawTotal.takeIf { it > 0L } ?: expectedTotal
                val now = System.currentTimeMillis()
                val (speedBps, etaSeconds) = rateEstimator.onProgress(received, total, now)
                withContext(Dispatchers.Main.immediate) {
                    val cur = downloadTasks[key] ?: return@withContext
                    if (cur.phase != DownloadPhase.RUNNING) return@withContext
                    downloadTasks = downloadTasks + (
                        key to cur.copy(
                            bytesReceived = received,
                            bytesTotal = total,
                            speedBps = speedBps,
                            etaSeconds = etaSeconds,
                            phase = DownloadPhase.RUNNING,
                        )
                        )
                }
                val percent = DownloadFormat.percent(received, total) ?: -1
                val speedAppeared = !lastHadSpeed && speedBps != null
                // 速度刚就绪、百分比变化、未知总长或距上次通知满 1 秒时刷新，确保大文件慢速下载也能实时看到速度与 ETA
                val shouldNotify = (now - lastNotifyAt >= 400L && (percent != lastPercent || percent < 0 || speedAppeared)) ||
                    (now - lastNotifyAt >= 1_000L)
                if (shouldNotify) {
                    lastNotifyAt = now
                    lastPercent = percent
                    lastHadSpeed = speedBps != null
                    DshNotificationManager.postDownloadProgress(
                        app, key, safeName, received, total, speedBps, etaSeconds,
                    )
                }
            }

            withContext(Dispatchers.Main.immediate) {
                val cur = downloadTasks[key]
                if (cur != null && cur.phase == DownloadPhase.RUNNING) {
                    downloadTasks = downloadTasks + (key to cur.copy(phase = DownloadPhase.SAVING))
                }
            }

            val saveResult = result.fold(
                onSuccess = { dl ->
                    val name = dl.filename.ifBlank { safeName }
                    val asPhoto = DownloadFormat.isImage(dl.mimeType, name)
                    LocalDownloadStore.save(
                        context = app,
                        fileName = name,
                        bytes = dl.bytes,
                        asPhoto = asPhoto,
                        prefs = downloadPrefs,
                        mimeHint = dl.mimeType,
                    ).map { it to dl }
                },
                onFailure = { Result.failure(it) },
            )

            val finalized = saveResult.map { (saved, dl) ->
                val completed = DownloadTaskState(
                    key = key,
                    fileName = saved.fileName,
                    phase = DownloadPhase.DONE,
                    bytesReceived = saved.sizeBytes,
                    bytesTotal = saved.sizeBytes,
                    saved = saved,
                    error = null,
                )
                DownloadHistoryStore.save(app, completed)
                DshNotificationManager.postDownloadComplete(app, key, saved)
                Triple(saved, dl, completed)
            }
            if (finalized.isFailure) {
                val reason = finalized.exceptionOrNull()?.message ?: "未知错误"
                DshNotificationManager.postDownloadFailed(app, key, safeName, reason)
            }

            withContext(Dispatchers.Main.immediate) {
                botArtifactBusyId = null
                finalized.onSuccess { (saved, dl, completed) ->
                    val cur = downloadTasks[key]
                    downloadTasks = downloadTasks + (key to completed.copy(startedAt = cur?.startedAt ?: completed.startedAt))
                    val size = DownloadFormat.formatBytes(saved.sizeBytes)
                    actionMessage = buildString {
                        append("已下载")
                        if (dl.source == "gateway") append("（经网关）")
                        append("：${saved.location} · $size")
                        if (saved.note.isNotBlank()) append(" · ${saved.note}")
                    }
                    actionUndo = null
                }.onFailure { err ->
                    val reason = err.message ?: "未知错误"
                    val cur = downloadTasks[key]
                    downloadTasks = downloadTasks + (
                        key to (cur ?: DownloadTaskState(key, safeName)).copy(
                            phase = DownloadPhase.FAILED,
                            error = reason,
                        )
                        )
                    actionMessage = "下载失败：$reason"
                    actionUndo = null
                }
            }
            } catch (_: CancellationException) {
                DshNotificationManager.cancelDownload(app, key)
                withContext(Dispatchers.Main.immediate) {
                    if (botArtifactBusyId == busyId) botArtifactBusyId = null
                    if (downloadTasks[key]?.isRunning == true) {
                        downloadTasks = downloadTasks - key
                    }
                }
            } finally {
                activeDownloadJobs.remove(key)
            }
        }
        activeDownloadJobs[key] = job
    }

    /** 经网关下载单个产物到本地（带进度、通知，完成后可「打开」）。 */
    fun downloadBotArtifactToLocal(artifact: BotModeModels.BotArtifact) {
        val client = botClient() ?: run {
            actionMessage = "未连接网关，无法下载产物"
            actionUndo = null
            return
        }
        val key = artifactDownloadKey(artifact.id)
        startDownloadTask(
            key = key,
            fileName = artifact.effectiveFilename.ifBlank { "artifact-${artifact.id}" },
            busyId = artifact.id,
            expectedTotal = artifact.sizeBytes,
        ) { onProgress ->
            client.downloadArtifact(
                artifactId = artifact.id,
                botId = artifact.botId.takeIf { it.isNotBlank() },
                filename = artifact.effectiveFilename,
                onProgress = onProgress,
            )
        }
    }

    /**
     * 对话交付文件（presented）下载：走 [downloadDeliverableViaGateway] 的网关优先通道，
     * 进度、通知、打开行为与产物面板一致。
     */
    fun downloadPresentedDeliverable(file: DshDeliverables.PresentedFile) {
        val key = presentedDownloadKey(file.path)
        startDownloadTask(key = key, fileName = file.fileName) { onProgress ->
            downloadDeliverableViaGateway(file.path, onProgress).map { raw ->
                BotModeModels.DownloadedArtifact(
                    artifactId = key,
                    filename = file.fileName,
                    mimeType = LocalDownloadStore.resolveMime(file.fileName),
                    bytes = raw,
                    source = "gateway",
                )
            }
        }
    }

    /**
     * 批量将多个产物经网关打包为 ZIP 下载至手机本地（`POST /botmode/api/artifacts/bundle`）。
     */
    fun downloadBotArtifactsBundleToLocal(
        ids: List<String> = emptyList(),
        botId: String? = null,
        roomId: String? = null,
        filename: String = "agent-artifacts.zip",
    ) {
        val client = botClient() ?: run {
            actionMessage = "未连接网关，无法打包下载产物"
            actionUndo = null
            return
        }
        startDownloadTask(key = BUNDLE_DOWNLOAD_KEY, fileName = filename, busyId = "__bundle__") { onProgress ->
            client.downloadArtifactsBundle(
                ids = ids,
                botId = botId,
                roomId = roomId,
                filename = filename,
                onProgress = onProgress,
            )
        }
    }

    // =========================================================================
    // 网关主目录文件传输（对接 dsh-quay-bot `/botmode/api/home-files/*`）
    // =========================================================================

    /** 浏览网关宿主机用户主目录下的远程文件夹。 */
    suspend fun listGatewayHomeFiles(path: String = ""): Result<BotModeModels.HomeFilesListing> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return withContext(Dispatchers.IO) { client.listHomeFiles(path) }
    }

    /** 读取网关主目录文件访问权限配置。 */
    suspend fun fetchGatewayHomeFilesConfig(): Result<BotModeModels.HomeFilesAccessConfig> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return withContext(Dispatchers.IO) { client.fetchHomeFilesConfig() }
    }

    /** 保存网关主目录文件访问权限配置。 */
    suspend fun saveGatewayHomeFilesConfig(
        enabled: Boolean,
        allowRoot: Boolean,
        allowedPaths: List<String>,
    ): Result<BotModeModels.HomeFilesAccessConfig> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return withContext(Dispatchers.IO) {
            client.saveHomeFilesConfig(enabled = enabled, allowRoot = allowRoot, allowedPaths = allowedPaths)
        }
    }

    /** 拉取网关远程文件内容用于在线预览（图片/文本）。 */
    suspend fun previewGatewayHomeFile(path: String): Result<BotModeModels.DownloadedHomeFile> {
        val client = botClient() ?: return Result.failure(IllegalStateException("未连接网关"))
        return withContext(Dispatchers.IO) { client.downloadHomeFile(path = path, inline = true) }
    }

    /**
     * 磁盘流式下载任务：网络响应直接写临时文件，再流式落盘到 MediaStore / SAF / Download 目录；
     * 进度与通知节流刷新，落盘历史与通知全部在 IO 线程执行，避免大文件/APK 下载触发 OOM 或 ANR。
     */
    private fun startHomeFileStreamDownloadTask(
        key: String,
        fileName: String,
        expectedTotal: Long = 0L,
        fetchToFile: suspend (
            destFile: java.io.File,
            onProgress: suspend (Long, Long) -> Unit,
        ) -> Result<BotModeModels.DownloadedHomeFileMeta>,
    ) {
        if (downloadTasks[key]?.isRunning == true) return
        val app = getApplication<Application>()
        val safeName = fileName.ifBlank { "download.bin" }
        val startedAt = System.currentTimeMillis()
        downloadTasks = downloadTasks + (
            key to DownloadTaskState(
                key = key,
                fileName = safeName,
                bytesTotal = expectedTotal,
                startedAt = startedAt,
            )
            )

        val job = viewModelScope.launch(Dispatchers.IO) {
            DshNotificationManager.postDownloadProgress(app, key, safeName, 0L, expectedTotal)
            val tmpDir = java.io.File(app.cacheDir, "home_downloads").apply { mkdirs() }
            val tmpFile = java.io.File(tmpDir, "dl_${java.util.UUID.randomUUID()}.tmp")
            var lastUiAt = 0L
            var lastNotifyAt = 0L
            var lastPercent = -2
            var lastHadSpeed = false
            var lastHadTotal = expectedTotal > 0L
            val rateEstimator = DownloadRateEstimator()
            try {
                val metaResult = fetchToFile(tmpFile) { received, rawTotal ->
                    val total = rawTotal.takeIf { it > 0L } ?: expectedTotal
                    val now = System.currentTimeMillis()
                    val (speedBps, etaSeconds) = rateEstimator.onProgress(received, total, now)
                    val finishedChunk = total > 0L && received >= total
                    val speedAppeared = !lastHadSpeed && speedBps != null
                    val totalAppeared = !lastHadTotal && total > 0L
                    if (now - lastUiAt >= 250L || finishedChunk || speedAppeared || totalAppeared) {
                        lastUiAt = now
                        if (total > 0L) lastHadTotal = true
                        withContext(Dispatchers.Main.immediate) {
                            val cur = downloadTasks[key] ?: return@withContext
                            if (cur.phase != DownloadPhase.RUNNING) return@withContext
                            downloadTasks = downloadTasks + (
                                key to cur.copy(
                                    bytesReceived = received,
                                    bytesTotal = total,
                                    speedBps = speedBps,
                                    etaSeconds = etaSeconds,
                                    phase = DownloadPhase.RUNNING,
                                )
                                )
                        }
                    }
                    val percent = DownloadFormat.percent(received, total) ?: -1
                    val shouldNotify = (now - lastNotifyAt >= 400L && (percent != lastPercent || percent < 0 || speedAppeared)) ||
                        (now - lastNotifyAt >= 1_000L)
                    if (shouldNotify) {
                        lastNotifyAt = now
                        lastPercent = percent
                        lastHadSpeed = speedBps != null
                        DshNotificationManager.postDownloadProgress(
                            app, key, safeName, received, total, speedBps, etaSeconds,
                        )
                    }
                }

                withContext(Dispatchers.Main.immediate) {
                    val cur = downloadTasks[key]
                    if (cur != null && cur.phase == DownloadPhase.RUNNING) {
                        downloadTasks = downloadTasks + (key to cur.copy(phase = DownloadPhase.SAVING))
                    }
                }

                val saveResult = metaResult.fold(
                    onSuccess = { meta ->
                        val name = meta.filename.ifBlank { safeName }
                        val asPhoto = DownloadFormat.isImage(meta.mimeType, name)
                        LocalDownloadStore.saveFromFile(
                            context = app,
                            fileName = name,
                            sourceFile = tmpFile,
                            asPhoto = asPhoto,
                            prefs = downloadPrefs,
                            mimeHint = meta.mimeType,
                        )
                    },
                    onFailure = { Result.failure(it) },
                )

                val completedResult = saveResult.map { saved ->
                    val completed = DownloadTaskState(
                        key = key,
                        fileName = saved.fileName,
                        phase = DownloadPhase.DONE,
                        bytesReceived = saved.sizeBytes,
                        bytesTotal = saved.sizeBytes,
                        saved = saved,
                        error = null,
                        startedAt = startedAt,
                    )
                    DownloadHistoryStore.save(app, completed)
                    DshNotificationManager.postDownloadComplete(app, key, saved)
                    saved to completed
                }
                if (completedResult.isFailure) {
                    val reason = completedResult.exceptionOrNull()?.message ?: "未知错误"
                    DshNotificationManager.postDownloadFailed(app, key, safeName, reason)
                }

                withContext(Dispatchers.Main.immediate) {
                    completedResult.onSuccess { (saved, completed) ->
                        downloadTasks = downloadTasks + (key to completed)
                        val size = DownloadFormat.formatBytes(saved.sizeBytes)
                        actionMessage = buildString {
                            append("已下载（经网关）：${saved.location} · $size")
                            if (saved.note.isNotBlank()) append(" · ${saved.note}")
                        }
                        actionUndo = null
                    }.onFailure { err ->
                        val reason = err.message ?: "未知错误"
                        val cur = downloadTasks[key]
                        downloadTasks = downloadTasks + (
                            key to (cur ?: DownloadTaskState(key, safeName, startedAt = startedAt)).copy(
                                phase = DownloadPhase.FAILED,
                                error = reason,
                            )
                            )
                        actionMessage = "下载失败：$reason"
                        actionUndo = null
                    }
                }
            } catch (_: CancellationException) {
                DshNotificationManager.cancelDownload(app, key)
                withContext(Dispatchers.Main.immediate) {
                    if (downloadTasks[key]?.isRunning == true) {
                        downloadTasks = downloadTasks - key
                    }
                }
            } finally {
                activeDownloadJobs.remove(key)
                runCatching { tmpFile.delete() }
            }
        }
        activeDownloadJobs[key] = job
    }

    /** 从网关远程下载单个宿主机文件到本机（磁盘流式传输，带实时进度、通知与「打开」能力）。 */
    fun downloadGatewayHomeFileToLocal(entry: BotModeModels.HomeFileEntry) {
        val client = botClient() ?: run {
            actionMessage = "未连接网关，无法下载远程文件"
            actionUndo = null
            return
        }
        val cleanPath = entry.path.trim().trimStart('/')
        if (cleanPath.isEmpty()) return
        val fileName = entry.name.ifBlank { cleanPath.substringAfterLast('/') }
        val key = homeFileDownloadKey(cleanPath)
        startHomeFileStreamDownloadTask(
            key = key,
            fileName = fileName,
            expectedTotal = if (entry.isFile) entry.size else 0L,
        ) { destFile, onProgress ->
            client.downloadHomeFileToFile(
                path = cleanPath,
                destFile = destFile,
                inline = false,
                filename = fileName,
                onProgress = onProgress,
            )
        }
    }

    /** 将网关宿主机整个远程文件夹打包为 ZIP 流式下载到本机。 */
    fun downloadGatewayHomeFolderZipToLocal(path: String, displayName: String = "") {
        val client = botClient() ?: run {
            actionMessage = "未连接网关，无法下载远程文件夹"
            actionUndo = null
            return
        }
        val cleanPath = path.trim().trimStart('/')
        if (cleanPath.isEmpty()) {
            actionMessage = "请先进入具体子文件夹后再打包下载"
            actionUndo = null
            return
        }
        val rawName = displayName.trim().ifBlank { cleanPath.substringAfterLast('/').ifBlank { "folder" } }
        val zipName = if (rawName.endsWith(".zip", ignoreCase = true)) rawName else "$rawName.zip"
        val key = homeFileDownloadKey(cleanPath)
        startHomeFileStreamDownloadTask(
            key = key,
            fileName = zipName,
            expectedTotal = 0L,
        ) { destFile, onProgress ->
            client.downloadHomeFileToFile(
                path = cleanPath,
                destFile = destFile,
                inline = false,
                filename = zipName,
                onProgress = onProgress,
            )
        }
    }

    /**
     * 从手机选择文件并通过网关发布为指定 BOT 的产物（`POST /botmode/api/artifacts`，网关上行发送）。
     */
    fun uploadUriAsBotArtifact(botId: String, uri: Uri, roomId: String? = null) {
        val client = botClient() ?: return
        botArtifactBusyId = "__upload__"
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            val name = resolveDisplayName(uri) ?: "artifact_${System.currentTimeMillis()}"
            val bytes = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                withContext(Dispatchers.Main) {
                    botArtifactBusyId = null
                    actionMessage = "读取文件失败或文件为空"
                    actionUndo = null
                }
                return@launch
            }
            client.publishArtifactBytes(
                botId = botId,
                filename = name,
                bytes = bytes,
                mimeType = mime,
                title = name,
                kind = "file",
                roomId = roomId,
            ).onSuccess { published ->
                val refreshed = client.listArtifacts(limit = 200).getOrNull()
                withContext(Dispatchers.Main) {
                    botArtifactBusyId = null
                    if (refreshed != null) {
                        botArtifacts = refreshed
                    } else {
                        botArtifacts = listOf(published) + botArtifacts.filterNot { it.id == published.id }
                    }
                    actionMessage = "已通过网关发送产物：${published.effectiveFilename}"
                    actionUndo = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botArtifactBusyId = null
                    actionMessage = "网关发送产物失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    fun deleteBotArtifact(artifactId: String, botId: String? = null) {
        val client = botClient() ?: return
        botArtifactBusyId = artifactId
        viewModelScope.launch(Dispatchers.IO) {
            client.deleteArtifact(artifactId, botId).onSuccess {
                withContext(Dispatchers.Main) {
                    botArtifactBusyId = null
                    botArtifacts = botArtifacts.filterNot { it.id == artifactId }
                    actionMessage = "已删除产物"
                    actionUndo = null
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botArtifactBusyId = null
                    actionMessage = "删除产物失败：${err.message ?: "未知错误"}"
                    actionUndo = null
                }
            }
        }
    }

    /**
     * 产物交付下载统一走网关通道（`/botmode/api/artifacts*` 懒同步 + 流式下载）：
     * 1. 若命中网关已有产物（按 `sourcePath` 或文件名匹配），直接经 `GET /botmode/api/artifacts/download` 下载；
     * 2. 若当前处于 BOT 模式且网关支持 `dsh-botmode`，先通过 `POST /botmode/api/artifacts`（`filePath`）懒同步到网关再下载；
     * 3. 网关未安装插件或路径位于普通会话工作区时，无缝回落至 `LiveSession.downloadDeliverableBytes`。
     */
    suspend fun downloadDeliverableViaGateway(
        path: String,
        onProgress: (suspend (Long, Long) -> Unit)? = null,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val live = activeLive ?: return@withContext Result.failure(IllegalStateException("会话未就绪"))
        val client = botClient()
        val targetBot = activeBot()
        val normalizedTarget = path.trim()
        val baseName = com.dsh.remote.gateway.DshDeliverables.basename(normalizedTarget)
        if (client != null && (selectedMode == ChatMode.BOT || botModeState?.supported != false)) {
            val cached = botArtifacts.firstOrNull { art ->
                (targetBot == null || art.botId.isBlank() || art.botId == targetBot.id) && (
                    art.sourcePath.equals(normalizedTarget, ignoreCase = false) ||
                        (art.sourcePath.isNotBlank() && normalizedTarget.endsWith(art.sourcePath)) ||
                        (baseName.isNotBlank() && art.filename == baseName)
                    )
            }
            if (cached != null) {
                val cachedProgress: (suspend (Long, Long) -> Unit)? = onProgress?.let { cb ->
                    { received, rawTotal -> cb(received, rawTotal.takeIf { it > 0L } ?: cached.sizeBytes) }
                }
                val dl = client.downloadArtifact(
                    artifactId = cached.id,
                    botId = cached.botId.takeIf { it.isNotBlank() } ?: targetBot?.id,
                    filename = baseName.ifBlank { cached.effectiveFilename },
                    onProgress = cachedProgress,
                )
                if (dl.isSuccess && dl.getOrThrow().bytes.isNotEmpty()) {
                    return@withContext Result.success(dl.getOrThrow().bytes)
                }
            }
            if (targetBot != null && normalizedTarget.isNotBlank()) {
                val pub = client.publishArtifactJson(
                    botId = targetBot.id,
                    title = baseName,
                    filename = baseName,
                    kind = "deliverable",
                    filePath = normalizedTarget,
                )
                if (pub.isSuccess) {
                    val created = pub.getOrThrow()
                    val createdProgress: (suspend (Long, Long) -> Unit)? = onProgress?.let { cb ->
                        { received, rawTotal -> cb(received, rawTotal.takeIf { it > 0L } ?: created.sizeBytes) }
                    }
                    val dl = client.downloadArtifact(
                        artifactId = created.id,
                        botId = targetBot.id,
                        filename = baseName.ifBlank { created.effectiveFilename },
                        onProgress = createdProgress,
                    )
                    if (dl.isSuccess && dl.getOrThrow().bytes.isNotEmpty()) {
                        return@withContext Result.success(dl.getOrThrow().bytes)
                    }
                }
            }
        }
        live.downloadDeliverableBytes(path, onProgress)
    }

    fun saveBotRoutine(
        botId: String,
        name: String,
        cron: String,
        prompt: String,
        routineId: String? = null,
        tz: String = java.util.TimeZone.getDefault().id,
    ) {
        val client = botClient() ?: return
        val token = beginPendingAction(if (routineId.isNullOrBlank()) "正在创建定时任务…" else "正在保存定时任务…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.routineSave(
                    botId = botId,
                    name = name,
                    cron = cron,
                    prompt = prompt,
                    enabled = true,
                    routineId = routineId,
                    tz = tz,
                ).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        applyBotModeSnapshot(res.state)
                        actionMessage = if (routineId.isNullOrBlank()) "已创建定时任务" else "已更新定时任务"
                        actionUndo = null
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        actionMessage = "保存定时任务失败：${err.message ?: "未知错误"}"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    fun toggleBotRoutine(routineId: String, enabled: Boolean) {
        val client = botClient() ?: return
        val seq = routineToggleIntent.put(routineId, enabled)
        reapplyBotModeOverlay()
        viewModelScope.launch(Dispatchers.IO) {
            client.routineToggle(routineId, enabled).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    routineToggleIntent.clear(routineId, seq)
                    applyBotModeSnapshot(res.state)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    routineToggleIntent.clear(routineId, seq)
                    reapplyBotModeOverlay()
                    actionMessage = err.message ?: "操作失败"
                    actionUndo = null
                }
            }
        }
    }

    fun runBotRoutine(routineId: String) {
        val client = botClient() ?: return
        val token = beginPendingAction("正在触发定时任务…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                client.routineRun(routineId).onSuccess { res ->
                    withContext(Dispatchers.Main) {
                        applyBotModeSnapshot(res.state)
                        actionMessage = "已触发定时任务"
                        actionUndo = null
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        actionMessage = err.message ?: "触发失败"
                        actionUndo = null
                    }
                }
            } finally {
                endPendingAction(token)
            }
        }
    }

    fun deleteBotRoutine(routineId: String) {
        val client = botClient() ?: return
        val seq = routineDeleteIntent.put(routineId, true)
        reapplyBotModeOverlay()
        viewModelScope.launch(Dispatchers.IO) {
            client.routineDelete(routineId).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    routineDeleteIntent.clear(routineId, seq)
                    applyBotModeSnapshot(res.state)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    routineDeleteIntent.clear(routineId, seq)
                    reapplyBotModeOverlay()
                    actionMessage = err.message ?: "删除失败"
                    actionUndo = null
                }
            }
        }
    }

    fun decideBotApproval(approvalId: String, decision: String) {
        val client = botClient() ?: return
        val seq = botApprovalDismissIntent.put(approvalId, true)
        reapplyBotModeOverlay()
        viewModelScope.launch(Dispatchers.IO) {
            client.decideApproval(approvalId, decision).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    botApprovalDismissIntent.clear(approvalId, seq)
                    applyBotModeSnapshot(res.state)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botApprovalDismissIntent.clear(approvalId, seq)
                    reapplyBotModeOverlay()
                    actionMessage = err.message ?: "审批操作失败"
                    actionUndo = null
                }
            }
        }
    }

    fun decideBotQuestion(questionId: String, answers: JsonObject) {
        val client = botClient() ?: return
        val seq = botQuestionDismissIntent.put(questionId, true)
        reapplyBotModeOverlay()
        viewModelScope.launch(Dispatchers.IO) {
            client.decideQuestion(questionId, answers).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    botQuestionDismissIntent.clear(questionId, seq)
                    applyBotModeSnapshot(res.state)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botQuestionDismissIntent.clear(questionId, seq)
                    reapplyBotModeOverlay()
                    actionMessage = err.message ?: "提交回答失败"
                    actionUndo = null
                }
            }
        }
    }

    fun decideBotScreenHelp(helpId: String, decision: String = "release", note: String = "") {
        val client = botClient() ?: return
        val seq = botScreenHelpDismissIntent.put(helpId, true)
        reapplyBotModeOverlay()
        viewModelScope.launch(Dispatchers.IO) {
            client.decideScreenHelp(helpId, decision, note).onSuccess { res ->
                withContext(Dispatchers.Main) {
                    botScreenHelpDismissIntent.clear(helpId, seq)
                    applyBotModeSnapshot(res.state)
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    botScreenHelpDismissIntent.clear(helpId, seq)
                    reapplyBotModeOverlay()
                    actionMessage = err.message ?: "操作失败"
                    actionUndo = null
                }
            }
        }
    }
}
