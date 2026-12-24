package com.dsh.remote.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.UUID

/**
 * Unary Typert Remote 调用（对齐 dsh-Go `DshHttpCarrier`/`DshRpc`）。
 *
 * POST /api/<endpoint>  application/json
 *   {"type":"client-request","rpcId":"<uuid>","method":"<endpoint>","payload":{"args":{…}}}
 * 200 {"type":"server-response","rpcId":"<uuid>","result":{"ok":true,"value":…}}
 *   或 {"result":{"ok":false,"error":{code,message,details}}}
 *
 * 业务/网关错误也是 HTTP 200；只有 401（cookie）/403（fence）用状态码。
 *
 * 除了 Typert 端点，还承载 `webServer` 的普通路由（如 dsh-host-open-in-app 的
 * `/open-in-app/apps`、`/open-in-app/open`）——它们同样要求签名 cookie 与 Host fence。
 */
class DshRpc(
    private val cookieProvider: () -> String?,
    /** 每次请求时读取当前 authority（网关重启后远端端口会变）。 */
    private val hostHeaderProvider: () -> String,
    private val localPort: Int,
    private val cookieJar: MemoryCookieJar,
    /** Remote Gateway 直连基址（含可能的子路径）；SSH 隧道模式为 null。 */
    private val baseUrl: String? = null,
    /**
     * 链路自愈钩子：当 RPC 遇到网络断开（IOException）或凭证/端口失效（HTTP 401/403）时，
     * 自动触发底层链路恢复（SSH 重连 + 刷新 Cookie + 更新 Host 头）并透明重试一次。
     */
    private val onRecoverLink: (suspend () -> Boolean)? = null,
    /** 局域网直连分片桥接（存在且可达时优先替代 SSH 转发执行 RPC）。 */
    private val lanBridgeProvider: (() -> LanBridgeEndpoint?)? = null,
    /** 仅对显式勾选自签证书的网关放松 TLS 校验（默认关闭）。 */
    private val allowInsecureTls: Boolean = false,
    /** 可选端到端加密会话：非空时自动拦截全部业务 HTTP 请求走 `/__dsh/e2e` 密文通道。 */
    val e2eSession: E2eSession? = null,
) {
    class RpcError(
        val code: String,
        /** 未加前缀的原始 Host 报错信息。 */
        val detail: String,
        val details: JsonObject = JsonObject(emptyMap()),
    ) : Exception("$code: $detail")

    class ProtocolException(message: String) : Exception(message)

    private val rawBaseClient = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 32
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .apply {
            if (allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
        }
        .build()

    private val client = rawBaseClient.newBuilder()
        .apply {
            if (e2eSession != null) {
                addInterceptor(E2eHttpInterceptor(e2eSession, hostHeaderProvider))
            }
        }
        .build()

    /**
     * 专用于大文件下载的独立 OkHttpClient（独立 Dispatcher 与 ConnectionPool），
     * 防止下载流占满交互式 RPC 的 HTTP/2 连接或 maxRequestsPerHost 并发槽位。
     */
    private val bulkClient = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        })
        .connectionPool(okhttp3.ConnectionPool(4, 2, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(0L, TimeUnit.MILLISECONDS)
        .apply {
            if (allowInsecureTls) {
                val tm = TlsSupport.trustAllManager()
                sslSocketFactory(TlsSupport.trustAllContext(tm).socketFactory, tm)
                hostnameVerifier(TlsSupport.acceptAllHostnames())
            }
            if (e2eSession != null) {
                addInterceptor(E2eHttpInterceptor(e2eSession, hostHeaderProvider))
            }
        }
        .build()
    private val lanClient = OkHttpClient.Builder()
        .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    private fun httpUrl(path: String): String {
        val base = baseUrl?.trimEnd('/')
        return if (base.isNullOrBlank()) "http://127.0.0.1:$localPort$path" else "$base$path"
    }

    /** 把同源 http 路径换成 ws 路径（隧道模式=127.0.0.1:localPort，直连模式=baseUrl）。 */
    fun wsUrl(path: String): String {
        val http = httpUrl(path)
        return if (http.startsWith("https://")) "wss://" + http.removePrefix("https://")
               else if (http.startsWith("http://")) "ws://" + http.removePrefix("http://")
               else http
    }

    /** 供虚拟屏 WS 使用的 client：带 signed cookie / Host fence，长读超时、禁总超时（不挂 HTTP E2E 拦截器，WS 走 E2eWebSocket）。 */
    fun newStreamWsClient(): okhttp3.OkHttpClient = rawBaseClient.newBuilder()
        .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(35, java.util.concurrent.TimeUnit.SECONDS)
        .pingInterval(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 给 WS Request 附加 DSH 鉴权头（Host fence + signed cookie）。 */
    fun Request.Builder.wsAuth(): Request.Builder = this.auth()

    /** 虚拟屏 WS 需显式携带的头：Host fence + signed cookie（本 client 未挂 cookieJar，须手动带）。 */
    fun wsHeaders(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val h = hostHeaderProvider()
        if (h.isNotBlank()) out["Host"] = h
        cookieProvider()?.let { if (it.isNotBlank()) out["Cookie"] = it }
        return out
    }

    /** DSH 的 Host fence 要求 Host 头与签发 cookie 的 authority 一致。 */
    private fun Request.Builder.auth(): Request.Builder = this
        .apply {
            val h = hostHeaderProvider()
            if (h.isNotBlank()) header("Host", h)
        }
        .apply { cookieProvider()?.let { header("Cookie", it) } }

    /** 原样返回 result.value，供返回 boolean / array 的端点使用。
     *  timeoutMs 同时作用于 OkHttp callTimeout、readTimeout 与 writeTimeout，
     *  避免插件安装等长耗时 RPC 被默认 35s readTimeout 提前掐断。
     *  遇到隧道闪断或 401/403 时，若 [retryOnTransportError] 为 true 则自动调用 [onRecoverLink] 无感恢复并重试一次。 */
    suspend fun callRaw(
        endpoint: String,
        args: JsonObject,
        timeoutMs: Long = 30_000,
        retryOnTransportError: Boolean = true,
    ): JsonElement = withContext(Dispatchers.IO) {
        val effectiveTimeout = timeoutMs.coerceAtLeast(1_000L)
        val callClient = client.newBuilder()
            .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .build()
        val rpcId = UUID.randomUUID().toString()
        val bodyStr = buildJsonObject {
            put("type", "client-request")
            put("rpcId", rpcId)
            put("method", endpoint)
            put("payload", buildJsonObject { put("args", args) })
        }.toString()

        suspend fun attempt(allowRetry: Boolean): JsonElement {
            val lan = lanBridgeProvider?.invoke()
            if (lan != null) {
                val lanBody = buildString {
                    append("{\"targetPort\":")
                    append(lan.targetPort)
                    append(",\"path\":")
                    append(org.json.JSONObject.quote("/api/$endpoint"))
                    append(",\"cookie\":")
                    append(org.json.JSONObject.quote(cookieProvider().orEmpty()))
                    append(",\"body\":")
                    append(org.json.JSONObject.quote(bodyStr))
                    append('}')
                }
                val lanReq = Request.Builder()
                    .url("${lan.baseUrl}/rpc")
                    .header("Authorization", "Bearer ${lan.token}")
                    .header("Connection", "close")
                    .post(lanBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                val lanCallClient = lanClient.newBuilder()
                    .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .build()
                val (code, text) = try {
                    lanCallClient.newCall(lanReq).execute().use { r ->
                        val raw = r.body?.string() ?: ""
                        if (!r.isSuccessful) {
                            r.code to raw
                        } else {
                            val obj = json.parseToJsonElement(raw).jsonObject
                            val st = obj["status"]?.jsonPrimitive?.content?.toIntOrNull() ?: 502
                            val z = obj["z"]?.jsonPrimitive?.content
                            val decoded = if (z != null) {
                                val comp = android.util.Base64.decode(z, android.util.Base64.DEFAULT)
                                val inf = java.util.zip.Inflater()
                                inf.setInput(comp)
                                val out = java.io.ByteArrayOutputStream(comp.size * 4)
                                val buf = ByteArray(4096)
                                try {
                                    while (!inf.finished()) {
                                        val n = inf.inflate(buf)
                                        if (n == 0 && inf.needsInput()) break
                                        if (n > 0) out.write(buf, 0, n)
                                    }
                                } finally { inf.end() }
                                out.toString("UTF-8")
                            } else {
                                obj["body"]?.jsonPrimitive?.content ?: ""
                            }
                            st to decoded
                        }
                    }
                } catch (e: java.io.IOException) {
                    if (allowRetry && retryOnTransportError && onRecoverLink != null && onRecoverLink.invoke()) {
                        return attempt(allowRetry = false)
                    }
                    throw ProtocolException("RPC /api/$endpoint 连接失败/超时: ${e.message}")
                }
                val isAuthErr = code == 401 || code == 403
                val isGatewayErr = code == 502 || code == 504
                if ((isAuthErr || (isGatewayErr && retryOnTransportError)) &&
                    allowRetry && onRecoverLink != null && onRecoverLink.invoke()
                ) {
                    return attempt(allowRetry = false)
                }
                if (code != 200) throw ProtocolException("HTTP $code from /api/$endpoint: ${text.take(200)}")
                val root = json.parseToJsonElement(text).jsonObject
                when (val t = root["type"]?.jsonPrimitive?.content) {
                    // 当前网关（含 LAN Bridge 透传）统一返回 server-response，
                    // 结构为 {"type":"server-response","rpcId":…,"result":{"ok":…,"value":…}}，
                    // 与下方直连分支保持一致。
                    "server-response" -> {
                        val result = root["result"] as? JsonObject
                            ?: throw ProtocolException("server-response without result")
                        val ok = result["ok"]?.jsonPrimitive?.content == "true"
                        if (ok) {
                            return result["value"] ?: JsonNull
                        } else {
                            val err = result["error"] as? JsonObject
                            throw RpcError(
                                err?.get("code")?.jsonPrimitive?.content ?: "unknown",
                                err?.get("message")?.jsonPrimitive?.content ?: "unknown error",
                                err?.get("details") as? JsonObject ?: JsonObject(emptyMap()),
                            )
                        }
                    }
                    // 旧版网关帧格式兼容
                    "rpc-result" -> return root["payload"]?.jsonObject?.get("result") ?: JsonNull
                    "rpc-error" -> {
                        val err = root["payload"]?.jsonObject?.get("error")?.jsonObject
                        throw RpcError(
                            err?.get("code")?.jsonPrimitive?.content ?: "RPC_ERROR",
                            err?.get("message")?.jsonPrimitive?.content ?: "rpc error",
                            err?.get("details")?.jsonObject ?: JsonObject(emptyMap()),
                        )
                    }
                    else -> throw ProtocolException("unexpected rpc frame type: $t")
                }
            }
            val req = Request.Builder()
                .url(httpUrl("/api/$endpoint"))
                .auth()
                .post(bodyStr.toRequestBody("application/json".toMediaType()))
                .build()
            val resp = try {
                callClient.newCall(req).execute()
            } catch (e: java.io.IOException) {
                if (allowRetry && retryOnTransportError && onRecoverLink != null && onRecoverLink.invoke()) {
                    return attempt(allowRetry = false)
                }
                throw ProtocolException("RPC /api/$endpoint 连接失败/超时: ${e.message}")
            }
            return resp.use { r ->
                val text = r.body?.string() ?: ""
                val isAuthErr = r.code == 401 || r.code == 403
                val isGatewayErr = r.code == 502 || r.code == 504
                if ((isAuthErr || (isGatewayErr && retryOnTransportError)) &&
                    allowRetry && onRecoverLink != null
                ) {
                    r.close()
                    if (onRecoverLink.invoke()) {
                        return@use attempt(allowRetry = false)
                    }
                }
                if (r.code != 200) throw ProtocolException("HTTP ${r.code} from /api/$endpoint: ${text.take(200)}")
                val decoded = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: throw ProtocolException("invalid server-response envelope")
                if (decoded["type"]?.jsonPrimitive?.content != "server-response")
                    throw ProtocolException("invalid server-response envelope")
                val result = decoded["result"] as? JsonObject
                    ?: throw ProtocolException("server-response without result")
                val ok = result["ok"]?.jsonPrimitive?.content == "true"
                if (ok) {
                    result["value"] ?: JsonNull
                } else {
                    val err = result["error"] as? JsonObject
                    throw RpcError(
                        err?.get("code")?.jsonPrimitive?.content ?: "unknown",
                        err?.get("message")?.jsonPrimitive?.content ?: "unknown error",
                        err?.get("details") as? JsonObject ?: JsonObject(emptyMap()),
                    )
                }
            }
        }

        attempt(allowRetry = true)
    }

    /** 兼容既有调用：端点返回对象时取 value，其余返回空对象。 */
    suspend fun call(
        endpoint: String,
        args: JsonObject,
        timeoutMs: Long = 30_000,
        retryOnTransportError: Boolean = true,
    ): JsonObject = callRaw(endpoint, args, timeoutMs, retryOnTransportError) as? JsonObject ?: JsonObject(emptyMap())

    /**
     * 二进制附件型 Typert Remote 调用（如 `workspaceFiles/readBytes`）。
     * 对齐 DSH `dsh-client-connection` `parseBinaryResponse`：
     * - 成功时 Host 返回 `multipart/form-data`，包含 `metadata` JSON part 与 `attachments[].part` 二进制字节流；
     * - 失败或纯 JSON 响应时自动解析 `server-response` 错误并抛出 [RpcError]。
     * @return Pair(result.value 对象, partName -> 原始二进制字节)
     * @param onProgress 响应体接收进度回调 (已接收字节, 声明总长；未知为 0)，供下载百分比使用
     */
    suspend fun callBinary(
        endpoint: String,
        args: JsonObject,
        timeoutMs: Long = 30_000,
        retryOnTransportError: Boolean = true,
        onProgress: (suspend (received: Long, total: Long) -> Unit)? = null,
    ): Pair<JsonObject, Map<String, ByteArray>> = withContext(Dispatchers.IO) {
        val effectiveTimeout = timeoutMs.coerceAtLeast(1_000L)
        val callClient = client.newBuilder()
            .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .build()
        val rpcId = UUID.randomUUID().toString()
        val bodyStr = buildJsonObject {
            put("type", "client-request")
            put("rpcId", rpcId)
            put("method", endpoint)
            put("payload", buildJsonObject { put("args", args) })
        }.toString()

        suspend fun attempt(allowRetry: Boolean): Pair<JsonObject, Map<String, ByteArray>> {
            val req = Request.Builder()
                .url(httpUrl("/api/$endpoint"))
                .auth()
                .post(bodyStr.toRequestBody("application/json".toMediaType()))
                .build()
            val resp = try {
                callClient.newCall(req).execute()
            } catch (e: java.io.IOException) {
                if (allowRetry && retryOnTransportError && onRecoverLink != null && onRecoverLink.invoke()) {
                    return attempt(allowRetry = false)
                }
                throw ProtocolException("RPC /api/$endpoint 连接失败/超时: ${e.message}")
            }
            return resp.use { r ->
                val isAuthErr = r.code == 401 || r.code == 403
                val isGatewayErr = r.code == 502 || r.code == 504
                if ((isAuthErr || (isGatewayErr && retryOnTransportError)) &&
                    allowRetry && onRecoverLink != null
                ) {
                    r.close()
                    if (onRecoverLink.invoke()) {
                        return@use attempt(allowRetry = false)
                    }
                }
                val contentType = r.header("Content-Type").orEmpty()
                val rawBytes = readBodyWithProgress(r, onProgress)
                if (r.code != 200) {
                    val preview = String(rawBytes, Charsets.UTF_8).take(200)
                    throw ProtocolException("HTTP ${r.code} from /api/$endpoint: $preview")
                }
                if (contentType.substringBefore(';').trim().equals("multipart/form-data", ignoreCase = true)) {
                    val boundary = extractMultipartBoundary(contentType)
                        ?: throw ProtocolException("multipart response missing boundary")
                    val parts = parseMultipartFormData(rawBytes, boundary)
                    val metaBytes = parts["metadata"]
                        ?: throw ProtocolException("binary response missing metadata part")
                    val envelope = runCatching {
                        json.parseToJsonElement(String(metaBytes, Charsets.UTF_8)).jsonObject
                    }.getOrNull() ?: throw ProtocolException("invalid binary response metadata")
                    val result = envelope["result"] as? JsonObject
                        ?: throw ProtocolException("binary server-response without result")
                    val ok = result["ok"]?.jsonPrimitive?.content == "true"
                    if (!ok) {
                        val err = result["error"] as? JsonObject
                        throw RpcError(
                            err?.get("code")?.jsonPrimitive?.content ?: "unknown",
                            err?.get("message")?.jsonPrimitive?.content ?: "unknown error",
                            err?.get("details") as? JsonObject ?: JsonObject(emptyMap()),
                        )
                    }
                    val valueObj = result["value"] as? JsonObject ?: JsonObject(emptyMap())
                    val attachments = LinkedHashMap<String, ByteArray>()
                    val attList = envelope["attachments"] as? JsonArray
                    if (attList != null) {
                        for (el in attList) {
                            val ao = el as? JsonObject ?: continue
                            val partName = ao["part"]?.jsonPrimitive?.content ?: continue
                            val bin = parts[partName] ?: continue
                            attachments[partName] = bin
                        }
                    } else {
                        for ((k, v) in parts) {
                            if (k != "metadata") attachments[k] = v
                        }
                    }
                    valueObj to attachments
                } else {
                    val text = String(rawBytes, Charsets.UTF_8)
                    val decoded = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                        ?: throw ProtocolException("invalid server-response envelope")
                    val result = decoded["result"] as? JsonObject
                        ?: throw ProtocolException("server-response without result")
                    val ok = result["ok"]?.jsonPrimitive?.content == "true"
                    if (ok) {
                        (result["value"] as? JsonObject ?: JsonObject(emptyMap())) to emptyMap()
                    } else {
                        val err = result["error"] as? JsonObject
                        throw RpcError(
                            err?.get("code")?.jsonPrimitive?.content ?: "unknown",
                            err?.get("message")?.jsonPrimitive?.content ?: "unknown error",
                            err?.get("details") as? JsonObject ?: JsonObject(emptyMap()),
                        )
                    }
                }
            }
        }

        attempt(allowRetry = true)
    }

    /** 下载外部 HTTP(S) 图片字节（不携带 DSH 网关 Cookie，带大小上限防 OOM）。 */
    suspend fun fetchExternalBytes(
        url: String,
        timeoutMs: Long = 20_000,
        maxBytes: Int = 12 * 1024 * 1024,
    ): ByteArray = withContext(Dispatchers.IO) {
        val extClient = client.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
        val req = Request.Builder().url(url).get().build()
        extClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ProtocolException("HTTP ${r.code} fetching image")
            val body = r.body ?: throw ProtocolException("empty image body")
            val contentLen = body.contentLength()
            if (contentLen > maxBytes) throw ProtocolException("图片过大（超过 ${maxBytes / 1024 / 1024}MB）")
            body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) throw ProtocolException("图片过大（超过 ${maxBytes / 1024 / 1024}MB）")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }
    }

    /**
     * 把响应体读成字节，并按 `Content-Length` 汇报接收进度。
     *
     * `workspaceFiles/readBytes` 这类二进制 RPC 是一次请求拿全量，没有分段回调；
     * 但响应体的 Content-Length 是可信的，因此边读边报就能给出真实百分比
     * （收到的字节 / 声明总长），不再是「下载中…」转圈到底。
     */
    private suspend fun readBodyWithProgress(
        resp: okhttp3.Response,
        onProgress: (suspend (received: Long, total: Long) -> Unit)?,
    ): ByteArray {
        val body = resp.body ?: return ByteArray(0)
        if (onProgress == null) return body.bytes()
        // E2EE 拦截器重建响应体时 contentLength 为 -1，优先从原始响应头取真实总长
        val declaredTotal = parseTotalBytes(resp.header("Content-Length"), resp.header("Content-Range"))
            .takeIf { it > 0L }
            ?: body.contentLength().takeIf { it > 0L }
            ?: 0L
        if (declaredTotal > Int.MAX_VALUE) throw ProtocolException("响应体过大（${declaredTotal} 字节）")
        val out = java.io.ByteArrayOutputStream(
            if (declaredTotal > 0L) declaredTotal.toInt() else 32 * 1024,
        )
        val stream = body.byteStream()
        val buf = ByteArray(64 * 1024)
        var received = 0L
        var lastEmitAt = 0L
        while (true) {
            val n = try {
                stream.read(buf)
            } catch (e: java.io.IOException) {
                if (received > 0L) break else throw e
            }
            if (n <= 0) break
            out.write(buf, 0, n)
            received += n
            val now = System.currentTimeMillis()
            if (now - lastEmitAt >= 120L) {
                lastEmitAt = now
                onProgress(received, declaredTotal)
            }
        }
        // 收尾：总长未知时用实收字节补齐，让 UI 能落到 100%
        onProgress(received, if (declaredTotal > 0L) declaredTotal else received)
        return out.toByteArray()
    }

    private fun extractMultipartBoundary(contentType: String): String? {
        val match = Regex("boundary=(\"([^\"]+)\"|([^;\\s]+))", RegexOption.IGNORE_CASE).find(contentType)
        return match?.groups?.get(2)?.value ?: match?.groups?.get(3)?.value
    }

    /** 字节级 multipart/form-data 解析器，保证二进制图片数据逐字节原样无损。 */
    private fun parseMultipartFormData(data: ByteArray, boundary: String): Map<String, ByteArray> {
        val delim = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val out = LinkedHashMap<String, ByteArray>()
        var pos = indexOfBytes(data, delim, 0)
        if (pos < 0) return out
        while (pos >= 0) {
            var partStart = pos + delim.size
            // 结束标记 "--"
            if (partStart + 1 < data.size && data[partStart] == '-'.code.toByte() && data[partStart + 1] == '-'.code.toByte()) {
                break
            }
            // 跳过边界后的 CRLF 或 LF
            if (partStart + 1 < data.size && data[partStart] == '\r'.code.toByte() && data[partStart + 1] == '\n'.code.toByte()) {
                partStart += 2
            } else if (partStart < data.size && data[partStart] == '\n'.code.toByte()) {
                partStart += 1
            }
            val nextDelim = indexOfBytes(data, delim, partStart)
            if (nextDelim < 0) break
            // 去掉下一个边界前的 CRLF 或 LF
            var partEnd = nextDelim
            if (partEnd >= partStart + 2 && data[partEnd - 2] == '\r'.code.toByte() && data[partEnd - 1] == '\n'.code.toByte()) {
                partEnd -= 2
            } else if (partEnd >= partStart + 1 && data[partEnd - 1] == '\n'.code.toByte()) {
                partEnd -= 1
            }
            // 切分 header 与 body
            val crlfSep = indexOfBytes(data, byteArrayOf(13, 10, 13, 10), partStart, partEnd)
            val lfSep = if (crlfSep < 0) indexOfBytes(data, byteArrayOf(10, 10), partStart, partEnd) else -1
            val (headerEnd, bodyStart) = when {
                crlfSep >= 0 -> crlfSep to (crlfSep + 4)
                lfSep >= 0 -> lfSep to (lfSep + 2)
                else -> -1 to -1
            }
            if (headerEnd >= partStart && bodyStart in partStart..partEnd) {
                val headers = String(data, partStart, headerEnd - partStart, Charsets.UTF_8)
                val nameMatch = Regex("name=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(headers)
                val partName = nameMatch?.groupValues?.get(1)
                if (!partName.isNullOrBlank()) {
                    out[partName] = data.copyOfRange(bodyStart, partEnd)
                }
            }
            pos = nextDelim
        }
        return out
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, from: Int, to: Int = haystack.size): Int {
        if (needle.isEmpty() || from < 0 || to > haystack.size || to - from < needle.size) return -1
        val limit = to - needle.size
        val first = needle[0]
        var i = from
        while (i <= limit) {
            if (haystack[i] == first) {
                var matched = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            i++
        }
        return -1
    }

    data class HttpResult(
        val code: Int,
        val bodyBytes: ByteArray,
        val contentType: String = "",
        val headers: Map<String, String> = emptyMap(),
    ) {
        fun bodyString(): String = bodyBytes.toString(Charsets.UTF_8)
        fun header(name: String): String? = headers[name.lowercase()]
        val isSuccessful: Boolean get() = code in 200..299
    }

    private fun inflateBytes(compressed: ByteArray): ByteArray {
        val inf = java.util.zip.Inflater()
        inf.setInput(compressed)
        val out = java.io.ByteArrayOutputStream(compressed.size * 4)
        val buf = ByteArray(4096)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && inf.needsInput()) break
                if (n > 0) out.write(buf, 0, n)
            }
        } finally {
            inf.end()
        }
        return out.toByteArray()
    }

    /**
     * 通用 DSH webServer HTTP 调用（支持 GET / POST / DELETE 及二进制响应、LAN Bridge 透传与自动链路恢复）。
     * 用于 `/botmode/api/...`、`/open-in-app/...` 等挂载在 DSH 网关同源下的 HTTP 端点。
     */
    suspend fun httpCall(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        accept: String = "*/*",
        timeoutMs: Long = 25_000,
        retryOnTransportError: Boolean = true,
    ): HttpResult = withContext(Dispatchers.IO) {
        val upperMethod = method.uppercase()
        val effectiveTimeout = timeoutMs.coerceAtLeast(2_000L)
        val callClient = client.newBuilder()
            .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .build()

        suspend fun attempt(allowRetry: Boolean): HttpResult {
            val lan = lanBridgeProvider?.invoke()
            if (lan != null) {
                val lanBody = buildJsonObject {
                    put("targetPort", lan.targetPort)
                    put("path", path)
                    put("method", upperMethod)
                    put("cookie", cookieProvider().orEmpty())
                    put("binary", true)
                    val hdrsObj = buildJsonObject {
                        put("Accept", accept)
                        if (contentType != null) put("Content-Type", contentType)
                        extraHeaders.forEach { (k, v) -> put(k, v) }
                    }
                    put("headers", hdrsObj)
                    if (body != null) {
                        put("bodyB64", android.util.Base64.encodeToString(body, android.util.Base64.NO_WRAP))
                    }
                }.toString()
                val lanReq = Request.Builder()
                    .url("${lan.baseUrl}/rpc")
                    .header("Authorization", "Bearer ${lan.token}")
                    .header("Connection", "close")
                    .post(lanBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                val lanCallClient = lanClient.newBuilder()
                    .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
                    .build()
                val res = try {
                    lanCallClient.newCall(lanReq).execute().use { r ->
                        val raw = r.body?.string() ?: ""
                        if (!r.isSuccessful) {
                            HttpResult(r.code, raw.toByteArray(Charsets.UTF_8))
                        } else {
                            val obj = json.parseToJsonElement(raw).jsonObject
                            val st = obj["status"]?.jsonPrimitive?.content?.toIntOrNull() ?: 502
                            val hdrs = (obj["headers"] as? JsonObject)?.entries?.associate { (k, v) ->
                                k.lowercase() to (runCatching { v.jsonPrimitive.content }.getOrNull() ?: "")
                            }.orEmpty()
                            val bytes = when {
                                obj["zb64"] != null -> inflateBytes(
                                    android.util.Base64.decode(obj["zb64"]!!.jsonPrimitive.content, android.util.Base64.DEFAULT),
                                )
                                obj["b64"] != null -> android.util.Base64.decode(
                                    obj["b64"]!!.jsonPrimitive.content,
                                    android.util.Base64.DEFAULT,
                                )
                                obj["z"] != null -> inflateBytes(
                                    android.util.Base64.decode(obj["z"]!!.jsonPrimitive.content, android.util.Base64.DEFAULT),
                                )
                                else -> (obj["body"]?.jsonPrimitive?.content ?: "").toByteArray(Charsets.UTF_8)
                            }
                            HttpResult(
                                code = st,
                                bodyBytes = bytes,
                                contentType = hdrs["content-type"].orEmpty(),
                                headers = hdrs,
                            )
                        }
                    }
                } catch (e: java.io.IOException) {
                    if (allowRetry && retryOnTransportError && onRecoverLink != null && onRecoverLink.invoke()) {
                        return attempt(allowRetry = false)
                    }
                    return HttpResult(0, (e.message ?: "IO error").toByteArray(Charsets.UTF_8))
                }
                val isAuthErr = res.code == 401 || res.code == 403
                val isGatewayErr = res.code == 502 || res.code == 504
                if ((isAuthErr || (isGatewayErr && retryOnTransportError)) &&
                    allowRetry && onRecoverLink != null && onRecoverLink.invoke()
                ) {
                    return attempt(allowRetry = false)
                }
                return res
            }

            val reqBuilder = Request.Builder()
                .url(httpUrl(path))
                .header("Accept", accept)
                .auth()
            extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
            val mediaType = contentType?.toMediaType()
            when (upperMethod) {
                "GET" -> reqBuilder.get()
                "DELETE" -> reqBuilder.delete(body?.toRequestBody(mediaType))
                "POST" -> reqBuilder.post((body ?: ByteArray(0)).toRequestBody(mediaType ?: "application/json; charset=utf-8".toMediaType()))
                else -> reqBuilder.method(upperMethod, body?.toRequestBody(mediaType))
            }
            val resp = try {
                callClient.newCall(reqBuilder.build()).execute()
            } catch (e: java.io.IOException) {
                if (allowRetry && retryOnTransportError && onRecoverLink != null && onRecoverLink.invoke()) {
                    return attempt(allowRetry = false)
                }
                return HttpResult(0, (e.message ?: "IO error").toByteArray(Charsets.UTF_8))
            }
            return resp.use { r ->
                val bytes = r.body?.bytes() ?: ByteArray(0)
                val hdrs = LinkedHashMap<String, String>()
                for (i in 0 until r.headers.size) {
                    hdrs[r.headers.name(i).lowercase()] = r.headers.value(i)
                }
                val isAuthErr = r.code == 401 || r.code == 403
                val isGatewayErr = r.code == 502 || r.code == 504
                if ((isAuthErr || (isGatewayErr && retryOnTransportError)) &&
                    allowRetry && onRecoverLink != null
                ) {
                    r.close()
                    if (onRecoverLink.invoke()) {
                        return@use attempt(allowRetry = false)
                    }
                }
                HttpResult(
                    code = r.code,
                    bodyBytes = bytes,
                    contentType = hdrs["content-type"].orEmpty(),
                    headers = hdrs,
                )
            }
        }

        attempt(allowRetry = true)
    }

    /**
     * 打开一个长驻的原始响应流（chunked），调用方自己消费 body 并 close。
     *
     * 虚拟屏脏块流是持续推送，不能用 [httpCall]/[httpCallStreaming]（那两个会读到结束或超时），
     * 因此单独开一个无总超时、只有读空闲超时的 client。服务端每 5 秒发一次心跳，
     * readTimeout 给 20 秒足够区分「慢」和「断」。
     */
    suspend fun openRawStream(
        path: String,
        extraHeaders: Map<String, String> = emptyMap(),
        accept: String = "application/octet-stream",
        readTimeoutMs: Long = 20_000,
    ): okhttp3.Response? = withContext(Dispatchers.IO) {
        val streamClient = client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs.coerceAtLeast(5_000L), TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(httpUrl(path))
            .header("Accept", accept)
            .header("Accept-Encoding", "identity")
            .auth()
            .get()
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        runCatching { streamClient.newCall(reqBuilder.build()).execute() }.getOrNull()
    }

    /**
     * 与 [httpCall] 同源的流式版本：响应体按 64KB 分块读取并回调进度，用于大文件下载的进度条。
     *
     * - 进度回调为 suspend，调用方可直接切主线程刷新 UI / 通知；
     * - 关闭透明 gzip 并显式声明 `Accept-Encoding: identity`，保证 `content-length` 与实收字节一致；
     * - LAN Bridge 分片通道无法增量透传，退化为一跳到底（0 → 100%），保证功能可用性优先。
     */
    suspend fun httpCallStreaming(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        accept: String = "*/*",
        timeoutMs: Long = 600_000,
        onProgress: (suspend (received: Long, total: Long) -> Unit)? = null,
    ): HttpResult = withContext(Dispatchers.IO) {
        val upperMethod = method.uppercase()
        val lan = lanBridgeProvider?.invoke()
        if (lan != null) {
            // 局域网分片桥接一次请求拿全量，无增量进度可用
            val res = httpCall(
                method = upperMethod,
                path = path,
                body = body,
                contentType = contentType,
                extraHeaders = extraHeaders,
                accept = accept,
                timeoutMs = timeoutMs,
            )
            val size = res.bodyBytes.size.toLong()
            onProgress?.invoke(size, if (size > 0) size else 0L)
            return@withContext res
        }

        val effectiveTimeout = timeoutMs.coerceAtLeast(5_000L)
        val callClient = bulkClient.newBuilder()
            .callTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeout, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(httpUrl(path))
            .header("Accept", accept)
            .header("Accept-Encoding", "identity")
            .header(E2eHttpInterceptor.HEADER_BULK_TRANSFER, "1")
            .auth()
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        val mediaType = contentType?.toMediaType()
        when (upperMethod) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete(body?.toRequestBody(mediaType))
            "POST" -> reqBuilder.post((body ?: ByteArray(0)).toRequestBody(mediaType ?: "application/json; charset=utf-8".toMediaType()))
            else -> reqBuilder.method(upperMethod, body?.toRequestBody(mediaType))
        }

        val call = callClient.newCall(reqBuilder.build())
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        val resp = try {
            call.execute()
        } catch (e: java.io.IOException) {
            cancelHandle?.dispose()
            if (!isActive) throw CancellationException("download cancelled", e)
            return@withContext HttpResult(0, (e.message ?: "IO error").toByteArray(Charsets.UTF_8))
        }
        try {
            resp.use { r ->
                val hdrs = LinkedHashMap<String, String>()
                for (i in 0 until r.headers.size) {
                    hdrs[r.headers.name(i).lowercase()] = r.headers.value(i)
                }
                val total = parseTotalBytes(hdrs["content-length"], hdrs["content-range"])
                // 初始缓冲按总长预取但封顶 1MB，避免大文件一次分配几十 MB
                val out = java.io.ByteArrayOutputStream(
                    total.coerceIn(0L, 1024L * 1024L).toInt().coerceAtLeast(32 * 1024),
                )
                val stream = r.body?.byteStream()
                var received = 0L
                var lastEmitAt = 0L
                var lastEmitBytes = 0L
                if (stream != null) {
                    val buf = ByteArray(128 * 1024)
                    while (isActive) {
                        val n = try {
                            stream.read(buf)
                        } catch (e: java.io.IOException) {
                            if (!isActive) throw CancellationException("download cancelled", e)
                            if (received > 0) break else throw e
                        }
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        val shouldEmit = onProgress != null && (
                            now - lastEmitAt >= 150L ||
                                received - lastEmitBytes >= 512L * 1024L ||
                                (total > 0 && received >= total)
                            )
                        if (shouldEmit) {
                            lastEmitAt = now
                            lastEmitBytes = received
                            onProgress?.invoke(received, total)
                        }
                    }
                }
                if (!isActive) throw CancellationException("download cancelled")
                if (onProgress != null && (received != lastEmitBytes || total <= 0)) {
                    onProgress.invoke(received, if (total > 0) total else received)
                }
                HttpResult(
                    code = r.code,
                    bodyBytes = out.toByteArray(),
                    contentType = hdrs["content-type"].orEmpty(),
                    headers = hdrs,
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    /** 磁盘流式 HTTP 响应结果（不把大文件装进内存，避免 OOM / GC 卡顿 / ANR）。 */
    data class FileHttpResult(
        val code: Int,
        val bytesWritten: Long = 0L,
        val contentType: String = "",
        val headers: Map<String, String> = emptyMap(),
        val errorBody: String = "",
    ) {
        val isSuccessful: Boolean get() = code in 200..299
        fun header(name: String): String? = headers[name.lowercase()]
    }

    /**
     * 磁盘流式下载：响应体按 64KB 分块直接写入 [destFile]，全程堆内存占用恒定 ~64KB。
     * 用于下载 APK、大压缩包、文件夹 ZIP 等大体积文件，彻底避免 ByteArrayOutputStream 扩容导致的
     * OOM / 长 GC 停顿 / 应用无响应与并发 WebSocket 心跳超时断连。
     */
    suspend fun httpCallToFile(
        method: String,
        path: String,
        destFile: java.io.File,
        body: ByteArray? = null,
        contentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        accept: String = "*/*",
        readTimeoutMs: Long = 90_000,
        onProgress: (suspend (received: Long, total: Long) -> Unit)? = null,
    ): FileHttpResult = withContext(Dispatchers.IO) {
        val upperMethod = method.uppercase()
        val lan = lanBridgeProvider?.invoke()
        if (lan != null) {
            val res = httpCall(
                method = upperMethod,
                path = path,
                body = body,
                contentType = contentType,
                extraHeaders = extraHeaders,
                accept = accept,
                timeoutMs = readTimeoutMs.coerceAtLeast(60_000L),
            )
            if (!res.isSuccessful) {
                return@withContext FileHttpResult(
                    code = res.code,
                    contentType = res.contentType,
                    headers = res.headers,
                    errorBody = res.bodyString().take(16 * 1024),
                )
            }
            destFile.parentFile?.mkdirs()
            destFile.writeBytes(res.bodyBytes)
            val size = res.bodyBytes.size.toLong()
            onProgress?.invoke(size, size)
            return@withContext FileHttpResult(
                code = res.code,
                bytesWritten = size,
                contentType = res.contentType,
                headers = res.headers,
            )
        }

        val effectiveReadTimeout = readTimeoutMs.coerceAtLeast(15_000L)
        // 使用独立 bulkClient 且清零 callTimeout：下载走独立物理连接与 bulk 泳道，不阻塞交互式 RPC 与重连；
        // 绑定协程取消句柄，一旦取消/断连立即 close 底层连接并触发中转侧 req-cancel。
        val callClient = bulkClient.newBuilder()
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveReadTimeout, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveReadTimeout, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url(httpUrl(path))
            .header("Accept", accept)
            .header("Accept-Encoding", "identity")
            .header(E2eHttpInterceptor.HEADER_BULK_TRANSFER, "1")
            .auth()
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        val mediaType = contentType?.toMediaType()
        when (upperMethod) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete(body?.toRequestBody(mediaType))
            "POST" -> reqBuilder.post((body ?: ByteArray(0)).toRequestBody(mediaType ?: "application/json; charset=utf-8".toMediaType()))
            else -> reqBuilder.method(upperMethod, body?.toRequestBody(mediaType))
        }

        val call = callClient.newCall(reqBuilder.build())
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        val resp = try {
            call.execute()
        } catch (e: java.io.IOException) {
            cancelHandle?.dispose()
            if (!isActive) throw CancellationException("download cancelled", e)
            return@withContext FileHttpResult(code = 0, errorBody = e.message ?: "IO error")
        }
        try {
            resp.use { r ->
                val hdrs = LinkedHashMap<String, String>()
                for (i in 0 until r.headers.size) {
                    hdrs[r.headers.name(i).lowercase()] = r.headers.value(i)
                }
                if (r.code !in 200..299) {
                    val errText = runCatching {
                        val stream = r.body?.byteStream() ?: return@runCatching ""
                        val buf = ByteArray(16 * 1024)
                        val read = stream.read(buf)
                        if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                    }.getOrDefault("")
                    return@withContext FileHttpResult(
                        code = r.code,
                        contentType = hdrs["content-type"].orEmpty(),
                        headers = hdrs,
                        errorBody = errText,
                    )
                }
                val total = parseTotalBytes(hdrs["content-length"], hdrs["content-range"])
                destFile.parentFile?.mkdirs()
                val stream = r.body?.byteStream()
                var received = 0L
                var lastEmitAt = 0L
                var lastEmitBytes = 0L
                try {
                    java.io.BufferedOutputStream(java.io.FileOutputStream(destFile), 256 * 1024).use { out ->
                        if (stream != null) {
                            val buf = ByteArray(256 * 1024)
                            while (isActive) {
                                val n = stream.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                val shouldEmit = onProgress != null && (
                                    now - lastEmitAt >= 200L ||
                                        received - lastEmitBytes >= 1024L * 1024L ||
                                        (total > 0 && received >= total)
                                    )
                                if (shouldEmit) {
                                    lastEmitAt = now
                                    lastEmitBytes = received
                                    onProgress?.invoke(received, total)
                                }
                            }
                        }
                        if (!isActive) throw CancellationException("download cancelled")
                        out.flush()
                    }
                } catch (ce: CancellationException) {
                    runCatching { destFile.delete() }
                    throw ce
                } catch (e: java.io.IOException) {
                    runCatching { destFile.delete() }
                    if (!isActive) throw CancellationException("download cancelled", e)
                    return@withContext FileHttpResult(
                        code = 0,
                        contentType = hdrs["content-type"].orEmpty(),
                        headers = hdrs,
                        errorBody = "传输中断：${e.message ?: "连接断开"}",
                    )
                }
                if (total > 0L && received < total) {
                    runCatching { destFile.delete() }
                    return@withContext FileHttpResult(
                        code = 0,
                        contentType = hdrs["content-type"].orEmpty(),
                        headers = hdrs,
                        errorBody = "下载不完整（已收到 $received / $total 字节）",
                    )
                }
                if (onProgress != null && (received != lastEmitBytes || total <= 0)) {
                    onProgress.invoke(received, if (total > 0) total else received)
                }
                FileHttpResult(
                    code = r.code,
                    bytesWritten = received,
                    contentType = hdrs["content-type"].orEmpty(),
                    headers = hdrs,
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    /** 从 `content-length` / `content-range: bytes 0-99/1234` 解析总字节数。 */
    private fun parseTotalBytes(contentLength: String?, contentRange: String?): Long {
        contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.let { if (it > 0) return it }
        return contentLength?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    /** webServer 普通路由 GET：成功返回 body，其它情况返回 null。 */
    suspend fun httpGet(path: String, accept: String = "application/json"): String? {
        val res = httpCall("GET", path, accept = accept)
        return if (res.isSuccessful) res.bodyString() else null
    }

    /** webServer 普通路由 POST(JSON)：返回状态码与响应体。 */
    suspend fun httpPostJson(path: String, body: String): Pair<Int, String?> {
        val res = httpCall(
            method = "POST",
            path = path,
            body = body.toByteArray(Charsets.UTF_8),
            contentType = "application/json; charset=utf-8",
            accept = "application/json",
        )
        return res.code to if (res.code == 0) null else res.bodyString()
    }

    companion object {
        fun JsonObject.str(key: String): String? =
            (this[key] as? JsonObject)?.get(key)?.let { it as? JsonObject }?.toString() ?: this[key]?.let {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            }
    }
}
