package com.dsh.remote.net

import com.dsh.remote.quayremote.QuayRemoteModels
import java.util.concurrent.ConcurrentHashMap

/**
 * 中继多域名熔断路由器（纯 Kotlin，无 Android 依赖，与插件端 `relay-router.mjs` 契约一致）：
 * - 首选域名属于官方 9 域之一时，自动展开全部 9 域作为容灾候选池；
 * - 首选域名为用户自定义私有中转域时，严格隔离为单域，绝不将账号/凭据发往官方域名；
 * - 连续失败达到阈值（默认 2 次）或命中 DNS/超时/连接拒绝/TLS 等域级错误时立即熔断；
 * - 冷却窗口指数递增（60s → 120s → 240s → 上限 300s）；并发命中已熔断域时不重复翻倍；
 * - 任意成功立即清零并记住最近健康域名置顶；全部熔断时按冷却最早到期顺序半开探测。
 */
class RelayCircuitBreaker(
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val baseCooldownMs: Long = DEFAULT_BASE_COOLDOWN_MS,
    private val maxCooldownMs: Long = DEFAULT_MAX_COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class DomainState(
        var failures: Int = 0,
        var openUntilMs: Long = 0L,
        var cooldownMs: Long = 0L,
        var lastError: String? = null,
    )

    data class TripResult(
        val opened: Boolean,
        val openUntilMs: Long,
        val failures: Int,
    )

    data class DomainSnapshot(
        val state: String,
        val failures: Int,
        val retryAfterMs: Long,
        val lastError: String?,
    )

    private val states = ConcurrentHashMap<String, DomainState>()
    @Volatile private var lastHealthyUrl: String? = null

    fun recordSuccess(rawUrl: String) {
        val key = cleanBaseUrl(rawUrl)
        if (key.isEmpty()) return
        synchronized(this) {
            val st = states.getOrPut(key) { DomainState() }
            st.failures = 0
            st.openUntilMs = 0L
            st.cooldownMs = 0L
            st.lastError = null
            lastHealthyUrl = key
        }
    }

    fun recordFailure(
        rawUrl: String,
        error: String? = null,
        immediateOpen: Boolean = false,
    ): TripResult {
        val key = cleanBaseUrl(rawUrl)
        if (key.isEmpty()) return TripResult(opened = false, openUntilMs = 0L, failures = 0)
        val now = clock()
        return synchronized(this) {
            val st = states.getOrPut(key) { DomainState() }
            st.failures += 1
            if (!error.isNullOrBlank()) {
                st.lastError = error.take(200)
            }
            if (st.openUntilMs > now) {
                // 已处于熔断期（并发失败），不重复翻倍冷却时间
                return@synchronized TripResult(opened = false, openUntilMs = st.openUntilMs, failures = st.failures)
            }
            if (immediateOpen || st.failures >= failureThreshold.coerceAtLeast(1)) {
                st.cooldownMs = if (st.cooldownMs > 0L) {
                    (st.cooldownMs * 2L).coerceAtMost(maxCooldownMs)
                } else {
                    baseCooldownMs
                }
                st.openUntilMs = now + st.cooldownMs
                if (lastHealthyUrl == key) lastHealthyUrl = null
                TripResult(opened = true, openUntilMs = st.openUntilMs, failures = st.failures)
            } else {
                TripResult(opened = false, openUntilMs = st.openUntilMs, failures = st.failures)
            }
        }
    }

    fun isOpen(rawUrl: String): Boolean {
        val key = cleanBaseUrl(rawUrl)
        val st = states[key] ?: return false
        return st.openUntilMs > clock()
    }

    fun orderCandidates(
        candidates: List<String>,
        preferLastHealthy: Boolean = true,
    ): List<String> {
        val unique = candidates.map(::cleanBaseUrl).filter { it.isNotEmpty() }.distinct()
        val now = clock()
        val closed = ArrayList<String>(unique.size)
        val open = ArrayList<Pair<String, Long>>()
        synchronized(this) {
            for (url in unique) {
                val st = states[url]
                if (st != null && st.openUntilMs > now) {
                    open += url to st.openUntilMs
                } else {
                    closed += url
                }
            }
            val healthy = lastHealthyUrl
            if (preferLastHealthy && healthy != null) {
                val idx = closed.indexOf(healthy)
                if (idx > 0) {
                    closed.removeAt(idx)
                    closed.add(0, healthy)
                }
            }
        }
        open.sortBy { it.second }
        return closed + open.map { it.first }
    }

    fun snapshot(candidates: List<String>? = null): Map<String, DomainSnapshot> {
        val now = clock()
        val keys = if (!candidates.isNullOrEmpty()) {
            candidates.map(::cleanBaseUrl).filter { it.isNotEmpty() }.distinct()
        } else {
            states.keys.toList()
        }
        return synchronized(this) {
            keys.associateWith { key ->
                val st = states[key]
                if (st == null) {
                    DomainSnapshot(state = "closed", failures = 0, retryAfterMs = 0L, lastError = null)
                } else {
                    val retryAfter = (st.openUntilMs - now).coerceAtLeast(0L)
                    val state = when {
                        retryAfter > 0L -> "open"
                        st.failures > 0 -> "half_open"
                        else -> "closed"
                    }
                    DomainSnapshot(state = state, failures = st.failures, retryAfterMs = retryAfter, lastError = st.lastError)
                }
            }
        }
    }

    fun getLastHealthyUrl(): String? = lastHealthyUrl

    fun reset() {
        synchronized(this) {
            states.clear()
            lastHealthyUrl = null
        }
    }

    companion object {
        const val DEFAULT_FAILURE_THRESHOLD = 2
        const val DEFAULT_BASE_COOLDOWN_MS = 60_000L
        const val DEFAULT_MAX_COOLDOWN_MS = 300_000L

        /** 全局共享熔断器：`EndpointSelector`、`QuayRemoteClient`、`GatewayViewModel` 共享健康状态。 */
        val shared = RelayCircuitBreaker()

        private val BUILT_IN_RELAY_SET: Set<String> = QuayRemoteModels.ALL_BASE_URLS
            .map { cleanBaseUrl(it).lowercase() }
            .toSet()

        fun cleanBaseUrl(raw: String?): String = raw.orEmpty().trim().trimEnd('/')

        fun isBuiltInRelayUrl(rawUrl: String?): Boolean {
            val cleaned = cleanBaseUrl(rawUrl).lowercase()
            return cleaned.isNotEmpty() && cleaned in BUILT_IN_RELAY_SET
        }

        /**
         * 构造候选域名列表：
         * - 官方 9 域之一：自动展开全部 9 域（首选置顶）；
         * - 自定义私有域：默认仅保留该私有域，防止账号/密钥误发至官方域名。
         */
        fun buildCandidateList(
            preferredUrl: String? = QuayRemoteModels.DEFAULT_BASE_URL,
            extraCandidates: List<String> = emptyList(),
        ): List<String> {
            val preferred = cleanBaseUrl(preferredUrl?.takeIf { it.isNotBlank() } ?: QuayRemoteModels.DEFAULT_BASE_URL)
            val extras = extraCandidates.map(::cleanBaseUrl).filter { it.isNotEmpty() }
            val pool = if (isBuiltInRelayUrl(preferred)) {
                listOf(preferred) + extras + QuayRemoteModels.ALL_BASE_URLS
            } else {
                listOf(preferred) + extras
            }
            return pool.filter { it.isNotEmpty() }.distinct()
        }

        fun shouldFailoverStatus(code: Int): Boolean =
            code == 429 || code == 500 || code == 502 || code == 503 || code == 504 || code in 520..526

        fun isImmediateTripError(error: Throwable?): Boolean {
            val name = error?.javaClass?.simpleName.orEmpty()
            val msg = "${error?.message.orEmpty()} ${error?.cause?.message.orEmpty()}"
            return name.contains("UnknownHost", ignoreCase = true) ||
                name.contains("SocketTimeout", ignoreCase = true) ||
                name.contains("ConnectException", ignoreCase = true) ||
                name.contains("NoRouteToHost", ignoreCase = true) ||
                name.contains("SSLException", ignoreCase = true) ||
                name.contains("SSLHandshake", ignoreCase = true) ||
                Regex("""(ENOTFOUND|EAI_AGAIN|ECONNREFUSED|ETIMEDOUT|ECONNRESET|timed?\s*out|timeout|超时|握手失败|无法解析|连接被拒绝|已断开)""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(msg)
        }
    }
}
