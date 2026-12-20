package com.dsh.remote.feedback

import android.content.Context
import android.os.Build
import java.io.File
import java.security.SecureRandom

/**
 * Android 侧的本机反馈服务器生命周期管理：
 * - 服务器在首次发送反馈时懒启动，监听 127.0.0.1 随机端口；
 * - 反馈落盘到 `filesDir/feedback/feedback.jsonl`，重启 App 后仍可读取；
 * - 返回的 endpoint 只在本机回环地址使用，随机 Token 仅保存在进程内存。
 */
object LocalFeedbackRuntime {
    private val lock = Any()

    @Volatile
    private var server: LocalFeedbackServer? = null

    @Volatile
    private var endpoint: LocalFeedbackEndpoint? = null

    fun ensureStarted(context: Context): LocalFeedbackEndpoint = synchronized(lock) {
        endpoint?.let { if (server != null) return it }
        val app = context.applicationContext
        val store = LocalFeedbackStore(File(File(app.filesDir, "feedback"), "feedback.jsonl"))
        val token = generateToken()
        val srv = LocalFeedbackServer(store, token).also { it.start() }
        val ep = LocalFeedbackEndpoint(port = srv.port, token = token)
        server = srv
        endpoint = ep
        ep
    }

    fun submit(
        context: Context,
        category: String?,
        text: String,
        contact: String? = null,
    ): Result<String> = runCatching {
        val app = context.applicationContext
        val ep = ensureStarted(app)
        val draft = FeedbackDraft(
            category = category,
            text = text,
            contact = contact,
            appVersion = appVersionName(app),
            device = listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .trim(),
            createdAt = System.currentTimeMillis(),
        )
        LocalFeedbackClient.submit(ep, draft).getOrThrow()
    }

    fun stop() {
        synchronized(lock) {
            runCatching { server?.stop() }
            server = null
            endpoint = null
        }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun appVersionName(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
}
