package com.dsh.remote.localdsh

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 方案 B：GitHub Releases / 大陆镜像源预构建分层整包清单模型（`manifest.json`）。
 *
 * 分层结构：
 * - `base`: Ubuntu 24.04 Base + Node.js 24 LTS（极少变动，约 75MB，升级 DSH 时无需重下）
 * - `engine`: 去重裁剪后的 `@deepseek-ai/dsh` 引擎（约 100-130MB，上游发新版时仅更新此层）
 */
@Serializable
data class LocalDshBundleManifest(
    val schemaVersion: Int = 1,
    val dshVersion: String = "",
    val baseVersion: String = "",
    val ubuntuVersion: String = "",
    val nodeVersion: String = "",
    val builtAt: String = "",
    val abis: Map<String, LocalDshBundleAbiAssets> = emptyMap(),
)

@Serializable
data class LocalDshBundleAbiAssets(
    val base: LocalDshBundleLayer,
    val engine: LocalDshBundleLayer,
)

@Serializable
data class LocalDshBundleLayer(
    val file: String,
    val sha256: String = "",
    val size: Long = -1L,
)

enum class LocalDshUpdateSource {
    BUNDLE,
    NPM_FALLBACK,
}

data class LocalDshUpdateCheckResult(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val source: LocalDshUpdateSource,
    val downloadSizeBytes: Long = -1L,
    val needsBaseUpdate: Boolean = false,
    val manifest: LocalDshBundleManifest? = null,
)

/**
 * 预构建分层整包发现、大陆多镜像源路由、SHA-256 校验与语义化版本比较工具。
 */
object LocalDshBundle {

    /** 默认发布仓库与固定滚动 Release Tag（由独立仓库 `kdczyz/dshphone` 定时构建发布）。 */
    const val DEFAULT_GITHUB_REPO = "kdczyz/dshphone"
    const val DEFAULT_RELEASE_TAG = "local-dsh-latest"
    const val MANIFEST_FILE_NAME = "manifest.json"

    /**
     * 大陆友好 GitHub Release 加速镜像前缀列表（按可用性与速度排序，失败自动逐个回退至官方直链）。
     * 所有经镜像下载的成品包在落盘解压前都会强制通过 SHA-256 校验，杜绝篡改或截断。
     */
    val CHINA_GH_MIRROR_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://ghproxy.net/",
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val quickHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** 构造某个 Release 文件的原始 GitHub 下载直链。 */
    fun githubReleaseAssetUrl(
        fileName: String,
        repo: String = DEFAULT_GITHUB_REPO,
        tag: String = DEFAULT_RELEASE_TAG,
    ): String = "https://github.com/$repo/releases/download/$tag/$fileName"

    /**
     * 为指定文件构造完整的多源下载列表（优先级：自定义加速基址 → 大陆 GitHub 镜像源 → GitHub 官方直链）。
     *
     * @param customMirrorBase 用户可选填写的自有加速源基址（如 `https://cdn.example.com/local-dsh` 或自建 ghproxy 前缀）
     */
    fun candidateUrlsForAsset(
        fileName: String,
        customMirrorBase: String = "",
        repo: String = DEFAULT_GITHUB_REPO,
        tag: String = DEFAULT_RELEASE_TAG,
    ): List<String> {
        val rawGithubUrl = githubReleaseAssetUrl(fileName, repo, tag)
        val urls = LinkedHashSet<String>()

        val custom = customMirrorBase.trim().trimEnd('/')
        if (custom.startsWith("http://", true) || custom.startsWith("https://", true)) {
            if (custom.contains("{url}")) {
                urls += custom.replace("{url}", rawGithubUrl)
            } else {
                urls += "$custom/$fileName"
            }
        }

        for (prefix in CHINA_GH_MIRROR_PREFIXES) {
            urls += "$prefix$rawGithubUrl"
        }
        urls += rawGithubUrl
        return urls.toList()
    }

