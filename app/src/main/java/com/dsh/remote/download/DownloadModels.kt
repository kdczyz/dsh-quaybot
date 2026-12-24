package com.dsh.remote.download

import java.util.Locale

/**
 * 下载模块的纯数据模型（不依赖 Android API，便于单元测试）。
 *
 * 产物下载的三段生命周期：拉取（RUNNING）→ 落盘（RUNNING，字节已到齐）→ 完成（DONE，可打开）。
 * [DownloadTaskState] 是 UI 与通知共同消费的唯一状态来源。
 */

/** 一次产物下载所处的阶段。 */
enum class DownloadPhase {
    /** 正在从网关拉取字节。 */
    RUNNING,

    /** 写入本地存储中（字节已全部到达）。 */
    SAVING,

    /** 已保存到本地，可点击「打开」。 */
    DONE,

    /** 下载或落盘失败。 */
    FAILED,
}

/** 落盘成功后的本地文件句柄：既能展示给人看，也能直接用于 ACTION_VIEW 打开。 */
data class SavedDownload(
    /** 展示用位置，如「下载/报告.pdf」「Download/项目/报告.pdf」。 */
    val location: String,
    /** 可直接用于打开的可访问 URI 字符串（content:// 或 FileProvider URI）。 */
    val uriString: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** 落盘过程中的降级提示（如自定义目录授权失效已回落系统下载目录）。 */
    val note: String = "",
) {
    val canOpen: Boolean get() = uriString.isNotBlank()
}

/** 对话交付文件（presented）下载任务的稳定 key，UI 与 ViewModel 共用同一命名。 */
fun presentedDownloadKey(path: String): String = "presented:${path.trim()}"

/** 单文件网关产物下载任务的稳定 key。 */
fun artifactDownloadKey(artifactId: String): String = "artifact:${artifactId.trim()}"

/** 网关用户主目录远程文件/文件夹 ZIP 下载任务的稳定 key。 */
fun homeFileDownloadKey(path: String): String = "homefile:${path.trim()}"

/** 批量打包 ZIP 下载任务的稳定 key。 */
const val BUNDLE_DOWNLOAD_KEY: String = "bundle"

/** 单次产物下载任务的可观察状态。 */
data class DownloadTaskState(
    /** 稳定任务键，如 `artifact:<id>` / `bundle` / `presented:<path>`。 */
    val key: String,
    val fileName: String,
    val phase: DownloadPhase = DownloadPhase.RUNNING,
    val bytesReceived: Long = 0L,
    val bytesTotal: Long = 0L,
    /** 实时下载速度（字节/秒）；由进度回调按滑动窗口计算，未知时为 null。 */
    val speedBps: Long? = null,
    /** 预计剩余秒数；由剩余字节/实时速度推算，未知时为 null。 */
    val etaSeconds: Long? = null,
    val saved: SavedDownload? = null,
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
) {
    val isRunning: Boolean get() = phase == DownloadPhase.RUNNING || phase == DownloadPhase.SAVING
    val isFinished: Boolean get() = phase == DownloadPhase.DONE && saved?.canOpen == true
    val isFailed: Boolean get() = phase == DownloadPhase.FAILED

    /** 当前百分比（0..100）。总长未知时用渐近估算；完成态固定 100%。 */
    val percent: Int?
        get() = when {
            phase == DownloadPhase.DONE -> 100
            bytesTotal > 0L -> DownloadFormat.percent(bytesReceived, bytesTotal)
            else -> UnknownTotalProgress.estimatePercent(bytesReceived)
        }

    /** 0f..1f 的进度；总长未知时用估算值（进度条不再是无限转圈）。 */
    val fraction: Float?
        get() = percent?.let { it / 100f }

    /** 通知栏与按钮上的百分比文案，如「42%」。 */
    val percentText: String get() = percent?.let { "$it%" } ?: "下载中…"

    /** 右侧胶囊文案，如「1.2 MB / 3.4 MB」。 */
    val sizeText: String get() = DownloadFormat.sizeProgressText(bytesReceived, bytesTotal)

    /**
     * 进度详情文案（通知栏与卡片副标题共用）：`百分比 · 大小 · 速度 · 剩余时间`。
     * 总长未知时不显示 ETA（无法准确推算），但百分比仍显示（来自渐近估算）。
     */
    val progressDetailText: String
        get() = buildString {
            append(percentText)
            append(" · ")
            append(sizeText)
            if (phase == DownloadPhase.SAVING) {
                append(" · 正在保存…")
            } else {
                DownloadFormat.speedText(speedBps).takeIf { it.isNotBlank() }?.let { append(" · $it") }
                if (bytesTotal > 0L) {
                    DownloadFormat.etaText(etaSeconds).takeIf { it.isNotBlank() }?.let { append(" · 剩余 $it") }
                }
            }
        }
}

