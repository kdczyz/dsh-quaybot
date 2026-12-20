package com.dsh.remote.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * DSH `/api/remote.mux` 多路复用客户端（对齐 dsh-Go `DshMux` 线协议）。
 *
 * 帧（JSON 文本，每条 WS 消息一帧）：
 *   client→host  {"type":"open","streamId":"<uuid>","endpoint":"…","payload":{"args":{…}}}
 *                {"type":"item","streamId":..,"value":..}      上行 item
 *                {"type":"end","streamId":..}                  上行半关
 *                {"type":"cancel","streamId":..}
 *   host→client  {"type":"item","streamId":..,"value":..}
 *                {"type":"end","streamId":..}
 *                {"type":"error","streamId":..,"error":{code,message,details}}
 *
 * 每个连接代际先 open `$events`（args={}），其第一个 item 必须是
 * {"type":"ready","clientId":..,"host":{"home":..}}——收到即代际建立。
 *
 * 断线恢复（退后台/网络切换核心）：collector 一旦收到 Closed/Failed 就结束，
 * connectOnce 立即返回 false 交给 reconnectLoop 重连；重连前调用
 * [beforeReconnect] 恢复 SSH 会话并刷新签名 cookie（旧 cookie 在网关重启后失效）。
 */
class DshMux(
    private val cookieProvider: () -> String?,
    /** 每次建连时读取当前 authority（网关重启后远端端口会变）。 */
    private val hostHeaderProvider: () -> String,
    private val localPort: Int,
    private val cookieJar: MemoryCookieJar,
    /** Remote Gateway 直连基址（可含挂载前缀）；SSH 隧道为 null。 */
    private val baseUrl: String? = null,
    /** 每次（重新）建连前调用：重连 SSH、刷新 cookie。返回 true 才继续建 WS。 */
    private val beforeReconnect: (suspend () -> Boolean)? = null,
    /** 局域网直连分片桥接（存在且可达时优先替代 SSH/单 WebSocket，避开 40KB TCP 断流）。 */
    private val lanBridgeProvider: (() -> LanBridgeEndpoint?)? = null,
    /** 仅对显式勾选自签证书的网关放松 TLS 校验（默认关闭）。 */
    private val allowInsecureTls: Boolean = false,
    /** 可选端到端加密会话：非空时 `/api/remote.mux` 经 `/__dsh/ws` 全程端到端加密。 */
    private val e2eSession: E2eSession? = null,
) {
    companion object {
        /** 链路恢复的硬性上限：超过即按失败处理，交给 reconnectLoop 退避重试。 */
        const val LINK_REFRESH_TIMEOUT_MS = 10_000L
        const val EVENTS = "\$events"
        val json = Json { ignoreUnknownKeys = true }
    }

    enum class State { IDLE, CONNECTING, READY, RECONNECTING, CLOSED }

    data class Generation(val number: Int, val clientId: String, val home: String)

    private val scopeErrorHandler = CoroutineExceptionHandler { _, e ->
        if (e !is CancellationException) {
            android.util.Log.e("DshMux", "uncaught coroutine error: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeErrorHandler)
    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _generation = MutableStateFlow<Generation?>(null)
    val generation: StateFlow<Generation?> = _generation

    private val _events = MutableSharedFlow<JsonObject>(extraBufferCapacity = 512)
    val events: SharedFlow<JsonObject> = _events

    private val _ready = MutableSharedFlow<Generation>(extraBufferCapacity = 8, replay = 1)
    val onReady: SharedFlow<Generation> = _ready

    /** 每次重连成功（第二个及之后的 READY 代际）都会发出；UI/LiveSession 据此 resync。 */
    private val _reconnected = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val onReconnected: SharedFlow<Unit> = _reconnected

    private var ws: GatewayWebSocket? = null
    private var lanWs: LanMuxSocket? = null
    @Volatile var lastRxAt: Long = 0L
        private set
    private fun activeSocketOpen(): Boolean = ws?.isOpen == true || lanWs?.isOpen == true
    private fun sendFrame(text: String): Boolean = ws?.send(text) ?: lanWs?.send(text) ?: false
    private fun closeActiveSocket() {
        runCatching { ws?.close() }
        runCatching { lanWs?.close() }
        ws = null
        lanWs = null
    }
    private var eventsStreamId: String? = null
    private var genCounter = 0
    private var connectJob: Job? = null
    @Volatile private var closed = false

    /** 逻辑流的 item 按流分发 */
    private val streamItems = ConcurrentHashMap<String, MutableSharedFlow<JsonObject>>()
    private val streamEnds = ConcurrentHashMap<String, CompletableDeferred<JsonObject?>>()

    /** 复用单一 OkHttpClient（共享连接池与 Dispatcher，避免每次重连泄漏线程池） */
    private val sharedWsClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .pingInterval(15, TimeUnit.SECONDS) // 更及时发现首跳半开断连，同时兼容弱网大帧传输
        .apply {
            if (allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    /**
     * `$events` 发射：缓冲满（UI 卡顿或短时间大量事件）时改为挂起发射。
     * 审批请求、标题/状态变更走同一条流，丢弃一次就可能让 UI 永远停在旧状态。
     */
    private fun emitEvent(value: JsonObject) {
        if (!_events.tryEmit(value)) {
            scope.launch { _events.emit(value) }
        }
    }

    /** 用于立即打断 reconnectLoop 退避睡眠的唤醒通道 */
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var attempt = 0
    @Volatile private var stopping = false
    @Volatile private var forceLinkRefresh = false

    fun start() {
        if (connectJob?.isActive == true) {
            wakeChannel.trySend(Unit)
            return
        }
        stopping = false
        connectJob = scope.launch { reconnectLoop() }
    }

    fun isHealthy(): Boolean = !closed && _state.value == State.READY && activeSocketOpen()

    /**
     * 温和确保连接：
     * - 已处于健康 READY：直接返回，不打断任何流；
     * - 正在 CONNECTING：保持当前握手，不腰斩正在建立的链路；
     * - 处于假 READY（ws 已关）或 RECONNECTING 退避睡眠中：清零退避并立即唤醒重连。
     */
    fun ensureConnected() {
        if (closed) return
        if (isHealthy()) return
        if (_state.value == State.READY && !activeSocketOpen()) {
            android.util.Log.i("DshMux", "false READY detected (socket closed while state=READY), forcing reconnect")
            forceReconnect()
            return
        }
        attempt = 0
        wakeChannel.trySend(Unit)
        if (connectJob?.isActive != true) start()
    }

    /** 前台回来/检测到死代际时主动打断当前等待并立刻重连。 */
    fun forceReconnect(refreshUnderlyingLink: Boolean = true) {
        if (closed) return
        android.util.Log.i("DshMux", "forceReconnect requested (state=${_state.value})")
        if (refreshUnderlyingLink) forceLinkRefresh = true
        closeActiveSocket()
        _state.value = State.RECONNECTING
        _generation.value = null
        attempt = 0
        abortPendingStreams("force reconnect")
        wakeChannel.trySend(Unit)
        if (connectJob?.isActive != true) start()
    }

    /**
     * HTTP 401 或其他路径已将 E2eSession 换绑到新 sid 时通知 DshMux：
     * 若当前 WS 仍挂在旧 sid 上（宿主机中继重启后旧会话已清空），立刻重连切到新 sid。
     */
    fun onE2eSessionRebound(newSid: String) {
        if (closed || newSid.isBlank()) return
        val curSid = ws?.e2eSid ?: return
        if (curSid != newSid) {
            android.util.Log.i("DshMux", "E2E session rebound ($curSid -> $newSid), reconnecting mux WS")
            forceReconnect(refreshUnderlyingLink = false)
        }
    }

    /**
     * 主动端到端探活：识别「表面 READY、底层已半开断流」的假连接。
     * E2EE 模式下发加密 control ping 等待宿主机回 pong；失败即自动触发 forceReconnect。
     */
    suspend fun verifyAlive(timeoutMs: Long = 4_000L): Boolean {
        if (closed) return false
        if (!isHealthy()) return false
        val activeWs = ws
        if (activeWs != null && e2eSession != null) {
            val ok = activeWs.probeAlive(timeoutMs)
            if (!ok) {
                forceReconnect(refreshUnderlyingLink = true)
            }
            return ok
        }
        return isHealthy()
    }

    /** 系统网络丢失时立即切离假 READY，让 UI 与上层流第一时间感知断连并停止无效等待。 */
    fun notifyNetworkLost() {
        if (closed) return
        android.util.Log.i("DshMux", "network lost (state=${_state.value})")
        if (_state.value == State.READY || activeSocketOpen()) {
            closeActiveSocket()
            _state.value = State.RECONNECTING
            _generation.value = null
            abortPendingStreams("network lost")
        }
    }

    /** 系统网络恢复或切换网卡（Wi-Fi ↔ 4G/5G）：立刻探活旧链路，假连接则秒级重连。 */
    fun notifyNetworkAvailable() {
        if (closed) return
        android.util.Log.i("DshMux", "network available/changed (state=${_state.value})")
        attempt = 0
        if (!isHealthy()) {
            forceLinkRefresh = true
            wakeChannel.trySend(Unit)
            if (connectJob?.isActive != true) start()
            return
        }
        // 网络切换后旧 TCP 连接往往已半开：立刻做一次短超时端到端探活，不通则强切重连
        scope.launch {
            val alive = verifyAlive(timeoutMs = 3_000L)
            if (!alive) {
                android.util.Log.i("DshMux", "socket stale after network change, reconnecting")
                forceReconnect(refreshUnderlyingLink = true)
            }
        }
    }

    /** 断线自动重连：活跃断线首跳极速重连（80ms），连续失败按指数退避（0.3s→0.8→1.5→3→6→10s），支持随时唤醒。 */
    private suspend fun reconnectLoop() {
        while (!closed && !stopping) {
            val ok = try { connectOnce() } catch (e: Exception) {
                android.util.Log.w("DshMux", "connect failed: ${e.message}")
                false
            }
            if (closed || stopping) break
            if (ok) {
                // 刚从一个健康代际断开：重置退避计数，极短间隔后立即重连，做到用户无感
                attempt = 0
                _state.value = State.RECONNECTING
                withTimeoutOrNull(80L) { wakeChannel.receive() }
                continue
            }
            val cap = listOf(300L, 800L, 1500L, 3000L, 6000L, 10000L)[minOf(attempt, 5)]
            attempt++
            _state.value = State.RECONNECTING
            val waitMs = cap + (0..200L).random()
            android.util.Log.i("DshMux", "reconnect in ${waitMs}ms (attempt $attempt)")
            withTimeoutOrNull(waitMs) { wakeChannel.receive() }
        }
    }

    private suspend fun connectOnce(): Boolean {
        if (closed) return false
        // 链路恢复：重连时（已建立过代际、多次握手失败或显式要求刷新底层链路）恢复 SSH + 刷新 cookie。
        // 首次连接的第 0 次尝试由 GatewayViewModel.connectAndChat 已完成 token 兑换，不重复兑换。
        val needRefresh = genCounter > 0 || attempt > 0 || forceLinkRefresh
        if (needRefresh) {
            forceLinkRefresh = false
            val hook = beforeReconnect
            if (hook != null) {
                // 关键：链路恢复（SSH 重连 + 重新兑换/重绑 E2EE）里含阻塞式 HTTP 握手。
                // 不设上限时，一次卡死会把整个顺序重连循环钉住 45s 以上，表现为「点重连没反应」。
                val startedAt = System.currentTimeMillis()
                val ok = try {
                    kotlinx.coroutines.withTimeoutOrNull(LINK_REFRESH_TIMEOUT_MS) { hook() } ?: false
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("DshMux", "beforeReconnect threw: ${e.javaClass.simpleName}: ${e.message}")
                    false
                }
                val cost = System.currentTimeMillis() - startedAt
                if (!ok) {
                    android.util.Log.w("DshMux", "beforeReconnect failed after ${cost}ms, retry later")
                    _state.value = State.RECONNECTING
                    return false
                }
                android.util.Log.i("DshMux", "beforeReconnect ok in ${cost}ms")
            }
        }
        _state.value = State.CONNECTING
        val lan = lanBridgeProvider?.invoke()
        val socket: GatewayWebSocket?
        val lanSocket: LanMuxSocket?
        val eventsFlow: SharedFlow<GatewayWebSocket.WsEvent>
        if (lan != null) {
            socket = null
            lanSocket = LanMuxSocket(lan, cookieProvider)
            ws = null
            lanWs = lanSocket
            eventsFlow = lanSocket.events
        } else {
            val base = baseUrl?.trimEnd('/')
            val wsBase = base
                ?.replaceFirst("https://", "wss://")
                ?.replaceFirst("http://", "ws://")
                ?: "ws://127.0.0.1:$localPort"
            val url = "$wsBase/api/remote.mux"
            val hostHeader = hostHeaderProvider()
            socket = GatewayWebSocket(sharedWsClient, url, hostHeader, e2eSession = e2eSession)
            lanSocket = null
            ws = socket
            lanWs = null
            eventsFlow = socket.events
        }
        val opened = CompletableDeferred<Boolean>()
        val eventsDone = CompletableDeferred<Generation?>()
        // collector 结束即代表链路断开（Closed/Failed/异常），用它打断等待而不是 join 永久挂起
        val collectorDone = CompletableDeferred<Unit>()

        // UNDISPATCHED 保证在 socket.connect() 同步触发 onFailure/onOpen 之前就完成 SharedFlow 订阅，
        // 避免首帧或瞬时失败事件丢失导致 connectOnce 白白卡满 15s 超时。
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // takeWhile：Closed/Failed 时返回 false 真正终止 collect，
                // 否则 SharedFlow.collect 会永久挂起，collectorDone 永不 complete，
                // connectOnce 卡在 await → reconnectLoop 停止 → 退后台后再也连不上。
                eventsFlow.takeWhile { ev ->
                    when (ev) {
                        is GatewayWebSocket.WsEvent.Opened -> {
                            lastRxAt = System.currentTimeMillis()
                            opened.complete(true)
                            val sid = UUID.randomUUID().toString()
                            eventsStreamId = sid
                            val open = buildJsonObject {
                                put("type", "open")
                                put("streamId", sid)
                                put("endpoint", EVENTS)
                                put("payload", buildJsonObject { put("args", buildJsonObject {}) })
                            }
                            if (lanSocket != null) lanSocket.send(open.toString()) else socket?.send(open.toString())
                            true
                        }
                        is GatewayWebSocket.WsEvent.Text -> {
                            lastRxAt = System.currentTimeMillis()
                            handleFrame(ev.text, eventsDone)
                            true
                        }
                        is GatewayWebSocket.WsEvent.Closed -> {
                            opened.complete(false)
                            eventsDone.complete(null)
                            false
                        }
                        is GatewayWebSocket.WsEvent.Failed -> {
                            opened.complete(false)
                            eventsDone.complete(null)
                            false
                        }
                    }
                }.collect { }
            } finally {
                collectorDone.complete(Unit)
            }
        }

        try {
            if (lanSocket != null) lanSocket.connect() else socket?.connect()
            // 任一条件先满足：打开成功 / 链路断开 / 15s 超时
            val didOpen = withTimeoutOrNull(15_000) {
                kotlinx.coroutines.selects.select<Boolean> {
                    opened.onAwait { it }
                    collectorDone.onAwait { false }
                }
            } ?: false
            if (!didOpen) {
                runCatching { lanSocket?.close() ?: socket?.close() }
                collector.cancel()
                _state.value = State.RECONNECTING
                return false
            }
            val gen = withTimeoutOrNull(15_000) {
                kotlinx.coroutines.selects.select<Generation?> {
                    eventsDone.onAwait { it }
                    collectorDone.onAwait { null }
                }
            }
            if (gen == null) {
                runCatching { lanSocket?.close() ?: socket?.close() }
                collector.cancel()
                _state.value = State.RECONNECTING
                return false
            }
            genCounter += 1
            val g = Generation(genCounter, gen.clientId, gen.home)
            _generation.value = g
            _state.value = State.READY
            android.util.Log.i("DshMux", "READY gen=$genCounter home=${g.home}")
            _ready.emit(g)
            if (genCounter > 1) _reconnected.emit(Unit)   // 重连成功信号
            // 保持长连：由底层 WS ping 与 E2EE 端到端心跳保活，链路断开（collector 完成）即返回交由 reconnectLoop 重连
            collectorDone.await()
            if (_state.value == State.READY) _state.value = State.RECONNECTING
            _generation.value = null
            // 旧代际的 pending 流全部收尾，否则上层 await 会挂到各自超时
            abortPendingStreams("generation ended")
            return true
        } catch (e: Exception) {
            runCatching { lanSocket?.close() ?: socket?.close() }
            collector.cancel()
            _state.value = State.RECONNECTING
            abortPendingStreams("connect failed: ${e.message}")
            return false
        } finally {
            runCatching { lanSocket?.close() ?: socket?.close() }
            collector.cancel()
        }
    }

    private fun handleFrame(text: String, eventsDone: CompletableDeferred<Generation?>) {
        val frame = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val type = frame["type"]?.jsonPrimitive?.content ?: return
        val streamId = frame["streamId"]?.jsonPrimitive?.content
        when (type) {
            "item" -> {
                val value = frame["value"] as? JsonObject ?: JsonObject(emptyMap())
                if (streamId == eventsStreamId) {
                    val t = value["type"]?.jsonPrimitive?.content
                    if (t == "ready") {
                        eventsDone.complete(
                            Generation(
                                genCounter + 1,
                                value["clientId"]?.jsonPrimitive?.content ?: "",
                                (value["host"] as? JsonObject)?.get("home")?.jsonPrimitive?.content ?: ""
                            )
                        )
                    } else {
                        emitEvent(value)
                    }
                } else {
                    streamItems[streamId]?.tryEmit(value)
                }
            }
            "end" -> {
                if (streamId == eventsStreamId) {
                    eventsDone.complete(null)
                } else {
                    streamEnds[streamId]?.complete(null)
                }
            }
            "error" -> {
                val err = frame["error"] as? JsonObject
                if (streamId == eventsStreamId) {
                    eventsDone.complete(null)
                } else {
                    streamEnds[streamId]?.complete(err)
                }
            }
        }
    }

    /** 双向/服务端逻辑流句柄：暴露 streamId 以便支持上行 item 写入与精准取消。 */
    data class StreamHandle(
        val streamId: String,
        val flow: SharedFlow<JsonObject>,
        val end: CompletableDeferred<JsonObject?>,
    )

    /** 打开一个逻辑流，返回 item 流与结束帧。若当前正处于闪断重连，自动唤醒并等待 READY 后无感发送。 */
    fun open(endpoint: String, args: JsonObject): Pair<SharedFlow<JsonObject>, CompletableDeferred<JsonObject?>> {
        val h = openStream(endpoint, args)
        return h.flow to h.end
    }

    /** 打开一个带 streamId 句柄的逻辑流（用于 `terminal/attach` 等需要上行写入或主动取消的流）。 */
    fun openStream(endpoint: String, args: JsonObject): StreamHandle {
        val streamId = UUID.randomUUID().toString()
        // replay = 64：防止局域网/本地回环下服务端首帧（如 session/follow snapshot）在调用方
        // flow.collect 挂起前就已经到达并被 tryEmit 丢弃，彻底根治“偶发收不到 snapshot 卡在加载会话”。
        val flow = MutableSharedFlow<JsonObject>(
            replay = 64,
            extraBufferCapacity = 4096,
            onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
        )
        streamItems[streamId] = flow
        val end = CompletableDeferred<JsonObject?>()
        streamEnds[streamId] = end
        val openFrame = buildJsonObject {
            put("type", "open")
            put("streamId", streamId)
            put("endpoint", endpoint)
            put("payload", buildJsonObject { put("args", args) })
        }.toString()
        scope.launch {
            suspend fun waitUntilHealthy(timeoutMs: Long): Boolean {
                if (isHealthy()) return true
                ensureConnected()
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline && !closed) {
                    if (isHealthy()) return true
                    kotlinx.coroutines.delay(50)
                }
                return isHealthy()
            }

            if (!waitUntilHealthy(12_000) || closed) {
                android.util.Log.w("DshMux", "open($endpoint) skipped: state=${_state.value} closed=$closed")
                runCatching {
                    end.complete(buildJsonObject {
                        put("type", "error")
                        put("code", "mux/not-ready")
                        put("message", "mux not ready: ${_state.value}")
                    })
                }
                return@launch
            }
            // send 返回 false = socket 已死。这里不再在同一代际上「重新登记 + 重发」：
            // abortPendingStreams 会先 complete 掉这个 end，重发出去的帧又会在新代际建立一条
            // 没人等待的流（双重打开 + 资源泄漏）。直接把失败交给上层重试，由下一次 open 落到新代际。
            if (!sendFrame(openFrame)) {
                android.util.Log.i("DshMux", "open($endpoint) send on stale socket, abort & reconnect")
                runCatching {
                    end.complete(buildJsonObject {
                        put("type", "error")
                        put("code", "mux/send-failed")
                        put("message", "websocket closed before open frame")
                    })
                }
                forceReconnect()
            }
        }
        // 清理：流结束后移除登记
        scope.launch {
            end.await()
            streamItems.remove(streamId)
            streamEnds.remove(streamId)
        }
        return StreamHandle(streamId, flow, end)
    }

    /** 向已打开的双向流发送上行 item 帧（对齐 DSH `pumpUplink`: `{type:"item", streamId, value}`）。 */
    fun sendItem(streamId: String, value: JsonElement): Boolean {
        val f = buildJsonObject {
            put("type", "item")
            put("streamId", streamId)
            put("value", value)
        }
        return sendFrame(f.toString())
    }

    fun cancelStream(streamId: String) {
        val f = buildJsonObject {
            put("type", "cancel")
            put("streamId", streamId)
        }
        sendFrame(f.toString())
    }

    /**
     * 代际失效时把该代所有登记的流一次性收尾。
     *
     * 背景（实测卡住根因）：WS 断开后 Host 不会再发 end/error，旧代际里
     * `streamEnds[streamId]` 永远不 complete。上层 `open(...)` 拿到 end 后
     * `end.await()` 会挂到自己的超时（follow 是 20s），于是 openSession 三次重试
     * 全部 `snap=false`，表现为「卡在加载会话」。
     *
     * 这里在每次 `connectOnce` 收尾/失败时把上一代的 pending 流全部 complete，
     * 让调用方立刻感知到「这一代的流已死」，而不是干等超时。
     */
    private fun abortPendingStreams(reason: String) {
        if (streamEnds.isEmpty() && streamItems.isEmpty()) return
        android.util.Log.i("DshMux", "abort pending streams: ${streamEnds.size} (${reason})")
        val err = buildJsonObject {
            put("type", "error")
            put("code", "mux/stream-aborted")
            put("message", reason)
        }
        for ((id, d) in streamEnds) runCatching { d.complete(err) }
        streamEnds.clear()
        streamItems.clear()
    }

    /** 上行半关（end）。 */
    fun endStream(streamId: String) {
        val f = buildJsonObject { put("type", "end"); put("streamId", streamId) }
        sendFrame(f.toString())
    }

    fun close() {
        closed = true
        stopping = true
        abortPendingStreams("mux closed")
        connectJob?.cancel()
        closeActiveSocket()
        _state.value = State.CLOSED
        scope.cancel()
    }
}
