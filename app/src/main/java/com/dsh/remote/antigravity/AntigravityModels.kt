package com.dsh.remote.antigravity

import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.MessageAttachment
import com.dsh.remote.gateway.RemoteLatencyMetrics
import com.dsh.remote.gateway.normalizeWorkspaceCwd
import com.dsh.remote.ssh.RemoteConnectionPhase
import com.dsh.remote.ssh.RemoteFileListing
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToInt

/** Antigravity 侧别名：复用统一的工作区路径归一化。 */
fun normalizeAntigravityCwd(raw: String, home: String = ""): String = normalizeWorkspaceCwd(raw, home)

/**
 * 从 `workspaces` 数组选主工作区：优先带 git 根的仓库目录，其次非 home 目录，最后首个有效路径。
 * CLI / 官方远程会话会同时带多个 workspace（home + 项目目录），直接取 [0] 会把会话挂到 home 或附加目录。
 */
internal fun primaryWorkspaceCwd(workspaces: List<JsonObject>, home: String = ""): String {
    val entries = workspaces.mapNotNull { ws ->
        val raw = ws.agsStr("workspaceFolderAbsoluteUri")
            ?: ws.agsStr("gitRootAbsoluteUri")
            ?: return@mapNotNull null
        val cwd = normalizeAntigravityCwd(raw, home)
        if (cwd.isEmpty()) return@mapNotNull null
        val hasGit = !ws.agsStr("gitRootAbsoluteUri").isNullOrBlank() ||
            (ws.agsObj("repository")?.isNotEmpty() == true)
        cwd to hasGit
    }
    val cleanHome = normalizeAntigravityCwd(home)
    return entries.firstOrNull { it.second }?.first
        ?: entries.firstOrNull { it.first != cleanHome }?.first
        ?: entries.firstOrNull()?.first
        ?: ""
}

/** 从 `GetCascadeTrajectory` 响应里取 metadata 工作区（CLI 会话只在单条轨迹接口里带 workspace）。 */
internal fun trajectoryMetadataCwd(response: JsonObject, home: String = ""): String {
    val metadata = response.agsObj("trajectory")?.agsObj("metadata")
    val workspaces = metadata?.agsArr("workspaces")?.agsObjects().orEmpty()
    val fromWorkspaces = primaryWorkspaceCwd(workspaces, home)
    if (fromWorkspaces.isNotBlank()) return fromWorkspaces
    val uris = metadata?.agsArr("workspaceUris").orEmpty()
        .mapNotNull { normalizeAntigravityCwd(it.ags().orEmpty(), home) }
        .filter { it.isNotEmpty() }
    val cleanHome = normalizeAntigravityCwd(home)
    return uris.firstOrNull { it != cleanHome } ?: uris.firstOrNull().orEmpty()
}

/** Antigravity 远端传输通道模式。 */
enum class AntigravityTransportMode(val label: String) {
    /** 直接挂载远端运行中的 Antigravity Desktop Hub (`hub_*.json`)，内存级实时同步。 */
    DESKTOP_HUB("桌面 Hub 实时同步"),
    /** 挂载/拉起远端常驻 `language_server` (`ls_<hash>.json`)，共享桌面数据目录。 */
    PERSISTENT_LS("桌面常驻守护进程"),
    /** 经 QuayRemote 网关同局域网 E2EE 直连宿主机 `agent-bridge`。 */
    GATEWAY_LAN("网关 · 局域网直连"),
    /** 经 QuayRemote 多中继 E2EE v2 隧道连接宿主机 `agent-bridge`。 */
    GATEWAY_RELAY("网关 · 中继 E2EE"),
    /** 远端无 `language_server` 时降级使用 `agy acp` CLI（仅 SSH 模式）。 */
    ACP_FALLBACK("CLI ACP 兼容降级"),
}

data class AntigravityConnectionInfo(
    val agentName: String = "Antigravity Language Server",
    val version: String = "",
    val userAgent: String = "",
    val transportMode: AntigravityTransportMode = AntigravityTransportMode.DESKTOP_HUB,
    val httpPort: Int = 0,
    val appDataDir: String = "antigravity",
    val remoteHome: String = "",
    val notice: String? = null,
)

