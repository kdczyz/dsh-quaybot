package com.dsh.remote.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.dsh.remote.quayremote.QuayRemoteModels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * 同账号「同域网优先直连 + 超时/跨网自动回退中继」端点选择器。
 *
 * 规则：
 * 1. 纯蜂窝网络或宿主机未上报 `lanEndpoints` 时 0ms 跳过探测，直接返回 Relay；
 * 2. 候选地址按「同子网 CIDR > IPv4 > ULA IPv6」排序，取前 3 个并发探测 `/__dsh/health`；
 * 3. **强安全校验**：探测响应必须匹配 `hostId` 与（如已下发）`e2eFingerprint` / `e2eKid`，
 *    防止跨 Wi-Fi 同 IP 连错他人设备；
 * 4. 探测总超时封顶 [totalTimeoutMs]（默认 1000ms），超时或失败立即回退 Relay。
 */
internal object EndpointSelector {

    enum class Route { LAN, RELAY }

    /** 四级传输路径优先级模型：LAN → P2P (WebRTC) → TURN → Relay。 */
    enum class TransportTier { LAN, P2P, TURN, RELAY }

    data class TransportPlan(val tiers: List<TransportTier>, val relayFallbacks: List<String>)

    fun buildTransportPlan(
        lanAvailable: Boolean,
        hasLanCandidates: Boolean,
        webrtcEnabled: Boolean = true,
        forceRelay: Boolean = false,
        turnAvailable: Boolean = false,
        relayFallbacks: List<String> = QuayRemoteModels.ALL_BASE_URLS,
    ): TransportPlan {
        val tiers = mutableListOf<TransportTier>()
        if (!forceRelay && lanAvailable && hasLanCandidates) tiers += TransportTier.LAN
        if (!forceRelay && webrtcEnabled) {
            tiers += TransportTier.P2P
            if (turnAvailable) tiers += TransportTier.TURN
        }
        tiers += TransportTier.RELAY
        return TransportPlan(tiers = tiers, relayFallbacks = relayFallbacks)
    }

    /** 并发探测多中继域名 `/healthz`（接入熔断记忆），首选健康直接返回，否则按最快 RTT 故障转移。 */
    suspend fun selectReachableRelay(
        candidates: List<String> = emptyList(),
        preferred: String = QuayRemoteModels.DEFAULT_BASE_URL,
        totalTimeoutMs: Long = 3_000L,
        circuit: RelayCircuitBreaker = RelayCircuitBreaker.shared,
    ): Selection {
        val rawPool = if (candidates.isNotEmpty()) {
            (listOf(preferred) + candidates).map { RelayCircuitBreaker.cleanBaseUrl(it) }.distinct()
        } else {
            RelayCircuitBreaker.buildCandidateList(preferred)
        }
        val filtered = rawPool
            .filter { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
        val ordered = circuit.orderCandidates(filtered)
        if (ordered.isEmpty()) {
            return Selection(Route.RELAY, QuayRemoteModels.DEFAULT_BASE_URL, reason = "no-candidates")
        }
        val client = buildProbeClient(
            connectTimeoutMs = 1_500L,
            readTimeoutMs = 1_500L,
            callTimeoutMs = 2_000L,
            socketFactory = null,
        )
        suspend fun probe(baseUrl: String): Selection? {
            val started = System.currentTimeMillis()
            return try {
                val req = Request.Builder().url("$baseUrl/healthz").get().header("Cache-Control", "no-store").build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (RelayCircuitBreaker.shouldFailoverStatus(resp.code)) {
                            circuit.recordFailure(baseUrl, "HTTP ${resp.code}", immediateOpen = resp.code >= 502)
                        }
                        return@use null
                    }
                    circuit.recordSuccess(baseUrl)
                    Selection(Route.RELAY, baseUrl, rttMs = (System.currentTimeMillis() - started).coerceAtLeast(0L), reason = "health-ok")
                }
            } catch (e: Exception) {
                circuit.recordFailure(baseUrl, e.message ?: e.javaClass.simpleName, immediateOpen = RelayCircuitBreaker.isImmediateTripError(e))
                null
            }
        }

