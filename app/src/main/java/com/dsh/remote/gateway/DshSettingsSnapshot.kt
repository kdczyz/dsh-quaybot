package com.dsh.remote.gateway

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * DSH 设置页投影与 Schemastery schema 解析器。
 *
 * 线协议来自 `settings/describe`（`@deepseek-ai/dsh-api-settings-controller`）：
 * - writable / hasDocument
 * - namespaces[]：ns / autoGenerate / schema ({ uid, refs }) / value / base / user / applies / secrets / revision
 */
object DshSettingsSnapshot {
    /**
     * 外观档位归一：只有 light / dark / system 合法，其它（含 null、空串、大小写差异、脏值）
     * 一律回落到「跟随系统」，保证界面不会停在一个既不浅色也不深色的灰态上。
     */
    fun normalizeAppearance(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "light" -> "light"
        "dark" -> "dark"
        else -> "system"
    }

    /**
     * 外观合并策略（纯函数，可单测）：
     * - 服务端没有该键（serverAppearance == null）：完全用本地。
     * - 服务端值自上轮同步以来发生了变化：说明用户在桌面端改过，采纳服务端。
     * - 服务端值与上轮一致：说明只是旧值回声，保留本机用户的选择（否则「跟随系统」会被旧值反复改回去）。
     */
    fun mergeAppearance(
        localAppearance: String?,
        serverAppearance: String?,
        lastServerSeen: String?,
    ): String {
        val local = normalizeAppearance(localAppearance)
        val server = serverAppearance?.let { normalizeAppearance(it) } ?: return local
        val seen = lastServerSeen?.let { normalizeAppearance(it) }
        return if (server != seen) server else local
    }

    /**
     * 存量外观值的一次性迁移（纯函数）：
     * 0.1.9 及更早把「浅色」写成了默认值，老用户因此永远跟不上系统深浅色切换。
     * 只有「从没存过」或「存的还是那个默认浅色」才改成跟随系统；已显式选 dark / system 的一律不动。
     */
    fun migrateLegacyAppearance(raw: String?): String =
        when (raw?.trim()?.lowercase()) {
            null, "", "light" -> "system"
            else -> normalizeAppearance(raw)
        }

    data class SecretSlot(val path: List<String>, val set: Boolean)

    data class SchemaField(
        val key: String,
        val path: List<String>,
        val type: String, // boolean / number / integer / string / union / object / array / dict / const / unknown
        val description: String = "",
        val role: String = "",
        val defaultValue: JsonElement? = null,
        val min: Double? = null,
        val max: Double? = null,
        val step: Double? = null,
        val constValue: JsonElement? = null,
        val enumOptions: List<String> = emptyList(),
        val children: Map<String, SchemaField> = emptyMap(),
        val deprecated: Boolean = false,
        val experimental: Boolean = false,
    ) {
        val isSecret: Boolean get() = role.equals("secret", ignoreCase = true)
    }

    enum class TabSection(val id: String, val label: String) {
        GENERAL("general", "通用设置"),
        MODELS("models", "模型"),
        PLUGINS("plugins", "内置插件"),
        PRESETS("presets", "Agent 预设"),
    }

    /** DSH 官方「通用设置」聚合偏好（来自 `ui-theme`/`ui-chat`/`ui-settings`/`ui-conversation`/`permission-presets`/`locale`/`session-log-deepseek`/`agent-preset-registry`）。 */
    data class UiPreferences(
        val appearance: String = "system",           // light / dark / system（默认跟随系统）
        val fontSize: Int = 14,                     // 10..22
        val codeFontSize: Int = 12,                 // 10..16
        val terminalFontSize: Int = 13,             // 10..20
        val textFontFamily: String = "",
        val transcriptView: String = "partial",     // hidden / partial / all（旧四档读入归一到新三档）
        val collapseTiming: String = "completion",  // completion / next-input
        val foldedReplies: String = "all",          // all / final
        val performanceUsage: String = "detailed",  // compact / detailed
        val showCodeView: Boolean = true,
        val busyEnter: String = "queue",            // queue / steer
        val defaultPermission: String = "workspace-write",
        val language: String = "zh",                // zh / en
        val uploadSessionLog: Boolean = false,
        val defaultPreset: String = "standard",
    )

