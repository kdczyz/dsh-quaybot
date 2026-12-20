package com.dsh.remote.gateway

import android.graphics.Bitmap
import android.view.Surface
import com.dsh.remote.net.E2eSession
import com.dsh.remote.net.E2eWebSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 低频主屏流状态（高频光标坐标与统计信息已拆分到独立 StateFlow，避免触发全量 Compose 重组）。 */
data class HostScreenStreamState(
    val connected: Boolean = false,
    val activeProfile: String = "",
    val codecName: String = "",
    val backend: String = "",
    val isHardware: Boolean = false,
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 30,
    val takenOver: Boolean = false,
    val holderLabel: String = "",
    val conflictHolderLabel: String? = null,
    val fallbackLabel: String = "",
    val errorMessage: String? = null,
)

/** 高频光标位置（仅在 Canvas draw 阶段读取，不触发 Compose 重组）。 */
data class HostScreenCursorPos(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val visible: Boolean = true,
)

/** 光标形状位图与热点。 */
data class HostScreenCursorShape(
    val bitmap: Bitmap? = null,
    val hotspotX: Int = 0,
    val hotspotY: Int = 0,
)

/**
 * 物理主屏幕 WebSocket 双向流客户端：
 * - 解析 `DSHV` 二进制协议（兼容 v1 与 v2 recoveryPoint/seq 扩展）；
 * - 将视频负载直接送入异步 [HostScreenDecoder]（MediaCodec -> TextureView Surface）；
 * - E2EE 模式下携带 `X-DSH-Lane: media` 与 `z: "none"`（兼容旧网关/插件）；
 * - 使用 [CodecCapabilityProbe] + [CodecFallbackController] 严格执行 `h265_hw → h264_hw → h264_sw`；
 * - 独立拆分光标位置/形状与统计 `StateFlow`，消除光标引发的 Compose 重组卡顿。
 */
