package com.dsh.remote.net

import android.content.Context
import android.util.Log
import com.dsh.remote.quayremote.QuayRemoteModels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 端真实 WebRTC P2P / TURN DataChannel 客户端（基于 `io.getstream:stream-webrtc-android`）。
 *
 * 与服务端 `/api/v1/turn/credentials`、`/api/v1/webrtc/signal` 以及 Node Host `modules/remote/src/webrtc-peer.mjs`
 * 完全对齐：
 * - ordered = true，DataChannel 标签固定 `"dsh"`，仅搬运不透明 E2EE 密文二进制帧；
 * - 支持 `ALL`（P2P 优先，失败自动回退 TURN）与 `RELAY`（强制 TURN 中继）；
 * - 任何获取凭证、信令协商或 ICE 超时都会清理资源并返回 `null`，由上层无缝回退 3 通道 WS Relay。
 */
internal class WebRtcTransportClient(
    private val context: Context,
    private val baseUrl: String,
    private val hostId: String,
    private val sessionCookie: String,
    private val httpClient: OkHttpClient = defaultHttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val closed = AtomicBoolean(false)

    @Volatile private var peerConnection: PeerConnection? = null
    @Volatile private var dataChannel: DataChannel? = null

    var onMessage: ((ByteArray) -> Unit)? = null
    var onClose: (() -> Unit)? = null

    data class ConnectedSession(
        val connectionId: String,
        val iceTransportPolicy: PeerConnection.IceTransportsType,
        val iceServerCount: Int,
        val client: WebRtcTransportClient,
    )

    /** 调用 `GET /api/v1/turn/credentials` 获取 coturn REST HMAC-SHA1 短期凭证。 */
    suspend fun fetchTurnCredentials(): QuayRemoteModels.TurnCredentialsResponse? = withContext(Dispatchers.IO) {
        val clean = baseUrl.trimEnd('/')
        val encodedHost = URLEncoder.encode(hostId, "UTF-8")
        val req = Request.Builder()
            .url("$clean/api/v1/turn/credentials?hostId=$encodedHost")
            .get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .also { if (sessionCookie.isNotBlank()) it.header("Cookie", "${QuayRemoteModels.SESSION_COOKIE_NAME}=$sessionCookie") }
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                json.decodeFromString<QuayRemoteModels.TurnCredentialsResponse>(body)
            }
        }.onFailure {
            Log.w(TAG, "fetchTurnCredentials failed: ${it.message}")
        }.getOrNull()
    }

    private suspend fun postSignal(payload: JsonObject): Boolean = withContext(Dispatchers.IO) {
        val clean = baseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$clean/api/v1/webrtc/signal")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .also { if (sessionCookie.isNotBlank()) it.header("Cookie", "${QuayRemoteModels.SESSION_COOKIE_NAME}=$sessionCookie") }
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private suspend fun pollSignals(connectionId: String): List<JsonObject> = withContext(Dispatchers.IO) {
        val clean = baseUrl.trimEnd('/')
        val encHost = URLEncoder.encode(hostId, "UTF-8")
        val encCid = URLEncoder.encode(connectionId, "UTF-8")
        val req = Request.Builder()
            .url("$clean/api/v1/webrtc/signal?hostId=$encHost&connectionId=$encCid")
            .get()
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .also { if (sessionCookie.isNotBlank()) it.header("Cookie", "${QuayRemoteModels.SESSION_COOKIE_NAME}=$sessionCookie") }
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val raw = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(raw).jsonObject
                obj["signals"]?.jsonArray?.mapNotNull { runCatching { it.jsonObject }.getOrNull() } ?: emptyList()
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 发起真实 WebRTC DataChannel 协商（P2P `ALL` 或强制 TURN `RELAY`）。
     * 超时或失败时自动清理并返回 null，不阻塞回退 Relay。
     */
    suspend fun connect(
        iceTransportPolicy: PeerConnection.IceTransportsType = PeerConnection.IceTransportsType.ALL,
        timeoutMs: Long = 10_000L,
    ): ConnectedSession? {
        val factory = ensureFactory(context) ?: return null
        val turnCreds = fetchTurnCredentials()
        val iceServers = buildIceServers(turnCreds)
        if (iceTransportPolicy == PeerConnection.IceTransportsType.RELAY && iceServers.none { it.username.isNotBlank() }) {
            Log.i(TAG, "TURN relay requested but no TURN credentials returned")
            return null
        }

        val connectionId = "c-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val openDeferred = CompletableDeferred<Boolean>()

        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            this.iceTransportsType = iceTransportPolicy
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = factory.createPeerConnection(
            rtcConfig,
            object : PeerConnection.Observer {
                override fun onIceCandidate(candidate: IceCandidate) {
                    val msg = buildJsonObject {
                        put("type", "ice")
                        put("hostId", hostId)
                        put("connectionId", connectionId)
                        put("targetRole", "host")
                        put(
                            "candidate",
                            buildJsonObject {
                                put("candidate", candidate.sdp)
                                put("sdpMid", candidate.sdpMid ?: "0")
                                put("sdpMLineIndex", candidate.sdpMLineIndex)
                            },
                        )
                    }
                    // fire-and-forget via background pool
                    defaultHttpClient.dispatcher.executorService.execute {
                        runCatching {
                            val req = Request.Builder()
                                .url("${baseUrl.trimEnd('/')}/api/v1/webrtc/signal")
                                .post(msg.toString().toRequestBody(jsonMediaType))
                                .header("Content-Type", "application/json")
                                .also {
                                    if (sessionCookie.isNotBlank()) {
                                        it.header("Cookie", "${QuayRemoteModels.SESSION_COOKIE_NAME}=$sessionCookie")
                                    }
                                }
                                .build()
                            httpClient.newCall(req).execute().close()
                        }
                    }
                }

                override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
                    if (newState == PeerConnection.IceConnectionState.FAILED ||
                        newState == PeerConnection.IceConnectionState.CLOSED
                    ) {
                        if (!openDeferred.isCompleted) openDeferred.complete(false)
                        close()
                    }
                }

                override fun onSignalingChange(s: PeerConnection.SignalingState) {}
                override fun onIceConnectionReceivingChange(b: Boolean) {}
                override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {}
                override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
                override fun onAddStream(s: org.webrtc.MediaStream) {}
                override fun onRemoveStream(s: org.webrtc.MediaStream) {}
                override fun onDataChannel(dc: DataChannel) {}
                override fun onRenegotiationNeeded() {}
            },
        ) ?: return null

        peerConnection = pc
        val dcInit = DataChannel.Init().apply { ordered = true }
        val dc = pc.createDataChannel(DATA_CHANNEL_LABEL, dcInit)
        dataChannel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                when (dc.state()) {
                    DataChannel.State.OPEN -> if (!openDeferred.isCompleted) openDeferred.complete(true)
                    DataChannel.State.CLOSED -> {
                        if (!openDeferred.isCompleted) openDeferred.complete(false)
                        close()
                    }
                    else -> Unit
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                onMessage?.invoke(bytes)
            }
        })

        val offer = createOffer(pc) ?: run { close(); return null }
        val setLocalOk = setLocalDescription(pc, offer)
        if (!setLocalOk) {
            close()
            return null
        }
        val posted = postSignal(
            buildJsonObject {
                put("type", "offer")
                put("hostId", hostId)
                put("connectionId", connectionId)
                put("targetRole", "host")
                put("sdp", offer.description)
            },
        )
        if (!posted) {
            close()
            return null
        }

        val ok = withTimeoutOrNull(timeoutMs) {
            var answerApplied = false
            while (!openDeferred.isCompleted && !closed.get()) {
                val signals = pollSignals(connectionId)
                for (sig in signals) {
                    when (sig["type"]?.jsonPrimitive?.content) {
                        "answer" -> {
                            val sdp = sig["sdp"]?.jsonPrimitive?.content.orEmpty()
                            if (!answerApplied && sdp.isNotBlank()) {
                                answerApplied = setRemoteDescription(
                                    pc,
                                    SessionDescription(SessionDescription.Type.ANSWER, sdp),
                                )
                            }
                        }
                        "ice" -> {
                            val cand = sig["candidate"] as? JsonObject ?: continue
                            val sdp = cand["candidate"]?.jsonPrimitive?.content.orEmpty()
                            val mid = cand["sdpMid"]?.jsonPrimitive?.content ?: "0"
                            val idx = cand["sdpMLineIndex"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                            if (sdp.isNotBlank()) pc.addIceCandidate(IceCandidate(mid, idx, sdp))
                        }
                        "close" -> {
                            openDeferred.complete(false)
                            break
                        }
                    }
                }
                if (!openDeferred.isCompleted) delay(250L)
            }
            if (openDeferred.isCompleted) openDeferred.await() else false
        } ?: false

        return if (ok && dc.state() == DataChannel.State.OPEN) {
            Log.i(TAG, "WebRTC DataChannel OPEN (policy=$iceTransportPolicy, cid=$connectionId)")
            ConnectedSession(connectionId, iceTransportPolicy, iceServers.size, this)
        } else {
            close()
            null
        }
    }

    fun send(payload: ByteArray): Boolean {
        val dc = dataChannel ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(payload), true))
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { dataChannel?.close() }
        runCatching { dataChannel?.dispose() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        dataChannel = null
        peerConnection = null
        onClose?.invoke()
    }

    private suspend fun createOffer(pc: PeerConnection): SessionDescription? {
        val def = CompletableDeferred<SessionDescription?>()
        pc.createOffer(
            object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) { def.complete(sdp) }
                override fun onSetSuccess() {}
                override fun onCreateFailure(err: String?) { def.complete(null) }
                override fun onSetFailure(err: String?) {}
            },
            MediaConstraints(),
        )
        return def.await()
    }

    private suspend fun setLocalDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val def = CompletableDeferred<Boolean>()
        pc.setLocalDescription(
            object : SdpObserver {
                override fun onCreateSuccess(s: SessionDescription) {}
                override fun onSetSuccess() { def.complete(true) }
                override fun onCreateFailure(err: String?) { def.complete(false) }
                override fun onSetFailure(err: String?) { def.complete(false) }
            },
            sdp,
        )
        return def.await()
    }

    private suspend fun setRemoteDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val def = CompletableDeferred<Boolean>()
        pc.setRemoteDescription(
            object : SdpObserver {
                override fun onCreateSuccess(s: SessionDescription) {}
                override fun onSetSuccess() { def.complete(true) }
                override fun onCreateFailure(err: String?) { def.complete(false) }
                override fun onSetFailure(err: String?) { def.complete(false) }
            },
            sdp,
        )
        return def.await()
    }

    companion object {
        private const val TAG = "QuayWebRtc"
        const val DATA_CHANNEL_LABEL = "dsh"

        private val defaultHttpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        @Volatile private var factoryRef: PeerConnectionFactory? = null
        private val factoryLock = Any()

        private fun ensureFactory(context: Context): PeerConnectionFactory? {
            factoryRef?.let { return it }
            synchronized(factoryLock) {
                factoryRef?.let { return it }
                return runCatching {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                            .setEnableInternalTracer(false)
                            .createInitializationOptions(),
                    )
                    PeerConnectionFactory.builder().createPeerConnectionFactory().also { factoryRef = it }
                }.onFailure {
                    Log.w(TAG, "PeerConnectionFactory init failed: ${it.message}")
                }.getOrNull()
            }
        }

        internal fun buildIceServers(turnResp: QuayRemoteModels.TurnCredentialsResponse?): List<PeerConnection.IceServer> {
            val out = mutableListOf<PeerConnection.IceServer>()
            turnResp?.iceServers?.forEach { cfg ->
                if (cfg.urls.isEmpty()) return@forEach
                val builder = PeerConnection.IceServer.builder(cfg.urls)
                if (cfg.username.isNotBlank() && cfg.credential.isNotBlank()) {
                    builder.setUsername(cfg.username).setPassword(cfg.credential)
                }
                out += builder.createIceServer()
            }
            if (out.isEmpty()) {
                out += PeerConnection.IceServer.builder("stun:161.33.207.91:3478").createIceServer()
            }
            return out
        }
    }
}