/**
 * 下载速度/剩余时间的滑动窗口估算器（纯逻辑，无 Android 依赖）。
 *
 * 用最近 [windowMs] 毫秒内的字节增量算平均速度，比「总字节/总时长」更能反映当前网速；
 * 窗口内样本不足 [minWindowMs] 时不给速度（避免刚开始的瞬时尖刺误导），随后用
 * 指数平滑抑制抖动。ETA = 剩余字节 / 平滑后速度，向上取整。
 */
class DownloadRateEstimator(
    private val windowMs: Long = 2_000L,
    private val minWindowMs: Long = 400L,
) {
    private data class Sample(val atMs: Long, val bytes: Long)

    private val samples = ArrayDeque<Sample>()
    private var smoothedBps: Long = 0L

    /** 喂入一次进度样本，返回当前 (每秒字节数, 剩余秒数)；无法估算时对应值为 null。 */
    fun onProgress(received: Long, total: Long, nowMs: Long): Pair<Long?, Long?> {
        // 回落通道重启下载时已收字节会归零，清空旧窗口避免速度/ETA 被污染
        if (samples.isNotEmpty() && received < samples.last().bytes) {
            samples.clear()
            smoothedBps = 0L
        }
        samples.addLast(Sample(nowMs, received))
        while (samples.size > 2 && samples.first().atMs < nowMs - windowMs) samples.removeFirst()

        val first = samples.first()
        val elapsed = nowMs - first.atMs
        if (elapsed < minWindowMs) return smoothedBps.takeIf { it > 0L }?.let { it to etaOf(it, received, total) } ?: (null to null)

        val delta = received - first.bytes
        if (delta <= 0L) return smoothedBps.takeIf { it > 0L }?.let { it to etaOf(it, received, total) } ?: (null to null)
        val instantBps = delta * 1000L / elapsed
        smoothedBps = if (smoothedBps <= 0L) instantBps else (smoothedBps * 0.6 + instantBps * 0.4).toLong()
        return smoothedBps to etaOf(smoothedBps, received, total)
    }

    private fun etaOf(bps: Long, received: Long, total: Long): Long? {
        if (total <= 0L || bps <= 0L) return null
        val remaining = total - received
        if (remaining <= 0L) return 0L
        return (remaining + bps - 1L) / bps // 向上取整
    }
}

/**
 * 总长完全未知时的百分比估算（纯逻辑）。
 *
 * 没有 Content-Length、也没有元数据时，用一个「渐近上限」模型给出会持续增长的百分比：
 * 把预期总量设为「当前已收字节 × 放大系数」，使百分比随下载推进平滑爬升但永远 <100，
 * 完成时由调用方收敛到 100。这样即使最差的兜底链路也有可见百分比，而不是一直「下载中…」。
 */
object UnknownTotalProgress {
    /** 半程常数：已收字节达到该值时百分比约 50%；越大爬升越慢。 */
    private const val HALF_AT_BYTES = 1024L * 1024L // 1 MB

    /**
     * 渐近百分比：`100 × received / (received + K)`，单调增长、趋近但不到 100，
     * 完成时由调用方收敛到 100。总长未知时用它给进度条一个持续增长的可信百分比。
     */
    fun estimatePercent(received: Long): Int {
        if (received <= 0L) return 0
        val pct = (received.toDouble() / (received + HALF_AT_BYTES.toDouble()) * 100.0).toInt()
        return pct.coerceIn(0, 99)
    }
}

/** 下载相关的纯函数集合（格式化、文件名清洗、进度换算）。 */
object DownloadFormat {

