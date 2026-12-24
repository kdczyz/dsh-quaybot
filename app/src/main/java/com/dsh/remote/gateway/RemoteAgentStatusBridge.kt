package com.dsh.remote.gateway

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.dsh.remote.island.ActivityTrace
import com.dsh.remote.island.ApprovalSeed
import com.dsh.remote.island.PlanStep
import com.dsh.remote.island.QuestionSeed
import com.dsh.remote.island.RunningSeed
import com.dsh.remote.notify.DshNotificationEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一的远端桌面 Agent 状态快照（供 Codex / Antigravity 控制器向全局 ViewModel / 通知 / 流体云 / 保活上报）。
 */
data class RemoteAgentLiveSnapshot(
    val hostId: String,
    val hostName: String,
    val kind: ConnectionKind,
    val connected: Boolean,
    val activeSessionId: String,
    val activeSessionTitle: String,
    val running: Boolean,
    val runningSessions: List<RunningSeed> = emptyList(),
    val approvals: List<ApprovalSeed> = emptyList(),
    val questions: List<QuestionSeed> = emptyList(),
    val planSteps: List<PlanStep> = emptyList(),
    val activity: ActivityTrace? = null,
)

/**
 * 多态流体云 / 通知栏一键动作回调接口（Codex / Antigravity / DSH 共享）。
 */
interface RemoteIslandActionHandler {
    fun handleApprove(eventId: String, approved: Boolean)
    fun handleAnswer(callId: String, questionId: String, optionIndex: Int)
    fun handleStop(sessionId: String)
    fun handleOpenSession(sessionId: String)
}

/**
 * 远端桌面控制器（Codex / Antigravity）向宿主环境发送系统事件（状态同步 + 通知推送）的回调。
 */
interface RemoteAgentHostCallbacks {
    fun onSnapshotChanged(snapshot: RemoteAgentLiveSnapshot, urgent: Boolean = false)
    fun onNotificationEvent(event: DshNotificationEvent)
    fun onClearSessionNotifications(sessionId: String)
}

/**
 * 轻量端到端延迟观测指标（展示在左侧边栏「连接设置」内，不占用聊天主屏）。
 */