    /**
     * Agent 轨迹展示三档：`hidden`（不展示）/ `partial`（展示部分）/ `all`（全部展示）。
     *
     * 旧四档 `compact` / `standard` / `detailed` / `verbose` 及别名读入归一到 `partial`，
     * 旧 `hidden` 归一到新 `hidden`（同样保留点开查看全部轨迹）；未知值按默认档 `partial`。
     * 读 Host 快照、读本地缓存、写回设置三处共用同一口径。
     */
    fun normalizeTranscriptView(raw: String?): String = when (raw) {
        "hidden" -> "hidden"
        "partial", "all" -> raw
        "compact", "standard", "detailed", "verbose", "expanded", "normal" -> "partial"
        else -> "partial"
    }

    fun extractUiPreferences(settings: Value?): UiPreferences {
        if (settings == null) return UiPreferences()
        val theme = settings.find("ui-theme")?.value
        val chat = settings.find("ui-chat")?.value
        val devTools = (settings.find("ui-settings") ?: settings.find("developer-tools"))?.value
        val conv = settings.find("ui-conversation")?.value
        val perm = (settings.find("permission") ?: settings.find("permission-presets"))?.value
        val loc = settings.find("locale")?.value
        val logUp = settings.find("session-log-deepseek")?.value
        val preset = settings.find("agent-preset-registry")?.value

        val appearance = normalizeAppearance(theme.str("preference"))
        val rawTranscript = chat.str("transcriptView")
        val transcriptView = normalizeTranscriptView(rawTranscript)
        val collapseTiming = chat.str("collapseTiming")?.takeIf { it == "completion" || it == "next-input" } ?: "completion"
        val foldedReplies = chat.str("foldedReplies")?.takeIf { it == "all" || it == "final" } ?: "all"
        val perfUsage = chat.str("performanceUsage")?.takeIf { it == "compact" || it == "detailed" } ?: "detailed"
        val busyEnter = conv.str("busyEnter")?.takeIf { it == "queue" || it == "steer" } ?: "queue"
        val rawLang = loc.str("preference") ?: "zh"

        return UiPreferences(
            appearance = appearance,
            fontSize = (theme.num("fontSize")?.toInt() ?: 14).coerceIn(10, 22),
            codeFontSize = (theme.num("codeFontSize")?.toInt() ?: 12).coerceIn(10, 20),
            terminalFontSize = (theme.num("terminalFontSize")?.toInt() ?: 13).coerceIn(10, 20),
            textFontFamily = theme.str("textFontFamily").orEmpty(),
            transcriptView = transcriptView,
            collapseTiming = collapseTiming,
            foldedReplies = foldedReplies,
            performanceUsage = perfUsage,
            showCodeView = devTools.bool("enabled") ?: true,
            busyEnter = busyEnter,
            defaultPermission = perm.str("defaultPreset")?.takeIf { it.isNotBlank() } ?: "workspace-write",
            language = rawLang,
            uploadSessionLog = logUp.bool("enabled") ?: false,
            defaultPreset = preset.str("selectedDefault")?.takeIf { it.isNotBlank() }
                ?: preset.str("default")?.takeIf { it.isNotBlank() }
                ?: "standard",
        )
    }

    data class Namespace(
        val ns: String,
        val displayName: String,
        val autoGenerate: Boolean,
        val applies: String,
        val revision: Long,
        val secrets: List<SecretSlot>,
        val value: JsonObject,
        val base: JsonObject?,
        val user: JsonObject?,
        val rootSchema: SchemaField? = null,
        val section: TabSection = classifySection(ns),
    )

    data class Value(
        val writable: Boolean,
        val hasDocument: Boolean,
        val namespaces: List<Namespace>,
        val updatedAt: Long = System.currentTimeMillis(),
    ) {
        fun find(ns: String): Namespace? = namespaces.firstOrNull { it.ns == ns }

        /** DSH 官方 `ui-conversation.busyEnter`（排队发送 queue / 插话发送 steer）。 */
        fun busyEnterMode(): String? =
            find("ui-conversation")?.value?.str("busyEnter")?.takeIf { it == "queue" || it == "steer" }

        /** DSH 官方 `permission.defaultPreset`（兼容旧 `permission-presets`）。 */
        fun defaultPermissionPreset(): String? =
            (find("permission") ?: find("permission-presets"))
                ?.value?.str("defaultPreset")?.takeIf { it.isNotBlank() }
    }

