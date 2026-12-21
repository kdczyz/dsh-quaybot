package com.dsh.remote.quayremote

import com.dsh.remote.net.RelayCircuitBreaker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * QuayRemote 中转账号的轻量 API 客户端（内置 9 域名超时熔断与自动切域重试）：
 * - [appLogin]：原生登录，邮箱 + 密码 + App 凭据，绕过浏览器人机验证（服务端用限速替代）；
 * - [fetchHosts]：带会话 Cookie 读取账号设备列表；
 * - [fetchTicket]：换取短期免密绑定票据；
 * 明文密码只在登录那一次 POST 里发送给中转站，不落盘。
 * 自定义私有中转域名严格隔离为单域，不会把账号/凭据发往官方 9 域名。
 */
class QuayRemoteClient(
    private val baseUrl: String = QuayRemoteModels.DEFAULT_BASE_URL,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
    private val circuit: RelayCircuitBreaker = RelayCircuitBreaker.shared,
    private val candidateUrls: List<String>? = null,
) {
    /** App 凭据：与服务端 DSH_APP_LOGIN_KEY 一致。 */
    companion object {
        const val APP_KEY = "quaybot-native-app-2026-9f3a7c1d8e4b6a20"
    }

    private fun orderedCandidates(): List<String> {
        val normalizedBase = QuayRemoteModels.normalizeBaseUrl(baseUrl)
        val pool = if (!candidateUrls.isNullOrEmpty()) {
            (listOf(normalizedBase) + candidateUrls).map { RelayCircuitBreaker.cleanBaseUrl(it) }.distinct()
        } else {
            RelayCircuitBreaker.buildCandidateList(normalizedBase)
        }
        return circuit.orderCandidates(pool).ifEmpty { listOf(normalizedBase) }
    }

    private data class FailoverReply(
        val code: Int,
        val body: String,
        val setCookie: String,
        val baseUrl: String,
    )

    private fun executeWithFailover(
        path: String,
        buildRequest: (fullUrl: String) -> Request,
    ): FailoverReply {
        val ordered = orderedCandidates()
        var lastError: Throwable? = null
        var lastReply: FailoverReply? = null
        for ((idx, candidate) in ordered.withIndex()) {
            val fullUrl = "${candidate.trimEnd('/')}$path"
            try {
                val reply = client.newCall(buildRequest(fullUrl)).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val setCookie = resp.headers.values("Set-Cookie").joinToString("; ")
                    FailoverReply(resp.code, body, setCookie, candidate)
                }
                if (RelayCircuitBreaker.shouldFailoverStatus(reply.code)) {
                    circuit.recordFailure(candidate, "HTTP ${reply.code}", immediateOpen = reply.code >= 502)
                    lastReply = reply
                    if (idx < ordered.lastIndex) continue
                    return reply
                }
                circuit.recordSuccess(candidate)
                return reply
            } catch (e: Throwable) {
                circuit.recordFailure(
                    candidate,
                    e.message ?: e.javaClass.simpleName,
                    immediateOpen = RelayCircuitBreaker.isImmediateTripError(e),
                )
                lastError = e
            }
        }
        lastReply?.let { return it }
        throw lastError ?: java.io.IOException("所有中继域名均不可达")
    }

    /** 通用带 App 凭据的 POST，返回 (HTTP 状态, 响应体, Set-Cookie)。 */
    private suspend fun appPost(path: String, body: String): Triple<Int, String, String> = withContext(Dispatchers.IO) {
        runCatching {
            val reply = executeWithFailover(path) { url ->
                Request.Builder()
                    .url(url)
                    .header("X-QuayBot-App-Key", APP_KEY)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", "QuayBot")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
            }
            Triple(reply.code, reply.body, reply.setCookie)
        }.getOrElse { Triple(0, "", "") }
    }

    /** 发邮箱验证码（purpose = register / reset）。 */
    suspend fun sendCode(email: String, purpose: String): QuayRemoteModels.SimpleResult {
        val (code, raw, _) = appPost("/api/auth/app-send-code", buildJson("email" to email.trim(), "purpose" to purpose))
        return QuayRemoteModels.parseSimpleResult(code, raw, "验证码已发送")
    }

    /** 注册账号，成功返回登录会话（Set-Cookie）。 */
    suspend fun register(email: String, code: String, password: String): QuayRemoteModels.LoginResult {
        val (_, raw, cookie) = appPost("/api/auth/app-register", buildJson("email" to email.trim(), "code" to code.trim(), "password" to password, "confirmPassword" to password))
        return QuayRemoteModels.parseLoginResponse(raw, cookie)
    }

    /** 找回/重置密码，成功返回登录会话（Set-Cookie）。 */
    suspend fun resetPassword(email: String, code: String, password: String): QuayRemoteModels.LoginResult {
        val (_, raw, cookie) = appPost("/api/auth/app-reset-password", buildJson("email" to email.trim(), "code" to code.trim(), "password" to password, "confirmPassword" to password))
        return QuayRemoteModels.parseLoginResponse(raw, cookie)
    }

    /** GitHub 深链回调拿到的临时票据 → 换取登录会话（Set-Cookie）。 */
    suspend fun consumeOAuthTicket(ticket: String): QuayRemoteModels.LoginResult {
        val (_, raw, cookie) = appPost("/api/auth/app-consume-oauth-ticket", buildJson("ticket" to ticket))
        return QuayRemoteModels.parseLoginResponse(raw, cookie)
    }

    /** GitHub 授权 URL（系统浏览器打开）。app=1 让回调走 App 深链。 */
    fun githubAuthUrl(): String = "${orderedCandidates().first()}/api/auth/github/start?app=1"

    /** GitHub 授权 URL（App 内 WebView 打开）。普通流程：回调设置 cookie 并跳 /devices。 */
    fun githubAuthUrlForWebView(): String = "${orderedCandidates().first()}/api/auth/github/start"

    private fun buildJson(vararg pairs: Pair<String, String>): String =
        kotlinx.serialization.json.buildJsonObject {
            pairs.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) }
        }.toString()

    /**
     * 原生账号登录：POST /api/auth/app-login。
     * 服务端用 App 凭据 + 每(IP,账号)失败限速替代浏览器 Turnstile。
     */
    suspend fun appLogin(email: String, password: String): QuayRemoteModels.LoginResult = withContext(Dispatchers.IO) {
        val jsonBody = kotlinx.serialization.json.buildJsonObject {
            put("email", kotlinx.serialization.json.JsonPrimitive(email.trim()))
            put("password", kotlinx.serialization.json.JsonPrimitive(password))
        }.toString()
        runCatching {
            val reply = executeWithFailover("/api/auth/app-login") { url ->
                Request.Builder()
                    .url(url)
                    .header("X-QuayBot-App-Key", APP_KEY)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("User-Agent", "QuayBot")
                    .post(jsonBody.toRequestBody("application/json".toMediaType()))
                    .build()
            }
            QuayRemoteModels.parseLoginResponse(reply.body, reply.setCookie)
        }.getOrElse { e ->
            QuayRemoteModels.LoginResult(false, "", "", emptyList(), e.message ?: "网络请求失败")
        }
    }

    /**
     * 为账号名下某台设备换取短期免密绑定票据（支持 9 域名熔断切换）。
     */
    suspend fun fetchTicket(sessionCookie: String, hostId: String): QuayRemoteModels.TicketResult = withContext(Dispatchers.IO) {
        QuayRemoteModels.parseSessionCookie(sessionCookie)
            ?: return@withContext QuayRemoteModels.TicketResult(
                false,
                "",
                "账号登录已过期，请重新登录",
                code = "account_session_required",
                httpStatus = 401,
            )
        val path = "/api/auth/app-ticket?hostId=${java.net.URLEncoder.encode(hostId, "UTF-8")}"
        try {
            val reply = executeWithFailover(path) { url ->
                Request.Builder()
                    .url(url)
                    .header("Cookie", sessionCookie)
                    .header("Accept", "application/json")
                    .header("User-Agent", "QuayBot")
                    .get()
                    .build()
            }
            val parsed = QuayRemoteModels.parseTicketResponse(reply.body, reply.code)
            if (reply.code !in 200..299 && !parsed.ok) {
                // 只有明确的会话失效才翻译成“登录已过期”；403 权限/风控、5xx、网关错误保留原始语义，
                // 由上层按 code/httpStatus 判定是否真的需要重新登录。
                val code = parsed.code.lowercase()
                val friendly = when {
                    code == "account_session_required" || (reply.code == 401 && code.isBlank()) ->
                        "账号登录已过期，请重新登录"
                    !parsed.error.isNullOrBlank() &&
                        parsed.error != "响应格式错误" &&
                        parsed.error != "响应为空" -> parsed.error!!
                    else -> "请求失败（HTTP ${reply.code}）"
                }
                parsed.copy(error = friendly, httpStatus = reply.code)
            } else {
                parsed.copy(httpStatus = reply.code)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            QuayRemoteModels.TicketResult(
                false,
                "",
                "票据请求失败：${e.message ?: "网络异常"}",
                httpStatus = 0,
            )
        }
    }

    private data class RawReply(val code: Int, val body: String)

    private fun executeJsonRequest(
        method: String,
        path: String,
        sessionCookie: String,
        jsonBody: String? = null,
    ): RawReply {
        val reply = executeWithFailover(path) { url ->
            val builder = Request.Builder()
                .url(url)
                .header("Cookie", sessionCookie)
                .header("Accept", "application/json")
                .header("User-Agent", "QuayBot")
            if (jsonBody != null) {
                builder.header("Content-Type", "application/json")
                    .method(method, jsonBody.toRequestBody("application/json".toMediaType()))
            } else {
                builder.method(method, null)
            }
            builder.build()
        }
        return RawReply(reply.code, reply.body)
    }

    /**
     * 删除账号名下的设备。
     *
     * 新网关支持 `DELETE /api/account/hosts?hostId=...`；
     * 尚未升级的线上网关对该方法返回 405 method_not_allowed，此时回退到旧的
     * `POST /api/account/hosts/revoke`（同一账号下移除设备，主设备/最后一台仍受旧接口限制）。
     */
    suspend fun deleteHost(sessionCookie: String, hostId: String): QuayRemoteModels.HostsResult =
        withContext(Dispatchers.IO) {
            QuayRemoteModels.parseSessionCookie(sessionCookie)
                ?: return@withContext QuayRemoteModels.HostsResult(
                    false, "", "", emptyList(), "登录会话已过期，请重新登录",
                )
            val cleanHostId = hostId.trim().trim('/')
            if (cleanHostId.isBlank()) {
                return@withContext QuayRemoteModels.HostsResult(
                    false, "", "", emptyList(), "缺少设备 ID",
                )
            }
            val encodedHostId = java.net.URLEncoder.encode(cleanHostId, "UTF-8").replace("+", "%20")
            val deletePath = "/api/account/hosts?hostId=$encodedHostId"
            runCatching {
                val deleted = executeJsonRequest("DELETE", deletePath, sessionCookie)
                val parsed = QuayRemoteModels.parseDeleteHostResponse(deleted.body, deleted.code)
                if (parsed.ok) return@runCatching parsed

                val methodUnsupported = deleted.code == 405 ||
                    deleted.body.contains("method_not_allowed", ignoreCase = true)
                if (!methodUnsupported) return@runCatching parsed

                val payload = kotlinx.serialization.json.buildJsonObject {
                    put("hostId", kotlinx.serialization.json.JsonPrimitive(cleanHostId))
                }.toString()
                val revoked = executeJsonRequest("POST", "/api/account/hosts/revoke", sessionCookie, payload)
                val revokeParsed = QuayRemoteModels.parseDeleteHostResponse(revoked.body, revoked.code)
                if (revokeParsed.ok) {
                    // 旧接口成功响应不带 hosts，重新拉取一次；拉取失败时由 UI 移除当前行兜底。
                    val latest = fetchHosts(sessionCookie)
                    if (latest.ok) latest else QuayRemoteModels.HostsResult(
                        ok = true, email = "", gatewayUrl = "", hosts = emptyList(), error = null,
                    )
                } else {
                    revokeParsed
                }
            }.getOrElse { e ->
                QuayRemoteModels.HostsResult(
                    false, "", "", emptyList(), e.message ?: "删除设备失败",
                )
            }
        }

    /**
     * 拉取账号下的设备列表（支持 9 域名熔断切换）。
     * @param sessionCookie 形如 `dsh_hub_user=<token>` 的完整 Cookie 串（可含其它 Cookie）
     */
    suspend fun fetchHosts(sessionCookie: String): QuayRemoteModels.HostsResult = withContext(Dispatchers.IO) {
        QuayRemoteModels.parseSessionCookie(sessionCookie)
            ?: return@withContext QuayRemoteModels.HostsResult(false, "", "", emptyList(), "会话已过期，请重新登录")
        runCatching {
            val reply = executeWithFailover("/api/account/hosts") { url ->
                Request.Builder()
                    .url(url)
                    .header("Cookie", sessionCookie)
                    .header("Accept", "application/json")
                    .header("User-Agent", "QuayBot")
                    .get()
                    .build()
            }
            val parsed = QuayRemoteModels.parseHostsResponse(reply.body)
            if (reply.code !in 200..299 && parsed.ok) {
                parsed.copy(ok = false, error = "HTTP ${reply.code}")
            } else {
                parsed
            }
        }.getOrElse { e ->
            QuayRemoteModels.HostsResult(false, "", "", emptyList(), e.message ?: "网络请求失败")
        }
    }
}
