package com.dsh.remote.codex

import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.MessageAttachment
import com.dsh.remote.gateway.RemoteLatencyMetrics
import com.dsh.remote.ssh.RemoteConnectionPhase
import com.dsh.remote.ssh.RemoteFileListing
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Codex 远端传输通道模式。 */
enum class CodexTransportMode(val label: String) {
    /** 官方桌面版协议：共享 ~/.codex/app-server-control/ unix:// 守护进程 + app-server proxy WS。 */
    DESKTOP_SHARED_PROXY("桌面共享通道"),
    /** 经 QuayRemote 网关同局域网 E2EE 直连宿主机 `agent-bridge`。 */
    GATEWAY_LAN("网关 · 局域网直连"),
    /** 经 QuayRemote 多中继 E2EE v2 隧道连接宿主机 `agent-bridge`。 */
    GATEWAY_RELAY("网关 · 中继 E2EE"),
    /** 旧版 CLI 兼容降级：独立 ws://127.0.0.1:<port> + capability-token。 */
    LEGACY_TCP_WS("旧版 CLI 兼容"),
}

/** Codex app-server 握手后的连接信息。 */
data class CodexConnectionInfo(
    val userAgent: String = "",
    val codexHome: String = "",
    val version: String = "",
    val transportMode: CodexTransportMode = CodexTransportMode.DESKTOP_SHARED_PROXY,
    val daemonReused: Boolean = false,
    val codexBin: String = "",
    val remoteHome: String = "",
    /** 当复用运行中的桌面守护进程且用户配了 codexEnv 时的提示信息。 */
    val notice: String? = null,
)

/** 远端 app-server 返回的会话摘要。 */
data class CodexThreadSummary(
    val id: String,
    val preview: String,
    val cwd: String,
    val updatedAt: Long,
    val model: String?,
    val reasoningEffort: String? = null,
    val projectId: String? = null,
    val status: String,
    val archived: Boolean = false,
    val pinned: Boolean = false,
)

/** Codex 打开/新建会话后的线程信息。 */
data class CodexOpenedThread(
    val id: String,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val permissionPreset: String? = null,
    val status: String = "",
)

/** Codex 模型目录条目（来自 app-server `model/list`）。 */
data class CodexModel(
    val id: String,
    val displayName: String,
    val description: String = "",
    val efforts: List<CodexEffort> = emptyList(),
    val defaultEffort: String? = null,
    val isDefault: Boolean = false,
)

data class CodexEffort(
    val id: String,
    val description: String = "",
)

/** Codex 工作区（项目）文件夹，来自 app-server `project/list`。 */
data class CodexProject(
    val id: String,
    val name: String,
    val roots: List<String> = emptyList(),
)

/** Codex Skill 条目（来自 `skills/list`）。 */
data class CodexSkill(
    val name: String,
    val description: String = "",
    val path: String = "",
)

/** Codex 产物 / Diff 条目（来自 `turn/diff/updated` 或 `gitDiffToRemote`）。 */
data class CodexDiffArtifact(
    val path: String,
    val diff: String,
    val kind: String = "modified",
)

enum class CodexRole {
    USER, ASSISTANT, REASONING, TOOL, ERROR, SYSTEM
}

data class CodexMessage(
    val id: String,
    val role: CodexRole,
    val text: String = "",
    val title: String? = null,
    val detail: String? = null,
    val toolName: String? = null,
    val running: Boolean = false,
    val failed: Boolean = false,
    val pending: Boolean = false,
    val attachments: List<MessageAttachment> = emptyList(),
)

data class CodexApproval(
    val requestId: JsonElement,
    val method: String,
    val title: String,
    val detail: String,
    val command: String? = null,
    val permissionsJson: JsonElement? = null,
    val threadId: String = "",
) {
    val stableId: String get() = requestId.toString().trim('"')
}

data class CodexThreadSnapshot(
    val items: List<JsonObject>,
    val hasActiveTurn: Boolean = false,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
)

data class CodexQuestionRequest(
    val requestId: JsonElement,
    val card: DshCards.Card,
    val isSecretByQuestionId: Map<String, Boolean> = emptyMap(),
    val threadId: String = "",
) {
    val stableId: String get() = requestId.toString().trim('"')
}

data class CodexUiState(
    val phase: RemoteConnectionPhase = RemoteConnectionPhase.DISCONNECTED,
    val connecting: Boolean = true,
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
    val transportMode: CodexTransportMode = CodexTransportMode.DESKTOP_SHARED_PROXY,
    val daemonReused: Boolean = false,
    val transportNotice: String? = null,
    val error: String? = null,
    val status: String = "准备连接",
    val threads: List<CodexThreadSummary> = emptyList(),
    val projects: List<CodexProject> = emptyList(),
    val models: List<CodexModel> = emptyList(),
    val skills: List<CodexSkill> = emptyList(),
    val defaultModelId: String? = null,
    val activeThreadId: String? = null,
    val activeCwd: String? = null,
    val remoteHome: String = "",
    val messages: List<CodexMessage> = emptyList(),
    val hasMoreHistory: Boolean = false,
    val loadingOlderHistory: Boolean = false,
    val running: Boolean = false,
    val runningThreadIds: Set<String> = emptySet(),
    val pinnedThreadIds: Set<String> = emptySet(),
    val queuedItems: List<LiveSession.QueuedMessageItem> = emptyList(),
    val todos: List<DshCards.Todo> = emptyList(),
    val diffArtifacts: List<CodexDiffArtifact> = emptyList(),
    val usageStats: LiveSession.SessionUsageStats? = null,
    val approvals: List<CodexApproval> = emptyList(),
    val questions: List<CodexQuestionRequest> = emptyList(),
    val model: String? = null,
    val reasoningEffort: String? = null,
    val permissionPreset: String = "workspace-write",
    val version: String? = null,
    val hostDirectoryListing: LiveSession.HostDirectoryListing? = null,
    val hostDirectoryLoading: Boolean = false,
    val hostDirectoryError: String? = null,
    val remoteFiles: RemoteFileListing? = null,
    val remoteFilesLoading: Boolean = false,
    val remoteFilesError: String? = null,
    val terminalOutput: String = "",
    val terminalRunning: Boolean = false,
    val terminalError: String? = null,
    val ownSendEpoch: Long = 0L,
    val latencyMetrics: RemoteLatencyMetrics = RemoteLatencyMetrics(),
)
