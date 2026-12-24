package com.dsh.remote.ssh

import com.dsh.remote.gateway.LiveSession

/**
 * 通用 SSH 宿主机目录浏览与创建 helper（供 Codex / Antigravity 复用原生「新建工作区」弹窗）。
 */
internal object RemoteDirectoryBrowser {

    private const val MAX_ENTRIES = 200

    suspend fun listDirectories(session: SshSession, rawPath: String?): LiveSession.HostDirectoryListing {
        val requested = rawPath?.trim().orEmpty()
        val quotedTarget = RemoteShell.shQuote(requested)
        val script = buildString {
            appendLine("HOME_DIR=\"\$HOME\"")
            appendLine("TARGET=$quotedTarget")
            appendLine("if [ -z \"\$TARGET\" ]; then TARGET=\"\$HOME_DIR\"; fi")
            appendLine("case \"\$TARGET\" in")
            appendLine("  \"~\") TARGET=\"\$HOME_DIR\" ;;")
            appendLine("  \"~/\"*) TARGET=\"\$HOME_DIR/\${TARGET#~/}\" ;;")
            appendLine("esac")
            appendLine("if [ ! -d \"\$TARGET\" ]; then echo 'QUAYDIRERR 目录不存在或不可访问'; exit 2; fi")
            appendLine("RESOLVED=\"\$(cd \"\$TARGET\" 2>/dev/null && pwd -P)\" || { echo 'QUAYDIRERR 无法进入目录'; exit 2; }")
            appendLine("printf 'QUAYHOME %s\\n' \"\$HOME_DIR\"")
            appendLine("printf 'QUAYPATH %s\\n' \"\$RESOLVED\"")
            appendLine("for item in \"\$RESOLVED\"/* \"\$RESOLVED\"/.[!.]* \"\$RESOLVED\"/..?*; do")
            appendLine("  [ -d \"\$item\" ] || continue")
            appendLine("  NAME=\"\${item##*/}\"")
            appendLine("  [ \"\$NAME\" = '.' ] && continue")
            appendLine("  [ \"\$NAME\" = '..' ] && continue")
            appendLine("  printf 'QUAYDIR %s\\n' \"\$NAME\"")
            appendLine("done")
        }
        val res = session.run(script, 15_000)
        val lines = res.stdout.lineSequence().toList()
        val err = lines.firstOrNull { it.startsWith("QUAYDIRERR ") }?.removePrefix("QUAYDIRERR ")?.trim()
        if (!err.isNullOrBlank()) throw IllegalStateException(err)
        if (!res.ok) {
            val detail = res.stderr.trim().ifBlank { res.stdout.trim() }.take(200)
            throw IllegalStateException(if (detail.isNotBlank()) "读取目录失败：$detail" else "读取目录失败")
        }
        val home = lines.firstOrNull { it.startsWith("QUAYHOME ") }?.removePrefix("QUAYHOME ")?.trim().orEmpty()
        val path = lines.firstOrNull { it.startsWith("QUAYPATH ") }?.removePrefix("QUAYPATH ")?.trim().orEmpty()
            .ifBlank { requested.ifBlank { home.ifBlank { "/" } } }
        val names = lines.filter { it.startsWith("QUAYDIR ") }
            .map { it.removePrefix("QUAYDIR ") }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedWith(compareBy<String>({ it.startsWith(".") }, { it.lowercase() }))
        val truncated = names.size > MAX_ENTRIES
        val base = path.trimEnd('/')
        val entries = names.take(MAX_ENTRIES).map { name ->
            val fullPath = if (base.isEmpty()) "/$name" else "$base/$name"
            LiveSession.HostDirectoryEntry(name = name, path = fullPath, hidden = name.startsWith("."))
        }
        return LiveSession.HostDirectoryListing(
            path = path,
            home = home,
            crumbs = buildCrumbs(path),
            entries = entries,
            truncated = truncated,
        )
    }

    suspend fun createDirectory(session: SshSession, parentPath: String, name: String): String {
        val cleanName = name.trim()
        if (cleanName.isBlank() || cleanName == "." || cleanName == ".." || cleanName.contains('/') || cleanName.contains('\\')) {
            throw IllegalArgumentException("文件夹名称不合法")
        }
        val base = parentPath.trim().trimEnd('/').ifBlank { "/" }
        val fullPath = if (base == "/") "/$cleanName" else "$base/$cleanName"
        val script = buildString {
            appendLine("TARGET=${RemoteShell.shQuote(fullPath)}")
            appendLine("mkdir -p \"\$TARGET\" || { echo 'QUAYDIRERR 创建文件夹失败'; exit 2; }")
            appendLine("RESOLVED=\"\$(cd \"\$TARGET\" 2>/dev/null && pwd -P)\" || RESOLVED=\"\$TARGET\"")
            appendLine("printf 'QUAYCREATED %s\\n' \"\$RESOLVED\"")
        }
        val res = session.run(script, 15_000)
        val lines = res.stdout.lineSequence().toList()
        val err = lines.firstOrNull { it.startsWith("QUAYDIRERR ") }?.removePrefix("QUAYDIRERR ")?.trim()
        if (!err.isNullOrBlank()) throw IllegalStateException(err)
        if (!res.ok) {
            val detail = res.stderr.trim().ifBlank { res.stdout.trim() }.take(200)
            throw IllegalStateException(if (detail.isNotBlank()) "创建文件夹失败：$detail" else "创建文件夹失败")
        }
        return lines.firstOrNull { it.startsWith("QUAYCREATED ") }?.removePrefix("QUAYCREATED ")?.trim()
            ?.takeIf { it.isNotBlank() } ?: fullPath
    }

    internal fun buildCrumbs(path: String): List<LiveSession.HostDirectoryCrumb> {
        val normalized = path.trim().ifBlank { "/" }
        if (normalized == "/") return listOf(LiveSession.HostDirectoryCrumb("/", "/"))
        val crumbs = mutableListOf(LiveSession.HostDirectoryCrumb("/", "/"))
        val acc = StringBuilder()
        for (segment in normalized.trim('/').split('/')) {
            if (segment.isBlank()) continue
            acc.append('/').append(segment)
            crumbs += LiveSession.HostDirectoryCrumb(segment, acc.toString())
        }
        return crumbs
    }
}