    fun parse(value: JsonElement): Value {
        if (value !is JsonObject) return Value(false, false, emptyList())
        val writable = value.bool("writable") ?: false
        val hasDocument = value.bool("hasDocument") ?: false
        val namespaces = (value["namespaces"] as? JsonArray).orEmpty().mapNotNull { raw ->
            val o = raw as? JsonObject ?: return@mapNotNull null
            val ns = o.str("ns").orEmpty()
            if (ns.isBlank()) return@mapNotNull null
            val parsedSchema = parseRootSchema(o["schema"])
            Namespace(
                ns = ns,
                displayName = friendlyName(ns),
                autoGenerate = o.bool("autoGenerate") ?: false,
                applies = o.str("applies") ?: "live",
                revision = o.num("revision")?.toLong() ?: 0L,
                secrets = (o["secrets"] as? JsonArray).orEmpty().mapNotNull { s ->
                    val so = s as? JsonObject ?: return@mapNotNull null
                    val path = (so["path"] as? JsonArray).orEmpty().mapNotNull { p ->
                        runCatching { p.jsonPrimitive.content }.getOrNull()
                    }
                    if (path.isEmpty()) null else SecretSlot(path, so.bool("set") ?: false)
                },
                value = o["value"] as? JsonObject ?: JsonObject(emptyMap()),
                base = o["base"] as? JsonObject,
                user = o["user"] as? JsonObject,
                rootSchema = parsedSchema,
                section = classifySection(ns),
            )
        }
        return Value(writable, hasDocument, namespaces)
    }

    /** 解析 Schemastery 序列化格式 `{ uid, refs: { "id": { type, meta, dict, list, inner, value } } }`。 */
    internal fun parseRootSchema(raw: JsonElement?): SchemaField? {
        val obj = raw as? JsonObject ?: return null
        val uid = obj["uid"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        val refs = obj["refs"] as? JsonObject
        if (uid != null && refs != null) {
            return resolveRef(uid, refs, key = "", path = emptyList(), depth = 0)
        }
        return resolveNode(obj, refs, key = "", path = emptyList(), depth = 0)
    }

    private fun resolveRef(
        uid: String,
        refs: JsonObject,
        key: String,
        path: List<String>,
        depth: Int,
    ): SchemaField? {
        if (depth > 8) return null
        val node = refs[uid] as? JsonObject ?: return null
        return resolveNode(node, refs, key, path, depth)
    }

    private fun resolveNode(
        node: JsonObject,
        refs: JsonObject?,
        key: String,
        path: List<String>,
        depth: Int,
    ): SchemaField {
        val type = node.str("type") ?: "unknown"
        val meta = node["meta"] as? JsonObject
        val desc = meta.str("description") ?: ""
        val role = meta.str("role") ?: ""
        val defaultVal = meta?.get("default")
        val min = meta?.num("min")
        val max = meta?.num("max")
        val step = meta?.num("step")
        val badges = (meta?.get("badges") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject).str("text")
        }

        if (type == "object") {
            val dict = node["dict"] as? JsonObject ?: JsonObject(emptyMap())
            val children = linkedMapOf<String, SchemaField>()
            for ((k, v) in dict) {
                val childPath = path + k
                val child = when {
                    v is JsonPrimitive && refs != null -> resolveRef(v.content, refs, k, childPath, depth + 1)
                    v is JsonObject -> resolveNode(v, refs, k, childPath, depth + 1)
                    else -> null
                }
                if (child != null) children[k] = child
            }
            return SchemaField(
                key = key,
                path = path,
                type = type,
                description = desc,
                role = role,
                defaultValue = defaultVal,
                children = children,
                deprecated = "deprecated" in badges,
                experimental = "experimental" in badges,
            )
        }

        if (type == "union") {
            val listArr = node["list"] as? JsonArray ?: JsonArray(emptyList())
            val enumOpts = mutableListOf<String>()
            var resolvedType = "union"
            for (entry in listArr) {
                val sub = when {
                    entry is JsonPrimitive && refs != null -> resolveRef(entry.content, refs, key, path, depth + 1)
                    entry is JsonObject -> resolveNode(entry, refs, key, path, depth + 1)
                    else -> null
                }
                if (sub != null) {
                    if (sub.type == "const" && sub.constValue is JsonPrimitive) {
                        enumOpts += sub.constValue.content
                    } else if (sub.type != "null" && resolvedType == "union") {
                        resolvedType = sub.type
                    }
                }
            }
            return SchemaField(
                key = key,
                path = path,
                type = if (enumOpts.isNotEmpty()) "union" else resolvedType,
                description = desc,
                role = role,
                defaultValue = defaultVal,
                min = min,
                max = max,
                step = step,
                enumOptions = enumOpts,
                deprecated = "deprecated" in badges,
                experimental = "experimental" in badges,
            )
        }

        return SchemaField(
            key = key,
            path = path,
            type = type,
            description = desc,
            role = role,
            defaultValue = defaultVal,
            min = min,
            max = max,
            step = step,
            constValue = node["value"],
            deprecated = "deprecated" in badges,
            experimental = "experimental" in badges,
        )
    }

