package com.dsh.remote.gateway

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * DSH 官方对话页的「交互卡片」协议（一比一对接）。
 *
 * 卡片不是自定义 follow 事件，而是 DSH 的 **Session Projection**：
 * - `userQuestions` — `ask_user_question` 提问卡 / `plan-review` 计划审查卡
 * - `actionCards`   — `propose_action` 行动卡（含审批/安装/选择类）
 * - `approvalState` — 审批卡（工具调用需要授权时）
 * - `plan`          — 计划模式状态
 *
 * wire 形态（`session/projections` 返回的 `values.<key>`）：
 * - userQuestions: { active: [{callId, questions[], state}], settled: [{callId, answers[]}] }
 * - actionCards:   { proposals: {callId: {...}}, decisions: {callId: {...}} }
 *
 * 回答走 Typert Remote（`POST /api/userQuestions/answer` 等），参数与原版一致。
 */
object DshCards {

    /** 卡片的来源种类（决定渲染样式与可执行动作）。 */
    enum class Kind { QUESTION, PLAN_REVIEW, APPROVAL, ACTION_CARD, PLAN, TODO }

    /** 任务清单的一项（`todos` 投影的 wire 元素）。 */
    data class Todo(val content: String, val status: String) {
        val inProgress: Boolean get() = status == "in_progress"
        val completed: Boolean get() = status == "completed"
    }

    /** 长期目标状态（`goal` 投影、`/goal` 指令回执或 `goal` 上下文注入）。 */
    data class GoalState(
        val objective: String,
        val status: String = "active",
        val progress: String = "",
        val iteration: Int? = null,
        val maxIterations: Int? = null,
    ) {
        private val normalizedStatus: String get() = status.trim().lowercase()
        val isActive: Boolean get() = normalizedStatus in setOf("active", "running", "in_progress", "open")
        val isPaused: Boolean get() = normalizedStatus == "paused"
        val isCompleted: Boolean get() = normalizedStatus in setOf("completed", "done", "achieved", "finished")

        fun statusLabel(): String = when {
            isPaused -> "已暂停"
            isCompleted -> "已完成"
            normalizedStatus == "cancelled" || normalizedStatus == "canceled" -> "已取消"
            normalizedStatus == "failed" -> "已失败"
            else -> "进行中"
        }
    }

    /** 计划模式状态（`plan` 投影）。 */
    data class PlanModeState(
        val active: Boolean,
        val status: String = "",
        val summary: String = "",
    ) {
        fun statusLabel(): String = when (status.trim().lowercase()) {
            "awaiting-review", "pending-review", "pending" -> "待审查"
            "approved" -> "已批准"
            "drafting", "planning" -> "规划中"
            "executing", "active", "in_progress" -> "执行中"
            else -> "计划中"
        }
    }

    /** `/goal` 指令返回文本解析出的状态变更。 */
    sealed class GoalCommandUpdate {
        data class Set(val goal: GoalState) : GoalCommandUpdate()
        data object Cleared : GoalCommandUpdate()
        data object NoChange : GoalCommandUpdate()
    }

