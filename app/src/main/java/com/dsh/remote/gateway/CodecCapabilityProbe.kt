package com.dsh.remote.gateway

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build

/**
 * 远程桌面视频编解码档位策略与实体 GPU（硬解）探测。
 *
 * 默认严格收口为三级优先级：
 * `h265_hw` → `h264_hw` → `h264_sw`
 * - 默认不再主动推荐 `h265_sw` / `vp9` / `vp8`，避免无实体 GPU 时跑高功耗高延迟的软件 HEVC；
 * - 对模拟器伪硬解、别名解码器（`isAlias`）与分辨率/帧率超限做严格过滤；
 * - 保存确切 `codecName`，解码器创建时使用 `MediaCodec.createByCodecName` 防止系统静默回落软解。
 */
internal object CodecCapabilityProbe {

    val DEFAULT_PRIORITY: List<String> = CodecFallbackController.DEFAULT_PRIORITY

    val MIME_BY_CODEC: Map<String, String> = mapOf(
        "h265" to MediaFormat.MIMETYPE_VIDEO_HEVC,
        "h264" to MediaFormat.MIMETYPE_VIDEO_AVC,
        "vp9" to MediaFormat.MIMETYPE_VIDEO_VP9,
        "vp8" to MediaFormat.MIMETYPE_VIDEO_VP8,
    )

    private val SOFTWARE_NAME_HINTS = listOf(
        "omx.google.",
        "c2.android.",
        ".sw.",
        "software",
        "ffmpeg",
        "goldfish",
        "ranchu",
        "libstagefright",
        "avcodec",
        "openh264",
    )

    data class DecoderCandidate(
        val profile: String,
        val codecShort: String,
        val mime: String,
        val codecName: String,
        val isHardware: Boolean,
        val supportsLowLatency: Boolean,
        val maxWidth: Int,
        val maxHeight: Int,
        val maxFps: Int,
    )

    data class ProbeSummary(
        val candidatesByProfile: Map<String, DecoderCandidate>,
        val hasH265Hw: Boolean,
        val hasH264Hw: Boolean,
        val maxWidth: Int,
        val maxHeight: Int,
        val maxFps: Int,
        val supportsLowLatency: Boolean,
    ) {
        /** 按默认三级链返回本机可用档位（不包含被拉黑项由 [CodecFallbackController] 负责过滤）。 */
        fun defaultProfiles(): List<String> {
            val out = ArrayList<String>(3)
            if (hasH265Hw) out.add("h265_hw")
            if (hasH264Hw) out.add("h264_hw")
            out.add("h264_sw")
            return out
        }

        fun candidateFor(profile: String, codecShort: String): DecoderCandidate? =
            candidatesByProfile[profile]
                ?: candidatesByProfile["${codecShort}_hw"]
                ?: candidatesByProfile["${codecShort}_sw"]
    }

    /** 纯函数判定：根据名称黑名单与 API 29+ 硬件标记过滤伪硬解/软解。 */
    internal fun isSoftwareDecoderName(name: String): Boolean {
        val lower = name.lowercase()
        return SOFTWARE_NAME_HINTS.any { lower.contains(it) }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        if (isSoftwareDecoderName(info.name)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (info.isSoftwareOnly) return true
            if (!info.isHardwareAccelerated) return true
        }
        return false
    }

    @Volatile private var cachedSummary: ProbeSummary? = null

