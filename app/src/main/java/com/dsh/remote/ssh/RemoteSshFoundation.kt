package com.dsh.remote.ssh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 统一的远端桌面连接生命周期状态机（Codex / Antigravity 共用）。
 */
enum class RemoteConnectionPhase {
    DISCONNECTED,
    SSH_CONNECTING,
    BOOTSTRAPPING,
    TUNNELING,
    HANDSHAKING,
    CONNECTED,
    RECONNECTING,
}

/**
 * 对齐官方 Antigravity `RemoteManager` 与 Codex `ssh-websocket-v0` 的重连与保活策略常量。
 */
object RemoteReconnectPolicy {
    /** 退避序列：1s → 2s → 4s → 8s → 15s → 30s（共 10 次自动尝试）。 */
    val BACKOFF_DELAYS_MS: LongArray = longArrayOf(
        1_000L, 2_000L, 4_000L, 8_000L, 15_000L,
        30_000L, 30_000L, 30_000L, 30_000L, 30_000L,
    )

    /** 稳定在线超过 60s 后，下次断线重置重试预算。 */
    const val STABLE_SESSION_RESET_MS: Long = 60_000L

    /** App 回到前台唤醒探活超时（对齐官方 RESUME_CHECK_TIMEOUT_MS = 8000）。 */
    const val RESUME_PROBE_TIMEOUT_MS: Long = 8_000L

    /** 应用层定时健康检查间隔。 */
    const val HEALTH_CHECK_INTERVAL_MS: Long = 25_000L

    fun nextDelayMs(attemptIndex: Int): Long? {
        if (attemptIndex < 0 || attemptIndex >= BACKOFF_DELAYS_MS.size) return null
        return BACKOFF_DELAYS_MS[attemptIndex]
    }
}

/**
 * 公共远端 shell 环境加载器与日志脱敏工具。
 */
object RemoteEnvPrelude {
    /**
     * 加载非交互 SSH 登录中缺失的用户 profile 与 systemd user environment（`~/.config/environment.d/` 下的 `.conf`）。
     * 静默屏蔽 stdout/stderr，避免 profile 输出污染协议流。
     */
    fun shellSnippet(extraEnv: List<Pair<String, String>> = emptyList()): String = buildString {
        appendLine("for pf in \"\$HOME/.profile\" \"\$HOME/.bash_profile\" \"\$HOME/.bashrc\" \"\$HOME/.zprofile\" \"\$HOME/.zshrc\"; do")
        appendLine("  if [ -f \"\$pf\" ]; then . \"\$pf\" >/dev/null 2>&1 || true; fi")
        appendLine("done")
        appendLine("if [ -d \"\$HOME/.config/environment.d\" ]; then")
        appendLine("  for ef in \"\$HOME/.config/environment.d\"/*.conf; do")
        appendLine("    [ -f \"\$ef\" ] || continue")
        appendLine("    while IFS= read -r line || [ -n \"\$line\" ]; do")
        appendLine("      case \"\$line\" in ''|'#'*) continue ;; esac")
        appendLine("      case \"\$line\" in export\\ *) line=\${line#export } ;; esac")
        appendLine("      KEY=\${line%%=*}")
        appendLine("      VAL=\${line#*=}")
        appendLine("      case \"\$KEY\" in ''|*[!A-Za-z0-9_]*) continue ;; esac")
        appendLine("      case \"\$VAL\" in \\\"*\\\") VAL=\${VAL#\\\"}; VAL=\${VAL%\\\"} ;; \\'*\\') VAL=\${VAL#\\'}; VAL=\${VAL%\\'} ;; esac")
        appendLine("      export \"\$KEY=\$VAL\"")
        appendLine("    done < \"\$ef\"")
        appendLine("  done")
        appendLine("fi")
        for ((k, v) in extraEnv) {
            if (k.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$"))) {
                appendLine("export $k=${RemoteShell.shQuote(v)}")
            }
        }
    }

    /** 脱敏日志/报错文本中的敏感令牌（CSRF token、Bearer token、query token）。 */
    fun redactSecrets(text: String, secrets: Collection<String> = emptyList()): String {
        var out = RemoteShell.redactTokens(text)
        out = out.replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE), "Bearer •••")
        out = out.replace(Regex("\"csrfToken\"\\s*:\\s*\"[^\"]+\""), "\"csrfToken\":\"•••\"")
        for (secret in secrets) {
            if (secret.length >= 6) {
                out = out.replace(secret, "•••")
            }
        }
        return out
    }
}

