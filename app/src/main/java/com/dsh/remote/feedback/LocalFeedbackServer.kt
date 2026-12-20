package com.dsh.remote.feedback

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 本机反馈服务器端点：仅监听 127.0.0.1 随机端口，并用随机 Token 防止同机其它进程乱写。 */
data class LocalFeedbackEndpoint(
    val port: Int,
    val token: String,
) {
    val baseUrl: String get() = "http://127.0.0.1:$port"
    val feedbackUrl: String get() = "$baseUrl/api/feedback"
}

/**
 * 轻量本机 HTTP 服务器：
 * - `POST /api/feedback` 接收 JSON 反馈并落盘；
 * - `GET /health` 探活；
 * - 仅绑定 `127.0.0.1`，请求必须携带 `X-Quay-Token`。
 */
class LocalFeedbackServer(
    private val store: LocalFeedbackStore,
    private val token: String,
) {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "quay-feedback-http").apply { isDaemon = true }
    }
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))

    val port: Int get() = serverSocket.localPort

    fun start() {
        if (!running.compareAndSet(false, true)) return
        Thread({
            while (running.get() && !serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                executor.execute { handleClient(client) }
            }
        }, "quay-feedback-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()
            val headerText = readHeaders(input) ?: return
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(' ') ?: return
            if (requestLine.size < 2) return
            val method = requestLine[0].uppercase()
            val path = requestLine[1].substringBefore('?')

            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            val suppliedToken = headers["x-quay-token"]
                ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
            if (suppliedToken != token) {
                writeJson(output, 401, buildJsonObject {
                    put("ok", false)
                    put("error", "unauthorized")
                })
                return
            }

            if (method == "GET" && (path == "/health" || path == "/health/")) {
                writeJson(output, 200, buildJsonObject { put("ok", true) })
                return
            }

            if (path != "/api/feedback" && path != "/api/feedback/") {
                writeJson(output, 404, buildJsonObject {
                    put("ok", false)
                    put("error", "not_found")
                })
                return
            }
            if (method != "POST") {
                writeJson(output, 405, buildJsonObject {
                    put("ok", false)
                    put("error", "method_not_allowed")
                })
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            val bodyText = String(bodyBytes, 0, read, Charsets.UTF_8)
            val draft = runCatching {
                FeedbackRules.json.decodeFromString<FeedbackDraft>(bodyText)
            }.getOrNull()
            if (draft == null) {
                writeJson(output, 400, buildJsonObject {
                    put("ok", false)
                    put("error", "invalid_json")
                })
                return
            }

            val invalid = FeedbackRules.validate(draft)
            if (invalid != null) {
                writeJson(output, 400, buildJsonObject {
                    put("ok", false)
                    put("error", invalid)
                })
                return
            }

            val normalized = FeedbackRules.normalize(draft)
            val entry = FeedbackEntry(
                id = UUID.randomUUID().toString(),
                category = normalized.category,
                text = normalized.text,
                contact = normalized.contact,
                appVersion = normalized.appVersion,
                device = normalized.device,
                createdAt = if (normalized.createdAt > 0L) normalized.createdAt else System.currentTimeMillis(),
            )
            store.append(entry)
            writeJson(output, 201, buildJsonObject {
                put("ok", true)
                put("id", entry.id)
            })
        }
    }

    private fun readHeaders(input: BufferedInputStream): String? {
        val bytes = ArrayList<Byte>(256)
        var matched = 0
        while (bytes.size < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            bytes.add(b.toByte())
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) {
                val arr = bytes.toByteArray()
                return String(arr, 0, (arr.size - 4).coerceAtLeast(0), Charsets.UTF_8)
            }
        }
        return null
    }

    private fun writeJson(output: OutputStream, status: Int, body: JsonObject) {
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            201 -> "Created"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val head = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        output.write(head)
        output.write(payload)
        output.flush()
    }

    private companion object {
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_BODY_BYTES = 64 * 1024
    }
}

/** 向本机反馈服务器提交一条反馈的客户端。 */
object LocalFeedbackClient {
    fun submit(
        endpoint: LocalFeedbackEndpoint,
        draft: FeedbackDraft,
        connectTimeoutMs: Int = 3_000,
        readTimeoutMs: Int = 3_000,
    ): Result<String> = runCatching {
        val invalid = FeedbackRules.validate(draft)
        if (invalid != null) error(invalid)
        val normalized = FeedbackRules.normalize(draft)
        val payload = FeedbackRules.json
            .encodeToString(FeedbackDraft.serializer(), normalized)
            .toByteArray(Charsets.UTF_8)
        val conn = (URL(endpoint.feedbackUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Quay-Token", endpoint.token)
            setFixedLengthStreamingMode(payload.size)
        }
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val responseText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (code !in 200..299) {
                val message = runCatching {
                    (FeedbackRules.json.parseToJsonElement(responseText) as? JsonObject)
                        ?.get("error")?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                error(message?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            val obj = FeedbackRules.json.parseToJsonElement(responseText) as? JsonObject
                ?: error("本机反馈服务器返回格式异常")
            if (obj["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                error(obj["error"]?.jsonPrimitive?.contentOrNull ?: "本机反馈服务器拒绝了请求")
            }
            obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