/** Antigravity 单个模型支持的思考档位（来自 `groupedModels.supportedThinkingLevels`）。 */
data class AntigravityThinkingLevel(
    val suffix: String,
    val displayName: String,
)

/** 同一基础模型下的具体思考档位变体；[modelToken] 为发送请求使用的模型标识。 */
data class AntigravityModelVariant(
    val suffix: String,
    val modelId: String,
    val modelToken: String,
    val label: String = "",
    val quotaInfo: AntigravityQuotaInfo? = null,
)

/** 模型配置自带的配额快照（`ClientModelConfig.quotaInfo`）。 */
data class AntigravityQuotaInfo(
    val remainingFraction: Double? = null,
    val resetTime: String = "",
)

/** 配额窗口（五小时 / 每周）。 */
data class AntigravityQuotaBucket(
    val bucketId: String = "",
    val displayName: String = "",
    val description: String = "",
    val window: String = "",
    val remainingFraction: Double? = null,
    val resetTime: String = "",
    val disabled: Boolean = false,
) {
    val remainingPercent: Int?
        get() = remainingFraction?.let {
            (it.coerceIn(0.0, 1.0) * 100.0).roundToInt().coerceIn(0, 100)
        }

    fun isFiveHourBucket(): Boolean =
        window.equals("5h", ignoreCase = true) ||
            bucketId.equals("5h", ignoreCase = true) ||
            bucketId.endsWith("-5h", ignoreCase = true)

    fun isWeeklyBucket(): Boolean =
        window.equals("weekly", ignoreCase = true) ||
            bucketId.equals("weekly", ignoreCase = true) ||
            bucketId.endsWith("-weekly", ignoreCase = true)
}

/** 同一配额组内的模型共享五小时与每周额度。 */
data class AntigravityQuotaGroup(
    val displayName: String = "",
    val description: String = "",
    val buckets: List<AntigravityQuotaBucket> = emptyList(),
)

data class AntigravityQuotaSummary(
    val groups: List<AntigravityQuotaGroup> = emptyList(),
    val description: String = "",
)

data class AntigravityModelCatalog(
    val models: List<AntigravityModel> = emptyList(),
    val quota: AntigravityQuotaSummary? = null,
    val defaultModelId: String? = null,
)

data class AntigravitySelection(
    val modelId: String,
    val thinkingSuffix: String?,
)

data class AntigravityModel(
    val id: String,
    val name: String,
    val description: String = "",
    val isDefault: Boolean = false,
    val thinkingLevels: List<AntigravityThinkingLevel> = emptyList(),
    val variants: List<AntigravityModelVariant> = emptyList(),
    val defaultThinkingSuffix: String? = null,
    val quotaGroupName: String = "",
    val fiveHourRemainingPercent: Int? = null,
    val weeklyRemainingPercent: Int? = null,
    val fiveHourDisabled: Boolean = false,
    val weeklyDisabled: Boolean = false,
) {
    /** 解析当前模型在指定思考档位下应发送的变体模型标识。 */
    fun modelTokenFor(suffix: String?): String {
        val wanted = suffix?.takeIf { it.isNotBlank() }
        val variant = variants.firstOrNull { it.suffix == wanted }
            ?: variants.firstOrNull { it.suffix == defaultThinkingSuffix }
            ?: variants.firstOrNull()
        return variant?.modelToken?.takeIf { it.isNotBlank() }
            ?: variant?.modelId?.takeIf { it.isNotBlank() }
            ?: id
    }
}

data class AntigravityMode(
    val id: String,
    val name: String,
    val description: String = "",
)

data class AntigravitySkill(
    val name: String,
    val description: String = "",
    val isWorkflow: Boolean = false,
)

data class AntigravityArtifact(
    val name: String,
    val path: String,
    val sizeBytes: Long = 0L,
    val topicTitle: String = "",
)

data class AntigravitySessionSummary(
    val id: String,
    val cwd: String,
    val title: String,
    val updatedAt: Long,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val starred: Boolean = false,
    val runState: String = "",
    val projectId: String? = null,
)

