package com.dsh.remote.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** GitHub Releases API 单条响应结构（仅提取更新检查所需字段）。 */
@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val assets: List<GitHubReleaseAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubReleaseAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = -1L,
    @SerialName("content_type") val contentType: String = "",
)

/** 一次远程检查的结果。 */
data class AppUpdateCheckResult(
    val currentVersion: String,
    val latestRelease: AppReleaseInfo?,
    val hasUpdate: Boolean,
)

/**
 * GitHub Releases 客户端版本检查器：
 * - 拉取仓库 Release 列表，而非 `/releases/latest`：兼容仓库历史上曾托管的 `local-dsh-*` 本机引擎预构建包
 *   （新整包已迁移至独立仓库 `kdczyz/dshphone`），避免 `/releases/latest` 命中非客户端 Release；
 * - 过滤掉草稿、预发布、非客户端标签（如 `local-dsh-*`）以及不含有效 APK 附件的 Release；
 * - 按语义化版本号选出最高版本，并结合当前构建变体挑选最匹配的 APK 与 `.sha256` 校验文件。
 */
object GitHubReleaseChecker {

    const val DEFAULT_GITHUB_REPO = "kdczyz/dsh-quaybot"
    const val RELEASES_PAGE_URL = "https://github.com/$DEFAULT_GITHUB_REPO/releases"

    /** 自动检查默认最小冷却间隔：2 小时（避免频繁触发 GitHub 未认证 API 60 次/小时限流）。 */
    const val AUTO_CHECK_MIN_INTERVAL_MS = 2L * 60L * 60L * 1000L

    /** 应用存活期间后台静默轮询间隔：4 小时。 */
    const val PERIODIC_CHECK_INTERVAL_MS = 4L * 60L * 60L * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val SEMVER_REGEX = Regex("""(\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?)""")

    fun releasesApiUrl(repo: String = DEFAULT_GITHUB_REPO, perPage: Int = 30): String =
        "https://api.github.com/repos/$repo/releases?per_page=${perPage.coerceIn(1, 100)}"

    /**
     * 向 GitHub API 查询最新的客户端 APK Release，并与当前版本比较。
     * 在 IO 线程中同步执行，调用方应通过 `Dispatchers.IO` 调度。
     */
    fun checkLatestRelease(
        currentVersion: String,
        currentBuildType: String = "release",
        repo: String = DEFAULT_GITHUB_REPO,
        includePrerelease: Boolean = false,
        client: OkHttpClient = httpClient,
    ): Result<AppUpdateCheckResult> = runCatching {
        val req = Request.Builder()
            .url(releasesApiUrl(repo))
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "QuayBot-Android/${currentVersion.ifBlank { "unknown" }}")
            .header("Cache-Control", "no-cache")
            .build()

