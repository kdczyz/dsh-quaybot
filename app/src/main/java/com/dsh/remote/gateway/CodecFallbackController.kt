package com.dsh.remote.gateway

/**
 * 编解码降级控制器（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 规则：
 * 1. 默认顺序严格为 `h265_hw → h264_hw → h264_sw`；
 * 2. 分类失败：
 *    - [FailureKind.UNSUPPORTED]（配置失败/不支持/超限）：1 次即降级，并拉黑 24h；
 *    - [FailureKind.RUNTIME_ERROR]（运行期解码异常）：先请求恢复 1 次，10s 内累计 >= 3 次或连续 3 次才降级，冷却 10min；
 *    - [FailureKind.SLOW_DECODE]（持续解码过慢）：优先上报服务端降帧率/分辨率，不直接降级；
 *    - [FailureKind.NETWORK_STALL]（弱网丢包/高 RTT）：**严禁触发编解码降级**；
 * 3. 单会话内只降不升（防乒乓切换黑屏）；冷却到期后下次建连可重新尝试 `h265_hw`。
 */
internal class CodecFallbackController(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val unsupportedCooldownMs: Long = 24L * 60L * 60L * 1000L,
    private val runtimeCooldownMs: Long = 10L * 60L * 1000L,
    private val runtimeErrorWindowMs: Long = 10_000L,
    private val runtimeErrorThreshold: Int = 3,
) {
    companion object {
        /** 默认编解码降级顺序（纯 Kotlin 常量，避免单测触及 Android MediaFormat）。 */
        val DEFAULT_PRIORITY: List<String> = listOf("h265_hw", "h264_hw", "h264_sw")
    }

    enum class FailureKind(val wireCode: String) {
        UNSUPPORTED("unsupported"),
        RUNTIME_ERROR("runtime_error"),
        SLOW_DECODE("slow_decode"),
        NETWORK_STALL("network_stall"),
    }

    sealed class Decision {
        data object Ignore : Decision()
        data class RecoverOnly(val reason: String) : Decision()
        data class ThrottleFpsOrRes(val reason: String) : Decision()
        data class Fallback(
            val failedProfile: String,
            val nextProfile: String?,
            val unsupported: Boolean,
            val reasonCode: String,
            val reason: String,
        ) : Decision()
    }

    private data class CooldownEntry(val untilMs: Long, val reason: String)

    private val lock = Any()
    private val cooldowns = LinkedHashMap<String, CooldownEntry>()
    private val runtimeTimestamps = HashMap<String, ArrayDeque<Long>>()
    private val sessionDisabled = LinkedHashSet<String>()

    /** 计算当前会话可通告给服务端的档位列表（按 `h265_hw → h264_hw → h264_sw` 排序）。 */
    fun availableProfiles(deviceProfiles: List<String>): List<String> = synchronized(lock) {
        val now = nowMs()
        cooldowns.entries.removeIf { it.value.untilMs <= now }
        val filtered = deviceProfiles.filter { prof ->
            prof !in sessionDisabled && prof !in cooldowns
        }
        if (filtered.isNotEmpty()) filtered else listOf("h264_sw")
    }

    fun preferredProfile(deviceProfiles: List<String>): String =
        availableProfiles(deviceProfiles).firstOrNull() ?: "h264_sw"

    /** 返回在当前档位之后的下一级降级档位（不回升）。 */
    fun nextFallbackAfter(failedProfile: String, deviceProfiles: List<String>): String? = synchronized(lock) {
        val ordered = DEFAULT_PRIORITY.filter { it in deviceProfiles }
            .ifEmpty { deviceProfiles }
        val startIdx = ordered.indexOf(failedProfile).let { if (it >= 0) it + 1 else 0 }
        val now = nowMs()
        for (i in startIdx until ordered.size) {
            val cand = ordered[i]
            val cd = cooldowns[cand]
            if (cand !in sessionDisabled && (cd == null || cd.untilMs <= now)) {
                return cand
            }
        }
        return if (failedProfile != "h264_sw" && "h264_sw" !in sessionDisabled) "h264_sw" else null
    }

    fun recordFailure(
        profile: String,
        kind: FailureKind,
        reason: String,
        deviceProfiles: List<String>,
    ): Decision = synchronized(lock) {
        val norm = profile.lowercase()
        when (kind) {
            FailureKind.NETWORK_STALL -> Decision.Ignore
            FailureKind.SLOW_DECODE -> Decision.ThrottleFpsOrRes(reason)
            FailureKind.UNSUPPORTED -> {
                val now = nowMs()
                sessionDisabled.add(norm)
                cooldowns[norm] = CooldownEntry(now + unsupportedCooldownMs, reason)
                val next = nextFallbackAfterLocked(norm, deviceProfiles, now)
                Decision.Fallback(
                    failedProfile = norm,
                    nextProfile = next,
                    unsupported = true,
                    reasonCode = kind.wireCode,
                    reason = reason,
                )
            }
            FailureKind.RUNTIME_ERROR -> {
                val now = nowMs()
                val deque = runtimeTimestamps.getOrPut(norm) { ArrayDeque() }
                while (deque.isNotEmpty() && now - deque.first() > runtimeErrorWindowMs) {
                    deque.removeFirst()
                }
                deque.addLast(now)
                if (deque.size < runtimeErrorThreshold) {
                    return Decision.RecoverOnly(reason)
                }
                deque.clear()
                sessionDisabled.add(norm)
                cooldowns[norm] = CooldownEntry(now + runtimeCooldownMs, reason)
                val next = nextFallbackAfterLocked(norm, deviceProfiles, now)
                Decision.Fallback(
                    failedProfile = norm,
                    nextProfile = next,
                    unsupported = false,
                    reasonCode = kind.wireCode,
                    reason = reason,
                )
            }
        }
    }

    private fun nextFallbackAfterLocked(failedProfile: String, deviceProfiles: List<String>, now: Long): String? {
        val ordered = DEFAULT_PRIORITY.filter { it in deviceProfiles }
            .ifEmpty { deviceProfiles }
        val startIdx = ordered.indexOf(failedProfile).let { if (it >= 0) it + 1 else 0 }
        for (i in startIdx until ordered.size) {
            val cand = ordered[i]
            val cd = cooldowns[cand]
            if (cand !in sessionDisabled && (cd == null || cd.untilMs <= now)) {
                return cand
            }
        }
        return if (failedProfile != "h264_sw" && "h264_sw" !in sessionDisabled) "h264_sw" else null
    }

    /** 建连成功且稳定解码一段时间后清空瞬时运行异常计数。 */
    fun recordStableFrame(profile: String) = synchronized(lock) {
        runtimeTimestamps[profile.lowercase()]?.clear()
    }

    /** 切换为 LAN 或新会话重连时解除会话级禁用（仍尊重仍在冷却期内的持久黑名单）。 */
    fun onNewSession() = synchronized(lock) {
        sessionDisabled.clear()
        runtimeTimestamps.clear()
    }

    fun isCoolingDown(profile: String): Boolean = synchronized(lock) {
        val entry = cooldowns[profile.lowercase()] ?: return false
        if (entry.untilMs <= nowMs()) {
            cooldowns.remove(profile.lowercase())
            return false
        }
        return true
    }

    /** 人类可读的降级原因摘要，用于 HUD 胶囊展示。 */
    fun fallbackLabel(activeProfile: String, hadH265Hw: Boolean, hadH264Hw: Boolean): String =
        when (activeProfile.lowercase()) {
            "h265_hw" -> "H.265 硬解"
            "h264_hw" -> if (hadH265Hw) "H.264 硬解（回退）" else "H.264 硬解"
            "h264_sw" -> if (hadH264Hw || hadH265Hw) "H.264 软解（回退）" else "H.264 软解（无硬解）"
            "" -> "协商中"
            else -> activeProfile.uppercase().replace("_", " ")
        }
}