/**
 * 复刻官方 Codex (`ssh-websocket-v0`) 与 Antigravity (`bootstrapProtocol.js`) 的随机帧头隔离机制：
 * - 在任意远端 shell 输出（MOTD / rc 警告）之后精准定位协议起点；
 * - 支持二进制流帧头（Codex `app-server proxy`）与文本行帧头（Antigravity `READY` 引导）。
 */
object MarkerStreamFilter {
    private val rng = SecureRandom()

    /** 24 位小写十六进制标记（12 字节随机数），用于文本协议行隔离。 */
    fun newHexMarker(): String {
        val bytes = ByteArray(12).also { rng.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** 8 字节随机二进制帧头（对齐官方 Codex `randomBytes(8)`）。 */
    fun newBinaryMarker(): ByteArray = ByteArray(8).also { rng.nextBytes(it) }

    /**
     * 把任意字节数组编码为 POSIX `printf` 八进制转义串（例如 `\101\377...`），
     * 在 dash / bash / zsh / busybox sh 下均能逐字节无损输出原始二进制帧头。
     */
    fun toPosixPrintfOctal(bytes: ByteArray): String = buildString(bytes.size * 4) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append('\\')
            append(String.format("%03o", v))
        }
    }

    /**
     * 从 [input] 中持续扫描直到完整匹配 [marker] 字节序列，丢弃帧头之前的全部 MOTD/rc 噪声，
     * 返回紧随 [marker] 之后可读的 [PushbackInputStream]（零丢失紧跟帧头的首包字节）。
     *
     * 若读到 EOF 或扫描超过 [maxPreludeBytes] 仍未找到帧头，抛出 [IllegalStateException]。
     */
    fun awaitBinaryMarker(
        input: InputStream,
        marker: ByteArray,
        maxPreludeBytes: Int = 256 * 1024,
    ): PushbackInputStream {
        require(marker.isNotEmpty()) { "marker must not be empty" }
        val buf = ByteArray(4096)
        val window = ByteArrayOutputStream()
        var totalScanned = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) {
                val tail = window.toByteArray().toString(Charsets.UTF_8).trim().takeLast(300)
                throw IllegalStateException(
                    if (tail.isNotBlank()) "远端代理在握手前已退出：$tail" else "远端代理在握手前已退出",
                )
            }
            if (n == 0) continue
            window.write(buf, 0, n)
            totalScanned += n
            val combined = window.toByteArray()
            val idx = indexOfBytes(combined, marker)
            if (idx >= 0) {
                val afterIdx = idx + marker.size
                val leftoverLen = combined.size - afterIdx
                val pb = PushbackInputStream(input, maxOf(leftoverLen, 64))
                if (leftoverLen > 0) {
                    pb.unread(combined, afterIdx, leftoverLen)
                }
                return pb
            }
            if (totalScanned > maxPreludeBytes) {
                val tail = combined.toString(Charsets.UTF_8).trim().takeLast(300)
                throw IllegalStateException("远端输出超过上限仍未收到代理帧头：$tail")
            }
            // 只保留可能跨越读取边界的尾部 marker.size - 1 字节，避免无限增长
            if (combined.size > marker.size * 4) {
                val keep = marker.size - 1
                window.reset()
                if (keep > 0) {
                    window.write(combined, combined.size - keep, keep)
                }
            }
        }
    }

    /**
     * 解析 `<marker> <EVENT> [payload]` 协议行（对齐官方 `parseBootstrapLine`）。
     * 即使 rc 文件输出没有末尾换行把 marker 粘在行中也能精准切出。
     */
    data class MarkedEvent(val event: String, val payload: String)

    fun parseMarkedLine(line: String, marker: String): MarkedEvent? {
        if (marker.isEmpty()) return null
        val prefix = "$marker "
        val at = line.indexOf(prefix)
        if (at < 0) return null
        val rest = line.substring(at + prefix.length).trimEnd('\r', '\n')
        if (rest.isBlank()) return null
        val sp = rest.indexOf(' ')
        return if (sp < 0) {
            MarkedEvent(event = rest.trim(), payload = "")
        } else {
            MarkedEvent(
                event = rest.substring(0, sp).trim(),
                payload = rest.substring(sp + 1),
            )
        }
    }

    internal fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        val limit = haystack.size - needle.size
        outer@ for (i in 0..limit) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}

/**
 * 把带随机二进制帧头的 SSH exec 双向流（例如 `exec codex app-server proxy`）
 * 桥接为本地单连接回环 TCP 端口 `127.0.0.1:<port>`，供 OkHttp WebSocket 直接握手通信。
 *
 * 相比随机远端端口 + `--ws-auth capability-token`：
 * - 零远端端口占用与冲突；
 * - 严格隔离登录 shell MOTD 噪声；
 * - 任一端断开立即联动释放另一端，杜绝僵尸隧道。
 */