        return withTimeoutOrNull(totalTimeoutMs) {
            coroutineScope {
                probe(ordered.first())?.let { return@coroutineScope it.copy(reason = "primary-ok") }
                val hits = ordered.drop(1).map { url -> async(Dispatchers.IO) { probe(url) } }
                    .awaitAll()
                    .filterNotNull()
                    .sortedBy { it.rttMs }
                hits.firstOrNull()?.copy(reason = "fallback-ok")
                    ?: Selection(Route.RELAY, ordered.first(), reason = "all-probes-failed")
            }
        } ?: Selection(Route.RELAY, ordered.first(), reason = "probe-timeout")
    }

    /**
     * 连接策略已统一为自动四级选路（LAN → P2P (WebRTC) → TURN → Relay）。
     * 旧包升级与新包安装一律解析为 [AUTO]，不再锚定单一中继连接。
     */
    enum class ConnectionMode(val prefValue: String, val label: String) {
        AUTO("auto", "自动"),
        RELAY("relay", "中继连接"),
        LAN("lan", "同域网连接");

        companion object {
            const val PREF_KEY = "connection_route_mode_v1"

            @Suppress("UNUSED_PARAMETER")
            fun fromPref(raw: String?): ConnectionMode = AUTO
        }
    }

    data class Selection(
        val route: Route,
        val baseUrl: String,
        val rttMs: Long = -1L,
        val reason: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }
    /** 复用单一底层 OkHttpClient（避免每次 LAN 探测泄漏 Dispatcher 线程与 ConnectionPool）。 */
    private val baseProbeClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    private fun buildProbeClient(
        connectTimeoutMs: Long,
        readTimeoutMs: Long,
        callTimeoutMs: Long,
        socketFactory: SocketFactory?,
    ): OkHttpClient = baseProbeClient.newBuilder()
        .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        .apply {
            if (socketFactory != null) socketFactory(socketFactory)
        }
        .build()

    /** 纯函数：验证探测地址是否为合法私网地址（RFC1918 IPv4 或 ULA IPv6）。 */
    fun isPrivateLanIp(raw: String): Boolean {
        val ip = raw.trim().lowercase()
        val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(ip)
        if (ipv4 != null) {
            val parts = ipv4.groupValues.drop(1).map { it.toInt() }
            if (parts.any { it !in 0..255 }) return false
            val (a, b) = parts
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }
        return ip.contains(':') && (ip.startsWith("fc") || ip.startsWith("fd"))
    }

    /** 纯函数：按本机网段匹配度排序 LAN 候选地址，最多取 [limit] 条并发探测。 */
    fun rankCandidates(
        endpoints: List<QuayRemoteModels.LanEndpoint>,
        localPrefixes: List<String> = emptyList(),
        limit: Int = 3,
    ): List<QuayRemoteModels.LanEndpoint> {
        val valid = endpoints.filter { isPrivateLanIp(it.ip) && it.port in 1..65535 }
        return valid.sortedWith(
            compareByDescending<QuayRemoteModels.LanEndpoint> { ep ->
                localPrefixes.any { prefix -> matchesPrefix(ep.ip, prefix) }
            }.thenBy { ep -> if (ep.family == 4) 0 else 1 },
        ).take(limit.coerceAtLeast(1))
    }

    private fun matchesPrefix(ip: String, prefix: String): Boolean {
        val p = prefix.trim()
        if (p.isEmpty()) return false
        val slash = p.indexOf('/')
        val base = if (slash >= 0) p.substring(0, slash) else p
        // /24 快速前缀比较；其余精确匹配前三段或 IPv6 前缀。
        val ipSegs = ip.split('.')
        val baseSegs = base.split('.')
        if (ipSegs.size == 4 && baseSegs.size == 4) {
            return ipSegs[0] == baseSegs[0] && ipSegs[1] == baseSegs[1] && ipSegs[2] == baseSegs[2]
        }
        return ip.startsWith(base.take(9), ignoreCase = true)
    }

    data class LanNetworkInfo(
        val available: Boolean,
        val prefixes: List<String> = emptyList(),
        val socketFactory: SocketFactory? = null,
    )

    /** 读取当前活跃 Wi-Fi / 以太网信息，避免纯蜂窝网络浪费探测时间或被 VPN 劫持。 */
    fun inspectLanNetwork(context: Context): LanNetworkInfo = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return LanNetworkInfo(available = false)
        val active: Network = cm.activeNetwork ?: return LanNetworkInfo(available = false)
        val caps = cm.getNetworkCapabilities(active) ?: return LanNetworkInfo(available = false)
        val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!isLan) return LanNetworkInfo(available = false)
        val lp = cm.getLinkProperties(active)
        val prefixes = lp?.linkAddresses.orEmpty().mapNotNull { la ->
            val host = la.address?.hostAddress?.substringBefore('%') ?: return@mapNotNull null
            if (isPrivateLanIp(host)) "$host/${la.prefixLength}" else null
        }
        LanNetworkInfo(available = true, prefixes = prefixes, socketFactory = active.socketFactory)
    }.getOrDefault(LanNetworkInfo(available = false))

    /** 纯函数：强校验 `/__dsh/health` JSON 响应是否属于目标宿主机（兼容 dsh-remote 的 tunnelId/fingerprint/pskKid 字段）。 */
    fun verifyHealthIdentity(
        body: String,
        expectedHostId: String,
        expectedFingerprint: String,
        expectedKid: String,
    ): Boolean {
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
        val ok = obj["ok"]?.jsonPrimitive?.content?.equals("false", ignoreCase = true) != true
        if (!ok) return false
        val actualHostId = obj["hostId"]?.jsonPrimitive?.content.orEmpty()
        if (actualHostId.isNotBlank() && expectedHostId.isNotBlank() &&
            !actualHostId.equals(expectedHostId, ignoreCase = true)
        ) return false
        val actualTunnelId = obj["tunnelId"]?.jsonPrimitive?.content.orEmpty()
        val actualFp = obj["e2eFingerprint"]?.jsonPrimitive?.content
            ?: obj["fingerprint"]?.jsonPrimitive?.content
            ?: (obj["e2e"] as? JsonObject)?.get("fingerprint")?.jsonPrimitive?.content
            ?: ""
        if (expectedFingerprint.isNotBlank()) {
            if (actualFp.isBlank() || !actualFp.equals(expectedFingerprint, ignoreCase = false)) {
                return false
            }
        }
        val actualKid = obj["e2eKid"]?.jsonPrimitive?.content
            ?: obj["pskKid"]?.jsonPrimitive?.content
            ?: (obj["e2e"] as? JsonObject)?.get("kid")?.jsonPrimitive?.content
            ?: ""
        if (expectedFingerprint.isBlank() && expectedKid.isNotBlank()) {
            if (actualKid.isBlank() || !actualKid.equals(expectedKid, ignoreCase = false)) {
                return false
            }
        }
        // 至少要有一种身份标识匹配，防止盲信无身份 health 响应。
        return actualHostId.isNotBlank() || actualFp.isNotBlank() || actualKid.isNotBlank() || actualTunnelId.isNotBlank()
    }

    /** 纯函数：滞回判定（避免 Relay ↔ LAN 边界频繁抖动切换）。 */
    fun shouldUpgradeRelayToLan(lanRttMs: Long, relayRttMs: Long): Boolean {
        if (lanRttMs < 0L) return false
        if (relayRttMs <= 0L) return lanRttMs <= 15L
        return lanRttMs * 2 < relayRttMs || (relayRttMs - lanRttMs) >= 20L
    }

    /** 并发探测局域网候选地址；超时/不在同网/校验失败均自动回退到 [relayUrl]。 */
    suspend fun selectBestEndpoint(
        host: QuayRemoteModels.Host,
        relayUrl: String,
        isLanTransportAvailable: Boolean,
        localPrefixes: List<String> = emptyList(),
        socketFactory: SocketFactory? = null,
        connectTimeoutMs: Long = 500L,
        totalTimeoutMs: Long = 1_400L,
    ): Selection {
        if (!isLanTransportAvailable) {
            return Selection(Route.RELAY, relayUrl, reason = "non-lan-network")
        }
        val candidates = rankCandidates(host.lanEndpoints, localPrefixes)
        if (candidates.isEmpty()) {
            return Selection(Route.RELAY, relayUrl, reason = "no-lan-candidates")
        }
        val probeClient = buildProbeClient(
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = 1_000L,
            callTimeoutMs = 1_200L,
            socketFactory = socketFactory,
        )

        val hit = withTimeoutOrNull(totalTimeoutMs) {
            coroutineScope {
                candidates.map { ep ->
                    async(Dispatchers.IO) {
                        probeSingle(probeClient, ep, host)
                    }
                }.awaitAll().filterNotNull().minByOrNull { it.rttMs }
            }
        }
        return hit ?: Selection(Route.RELAY, relayUrl, reason = "lan-timeout-or-mismatch")
    }

    /** 直接探测已缓存的 LAN 基址 `/__dsh/health`，避免重连时额外走公网拉取 `fetchHosts()`。 */
    suspend fun probeCachedEndpoint(
        baseUrl: String,
        expectedHostId: String,
        expectedFingerprint: String = "",
        expectedKid: String = "",
        socketFactory: SocketFactory? = null,
        connectTimeoutMs: Long = 600L,
        totalTimeoutMs: Long = 1_500L,
    ): Boolean {
        val clean = baseUrl.trimEnd('/')
        if (clean.isBlank()) return false
        val client = buildProbeClient(
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = 1_100L,
            callTimeoutMs = 1_300L,
            socketFactory = socketFactory,
        )
        val req = Request.Builder()
            .url("$clean/__dsh/health")
            .get()
            .header("Cache-Control", "no-store")
            .build()
        return withTimeoutOrNull(totalTimeoutMs) {
            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = resp.body?.string().orEmpty()
                    verifyHealthIdentity(
                        body = body,
                        expectedHostId = expectedHostId,
                        expectedFingerprint = expectedFingerprint,
                        expectedKid = expectedKid,
                    )
                }
            }.getOrDefault(false)
        } ?: false
    }

    private fun probeSingle(
        client: OkHttpClient,
        ep: QuayRemoteModels.LanEndpoint,
        host: QuayRemoteModels.Host,
    ): Selection? {
        val base = ep.baseUrl()
        val req = Request.Builder()
            .url("$base/__dsh/health")
            .get()
            .header("Cache-Control", "no-store")
            .build()
        val started = System.currentTimeMillis()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val ok = verifyHealthIdentity(
                    body = body,
                    expectedHostId = host.hostId,
                    expectedFingerprint = host.e2eFingerprint,
                    expectedKid = host.e2eKid,
                )
                if (!ok) return@use null
                val rtt = (System.currentTimeMillis() - started).coerceAtLeast(0L)
                Selection(Route.LAN, base, rttMs = rtt, reason = "lan-verified")
            }
        }.getOrNull()
    }
}