data class AntigravitySessionInfo(
    val sessionId: String,
    val models: List<AntigravityModel> = emptyList(),
    val currentModelId: String? = null,
    val modes: List<AntigravityMode> = emptyList(),
    val currentModeId: String? = null,
)

data class AntigravityPermissionOption(
    val optionId: String,
    val name: String,
    val kind: String,
)

data class AntigravityApproval(
    val requestId: JsonElement,
    val sessionId: String,
    val toolCallId: String,
    val title: String,
    val detail: String,
    val options: List<AntigravityPermissionOption>,
    /** ConnectRPC 交互元数据（非 ACP 时用于 HandleCascadeUserInteraction）。 */
    val trajectoryId: String = "",
    val stepIndex: Int = -1,
    val interactionKind: String = "",
    val proposedCommand: String = "",
) {
    val stableId: String get() = if (stepIndex >= 0) "$sessionId:$stepIndex" else requestId.toString().trim('"')
}

enum class AntigravityRole {
    USER, ASSISTANT, REASONING, TOOL, ERROR, SYSTEM
}

data class AntigravityMessage(
    val id: String,
    val role: AntigravityRole,
    val text: String = "",
    val title: String? = null,
    val detail: String? = null,
    val toolName: String? = null,
    val running: Boolean = false,
    val failed: Boolean = false,
    val pending: Boolean = false,
    val attachments: List<MessageAttachment> = emptyList(),
    val stepIndex: Int = -1,
)

