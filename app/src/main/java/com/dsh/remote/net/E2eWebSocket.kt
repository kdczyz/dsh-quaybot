package com.dsh.remote.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

/**
 * 端到端加密 WebSocket 桥（走 `wss://<gateway>/__dsh/ws`）。
 *
 * 复用于 `/api/remote.mux`（DshMux）与 `/gw/ws/screens/...`（虚拟屏画面流与键鼠控制）：
 * - 建连后首帧发送加密 `FRAME_CONTROL { t: "init", p: targetPath, h: ... }`；
 * - 所有上下行文本（0x01）与二进制（0x02）业务帧均以 AES-256-GCM 密文帧传输，中转 Worker 无法窥探任何内容。
 */
class E2eWebSocket(
    private val client: OkHttpClient,
    private val e2eSession: E2eSession,
    private val targetPathAndQuery: String,
    private val hostHeader: String? = null,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val listener: Listener,
    /** 非敏感泳道提示（如 `media`），供 quayremote 三泳道分流且不破坏零知识边界。 */
    private val lane: String? = null,
    /** 视频等已压缩二进制流可传 false（`z: "none"`），避免无谓 gzip；服务端若仍带 0x10 标志仍会正常解压。 */
    private val compress: Boolean = true,
) {
    interface Listener {
        fun onOpen(response: Response)
        fun onText(text: String) {}
        fun onBinary(bytes: ByteArray) {}
        fun onClosed(code: Int, reason: String) {}
        fun onFailure(error: Throwable, response: Response? = null) {}
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val decoder = E2eCrypto.FrameDecoder(maxFrameBytes = 64 * 1024 * 1024)
    private val closed = AtomicBoolean(false)
    private val heartbeatScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private val pendingPong = AtomicReference<CompletableDeferred<Boolean>?>(null)

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var activeSession: E2eSession.ActiveSession? = null

    @Volatile
    var lastActivityAt: Long = 0L
        private set

    @Volatile
    var isOpen: Boolean = false
        private set

    fun currentSid(): String? = activeSession?.sid

    private fun markActivity() {
        lastActivityAt = System.currentTimeMillis()
        pendingPong.getAndSet(null)?.complete(true)
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        pendingPong.getAndSet(null)?.complete(false)
    }

    private fun sendControl(obj: JsonObject): Boolean {
        val ws = socket ?: return false
        val session = activeSession ?: return false
        if (!isOpen || closed.get()) return false
        return try {
            val sealed = session.sealC2s(E2eCrypto.FRAME_CONTROL, obj.toString().toByteArray(Charsets.UTF_8))
            val wire = E2eCrypto.encodeLengthPrefixed(sealed)
            ws.send(wire.toByteString())
        } catch (_: Throwable) {
            false
        }
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        stopHeartbeat()
        heartbeatJob = heartbeatScope.launch {
            while (isActive && !closed.get() && isOpen) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!isActive || closed.get() || !isOpen) break
                val now = System.currentTimeMillis()
                // 近期已有端到端下行帧到达（含业务帧或 pong）时跳过主动发包，避免无谓流量
                if (now - lastActivityAt < HEARTBEAT_IDLE_THRESHOLD_MS) continue
                val sentAt = System.currentTimeMillis()
                val sent = sendControl(buildJsonObject {
                    put("t", "ping")
                    put("ts", sentAt)
                })
                if (!sent) {
                    failAndClose(webSocket, IOException("E2EE heartbeat send failed"))
                    break
                }
                delay(HEARTBEAT_PONG_TIMEOUT_MS)
                if (!isActive || closed.get() || !isOpen) break
                if (lastActivityAt < sentAt) {
                    android.util.Log.w("DshWs", "E2EE end-to-end heartbeat timeout (no pong/data for ${System.currentTimeMillis() - sentAt}ms)")
                    failAndClose(webSocket, IOException("E2EE end-to-end heartbeat timeout"))
                    break
                }
            }
        }
    }

    /**
     * 主动端到端探活（用于回前台 / 切网络 / RPC 连续报错时快速识别假连接）。
     * 发送加密 `{"t":"ping"}` 并等待宿主机 relay 返回 `{"t":"pong"}`（或任意 S2C 数据帧）。
     */
    suspend fun probeAlive(timeoutMs: Long = 4_000L): Boolean {
        val ws = socket ?: return false
        if (!isOpen || closed.get()) return false
        val waiter = CompletableDeferred<Boolean>()
        pendingPong.getAndSet(waiter)?.complete(false)
        val sentAt = System.currentTimeMillis()
        val sent = sendControl(buildJsonObject {
            put("t", "ping")
            put("ts", sentAt)
        })
        if (!sent) {
            pendingPong.compareAndSet(waiter, null)
            failAndClose(ws, IOException("E2EE probe send failed"))
            return false
        }
        val ok = withTimeoutOrNull(timeoutMs.coerceAtLeast(1_000L)) { waiter.await() } == true ||
            (lastActivityAt >= sentAt && isOpen && !closed.get())
        pendingPong.compareAndSet(waiter, null)
        if (!ok && isOpen && !closed.get()) {
            android.util.Log.w("DshWs", "E2EE active probe timed out (${timeoutMs}ms), closing stale tunnel")
            failAndClose(ws, IOException("E2EE active probe timeout"))
        }
        return ok
    }

    fun connect(): WebSocket? {
        if (closed.get()) return null
        val bound = when (val res = e2eSession.ensureBound()) {
            is E2eSession.BindResult.Success -> res.session
            is E2eSession.BindResult.AuthRejected -> {
                listener.onFailure(IOException("E2EE auth rejected: ${res.reason}"))
                return null
            }
            is E2eSession.BindResult.Failed -> {
                listener.onFailure(IOException("E2EE bind failed: ${res.reason}"))
                return null
            }
            is E2eSession.BindResult.Unsupported -> {
                listener.onFailure(IOException("E2EE unsupported: ${res.reason}"))
                return null
            }
        }
        activeSession = bound

        val reqBuilder = Request.Builder()
            .url(e2eSession.wsEndpointUrl())
            .get()
            .header("X-DSH-E2E-Sid", bound.sid)
            .header("Cookie", "dshr_sid=${bound.sid}")
            .header("Origin", e2eSession.origin)
        if (!hostHeader.isNullOrBlank()) {
            reqBuilder.header("Host", hostHeader)
        }
        if (!lane.isNullOrBlank()) {
            reqBuilder.header("X-DSH-Lane", lane)
        }

        val ws = client.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                try {
                    val initHeaders = buildJsonObject {
                        put("origin", e2eSession.origin)
                        for ((k, v) in extraHeaders) {
                            val lower = k.lowercase()
                            if (lower == "host" || lower == "cookie" || lower == "x-dsh-e2e-sid" || lower == "origin") continue
                            put(lower, v)
                        }
                    }
                    val initPayload = buildJsonObject {
                        put("t", "init")
                        put("p", targetPathAndQuery)
                        put("h", initHeaders)
                        put("z", if (compress) "gzip" else "none")
                    }.toString().toByteArray(Charsets.UTF_8)
                    val frame = bound.sealC2s(E2eCrypto.FRAME_CONTROL, initPayload)
                    val wire = E2eCrypto.encodeLengthPrefixed(frame)
                    if (!webSocket.send(wire.toByteString())) {
                        throw IOException("failed to send E2EE WS init frame")
                    }
                    isOpen = true
                    lastActivityAt = System.currentTimeMillis()
                    startHeartbeat(webSocket)
                    listener.onOpen(response)
                } catch (e: Throwable) {
                    isOpen = false
                    runCatching { webSocket.close(1011, "e2e-init-failed") }
                    listener.onFailure(e, response)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (closed.get()) return
                val session = activeSession ?: return
                val frames = try {
                    decoder.push(bytes.toByteArray())
                } catch (e: Throwable) {
                    failAndClose(webSocket, e)
                    return
                }
                for (rawFrame in frames) {
                    if (closed.get()) return
                    val opened = try {
                        session.openS2c(rawFrame)
                    } catch (e: Throwable) {
                        // 解密/重放窗口失败 = 该 sid 的密钥或序号域已不可用，继续复用只会让
                        // 每次重连都绑在坏会话上（「手动重连无效、只能重启 App」的根因之一）。
                        android.util.Log.w("DshWs", "E2EE WS decrypt failed on sid=${bound.sid}: ${e.message}, invalidating session")
                        runCatching { e2eSession.invalidate(bound.sid) }
                        failAndClose(webSocket, IOException("E2EE WS decrypt failed: ${e.message}", e))
                        return
                    }
                    when (opened.type) {
                        E2eCrypto.FRAME_CONTROL -> handleControl(webSocket, opened.plaintext)
                        E2eCrypto.FRAME_DATA -> {
                            markActivity()
                            handleData(opened.plaintext)
                        }
                        E2eCrypto.FRAME_CLOSE -> {
                            isOpen = false
                            stopHeartbeat()
                            if (closed.compareAndSet(false, true)) {
                                runCatching { webSocket.close(1000, "remote-close") }
                                listener.onClosed(1000, "remote-close")
                            }
                            return
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // 严格忽略任何未加密文本帧，杜绝明文注入
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isOpen = false
                stopHeartbeat()
                if (closed.compareAndSet(false, true)) {
                    listener.onClosed(code, reason)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isOpen = false
                stopHeartbeat()
                if (response?.code == 401) {
                    e2eSession.invalidate(bound.sid)
                }
                if (closed.compareAndSet(false, true)) {
                    listener.onFailure(t, response)
                }
            }
        })
        socket = ws
        return ws
    }

    private fun handleControl(webSocket: WebSocket, plaintext: ByteArray) {
        val obj = runCatching {
            json.parseToJsonElement(String(plaintext, Charsets.UTF_8)).jsonObject
        }.getOrNull() ?: return
        (obj["renew"] as? JsonObject)?.let { renew ->
            val psk = renew["psk"]?.jsonPrimitive?.content
            val kid = renew["kid"]?.jsonPrimitive?.content
            if (!psk.isNullOrBlank()) e2eSession.applyRenewal(psk, kid)
        }
        when (obj["t"]?.jsonPrimitive?.content) {
            "pong" -> {
                val upstreamAlive = obj["upstream"]?.jsonPrimitive?.booleanOrNull
                if (upstreamAlive == false) {
                    failAndClose(webSocket, IOException("E2EE upstream closed"))
                } else {
                    markActivity()
                }
            }
            "close" -> {
                val code = obj["code"]?.jsonPrimitive?.intOrNull ?: 1000
                val reason = obj["reason"]?.jsonPrimitive?.content.orEmpty()
                isOpen = false
                stopHeartbeat()
                if (closed.compareAndSet(false, true)) {
                    runCatching { webSocket.close(1000, reason.take(80)) }
                    listener.onClosed(code, reason)
                }
            }
            "error" -> {
                val message = obj["message"]?.jsonPrimitive?.content ?: "relay error"
                failAndClose(webSocket, IOException(message))
            }
            else -> {
                markActivity()
            }
        }
    }

    private fun handleData(plaintext: ByteArray) {
        if (plaintext.isEmpty()) return
        val rawOpcode = plaintext[0].toInt() and 0xff
        val isCompressed = (rawOpcode and 0x10) != 0
        val opcode = rawOpcode and 0x0f
        val rawPayload = plaintext.copyOfRange(1, plaintext.size)
        val payload = if (isCompressed) {
            GZIPInputStream(ByteArrayInputStream(rawPayload)).use { it.readBytes() }
        } else {
            rawPayload
        }
        if (opcode == 0x01) {
            listener.onText(String(payload, Charsets.UTF_8))
        } else {
            listener.onBinary(payload)
        }
    }

    private fun failAndClose(webSocket: WebSocket, error: Throwable) {
        isOpen = false
        stopHeartbeat()
        if (closed.compareAndSet(false, true)) {
            runCatching { webSocket.close(1002, "e2e-error") }
            listener.onFailure(error, null)
        }
    }

    fun sendText(text: String): Boolean = sendFramed(0x01, text.toByteArray(Charsets.UTF_8))

    fun sendBinary(data: ByteArray): Boolean = sendFramed(0x02, data)

    private fun sendFramed(opcode: Int, payload: ByteArray): Boolean {
        val ws = socket ?: return false
        val session = activeSession ?: return false
        if (!isOpen || closed.get()) return false
        return try {
            val plaintext = ByteArray(1 + payload.size)
            plaintext[0] = opcode.toByte()
            System.arraycopy(payload, 0, plaintext, 1, payload.size)
            val sealed = session.sealC2s(E2eCrypto.FRAME_DATA, plaintext)
            val wire = E2eCrypto.encodeLengthPrefixed(sealed)
            ws.send(wire.toByteString())
        } catch (_: Throwable) {
            false
        }
    }

    fun close(code: Int = 1000, reason: String = "client-close") {
        isOpen = false
        stopHeartbeat()
        val ws = socket
        val session = activeSession
        val notifyClosed = closed.compareAndSet(false, true)
        if (notifyClosed) {
            if (ws != null && session != null) {
                runCatching {
                    val ctrl = """{"t":"close"}""".toByteArray(Charsets.UTF_8)
                    val wire = E2eCrypto.encodeLengthPrefixed(session.sealC2s(E2eCrypto.FRAME_CONTROL, ctrl))
                    ws.send(wire.toByteString())
                }
            }
            runCatching { ws?.close(code, reason) }
        }
        socket = null
        heartbeatScope.cancel()
        // 本地主动关闭也必须产生终态回调。OkHttp 的 onClosed 不保证在 close() 后触发，
        // 缺失它会让 DshMux.reconnectLoop 永远卡在 collectorDone.await()，后续重连全部失效。
        if (notifyClosed) {
            runCatching { listener.onClosed(code, reason) }
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 12_000L
        private const val HEARTBEAT_IDLE_THRESHOLD_MS = 10_000L
        private const val HEARTBEAT_PONG_TIMEOUT_MS = 10_000L
    }
}