class SshExecSocketBridge private constructor(
    private val server: ServerSocket,
    private val execStream: SshSession.ExecStream,
    private val alignedInput: InputStream,
    private val onClosed: ((String) -> Unit)?,
) : java.io.Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    @Volatile private var acceptedSocket: Socket? = null

    val localPort: Int get() = server.localPort

    private fun start() {
        scope.launch {
            val socket = runCatching { server.accept() }.getOrNull()
            if (socket == null || closed.get()) {
                runCatching { socket?.close() }
                closeInternal("本地桥接端口已关闭")
                return@launch
            }
            acceptedSocket = socket
            runCatching { socket.tcpNoDelay = true }
            // 单连接桥接：accept 后立即关掉监听 socket，避免本机其他进程连入。
            runCatching { server.close() }

            val localIn = socket.getInputStream()
            val localOut = socket.getOutputStream()
            val remoteOut = execStream.output

            val up = Thread({
                runCatching {
                    val buf = ByteArray(32 * 1024)
                    while (!closed.get()) {
                        val n = localIn.read(buf)
                        if (n <= 0) break
                        remoteOut.write(buf, 0, n)
                        remoteOut.flush()
                    }
                }
                runCatching { remoteOut.close() }
            }, "ssh-ws-bridge-up").apply {
                isDaemon = true
                start()
            }

            var reason = "远端代理通道已关闭"
            try {
                val buf = ByteArray(32 * 1024)
                while (!closed.get()) {
                    val n = alignedInput.read(buf)
                    if (n <= 0) break
                    localOut.write(buf, 0, n)
                    localOut.flush()
                }
            } catch (e: Throwable) {
                reason = e.message ?: "远端代理读取中断"
            } finally {
                runCatching { up.interrupt() }
                closeInternal(reason)
            }
        }
    }

    private fun closeInternal(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        runCatching { acceptedSocket?.close() }
        runCatching { server.close() }
        runCatching { execStream.close() }
        runCatching { scope.cancel() }
        onClosed?.invoke(reason)
    }

    override fun close() {
        closeInternal("连接已关闭")
    }

    companion object {
        /**
         * 通过 [session] 启动 [remoteExecCommand]（前面自动加 8 字节随机二进制帧头），
         * 等待帧头同步成功后启动本地回环桥接端口并返回 [SshExecSocketBridge]。
         */
        suspend fun open(
            session: SshSession,
            preludeScript: String,
            remoteExecCommand: String,
            onClosed: ((String) -> Unit)? = null,
        ): SshExecSocketBridge {
            val marker = MarkerStreamFilter.newBinaryMarker()
            val octal = MarkerStreamFilter.toPosixPrintfOctal(marker)
            val script = buildString {
                if (preludeScript.isNotBlank()) {
                    appendLine(preludeScript)
                }
                appendLine("printf '$octal'")
                appendLine(remoteExecCommand)
            }
            val execStream = session.openExecStream(script)
            val aligned = try {
                MarkerStreamFilter.awaitBinaryMarker(execStream.input, marker)
            } catch (e: Throwable) {
                runCatching { execStream.close() }
                throw e
            }
            val server = try {
                ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            } catch (e: Throwable) {
                runCatching { execStream.close() }
                throw e
            }
            return SshExecSocketBridge(server, execStream, aligned, onClosed).also { it.start() }
        }
    }
}

/**
 * 通用远端文件条目（供 Codex / Antigravity 右侧栏文件浏览器与产物预览共用）。
 */
data class RemoteFileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val sizeBytes: Long = 0L,
    val modifiedEpochSec: Long = 0L,
    val hidden: Boolean = name.startsWith("."),
)

data class RemoteFileListing(
    val path: String,
    val home: String,
    val entries: List<RemoteFileEntry>,
    val truncated: Boolean = false,
)

/**
 * 通用 SSH 宿主机文件浏览与读取工具（当 RPC 文件接口不可用或 Antigravity 浏览任意目录时使用）。
 */
object RemoteFileOps {
    private const val MAX_ENTRIES = 300
    const val MAX_PREVIEW_BYTES = 512 * 1024

