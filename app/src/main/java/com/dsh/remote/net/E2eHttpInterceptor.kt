package com.dsh.remote.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.GzipSource
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 透明端到端加密 OkHttp 拦截器。
 *
 * 将发往目标网关的所有业务 HTTP 请求（`/api/`、`/botmode/`、`/gw/` 等，含 SSE 长流与大文件下载）
 * 自动封装为 AES-256-GCM 密文帧，经 `POST /__dsh/e2e` 传输，并将返回的密文帧增量流式解密为标准 `okhttp3.Response`。
 */
class E2eHttpInterceptor(
    private val e2eSession: E2eSession,
    private val hostHeaderProvider: () -> String = { "" },
) : Interceptor {

    private val json = Json { ignoreUnknownKeys = true }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val fullUrl = original.url.toString()
        if (!e2eSession.shouldEncryptUrl(fullUrl)) {
            return chain.proceed(original)
        }
        val relPath = e2eSession.relativePathAndQuery(fullUrl) ?: return chain.proceed(original)
        val reqBodyBytes = readRequestBody(original)
        val isBulkTransfer = isBulkTransferRequest(original, relPath)
        // 大文件下载走独立 bulkRawClient（独立 TCP/HTTP2 连接与 Dispatcher），绝不挤占交互式 RPC / 握手连接；
        // 交互式请求走 rawClient 并清零 callTimeout（由上层 chain 超时控制）。
        val baseClient = if (isBulkTransfer) e2eSession.bulkRawClient else e2eSession.rawClient
        val callClient = baseClient.newBuilder()
            .connectTimeout(chain.connectTimeoutMillis().toLong().coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            .readTimeout(chain.readTimeoutMillis().toLong().coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .writeTimeout(chain.writeTimeoutMillis().toLong().coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .build()

        var bound = when (val res = e2eSession.ensureBound(e2eSession.rawClient)) {
            is E2eSession.BindResult.Success -> res.session
            is E2eSession.BindResult.AuthRejected -> throw IOException("E2EE auth rejected: ${res.reason}")
            is E2eSession.BindResult.Failed -> throw IOException("E2EE bind failed: ${res.reason}")
            is E2eSession.BindResult.Unsupported -> return chain.proceed(original)
        }

        for (attempt in 0..1) {
            val outerResp = sendEncryptedRequest(callClient, bound, original, relPath, reqBodyBytes, isBulkTransfer)
            if (outerResp.code == 401 && attempt == 0) {
                outerResp.close()
                bound = when (val re = e2eSession.rebind(bound.sid, e2eSession.rawClient)) {
                    is E2eSession.BindResult.Success -> re.session
                    is E2eSession.BindResult.AuthRejected -> throw IOException("E2EE rebind rejected: ${re.reason}")
                    is E2eSession.BindResult.Failed -> throw IOException("E2EE rebind failed: ${re.reason}")
                    is E2eSession.BindResult.Unsupported -> return chain.proceed(original)
                }
                continue
            }
            if (!outerResp.isSuccessful) {
                val errText = runCatching { outerResp.body?.string().orEmpty().take(200) }.getOrDefault("")
                val code = outerResp.code
                outerResp.close()
                throw IOException("E2EE relay HTTP $code: $errText")
            }
            return decodeEncryptedResponse(original, outerResp, bound)
        }
        throw IOException("E2EE request failed after retry")
    }

    private fun readRequestBody(request: Request): ByteArray? {
        val body = request.body ?: return null
        val buf = Buffer()
        body.writeTo(buf)
        val bytes = buf.readByteArray()
        return if (bytes.isEmpty()) null else bytes
    }

    private fun sendEncryptedRequest(
        client: okhttp3.OkHttpClient,
        active: E2eSession.ActiveSession,
        original: Request,
        relPath: String,
        bodyBytes: ByteArray?,
        isBulkTransfer: Boolean,
    ): Response {
        val headersObj = buildJsonObject {
            for (i in 0 until original.headers.size) {
                val name = original.headers.name(i)
                val lower = name.lowercase()
                if (
                    lower == "host" ||
                    lower == "cookie" ||
                    lower == "content-length" ||
                    lower == "connection" ||
                    lower == "x-dsh-e2e-sid" ||
                    lower == HEADER_BULK_TRANSFER_LOWER
                ) {
                    continue
                }
                put(lower, original.headers.value(i))
            }
            val ct = original.body?.contentType()?.toString()
            if (!ct.isNullOrBlank() && original.header("Content-Type") == null) {
                put("content-type", ct)
            }
        }

        val envelope = buildJsonObject {
            put("v", 1)
            put("m", original.method.uppercase())
            put("p", relPath)
            put("h", headersObj)
            put("z", "gzip")
            if (bodyBytes != null && bodyBytes.isNotEmpty()) {
                put("b", E2eCrypto.b64u(bodyBytes))
            }
            // 远程中转（quayremote）按 POST /__dsh/e2e 密文包体积 <= 16KB 判定是否走实时 rt 泳道；
            // 大文件下载请求自身只有 ~150B，若不填充会被误分流到 rt 泳道，从而堵死 WS / 切会话 / 重连握手。
            // 附加可忽略的 pad 字段使密文帧 > 16KB，确保即便是已部署的存量中转也能自动分流至 bulk 数据泳道。
            if (isBulkTransfer && (bodyBytes == null || bodyBytes.size < BULK_LANE_PAD_THRESHOLD_BYTES)) {
                put("pad", BULK_LANE_PADDING)
            }
        }.toString().toByteArray(Charsets.UTF_8)

        val sealed = active.sealC2s(E2eCrypto.FRAME_DATA, envelope)
        val wire = E2eCrypto.encodeLengthPrefixed(sealed)
        val hostHdr = hostHeaderProvider().ifBlank { original.header("Host").orEmpty() }

        val outerReq = Request.Builder()
            .url("${e2eSession.baseUrl}/__dsh/e2e")
            .post(wire.toRequestBody("application/octet-stream".toMediaType()))
            .header("X-DSH-E2E-Sid", active.sid)
            .header("Cookie", "dshr_sid=${active.sid}")
            .header("Origin", e2eSession.origin)
            .header("Cache-Control", "no-store")
            .also {
                if (isBulkTransfer) it.header("X-DSH-Lane", "bulk")
                if (hostHdr.isNotBlank()) it.header("Host", hostHdr)
            }
            .build()

        return client.newCall(outerReq).execute()
    }

    private fun decodeEncryptedResponse(
        original: Request,
        outerResp: Response,
        active: E2eSession.ActiveSession,
    ): Response {
        val body = outerResp.body ?: run {
            outerResp.close()
            throw IOException("E2EE relay returned empty body")
        }
        val source = body.source()
        val firstRawFrame = try {
            readNextLengthPrefixedFrame(source)
        } catch (e: Exception) {
            outerResp.close()
            throw IOException("E2EE failed reading control frame: ${e.message}", e)
        } ?: run {
            outerResp.close()
            throw IOException("E2EE relay closed before control frame")
        }

        val firstOpened = try {
            active.openS2c(firstRawFrame)
        } catch (e: Exception) {
            outerResp.close()
            throw IOException("E2EE decrypt control frame failed: ${e.message}", e)
        }
        if (firstOpened.type != E2eCrypto.FRAME_CONTROL) {
            outerResp.close()
            throw IOException("E2EE unexpected first frame type: ${firstOpened.type}")
        }

        val meta = json.parseToJsonElement(String(firstOpened.plaintext, Charsets.UTF_8)).jsonObject
        handleRenewIfPresent(meta)
        if (meta["t"]?.jsonPrimitive?.content == "error") {
            outerResp.close()
            throw IOException(meta["message"]?.jsonPrimitive?.content ?: "E2EE relay error")
        }

        val statusCode = meta["s"]?.jsonPrimitive?.intOrNull ?: 502
        val headersBuilder = Headers.Builder()
        val rawHeaders = meta["h"] as? JsonObject
        if (rawHeaders != null) {
            for ((k, v) in rawHeaders) {
                when (v) {
                    is JsonArray -> v.forEach { item ->
                        (item as? JsonPrimitive)?.content?.let { headersBuilder.addUnsafeNonAscii(k, it) }
                    }
                    is JsonPrimitive -> headersBuilder.addUnsafeNonAscii(k, v.content)
                    else -> {}
                }
            }
        }
        val responseHeaders = headersBuilder.build()
        val contentType = responseHeaders["content-type"]?.toMediaTypeOrNull()

        val decryptingSource: Source = E2eDecryptingSource(outerResp, source, active)
        val innerCompressed = meta["z"]?.jsonPrimitive?.content == "gzip"
        val finalSource: Source = if (innerCompressed) GzipSource(decryptingSource) else decryptingSource
        val responseBody = finalSource.buffer().asResponseBody(contentType, -1L)

        return Response.Builder()
            .request(original)
            .protocol(Protocol.HTTP_1_1)
            .code(statusCode)
            .message(httpStatusMessage(statusCode))
            .headers(responseHeaders)
            .body(responseBody)
            .build()
    }

    private fun handleRenewIfPresent(obj: JsonObject) {
        val renew = obj["renew"] as? JsonObject ?: return
        val newPsk = renew["psk"]?.jsonPrimitive?.content ?: return
        val newKid = renew["kid"]?.jsonPrimitive?.content
        e2eSession.applyRenewal(newPsk, newKid)
    }

    private inner class E2eDecryptingSource(
        private val outerResp: Response,
        private val rawSource: BufferedSource,
        private val active: E2eSession.ActiveSession,
    ) : Source {
        private val pending = Buffer()
        private var eof = false

        override fun read(sink: Buffer, byteCount: Long): Long {
            if (byteCount == 0L) return 0L
            if (pending.size > 0L) {
                return pending.read(sink, minOf(byteCount, pending.size))
            }
            while (!eof) {
                val frame = readNextLengthPrefixedFrame(rawSource)
                if (frame == null) {
                    eof = true
                    break
                }
                val opened = try {
                    active.openS2c(frame)
                } catch (e: Exception) {
                    eof = true
                    throw IOException("E2EE frame decrypt failed: ${e.message}", e)
                }
                when (opened.type) {
                    E2eCrypto.FRAME_DATA -> {
                        val plain = opened.plaintext
                        if (plain.isNotEmpty()) {
                            // 零额外中转拷贝：整帧能塞进调用方缓冲时直接写 sink，余量才暂存 pending
                            val direct = minOf(byteCount, plain.size.toLong()).toInt()
                            sink.write(plain, 0, direct)
                            if (direct < plain.size) {
                                pending.write(plain, direct, plain.size - direct)
                            }
                            return direct.toLong()
                        }
                    }
                    E2eCrypto.FRAME_CONTROL -> {
                        runCatching {
                            val ctrl = json.parseToJsonElement(String(opened.plaintext, Charsets.UTF_8)).jsonObject
                            handleRenewIfPresent(ctrl)
                            if (ctrl["t"]?.jsonPrimitive?.content == "error") {
                                throw IOException(ctrl["message"]?.jsonPrimitive?.content ?: "E2EE stream error")
                            }
                        }.onFailure { if (it is IOException) throw it }
                    }
                    E2eCrypto.FRAME_CLOSE -> {
                        eof = true
                    }
                }
            }
            return -1L
        }

        override fun timeout(): Timeout = rawSource.timeout()

        override fun close() {
            eof = true
            pending.clear()
            runCatching { outerResp.close() }
        }
    }

    companion object {
        const val HEADER_BULK_TRANSFER = "X-DSH-Bulk-Transfer"
        private const val HEADER_BULK_TRANSFER_LOWER = "x-dsh-bulk-transfer"
        private const val MAX_FRAME_BYTES = 64 * 1024 * 1024
        private const val BULK_LANE_PAD_THRESHOLD_BYTES = 17 * 1024
        private val BULK_LANE_PADDING = "0".repeat(17 * 1024)

        internal fun isBulkTransferRequest(request: Request, relPath: String): Boolean {
            if (request.header(HEADER_BULK_TRANSFER) == "1") return true
            val pathOnly = relPath.substringBefore('?')
            return pathOnly.startsWith("/botmode/api/home-files/download") ||
                pathOnly.startsWith("/botmode/api/artifacts/download") ||
                pathOnly.startsWith("/botmode/api/artifacts/bundle") ||
                pathOnly.startsWith("/botmode/api/files")
        }

        internal fun readNextLengthPrefixedFrame(source: BufferedSource): ByteArray? {
            if (source.exhausted()) return null
            val len = try {
                source.readInt()
            } catch (_: EOFException) {
                return null
            }
            if (len < 0 || len > MAX_FRAME_BYTES) {
                throw IOException("E2EE frame length out of bounds: $len")
            }
            return source.readByteArray(len.toLong())
        }

        private fun httpStatusMessage(code: Int): String = when (code) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            303 -> "See Other"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "HTTP $code"
        }
    }
}