internal class HostScreenWsStream(
    private val client: OkHttpClient,
    private val wsUrl: String,
    private val headers: Map<String, String>,
    private val clientId: String,
    private val onStateChange: (HostScreenStreamState) -> Unit,
    private val e2eSession: E2eSession? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val closed = AtomicBoolean(false)
    @Volatile private var disconnected = false
    @Volatile private var streamPaused = false
    private val cursorCache = ConcurrentHashMap<Long, CursorShapeEntry>()

    private data class CursorShapeEntry(
        val bitmap: Bitmap,
        val hx: Int,
        val hy: Int,
    )

    @Volatile private var state = HostScreenStreamState()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var e2eSocket: E2eWebSocket? = null
    private val inputPump = RemoteInputPump(scope, minIntervalMs = 12L, maxEntries = 128) { sendControlJson(it) }
    @Volatile private var droppedFrames = 0L
    @Volatile private var probeSummary: CodecCapabilityProbe.ProbeSummary = CodecCapabilityProbe.probe()
    private val fallbackController = sharedFallbackController

    private val _cursorPos = MutableStateFlow(HostScreenCursorPos())
    val cursorPosFlow: StateFlow<HostScreenCursorPos> = _cursorPos

    private val _cursorShape = MutableStateFlow(HostScreenCursorShape())
    val cursorShapeFlow: StateFlow<HostScreenCursorShape> = _cursorShape

    private val _stats = MutableStateFlow(HostScreenStats())
    val statsFlow: StateFlow<HostScreenStats> = _stats

    companion object {
        /** 跨重连共享的降级冷却控制器，避免坏解码器每次重连都反复黑屏踩坑。 */
        private val sharedFallbackController = CodecFallbackController()
    }

    private val decoder = HostScreenDecoder(
        onDecodeFailure = { profile, codecName, kind, reason ->
            handleDecodeFailure(profile, codecName, kind, reason)
        },
        onNeedKeyframe = { lastGoodSeq ->
            sendRecoveryRequest(lastGoodSeq)
        },
        onStatsUpdate = { s ->
            val label = fallbackController.fallbackLabel(
                activeProfile = state.activeProfile,
                hadH265Hw = probeSummary.hasH265Hw,
                hadH264Hw = probeSummary.hasH264Hw,
            )
            _stats.value = s.copy(fallbackLabel = label)
            if (s.rxFps > 0 && !s.awaitingRecovery && state.activeProfile.isNotEmpty()) {
                fallbackController.recordStableFrame(state.activeProfile)
            }
        },
    )

    // 解码已改为异步不阻塞，适度扩大接收队列避免微突发误触发丢帧与关键帧风暴。
    private val frames = kotlinx.coroutines.channels.Channel<ByteArray>(capacity = 16)
    private val pumpJob = scope.launch {
        for (bytes in frames) {
            parsePacket(bytes)
        }
    }

    private fun handleDecodeFailure(
        profile: String,
        codecName: String,
        kind: CodecFallbackController.FailureKind,
        reason: String,
    ) {
        val deviceProfiles = probeSummary.defaultProfiles()
        when (val decision = fallbackController.recordFailure(profile, kind, reason, deviceProfiles)) {
            is CodecFallbackController.Decision.Ignore -> Unit
            is CodecFallbackController.Decision.RecoverOnly -> {
                sendRecoveryRequest(-1L)
            }
            is CodecFallbackController.Decision.ThrottleFpsOrRes -> {
                sendControlJson(
                    buildJsonObject {
                        put("type", "throttle")
                        put("reason", "slow_decode")
                        put("detail", reason)
                    }.toString(),
                )
            }
            is CodecFallbackController.Decision.Fallback -> {
                val nextLabel = decision.nextProfile?.let {
                    fallbackController.fallbackLabel(it, probeSummary.hasH265Hw, probeSummary.hasH264Hw)
                } ?: state.fallbackLabel
                updateState {
                    copy(
                        fallbackLabel = nextLabel,
                        errorMessage = if (decision.nextProfile != null) "解码切换中 → $nextLabel" else "解码异常 ($reason)",
                    )
                }
                sendControlJson(
                    buildJsonObject {
                        put("type", "decode_error")
                        put("codec", decision.failedProfile)
                        put("codecName", codecName)
                        put("reasonCode", decision.reasonCode)
                        put("unsupported", decision.unsupported)
                        decision.nextProfile?.let { put("preferredFallback", it) }
                        put("message", reason)
                    }.toString(),
                )
            }
        }
    }

    private fun sendRecoveryRequest(lastGoodSeq: Long) {
        if (lastGoodSeq >= 0L) {
            sendControlJson("""{"type":"recover","lastGoodSeq":$lastGoodSeq}""")
        } else {
            sendControlJson("""{"type":"request_keyframe"}""")
        }
    }

    private fun updateState(transform: HostScreenStreamState.() -> HostScreenStreamState) {
        val prev = state
        val next = prev.transform()
        if (next == prev) return
        state = next
        onStateChange(next)
    }

    fun isUsable(): Boolean = !closed.get() && !disconnected

    fun attachSurface(surface: Surface?) {
        decoder.attachSurface(surface)
    }

    fun detachSurface(surface: Surface) {
        decoder.detachSurface(surface)
    }

    fun setStreamPaused(paused: Boolean) {
        if (streamPaused == paused) return
        streamPaused = paused
        if (!closed.get() && !disconnected) {
            sendControlJson("""{"type":"stream_pause","paused":$paused}""")
        }
    }

    fun connect() {
        if (closed.get()) return
        fallbackController.onNewSession()
        val e2e = e2eSession
        val relPath = e2e?.wsRelativePath(wsUrl)
        if (e2e != null && relPath != null) {
            val hostHdr = headers["Host"] ?: headers["host"]
            val extra = LinkedHashMap(headers)
            extra["Accept"] = "application/octet-stream"
            val bridge = E2eWebSocket(
                client = client,
                e2eSession = e2e,
                targetPathAndQuery = relPath,
                hostHeader = hostHdr,
                extraHeaders = extra,
                listener = object : E2eWebSocket.Listener {
                    override fun onOpen(response: Response) {
                        onWsOpen()
                    }
                    override fun onBinary(bytes: ByteArray) {
                        if (!closed.get()) offerFrame(bytes)
                    }
                    override fun onClosed(code: Int, reason: String) {
                        disconnected = true
                        updateState { copy(connected = false) }
                    }
                    override fun onFailure(error: Throwable, response: Response?) {
                        disconnected = true
                        updateState { copy(connected = false, errorMessage = error.message ?: "主屏流连接中断") }
                    }
                },
                // 路由提示 + 视频流关闭多余 gzip（旧插件与旧中继完全向后兼容）。
                lane = "media",
                compress = false,
            )
            e2eSocket = bridge
            socket = bridge.connect()
            return
        }

        val req = Request.Builder().url(wsUrl)
        headers.forEach { (k, v) -> req.header(k, v) }
        req.header("Accept", "application/octet-stream")
        req.header("X-DSH-Lane", "media")
        socket = client.newWebSocket(req.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onWsOpen()
            }
            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (!closed.get()) offerFrame(bytes.toByteArray())
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                disconnected = true
                updateState { copy(connected = false) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                disconnected = true
                updateState { copy(connected = false, errorMessage = t.message ?: "主屏流连接中断") }
            }
        })
    }

    private fun onWsOpen() {
        updateState { copy(connected = true, errorMessage = null) }
        probeSummary = CodecCapabilityProbe.probe()
        val deviceProfiles = probeSummary.defaultProfiles()
        val negotiated = fallbackController.availableProfiles(deviceProfiles)
        val preferred = fallbackController.preferredProfile(deviceProfiles)
        val hello = buildJsonObject {
            put("type", "hello")
            put("codecs", buildJsonArray { negotiated.forEach { add(JsonPrimitive(it)) } })
            put("preferredProfile", preferred)
            put("hwDecode", buildJsonObject {
                put("h265", probeSummary.hasH265Hw)
                put("h264", probeSummary.hasH264Hw)
            })
            put("decoder", buildJsonObject {
                put("maxW", probeSummary.maxWidth)
                put("maxH", probeSummary.maxHeight)
                put("maxFps", probeSummary.maxFps)
                put("lowLatency", probeSummary.supportsLowLatency)
            })
            put("legacyFallback", true)
        }.toString()
        sendControlJson(hello)
        if (streamPaused) {
            sendControlJson("""{"type":"stream_pause","paused":true}""")
        }
    }

    private fun sendControlJson(text: String): Boolean =
        e2eSocket?.sendText(text) ?: socket?.send(text) ?: false

    /**
     * 视频帧背压（修复 B1）：
     * 队列满时绝不静默丢帧继续送后续 P 帧；立即通知 [HostScreenDecoder.markExternalDrop]
     * 进入严格等关键帧/恢复点状态并限频请求恢复。
     */
    private fun offerFrame(bytes: ByteArray) {
        if (frames.trySend(bytes).isSuccess) return
        droppedFrames += 1
        decoder.markExternalDrop()
    }

    fun requestTakeover(force: Boolean = false) {
        sendControlJson(
            buildJsonObject {
                put("type", "takeover")
                put("label", android.os.Build.MODEL ?: "Android")
                put("force", force)
            }.toString(),
        )
    }

    fun releaseTakeover() {
        // 通过输入泵串行发送 release，确保队列中尚未发出的 mouseup/click 一定先到达服务端。
        inputPump.enqueue("""{"type":"release"}""", coalesce = false)
    }

    fun dismissConflict() {
        updateState { copy(conflictHolderLabel = null) }
    }

    fun sendInput(input: JsonObject, overwriteMove: Boolean = false) {
        val wrapped = buildJsonObject {
            put("type", "input")
            input.forEach { (k, v) -> if (k != "type") put(k, v) }
        }.toString()
        inputPump.enqueue(wrapped, coalesce = overwriteMove)
    }

    private fun parsePacket(data: ByteArray) {
        if (data.size < 16) return
        if (data[0] != 0x44.toByte() || data[1] != 0x53.toByte() ||
            data[2] != 0x48.toByte() || data[3] != 0x56.toByte()
        ) return

        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val ver = data[4].toInt() and 0xff
        val msgType = data[5].toInt() and 0xff
        val payloadLen = bb.getInt(12)
        if (payloadLen < 0 || 16 + payloadLen > data.size) return

        when (msgType) {
            0x01 -> { // VIDEO_FRAME
                if (payloadLen <= 8) return
                if (state.errorMessage != null) updateState { copy(errorMessage = null) }
                val frameFlags = data[17].toInt() and 0xff
                val isKey = (frameFlags and 1) != 0
                val isRecoveryPoint = (frameFlags and 0x08) != 0
                val hasRoi = ver >= 2 && (frameFlags and 0x10) != 0
                val (seq, ptsMs, payloadOffset) = if (ver >= 2 && payloadLen > 24) {
                    val fSeq = bb.getInt(20).toLong() and 0xffffffffL
                    val sendTs = bb.getInt(32).toLong() and 0xffffffffL
                    val extraRoi = if (hasRoi && payloadLen > 40) 16 else 0
                    Triple(fSeq, sendTs, 40 + extraRoi)
                } else {
                    val pts = bb.getInt(20).toLong() and 0xffffffffL
                    Triple(-1L, pts, 24)
                }
                if (payloadOffset >= 16 + payloadLen) return
                val payload = data.copyOfRange(payloadOffset, 16 + payloadLen)
                decoder.submitFrame(
                    data = payload,
                    ptsMs = ptsMs,
                    isKeyframe = isKey,
                    isRecoveryPoint = isRecoveryPoint,
                    seq = seq,
                    hasSequenceCheck = ver >= 2 && seq >= 0L,
                )
            }
            0x02 -> { // CURSOR_SHAPE
                if (payloadLen < 20) return
                val cid = bb.getLong(16)
                val w = bb.getShort(24).toInt() and 0xffff
                val h = bb.getShort(26).toInt() and 0xffff
                val hx = bb.getShort(28).toInt()
                val hy = bb.getShort(30).toInt()
                val rgbaLen = w * h * 4
                if (w > 0 && h > 0 && 36 + rgbaLen <= 16 + payloadLen) {
                    val pixels = IntArray(w * h)
                    var off = 36
                    for (i in pixels.indices) {
                        val r = data[off].toInt() and 0xff
                        val g = data[off + 1].toInt() and 0xff
                        val b = data[off + 2].toInt() and 0xff
                        val a = data[off + 3].toInt() and 0xff
                        pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        off += 4
                    }
                    val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                    val entry = CursorShapeEntry(bmp, hx, hy)
                    cursorCache[cid] = entry
                    _cursorShape.value = HostScreenCursorShape(entry.bitmap, entry.hx, entry.hy)
                }
            }
            0x03 -> { // CURSOR_POS（只更新 StateFlow，不触发 Compose 重组）
                if (payloadLen < 13) return
                val nx = bb.getFloat(16).coerceIn(0f, 1f)
                val ny = bb.getFloat(20).coerceIn(0f, 1f)
                val vis = data[28].toInt() != 0
                _cursorPos.value = HostScreenCursorPos(nx, ny, vis)
            }
            0x10 -> { // CTRL_JSON
                val text = String(data, 16, payloadLen, Charsets.UTF_8)
                val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                val type = obj["type"]?.jsonPrimitive?.content.orEmpty()
                when (type) {
                    "hello_ack" -> {
                        val w = obj["width"]?.jsonPrimitive?.intOrNull ?: state.width
                        val h = obj["height"]?.jsonPrimitive?.intOrNull ?: state.height
                        val fps = obj["fps"]?.jsonPrimitive?.intOrNull ?: state.fps
                        val backend = obj["backend"]?.jsonPrimitive?.content.orEmpty()
                        updateState {
                            copy(
                                width = w,
                                height = h,
                                fps = fps,
                                backend = backend.ifBlank { state.backend },
                                errorMessage = null,
                            )
                        }
                    }
                    "codec_switch" -> {
                        val profile = obj["profile"]?.jsonPrimitive?.content.orEmpty()
                        val codecName = obj["codec"]?.jsonPrimitive?.content.orEmpty()
                        val hw = obj["hw"]?.jsonPrimitive?.booleanOrNull ?: false
                        val w = obj["width"]?.jsonPrimitive?.intOrNull ?: state.width
                        val h = obj["height"]?.jsonPrimitive?.intOrNull ?: state.height
                        val fps = obj["fps"]?.jsonPrimitive?.intOrNull ?: state.fps
                        android.util.Log.i("HostScreen", "codec_switch profile=$profile codec=$codecName hw=$hw ${w}x$h@$fps")
                        val label = fallbackController.fallbackLabel(
                            activeProfile = profile.ifEmpty { codecName },
                            hadH265Hw = probeSummary.hasH265Hw,
                            hadH264Hw = probeSummary.hasH264Hw,
                        )
                        decoder.configure(profile, codecName, w, h, fps)
                        updateState {
                            copy(
                                activeProfile = profile,
                                codecName = codecName,
                                isHardware = hw,
                                width = w,
                                height = h,
                                fps = fps,
                                fallbackLabel = label,
                                errorMessage = null,
                            )
                        }
                    }
                    "takeover_state" -> {
                        val holderObj = obj["holder"] as? JsonObject
                        val holderId = holderObj?.get("clientId")?.jsonPrimitive?.content.orEmpty()
                        val holderLbl = holderObj?.get("label")?.jsonPrimitive?.content.orEmpty()
                        val mine = holderId.isNotEmpty() && holderId == clientId
                        updateState {
                            copy(
                                takenOver = mine,
                                holderLabel = holderLbl,
                                conflictHolderLabel = if (mine) null else conflictHolderLabel,
                            )
                        }
                    }
                    "takeover_denied" -> {
                        val holderObj = obj["holder"] as? JsonObject
                        val holderLbl = holderObj?.get("label")?.jsonPrimitive?.content ?: "其他端"
                        updateState { copy(conflictHolderLabel = holderLbl) }
                    }
                    "takeover_required" -> {
                        updateState { copy(takenOver = false, errorMessage = "请先点击「接管」获取控制权") }
                    }
                    "capture_error" -> {
                        val msg = obj["message"]?.jsonPrimitive?.content.orEmpty()
                        if (msg.isNotBlank()) {
                            updateState { copy(errorMessage = msg) }
                        }
                    }
                }
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        inputPump.close()
        decoder.release()
        e2eSocket?.close(1000, "client-close")
        e2eSocket = null
        socket?.close(1000, "client-close")
        socket = null
        frames.close()
        pumpJob.cancel()
        scope.cancel()
    }
}
