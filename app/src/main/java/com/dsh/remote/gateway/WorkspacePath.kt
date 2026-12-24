package com.dsh.remote.gateway

/**
 * 归一化会话 / 工作区路径，保证同一目录在不同来源（桌面协议、CLI ACP、本地缓存）下
 * 得到完全相同的字符串，避免侧栏按 cwd 字符串分组时拆出多个同名工作区。
 *
 * 处理：去空白、`file://` URI 解码、`~` 展开、重复斜杠、尾部斜杠。
 * 远端 home 未知时保留 `~` 形式，由调用方后续补全。
 */
fun normalizeWorkspaceCwd(raw: String, home: String = ""): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    var path = trimmed
    if (path.startsWith("file://", ignoreCase = true)) {
        val decoded = runCatching {
            java.net.URI(path).path.orEmpty()
        }.getOrNull()
        path = decoded?.takeIf { it.isNotBlank() } ?: path.substring("file://".length)
    }
    val cleanHome = home.trim().trimEnd('/')
    path = when {
        path == "~" && cleanHome.isNotEmpty() -> cleanHome
        path.startsWith("~/") && cleanHome.isNotEmpty() -> cleanHome + "/" + path.removePrefix("~/")
        else -> path
    }
    if (path.isEmpty()) return ""
    path = path.replace(Regex("/{2,}"), "/")
    if (Regex("^/[A-Za-z]:/").containsMatchIn(path)) path = path.removePrefix("/")
    if (path.length > 1 && path.endsWith("/")) path = path.trimEnd('/')
    return path
}