data class AntigravityUiState(
    val phase: RemoteConnectionPhase = RemoteConnectionPhase.DISCONNECTED,
    val connecting: Boolean = true,
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
    val transportMode: AntigravityTransportMode = AntigravityTransportMode.DESKTOP_HUB,
    val transportNotice: String? = null,
    val loadingSession: Boolean = false,
    val error: String? = null,
    val status: String = "准备连接",
    val sessions: List<AntigravitySessionSummary> = emptyList(),
    val activeSessionId: String? = null,
    val activeCwd: String? = null,
    val remoteHome: String = "",
    val messages: List<AntigravityMessage> = emptyList(),
    val running: Boolean = false,
    val runningStartedAtMs: Long? = null,
    val runningSessionIds: Set<String> = emptySet(),
    val queuedItems: List<LiveSession.QueuedMessageItem> = emptyList(),
    val todos: List<DshCards.Todo> = emptyList(),
    val approvals: List<AntigravityApproval> = emptyList(),
    val models: List<AntigravityModel> = emptyList(),
    val currentModelId: String? = null,
    val currentThinkingSuffix: String? = null,
    val modes: List<AntigravityMode> = emptyList(),
    val currentModeId: String? = null,
    val skills: List<AntigravitySkill> = emptyList(),
    val artifacts: List<AntigravityArtifact> = emptyList(),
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

// ---------------------------------------------------------------------
// Antigravity 模型目录：基础模型分组、思考档位与配额映射
// ---------------------------------------------------------------------

private const val QUOTA_GROUP_MODELS_MARKER = "Models within this group:"
private val THINKING_SUFFIX_ORDER = listOf("minimal", "low", "medium", "high", "xhigh")
private val THINKING_NAME_REGEX = Regex(
    """^(.*?)\s*\((Low|Medium|High|XHigh|Extra High|Minimal)\)\s*$""",
    RegexOption.IGNORE_CASE,
)
private val THINKING_ID_REGEX = Regex(
    """^(.*?)-(minimal|low|medium|high|xhigh)$""",
    RegexOption.IGNORE_CASE,
)

private data class RawAntigravityVariant(
    val order: Int,
    val modelId: String,
    val modelToken: String,
    val label: String,
    val description: String,
    val quotaInfo: AntigravityQuotaInfo?,
)

private data class FlatGroupAcc(
    val baseId: String,
    val baseName: String,
    val order: Int,
    val variants: MutableList<Pair<AntigravityModel, String>> = mutableListOf(),
    val displayNames: MutableMap<String, String> = mutableMapOf(),
)

internal fun canonicalAntigravityThinkingSuffix(raw: String): String =
    when (raw.trim().lowercase().replace(" ", "").replace("_", "")) {
        "minimal" -> "minimal"
        "low" -> "low"
        "medium", "med" -> "medium"
        "high" -> "high"
        "xhigh", "extrahigh" -> "xhigh"
        "none", "off" -> "off"
        else -> raw.trim().lowercase()
    }

internal fun localizeAntigravityThinkingName(suffix: String, serverName: String): String =
    when (canonicalAntigravityThinkingSuffix(suffix)) {
        "minimal" -> "极低"
        "low" -> "低"
        "medium" -> "中"
        "high" -> "高"
        "xhigh" -> "超高"
        "none", "off" -> "关闭"
        else -> serverName.ifBlank { suffix }
    }

internal fun pickAntigravityDefaultThinkingSuffix(
    levels: List<AntigravityThinkingLevel>,
): String? {
    if (levels.isEmpty()) return null
    return levels.firstOrNull { it.suffix.equals("high", ignoreCase = true) }?.suffix
        ?: levels.firstOrNull { it.suffix.equals("medium", ignoreCase = true) }?.suffix
        ?: levels[levels.size / 2].suffix
}

/** 解析 `RetrieveUserQuotaSummary`；兼容语言服务器外层 `{"response": {...}}` 包装。 */
internal fun parseAntigravityQuotaSummary(root: JsonObject?): AntigravityQuotaSummary {
    val obj = root?.agsObj("response") ?: root ?: return AntigravityQuotaSummary()
    val groups = obj.agsArr("groups")?.agsObjects().orEmpty().mapNotNull { groupObj ->
        val buckets = groupObj.agsArr("buckets")?.agsObjects().orEmpty().map { bucketObj ->
            AntigravityQuotaBucket(
                bucketId = bucketObj.agsStr("bucketId").orEmpty(),
                displayName = bucketObj.agsStr("displayName").orEmpty(),
                description = bucketObj.agsStr("description").orEmpty(),
                window = bucketObj.agsStr("window").orEmpty(),
                remainingFraction = bucketObj.agsDouble("remainingFraction"),
                resetTime = bucketObj.agsStr("resetTime").orEmpty(),
                disabled = bucketObj.agsBool("disabled") == true,
            )
        }
        if (buckets.isEmpty()) {
            null
        } else {
            AntigravityQuotaGroup(
                displayName = groupObj.agsStr("displayName").orEmpty(),
                description = groupObj.agsStr("description").orEmpty(),
                buckets = buckets,
            )
        }
    }
    return AntigravityQuotaSummary(
        groups = groups,
        description = obj.agsStr("description").orEmpty(),
    )
}

internal fun parseQuotaGroupModelNames(description: String): List<String> {
    val idx = description.indexOf(QUOTA_GROUP_MODELS_MARKER, ignoreCase = true)
    if (idx < 0) return emptyList()
    val tail = description.substring(idx + QUOTA_GROUP_MODELS_MARKER.length)
    val listText = tail.split(Regex("""\.\s+"""), limit = 2).first()
    return listText
        .split(',')
        .map { it.trim().trimEnd('.') }
        .filter { it.isNotEmpty() }
}

internal fun matchAntigravityQuotaGroup(
    model: AntigravityModel,
    groups: List<AntigravityQuotaGroup>,
): AntigravityQuotaGroup? {
    val modelName = model.name.trim()
    if (modelName.isNotEmpty()) {
        groups.firstOrNull { group ->
            parseQuotaGroupModelNames(group.description).any { hint ->
                hint.equals(modelName, ignoreCase = true) ||
                    modelName.startsWith(hint, ignoreCase = true) ||
                    hint.startsWith(modelName, ignoreCase = true)
            }
        }?.let { return it }
    }
    val key = "${model.id} ${model.name}".lowercase()
    return when {
        key.contains("gemini") || key.contains("orchestrator") ->
            groups.firstOrNull { group ->
                group.buckets.any { it.bucketId.startsWith("gemini", ignoreCase = true) } ||
                    group.displayName.contains("gemini", ignoreCase = true)
            } ?: groups.firstOrNull()
        key.contains("claude") || key.contains("gpt") || key.contains("3p") ->
            groups.firstOrNull { group ->
                group.buckets.any { it.bucketId.startsWith("3p", ignoreCase = true) } ||
                    group.displayName.contains("claude", ignoreCase = true) ||
                    group.displayName.contains("gpt", ignoreCase = true)
            } ?: groups.lastOrNull()
        else -> groups.firstOrNull()
    }
}

internal fun applyAntigravityQuota(
    models: List<AntigravityModel>,
    quota: AntigravityQuotaSummary?,
): List<AntigravityModel> {
    if (quota == null || quota.groups.isEmpty()) return models
    return models.map { model ->
        val group = matchAntigravityQuotaGroup(model, quota.groups) ?: return@map model
        val fiveHour = group.buckets.firstOrNull { it.isFiveHourBucket() }
        val weekly = group.buckets.firstOrNull { it.isWeeklyBucket() }
        model.copy(
            quotaGroupName = group.displayName,
            fiveHourRemainingPercent = fiveHour?.remainingPercent,
            weeklyRemainingPercent = weekly?.remainingPercent,
            fiveHourDisabled = fiveHour?.disabled == true,
            weeklyDisabled = weekly?.disabled == true,
        )
    }
}

/**
 * 解析 `GetCascadeModelConfigData` 与配额摘要：
 * - 用 `groupedModels` 把「模型 × 思考档位」的多条 `clientModelConfigs` 收成基础模型；
 * - 每个基础模型保留自己的 `supportedThinkingLevels` 与变体映射；
 * - 未被 `groupedModels` 收录的变体（如 Orchestrator）保持为独立模型。
 */
internal fun parseAntigravityModelCatalog(
    config: JsonObject?,
    quota: AntigravityQuotaSummary? = null,
): AntigravityModelCatalog {
    if (config == null) return AntigravityModelCatalog(emptyList(), quota, null)

    val rawVariants = config.agsArr("clientModelConfigs")?.agsObjects().orEmpty()
        .mapIndexedNotNull { index, obj ->
            val modelOrAlias = obj.agsObj("modelOrAlias")
            val token = modelOrAlias?.agsStr("model")?.takeIf { it.isNotBlank() }
                ?: modelOrAlias?.agsStr("alias")?.takeIf { it.isNotBlank() }
            val modelId = obj.agsStr("modelId")?.takeIf { it.isNotBlank() }
                ?: token
                ?: obj.agsStr("label")?.takeIf { it.isNotBlank() }
                ?: return@mapIndexedNotNull null
            val label = obj.agsStr("label")?.takeIf { it.isNotBlank() } ?: modelId
            val description = obj.agsStr("description")?.takeIf { it.isNotBlank() }
                ?: obj.agsStr("tagDescription").orEmpty()
            RawAntigravityVariant(
                order = index,
                modelId = modelId,
                modelToken = token ?: modelId,
                label = label,
                description = description,
                quotaInfo = obj.agsObj("quotaInfo")?.let { qi ->
                    AntigravityQuotaInfo(
                        remainingFraction = qi.agsDouble("remainingFraction"),
                        resetTime = qi.agsStr("resetTime").orEmpty(),
                    )
                },
            )
        }
    if (rawVariants.isEmpty()) return AntigravityModelCatalog(emptyList(), quota, null)

    val defaultOverride = config.agsObj("defaultOverrideModelConfig")
        ?.agsObj("modelOrAlias")
    val defaultToken = (defaultOverride?.agsStr("model") ?: defaultOverride?.agsStr("alias"))
        ?.takeIf { it.isNotBlank() }

    val groupedModels = config.agsObj("groupedModels")
    if (groupedModels == null || groupedModels.isEmpty()) {
        val flat = rawVariants.map { raw ->
            AntigravityModel(
                id = raw.modelId,
                name = raw.label,
                description = raw.description,
                isDefault = raw.modelToken == defaultToken || raw.modelId == defaultToken,
            )
        }
        val grouped = applyAntigravityQuota(groupFlatAntigravityModels(flat), quota)
        return AntigravityModelCatalog(
            models = grouped,
            quota = quota,
            defaultModelId = grouped.firstOrNull { it.isDefault }?.id,
        )
    }

    val usedTokens = mutableSetOf<String>()
    val built = mutableListOf<Pair<Int, AntigravityModel>>()

    groupedModels.entries.forEach { (baseId, element) ->
        val groupObj = element as? JsonObject ?: return@forEach
        val displayName = groupObj.agsStr("displayName")?.takeIf { it.isNotBlank() } ?: baseId
        val levelsRaw = groupObj.agsArr("supportedThinkingLevels")?.agsObjects().orEmpty()
            .mapNotNull { levelObj ->
                val suffix = levelObj.agsStr("thinkingSuffix")?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val serverDisplay = levelObj.agsStr("thinkingDisplayName")
                    ?.takeIf { it.isNotBlank() } ?: suffix
                suffix to serverDisplay
            }
        if (levelsRaw.isEmpty()) return@forEach
        val groupDefaultSuffix = groupObj.agsStr("defaultThinkingSuffix")
            ?.takeIf { it.isNotBlank() }

        val variants = mutableListOf<AntigravityModelVariant>()
        val variantOrders = mutableListOf<Int>()
        levelsRaw.forEach { (suffix, serverDisplay) ->
            val match = rawVariants.firstOrNull { raw ->
                raw.modelId.equals("$baseId-$suffix", ignoreCase = true) ||
                    raw.label.equals("$displayName ($serverDisplay)", ignoreCase = true) ||
                    raw.label.equals("$displayName ($suffix)", ignoreCase = true) ||
                    (raw.modelId.startsWith("$baseId-", ignoreCase = true) &&
                        raw.modelId.endsWith("-$suffix", ignoreCase = true))
            } ?: return@forEach
            if (!usedTokens.add(match.modelToken)) return@forEach
            variantOrders += match.order
            variants += AntigravityModelVariant(
                suffix = suffix,
                modelId = match.modelId,
                modelToken = match.modelToken,
                label = match.label,
                quotaInfo = match.quotaInfo,
            )
        }
        if (variants.isEmpty()) return@forEach

        val thinkingLevels = variants.map { variant ->
            val serverDisplay = levelsRaw.firstOrNull { it.first == variant.suffix }?.second
                ?: variant.suffix
            AntigravityThinkingLevel(
                suffix = variant.suffix,
                displayName = localizeAntigravityThinkingName(variant.suffix, serverDisplay),
            )
        }
        val defaultVariant = variants.firstOrNull {
            it.modelToken == defaultToken || it.modelId == defaultToken
        }
        val defaultSuffix = groupDefaultSuffix?.takeIf { s ->
            variants.any { it.suffix == s }
        } ?: defaultVariant?.suffix ?: pickAntigravityDefaultThinkingSuffix(thinkingLevels)
        val firstRaw = rawVariants.firstOrNull { it.modelToken == variants.first().modelToken }
        built += (variantOrders.minOrNull() ?: Int.MAX_VALUE) to AntigravityModel(
            id = baseId,
            name = displayName,
            description = firstRaw?.description.orEmpty(),
            isDefault = defaultVariant != null,
            thinkingLevels = thinkingLevels,
            variants = variants,
            defaultThinkingSuffix = defaultSuffix,
        )
    }

    // 未进入 groupedModels 的模型（如 Orchestrator）保持独立可选。
    rawVariants.forEach { raw ->
        if (raw.modelToken in usedTokens) return@forEach
        built += raw.order to AntigravityModel(
            id = raw.modelId,
            name = raw.label,
            description = raw.description,
            isDefault = raw.modelToken == defaultToken || raw.modelId == defaultToken,
            variants = listOf(
                AntigravityModelVariant(
                    suffix = "",
                    modelId = raw.modelId,
                    modelToken = raw.modelToken,
                    label = raw.label,
                    quotaInfo = raw.quotaInfo,
                ),
            ),
        )
    }

    val models = applyAntigravityQuota(
        built.sortedBy { it.first }.map { it.second },
        quota,
    )
    return AntigravityModelCatalog(
        models = models,
        quota = quota,
        defaultModelId = models.firstOrNull { it.isDefault }?.id,
    )
}

/**
 * 兼容 `ListAvailableModels` / `agy models` 的扁平模型列表：
 * 把 `Gemini Neon (High)`、`gemini-4-neon-high` 等按基础模型收拢，
 * 思考档位放入模型自身的 `thinkingLevels`。
 */
internal fun groupFlatAntigravityModels(rawModels: List<AntigravityModel>): List<AntigravityModel> {
    if (rawModels.isEmpty()) return emptyList()

    val groups = LinkedHashMap<String, FlatGroupAcc>()
    val standalone = mutableListOf<Pair<Int, AntigravityModel>>()
    rawModels.forEachIndexed { index, raw ->
        val nameMatch = THINKING_NAME_REGEX.matchEntire(raw.name.trim())
        val idMatch = THINKING_ID_REGEX.matchEntire(raw.id.trim())
        val rawSuffix = nameMatch?.groupValues?.get(2) ?: idMatch?.groupValues?.get(2)
        val suffix = rawSuffix?.let { canonicalAntigravityThinkingSuffix(it) }
        if (suffix == null || suffix == "off") {
            standalone += index to raw
            return@forEachIndexed
        }
        val baseName = nameMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: raw.name.trim()
        val baseId = idMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: raw.id.removeSuffix("-$suffix")
        val acc = groups.getOrPut(baseId.lowercase()) {
            FlatGroupAcc(baseId = baseId, baseName = baseName, order = index)
        }
        acc.variants += raw to suffix
        acc.displayNames[suffix] = rawSuffix ?: suffix
    }

    val out = mutableListOf<Pair<Int, AntigravityModel>>()
    groups.values.forEach { acc ->
        val ordered = acc.variants.sortedBy { (_, suffix) ->
            THINKING_SUFFIX_ORDER.indexOf(suffix).let { if (it >= 0) it else Int.MAX_VALUE }
        }
        val levels = ordered.map { (_, suffix) ->
            AntigravityThinkingLevel(
                suffix = suffix,
                displayName = localizeAntigravityThinkingName(
                    suffix,
                    acc.displayNames[suffix] ?: suffix,
                ),
            )
        }
        val variants = ordered.map { (raw, suffix) ->
            AntigravityModelVariant(
                suffix = suffix,
                modelId = raw.id,
                modelToken = raw.id,
                label = raw.name,
            )
        }
        out += acc.order to AntigravityModel(
            id = acc.baseId,
            name = acc.baseName,
            description = ordered.firstOrNull()?.first?.description.orEmpty(),
            isDefault = ordered.any { it.first.isDefault },
            thinkingLevels = levels,
            variants = variants,
            defaultThinkingSuffix = pickAntigravityDefaultThinkingSuffix(levels),
        )
    }
    standalone.forEach { out += it }
    return out.sortedBy { it.first }.map { it.second }
}

/**
 * 把服务端返回的模型标识（基础 id / 变体 token / 字符串 modelId / label）
 * 归一为「基础模型 + 思考档位」。
 */
internal fun resolveAntigravitySelection(
    models: List<AntigravityModel>,
    rawModelId: String?,
    preferredSuffix: String? = null,
): AntigravitySelection? {
    val raw = rawModelId?.takeIf { it.isNotBlank() } ?: return null
    val preferred = preferredSuffix?.takeIf { it.isNotBlank() }
    models.firstOrNull { it.id == raw }?.let { model ->
        val suffix = preferred?.takeIf { s -> model.thinkingLevels.any { it.suffix == s } }
            ?: model.defaultThinkingSuffix
            ?: model.thinkingLevels.firstOrNull()?.suffix
        return AntigravitySelection(model.id, suffix)
    }
    for (model in models) {
        val variant = model.variants.firstOrNull {
            it.modelToken == raw || it.modelId == raw || it.label == raw
        }
        if (variant != null) {
            return AntigravitySelection(
                modelId = model.id,
                thinkingSuffix = variant.suffix.ifBlank { model.defaultThinkingSuffix },
            )
        }
    }
    models.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.let { model ->
        return AntigravitySelection(
            modelId = model.id,
            thinkingSuffix = preferred ?: model.defaultThinkingSuffix,
        )
    }
    return null
}