        client.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 429) {
                throw IOException("GitHub API 请求频率受限（HTTP ${resp.code}），请稍后再试或前往 Releases 页面查看")
            }
            if (!resp.isSuccessful) {
                throw IOException("检查更新失败（GitHub HTTP ${resp.code}）")
            }
            val rawBody = resp.body?.string().orEmpty()
            if (rawBody.isBlank()) {
                throw IOException("GitHub 返回了空响应")
            }
            val latest = parseLatestClientRelease(
                rawJson = rawBody,
                currentBuildType = currentBuildType,
                includePrerelease = includePrerelease,
            )
            val hasUpdate = latest != null && isNewerVersion(latest.versionName, currentVersion)
            AppUpdateCheckResult(
                currentVersion = currentVersion,
                latestRelease = latest,
                hasUpdate = hasUpdate,
            )
        }
    }

    /**
     * 纯函数：从 GitHub Releases JSON 数组中过滤出最新的客户端 APK Release。
     * 便于单元测试直接验证多类型 Release 混排、预发布、多 APK 资产挑选等场景。
     */
    fun parseLatestClientRelease(
        rawJson: String,
        currentBuildType: String = "release",
        includePrerelease: Boolean = false,
    ): AppReleaseInfo? {
        val releases = json.decodeFromString<List<GitHubReleaseDto>>(rawJson)
        val candidates = releases.mapNotNull { dto ->
            toClientReleaseOrNull(
                dto = dto,
                currentBuildType = currentBuildType,
                includePrerelease = includePrerelease,
            )
        }
        if (candidates.isEmpty()) return null
        return candidates.reduce { best, cur ->
            if (isNewerVersion(cur.versionName, best.versionName)) cur else best
        }
    }

    private fun toClientReleaseOrNull(
        dto: GitHubReleaseDto,
        currentBuildType: String,
        includePrerelease: Boolean,
    ): AppReleaseInfo? {
        if (dto.draft) return null
        if (dto.prerelease && !includePrerelease) return null
        val tag = dto.tagName.trim()
        if (tag.isBlank()) return null
        // 兼容过滤历史上曾在本仓库发布的本机 DSH 引擎预构建包 Release（local-dsh-latest / local-dsh-v0.3.0-rc.2 等）
        if (tag.startsWith("local-dsh", ignoreCase = true)) return null

        val assets = dto.assets
            .filter { it.name.isNotBlank() && it.browserDownloadUrl.isNotBlank() }
            .map {
                AppReleaseAsset(
                    name = it.name.trim(),
                    downloadUrl = it.browserDownloadUrl.trim(),
                    sizeBytes = it.size,
                    contentType = it.contentType.trim(),
                )
            }
        val apkAsset = selectBestApkAsset(assets, currentBuildType) ?: return null
        val versionName = extractVersion(tag)
            ?: extractVersion(apkAsset.name)
            ?: extractVersion(dto.name)
            ?: return null

        val sha256Asset = assets.firstOrNull { asset ->
            asset.name.equals("${apkAsset.name}.sha256", ignoreCase = true) ||
                asset.name.equals("${apkAsset.name}.sha256sum", ignoreCase = true)
        }

        val htmlUrl = dto.htmlUrl.trim().ifBlank { "$RELEASES_PAGE_URL/tag/$tag" }
        val title = dto.name.trim().ifBlank { "QuayBot v$versionName" }
        return AppReleaseInfo(
            tagName = tag,
            versionName = versionName,
            title = title,
            releaseNotes = dto.body.trim(),
            htmlUrl = htmlUrl,
            publishedAt = dto.publishedAt.trim(),
            prerelease = dto.prerelease,
            apkAsset = apkAsset,
            sha256Asset = sha256Asset,
        )
    }

    /**
     * 在 Release 的附件列表中挑选最合适的客户端 APK：
     * - 始终排除内部诊断包 `*-devlog.apk`；
     * - 当当前客户端为 `full` 变体时优先匹配 `*-full.apk`，其次 `*-release.apk`、通用 `*.apk`、`*-debug.apk`；
     * - 其他情况（`release` / `debug` / `devlog`）优先正式 `*-release.apk` > `*-full.apk` > 通用 `*.apk` > `*-debug.apk`。
     */
    fun selectBestApkAsset(
        assets: List<AppReleaseAsset>,
        currentBuildType: String = "release",
    ): AppReleaseAsset? {
        val apks = assets.filter { asset ->
            val lower = asset.name.lowercase()
            lower.endsWith(".apk") && !lower.contains("-devlog")
        }
        if (apks.isEmpty()) return null

        fun score(asset: AppReleaseAsset): Int {
            val lower = asset.name.lowercase()
            val isRelease = lower.endsWith("-release.apk") || lower.contains("-release-")
            val isFull = lower.endsWith("-full.apk") || lower.contains("-full-")
            val isDebug = lower.endsWith("-debug.apk") || lower.contains("-debug-")
            val isGeneric = !isRelease && !isFull && !isDebug

            return if (currentBuildType.equals("full", ignoreCase = true)) {
                when {
                    isFull -> 400
                    isRelease -> 300
                    isGeneric -> 200
                    isDebug -> 100
                    else -> 50
                }
            } else {
                when {
                    isRelease -> 400
                    isGeneric -> 350
                    isFull -> 300
                    isDebug -> 100
                    else -> 50
                }
            }
        }

        return apks.maxByOrNull { score(it) }
    }

    /** 从 tag / 文件名 / 标题中提取语义化版本号，去掉前导 `v` 以及非版本后缀（如 `-release`/`-full`/`-debug`）。 */
    fun extractVersion(raw: String): String? {
        val text = raw.trim()
        if (text.isBlank()) return null
        val match = SEMVER_REGEX.find(text) ?: return null
        val matched = match.groupValues[1]
        // 清理文件名中紧跟版本号的构建类型后缀（如 0.52.3-release / 0.52.3-full / 0.52.3-debug）
        val suffix = matched.substringAfter('-', "")
        if (suffix.lowercase() in setOf("release", "full", "debug", "universal", "arm64", "apk")) {
            return matched.substringBefore('-')
        }
        return matched
    }

    /**
     * 语义化版本比较：`candidate` 是否严格新于 `current`。
     *
     * 规则：
     * 1. 主/次/修订号按整数段逐段比较（如 `0.52.10 > 0.52.3`）；
     * 2. 忽略本地开发采集后缀 `-devlog` 带来的同号误判：例如 `0.52.3` 相对 `0.52.3-devlog` 视为正式版更新，
     *    但 `0.52.3` 相对 `0.52.3` 返回 `false`；
     * 3. 同数值段时，正式版 > 预发布版；两个预发布版按 `.` 分段逐段比较（纯数字按数值，数字 > 非数字，其余按字典序）。
     */
    fun isNewerVersion(candidate: String, current: String): Boolean {
        val cand = candidate.trim().trimStart('v', 'V')
        val curr = current.trim().trimStart('v', 'V')
        if (cand.isBlank()) return false
        if (curr.isBlank()) return true

        data class Parsed(val core: List<Int>, val pre: List<String>)
        fun parse(v: String): Parsed {
            val corePart = v.substringBefore('+').substringBefore('-')
            val core = corePart.split('.').mapNotNull { it.toIntOrNull() }
            val withoutBuild = v.substringBefore('+')
            val preRaw = withoutBuild.substringAfter('-', "")
            val pre = if (preRaw.isEmpty() || preRaw == withoutBuild) {
                emptyList()
            } else {
                preRaw.split('.').map { it.trim() }.filter { it.isNotEmpty() }
            }
            return Parsed(core, pre)
        }

        val a = parse(cand)
        val b = parse(curr)
        if (a.core.isEmpty()) return false
        if (b.core.isEmpty()) return true

        val maxCore = maxOf(a.core.size, b.core.size)
        for (i in 0 until maxCore) {
            val x = a.core.getOrElse(i) { 0 }
            val y = b.core.getOrElse(i) { 0 }
            if (x != y) return x > y
        }

        if (a.pre.isEmpty() && b.pre.isEmpty()) return false
        if (a.pre.isEmpty()) return true
        if (b.pre.isEmpty()) return false

        val maxPre = maxOf(a.pre.size, b.pre.size)
        for (i in 0 until maxPre) {
            val x = a.pre.getOrElse(i) { "" }
            val y = b.pre.getOrElse(i) { "" }
            if (x == y) continue
            if (x.isEmpty()) return false
            if (y.isEmpty()) return true
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            return when {
                xn != null && yn != null -> xn > yn
                xn != null -> true
                yn != null -> false
                else -> x.compareTo(y, ignoreCase = true) > 0
            }
        }
        return false
    }

    /** 格式化 ISO-8601 发布时间（如 `2026-05-01T12:00:00Z` -> `2026-05-01`）。 */
    fun formatPublishedDate(publishedAt: String): String {
        val raw = publishedAt.trim()
        if (raw.length >= 10 && raw[4] == '-' && raw[7] == '-') {
            return raw.substring(0, 10)
        }
        return raw
    }
}