    fun classifySection(ns: String): TabSection = when {
        ns in setOf(
            "settings", "ui-conversation", "permission", "permission-presets", "developer-tools",
            "i18n", "locale", "ui-theme", "ui-chat",
        ) || ns.startsWith("session-log") || ns.startsWith("ui-settings") ||
            ns.contains("account") -> TabSection.GENERAL
        ns.startsWith("llm") || ns.contains("default-model") -> TabSection.MODELS
        ns == "agent-preset-registry" -> TabSection.PRESETS
        else -> TabSection.PLUGINS
    }

    /** 常见 ns → 中文设置分类；未知 ns 原样显示，避免编造名称。 */
    private fun friendlyName(ns: String): String = when {
        ns.equals("ui-theme", true) -> "外观与字体"
        ns.equals("ui-chat", true) -> "对话展示方式"
        ns.equals("ui-conversation", true) -> "发送与队列"
        ns.equals("ui-settings", true) -> "界面工作视图"
        ns.equals("permission", true) || ns.equals("permission-presets", true) -> "默认权限模式"
        ns.equals("developer-tools", true) -> "代码工作视图"
        ns.equals("locale", true) -> "语言设置"
        ns.equals("session-log-deepseek", true) -> "对话日志上传"
        ns.equals("llm-deepseek", true) -> "DeepSeek 官方接口"
        ns.equals("llm-deepseek-account", true) -> "DeepSeek 账号模型"
        ns.equals("llm-pi-ai", true) -> "第三方与自定义模型"
        ns.equals("agent-default-model", true) -> "默认模型配置"
        ns.equals("deepseek-account", true) -> "DeepSeek 账号"
        ns.equals("onboarding-settings", true) || ns.equals("account-onboarding", true) -> "账号引导"
        ns.equals("agent-preset-registry", true) -> "Agent 预设"
        ns.equals("agent-loop", true) -> "智能体执行循环"
        ns.equals("agent-instructions", true) -> "工作区指令加载"
        ns.equals("subagent", true) -> "子智能体协作"
        ns.equals("subagent-model-selection", true) -> "子智能体可用模型"
        ns.equals("shell", true) -> "终端环境"
        ns.equals("web-search", true) -> "网页搜索"
        ns.equals("web-fetch", true) -> "网页读取"
        ns.equals("plugin-manager", true) -> "插件管理"
        ns.equals("mcp-manager", true) -> "MCP 扩展服务"
        ns.equals("api-gateway", true) -> "远程网关服务"
        ns.equals("settings", true) -> "基础通用设置"
        else -> ns
    }

    /** 常见插件模块名或字段 key 的全中文友好翻译（确保设置页零代码感）。 */
    fun localizedPluginTitle(moduleName: String, serverTitle: String): String {
        if (serverTitle.isNotBlank() && serverTitle != moduleName) return serverTitle
        val bare = moduleName.substringAfterLast('/').removePrefix("dsh-")
        return when (bare) {
            "persona" -> "智能体角色设定"
            "agent-instructions" -> "工作区指令加载"
            "time-context" -> "时间感知"
            "tool-bash", "bash-local", "bash-sandbox" -> "终端命令工具"
            "tool-fs", "tool-fs-search" -> "文件读写与检索"
            "tool-str-replace-editor" -> "精准文本编辑"
            "tool-ask-user" -> "交互提问卡片"
            "tool-todo" -> "任务清单管理"
            "tool-goal" -> "长期目标追踪"
            "tool-jobs" -> "后台任务管理"
            "tool-schedule" -> "定时自动化任务"
            "tool-subagent", "tool-subagent-control", "subagent" -> "子智能体调度"
            "tool-agent-team", "agent-team" -> "多智能体团队"
            "tool-web", "web-search-deepseek", "web-fetch-http" -> "网页搜索与抓取"
            "tool-skill" -> "扩展技能加载"
            "tool-office", "office-kit" -> "办公文档处理"
            "tool-present" -> "结果可视化呈现"
            "tool-workflow", "workflow-ptc" -> "编程工作流调度"
            "system-prompt" -> "系统提示词装配"
            "memory", "session-memory" -> "上下文与历史检索"
            "mcp-manager" -> "扩展协议工具管理"
            "plugin-manager" -> "内置扩展管理"
            "permission-presets" -> "安全权限控制"
            "user-approval" -> "工具越权审批"
            "user-questions" -> "用户确认与提问"
            "action-cards" -> "交互行动卡片"
            "deliverables" -> "成果与文件交付"
            "session-log-deepseek" -> "会话日志记录"
            "llm-deepseek", "llm-deepseek-account", "llm-pi-ai" -> "模型接口适配"
            else -> friendlyName(bare)
        }
    }

