package com.dsh.remote.net

import okhttp3.CookieJar
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.util.concurrent.TimeUnit

/**
 * UI 侧静态资源（账号头像、站点 favicon）共用的 HTTP 连接池。
 *
 * 业务 RPC / E2EE / WebSocket 仍走各自的专用 client，避免把会话 Cookie、
 * Host fence 或证书策略混进公开图片请求。
 */
object QuayHttpPool {
    const val AVATAR_MAX_BYTES: Int = 2 * 1024 * 1024
    const val FAVICON_MAX_BYTES: Int = 256 * 1024

    private val stripCredentialHeaders = Interceptor { chain ->
        val cleaned = chain.request().newBuilder()
            .removeHeader("Cookie")
            .removeHeader("Authorization")
            .removeHeader("Proxy-Authorization")
            .build()
        chain.proceed(cleaned)
    }

    /** 共享连接池与 Dispatcher；本身不带 Cookie / Auth。 */
    val shared: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 8
            },
        )
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .addInterceptor(stripCredentialHeaders)
        .build()

    /**
     * 从共享池派生独立 client：继续复用连接池，但 Cookie / Auth 头保持隔离。
     * 超时可按头像 / favicon 场景收紧。
     */
    fun isolated(
        connectTimeoutSec: Long = 8,
        readTimeoutSec: Long = 10,
        callTimeoutSec: Long = 15,
    ): OkHttpClient = shared.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .writeTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .callTimeout(callTimeoutSec, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    fun isAllowedHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val scheme = trimmed.substringBefore("://", missingDelimiterValue = "")
            .lowercase()
        return scheme == "http" || scheme == "https"
    }

    fun fetchBytes(
        client: OkHttpClient,
        url: String,
        maxBytes: Int,
        userAgent: String? = null,
    ): ByteArray? {
        if (!isAllowedHttpUrl(url) || maxBytes <= 0) return null
        val request = Request.Builder()
            .url(url)
            .apply { if (!userAgent.isNullOrBlank()) header("User-Agent", userAgent) }
            .build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val finalUrl = resp.request.url
            if (finalUrl.scheme != "http" && finalUrl.scheme != "https") return@use null
            resp.body?.readBytesCapped(maxBytes)
        }
    }
}

internal fun ResponseBody.readBytesCapped(maxBytes: Int): ByteArray? {
    val declared = contentLength()
    if (declared > maxBytes) return null
    val source = source()
    val buffer = okio.Buffer()
    var total = 0L
    while (true) {
        val read = source.read(buffer, 8_192)
        if (read == -1L) break
        total += read
        if (total > maxBytes) return null
    }
    return buffer.readByteArray()
}
