package com.dsh.remote.hermes

import kotlinx.serialization.json.JsonElement

data class HermesConnectionInfo(
    val version: String = "",
    val routeLabel: String = "",
    val isLan: Boolean = false,
    val transportMode: String = "",
)

data class HermesSessionSummary(
    val id: String,
    val title: String,
    val preview: String,
    val updatedAt: Long,
    val source: String = "",
    val messageCount: Int = 0,
    val model: String = "",
    val running: Boolean = false,
    val profile: String = "",
    val archived: Boolean = false,
    val pinned: Boolean = false,
    val cwd: String = "",
    val projectId: String = "",
)

data class HermesSessionOpen(
    val sessionId: String,
    val messages: List<JsonElement> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
    val cwd: String? = null,
    val running: Boolean = false,
    val revision: Long = 0,
    val generation: Long = 0,
    val reasoningEffort: String? = null,
    val title: String? = null,
    val approvalMode: String? = null,
)

/** model.options 返回的单个 provider：slug 是回传给 Hermes 的唯一标识。 */
data class HermesModelProvider(
    val slug: String,
    val name: String,
    val models: List<String>,
    val isCurrent: Boolean = false,
)

/** projects.tree 里的工作区（Hermes Project）：用于左侧分组与新建会话选择。 */
data class HermesWorkspace(
    val id: String,
    val name: String,
    val path: String = "",
    val sessionIds: List<String> = emptyList(),
    val archived: Boolean = false,
    /** 该工作区在所有 profile 下的目录（主目录 + repo 目录），用于把会话归到工作区。 */
    val paths: List<String> = emptyList(),
)

data class HermesProfile(
    val name: String,
    val displayName: String = "",
    val model: String = "",
    val provider: String = "",
)

data class HermesModelCatalog(
    val model: String = "",
    val provider: String = "",
    val providers: List<HermesModelProvider> = emptyList(),
)

data class HermesApproval(
    val requestId: JsonElement,
    val approvalId: String,
    val title: String,
    val detail: String,
    val choices: List<String>,
    /** 网关事件型审批（approval.request）没有 JSON-RPC 请求 id，用 RPC approval.respond 回传。 */
    val eventBased: Boolean = false,
    val sessionId: String = "",
    val generation: Long = 0,
)

enum class HermesRole {
    USER, ASSISTANT, REASONING, TOOL, ERROR, SYSTEM
}

data class HermesMessage(
    val id: String,
    val role: HermesRole,
    val text: String = "",
    val title: String? = null,
    val detail: String? = null,
    /** DSH 轨迹归类用的工具标识（如 bash / read / apply_patch）。 */
    val toolName: String? = null,
    val running: Boolean = false,
    val failed: Boolean = false,
    val pending: Boolean = false,
)

data class HermesUiState(
    val connecting: Boolean = true,
    val connected: Boolean = false,
    val loadingSession: Boolean = false,
    val error: String? = null,
    val status: String = "准备连接",
    val sessions: List<HermesSessionSummary> = emptyList(),
    val activeSessionId: String? = null,
    val messages: List<HermesMessage> = emptyList(),
    val running: Boolean = false,
    val approvals: List<HermesApproval> = emptyList(),
    val model: String? = null,
    val provider: String? = null,
    val cwd: String? = null,
    val version: String? = null,
    val revision: Long = 0,
    val generation: Long = 0,
    val reasoningEffort: String? = null,
    val defaultModel: String? = null,
    val defaultProvider: String? = null,
    val modelProviders: List<HermesModelProvider> = emptyList(),
    val modelsError: String? = null,
    val slashCommands: List<Pair<String, String>> = emptyList(),
    val approvalMode: String = "",
    val workspaces: List<HermesWorkspace> = emptyList(),
    val profiles: List<HermesProfile> = emptyList(),
    val hostDirectoryListing: com.dsh.remote.gateway.LiveSession.HostDirectoryListing? = null,
    val hostDirectoryLoading: Boolean = false,
    val hostDirectoryError: String? = null,
)
