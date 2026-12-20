package com.dsh.remote.gateway

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import com.dsh.remote.net.E2eSession
import com.dsh.remote.net.E2eWebSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 虚拟屏 WebSocket 双向流：下行 DSH1 增量帧 + 上行键鼠输入共用一条连接。
 *
 * 相比「HTTP 长连接取帧 + 独立 HTTP POST 输入」：
 * - 少一跳握手/转发，输入与画面共用连接，服务端收到输入即 notify_input 立即回帧；
 * - 上行覆盖式单飞（[sendInput]）：指针位移只保留最新终点，离散事件走小队列，在途只 1 条，
 *   慢链路下延迟上限 = 1×RTT，不会像每输入一协程那样堆积。
 *
 * 帧协议与 [Dsh1] 完全一致（"DSH1" + uint32 LE 头长 + JSON 头 + tile 负载拼接）。
 * 服务端经插件 /botmode/api/screen/ws 代理直连 Python 网关 /ws/screens/<bot>/stream。
 */
class ScreenWsStream(
    private val client: OkHttpClient,
    private val wsUrl: String,
    private val headers: Map<String, String>,
    private val onFrame: (Dsh1.Frame) -> Unit,
    private val onState: (open: Boolean) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val e2eSession: E2eSession? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val closed = AtomicBoolean(false)

    /**
     * 定序帧队列：单消费者串行解析。
     * 原实现每条 WS 消息 launch 一个协程并行解析 → 帧乱序合成（拖影/残影）、
     * 瞬间几十个 Bitmap 同时在飞（OOM 闪退）。单消费者 + 容量 2 的队列同时解决两者。
     */
    private val frames = kotlinx.coroutines.channels.Channel<ByteArray>(capacity = 2)
    private val pumpJob = scope.launch {
        for (bytes in frames) {
            try {
                parseFrame(bytes)
            } catch (t: Throwable) {
                onError(t.message ?: "frame decode failed")
            }
        }
    }

    @Volatile private var socket: WebSocket? = null

    private fun noteDropped() {
        val n = droppedFrames
        if (n > 0 && n % 20 == 0) {
            android.util.Log.w("ScreenWs", "frame queue backpressure: dropped=$n (server will resend dirty tiles)")
        }
    }
    @Volatile private var e2eSocket: E2eWebSocket? = null
    /** 连续解码不全的帧数，用于触发整帧重同步 */
    private var badFrames = 0
    /** 画面帧因背压被丢弃的累计数（脏块协议由服务端补发，丢帧只会短暂缺块，不会永久残留）。 */
    @Volatile private var droppedFrames = 0
    private val inputPump = RemoteInputPump(scope, minIntervalMs = 12L, maxEntries = 128) { sendTextFrame(it) }

    private fun sendTextFrame(text: String): Boolean =
        e2eSocket?.sendText(text) ?: socket?.send(text) ?: false

    fun connect() {
        if (closed.get()) return
        val e2e = e2eSession
        val relPath = e2e?.wsRelativePath(wsUrl)
        if (e2e != null && relPath != null) {
            val hostHdr = headers["Host"] ?: headers["host"]
            val extra = LinkedHashMap<String, String>(headers)
            extra["Accept"] = "application/octet-stream"
            val bridge = E2eWebSocket(
                client = client,
                e2eSession = e2e,
                targetPathAndQuery = relPath,
                hostHeader = hostHdr,
                extraHeaders = extra,
                listener = object : E2eWebSocket.Listener {
                    override fun onOpen(response: Response) {
                        onState(true)
                    }
                    override fun onBinary(bytes: ByteArray) {
                        if (closed.get()) return
                        // 有界阻塞：读线程最多等 2s。无上限 runBlocking 会让一条虚拟屏通道
                        // 把整个共享 E2EE 会话的读线程拖住（跨通道序号越窗即坏会话）。
                        val pushed = runCatching {
                            kotlinx.coroutines.runBlocking {
                                kotlinx.coroutines.withTimeoutOrNull(2_000L) { frames.send(bytes) } != null
                            }
                        }.getOrDefault(false)
                        if (!pushed) { droppedFrames += 1; noteDropped() }
                    }
                    override fun onClosed(code: Int, reason: String) {
                        onState(false)
                        if (!closed.get() && code != 1000) {
                            onError("ws closed ($code): $reason")
                        }
                    }
                    override fun onFailure(error: Throwable, response: Response?) {
                        onState(false)
                        onError(error.message ?: "ws failure")
                    }
                },
            )
            e2eSocket = bridge
            socket = bridge.connect()
            return
        }

        val req = Request.Builder().url(wsUrl)
        headers.forEach { (k, v) -> req.header(k, v) }
        req.header("Accept", "application/octet-stream")
        socket = client.newWebSocket(req.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onState(true)
            }
            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (closed.get()) return
                // 队列满就在读线程上阻塞：背压交给 TCP，服务端 pending 账本会自动合并补发脏块，
                // 绝不能在这里丢帧（丢一个增量帧 = 画面永久残留那块旧内容，即拖影）。
                val pushed = runCatching {
                    kotlinx.coroutines.runBlocking {
                        kotlinx.coroutines.withTimeoutOrNull(2_000L) { frames.send(bytes.toByteArray()) } != null
                    }
                }.getOrDefault(false)
                if (!pushed) { droppedFrames += 1; noteDropped() }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                // 文本通道的 meta/ping 忽略
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                onState(false)
                if (!closed.get() && code != 1000) {
                    onError("ws closing ($code): $reason")
                }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onState(false)
                if (!closed.get() && code != 1000) {
                    onError("ws closed ($code): $reason")
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onState(false)
                onError(t.message ?: "ws failure")
            }
        })
    }

    /** 覆盖式单飞输入：move 只保留最新终点，离散事件排队；同一时刻在途仅 1 条。 */
    fun sendRaw(jsonString: String, overwriteMove: Boolean) {
        inputPump.enqueue(jsonString, coalesce = overwriteMove)
    }

    private fun parseFrame(data: ByteArray) {
        if (data.size < 8) return
        val tag = String(data, 0, 4, Charsets.US_ASCII)
        if (tag == "DSHK") return
        if (tag != "DSH1") return
        val hlen = ByteBuffer.wrap(data, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (hlen <= 0 || 8 + hlen > data.size) return
        val header = try {
            json.decodeFromString(Dsh1.Header.serializer(), String(data, 8, hlen, Charsets.UTF_8))
        } catch (_: Exception) { return }
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val tiles = ArrayList<Pair<Dsh1.TileMeta, Bitmap>>(header.tiles.size)
        var off = 8 + hlen
        for (meta in header.tiles) {
            if (meta.l <= 0 || off + meta.l > data.size) break
            val bmp = try {
                BitmapFactory.decodeByteArray(data, off, meta.l, opts)
            } catch (_: Exception) { null }
            off += meta.l
            if (bmp != null) tiles.add(meta to bmp)
        }
        if (tiles.size != header.tiles.size) {
            // 有 tile 没解出来（多半是瞬时内存压力）→ 这一帧绝不能只应用一半，
            // 否则那几块会永远停在旧内容上（拖影）。整帧丢弃 + 请服务端补一张整帧。
            badFrames++
            if (badFrames >= 3) {
                e2eSocket?.close(1011, "tile-decode-failed")
                socket?.close(1011, "tile-decode-failed")
            } else {
                sendTextFrame("""{"type":"keyframe"}""")
            }
            return
        }
        badFrames = 0
        onFrame(Dsh1.Frame(full = header.full, width = header.w, height = header.h, tiles = tiles))
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        inputPump.close()
        e2eSocket?.close(1000, "client-close")
        e2eSocket = null
        socket?.close(1000, "client-close")
        socket = null
        frames.close()
        pumpJob.cancel()
        scope.cancel()
    }
}