    suspend fun listFiles(session: SshSession, rawPath: String?): RemoteFileListing {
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
            appendLine("if [ ! -d \"\$TARGET\" ]; then echo 'QUAYFERR 目录不存在或不可访问'; exit 2; fi")
            appendLine("RESOLVED=\"\$(cd \"\$TARGET\" 2>/dev/null && pwd -P)\" || { echo 'QUAYFERR 无法进入目录'; exit 2; }")
            appendLine("printf 'QUAYFHOME %s\\n' \"\$HOME_DIR\"")
            appendLine("printf 'QUAYFPATH %s\\n' \"\$RESOLVED\"")
            appendLine("if command -v python3 >/dev/null 2>&1; then")
            appendLine("  python3 - \"\$RESOLVED\" <<'PY'")
            appendLine("import os, sys")
            appendLine("root = sys.argv[1]")
            appendLine("try:")
            appendLine("    names = os.listdir(root)")
            appendLine("except Exception as e:")
            appendLine("    print('QUAYFERR', str(e)); sys.exit(2)")
            appendLine("for n in names:")
            appendLine("    p = os.path.join(root, n)")
            appendLine("    try:")
            appendLine("        st = os.stat(p)")
            appendLine("        isdir = 1 if os.path.isdir(p) else 0")
            appendLine("        sz = 0 if isdir else st.st_size")
            appendLine("        mt = int(st.st_mtime)")
            appendLine("    except Exception:")
            appendLine("        isdir = 1 if os.path.isdir(p) else 0; sz = 0; mt = 0")
            appendLine("    print(f'QUAYFITEM\\t{isdir}\\t{sz}\\t{mt}\\t{n}')")
            appendLine("PY")
            appendLine("else")
            appendLine("  for item in \"\$RESOLVED\"/* \"\$RESOLVED\"/.[!.]* \"\$RESOLVED\"/..?*; do")
            appendLine("    [ -e \"\$item\" ] || continue")
            appendLine("    NAME=\"\${item##*/}\"")
            appendLine("    [ \"\$NAME\" = '.' ] || [ \"\$NAME\" = '..' ] && continue")
            appendLine("    if [ -d \"\$item\" ]; then ISDIR=1; SZ=0; else ISDIR=0; SZ=\$(wc -c < \"\$item\" 2>/dev/null || echo 0); fi")
            appendLine("    printf 'QUAYFITEM\\t%s\\t%s\\t0\\t%s\\n' \"\$ISDIR\" \"\$SZ\" \"\$NAME\"")
            appendLine("  done")
            appendLine("fi")
        }
        val res = session.run(script, 15_000)
        val lines = res.stdout.lineSequence().toList()
        val err = lines.firstOrNull { it.startsWith("QUAYFERR ") }?.removePrefix("QUAYFERR ")?.trim()
        if (!err.isNullOrBlank()) throw IllegalStateException(err)
        if (!res.ok) {
            val detail = res.stderr.trim().ifBlank { res.stdout.trim() }.take(200)
            throw IllegalStateException(if (detail.isNotBlank()) "读取文件列表失败：$detail" else "读取文件列表失败")
        }
        val home = lines.firstOrNull { it.startsWith("QUAYFHOME ") }?.removePrefix("QUAYFHOME ")?.trim().orEmpty()
        val path = lines.firstOrNull { it.startsWith("QUAYFPATH ") }?.removePrefix("QUAYFPATH ")?.trim().orEmpty()
            .ifBlank { requested.ifBlank { home.ifBlank { "/" } } }
        val base = path.trimEnd('/')
        val all = lines.filter { it.startsWith("QUAYFITEM\t") }.mapNotNull { line ->
            val parts = line.split('\t', limit = 5)
            if (parts.size < 5) return@mapNotNull null
            val isDir = parts[1].trim() == "1"
            val size = parts[2].trim().toLongOrNull() ?: 0L
            val mtime = parts[3].trim().toLongOrNull() ?: 0L
            val name = parts[4]
            if (name.isBlank()) return@mapNotNull null
            val fullPath = if (base.isEmpty()) "/$name" else "$base/$name"
            RemoteFileEntry(
                name = name,
                path = fullPath,
                isDir = isDir,
                sizeBytes = size,
                modifiedEpochSec = mtime,
            )
        }.sortedWith(
            compareByDescending<RemoteFileEntry> { it.isDir }
                .thenBy { it.hidden }
                .thenBy { it.name.lowercase() },
        )
        return RemoteFileListing(
            path = path,
            home = home,
            entries = all.take(MAX_ENTRIES),
            truncated = all.size > MAX_ENTRIES,
        )
    }

    suspend fun readFileBytes(session: SshSession, remotePath: String, maxBytes: Int = 10 * 1024 * 1024): ByteArray =
        session.downloadFile(remotePath, maxBytes)
}