    /**
     * 解析 `todos` 投影（`TodoItem[] | null`）→ 任务清单。
     * 与官方对话页一致：整表快照，last-write-wins。
     */
    fun parseTodos(raw: kotlinx.serialization.json.JsonElement?): List<Todo> {
        val arr = raw as? JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val content = o.s("content")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Todo(content, o.s("status") ?: "pending")
        }
    }

    /**
     * 解析 `goal` 投影：兼容 `{ objective, status, progress, iteration, maxIterations }`
     * 及嵌套 `{ active: { ... } }` / `{ current: { ... } }` 形态。
     */
    fun parseGoal(raw: kotlinx.serialization.json.JsonElement?): GoalState? {
        val root = raw as? JsonObject ?: return null
        val o = (root["active"] as? JsonObject)
            ?: (root["current"] as? JsonObject)
            ?: (root["goal"] as? JsonObject)
            ?: root
        val statusRaw = (o.s("status") ?: o.s("state") ?: root.s("status") ?: "active").trim()
        val norm = statusRaw.lowercase()
        if (norm in setOf("none", "cleared", "idle", "off", "inactive", "deleted")) return null
        val objective = (o.s("objective")
            ?: o.s("text")
            ?: o.s("title")
            ?: o.s("goal")
            ?: o.s("description")
            ?: o.s("summary"))
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val progress = (o.s("progress") ?: o.s("note") ?: o.s("checkpoint") ?: "").trim()
        val iteration = o.intField("iteration", "round", "rounds", "step", "currentIteration")
        val maxIterations = o.intField("maxIterations", "maxRounds", "maxSteps", "limit")
        return GoalState(
            objective = objective,
            status = statusRaw.ifBlank { "active" },
            progress = progress,
            iteration = iteration,
            maxIterations = maxIterations,
        )
    }

    /** 解析 `plan` 投影（仅在计划模式实际处于激活态时返回非空）。 */
    fun parsePlanMode(raw: kotlinx.serialization.json.JsonElement?): PlanModeState? {
        val o = raw as? JsonObject ?: return null
        val statusRaw = (o.s("status") ?: o.s("state") ?: o.s("mode") ?: "").trim()
        val norm = statusRaw.lowercase()
        val enabledFlag = (o["active"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
            ?: (o["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        val active = when {
            enabledFlag == false -> false
            norm in setOf("off", "idle", "inactive", "none", "disabled", "cancelled", "canceled", "closed") -> false
            enabledFlag == true -> true
            norm in setOf("active", "on", "planning", "drafting", "awaiting-review", "pending-review", "pending", "approved", "executing", "in_progress") -> true
            else -> false
        }
        if (!active) return null
        val summary = (o.s("summary") ?: o.s("title") ?: o.s("description") ?: o.s("objective") ?: "").trim()
        return PlanModeState(
            active = true,
            status = statusRaw,
            summary = summary,
        )
    }

    /**
     * 解析 `/goal` 指令回执（例如 `Goal created\nStatus: active\nObjective: "..."`）
     * 以及命令参数，用于在服务端未下发 `values.goal` 投影时即时同步目标胶囊。
     */
    fun parseGoalFromCommandResult(
        commandLine: String,
        resultText: String,
        previous: GoalState? = null,
    ): GoalCommandUpdate {
        val trimmedLine = commandLine.trim()
        val parts = trimmedLine.split(Regex("\\s+"), limit = 3)
        val cmd = parts.getOrNull(0)?.lowercase().orEmpty()
        if (cmd != "/goal" && cmd != "/目标") return GoalCommandUpdate.NoChange

        val text = resultText.trim()
        val lower = text.lowercase()
        val sub = parts.getOrNull(1)?.lowercase().orEmpty()

        if (sub == "clear" || sub == "off" || sub == "reset" || sub == "cancel" ||
            lower.contains("goal cleared") || lower.contains("no active goal") ||
            lower.contains("goal removed") || lower.contains("goal deleted")
        ) {
            return GoalCommandUpdate.Cleared
        }

        val parsedObj = extractGoalObjectiveFromText(text)
        val statusMatch = Regex("""(?im)^status\s*:\s*([a-z_\-\s]+?)\s*$""").find(text)
        val progressMatch = Regex("""(?im)^progress\s*:\s*(.+)$""").find(text)
        val inferredStatus = when {
            statusMatch != null -> statusMatch.groupValues[1].trim().lowercase().substringBefore(' ')
            sub == "pause" || lower.contains("goal paused") -> "paused"
            sub == "resume" || lower.contains("goal resumed") -> "active"
            lower.contains("goal completed") || lower.contains("goal achieved") -> "completed"
            lower.contains("goal created") || lower.contains("goal updated") -> previous?.status ?: "active"
            else -> null
        }

        val argObjective = when (sub) {
            "", "status", "show", "get", "pause", "resume", "clear", "off", "reset", "cancel" -> null
            "edit", "update" -> trimmedLine.removePrefix(parts[0]).trim()
                .removePrefix(parts[1]).trim()
                .removeSurrounding("\"")
                .takeIf { it.isNotBlank() }
            else -> trimmedLine.removePrefix(parts[0]).trim()
                .removeSurrounding("\"")
                .takeIf { it.isNotBlank() }
        }

        val objective = parsedObj ?: argObjective ?: previous?.objective ?: return GoalCommandUpdate.NoChange
        val status = inferredStatus ?: previous?.status ?: "active"
        val progress = progressMatch?.groupValues?.getOrNull(1)?.trim() ?: previous?.progress.orEmpty()
        if (status in setOf("none", "cleared", "idle", "off", "inactive", "deleted")) {
            return GoalCommandUpdate.Cleared
        }
        return GoalCommandUpdate.Set(
            GoalState(
                objective = objective,
                status = status,
                progress = progress,
                iteration = previous?.iteration,
                maxIterations = previous?.maxIterations,
            )
        )
    }

    /** 从 `contextKind == "goal"` 的上下文注入文本（如 `Objective: "..."`）中恢复目标。 */
    fun parseGoalFromContextText(text: String): GoalState? {
        val objective = extractGoalObjectiveFromText(text) ?: return null
        val statusMatch = Regex("""(?im)^status\s*:\s*([a-z_\-]+)""").find(text)
        val status = statusMatch?.groupValues?.getOrNull(1)?.trim()?.lowercase() ?: "active"
        if (status in setOf("none", "cleared", "idle", "off", "inactive", "deleted")) return null
        return GoalState(objective = objective, status = status)
    }

    private fun extractGoalObjectiveFromText(text: String): String? {
        val quoted = Regex("""(?im)objective\s*:\s*"([^"\n]+)"""").find(text)
            ?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        if (quoted != null) return quoted
        return Regex("""(?im)^objective\s*:\s*(.+)$""").find(text)
            ?.groupValues?.getOrNull(1)?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.intField(vararg keys: String): Int? {
        for (k in keys) {
            val v = (get(k) as? JsonPrimitive)?.content?.toIntOrNull()
            if (v != null) return v
        }
        return null
    }

    /** 一个可选项。 */
    data class Option(val label: String, val description: String = "")

    /**
     * 审批类提问（`intent.kind == "approval"`）的展示与作答协议。
     *
     * 典型来源：Computer Use 的「允许智能体操作此应用」授权卡（问题 id = `cua-app-access`）。
     * 选项 label 是回答值（英文固定串），`display*` 才是给人看的本地化文案，
     * `subjectIcon` 是 Host 给出的 PNG data URL（≤64KB），`subjectName` 是应用名。
     */
    data class ApprovalInfo(
        val approve: String,
        val reject: String,
        val rememberApprove: String? = null,
        val rememberReject: String? = null,
        val subjectName: String = "",
        val subjectIcon: String = "",
        val displayQuestion: String = "",
        val displayDetail: String = "",
        val displayApprove: String = "",
        val isCuaAppAccess: Boolean = false,
    )

    /** 一个提问项（userQuestions / actionCards 的 details 都归约到这里）。 */
    data class Question(
        val id: String,
        val question: String,
        val header: String = "",
        val detail: String = "",
        val options: List<Option> = emptyList(),
        val multiSelect: Boolean = false,
        /** 非空表示这是审批型提问（固定动作、无自由输入）；按 approve/reject/remember 作答。 */
        val approval: ApprovalInfo? = null,
    )

    /** 一张待回答/待决策的卡片。 */
    data class Card(
        val callId: String,
        val kind: Kind,
        /** 卡片标题（plan-review 用「计划审查」等） */
        val title: String,
        /** 卡片正文（问题描述 / 计划 markdown / brief） */
        val body: String = "",
        val questions: List<Question> = emptyList(),
        /** 已结算状态：true = 已回答，只读回显 */
        val settled: Boolean = false,
        /** 已记录的答案：questionId -> 文本 */
        val answers: Map<String, String> = emptyMap(),
        /** actionCards 的 action 名（如 install-plugin / choose-location） */
        val action: String = "",
        /** 卡片当前阶段（actionCards: pending/…，approval: asked） */
        val phase: String = "",
    )

    /** 一次卡片的回答批次（wire：{ answers: [{id, selected[], custom?}] }）。 */
    data class AnswerItem(val id: String, val selected: List<String>, val custom: String? = null)

    /**
     * 从 `tool/call` 事件构建卡片（投影之外的可靠通道）。
     *
     * 为什么需要这条路径：`userQuestions` 投影只收录 **timed** 版 `ask_user_question`
     * （请求头声明了 `timeout` 参数）；普通阻塞版调用只作为 tool/call 出现在事件流里，
     * 投影中永远查不到 —— 这是"卡片不渲染"的直接原因。
     *
     * `ask_user_question` 工具参数（对齐 projection.ts 的 toolArgumentsSchema）：
     *   { questions: [{ id, question, header?, options?: [{label, description?}], multi_select? }] }
     * 注意工具参数是 **snake_case**（multi_select），wire 才是 multiSelect。
     *
     * `propose_action` 工具参数（对齐 dsh-action-cards 的 argumentsSchema）：
     *   { action, title, brief, details }
     */
    fun cardOfToolCall(callId: String, name: String, argumentsJson: String?): Card? {
        if (argumentsJson.isNullOrBlank()) return null
        val args = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(argumentsJson) as? JsonObject
        }.getOrNull() ?: return null

        return when (name) {
            "ask_user_question" -> {
                val rawQs = args.arr("questions") ?: return null
                val qs = rawQs.mapNotNull { raw ->
                    val o = raw as? JsonObject ?: return@mapNotNull null
                    parseQuestion(o)
                }
                if (qs.isEmpty()) return null
                // 工具参数里没有 intent（intent 只存在于投影/wire），
                // 这里按 header 或首题特征判断是否计划审查。
                val first = qs.first()
                val isPlan = first.header.contains("计划", ignoreCase = true) ||
                    first.header.contains("plan", ignoreCase = true)
                Card(
                    callId = callId,
                    kind = if (isPlan) Kind.PLAN_REVIEW else Kind.QUESTION,
                    title = first.header.ifBlank { if (isPlan) "计划审查" else "需要你回答" },
                    body = if (isPlan) first.detail else "",
                    questions = qs,
                    settled = false,
                    phase = "open",
                )
            }
            "propose_action" -> {
                val title = args.s("title") ?: return null
                val brief = args.s("brief") ?: ""
                val action = args.s("action") ?: ""
                Card(
                    callId = callId,
                    kind = Kind.ACTION_CARD,
                    title = title,
                    body = brief,
                    action = action,
                    phase = "pending",
                    settled = false,
                )
            }
            else -> null
        }
    }

    // ------------------------------------------------------------ 解析工具

    private fun JsonObject?.s(key: String): String? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?.takeIf { it.isNotEmpty() && it != "null" }

    private fun JsonObject?.b(key: String): Boolean =
        (this?.get(key) as? JsonPrimitive)?.let { runCatching { it.content == "true" }.getOrNull() } ?: false

    private fun JsonObject?.arr(key: String): JsonArray? = this?.get(key) as? JsonArray

    /** 从本地化对象 `{ en, zh, ja… }`（或单个字符串）里按系统语言取文案。 */
    private fun JsonObject?.localized(key: String): String {
        val v = this?.get(key) ?: return ""
        if (v is JsonPrimitive) return if (v.isString) v.content else ""
        val obj = v as? JsonObject ?: return ""
        val locale = runCatching { java.util.Locale.getDefault() }.getOrNull()
        val candidates = buildList {
            if (locale != null) {
                add(locale.toLanguageTag())
                add(locale.language)
            }
            add("zh")
            add("en")
        }
        for (k in candidates) {
            obj.s(k)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        for ((_, e) in obj) {
            if (e is JsonPrimitive && e.isString && e.content.isNotBlank()) return e.content
        }
        return ""
    }

    /** 从 `intent`（wire 原始结构）或缓存里的 `approval` 快照构造审批信息。 */
    private fun buildApproval(
        id: String,
        question: JsonObject,
        options: List<Option>,
        intent: JsonObject?,
    ): ApprovalInfo? {
        val isCua = id == "cua-app-access"
        val intentApproval = intent?.s("kind") == "approval"
        if (!intentApproval && !isCua) return null
        val labels = options.map { it.label }
        val approve = intent?.s("approve")?.takeIf { it.isNotBlank() }
            ?: labels.firstOrNull { it.equals("Allow for this session", ignoreCase = true) }
            ?: "Allow for this session"
        val reject = intent?.s("reject")?.takeIf { it.isNotBlank() }
            ?: labels.firstOrNull { it.equals("Deny", ignoreCase = true) }
            ?: "Deny"
        val remember = intent?.get("remember") as? JsonObject
        val rememberApprove = remember?.s("approve")?.takeIf { it.isNotBlank() }
            ?: labels.firstOrNull { it.equals("Always allow", ignoreCase = true) }
        val rememberReject = remember?.s("reject")?.takeIf { it.isNotBlank() }
            ?: labels.firstOrNull { it.equals("Always deny", ignoreCase = true) }
        val subject = intent?.get("subject") as? JsonObject
        val display = intent?.get("display") as? JsonObject
        val subjectName = subject.s("name")?.takeIf { it.isNotBlank() }
            ?: appNameFromQuestion(question.s("question").orEmpty())
        val displayQuestion = display.localized("question")
        val displayDetail = display.localized("detail")
        val displayApprove = display.localized("approve")
        return ApprovalInfo(
            approve = approve,
            reject = reject,
            rememberApprove = rememberApprove,
            rememberReject = rememberReject,
            subjectName = subjectName,
            subjectIcon = subject.s("icon").orEmpty(),
            displayQuestion = displayQuestion,
            displayDetail = displayDetail,
            displayApprove = displayApprove,
            isCuaAppAccess = isCua,
        )
    }

    /** 投影里没有 intent 时，从英文问句尾部抽应用名：`… control QQ?` → `QQ`。 */
    private fun appNameFromQuestion(question: String): String {
        val q = question.trim()
        if (q.isEmpty()) return ""
        val m = Regex("""\bcontrol\s+(.+?)\s*[?？]?$""", RegexOption.IGNORE_CASE).find(q)
        val raw = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return raw.takeIf { it.isNotEmpty() && it.length <= 40 && !it.contains("this app", true) }.orEmpty()
    }

    /** 从缓存快照（encodeCard 写回的 `approval` 对象）还原审批信息。 */
    private fun storedApproval(o: JsonObject): ApprovalInfo? {
        val a = o["approval"] as? JsonObject ?: return null
        val approve = a.s("approve") ?: return null
        return ApprovalInfo(
            approve = approve,
            reject = a.s("reject") ?: "Deny",
            rememberApprove = a.s("rememberApprove"),
            rememberReject = a.s("rememberReject"),
            subjectName = a.s("subjectName").orEmpty(),
            subjectIcon = a.s("subjectIcon").orEmpty(),
            displayQuestion = a.s("displayQuestion").orEmpty(),
            displayDetail = a.s("displayDetail").orEmpty(),
            displayApprove = a.s("displayApprove").orEmpty(),
            isCuaAppAccess = a.b("isCuaAppAccess"),
        )
    }

    private fun encodeApproval(a: ApprovalInfo): JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("approve", JsonPrimitive(a.approve))
        put("reject", JsonPrimitive(a.reject))
        a.rememberApprove?.let { put("rememberApprove", JsonPrimitive(it)) }
        a.rememberReject?.let { put("rememberReject", JsonPrimitive(it)) }
        if (a.subjectName.isNotEmpty()) put("subjectName", JsonPrimitive(a.subjectName))
        if (a.subjectIcon.isNotEmpty()) put("subjectIcon", JsonPrimitive(a.subjectIcon))
        if (a.displayQuestion.isNotEmpty()) put("displayQuestion", JsonPrimitive(a.displayQuestion))
        if (a.displayDetail.isNotEmpty()) put("displayDetail", JsonPrimitive(a.displayDetail))
        if (a.displayApprove.isNotEmpty()) put("displayApprove", JsonPrimitive(a.displayApprove))
        put("isCuaAppAccess", JsonPrimitive(a.isCuaAppAccess))
    }

    /** 解析一个 question 项（新协议多选字段是 multiSelect，工具参数里是 multi_select）。 */
    fun parseQuestion(o: JsonObject): Question {
        val opts = (o.arr("options") ?: JsonArray(emptyList())).mapNotNull { raw ->
            val oo = raw as? JsonObject ?: return@mapNotNull null
            Option(oo.s("label") ?: "", oo.s("description") ?: "")
        }
        val id = o.s("id") ?: ""
        val intent = o["intent"] as? JsonObject
        val approval = storedApproval(o) ?: buildApproval(id, o, opts, intent)
        return Question(
            id = id,
            question = o.s("question") ?: "",
            header = o.s("header") ?: "",
            detail = o.s("detail") ?: "",
            options = opts,
            multiSelect = o.b("multiSelect") || o.b("multi_select"),
            approval = approval,
        )
    }

    /**
     * 解析 `userQuestions` 投影 → 卡片列表。
     * active 是仍需回答的；settled 是已答完的（只读回显）。
     * 带 `intent.kind == "plan-review"` 的第一题渲染成计划审查卡。
     */
    fun parseUserQuestions(view: JsonObject?): List<Card> {
        if (view == null) return emptyList()
        val out = mutableListOf<Card>()
        // active：待回答
        (view.arr("active") ?: JsonArray(emptyList())).forEach { raw ->
            val o = raw as? JsonObject ?: return@forEach
            val callId = o.s("callId") ?: return@forEach
            val qs = (o.arr("questions") ?: JsonArray(emptyList())).mapNotNull { q ->
                (q as? JsonObject)?.let { parseQuestion(it) }
            }
            if (qs.isEmpty()) return@forEach
            // 识别 plan-review：第一题的 raw intent
            val firstRaw = (o.arr("questions") ?: JsonArray(emptyList())).firstOrNull() as? JsonObject
            val intent = firstRaw?.get("intent") as? JsonObject
            val intentKind = intent.s("kind")
            val kind = if (intentKind == "plan-review") Kind.PLAN_REVIEW
            else if (intentKind == "approval") Kind.APPROVAL
            else Kind.QUESTION
            // plan-review 的 detail 是计划 markdown
            val planBody = qs.firstOrNull { it.detail.isNotBlank() }?.detail ?: ""
            val title = when (kind) {
                Kind.PLAN_REVIEW -> "计划审查"
                Kind.APPROVAL -> qs.firstOrNull()?.header ?: "需要确认"
                else -> qs.firstOrNull()?.header ?: "需要你回答"
            }
            out += Card(
                callId = callId,
                kind = kind,
                title = title,
                body = if (kind == Kind.PLAN_REVIEW) planBody else "",
                questions = if (kind == Kind.PLAN_REVIEW) qs.filter { it.detail == planBody } else qs,
                settled = false,
                action = intent.s("approve") ?: "",
                phase = o.s("state") ?: "open",
            )
        }
        // settled：已答完，按 callId 回填到对应 call 的卡片（只读）
        (view.arr("settled") ?: JsonArray(emptyList())).forEach { raw ->
            val o = raw as? JsonObject ?: return@forEach
            val callId = o.s("callId") ?: return@forEach
            val answers = (o.arr("answers") ?: JsonArray(emptyList())).associate { a ->
                val ao = a as? JsonObject
                val id = ao.s("id") ?: ""
                val sel = (ao?.arr("selected") ?: JsonArray(emptyList()))
                    .mapNotNull { (it as? JsonPrimitive)?.content }
                val custom = ao.s("custom") ?: ""
                id to (sel + listOfNotNull(custom.takeIf { it.isNotBlank() })).joinToString("、")
            }
            out += Card(
                callId = callId, kind = Kind.QUESTION, title = "已回答",
                settled = true, answers = answers,
            )
        }
        return out
    }

    /**
     * 解析 `actionCards` 投影 → 卡片列表。
     * proposals 里未 rejected/replaced/dismissed 的为待处理；decisions 记录已完成阶段。
     */
    fun parseActionCards(view: JsonObject?): List<Card> {
        if (view == null) return emptyList()
        val proposals = view["proposals"] as? JsonObject ?: return emptyList()
        val decisions = view["decisions"] as? JsonObject ?: JsonObject(emptyMap())
        val out = mutableListOf<Card>()
        for ((callId, raw) in proposals) {
            val o = raw as? JsonObject ?: continue
            val decision = decisions[callId] as? JsonObject
            val phase = decision.s("phase")
            // 已终结的卡片过滤掉（dismissed / replaced）
            if (phase == "dismissed" || phase == "replaced") continue
            out += Card(
                callId = callId,
                kind = Kind.ACTION_CARD,
                title = o.s("title") ?: "",
                body = o.s("brief") ?: "",
                action = o.s("action") ?: "",
                phase = phase ?: "pending",
                settled = phase != null,
            )
        }
        return out
    }

    /** 为未结算卡片生成内容去重签名，防止 waterfall 兜底键与 tool/call、projection 重复展示。 */
    fun activeSignature(card: Card): String? {
        if (card.settled) return null
        return if (card.questions.isNotEmpty()) {
            "Q:" + card.kind.name + ":" + card.questions.joinToString("|") { q ->
                "${q.id.trim()}#${q.question.trim()}"
            }
        } else {
            "A:" + card.kind.name + ":" + card.action.trim() + ":" + card.title.trim() + ":" + card.body.trim()
        }
    }

    /**
     * 合并来自 projection、`$events` waterfall 与 `tool/call` 的卡片并彻底去重：
     * - 同 `callId` 去重（若 projection 内重复则保留 settled 状态优先）
     * - 未结算卡片按内容签名二次去重（解决阻塞式 ask_user_question 无 callId 导致的 `waterfall:<eventId>` 双卡重复）
     */
    fun mergeCardsList(
        projected: List<Card>,
        waterfalls: List<Card>,
        toolCards: Collection<Card>,
    ): List<Card> {
        val out = mutableListOf<Card>()
        val idxById = HashMap<String, Int>()
        val seenActiveSigs = HashSet<String>()

        for (c in projected) {
            val prevIdx = idxById[c.callId]
            if (prevIdx != null) {
                if (c.settled && !out[prevIdx].settled) {
                    out[prevIdx] = c
                }
                continue
            }
            idxById[c.callId] = out.size
            out += c
            activeSignature(c)?.let { seenActiveSigs += it }
        }

        for (wf in waterfalls) {
            if (wf.callId in idxById) continue
            val sig = activeSignature(wf)
            if (sig != null && sig in seenActiveSigs) continue
            idxById[wf.callId] = out.size
            out += wf
            if (sig != null) seenActiveSigs += sig
        }

        for (tc in toolCards) {
            if (tc.callId in idxById) continue
            val sig = activeSignature(tc)
            if (sig != null && sig in seenActiveSigs) continue
            idxById[tc.callId] = out.size
            out += tc
            if (sig != null) seenActiveSigs += sig
        }
        return out
    }

    /** 把 answers 编码成 wire 的 `{ answers: [...] }`（与原版 AskUserQuestionAnswer 一致）。 */
    fun encodeAnswer(items: List<AnswerItem>): JsonObject = JsonObject(mapOf(
        "answers" to JsonArray(items.map { a ->
            JsonObject(buildMap {
                put("id", JsonPrimitive(a.id))
                put("selected", JsonArray(a.selected.map { JsonPrimitive(it) }))
                a.custom?.let { put("custom", JsonPrimitive(it)) }
            })
        }),
    ))

    /**
     * 解析 `$events` waterfall `user-questions/request` 的请求载荷为交互卡片。
     * 注意：阻塞模式 ask_user_question 有时只发 `questions[]` 而不带 `callId`，此时用 `waterfall:<eventId>` 作兜底键。
     */
    fun parseWaterfallQuestion(eventId: String, req: JsonObject?): Card? {
        if (req == null) return null
        val rawQs = req.arr("questions") ?: return null
        val qs = rawQs.mapNotNull { q -> (q as? JsonObject)?.let { parseQuestion(it) } }
        if (qs.isEmpty()) return null
        val callId = req.s("callId") ?: "waterfall:$eventId"
        val firstRaw = rawQs.firstOrNull() as? JsonObject
        val intent = firstRaw?.get("intent") as? JsonObject
        val intentKind = intent.s("kind")
        val kind = when (intentKind) {
            "plan-review" -> Kind.PLAN_REVIEW
            "approval" -> Kind.APPROVAL
            else -> Kind.QUESTION
        }
        val planBody = qs.firstOrNull { it.detail.isNotBlank() }?.detail ?: ""
        val title = when (kind) {
            Kind.PLAN_REVIEW -> "计划审查"
            Kind.APPROVAL -> qs.firstOrNull()?.header ?: "需要确认"
            else -> qs.firstOrNull()?.header ?: "需要你回答"
        }
        return Card(
            callId = callId,
            kind = kind,
            title = title,
            body = if (kind == Kind.PLAN_REVIEW) planBody else "",
            questions = if (kind == Kind.PLAN_REVIEW) qs.filter { it.detail == planBody } else qs,
            settled = false,
            action = intent.s("approve") ?: "",
            phase = "open",
        )
    }

    fun encodeCard(c: Card): JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("callId", JsonPrimitive(c.callId))
        put("kind", JsonPrimitive(c.kind.name))
        put("title", JsonPrimitive(c.title))
        if (c.body.isNotEmpty()) put("body", JsonPrimitive(c.body))
        if (c.action.isNotEmpty()) put("action", JsonPrimitive(c.action))
        if (c.phase.isNotEmpty()) put("phase", JsonPrimitive(c.phase))
        put("settled", JsonPrimitive(c.settled))
        if (c.answers.isNotEmpty()) {
            put("answers", kotlinx.serialization.json.buildJsonObject {
                c.answers.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
            })
        }
        if (c.questions.isNotEmpty()) {
            put("questions", kotlinx.serialization.json.buildJsonArray {
                c.questions.forEach { q ->
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("id", JsonPrimitive(q.id))
                        put("question", JsonPrimitive(q.question))
                        if (q.header.isNotEmpty()) put("header", JsonPrimitive(q.header))
                        if (q.detail.isNotEmpty()) put("detail", JsonPrimitive(q.detail))
                        put("multiSelect", JsonPrimitive(q.multiSelect))
                        if (q.options.isNotEmpty()) {
                            put("options", kotlinx.serialization.json.buildJsonArray {
                                q.options.forEach { opt ->
                                    add(kotlinx.serialization.json.buildJsonObject {
                                        put("label", JsonPrimitive(opt.label))
                                        if (opt.description.isNotEmpty()) put("description", JsonPrimitive(opt.description))
                                    })
                                }
                            })
                        }
                        q.approval?.let { put("approval", encodeApproval(it)) }
                    })
                }
            })
        }
    }

    fun decodeCard(o: JsonObject): Card? = runCatching {
        val callId = o.s("callId") ?: return@runCatching null
        val kind = runCatching { Kind.valueOf(o.s("kind") ?: "QUESTION") }.getOrDefault(Kind.QUESTION)
        val qs = o.arr("questions").orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseQuestion) }
        val ans = (o["answers"] as? JsonObject)?.mapNotNull { (k, v) ->
            runCatching { k to v.jsonPrimitive.content }.getOrNull()
        }?.toMap().orEmpty()
        Card(
            callId = callId,
            kind = kind,
            title = o.s("title") ?: "需要你确认",
            body = o.s("body") ?: "",
            questions = qs,
            settled = o.b("settled"),
            answers = ans,
            action = o.s("action") ?: "",
            phase = o.s("phase") ?: "",
        )
    }.getOrNull()

    fun encodeTodo(t: Todo): JsonObject = kotlinx.serialization.json.buildJsonObject {
        put("content", JsonPrimitive(t.content))
        put("status", JsonPrimitive(t.status))
    }

    fun decodeTodo(o: JsonObject): Todo? {
        val content = o.s("content") ?: return null
        return Todo(content, o.s("status") ?: "pending")
    }
}