    fun fraction(received: Long, total: Long): Float? {
        if (total <= 0L) return null
        if (received <= 0L) return 0f
        return (received.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()
    }

    fun percent(received: Long, total: Long): Int? {
        val f = fraction(received, total) ?: return null
        return (f * 100f).toInt().coerceIn(0, 100)
    }

    fun percentText(received: Long, total: Long): String {
        val p = percent(received, total)
        return if (p == null) "下载中…" else "$p%"
    }

    fun sizeProgressText(received: Long, total: Long): String =
        if (total > 0L) "${formatBytes(received)} / ${formatBytes(total)}" else formatBytes(received)

    /** 实时速度文案：`1.2 MB/s`、`340 KB/s`、`512 B/s`；无有效速度时返回空串。 */
    fun speedText(bytesPerSecond: Long?): String {
        if (bytesPerSecond == null || bytesPerSecond <= 0L) return ""
        return "${formatBytes(bytesPerSecond)}/s"
    }

    /**
     * 剩余时间文案：`1 小时 5 分`、`3 分 20 秒`、`45 秒`、`不足 1 秒`。
     * 传入 null/负数返回空串；向上取整避免出现「剩余 0 秒」却还在下载的误导。
     */
    fun etaText(seconds: Long?): String {
        if (seconds == null || seconds < 0L) return ""
        if (seconds == 0L) return "不足 1 秒"
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        return when {
            h > 0L -> if (m > 0L) "$h 小时 $m 分" else "$h 小时"
            m > 0L -> if (s > 0L) "$m 分 $s 秒" else "$m 分"
            else -> "$s 秒"
        }
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** 清洗为可在 FAT/SAF/MediaStore 上通用的文件名。 */
    fun sanitizeFileName(raw: String, fallback: String = "download.bin"): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .replace(Regex("_+"), "_")
            .trimStart('_', '.', ' ')
            .trimEnd('.', ' ')
        return cleaned.ifBlank { fallback }
    }

    /** 在重名时插入 `_1` / `_2` 等后缀，保留原扩展名。 */
    fun withSuffix(fileName: String, suffix: String): String {
        if (suffix.isBlank()) return fileName
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) {
            "${fileName.substring(0, dot)}_$suffix${fileName.substring(dot)}"
        } else {
            "${fileName}_$suffix"
        }
    }

    fun extensionOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0 && dot + 1 < fileName.length) fileName.substring(dot + 1).lowercase() else ""
    }

    /** 缺少扩展名时按 MIME 补齐，保证打开方能识别。 */
    fun ensureExtension(fileName: String, mimeType: String): String {
        if (extensionOf(fileName).isNotBlank()) return fileName
        val ext = when (mimeType.substringBefore(';').trim().lowercase()) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/bmp" -> "bmp"
            "image/heic" -> "heic"
            "image/svg+xml" -> "svg"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/json" -> "json"
            "application/x-tar" -> "tar"
            "application/gzip" -> "gz"
            "application/vnd.android.package-archive" -> "apk"
            "application/msword" -> "doc"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.ms-excel" -> "xls"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.ms-powerpoint" -> "ppt"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "video/mp4" -> "mp4"
            "video/quicktime" -> "mov"
            "video/webm" -> "webm"
            "audio/mpeg" -> "mp3"
            "audio/wav" -> "wav"
            "text/markdown" -> "md"
            "text/plain" -> "txt"
            "text/html" -> "html"
            "text/csv" -> "csv"
            else -> ""
        }
        return if (ext.isBlank()) fileName else "$fileName.$ext"
    }

    /**
     * 外部查看器 MIME 的纯逻辑部分：优先修正常见扩展名，其次采用服务端明确提示。
     * 返回空串时由 Android 的 MimeTypeMap 继续识别图片、PDF 等系统已知类型。
     */
    fun viewMime(fileName: String, hint: String = ""): String {
        VIEW_MIME_OVERRIDES[extensionOf(fileName)]?.let { return it }
        return hint.substringBefore(';').trim()
            .takeIf { it.isNotBlank() && it != "application/octet-stream" }
            .orEmpty()
    }

    private val VIEW_MIME_OVERRIDES: Map<String, String> = mapOf(
        "md" to "text/plain",
        "markdown" to "text/plain",
        "kt" to "text/plain",
        "kts" to "text/plain",
        "java" to "text/plain",
        "ts" to "text/plain",
        "tsx" to "text/plain",
        "js" to "text/plain",
        "jsx" to "text/plain",
        "py" to "text/plain",
        "rs" to "text/plain",
        "go" to "text/plain",
        "c" to "text/plain",
        "cpp" to "text/plain",
        "h" to "text/plain",
        "hpp" to "text/plain",
        "sh" to "text/plain",
        "sql" to "text/plain",
        "yaml" to "text/plain",
        "yml" to "text/plain",
        "toml" to "text/plain",
        "ini" to "text/plain",
        "log" to "text/plain",
        "json" to "application/json",
        "xml" to "application/xml",
        "csv" to "text/csv",
        "html" to "text/html",
        "htm" to "text/html",
        "zip" to "application/zip",
        "apk" to "application/vnd.android.package-archive",
    )

    fun isImage(mimeType: String, fileName: String): Boolean =
        mimeType.startsWith("image/", ignoreCase = true) ||
            extensionOf(fileName) in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg")
}