    /** 从大陆多镜像源 + 官方源拉取并解析 `manifest.json`，全部不可达时返回 null（自动触发方案 A 回退）。 */
    fun fetchManifest(
        customMirrorBase: String = "",
        repo: String = DEFAULT_GITHUB_REPO,
        tag: String = DEFAULT_RELEASE_TAG,
        onLog: (String) -> Unit = {},
    ): LocalDshBundleManifest? {
        val urls = candidateUrlsForAsset(MANIFEST_FILE_NAME, customMirrorBase, repo, tag)
        for ((idx, url) in urls.withIndex()) {
            val label = when {
                customMirrorBase.isNotBlank() && idx == 0 -> "自定义镜像源"
                url.startsWith("https://github.com/") -> "GitHub 官方源"
                else -> "大陆镜像源 ${idx + 1}"
            }
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "QuayBot-Android/LocalDSH")
                    .header("Cache-Control", "no-cache")
                    .build()
                quickHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        onLog("检查整包清单失败（$label HTTP ${resp.code}）")
                        return@use
                    }
                    val body = resp.body?.string().orEmpty()
                    val parsed = parseManifest(body)
                    if (parsed != null && parsed.dshVersion.isNotBlank() && parsed.abis.isNotEmpty()) {
                        onLog("已获取预构建整包清单（$label · DSH v${parsed.dshVersion}）")
                        return parsed
                    }
                }
            } catch (e: Exception) {
                onLog("连接 $label 失败：${e.message}")
            }
        }
        return null
    }

    fun parseManifest(rawJson: String): LocalDshBundleManifest? = runCatching {
        json.decodeFromString<LocalDshBundleManifest>(rawJson)
    }.getOrNull()

    /** 兜底直接向 npmmirror / npmjs 查询上游 `@deepseek-ai/dsh` 最新版本。 */
    fun fetchUpstreamNpmLatestVersion(): String? {
        val endpoints = listOf(
            "https://registry.npmmirror.com/@deepseek-ai/dsh/latest",
            "https://registry.npmjs.org/@deepseek-ai/dsh/latest",
        )
        for (url in endpoints) {
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "QuayBot-Android/LocalDSH")
                    .build()
                quickHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val ver = Regex(""""version"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.getOrNull(1)?.trim()
                    if (!ver.isNullOrBlank()) return ver
                }
            }
        }
        return null
    }

    /** 流式计算文件 SHA-256（小写 64 位十六进制）。 */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 校验文件 SHA-256；当 `expectedSha256` 为空时视为跳过校验。 */
    fun verifySha256(file: File, expectedSha256: String): Boolean {
        val clean = expectedSha256.trim().lowercase()
        if (clean.isEmpty()) return true
        return sha256Hex(file).equals(clean, ignoreCase = true)
    }

    /**
     * 语义化版本比较：`candidate` 是否严格新于 `current`。
     * 规则：正式版 > 同号预发布版；预发布段逐段比（数字段 > 非数字段，数字按数值比）。
     */
    fun isNewerVersion(candidate: String, current: String): Boolean {
        val cand = candidate.trim().trimStart('v', 'V')
        val curr = current.trim().trimStart('v', 'V')
        if (cand.isBlank()) return false
        if (curr.isBlank()) return true
        data class Parsed(val core: List<Int>, val pre: List<String>)
        fun parse(v: String): Parsed {
            val core = v.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
            val preRaw = v.substringAfter('-', "")
            val pre = if (preRaw.isEmpty() || preRaw == v) emptyList() else preRaw.split('.').map { it.trim() }
            return Parsed(core, pre)
        }
        val a = parse(cand)
        val b = parse(curr)
        for (i in 0 until maxOf(a.core.size, b.core.size)) {
            val x = a.core.getOrElse(i) { 0 }
            val y = b.core.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        if (a.pre.isEmpty() && b.pre.isEmpty()) return false
        if (a.pre.isEmpty()) return true
        if (b.pre.isEmpty()) return false
        for (i in 0 until maxOf(a.pre.size, b.pre.size)) {
            val x = a.pre.getOrElse(i) { "" }
            val y = b.pre.getOrElse(i) { "" }
            if (x == y) continue
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            return when {
                xn != null && yn != null -> xn > yn
                xn != null -> true
                yn != null -> false
                else -> x > y
            }
        }
        return false
    }
}