    fun localizedFieldLabel(key: String): String = when (key) {
        "preference" -> "当前选择"
        "enabled" -> "启用"
        "fontSize" -> "字号大小"
        "codeFontSize" -> "代码字号"
        "terminalFontSize" -> "终端字号"
        "textFontFamily" -> "正文字体"
        "codeFontFamily" -> "代码字体"
        "terminalFontFamily" -> "终端字体"
        "transcriptView" -> "工作步骤展示"
        "collapseTiming" -> "工作步骤收起时机"
        "foldedReplies" -> "收起后显示的回复"
        "performanceUsage" -> "性能与用量"
        "linkOpening" -> "链接打开方式"
        "busyEnter" -> "繁忙时的发送行为"
        "defaultPreset" -> "新会话默认权限"
        "selectedDefault", "default" -> "新任务默认预设"
        "model" -> "默认模型"
        "provider" -> "模型提供方"
        "baseURL", "baseUrl" -> "接口地址"
        "apiKey", "token", "secret" -> "访问密钥"
        "apiKeyEnv" -> "密钥凭据"
        "maxSteps" -> "最大执行步数"
        "maxDepth" -> "最大嵌套深度"
        "maxTurns" -> "最大轮次"
        "timeout", "timeoutMs" -> "超时时间"
        "policy" -> "执行策略"
        "mode" -> "运行模式"
        "searchBilling" -> "搜索计费方式"
        "fetchBilling" -> "网页获取计费方式"
        else -> key
    }

    fun localizedOptionLabel(opt: String): String = when (opt) {
        "light" -> "浅色"
        "dark" -> "深色"
        "system" -> "跟随系统"
        "zh" -> "简体中文"
        "en" -> "英文"
        "hidden" -> "不展示"
        "partial" -> "展示部分"
        "all" -> "全部展示"
        "compact", "standard", "detailed", "verbose" -> "展示部分"
        "completion" -> "回答结束后"
        "next-input" -> "下次有新消息时"
        "final" -> "仅最终回答（工具记录合并为一条）"
        "sidebar" -> "应用内侧栏"
        "new-tab" -> "默认浏览器"
        "queue" -> "排队发送"
        "steer" -> "立即插话"
        "read-only" -> "只读访问"
        "workspace-write" -> "工作区内修改"
        "danger-full-access" -> "完全权限"
        "auto" -> "自动按风险审批"
        "ask" -> "每次询问授权"
        "never" -> "禁止询问（自动拒绝）"
        "ptc" -> "批量编程模式"
        "minimal" -> "极简模式"
        "cordis" -> "创造模式"
        else -> opt
    }

    /** 从 DSH value 中找第一个可读标量，供摘要展示。 */
    fun summary(ns: Namespace, keys: List<String>): String? {
        for (key in keys) {
            val v = ns.value[key] ?: continue
            scalar(v)?.let { return it }
        }
        return null
    }

    fun scalar(v: JsonElement?): String? = when (v) {
        is JsonPrimitive -> when {
            v.isString -> v.content.takeIf { it.isNotEmpty() }
            else -> v.content
        }
        is JsonArray -> v.joinToString(", ") { scalar(it) ?: "•" }.takeIf { it.isNotBlank() }
        is JsonObject -> v.entries.take(3).joinToString(", ") { (k, value) ->
            "$k=${scalar(value) ?: "…"}"
        }.takeIf { it.isNotBlank() }
        else -> null
    }