data class RemoteLatencyMetrics(
    val lastSessionOpenMs: Long? = null,
    val lastSessionOpenFromCache: Boolean = false,
    val lastFirstTokenMs: Long? = null,
    val prewarmedCount: Int = 0,
) {
    fun formatSummary(): String? {
        val parts = mutableListOf<String>()
        lastSessionOpenMs?.let { ms ->
            val src = if (lastSessionOpenFromCache) "热缓存命中" else "远端拉取"
            parts += "切会话 ${ms}ms（$src）"
        }
        lastFirstTokenMs?.let { ms ->
            parts += "首字 ${ms}ms"
        }
        if (prewarmedCount > 0) {
            parts += "已预热 $prewarmedCount 个会话"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}

/**
 * 纯 Kotlin 线程安全多会话 L1 内存 LRU（单主机上限 [maxEntriesPerHost]），便于单测与复用于 [RemoteHostSnapshotCache]。
 */
internal class RemoteSessionMemoryLru<V>(
    private val maxEntriesPerHost: Int = 32,
) {
    private val lock = Any()
    private val byHost = HashMap<String, LinkedHashMap<String, V>>()

    fun get(hostId: String, sessionId: String): V? = synchronized(lock) {
        val map = byHost[hostId] ?: return null
        map[sessionId]
    }

    fun contains(hostId: String, sessionId: String): Boolean = synchronized(lock) {
        byHost[hostId]?.containsKey(sessionId) == true
    }

    fun put(hostId: String, sessionId: String, value: V) {
        synchronized(lock) {
            val map = byHost.getOrPut(hostId) {
                object : LinkedHashMap<String, V>(16, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
                        size > maxEntriesPerHost
                }
            }
            map[sessionId] = value
        }
    }

    fun remove(hostId: String, sessionId: String) {
        synchronized(lock) {
            byHost[hostId]?.remove(sessionId)
        }
    }

    fun clearHost(hostId: String) {
        synchronized(lock) {
            byHost.remove(hostId)
        }
    }

    fun sizeForHost(hostId: String): Int = synchronized(lock) {
        byHost[hostId]?.size ?: 0
    }
}

/**
 * 加密的远端主机本地多会话缓存（AES256-GCM Keystore 驱动，对标 DSH [SessionCache]）：
 * - 主机索引快照：保存最近会话列表与最后活跃会话指针，实现冷启动 / 切主机 0ms 秒开；
 * - 分会话两级缓存：L1 内存 LRU（每主机 32 个会话）+ L2 加密磁盘缓存（每主机 30 个会话），
 *   切换历史会话 0ms 秒开无白屏，后台静默增量补齐。
 */
class RemoteHostSnapshotCache(private val context: Context) {
    companion object {
        const val MAX_MEMORY_SESSIONS_PER_HOST = 32
        const val MAX_DISK_SESSIONS_PER_HOST = 30
        const val MAX_MESSAGES_PER_SESSION = 160
        const val MAX_MESSAGE_TEXT_CHARS = 24_000
    }

    @Serializable
    data class CachedSessionItem(
        val id: String,
        val title: String,
        val cwd: String = "",
        val updatedAt: Long = 0L,
        val archived: Boolean = false,
        val pinned: Boolean = false,
        val status: String = "",
        val model: String? = null,
        val reasoningEffort: String? = null,
        val projectId: String? = null,
    )

    @Serializable
    data class CachedMessageItem(
        val id: String,
        val role: String,
        val text: String = "",
        val title: String? = null,
        val detail: String? = null,
        val toolName: String? = null,
        val failed: Boolean = false,
    )

    @Serializable
    data class SessionTranscriptSnapshot(
        val version: Int = 2,
        val sessionId: String,
        val cwd: String = "",
        val savedAt: Long = System.currentTimeMillis(),
        val hasMoreHistory: Boolean = false,
        val olderCursor: String? = null,
        val messages: List<CachedMessageItem> = emptyList(),
    )

    @Serializable
    data class HostSnapshot(
        val version: Int = 1,
        val savedAt: Long = System.currentTimeMillis(),
        val activeSessionId: String? = null,
        val activeCwd: String? = null,
        val sessions: List<CachedSessionItem> = emptyList(),
        val messages: List<CachedMessageItem> = emptyList(),
    )

    private val dir = File(context.filesDir, "remote_host_cache").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val memory = ConcurrentHashMap<String, HostSnapshot>()
    private val sessionMemory = RemoteSessionMemoryLru<SessionTranscriptSnapshot>(MAX_MEMORY_SESSIONS_PER_HOST)

    private val masterKey: MasterKey by lazy {
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    }

    private fun safeName(raw: String): String = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun fileFor(hostId: String): File = File(dir, "${safeName(hostId)}.enc.json")

    private fun sessionDirFor(hostId: String): File =
        File(dir, "${safeName(hostId)}_sessions").apply { mkdirs() }

    private fun sessionFileFor(hostId: String, sessionId: String): File =
        File(sessionDirFor(hostId), "${safeName(sessionId)}.enc.json")

    private fun encrypted(file: File): EncryptedFile = EncryptedFile.Builder(
        context, file, masterKey, EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
    ).build()

    fun load(hostId: String): HostSnapshot? {
        if (hostId.isBlank()) return null
        memory[hostId]?.let { return it }
        val f = fileFor(hostId)
        if (!f.exists()) return null
        val text = runCatching {
            encrypted(f).openFileInput().use { it.readBytes().decodeToString() }
        }.getOrNull() ?: return null
        val decoded = runCatching { json.decodeFromString<HostSnapshot>(text) }.getOrNull()?.also {
            memory[hostId] = it
        } ?: return null
        // 向后兼容旧版单会话快照：同时回填进 L1 分会话缓存，确保冷启动切回该会话同样 0ms 命中
        val activeId = decoded.activeSessionId
        if (!activeId.isNullOrBlank() && decoded.messages.isNotEmpty() && !sessionMemory.contains(hostId, activeId)) {
            sessionMemory.put(
                hostId,
                activeId,
                SessionTranscriptSnapshot(
                    sessionId = activeId,
                    cwd = decoded.activeCwd.orEmpty(),
                    savedAt = decoded.savedAt,
                    messages = decoded.messages,
                ),
            )
        }
        return decoded
    }

    fun save(hostId: String, snapshot: HostSnapshot) {
        if (hostId.isBlank()) return
        val trimmed = snapshot.copy(
            savedAt = System.currentTimeMillis(),
            sessions = snapshot.sessions.take(200),
            messages = snapshot.messages.takeLast(MAX_MESSAGES_PER_SESSION),
        )
        memory[hostId] = trimmed
        val activeId = trimmed.activeSessionId
        if (!activeId.isNullOrBlank() && trimmed.messages.isNotEmpty()) {
            sessionMemory.put(
                hostId,
                activeId,
                SessionTranscriptSnapshot(
                    sessionId = activeId,
                    cwd = trimmed.activeCwd.orEmpty(),
                    savedAt = trimmed.savedAt,
                    messages = trimmed.messages,
                ),
            )
        }
        val encoded = runCatching { json.encodeToString(trimmed) }.getOrNull() ?: return
        val f = fileFor(hostId)
        runCatching {
            if (f.exists()) f.delete()
            encrypted(f).openFileOutput().use { it.write(encoded.encodeToByteArray()) }
        }
    }

    /** 仅查 L1 内存热缓存（同步 0ms，主线程安全）。 */
    fun loadSessionFromMemory(hostId: String, sessionId: String): SessionTranscriptSnapshot? {
        if (hostId.isBlank() || sessionId.isBlank()) return null
        return sessionMemory.get(hostId, sessionId)
    }

    /** 先查 L1 内存热缓存，未命中则读 L2 加密磁盘缓存并回填 L1。 */
    fun loadSession(hostId: String, sessionId: String): SessionTranscriptSnapshot? {
        if (hostId.isBlank() || sessionId.isBlank()) return null
        sessionMemory.get(hostId, sessionId)?.let { return it }
        val f = sessionFileFor(hostId, sessionId)
        if (!f.exists()) return null
        val text = runCatching {
            encrypted(f).openFileInput().use { it.readBytes().decodeToString() }
        }.getOrNull() ?: return null
        return runCatching { json.decodeFromString<SessionTranscriptSnapshot>(text) }.getOrNull()?.also {
            sessionMemory.put(hostId, sessionId, it)
        }
    }

    fun hasSessionInMemory(hostId: String, sessionId: String): Boolean =
        hostId.isNotBlank() && sessionId.isNotBlank() && sessionMemory.contains(hostId, sessionId)

    /** 仅写入 L1 内存热缓存（用于高频流式期间免写盘）。 */
    fun putSessionInMemory(hostId: String, snapshot: SessionTranscriptSnapshot) {
        if (hostId.isBlank() || snapshot.sessionId.isBlank()) return
        val trimmed = trimSessionSnapshot(snapshot)
        sessionMemory.put(hostId, trimmed.sessionId, trimmed)
    }

    /** 写入 L1 内存热缓存并加密持久化到 L2 磁盘（自动按最旧修改时间淘汰超出上限的文件）。 */
    fun saveSession(hostId: String, snapshot: SessionTranscriptSnapshot) {
        if (hostId.isBlank() || snapshot.sessionId.isBlank()) return
        val trimmed = trimSessionSnapshot(snapshot)
        sessionMemory.put(hostId, trimmed.sessionId, trimmed)
        val encoded = runCatching { json.encodeToString(trimmed) }.getOrNull() ?: return
        val f = sessionFileFor(hostId, trimmed.sessionId)
        runCatching {
            if (f.exists()) f.delete()
            encrypted(f).openFileOutput().use { it.write(encoded.encodeToByteArray()) }
            evictExcessSessionFiles(sessionDirFor(hostId), MAX_DISK_SESSIONS_PER_HOST)
        }
    }

    fun deleteSession(hostId: String, sessionId: String) {
        if (hostId.isBlank() || sessionId.isBlank()) return
        sessionMemory.remove(hostId, sessionId)
        runCatching { sessionFileFor(hostId, sessionId).delete() }
    }

    fun clear(hostId: String) {
        memory.remove(hostId)
        sessionMemory.clearHost(hostId)
        runCatching { fileFor(hostId).delete() }
        runCatching { sessionDirFor(hostId).deleteRecursively() }
    }

    private fun trimSessionSnapshot(snapshot: SessionTranscriptSnapshot): SessionTranscriptSnapshot =
        snapshot.copy(
            savedAt = System.currentTimeMillis(),
            messages = snapshot.messages.takeLast(MAX_MESSAGES_PER_SESSION).map { m ->
                m.copy(
                    text = m.text.take(MAX_MESSAGE_TEXT_CHARS),
                    detail = m.detail?.take(4_000),
                )
            },
        )
}

/** 纯文件淘汰工具：保留最近修改的 [maxFiles] 个 `.enc.json` 文件，超出则删最旧。 */
internal fun evictExcessSessionFiles(dir: File, maxFiles: Int) {
    if (maxFiles <= 0 || !dir.isDirectory) return
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".enc.json") } ?: return
    if (files.size <= maxFiles) return
    files.sortedByDescending { it.lastModified() }
        .drop(maxFiles)
        .forEach { runCatching { it.delete() } }
}
