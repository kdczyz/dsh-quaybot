package com.dsh.remote.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder
import com.dsh.remote.ui.screens.chat.DeviceSystemStats
import com.dsh.remote.ui.screens.chat.parseGatewaySystemStats

/**
 * 通过 E2EE 网关访问 acdRemote 内置的 host-screen 服务。
 *
 * 路由与 dsh-quay-bot 完全一致：
 *   GET  /botmode/api/host-screen/state
 *   PUT  /botmode/api/host-screen/config
 *   POST /botmode/api/host-screen/takeover
 *   POST /botmode/api/host-screen/release
 *   WS   /botmode/api/host-screen/ws
 *
 * Codex / Antigravity 的 QuayRemote 网关连接、以及绑定到 acdRemote 的 Hermes
 * 连接都可复用同一个 [RemoteGatewaySessionProvider] 承载屏幕流。
 */
internal class RemoteGatewayHostScreen(
    private val provider: RemoteGatewaySessionProvider,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchHostScreenState(): Result<BotModeModels.HostScreenInfo> = runCatching {
        val res = provider.requestJson("GET", "$PREFIX/state", readTimeoutMs = 8_000L)
        parseStateResponse(res)
    }

    suspend fun setHostScreenEnabled(enabled: Boolean): Result<BotModeModels.HostScreenInfo> = runCatching {
        val body = buildJsonObject { put("enabled", enabled) }.toString()
        val res = provider.requestJson("PUT", "$PREFIX/config", jsonBody = body, readTimeoutMs = 10_000L)
        parseStateResponse(res)
    }

    suspend fun takeoverHostScreen(
        clientId: String,
        label: String,
        force: Boolean = false,
    ): Result<BotModeModels.HostScreenInfo> = runCatching {
        val body = buildJsonObject {
            put("clientId", clientId)
            put("label", label)
            put("force", force)
        }.toString()
        val res = provider.requestJson("POST", "$PREFIX/takeover", jsonBody = body, readTimeoutMs = 8_000L)
        if (res.code == 409) {
            val root = runCatching { json.parseToJsonElement(res.bodyText).jsonObject }.getOrNull()
            val holder = root?.get("holder") as? JsonObject
            val holderLabel = holder?.get("label")?.jsonPrimitive?.contentOrNull ?: "其他端"
            throw BotModeClient.ScreenStatusException(409, "当前由「$holderLabel」接管中")
        }
        parseStateResponse(res)
    }

    suspend fun releaseHostScreen(clientId: String): Result<BotModeModels.HostScreenInfo> = runCatching {
        val body = buildJsonObject { put("clientId", clientId) }.toString()
        val res = provider.requestJson("POST", "$PREFIX/release", jsonBody = body, readTimeoutMs = 8_000L)
        parseStateResponse(res)
    }

    suspend fun openHostScreenWs(
        clientId: String,
        label: String,
        onStateChange: (HostScreenStreamState) -> Unit,
    ): HostScreenWsStream {
        val conn = provider.connect()
        val qId = URLEncoder.encode(clientId, "UTF-8")
        val qLbl = URLEncoder.encode(label, "UTF-8")
        val wsUrl = "${conn.baseUrl.trimEnd('/')}$PREFIX/ws?clientId=$qId&label=$qLbl"
        val stream = HostScreenWsStream(
            client = conn.wsClient,
            wsUrl = wsUrl,
            headers = emptyMap(),
            clientId = clientId,
            onStateChange = onStateChange,
            e2eSession = conn.e2eSession,
        )
        stream.connect()
        return stream
    }

    /** 经同一 E2EE 会话读取 acdRemote 宿主机的 CPU / 内存 / 磁盘 / 开机时长，用于「主机信息」卡片。 */
    suspend fun fetchHostSystemStats(diskPath: String? = null): Result<DeviceSystemStats> = runCatching {
        val query = diskPath?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { "?disk_path=${URLEncoder.encode(it, "UTF-8")}" }
            .orEmpty()
        val res = provider.requestJson("GET", "/__agent/system$query", readTimeoutMs = 12_000L)
        if (res.code !in 200..299) {
            val bodyObj = runCatching { json.parseToJsonElement(res.bodyText).jsonObject }.getOrNull()
            val msg = bodyObj?.get("error")?.jsonPrimitive?.contentOrNull
                ?: bodyObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: "HTTP ${res.code}"
            throw IllegalStateException(msg)
        }
        parseGatewaySystemStats(res.bodyText).getOrThrow()
    }

    fun close() {
        runCatching { provider.close() }
    }

    private fun parseStateResponse(res: RemoteGatewaySessionProvider.HttpResult): BotModeModels.HostScreenInfo {
        val bodyObj = runCatching { json.parseToJsonElement(res.bodyText).jsonObject }.getOrNull()
        if (res.code !in 200..299) {
            val msg = bodyObj?.get("error")?.jsonPrimitive?.contentOrNull
                ?: bodyObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: "HTTP ${res.code}"
            throw IllegalStateException(msg)
        }
        val root = bodyObj ?: throw IllegalStateException("主屏幕状态响应格式无效")
        val stateObj = (root["state"] as? JsonObject) ?: root
        return parseHostScreenInfoJson(stateObj)
    }

    private companion object {
        const val PREFIX = "/botmode/api/host-screen"
    }
}

/**
 * 与 dsh-quay-bot `/botmode/api/host-screen/state` 的返回结构保持一致。
 * 独立抽出供 DSH BotModeClient 与 QuayRemote 网关屏幕后端共用。
 */
internal fun parseHostScreenInfoJson(hs: JsonObject): BotModeModels.HostScreenInfo {
    val holder = hs["holder"] as? JsonObject
    val stream = hs["stream"] as? JsonObject
    return BotModeModels.HostScreenInfo(
        enabled = hs["enabled"]?.jsonPrimitive?.booleanOrNull == true,
        available = hs["available"]?.jsonPrimitive?.booleanOrNull == true,
        running = hs["running"]?.jsonPrimitive?.booleanOrNull == true,
        platform = hs["platform"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        viewers = hs["viewers"]?.jsonPrimitive?.intOrNull ?: 0,
        holderClientId = holder?.get("clientId")?.jsonPrimitive?.contentOrNull.orEmpty(),
        holderLabel = holder?.get("label")?.jsonPrimitive?.contentOrNull.orEmpty(),
        activeCodec = stream?.get("activeCodec")?.jsonPrimitive?.contentOrNull.orEmpty(),
        hw = stream?.get("hw")?.jsonPrimitive?.booleanOrNull == true,
        width = stream?.get("width")?.jsonPrimitive?.intOrNull ?: 0,
        height = stream?.get("height")?.jsonPrimitive?.intOrNull ?: 0,
        fps = stream?.get("fps")?.jsonPrimitive?.intOrNull ?: 30,
    )
}