    data class DirtySettingOp(
        val ns: String,
        val path: List<String>,
        val op: String, // "set" | "unset"
        val value: JsonElement? = null,
    )

    /** 在本地设置快照中按路径做不可变乐观更新（供并发快点时保底状态不回跳）。 */
    fun withUpdatedValue(
        settings: Value?,
        ns: String,
        path: List<String>,
        newValue: JsonElement,
        bumpRevision: Boolean = false,
    ): Value? {
        if (settings == null || path.isEmpty()) return settings
        val updatedNamespaces = settings.namespaces.map { item ->
            if (item.ns != ns) item
            else item.copy(
                value = setJsonPath(item.value, path, newValue),
                user = setJsonPath(item.user ?: JsonObject(emptyMap()), path, newValue),
                revision = if (bumpRevision) item.revision + 1 else item.revision,
            )
        }
        return settings.copy(namespaces = updatedNamespaces, updatedAt = System.currentTimeMillis())
    }

    /** 在本地设置快照中按路径移除键值（`unset` 乐观投影）。 */
    fun withUnsetValue(
        settings: Value?,
        ns: String,
        path: List<String>,
        bumpRevision: Boolean = false,
    ): Value? {
        if (settings == null || path.isEmpty()) return settings
        val updatedNamespaces = settings.namespaces.map { item ->
            if (item.ns != ns) item
            else item.copy(
                value = unsetJsonPath(item.value, path),
                user = item.user?.let { u -> unsetJsonPath(u, path).takeIf { it.isNotEmpty() } },
                revision = if (bumpRevision) item.revision + 1 else item.revision,
            )
        }
        return settings.copy(namespaces = updatedNamespaces, updatedAt = System.currentTimeMillis())
    }

    /**
     * 方案二（局部更新 + 脏数据保护）：
     * 网关返回或推送全量快照时，仅覆盖未处于 `syncingKeys` / 待防抖队列中的字段；
     * 仍在同步中的字段继续保留用户刚点的本地值，防止 A 响应覆盖尚未生效的 B。
     */
    fun mergePreservingDirty(
        serverSnapshot: Value,
        dirtyOps: Collection<DirtySettingOp>,
    ): Value {
        if (dirtyOps.isEmpty()) return serverSnapshot
        var merged = serverSnapshot
        for (dirty in dirtyOps) {
            if (dirty.path.isEmpty()) continue
            val resolvedNs = when (dirty.ns) {
                "permission", "permission-presets" ->
                    merged.find("permission")?.ns ?: merged.find("permission-presets")?.ns ?: dirty.ns
                "ui-settings", "developer-tools" ->
                    merged.find("ui-settings")?.ns ?: merged.find("developer-tools")?.ns ?: dirty.ns
                else -> dirty.ns
            }
            merged = if (dirty.op == "unset") {
                withUnsetValue(merged, resolvedNs, dirty.path, bumpRevision = false) ?: merged
            } else if (dirty.value != null) {
                withUpdatedValue(merged, resolvedNs, dirty.path, dirty.value, bumpRevision = false) ?: merged
            } else {
                merged
            }
        }
        return merged
    }

    private fun setJsonPath(obj: JsonObject, path: List<String>, newValue: JsonElement): JsonObject {
        val key = path.first()
        val nextChild = if (path.size == 1) {
            newValue
        } else {
            val existing = obj[key] as? JsonObject ?: JsonObject(emptyMap())
            setJsonPath(existing, path.drop(1), newValue)
        }
        val mutable = obj.toMutableMap()
        mutable[key] = nextChild
        return JsonObject(mutable)
    }

    private fun unsetJsonPath(obj: JsonObject, path: List<String>): JsonObject {
        val key = path.first()
        val mutable = obj.toMutableMap()
        if (path.size == 1) {
            mutable.remove(key)
        } else {
            val existing = obj[key] as? JsonObject ?: return obj
            mutable[key] = unsetJsonPath(existing, path.drop(1))
        }
        return JsonObject(mutable)
    }

    private fun JsonObject?.str(key: String): String? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

    private fun JsonObject?.bool(key: String): Boolean? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.booleanOrNull }.getOrNull() }

    private fun JsonObject?.num(key: String): Double? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.doubleOrNull }.getOrNull() }
}