    fun probe(targetW: Int = 1920, targetH: Int = 1080, targetFps: Int = 60, forceRefresh: Boolean = false): ProbeSummary {
        if (!forceRefresh && targetW == 1920 && targetH == 1080 && targetFps == 60) {
            cachedSummary?.let { return it }
        }
        val all = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrDefault(emptyArray())
        val bestByProfile = LinkedHashMap<String, DecoderCandidate>()

        for (info in all) {
            if (info.isEncoder) continue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias) continue
            val isSw = isSoftwareCodec(info)
            val isHw = !isSw
            for ((shortName, mime) in MIME_BY_CODEC) {
                val matchedType = info.supportedTypes.firstOrNull { it.equals(mime, ignoreCase = true) } ?: continue
                val caps = runCatching { info.getCapabilitiesForType(matchedType) }.getOrNull() ?: continue
                val videoCaps = caps.videoCapabilities ?: continue
                val supportedWidths = videoCaps.supportedWidths
                val supportedHeights = videoCaps.supportedHeights
                val maxW = supportedWidths?.upper ?: 0
                val maxH = supportedHeights?.upper ?: 0
                // 如果声明目标分辨率，则硬解必须真正支持该尺寸（至少支持宽高互换以兼容竖屏/旋转）。
                val fitsTarget = runCatching {
                    videoCaps.areSizeAndRateSupported(targetW, targetH, targetFps.toDouble()) ||
                        videoCaps.areSizeAndRateSupported(targetH, targetW, targetFps.toDouble()) ||
                        videoCaps.isSizeSupported(targetW, targetH)
                }.getOrDefault(false)
                if (isHw && !fitsTarget && maxW > 0 && maxH > 0) {
                    // 720p/1080p 低上限硬解不标记为高分辨率可用，但仍记录最大尺寸供协商降分辨率继续走硬解。
                    if (maxW < minOf(targetW, 1280) || maxH < minOf(targetH, 720)) continue
                }
                val maxFps = runCatching {
                    videoCaps.getSupportedFrameRatesFor(
                        targetW.coerceIn(supportedWidths.lower, supportedWidths.upper),
                        targetH.coerceIn(supportedHeights.lower, supportedHeights.upper),
                    ).upper.toInt()
                }.getOrDefault(60).coerceIn(15, 240)
                val lowLatency = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runCatching {
                    caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                }.getOrDefault(false)
                val profile = "${shortName}_${if (isHw) "hw" else "sw"}"
                val candidate = DecoderCandidate(
                    profile = profile,
                    codecShort = shortName,
                    mime = mime,
                    codecName = info.name,
                    isHardware = isHw,
                    supportsLowLatency = lowLatency,
                    maxWidth = maxW,
                    maxHeight = maxH,
                    maxFps = maxFps,
                )
                val existing = bestByProfile[profile]
                if (existing == null || scoreCandidate(candidate) > scoreCandidate(existing)) {
                    bestByProfile[profile] = candidate
                }
            }
        }

        val h265Hw = bestByProfile["h265_hw"]
        val h264Hw = bestByProfile["h264_hw"]
        val primary = h265Hw ?: h264Hw ?: bestByProfile["h264_sw"]
        val summary = ProbeSummary(
            candidatesByProfile = bestByProfile,
            hasH265Hw = h265Hw != null,
            hasH264Hw = h264Hw != null,
            maxWidth = primary?.maxWidth ?: 1920,
            maxHeight = primary?.maxHeight ?: 1080,
            maxFps = primary?.maxFps ?: 60,
            supportsLowLatency = primary?.supportsLowLatency ?: false,
        )
        if (targetW == 1920 && targetH == 1080 && targetFps == 60) {
            cachedSummary = summary
        }
        return summary
    }

    private fun scoreCandidate(c: DecoderCandidate): Int {
        var s = 0
        if (c.isHardware) s += 100
        if (c.supportsLowLatency) s += 40
        // 优先 Codec2 (c2.*) 新架构，延迟与恢复稳定性通常优于旧 OMX。
        if (c.codecName.startsWith("c2.", ignoreCase = true)) s += 20
        s += (c.maxWidth / 1000).coerceIn(0, 8)
        s += (c.maxFps / 30).coerceIn(0, 8)
        return s
    }

    /** 仅用于旧插件完全无 H.26x 时按兼容标志允许回退 VP8/VP9。 */
    fun probeLegacyExtras(): List<String> {
        val summary = probe()
        return listOf("vp9_hw", "vp8_hw", "vp8_sw", "vp9_sw").filter { it in summary.candidatesByProfile }
    }
}
