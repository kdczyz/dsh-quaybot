package com.dsh.remote.gateway

import com.dsh.remote.island.ActivityTrace
import com.dsh.remote.net.AccountCallbackRelay
import com.dsh.remote.net.DshMux
import com.dsh.remote.net.DshRpc
import com.dsh.remote.net.MemoryCookieJar
import com.dsh.remote.notify.DshNotificationEvent
import com.dsh.remote.notify.NotificationEventKind
import com.dsh.remote.ssh.SshTunnelConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * 一条可用会话连接：隧道/登录/ready 完成，可收发。
 *
 * 能力：
 * - 历史会话列表（session/list：sessionId/title/cwd/createdAt）
 * - 打开历史会话（session/follow 首帧 snapshot + session/page 补历史）
 * - 实时收发（prompt / cancel / assistant-stream 增量）
 * - 工具调用实时渲染（tool/call 派发、tool/result 结果、错误标记）
 */
class LiveSession(
    val entryId: String,
    val localPort: Int,
    /**
     * Host fence 用的 authority。SSH 隧道下网关端口可能随重启而变化，
     * 所以这里可变；refreshLink 成功后调用 [updateRemotePort] 同步。
     */
    @Volatile var hostHeader: String,
    val cookieJar: MemoryCookieJar,
    private val tunnel: SshTunnelConnector?,
    /** Remote Gateway 直连基址（可含挂载前缀，如 https://dsh.example.com/dsh）；SSH 隧道为 null。 */
    private val baseUrl: String? = null,
    private val cache: SessionCache? = null,
    /**
     * 链路刷新回调：重连前恢复底层链路（SSH 重连 / 重新兑换 cookie）。
     * 由 GatewayViewModel 注入，因为它持有 entry 的 launchToken 与连接编排逻辑。
     * 返回 true 表示链路可用、可以继续建 mux。
     */
    private val refreshLink: (suspend () -> Boolean)? = null,
    /** 仅对显式勾选自签证书的网关放松 TLS 校验（默认关闭）。 */
    private val allowInsecureTls: Boolean = false,
    /**
     * 一条 prompt 判明“服务端并没有执行它”（排队项被丢弃 / 迟迟没有回执）时回调（原文, 原因）。
     * 由 GatewayViewModel 把原文回填输入框：聊天流里那条假气泡会被撤下，用户一键重发即可。
     */
    private val onOrphanedDraft: ((String, String) -> Unit)? = null,
    /** 可选端到端加密会话：非空时所有业务 HTTP/RPC/SSE/WS/虚拟屏流全程经 `/__dsh/e2e` 与 `/__dsh/ws` 加密传输。 */
    val e2eSession: com.dsh.remote.net.E2eSession? = null,
) {
    private val scopeErrorHandler = CoroutineExceptionHandler { _, e ->
        if (e !is CancellationException) {
            android.util.Log.e("DshLive", "uncaught coroutine error: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeErrorHandler)
    lateinit var mux: DshMux
    lateinit var rpc: DshRpc

    /**
     * 虚拟屏流入口，跟随添加主机时选择的连接方式：
     * - SSH 托管：隧道第二条 forward 直通 BotScreen 网关（127.0.0.1:6200），不走 DSH web 3080；
     * - 网关连接：用添加时填写的网关地址 + `/gw/` 前缀（中继直通同一网关）。
     * 两条都是浏览器同款 `/ws/screens/{bot}/stream?bin=1`（DSH1 脏块 + 同链上行）。
     */
    fun screenStreamUrl(botId: String): String {
        val qBot = java.net.URLEncoder.encode(botId, "UTF-8")
        val path = "/ws/screens/$qBot/stream?bin=1&fmt=webp"
        val port = tunnel?.streamPort()
        return when {
            port != null && port > 0 -> "ws://127.0.0.1:$port$path"
            baseUrl != null -> rpc.wsUrl("/gw$path")
            // 兜底：既没有隧道直通也不是网关直连（旧式 SSH→3080 代理口，upgrade 会被截断）
            else -> rpc.wsUrl("/botmode/api/screen/ws?botId=$qBot&fmt=webp")
        }
    }

    private val _status = MutableStateFlow("connecting")
    val status: StateFlow<String> = _status

    private val _muxState = MutableStateFlow(DshMux.State.CONNECTING)
    val muxState: StateFlow<DshMux.State> = _muxState

    @Volatile private var lastFollowItemAt: Long = 0L
    @Volatile private var consecutiveRpcFailures: Int = 0
    private var followRecoveryJob: Job? = null

    /** 系统通知事件流：覆盖任务完成、任务中断、任务报错、需要审批、提问问题 5 类场景。 */
    private val _notificationEvents = MutableSharedFlow<DshNotificationEvent>(extraBufferCapacity = 64)
    val notificationEvents: SharedFlow<DshNotificationEvent> = _notificationEvents

    /** 记录各会话最近一次通过 turn/end 或 api-session/error 发出的通知时间，避免与 api-session/status 重复触发。 */
    private val lastTurnOutcomeNotifiedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** 已通知过（或打开历史快照时已存在）的卡片 callId，防止轮询或切换会话重复弹通知。 */
    private val notifiedCardIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun resolveSessionTitle(sid: String): String {
        if (sid.isBlank()) return ""
        return _sessionsFlow.value.firstOrNull { it.sessionId == sid }?.title
            ?.takeIf { it.isNotBlank() }
            ?: ""
    }

    private fun emitNotification(
        kind: NotificationEventKind,
        sid: String,
        title: String,
        body: String,
        dedupKey: String,
    ) {
        _notificationEvents.tryEmit(
            DshNotificationEvent(
                kind = kind,
                sessionId = sid,
                sessionTitle = resolveSessionTitle(sid),
                title = title,
                body = body.trim().take(240),
                dedupKey = dedupKey,
                entryId = entryId,
            ),
        )
    }

    private fun notifyCardIfNew(sid: String, card: DshCards.Card) {
        if (card.settled || card.callId.isBlank()) return
        if (!notifiedCardIds.add(card.callId)) return
        val isApproval = card.kind == DshCards.Kind.APPROVAL ||
            card.kind == DshCards.Kind.ACTION_CARD ||
            card.kind == DshCards.Kind.PLAN_REVIEW
        val kind = if (isApproval) NotificationEventKind.APPROVAL else NotificationEventKind.QUESTION
        val title = when (card.kind) {
            DshCards.Kind.PLAN_REVIEW -> "需要审查计划"
            DshCards.Kind.APPROVAL, DshCards.Kind.ACTION_CARD -> "需要你的审批确认"
            else -> "AI 向你提出了问题"
        }
        val firstQuestion = card.questions.firstOrNull()?.question.orEmpty()
        val body = firstQuestion.ifBlank { card.body }.ifBlank { card.title }
        emitNotification(
            kind = kind,
            sid = sid,
            title = title,
            body = body,
            dedupKey = "card:${card.callId}",
        )
    }

    /** Whole-session stats from DSH projections (session/projections RPC).
     *  Formulas mirror the DSH web StatsPills: speed = decodeTokens/(decodeMs/1000);
     *  cacheHit = cacheRead/(uncached+cacheRead+cacheWrite); total = billed+output. */
    data class SessionUsageStats(
        val turns: Int,
        val steps: Int,
        val speedText: String?,
        val cacheHitText: String?,
        val totalText: String?,
        val cacheHitPercent: Int? = null,
        val totalTokens: Long = 0L,
        val uncachedInputTokens: Long = 0L,
        val cacheReadTokens: Long = 0L,
        val cacheWriteTokens: Long = 0L,
        val outputTokens: Long = 0L,
        val modelMs: Long = 0L,
        val toolMs: Long = 0L,
        val avgTtftMs: Double? = null,
        val contextUsedTokens: Long = 0L,
        val contextWindowTokens: Long = 0L,
        val compactionPercent: Int? = null,
        val systemPromptTokens: Long = 0L,
        val toolDefTokens: Long = 0L,
        val conversationTokens: Long = 0L,
    )
    private val _usageFlow = MutableStateFlow<SessionUsageStats?>(null)
    val usageFlow: StateFlow<SessionUsageStats?> = _usageFlow

    // 当前会话权限（DSH permission preset）：read-only / workspace-write /
    // danger-full-access / auto / custom，读 session/projections 的
    // values.permissions.currentValue；缺省（无 permission 服务）为 null，隐藏控件。
    private val _permissionFlow = MutableStateFlow<String?>(null)
    val permissionFlow: StateFlow<String?> = _permissionFlow

    /** DSH 服务端权限预设选项（permissionPresets/catalog）。 */
    data class PermissionOption(
        val value: String,
        val name: String,
        val description: String = "",
    )
    private val _permissionCatalogFlow = MutableStateFlow<List<PermissionOption>>(emptyList())
    val permissionCatalogFlow: StateFlow<List<PermissionOption>> = _permissionCatalogFlow

    /** 当前会话激活的 Agent 预设 id（`values.agentPreset`，例如 standard / ptc / 自定义 id）。 */
    private val _agentPresetFlow = MutableStateFlow<String?>(null)
    val agentPresetFlow: StateFlow<String?> = _agentPresetFlow

    /** 网关宿主 home 目录（`READY` 帧提供）与连接模式信息。 */
    val hostHome: String
        get() = if (::mux.isInitialized) mux.generation.value?.home.orEmpty() else ""
    val remoteBaseUrl: String?
        get() = baseUrl
    val hasSshTunnel: Boolean
        get() = tunnel != null

    /** DSH 凭据状态（credentials/describe）。 */
    data class CredentialStatus(
        val ref: String,
        val configured: Boolean,
        val source: String = "",
        val writable: Boolean = false,
        val masked: String = "",
    )

    /** DSH model catalog entries (session/modelCatalog). */
    data class ReasoningEffort(
        val id: String,
        val name: String,
        val description: String = "",
    )
    /** 模型所属配额组的剩余额度（百分比，0..100）。 */
    data class ModelQuota(
        val fiveHourPercent: Int? = null,
        val weeklyPercent: Int? = null,
        val fiveHourDisabled: Boolean = false,
        val weeklyDisabled: Boolean = false,
    ) {
        val hasData: Boolean
            get() = fiveHourPercent != null || weeklyPercent != null ||
                fiveHourDisabled || weeklyDisabled
    }
    data class ModelOption(
        val provider: String,
        val providerName: String,
        val modelId: String,
        val modelName: String,
        val description: String = "",
        val badge: String = "",
        val efforts: List<ReasoningEffort> = emptyList(),
        val defaultEffort: String? = null,
        val contextWindow: Long? = null,
        val quota: ModelQuota? = null,
    )
    data class ModelSelection(
        val provider: String,
        val model: String,
        val modelName: String,
        val reasoningEffort: String? = null,
    )
    private val _modelCatalog = MutableStateFlow<List<ModelOption>?>(null)
    val modelCatalog: StateFlow<List<ModelOption>?> = _modelCatalog
    private val _currentModel = MutableStateFlow<ModelSelection?>(null)
    val currentModel: StateFlow<ModelSelection?> = _currentModel
    private val _defaultModel = MutableStateFlow<ModelSelection?>(null)
    val defaultModel: StateFlow<ModelSelection?> = _defaultModel
    @Volatile var lastModelError: String? = null
        private set

    private val modelMutationGen = AtomicInteger(0)
    @Volatile private var settledModelGen = 0
    private val permMutationGen = AtomicInteger(0)
    @Volatile private var settledPermGen = 0

    /** 本地立即乐观更新当前模型与思考档位（不等待远端 RPC，防旧投影倒灌）。 */
    fun setOptimisticModel(
        provider: String,
        model: String,
        modelName: String? = null,
        reasoningEffort: String? = null,
    ): Int {
        val gen = modelMutationGen.incrementAndGet()
        val match = _modelCatalog.value?.firstOrNull { it.provider == provider && it.modelId == model }
        _currentModel.value = ModelSelection(
            provider = provider,
            model = model,
            modelName = modelName ?: match?.modelName ?: model,
            reasoningEffort = reasoningEffort ?: match?.defaultEffort,
        )
        return gen
    }

    /** 本地立即乐观更新当前权限预设。 */
    fun setOptimisticPermission(preset: String): Int {
        val gen = permMutationGen.incrementAndGet()
        _permissionFlow.value = preset
        return gen
    }

    private fun hasPendingModelSync(): Boolean = modelMutationGen.get() > settledModelGen
    private fun hasPendingPermSync(): Boolean = permMutationGen.get() > settledPermGen

    /** Prompt delivery mode: "queue" (append a turn) or "steer" (interrupt the
     *  running turn). DSH's only session-level behaviour control via RPC. */
    @Volatile var promptMode: String = "queue"
    private var usageRefreshJob: Job? = null

    /** 新 reducer 的渲染行（UI 直接订阅这个 StateFlow）。 */
    private val _itemsFlow = MutableStateFlow<List<ChatTranscript.ChatItem>>(emptyList())
    val itemsFlow: StateFlow<List<ChatTranscript.ChatItem>> = _itemsFlow

    // ---- 乐观发送层 ----
    // prompt 发出后 follow 的 user/message 往往要等网络往返 + 渲染泵（50ms）才回灌，
    // 旧逻辑只有成功回灌才显示用户气泡，表现为“发送后聊天框没反应”。
    // 这里在发送瞬间先插入一条本地 User 项，UI 立刻可见；
    // follow 回灌真正的 user/message 时按 (text, images) 队列配对移除，避免重复；
    // 发送失败则原地转成错误提示。乐观层独立于 ChatTranscript，snapshot 重建不会冲掉它。
    private data class Optimistic(
        val localKey: String,
        val text: String,
        val images: Int,
        val files: Int = 0,
        /** 本次发送的附件明细：气泡一出现就有缩略图/文件卡，不用等服务端回灌。 */
        val attachments: List<MessageAttachment> = emptyList(),
        var failed: String? = null,
        /** session/prompt 的 requestId；服务端以 source.rpcId 原样回灌，用于精确配对。 */
        val requestId: String = "",
        /**
         * 服务端 `inbox` 投影里真的见过这条。只有“见过又被移除”才说明排队项被服务端丢弃；
         * 没见过则是还没到账（可能在传输路上），两种情况的收尾方式不同。
         */
        var seenInQueue: Boolean = false,
        /** 已判定服务端不会执行这条：聊天流撤下、原文回填输入框（服务端没有这条，重发不会重复）。 */
        var orphaned: Boolean = false,
        /** 这次发送的本地起点（毫秒）：无服务端 seq 基线时作为兜底时间门槛。 */
        val createdAt: Long = System.currentTimeMillis(),
        /** 发送瞬间本会话 transcript 已知的最大真实 seq：新到达的真实行只要 `seq > baselineMaxSeq` 即可免疫跨端时钟偏移。 */
        val baselineMaxSeq: Int = -1,
    )
    private val optimistic = java.util.concurrent.CopyOnWriteArrayList<Optimistic>()

    /** 正在复核（transcript + inbox 双重确认）的 requestId，避免投影刷新与看门狗重复开协程。 */
    private val verifyingOrphans = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 用户自己在 QueueDock 里“移除”掉的 requestId：撤下乐观项时不要再回填原文打扰他。 */
    private val userRemovedRequests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // ---- 附件预览 ----
    // 刚发出去的图片先存在本地（按 name|bytes 命中），服务端回灌前气泡立刻有图；
    // 回灌后同一张图也先命中它，避免「先空一下再从服务端拉」的闪白。
    private val localImageHints = object : android.util.LruCache<String, ByteArray>(6) {}
    /** 已取回的图片字节（attachmentId → bytes），气泡滚出屏幕再回来不重复拉。 */
    private val attachmentImageCache = object : android.util.LruCache<String, ByteArray>(24) {}

    private fun attachmentHintKey(name: String, bytes: Long): String = "$name|$bytes"

    /** 本次发送的附件明细：图片带类型/尺寸/名字，文件带回执，用于气泡即时渲染。 */
    private fun buildOptimisticAttachments(
        images: List<OutImage>,
        files: List<OutFile>,
    ): List<MessageAttachment> {
        if (images.isEmpty() && files.isEmpty()) return emptyList()
        val out = ArrayList<MessageAttachment>(images.size + files.size)
        for (img in images) {
            val name = img.name?.takeIf { it.isNotBlank() } ?: "图片"
            localImageHints.put(attachmentHintKey(name, img.bytes.size.toLong()), img.bytes)
            out += MessageAttachment(
                isImage = true,
                name = name,
                mediaType = img.mediaType,
                bytes = img.bytes.size.toLong(),
            )
        }
        for (f in files) {
            out += MessageAttachment(
                isImage = false,
                name = f.name,
                bytes = f.bytes,
                receiptId = f.receiptId,
            )
        }
        return out
    }

    /**
     * 取一条图片附件的字节：内联 data → 本地刚发出的副本 → `session/attachment` 落库读取。
     * 失败返回 null（气泡显示占位，不让一张图拖垮整条消息）。
     */
    suspend fun loadAttachmentImage(att: MessageAttachment): ByteArray? {
        if (!att.isImage) return null
        val cacheKey = att.attachmentId.ifBlank { attachmentHintKey(att.name, att.bytes) }
        attachmentImageCache.get(cacheKey)?.let { return it }
        if (att.inlineRef.startsWith("data:image/", ignoreCase = true)) {
            val comma = att.inlineRef.indexOf(',')
            if (comma > 0) {
                val decoded = withContext(Dispatchers.Default) {
                    runCatching {
                        android.util.Base64.decode(att.inlineRef.substring(comma + 1), android.util.Base64.DEFAULT)
                    }.getOrNull()
                }
                if (decoded != null && decoded.isNotEmpty()) {
                    attachmentImageCache.put(cacheKey, decoded)
                    return decoded
                }
            }
        }
        localImageHints.get(attachmentHintKey(att.name, att.bytes))?.let {
            attachmentImageCache.put(cacheKey, it)
            return it
        }
        if (att.attachmentId.isBlank()) return null
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) return null
        val value = runCatching {
            rpc.call("session/attachment", buildJsonObject {
                put("request", buildJsonObject {
                    put("sessionId", sid)
                    put("attachment", buildJsonObject {
                        put("attachmentId", att.attachmentId)
                        if (att.mediaType.isNotBlank()) put("mediaType", att.mediaType)
                        if (att.bytes > 0L) put("bytes", att.bytes)
                        if (att.width > 0) put("width", att.width)
                        if (att.height > 0) put("height", att.height)
                        if (att.name.isNotBlank()) put("name", att.name)
                    })
                })
            }, timeoutMs = 20_000)
        }.getOrNull() ?: return null
        val encoded = value.str("data") ?: return null
        val decoded = withContext(Dispatchers.Default) {
            runCatching { android.util.Base64.decode(encoded, android.util.Base64.DEFAULT) }.getOrNull()
        } ?: return null
        if (decoded.isEmpty()) return null
        attachmentImageCache.put(cacheKey, decoded)
        return decoded
    }

    /** transcript 行 + 乐观行合并成 UI 看到的最终列表。 */
    fun mergedItems(): List<ChatTranscript.ChatItem> {
        val base = transcript.items()
        if (optimistic.isEmpty()) return base
        val out = base.toMutableList()
        // 兜底去重：真实行里已回灌的 requestId（snapshot 或增量事件）绝不再显示乐观副本。
        // 卡顿重连时同一条消息可能先以乐观项存在、再由 snapshot 回灌成真实行；
        // 即便配对清理因时序漏掉，这里也能保证 UI 上只出现一条。
        val confirmedRpcIds = base.mapNotNull { it.rpcId.takeIf(String::isNotBlank) }.toSet()
        // 已被 Host 收进排队收件箱（inbox）的同一条消息：它在 QueueDock 里有一条状态行，
        // 聊天流里不该再画一个气泡，否则用户看到的就是「一次发送、两条内容」。
        val queuedRpcIds = projectedInboxItems.mapNotNullTo(HashSet()) { it.requestId }
        // 本地队列占位（还没被服务端 inbox 投影确认的那几百毫秒）：同样交给 QueueDock 表示。
        val pendingRpcIds = HashSet<String>()
        for (p in pendingQueueSubmissions) {
            val rid = p.requestId ?: continue
            if (rid.isNotEmpty()) pendingRpcIds.add(rid)
        }
        // 乐观 User 气泡：紧跟在最后一条真实 User 之后（视觉上就是“刚发出去的最后一句”）
        val extra = optimistic.mapNotNull { o ->
            // 已判定服务端不会执行（孤儿）→ 撤下气泡，原文已回填输入框；
            // 已回灌成真实行 / 仍在 inbox 或本地队列里 → 交给聊天流或 QueueDock 表示，不重复画气泡。
            // 旧磁盘缓存可能只有文本/附件数而没有 rpcId；仅认“本次发送之后”落地的同内容真实行，
            // 既补上这条消重路径，也不会把用户后来有意重发的相同文案误判成旧消息。
            val oClean = normalizeUserTextForMatch(o.text)
            val sameContentAttempts = optimistic.count { candidate ->
                candidate.failed == null &&
                    normalizeUserTextForMatch(candidate.text) == oClean &&
                    candidate.images == o.images && candidate.files == o.files
            }
            val confirmedByContent = o.failed == null && sameContentAttempts == 1 && base.any { item ->
                isMatchingDeliveredUser(item, o.text, o.images, o.files, o.createdAt, o.requestId, o.baselineMaxSeq)
            }
            if (shouldHideOptimistic(
                    failed = o.failed,
                    orphaned = o.orphaned,
                    requestId = o.requestId,
                    confirmedRpcIds = confirmedRpcIds,
                    queuedRpcIds = queuedRpcIds,
                    pendingIds = pendingRpcIds,
                    confirmedByContent = confirmedByContent,
                )
            ) {
                return@mapNotNull null
            }
            buildOptimisticChatItem(
                localKey = o.localKey,
                text = o.text,
                images = o.images,
                files = o.files,
                attachments = o.attachments,
                requestId = o.requestId,
                failed = o.failed,
            )
        }
        out.addAll(extra)
        return out
    }

    /** follow 事件里的 user/message 文本（对齐 ChatTranscript.mdBlocksText）。 */
    private fun mdTextOf(data: JsonObject): String {
        val arr = data["blocks"] as? JsonArray ?: data["content"] as? JsonArray ?: return ""
        return arr.joinToString("") { b ->
            val bo = b as? JsonObject ?: return@joinToString ""
            if (bo.str("type") == "text") bo.str("text") ?: "" else ""
        }
    }

    /** follow 事件里的 user/message 图片数（对齐 ChatTranscript.mdImages）。 */
    private fun mdImageCountOf(data: JsonObject): Int {
        val arr = data["content"] as? JsonArray ?: data["blocks"] as? JsonArray ?: return 0
        return arr.count { b -> (b as? JsonObject)?.str("type") == "image" }
    }

    private fun mdFileCountOf(data: JsonObject): Int {
        val arr = data["content"] as? JsonArray ?: data["blocks"] as? JsonArray ?: return 0
        return arr.count { b -> (b as? JsonObject)?.str("type") == "file" }
    }

    /**
     * follow 回灌真实 user/message：优先按 requestId 精确配对移除乐观项；
     * 无 requestId（老网关/合成消息）时退回按内容配对。
     * @return 是否移除了乐观项
     */
    private fun currentDurableMaxSeq(): Int =
        transcript.items().asSequence().filter { !it.optimistic && it.seq >= 0 }.maxOfOrNull { it.seq } ?: -1

    /**
     * follow 回灌真实 user/message：优先按 requestId 精确配对移除乐观项；
     * 无 requestId（BOT 模式 / 老网关 / 合成消息）时先剥离服务端注入的记忆/上下文标签
     *（如 `<scene-navigation>`、`<relevant-memories>` 等），再按可见原文 + seq 基线精确配对。
     * @return 是否移除了乐观项
     */
    private fun confirmOptimistic(
        text: String,
        images: Int,
        files: Int = 0,
        rpcId: String = "",
        realTimeMillis: Long = 0L,
        realSeq: Int = -1,
    ): Boolean {
        val cleanText = normalizeUserTextForMatch(text)
        fun isNotOlderThanAttempt(o: Optimistic): Boolean {
            if (realSeq >= 0 && o.baselineMaxSeq >= 0) return realSeq > o.baselineMaxSeq
            return realTimeMillis <= 0L || o.createdAt <= realTimeMillis + 5_000L
        }
        // 同 requestId 的「失败红条」一并撤下：RPC 报错但 Host 收下了，
        // 流里既保留真实气泡又挂一条失败提示，就是“发了却说没发”的现场。
        if (rpcId.isNotBlank()) {
            val staleFailed = optimistic.filter { shouldClearFailedNotice(it.requestId, rpcId) }
            if (staleFailed.isNotEmpty()) {
                optimistic.removeAll(staleFailed.toSet())
                emitItemsChanged(force = true)
            }
        }
        // 内容兜底撤下同内容且时间/序号合理的失败红条（例如 BOT 模式无 requestId 或老网关无 rpcId）
        val contentMatchedFailed = optimistic.filter {
            it.failed != null &&
                (it.requestId.isBlank() || rpcId.isBlank()) &&
                normalizeUserTextForMatch(it.text) == cleanText &&
                it.images == images && it.files == files &&
                isNotOlderThanAttempt(it)
        }
        if (contentMatchedFailed.isNotEmpty()) {
            optimistic.removeAll(contentMatchedFailed.toSet())
            emitItemsChanged(force = true)
        }
        val match = if (rpcId.isNotBlank()) {
            // 真实行带身份时：先精确匹配同 requestId；若无精确匹配，再允许匹配 BOT 模式
            // 产生的无 requestId 乐观项（showBotOptimistic 不经 session/prompt，没有客户端 requestId，
            // 且服务端可能注入 <scene-navigation> 等记忆前缀）。
            optimistic.firstOrNull { it.failed == null && it.requestId == rpcId }
                ?: optimistic.filter {
                    it.failed == null && it.requestId.isBlank() &&
                        normalizeUserTextForMatch(it.text) == cleanText &&
                        it.images == images && it.files == files &&
                        isNotOlderThanAttempt(it)
                }.singleOrNull()
        } else {
            // BOT 模式 / 老网关无 rpcId：先剥离服务端注入的记忆标签再比对，仅唯一候选时移除。
            optimistic.filter {
                it.failed == null &&
                    normalizeUserTextForMatch(it.text) == cleanText &&
                    it.images == images && it.files == files &&
                    isNotOlderThanAttempt(it)
            }.singleOrNull()
        } ?: return false
        optimistic.remove(match)
        return true
    }

    /** 手动关闭一条底部「发送失败」提示，可选返回原文供回填输入框。 */
    fun dismissFailedNotice(localKey: String): String? {
        val target = optimistic.firstOrNull { it.localKey == localKey && it.failed != null } ?: return null
        optimistic.remove(target)
        emitItemsChanged(force = true)
        return target.text
    }

    /** 清理本会话中已过时的发送失败红条（如用户随后成功发出新消息或新回合启动后，不再永久压在底部）。 */
    fun clearFailedNotices(beforeTimeMillis: Long = Long.MAX_VALUE) {
        val removed = optimistic.removeAll { it.failed != null && it.createdAt <= beforeTimeMillis }
        if (removed) emitItemsChanged(force = true)
    }

    /**
     * BOT 模式专用：HTTP dispatch（bot.dispatch）不经过 [prompt] 的乐观层，
     * 消息要等异步 follow 回灌才显示；归档/删除后 live 还挂在旧 session 时会更慢。
     * 发送前先插一条本地 User 气泡，立即可见；follow 回灌真实 user/message 时
     * 由 [confirmOptimistic]（自动剥离 `<scene-navigation>` 等记忆前缀）自动撤下，不会重复或积压底部。
     *
     * @return 回滚句柄：dispatch 失败时调用，撤下乐观气泡。
     */
    fun showBotOptimistic(
        text: String,
        images: Int = 0,
        files: Int = 0,
        requestId: String = "",
    ): () -> Unit {
        val localKey = "opt-bot-${UUID.randomUUID()}"
        val o = Optimistic(
            localKey = localKey,
            text = text,
            images = images,
            files = files,
            requestId = requestId,
            baselineMaxSeq = currentDurableMaxSeq(),
        )
        optimistic.add(o)
        emitItemsChanged(force = true)
        // BOT 乐观气泡看门狗：若 follow 回灌丢帧或内容经过服务端改写未能精确配对，
        // 一旦本会话出现更新的真实行或超时仍未匹配，主动清理避免永久积压底部。
        scope.launch { watchBotOptimistic(localKey) }
        return { optimistic.remove(o); emitItemsChanged(force = true) }
    }

    /**
     * BOT 模式运行中插话/排队专用：先进入 QueueDock 占位（不往聊天流底部硬插重复气泡），
     * 等 `bot.dispatch` 把消息注入 DSH 原生 `agent.inbox` 后由 `inbox` 投影接管。
     *
     * @return 回滚句柄：dispatch 失败时调用，立即撤下本地排队占位。
     */
    fun showBotQueuePending(
        requestId: String,
        text: String,
        mode: String,
        imageCount: Int = 0,
        fileCount: Int = 0,
    ): () -> Unit {
        val normalizedMode = if (mode == "steer") "steer" else "queue"
        val item = QueuedMessageItem(
            id = "pending-$requestId",
            text = text,
            imageCount = imageCount,
            fileCount = fileCount,
            editable = false,
            placement = if (normalizedMode == "steer") "steering" else "sending",
            requestId = requestId,
        )
        pendingQueueSubmissions.add(item)
        publishQueue()
        return {
            if (pendingQueueSubmissions.removeAll { it.requestId == requestId }) {
                publishQueue()
            }
        }
    }

    /**
     * BOT 运行中 `bot.dispatch` 成功返回后：立即拉一次 `inbox` 投影让真实排队条目（带服务端 itemId，
     * 支持编辑/移除/插话）接管本地占位，并启动兜底清理避免占位残留在 QueueDock。
     */
    fun confirmBotQueueSubmitted(requestId: String, mode: String) {
        if (requestId.isBlank()) return
        val normalizedMode = if (mode == "steer") "steer" else "queue"
        scope.launch {
            runCatching { refreshProjections() }
            if (normalizedMode == "steer") {
                kotlinx.coroutines.delay(250)
                if (pendingQueueSubmissions.removeAll { it.requestId == requestId }) {
                    publishQueue()
                }
            }
            kotlinx.coroutines.delay(500)
            if (pendingQueueSubmissions.any { it.requestId == requestId } && !_runningFlow.value) {
                pendingQueueSubmissions.removeAll { it.requestId == requestId }
                publishQueue()
            }
            kotlinx.coroutines.delay(30_000)
            runCatching { sweepStaleQueueSubmission(requestId) }
        }
    }

    private suspend fun watchBotOptimistic(localKey: String) {
        for (step in 0 until 24) {
            kotlinx.coroutines.delay(if (step < 3) 4_000L else 8_000L)
            val o = optimistic.firstOrNull { it.localKey == localKey } ?: return
            if (o.failed != null || o.orphaned) return
            val items = transcript.items()
            val oClean = normalizeUserTextForMatch(o.text)
            val delivered = isContentDelivered(o) || items.any { item ->
                !item.optimistic &&
                    item.kind == ChatTranscript.Kind.User &&
                    (if (item.seq >= 0 && o.baselineMaxSeq >= 0) item.seq > o.baselineMaxSeq else item.time >= o.createdAt - 5_000L) &&
                    normalizeUserTextForMatch(item.text) == oClean
            }
            if (delivered) {
                if (optimistic.remove(o)) emitItemsChanged(force = true)
                return
            }
            // 若在发送后已经出现更新的真实 Assistant 回复且回合已结束，说明服务端早已消费该消息
            if (!agentIsRunning() && step >= 1) {
                val hasNewerReply = items.any { item ->
                    !item.optimistic &&
                        item.kind == ChatTranscript.Kind.Assistant &&
                        (if (item.seq >= 0 && o.baselineMaxSeq >= 0) item.seq > o.baselineMaxSeq else item.time >= o.createdAt - 2_000L)
                }
                if (hasNewerReply) {
                    if (optimistic.remove(o)) emitItemsChanged(force = true)
                    return
                }
            }
        }
        val stale = optimistic.firstOrNull { it.localKey == localKey && it.failed == null } ?: return
        if (!agentIsRunning() && optimistic.remove(stale)) {
            emitItemsChanged(force = true)
        }
    }

    /**
     * snapshot 首帧回灌（重连/resync/切会话）时，按真实 user 行的 rpcId 批量清理乐观项。
     * 卡顿场景下 follow 断开后 user 事件随 snapshot 一次性重放，走不到增量分支的
     * confirmOptimistic，若不清理，乐观气泡会与真实行叠加成“连发两条”。
     */
    private fun reconcileOptimisticFromSnapshot(events: List<ChatTranscript.Event>) {
        if (optimistic.isEmpty()) return
        var changed = false
        for (e in events) {
            if (e.type != "user/message") continue
            val src = e.data["source"] as? JsonObject
            if ((src?.str("kind") ?: "user") != "user") continue
            val rpcId = src?.str("rpcId").orEmpty()
            // 与增量路径共用同一套配对：rpcId 精确；缺失或 BOT 乐观项走剥离注入标签后的唯一内容兜底。
            if (confirmOptimistic(mdTextOf(e.data), mdImageCountOf(e.data), mdFileCountOf(e.data), rpcId, e.time, e.seq)) {
                changed = true
            }
        }
        // 二次对账：针对已有 transcript 真实行再检查一次，防止增量合并/缓存回灌遗漏
        val remaining = optimistic.toList()
        for (o in remaining) {
            if (o.failed != null || o.orphaned) continue
            if (isPromptConfirmed(o.requestId) || isContentDelivered(o)) {
                if (optimistic.remove(o)) changed = true
            }
        }
        if (changed) emitItemsChanged(force = true)
    }

    /** 回合结束时清理已落地但因隧道抖动残留的乐观气泡，防止积压在会话栏底部。 */
    private fun reconcileOptimisticAfterTurnEnd() {
        if (optimistic.isEmpty()) return
        var changed = false
        for (o in optimistic.toList()) {
            if (o.orphaned || o.failed != null) continue
            if (isPromptConfirmed(o.requestId) || isContentDelivered(o)) {
                if (optimistic.remove(o)) changed = true
            }
        }
        if (changed) emitItemsChanged(force = true)
    }

    /** transcript 里是否已有这条 requestId 的真实 user 行（只有被 claim 之后才会有）。 */
    private fun isPromptConfirmed(requestId: String): Boolean =
        requestId.isNotBlank() &&
            transcript.items().any { it.rpcId.isNotEmpty() && it.rpcId == requestId }

    /**
     * 内容兜底：就算这条真实行没有带 rpcId（老网关 / snapshot 重放 / 投影与事件两条通道的字段差异），
     * 只要流里出现了「这条之后」的、内容完全一致的真实 user 行，就说明它已经被 claim 并执行了。
     *
     * 没有这层兜底，被服务端 claim 掉（inbox 里消失）但 rpcId 没认出来的排队消息，
     * 会被「排队消息未被执行」误判成孤儿：气泡明明已经在流里、回合已经在跑，
     * 却把原文又塞回输入框，并弹一条「排队消息未被执行」。
     */
    private fun isContentDelivered(o: Optimistic): Boolean {
        if (o.text.isBlank() && o.images == 0 && o.files == 0) return false
        val oClean = normalizeUserTextForMatch(o.text)
        // 多个同内容 attempt 同时在途时不猜 FIFO；只有 requestId 或稳定 key 才能证明归属。
        val sameContentAttempts = optimistic.count { candidate ->
            candidate.failed == null &&
                normalizeUserTextForMatch(candidate.text) == oClean &&
                candidate.images == o.images && candidate.files == o.files
        }
        if (sameContentAttempts != 1) return false
        return transcript.items().any { item ->
            isMatchingDeliveredUser(item, o.text, o.images, o.files, o.createdAt, o.requestId, o.baselineMaxSeq)
        }
    }

    /**
     * 同 [refreshProjections]，但把“这次刷新到底成没成功”返回给调用方。
     * 对账时绝不能把网络失败当成“服务端没有这条消息”，否则一次抖动就会白白撤掉用户的消息。
     */
    private suspend fun refreshProjectionsChecked(): Boolean {
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) return false
        return runCatching {
            val v = rpc.call("session/projections", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid) })
            })
            // 半路切了会话：旧会话的投影绝不能写进新会话的卡片/统计/权限。
            if (sid != sessionId) return@runCatching false
            val values = v["values"] as? JsonObject ?: return@runCatching false
            applyProjectionValues(values, partial = false)
            true
        }.getOrDefault(false)
    }

    /**
     * 复核“这条 prompt 服务端到底执行没执行”。
     * claim（把 inbox 项搬进 transcript）与 inbox 投影刷新是两条通道，事件可能乱序到达：
     * 只看一次容易把“刚被 claim”误判成“被丢弃”，所以刷新投影 + 等一小段再各确认一次。
     *
     * 三条硬门槛（缺一条就会把“已经执行”的消息误判成孤儿）：
     * 1. rpcId 认出来了，或者内容兜底认出来了 → 已经落地，绝不是孤儿；
     * 2. 会话正在跑（有回合在动）→ 绝不下“没被执行”的结论，claim 与事件回灌存在毫秒级时序差；
     * 3. 投影没刷成功 → 证明不了服务端没有它，按“仍在排队”处理。
     * @return true 表示仍在排队（inbox 里还有 / 无法证明服务端没有它），调用方不要当成丢弃。
     */
    private suspend fun promptStillPending(o: Optimistic): Boolean {
        val requestId = o.requestId
        if (isPromptConfirmed(requestId)) return false
        if (isContentDelivered(o)) return false
        if (agentIsRunning()) return true
        val refreshed = refreshProjectionsChecked()
        if (isPromptConfirmed(requestId)) return false
        if (isContentDelivered(o)) return false
        if (agentIsRunning()) return true
        if (projectedInboxItems.any { it.requestId == requestId }) return true
        if (!refreshed) return true
        kotlinx.coroutines.delay(700)
        val declared = shouldDeclareOrphan(
            delivered = hasDeliveryProof(o),
            running = agentIsRunning(),
            inInbox = projectedInboxItems.any { it.requestId == requestId },
            projectionsFresh = true,
        )
        return !declared
    }

    /** 当前会话是否真的在跑（本地 running 标记 + transcript 的回合状态，两者任一即可）。 */
    private fun agentIsRunning(): Boolean = _runningFlow.value || transcript.running

    /** 这条 attempt 是否已有落地证据（rpcId 精确命中，或内容兜底命中）。 */
    private fun hasDeliveryProof(o: Optimistic): Boolean =
        isPromptConfirmed(o.requestId) ||
            isContentDelivered(o)

    /**
     * 判定服务端不会执行这条 prompt：撤下聊天流里的假气泡、清掉本地队列占位，原文交回输入框。
     * 服务端并没有这条消息（既无 user/message，也不在 inbox），所以重发不会造成重复。
     */
    private fun markOrphaned(requestId: String, localKey: String, reason: String) {
        if (isPromptConfirmed(requestId)) return
        val o = optimistic.firstOrNull { it.localKey == localKey }?.takeIf { !it.orphaned } ?: return
        // 双保险：真实行已经在流里（哪怕 rpcId 没认出来）→ 消息确实发出去了，
        // 只清掉乐观项，绝不把原文再塞回输入框（那会让同一条消息在气泡和输入框里各出现一次）。
        if (isContentDelivered(o)) {
            o.orphaned = true
            optimistic.remove(o)
            pendingQueueSubmissions.removeAll { it.requestId == requestId }
            publishQueue()
            emitItemsChanged(force = true)
            return
        }
        o.orphaned = true
        optimistic.remove(o)
        pendingQueueSubmissions.removeAll { it.requestId == requestId }
        publishQueue()
        emitItemsChanged(force = true)
        // 用户自己移除的排队项：撤掉乐观项即可，不再把原文塞回输入框打扰他。
        if (userRemovedRequests.remove(requestId)) return
        onOrphanedDraft?.invoke(o.text, reason)
    }

    /**
     * 用服务端 `inbox` 投影校正乐观发送层。
     * 出现在 next-turn / next-step → 记为“已被服务端收下”（聊天流里由 QueueDock 代表，不重复画气泡）；
     * 曾经收下、这次却不在、transcript 里也没有 → 复核后判定排队项被服务端丢弃。
     * 这是那次「排队项被取消式移除」事故的正面修复：不靠猜，用投影对账。
     */
    private fun reconcileOptimisticWithInbox(admitted: Set<String>) {
        if (optimistic.isEmpty()) return
        for (o in optimistic) {
            if (o.orphaned || o.failed != null || o.requestId.isBlank()) continue
            if (o.requestId in admitted) {
                o.seenInQueue = true
                continue
            }
            if (!o.seenInQueue) continue
            if (isPromptConfirmed(o.requestId)) continue
            if (!verifyingOrphans.add(o.requestId)) continue
            scope.launch {
                try {
                    if (!promptStillPending(o)) {
                        markOrphaned(o.requestId, o.localKey, "排队消息未被执行")
                    }
                } finally {
                    verifyingOrphans.remove(o.requestId)
                }
            }
        }
    }

    /**
     * 发送后看门狗：把“发出去了但其实没生效”的乐观气泡收干净。
     * 三种结局：进了 inbox（正常排队，继续等）/ 回灌成 user/message（正常结束）/ 两者皆无（孤儿）。
     * 进过队列又被移除的第 6 秒就处理，最迟 30 秒兜底，不会再永久挂一条假消息。
     */
    private suspend fun watchOptimistic(requestId: String, localKey: String) {
        // 持续复核直到该乐观项落地、被判孤儿或会话关闭/切换：
        // 之前只循环 3 次（~22s），隧道抖动或长回合期间投影失败一次就会直接退出，
        // 导致这条乐观气泡永久积压在会话栏底部。
        for (step in 0 until 36) {
            val waitMs = when {
                step == 0 -> 6_000L
                step < 3 -> 8_000L
                else -> 10_000L
            }
            kotlinx.coroutines.delay(waitMs)
            if (sessionClosed) return
            val o = optimistic.firstOrNull { it.localKey == localKey } ?: return
            if (o.failed != null || o.orphaned) return
            if (isPromptConfirmed(requestId) || isContentDelivered(o)) {
                if (optimistic.remove(o)) emitItemsChanged(force = true)
                return
            }
            if (projectedInboxItems.any { it.requestId == requestId }) {
                o.seenInQueue = true
                continue
            }
            if (o.seenInQueue || step >= 2) {
                if (!promptStillPending(o)) {
                    markOrphaned(
                        requestId,
                        localKey,
                        if (o.seenInQueue) "排队消息未被执行" else "发送未确认",
                    )
                    return
                }
            }
        }
    }

    /** 会话目录变化信号（新增/删除/标题/运行状态）→ 选择页据此实时刷新。 */
    private val _catalogDirty = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val catalogDirty: SharedFlow<Unit> = _catalogDirty

    /** ---------------------------------------------------------------
     * 官方交互卡片（提问 / 计划审查 / 审批 / 行动卡）——一比一对接 DSH。
     * 来源是 session/projections 的 wire value，不是自定义 follow 事件：
     *   values.userQuestions / values.actionCards / values.plan / values.todos
     * ------------------------------------------------------------- */
    private val _cardsFlow = MutableStateFlow<List<DshCards.Card>>(emptyList())
    /** UI 订阅：当前会话所有待处理/已结算的卡片。 */
    val cardsFlow: StateFlow<List<DshCards.Card>> = _cardsFlow

    /** 任务清单（`todos` 投影）：官方对话页在会话顶部展示的计划进度。 */
    private val _todosFlow = MutableStateFlow<List<DshCards.Todo>>(emptyList())
    val todosFlow: StateFlow<List<DshCards.Todo>> = _todosFlow

    /** 长期目标状态（`goal` 投影、`/goal` 指令回执或 `contextKind == "goal"` 注入兜底）。 */
    private val _goalFlow = MutableStateFlow<DshCards.GoalState?>(null)
    val goalFlow: StateFlow<DshCards.GoalState?> = _goalFlow

    /** 计划模式状态（`plan` 投影）。 */
    private val _planModeFlow = MutableStateFlow<DshCards.PlanModeState?>(null)
    val planModeFlow: StateFlow<DshCards.PlanModeState?> = _planModeFlow

    @Volatile private var hasServerGoalProjection: Boolean = false

    /** 正在执行的外部子进程项（严格对齐 DSH `job/list` 后台作业与前台正在运行的 Shell 命令）。 */
    data class RunningCommandItem(
        val id: String,
        val label: String,
        val progress: String = "",
        val source: String = "job", // "job" | "tool"
        val stopping: Boolean = false,
    )

    private val _jobsFlow = MutableStateFlow<List<RunningCommandItem>>(emptyList())
    val jobsFlow: StateFlow<List<RunningCommandItem>> = _jobsFlow
    private val _runningCommandsFlow = MutableStateFlow<List<RunningCommandItem>>(emptyList())
    val runningCommandsFlow: StateFlow<List<RunningCommandItem>> = _runningCommandsFlow
    private val stoppingCommandIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var jobsWatchJob: Job? = null

    /** 本地标记运行中命令（含前台 Shell 工具）为停止中，给过程胶囊即时禁用与视觉反馈。 */
    fun markCommandStopping(id: String, stopping: Boolean) {
        if (id.isBlank()) return
        if (stopping) stoppingCommandIds.add(id) else stoppingCommandIds.remove(id)
        _runningCommandsFlow.value = _runningCommandsFlow.value.map {
            if (it.id == id) it.copy(stopping = stopping) else it
        }
    }

    private fun publishRunningCommands(itemsSnapshot: List<ChatTranscript.ChatItem>? = null) {
        val out = LinkedHashMap<String, RunningCommandItem>()
        for (job in _jobsFlow.value) {
            out[job.id] = if (job.id in stoppingCommandIds) job.copy(stopping = true) else job
        }
        val items = itemsSnapshot ?: transcript.items()
        val activeToolIds = HashSet<String>()
        for (it in items) {
            if (it.kind != ChatTranscript.Kind.Tool) continue
            // 仅外部终端/Shell 命令处于实际 RUNNING 状态才显示，排除 STREAMING 传参、模型思考、读文件/搜索等
            if (it.toolStatus != ChatTranscript.ToolStatus.RUNNING) continue
            val t = it.tool ?: continue
            val name = t.name
            val isExternalShell = name in setOf("bash", "pwsh", "exec_command", "write_stdin") ||
                name.startsWith("terminal_")
            if (!isExternalShell) continue
            val label = com.dsh.remote.ui.screens.chat.DshChatModel.liveToolDetail(name, t.arguments)
                .ifBlank { name }
            if (out.values.any { it.label == label }) continue
            val itemId = t.callId.ifBlank { it.key }
            activeToolIds.add(itemId)
            val key = "tool:$itemId"
            out[key] = RunningCommandItem(
                id = itemId,
                label = label,
                progress = "",
                source = "tool",
                stopping = itemId in stoppingCommandIds,
            )
        }
        // 已结束的命令自动清理停止中标记
        if (stoppingCommandIds.isNotEmpty()) {
            val activeJobIds = _jobsFlow.value.mapTo(HashSet()) { it.id }
            stoppingCommandIds.removeAll { it !in activeToolIds && it !in activeJobIds }
        }
        val next = out.values.toList()
        if (_runningCommandsFlow.value != next) {
            _runningCommandsFlow.value = next
        }
    }

    /** 排队 / 插话收件箱条目（来自 `inbox` 投影的 `next-turn` / `next-step` 与本地发送中占位）。 */
    data class QueuedMessageItem(
        val id: String,
        val text: String,
        val imageCount: Int = 0,
        val fileCount: Int = 0,
        val editable: Boolean = true,
        val placement: String = "queued", // queued | steering | sending
        val requestId: String? = null,
    )
    private val _queueFlow = MutableStateFlow<List<QueuedMessageItem>>(emptyList())
    val queueFlow: StateFlow<List<QueuedMessageItem>> = _queueFlow
    @Volatile private var projectedInboxItems: List<QueuedMessageItem> = emptyList()
    private val pendingQueueSubmissions = java.util.concurrent.CopyOnWriteArrayList<QueuedMessageItem>()
    // 队列操作本地先行层（移除 / 立即插话 / 编辑）：点击 0ms 生效，失败按代次精确回滚
    private val queueRemoveIntent = LocalFirstOverlay<String, Boolean>()
    private val queueSteerIntent = LocalFirstOverlay<String, Boolean>()
    private val queueEditIntent = LocalFirstOverlay<String, String>()

    private fun publishQueue() {
        val admittedReqIds = projectedInboxItems.mapNotNullTo(HashSet()) { it.requestId }
        val pending = pendingQueueSubmissions.filter { it.requestId !in admittedReqIds }
        val combined = projectedInboxItems + pending
        val removed = queueRemoveIntent.snapshot().filterValues { it }.keys
        val steered = queueSteerIntent.snapshot().filterValues { it }.keys
        val edited = queueEditIntent.snapshot()
        _queueFlow.value = applyQueueOverlay(combined, removed, steered, edited)
    }

    /** 服务端官方斜杠命令目录（`commands/list`）。 */
    data class SlashCommandOption(
        val name: String,
        val description: String,
        val definitionId: String? = null,
        val inputHint: String? = null,
        val supportsAttachments: Boolean = false,
    )
    private val _commandsFlow = MutableStateFlow<List<SlashCommandOption>>(emptyList())
    val commandsFlow: StateFlow<List<SlashCommandOption>> = _commandsFlow

    /** 各轮次最终交付产物与改动文件宣告（`deliverables/presented` + `workspace/changes`）。 */
    private val _deliverablesFlow = MutableStateFlow<Map<Int, DshDeliverables.TurnDeliverables>>(emptyMap())
    val deliverablesFlow: StateFlow<Map<Int, DshDeliverables.TurnDeliverables>> = _deliverablesFlow

    /** `GET /api/changes.summary` 按事件 seq 缓存的本轮文件改动摘要。 */
    private val _changesSummaryFlow = MutableStateFlow<Map<Int, DshDeliverables.ChangesSummary>>(emptyMap())
    val changesSummaryFlow: StateFlow<Map<Int, DshDeliverables.ChangesSummary>> = _changesSummaryFlow
    private val pendingSummarySeqs = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** `GET /api/present.host` 宿主机桌面打开能力信息。 */
    private val _hostDesktopFlow = MutableStateFlow<DshDeliverables.HostDesktopInfo?>(null)
    val hostDesktopFlow: StateFlow<DshDeliverables.HostDesktopInfo?> = _hostDesktopFlow
    @Volatile private var lastDeliverablesVersion = -1

    /** 运行中状态与当前 Turn 开始时间戳（实时驱动“深度求索中，用时 Xs”）。 */
    private val _runningFlow = MutableStateFlow(false)
    val runningFlow: StateFlow<Boolean> = _runningFlow

    private val _turnStartTimeFlow = MutableStateFlow<Long?>(null)
    val turnStartTimeFlow: StateFlow<Long?> = _turnStartTimeFlow

    // ── 流体云/灵动岛：当前会话最新一步动作 + 各会话运行起点 ──────────────────
    private val _activityFlow = MutableStateFlow<ActivityTrace?>(null)
    val activityFlow: StateFlow<ActivityTrace?> = _activityFlow

    /** 每个会话本轮运行的起点（wall clock），多会话计时锚点。 */
    private val runningSinceBySession = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun runningSinceSnapshot(): Map<String, Long> = runningSinceBySession.toMap()

    /** 由 IslandSource 上报：会话 running 翻转时维护运行起点锚点。 */
    fun noteRunningForIsland(sid: String, running: Boolean) {
        val now = System.currentTimeMillis()
        if (running) {
            runningSinceBySession.putIfAbsent(sid, now)
        } else {
            runningSinceBySession.remove(sid)
        }
    }

    /** 实时工具越权审批请求（来自 `$events` waterfall `approval/request`）。 */
    data class PendingApproval(
        val eventId: String,
        val agentId: String,
        val toolName: String,
        val callId: String,
        val reason: String,
    )
    private val _approvalsFlow = MutableStateFlow<List<PendingApproval>>(emptyList())
    val approvalsFlow: StateFlow<List<PendingApproval>> = _approvalsFlow

    /** 全局挂起的工具审批请求（按 eventId 存储，不随切会话或启动时 sessionId 尚未就绪而丢弃）。 */
    private val pendingApprovalsById = java.util.concurrent.ConcurrentHashMap<String, PendingApproval>()

    /** `$events` waterfall `user-questions/request`：阻塞/前台限时提问必须经 `$events/result` 提交。 */
    private data class PendingQuestionWaterfall(
        val eventId: String,
        val agentId: String,
        val card: DshCards.Card,
    )
    private val pendingQuestionWaterfalls = java.util.concurrent.ConcurrentHashMap<String, PendingQuestionWaterfall>()

    /** 从 tool/call 构建的卡片（按 callId 索引）；投影刷新时与投影卡片合并去重。 */
    private val toolCards = java.util.concurrent.ConcurrentHashMap<String, DshCards.Card>()
    /** 本地先行隐藏的卡片 / 审批（点击提交/批准/忽略后 0ms 收起，RPC 失败按代次精准回滚）。 */
    private val cardDismissIntent = LocalFirstOverlay<String, Boolean>()
    private val approvalDismissIntent = LocalFirstOverlay<String, Boolean>()

    private fun publishApprovals() {
        val sid = sessionId
        if (sid.isBlank()) {
            _approvalsFlow.value = emptyList()
            return
        }
        val dismissed = approvalDismissIntent.snapshot().filterValues { it }.keys
        val dedup = LinkedHashMap<String, PendingApproval>()
        for (pa in pendingApprovalsById.values) {
            if (pa.agentId != sid && pa.agentId.isNotBlank()) continue
            if (pa.eventId in dismissed || (pa.callId.isNotBlank() && pa.callId in dismissed)) continue
            val key = pa.callId.ifBlank { pa.eventId }
            dedup[key] = pa
        }
        _approvalsFlow.value = dedup.values.toList()
    }

    /**
     * 收到 ask_user_question / propose_action 的 tool/call：
     * 立即构建卡片并入流（投影不含阻塞版调用，这是唯一来源）。
     */
    // ── 流体云：从工具事件更新当前会话最新动作 ──────────────────────────────
    private fun updateIslandActivity(e: ChatTranscript.Event) {
        val sid = sessionId.ifBlank { return }
        when (e.type) {
            "tool/call" -> {
                val name = e.data.str("name") ?: return
                val kind = com.dsh.remote.ui.screens.chat.DshChatModel.classifyActivity(name)
                val detail = com.dsh.remote.island.IslandText.detailOf(kind, e.data.str("arguments"), name)
                _activityFlow.value = ActivityTrace(
                    sid = sid, kind = kind,
                    label = com.dsh.remote.island.IslandText.capsuleLabel(kind),
                    detail = detail, updatedAt = System.currentTimeMillis(),
                )
            }
            "turn/start" -> {
                runningSinceBySession.putIfAbsent(sid, System.currentTimeMillis())
                _activityFlow.value = ActivityTrace(
                    sid = sid, kind = com.dsh.remote.ui.screens.chat.DshChatModel.ActivityKind.THINKING,
                    label = com.dsh.remote.island.IslandText.capsuleLabel(
                        com.dsh.remote.ui.screens.chat.DshChatModel.ActivityKind.THINKING
                    ),
                    detail = "", updatedAt = System.currentTimeMillis(),
                )
            }
            "turn/end" -> {
                runningSinceBySession.remove(sid)
                _activityFlow.value = null
            }
        }
    }

    private fun onCardToolCall(e: ChatTranscript.Event) {
        val callId = e.data.str("callId") ?: e.data.str("id") ?: return
        val name = e.data.str("name") ?: return
        val card = DshCards.cardOfToolCall(callId, name, e.data.str("arguments")) ?: return
        toolCards[callId] = card
        _cardsFlow.value = mergeCards()
        notifyCardIfNew(sessionId, card)
    }

    /** 从当前 transcript 扫描尚未收到 tool/result 的 ask_user_question / propose_action，防止重启或 snapshot 重建丢失卡片。 */
    private fun rebuildUnresolvedToolCardsFromTranscript() {
        val settledIds = projectedCards.filter { it.settled }.mapTo(HashSet()) { it.callId }
        val activeIds = HashSet<String>()
        for (item in transcript.items()) {
            if (item.kind != ChatTranscript.Kind.Tool) continue
            val t = item.tool ?: continue
            if (t.name != "ask_user_question" && t.name != "propose_action") continue
            val cid = t.callId
            if (cid.isBlank()) continue
            val unresolved = item.toolStatus == ChatTranscript.ToolStatus.RUNNING ||
                item.toolStatus == ChatTranscript.ToolStatus.AWAITING_APPROVAL ||
                item.toolStatus == ChatTranscript.ToolStatus.STREAMING
            if (unresolved && cid !in settledIds) {
                activeIds += cid
                if (!toolCards.containsKey(cid)) {
                    DshCards.cardOfToolCall(cid, t.name, t.arguments)?.let { card ->
                        toolCards[cid] = card
                    }
                }
            } else {
                toolCards.remove(cid)
            }
        }
        _cardsFlow.value = mergeCards()
    }

    /** 投影卡片 + waterfall 提问卡 + 工具行卡片合并（按 callId 与未结算内容签名双重去重，同时尊重本地先行提交意图）。 */
    private fun mergeCards(): List<DshCards.Card> {
        val sid = sessionId
        val activeWaterfalls = pendingQuestionWaterfalls.values
            .filter { wf -> sid.isBlank() || wf.agentId.isBlank() || wf.agentId == sid }
            .map { it.card }
        val merged = DshCards.mergeCardsList(
            projected = projectedCards,
            waterfalls = activeWaterfalls,
            toolCards = toolCards.values,
        )
        val dismissed = cardDismissIntent.snapshot().filterValues { it }.keys
        if (dismissed.isEmpty()) return merged
        return merged.filterNot { !it.settled && it.callId in dismissed }
    }

    @Volatile private var projectedCards: List<DshCards.Card> = emptyList()

    /** 应用服务端投影值字典（来自 `session/projections`、`session/follow` snapshot 或 `session/control` 增量推送）。 */
    private fun applyProjectionValues(
        values: JsonObject,
        partial: Boolean = false,
        fromSnapshot: Boolean = false,
    ) {
        if (!partial || values.containsKey("userQuestions") || values.containsKey("actionCards")) {
            val uq = values["userQuestions"] as? JsonObject
            val ac = values["actionCards"] as? JsonObject
            if (!partial || values.containsKey("userQuestions")) {
                latestProjectedQuestions = DshCards.parseUserQuestions(uq)
            }
            if (!partial || values.containsKey("actionCards")) {
                latestProjectedActions = DshCards.parseActionCards(ac)
            }
            projectedCards = latestProjectedQuestions + latestProjectedActions
            for (c in projectedCards) {
                if (c.settled) {
                    toolCards.remove(c.callId)
                } else if (fromSnapshot) {
                    // 切换/首次加载历史会话快照时，将既有卡片标记为已见，避免打开旧会话连弹历史通知
                    notifiedCardIds.add(c.callId)
                } else {
                    notifyCardIfNew(sessionId, c)
                }
            }
            _cardsFlow.value = mergeCards()
        }
        if (!partial || values.containsKey("todos")) {
            _todosFlow.value = DshCards.parseTodos(values["todos"])
        }
        if (!partial || values.containsKey("goal")) {
            if (values.containsKey("goal")) {
                hasServerGoalProjection = true
                _goalFlow.value = DshCards.parseGoal(values["goal"])
            } else if (!partial && !hasServerGoalProjection) {
                // 服务端投影未包含 goal 字段时，保留指令回执/上下文注入同步出的状态
                hydrateGoalFromTranscriptIfAbsent()
            }
        }
        if (!partial || values.containsKey("plan")) {
            _planModeFlow.value = DshCards.parsePlanMode(values["plan"])
        }
        if (!partial || values.containsKey("inbox")) {
            val inboxObj = values["inbox"] as? JsonObject
            val parsed = parseInboxProjection(inboxObj)
            projectedInboxItems = parsed
            val admittedIds = parsed.mapNotNullTo(HashSet()) { it.requestId }
            if (admittedIds.isNotEmpty()) {
                pendingQueueSubmissions.removeAll { it.requestId in admittedIds }
            }
            publishQueue()
            // 对账乐观发送层：进了 inbox 记为排队中；曾经在、现在没了且 transcript 里也没有 → 判定被丢弃。
            reconcileOptimisticWithInbox(admittedIds)
        }
        (values["permissions"] as? JsonObject)?.get("currentValue")
            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?.takeIf { it.isNotEmpty() }
            ?.let { if (!hasPendingPermSync()) _permissionFlow.value = it }
        if (!partial || values.containsKey("agentPreset")) {
            val presetVal = values.str("agentPreset")
            if (!presetVal.isNullOrBlank()) _agentPresetFlow.value = presetVal
        }
        (values["modelSelection"] as? JsonObject)?.let { ms ->
            val next = (ms["next"] as? JsonObject) ?: (ms["current"] as? JsonObject)
            val provider = next.str("provider")
            val model = next.str("model")
            val effort = next.str("reasoningEffort")
            if (!provider.isNullOrBlank() && !model.isNullOrBlank() && !hasPendingModelSync()) {
                val matched = _modelCatalog.value?.firstOrNull { it.provider == provider && it.modelId == model }
                _currentModel.value = ModelSelection(
                    provider = provider,
                    model = model,
                    modelName = matched?.modelName ?: model,
                    reasoningEffort = effort ?: matched?.defaultEffort,
                )
            }
        }
        if (!partial || values.containsKey("sessionStats") || values.containsKey("tokenUsage") ||
            values.containsKey("contextUsage") || values.containsKey("contextStats") ||
            values.containsKey("context") || values.containsKey("compaction")
        ) {
            if (values.containsKey("sessionStats")) latestStatsObj = values["sessionStats"] as? JsonObject
            if (values.containsKey("tokenUsage")) latestUsageObj = values["tokenUsage"] as? JsonObject
            if (values.containsKey("contextUsage")) latestContextObj = values["contextUsage"] as? JsonObject
            else if (values.containsKey("contextStats")) latestContextObj = values["contextStats"] as? JsonObject
            else if (values.containsKey("context")) latestContextObj = values["context"] as? JsonObject
            if (values.containsKey("compaction")) latestCompactionObj = values["compaction"] as? JsonObject
            recomputeUsageStats()
        }
    }

    @Volatile private var latestProjectedQuestions: List<DshCards.Card> = emptyList()
    @Volatile private var latestProjectedActions: List<DshCards.Card> = emptyList()
    @Volatile private var latestStatsObj: JsonObject? = null
    @Volatile private var latestUsageObj: JsonObject? = null
    @Volatile private var latestContextObj: JsonObject? = null
    @Volatile private var latestCompactionObj: JsonObject? = null

    private fun JsonObject?.numLong(vararg keys: String): Long? {
        if (this == null) return null
        for (k in keys) {
            val v = (get(k) as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
            if (v != null) return v
        }
        return null
    }

    private fun JsonObject?.numDouble(vararg keys: String): Double? {
        if (this == null) return null
        for (k in keys) {
            val v = (get(k) as? JsonPrimitive)?.doubleOrNull
            if (v != null) return v
        }
        return null
    }

    private fun recomputeUsageStats() {
        val stats = latestStatsObj
        val usage = latestUsageObj
        val ctx = latestContextObj
        val comp = latestCompactionObj
        if (stats == null && usage == null && ctx == null && comp == null) return
        val turns = (stats?.get("turns") as? JsonPrimitive)?.intOrNull ?: 0
        val steps = (stats?.get("steps") as? JsonPrimitive)?.intOrNull ?: 0
        val decodeMs = stats.numDouble("decodeMs") ?: 0.0
        val decodeTokens = stats.numDouble("decodeTokens") ?: 0.0
        val modelMs = stats.numLong("modelMs", "llmMs", "modelDurationMs") ?: 0L
        val toolMs = stats.numLong("toolMs", "toolsMs", "toolDurationMs") ?: 0L
        val avgTtftMs = stats.numDouble("avgTtftMs", "ttftMs", "firstTokenAvgMs") ?: run {
            val sum = stats.numDouble("ttftSumMs", "totalTtftMs") ?: 0.0
            val cnt = stats.numDouble("ttftCount") ?: 0.0
            if (sum > 0.0 && cnt > 0.0) sum / cnt else null
        }

        val uncached = usage.numLong("uncachedInputTokens", "uncachedTokens") ?: 0L
        val cacheRead = usage.numLong("cacheReadTokens", "cachedInputTokens") ?: 0L
        val cacheWrite = usage.numLong("cacheWriteTokens") ?: 0L
        val output = usage.numLong("outputTokens", "completionTokens") ?: 0L
        val billed = (uncached + cacheRead + cacheWrite).toDouble()
        val speedText = if (decodeMs > 0 && decodeTokens > 0) {
            val tps = decodeTokens / (decodeMs / 1000.0)
            val n = if (tps >= 10) tps.toLong().toString() else String.format("%.1f", tps)
            "$n tok/s"
        } else null
        val cacheHitPercent = if (billed > 0) {
            ((cacheRead / billed) * 100.0).roundToInt().coerceIn(0, 100)
        } else null
        val cacheHitText = cacheHitPercent?.let { "缓存命中 $it%" }
        val totalLong = uncached + cacheRead + cacheWrite + output
        val totalText = if (totalLong > 0L) "${formatTokens(totalLong)} tok" else null

        val breakdown = (ctx?.get("breakdown") as? JsonObject)
        val ctxUsed = ctx.numLong("usedTokens", "totalTokens", "tokens", "contextTokens")
            ?: stats.numLong("contextTokens", "usedContextTokens")
            ?: usage.numLong("contextTokens")
            ?: 0L
        val ctxWindow = ctx.numLong("contextWindow", "limit", "maxTokens", "windowTokens")
            ?: stats.numLong("contextWindow")
            ?: _currentModel.value?.let { sel ->
                _modelCatalog.value?.firstOrNull { it.provider == sel.provider && it.modelId == sel.model }?.contextWindow
            }
            ?: 0L
        val compactPct = ctx.numDouble("compactionPercent", "percent", "usedPercent")?.roundToInt()?.coerceIn(0, 100)
            ?: comp.numDouble("percent", "compactionPercent")?.roundToInt()?.coerceIn(0, 100)
        val sysTok = ctx.numLong("systemPromptTokens", "systemTokens")
            ?: breakdown.numLong("system", "systemPrompt")
            ?: 0L
        val toolDefTok = ctx.numLong("toolDefTokens", "toolDefinitionTokens", "toolsTokens")
            ?: breakdown.numLong("tools", "toolDefinitions")
            ?: 0L
        val convTok = ctx.numLong("conversationTokens", "messagesTokens", "historyTokens")
            ?: breakdown.numLong("messages", "conversation")
            ?: 0L

        _usageFlow.value = SessionUsageStats(
            turns = turns,
            steps = steps,
            speedText = speedText,
            cacheHitText = cacheHitText,
            totalText = totalText,
            cacheHitPercent = cacheHitPercent,
            totalTokens = totalLong,
            uncachedInputTokens = uncached,
            cacheReadTokens = cacheRead,
            cacheWriteTokens = cacheWrite,
            outputTokens = output,
            modelMs = modelMs,
            toolMs = toolMs,
            avgTtftMs = avgTtftMs,
            contextUsedTokens = ctxUsed,
            contextWindowTokens = ctxWindow,
            compactionPercent = compactPct,
            systemPromptTokens = sysTok,
            toolDefTokens = toolDefTok,
            conversationTokens = convTok,
        )
    }

    private val cardsRefreshRequested = AtomicBoolean(false)
    private val cardsRefreshImmediate = AtomicBoolean(false)
    private val cardsRefreshRunning = AtomicBoolean(false)

    /**
     * 节流/单飞异步刷新卡片与投影（严禁在 `session/follow` 的 `flow.collect` 中同步等待 HTTP RTT）。
     * - 阻塞式交互卡片（提问/行动卡）与 inbox 变更立即触发；
     * - 普通 `tool/call` / `tool/result` 高频事件合并为每 220ms 最多一次，杜绝长工具轨迹拖死 follow 流。
     */
    private fun scheduleCardsRefresh(targetSid: String, immediate: Boolean = false) {
        if (targetSid.isBlank() || sessionClosed) return
        if (immediate) cardsRefreshImmediate.set(true)
        cardsRefreshRequested.set(true)
        if (!cardsRefreshRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (!sessionClosed && sessionId == targetSid && cardsRefreshRequested.getAndSet(false)) {
                    val runNow = cardsRefreshImmediate.getAndSet(false)
                    if (!runNow) kotlinx.coroutines.delay(220)
                    if (sessionClosed || sessionId != targetSid) break
                    runCatching { refreshCards() }
                }
            } finally {
                cardsRefreshRunning.set(false)
                if (!sessionClosed && sessionId == targetSid && cardsRefreshRequested.get()) {
                    scheduleCardsRefresh(targetSid, immediate = false)
                }
            }
        }
    }

    /** 拉取一次交互卡片投影（openSession 后与每次 follow snapshot 后调用）。 */
    suspend fun refreshCards() {
        val sid = sessionId
        if (sid.isBlank()) return
        runCatching {
            val v = rpc.call("session/projections", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid) })
            })
            if (sid != sessionId) return@runCatching
            val values = v["values"] as? JsonObject ?: return@runCatching
            applyProjectionValues(values, partial = false)
        }.onFailure {
            android.util.Log.w("DshCards", "refreshCards failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 回答 `$events` waterfall 审批请求（`$events/result`），本地先行收起卡片，失败精准回滚。 */
    suspend fun respondApproval(eventId: String, allow: Boolean): Boolean {
        val clientId = mux.generation.value?.clientId ?: return false
        val outcome = if (allow) "allowed-once" else "rejected"
        val seq = approvalDismissIntent.put(eventId, true)
        publishApprovals()
        val ok = runCatching {
            rpc.callRaw("\$events/result", buildJsonObject {
                put("clientId", clientId)
                put("eventId", eventId)
                put("outcome", buildJsonObject {
                    put("kind", "result")
                    put("value", outcome)
                })
            })
            true
        }.getOrElse {
            android.util.Log.w("DshLive", "respondApproval failed: ${it.message}")
            false
        }
        if (ok) {
            pendingApprovalsById.remove(eventId)
            approvalDismissIntent.clear(eventId, seq)
            publishApprovals()
        } else {
            approvalDismissIntent.clear(eventId, seq)
            publishApprovals()
        }
        return ok
    }

    /**
     * 回答一张提问卡（本地先行隐藏卡片，失败按代次精确回滚）：
     * 1. 若当前存在匹配的 `$events` waterfall（`user-questions/request`，含阻塞版与前台倒计时期间），
     *    必须通过 `$events/result` 回传 `{ kind: "result", value: { answers: [...] } }`；
     * 2. 若已是超时转后台的 `continued` 问题（或无活跃 waterfall），走 `userQuestions/answer`。
     */
    suspend fun answerQuestion(callId: String, items: List<DshCards.AnswerItem>): Boolean {
        if (sessionId.isBlank() || callId.isBlank()) return false
        val encoded = DshCards.encodeAnswer(items)
        val qIds = items.mapTo(HashSet()) { it.id }
        val sid = sessionId
        val matchedWf = pendingQuestionWaterfalls.values.firstOrNull { wf ->
            (wf.agentId.isBlank() || wf.agentId == sid) && (
                wf.card.callId == callId ||
                    (qIds.isNotEmpty() && wf.card.questions.mapTo(HashSet()) { it.id } == qIds)
                )
        }
        val dismissSeq = cardDismissIntent.put(callId, true)
        val wfDismissSeq = matchedWf?.card?.callId?.takeIf { it != callId }?.let { cardDismissIntent.put(it, true) }
        _cardsFlow.value = mergeCards()

        fun rollbackDismiss() {
            cardDismissIntent.clear(callId, dismissSeq)
            if (matchedWf != null && wfDismissSeq != null) {
                cardDismissIntent.clear(matchedWf.card.callId, wfDismissSeq)
            }
            _cardsFlow.value = mergeCards()
        }

        var waterfallOk = false
        if (matchedWf != null) {
            val clientId = mux.generation.value?.clientId
            if (clientId != null) {
                waterfallOk = runCatching {
                    rpc.callRaw("\$events/result", buildJsonObject {
                        put("clientId", clientId)
                        put("eventId", matchedWf.eventId)
                        put("outcome", buildJsonObject {
                            put("kind", "result")
                            put("value", encoded)
                        })
                    })
                    true
                }.getOrElse {
                    android.util.Log.w("DshLive", "answerQuestion via waterfall failed: ${it.message}")
                    false
                }
            }
            if (waterfallOk) {
                pendingQuestionWaterfalls.remove(matchedWf.eventId)
                toolCards.remove(callId)
                toolCards.remove(matchedWf.card.callId)
                val wfSig = DshCards.activeSignature(matchedWf.card)
                if (wfSig != null) {
                    toolCards.entries.removeAll { (_, c) -> DshCards.activeSignature(c) == wfSig }
                }
                cardDismissIntent.clear(callId, dismissSeq)
                if (wfDismissSeq != null) cardDismissIntent.clear(matchedWf.card.callId, wfDismissSeq)
                _cardsFlow.value = mergeCards()
                refreshCards()
                return true
            }
        }
        return runCatching {
            val resp = rpc.callRaw("userQuestions/answer", buildJsonObject {
                put("agentId", sessionId)      // wire 名为 agentId，值即 SessionId
                put("callId", callId)
                put("answer", encoded)
            })
            val accepted = runCatching { resp.jsonPrimitive.content != "false" }.getOrDefault(true)
            if (accepted) {
                toolCards.remove(callId)
                matchedWf?.let { pendingQuestionWaterfalls.remove(it.eventId) }
                cardDismissIntent.clear(callId, dismissSeq)
                if (matchedWf != null && wfDismissSeq != null) {
                    cardDismissIntent.clear(matchedWf.card.callId, wfDismissSeq)
                }
                _cardsFlow.value = mergeCards()
            } else {
                rollbackDismiss()
            }
            refreshCards()
            accepted
        }.getOrElse {
            android.util.Log.w("DshLive", "answerQuestion failed: ${it.message}")
            rollbackDismiss()
            false
        }
    }

    /**
     * 执行行动卡动作（actionCards/act，本地先行隐藏，失败按代次精确回滚）。
     * wire 参数：{ agentId, callId, verb, payload? }（对齐 Typert FaceModel）。
     * @param verb 动作名（accept / dismiss / …），payload 由卡片种类定义
     */
    suspend fun actOnCard(callId: String, verb: String, payload: JsonObject? = null): Boolean {
        if (sessionId.isBlank() || callId.isBlank()) return false
        val dismissSeq = cardDismissIntent.put(callId, true)
        _cardsFlow.value = mergeCards()
        return runCatching {
            rpc.call("actionCards/act", buildJsonObject {
                put("agentId", sessionId)
                put("callId", callId)
                put("verb", verb)
                payload?.let { put("payload", it) }
            })
            toolCards.remove(callId)
            cardDismissIntent.clear(callId, dismissSeq)
            refreshCards()
            true
        }.getOrElse {
            android.util.Log.w("DshLive", "actOnCard failed: ${it.message}")
            cardDismissIntent.clear(callId, dismissSeq)
            _cardsFlow.value = mergeCards()
            false
        }
    }

    /** 手动触发目录刷新信号（重命名/归档/置顶后）。 */
    fun catalogDirtyTrigger() { _catalogDirty.tryEmit(Unit) }

    /** Host 的 Workspace 文件夹项（对应 workspace/follow 的 items[]）。 */
    data class WorkspaceFolder(
        val workspaceId: String,
        val title: String,
        val path: String,
        val sessionIds: List<String>,
    )

    /** Host 的 Workspace 记账状态：工作区列表、归档集合与有序置顶集合（与桌面 Web 共用同一份数据）。 */
    data class WorkspaceState(
        val workspaces: List<WorkspaceFolder> = emptyList(),
        val archivedIds: Set<String> = emptySet(),
        val pinnedIds: List<String> = emptyList(),
    )

    private val _workspaceState = MutableStateFlow(WorkspaceState())
    val workspaceState: StateFlow<WorkspaceState> = _workspaceState

    // ------------------------------------------------------- 本地先行（optimistic UI）
    // Host 真值单独存一份，对外 `workspaceState` / `sessionsFlow` 是「真值 + 未确认意图」的合并结果：
    // 点击立刻生效，RPC 返回或推送到达时由 Host 接管，失败按代次精确回滚。
    private val pinIntent = LocalFirstOverlay<String, Boolean>()
    private val archiveIntent = LocalFirstOverlay<String, Boolean>()
    private val titleIntent = LocalFirstOverlay<String, String>()
    private val workspaceRenameIntent = LocalFirstOverlay<String, String>()
    private val workspaceDeleteIntent = LocalFirstOverlay<String, Boolean>()
    @Volatile private var hostWorkspaceState = WorkspaceState()
    @Volatile private var hostSessions: List<SessionSummary> = emptyList()
    private val workspaceBaselineReceived = CompletableDeferred<Unit>()

    private fun publishWorkspaceState() {
        _workspaceState.value = mergeWorkspaceOverlay(
            host = hostWorkspaceState,
            pinned = pinIntent.snapshot(),
            archived = archiveIntent.snapshot(),
            renamedWorkspaces = workspaceRenameIntent.snapshot(),
            deletedWorkspaceIds = workspaceDeleteIntent.snapshot().filterValues { it }.keys,
        )
    }

    private fun publishSessions() {
        val intents = titleIntent.snapshotWithSeq()
        _sessionsFlow.value = applyTitleOverlay(hostSessions, intents.mapValues { it.value.value })
        // Host 已采纳本地标题后释放意图，避免长期遮盖其他端改名
        for ((sid, entry) in intents) {
            if (hostSessions.firstOrNull { it.sessionId == sid }?.title == entry.value) {
                titleIntent.clear(sid, entry.seq)
            }
        }
    }

    /** 清空未确认意图（断线/切换账号时调用，避免旧连接的状态串到新连接）。 */
    internal fun clearLocalFirstIntents() {
        pinIntent.clearAll()
        archiveIntent.clearAll()
        titleIntent.clearAll()
        workspaceRenameIntent.clearAll()
        workspaceDeleteIntent.clearAll()
        queueRemoveIntent.clearAll()
        queueSteerIntent.clearAll()
        queueEditIntent.clearAll()
        cardDismissIntent.clearAll()
        approvalDismissIntent.clearAll()
    }

    /** 清理指定会话（或全部）失效的 `$events` waterfall 审批与提问卡，避免断线/回合结束后僵尸卡片积压底部。 */
    private fun clearStaleWaterfalls(targetSessionId: String? = null) {
        var approvalsChanged = false
        var cardsChanged = false
        if (targetSessionId == null) {
            if (pendingApprovalsById.isNotEmpty()) {
                pendingApprovalsById.clear()
                approvalsChanged = true
            }
            if (pendingQuestionWaterfalls.isNotEmpty()) {
                pendingQuestionWaterfalls.clear()
                cardsChanged = true
            }
        } else {
            if (pendingApprovalsById.entries.removeAll { (_, pa) -> pa.agentId == targetSessionId || pa.agentId.isBlank() }) {
                approvalsChanged = true
            }
            if (pendingQuestionWaterfalls.entries.removeAll { (_, wf) -> wf.agentId == targetSessionId || wf.agentId.isBlank() }) {
                cardsChanged = true
            }
        }
        if (approvalsChanged) publishApprovals()
        if (cardsChanged) _cardsFlow.value = mergeCards()
    }

    /** 会话行菜单动作的统一结果；失败携带 Host 的错误码与可读原因。 */
    sealed class ActionResult {
        data class Ok(val value: String? = null) : ActionResult()
        data class Fail(val code: String, val message: String) : ActionResult() {
            val text: String get() = "$code: $message"
        }
        /** 归档被 Host 以「仍有工作在跑」拒绝；UI 展示活动清单并询问是否停止并归档。 */
        data class Active(val info: ActiveArchive) : ActionResult()
    }

    /** 可能造成归档拒绝的正在进行的工作（Host `workspace/session-active` 的 details.activity）。 */
    data class SessionActivity(
        val kind: String,
        val items: List<String> = emptyList(),
    )

    /** 归档被 Host 拒绝且列出了活动：UI 据此弹「停止并归档」确认。 */
    data class ActiveArchive(
        val sessionId: String,
        val title: String,
        val activity: List<SessionActivity>,
        val text: String,
    )

    /** 外部应用打开：id + 展示名；viaHost=true 走 /open-in-app/open，false 走 session/openWorkspacePath。 */
    data class OpenApp(val id: String, val name: String, val viaHost: Boolean = true)

    @Volatile var sessionId: String = ""
        private set

    /**
     * 当前会话 id 的可观察镜像。
     *
     * `sessionId` 是普通 @Volatile 字段，Compose 读不到它的变化 →
     * `LaunchedEffect(live.sessionId)` 切换会话时不会重跑（列表滚动/自动跟随卡在旧会话）。
     */
    private val _sessionIdFlow = MutableStateFlow("")
    val sessionIdFlow: StateFlow<String> = _sessionIdFlow

    /**
     * 会话切换代际。快速连点两个会话时，先前那次 openSession 必须作废：
     * 否则它稍后把自己那份 snapshot 写进共享的 transcript，就会出现
     * 「已经切到 B，聊天页仍显示 A」的串台。
     *
     * 注意：openSession 内部多处用 runCatching 包住挂起调用，而 runCatching
     * 会吞掉 CancellationException，所以 switchJob.cancel() 并不能真正中止它 ——
     * 必须靠这个代际号自己检查。
     */
    @Volatile private var openGeneration = 0

    /** 本次 openSession 是否已被更新的切换取代。 */
    private fun superseded(gen: Int): Boolean = gen != openGeneration

    /**
     * “新建会话”单飞锁。
     *
     * 以前 `openSession(null)` 没有任何互斥：连点新建 / 连接页与手动新建并发 / 超时重试
     * 都会各自打一发 `session/create`，Host 上就留下一个永远没有消息的空白会话 ——
     * 手机上看到的就是列表底部那个“占着位置但不执行”的死会话。
     * 现在同一时刻只允许一次创建，后来者等锁并复用同一个空白会话。
     */
    private val blankSessionMutex = Mutex()

    /**
     * 已经创建（或正在创建）但还没有任何消息落地的空白会话 id。
     *
     * 先落号再发 `session/create`：RPC 被 `withTimeoutOrNull` 取消、隧道闪断重试、
     * 用户连点新建，都会带同一个 id 回去，避免每次重试都在 Host 上多留一个孤儿会话。
     * 消息真正发进这个会话后清空：下一次“新建会话”才允许开出新的一张。
     *
     * 注意 Host 的复用条件包含「**必须属于请求的目录**」：把别的目录里的空白号带过来会
     * 直接报 `session/conflict`（见 [resolveBlankReuseId]）。所以号必须和目录成对记录。
     */
    @Volatile private var pendingBlankSessionId: String = ""

    /** [pendingBlankSessionId] 对应的目录（空串 = 请求未指定 cwd，由 Host 决定）。 */
    @Volatile private var pendingBlankSessionCwd: String = ""

    @Volatile var sessionCwd: String = ""
        private set

    private val followJobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    private val seq = AtomicInteger(0)
    private val json = Json { ignoreUnknownKeys = true }

    /** 结构化 reducer（复刻 dsh-Go transcript.dart）：所有事件进它，UI 读 items()。 */
    val transcript = ChatTranscript(showSynthetic = false)

    /** UI 订阅的行变更信号（transcript.items 变化时 emit，携带最新列表）。 */

    data class ToolCard(
        val callId: String,
        val name: String,
        val arguments: String,
        var resultText: String = "",
        var isError: Boolean = false,
    )

    data class ChatItem(
        val role: String,        // user / assistant / tool / system
        val text: String,
        val streaming: Boolean = false,
        val ts: Long = System.currentTimeMillis(),
        // tool 专用
        val toolName: String = "",
        val toolArgs: String = "",
        val toolRunning: Boolean = false,
        val toolError: Boolean = false,
        // 结构化：块 id（turn.step 定位，同 id 覆盖）；reasoning 单独块
        val blockId: String = "",
        val isReasoning: Boolean = false,
    )

    // ------------------------------------------------------------- 会话列表与状态追踪

    /** 左侧会话栏状态：RUNNING 蓝、WAITING_INPUT 黄、ERROR 红、UNREAD_DONE 绿、IDLE 无点。 */
    enum class SessionStatusKind { IDLE, RUNNING, WAITING_INPUT, ERROR, UNREAD_DONE }

    data class SessionSummary(
        val sessionId: String,
        val title: String,
        val cwd: String,
        val createdAt: Long,
        val turns: Int,
        val running: Boolean = false,
        val blank: Boolean = false,
        val agentPreset: String = "",
        val statusKind: SessionStatusKind = if (running) SessionStatusKind.RUNNING else SessionStatusKind.IDLE,
        val waitingLabel: String? = null,
        val endedAt: Long = createdAt,
    )

    private val unreadCompletedSessionIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val erroredSessionIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val previousRunningSessionIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val lastEndedAtBySession = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val waitingInteractionBySession = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun clearSessionUnread(sid: String) {
        if (sid.isNotBlank() && unreadCompletedSessionIds.remove(sid)) {
            _catalogDirty.tryEmit(Unit)
        }
    }

    private fun hasUnsettledInteractiveItem(container: JsonObject?, listKey: String): Boolean {
        val arr = container?.get(listKey) as? JsonArray ?: return false
        for (el in arr) {
            val item = el as? JsonObject ?: continue
            val settled = item.str("settled") == "true" ||
                item["settledAt"] != null ||
                item.str("status") in setOf("answered", "approved", "denied", "dismissed", "rejected", "expired", "completed", "settled")
            if (!settled) return true
        }
        return false
    }

    private fun detectWaitingLabel(values: JsonObject?, sid: String): String? {
        if (pendingApprovalsById.values.any { it.agentId == sid || (sid == sessionId && it.agentId.isBlank()) }) {
            return "待批准"
        }
        if (pendingQuestionWaterfalls.values.any { it.agentId == sid || (sid == sessionId && it.agentId.isBlank()) }) {
            return "待回答"
        }
        if (sid == sessionId) {
            val activeCards = _cardsFlow.value.filter { !it.settled }
            if (activeCards.any { it.kind == DshCards.Kind.ACTION_CARD || it.kind == DshCards.Kind.APPROVAL }) return "待审批"
            if (activeCards.any { it.kind == DshCards.Kind.PLAN_REVIEW }) return "计划待审"
            if (activeCards.any { it.kind == DshCards.Kind.QUESTION }) return "待回答"
        }
        if (values != null) {
            if (hasUnsettledInteractiveItem(values.obj("actionCards"), "items") ||
                hasUnsettledInteractiveItem(values.obj("actionCards"), "cards")
            ) return "待审批"
            if (hasUnsettledInteractiveItem(values.obj("userQuestions"), "items") ||
                hasUnsettledInteractiveItem(values.obj("userQuestions"), "questions")
            ) return "待回答"
            val planStatus = values.obj("plan").str("status")
            if (planStatus in setOf("awaiting-review", "pending-review", "pending")) return "计划待审"
        }
        return waitingInteractionBySession[sid]
    }

    private val _sessionsFlow = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessionsFlow: StateFlow<List<SessionSummary>> = _sessionsFlow

    /** 历史会话列表：标题/工作目录/状态/结束时间取自 projections.values 与运行态跟踪。 */
    suspend fun listSessions(): List<SessionSummary> {
        val v = rpc.call("session/list", buildJsonObject { put("_request", buildJsonObject {}) }, timeoutMs = 15_000)
        val items = v["items"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val parsed = items.mapNotNull { it0x ->
            val it0 = it0x as? JsonObject ?: return@mapNotNull null
            if (it0.str("origin") == "subagent" || (it0["header"] as? JsonObject).str("origin") == "subagent") {
                return@mapNotNull null
            }
            val sid = it0.str("sessionId") ?: return@mapNotNull null
            val proj = it0["projections"] as? JsonObject
            val values = proj?.get("values") as? JsonObject
            val running = it0["running"]?.let { r -> runCatching { r.jsonPrimitive.content == "true" }.getOrNull() } ?: false
            val blank = it0["blank"]?.let { r -> runCatching { r.jsonPrimitive.content == "true" }.getOrNull() } ?: false
            val outTokens = values.obj("tokenUsage").long("outputTokens") ?: 0L
            val asOfSeq = proj.int("asOfSeq") ?: 0
            val turns = values.obj("sessionStats").int("turns") ?: if (outTokens > 0L || (!blank && asOfSeq > 4)) 1 else 0
            val updatedAt = it0.long("updatedAt") ?: 0L
            val wasRunning = sid in previousRunningSessionIds
            // 流体云：会话列表刷新时同步运行锚点
            noteRunningForIsland(sid, running)
            if (running) {
                previousRunningSessionIds.add(sid)
                unreadCompletedSessionIds.remove(sid)
                erroredSessionIds.remove(sid)
            } else {
                previousRunningSessionIds.remove(sid)
                if (wasRunning && sid != sessionId) {
                    unreadCompletedSessionIds.add(sid)
                    lastEndedAtBySession[sid] = System.currentTimeMillis()
                }
            }
            val waitLabel = detectWaitingLabel(values, sid)
            val statusKind = when {
                waitLabel != null -> SessionStatusKind.WAITING_INPUT
                running -> SessionStatusKind.RUNNING
                sid in erroredSessionIds -> SessionStatusKind.ERROR
                sid in unreadCompletedSessionIds -> SessionStatusKind.UNREAD_DONE
                else -> SessionStatusKind.IDLE
            }
            val endedAt = lastEndedAtBySession[sid] ?: updatedAt
            SessionSummary(
                sessionId = sid,
                title = values.str("title")?.takeIf { it.isNotBlank() } ?: (if (blank) "(空会话)" else sid.take(13) + "…"),
                cwd = values.str("workingDirectory") ?: it0.str("cwd") ?: "",
                createdAt = updatedAt,
                turns = turns,
                running = running,
                blank = blank,
                agentPreset = values.str("agentPreset").orEmpty(),
                statusKind = statusKind,
                waitingLabel = waitLabel,
                endedAt = endedAt,
            )
        }
        hostSessions = parsed
        publishSessions()
        return parsed
    }

    private fun JsonObject?.str(key: String): String? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.takeIf { it.isNotEmpty() && it != "null" }
    private fun JsonObject?.long(key: String): Long? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.content.toLongOrNull() }.getOrNull() }
    private fun JsonObject?.int(key: String): Int? =
        this?.get(key)?.let { runCatching { it.jsonPrimitive.content.toIntOrNull() }.getOrNull() }
    private fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
    private fun JsonObject?.headerStr(key: String): String? = (this?.get("header") as? JsonObject).str(key)
    private fun JsonObject?.headerLong(key: String): Long? = (this?.get("header") as? JsonObject).long(key)

    // ------------------------------------------------------------- 打开会话

    /**
     * 打开一个会话（历史或新建）：
     * - follow 首帧 snapshot：header(cwd) + cursor + records（窗口内历史，含 tool 事件）
     * - hasMore=true 时用 session/page 向前补（maxMessages 限窗口）
     * 然后保持流收增量。
     */
    /** 只建立 ready 代际（不打开具体会话），供会话选择页使用。 */
    suspend fun startReady(): Boolean {
        if (::mux.isInitialized && _generationReady()) return true
        val alreadyInit = ::mux.isInitialized
        if (!alreadyInit) {
            mux = DshMux(
                { cookieJar.loadAllAsHeader() }, { hostHeader }, localPort, cookieJar, baseUrl,
                beforeReconnect = {
                    // 每次重连前：先恢复 SSH 会话，再用当前 token 重新兑换 cookie
                    val linkOk = refreshLink?.invoke() ?: true
                    linkOk
                },
                lanBridgeProvider = { tunnel?.lanBridge },
                allowInsecureTls = allowInsecureTls,
                e2eSession = e2eSession,
            )
            e2eSession?.onSessionRebound = { _, newSid ->
                if (::mux.isInitialized && !sessionClosed) {
                    mux.onE2eSessionRebound(newSid)
                }
            }
            rpc = DshRpc(
                cookieProvider = { cookieJar.loadAllAsHeader() },
                hostHeaderProvider = { hostHeader },
                localPort = localPort,
                cookieJar = cookieJar,
                baseUrl = baseUrl,
                onRecoverLink = { refreshLink?.invoke() ?: true },
                lanBridgeProvider = { tunnel?.lanBridge },
                allowInsecureTls = allowInsecureTls,
                e2eSession = e2eSession,
            )
        }
        if (!::rpc.isInitialized) {
            rpc = DshRpc(
                cookieProvider = { cookieJar.loadAllAsHeader() },
                hostHeaderProvider = { hostHeader },
                localPort = localPort,
                cookieJar = cookieJar,
                baseUrl = baseUrl,
                onRecoverLink = { refreshLink?.invoke() ?: true },
                lanBridgeProvider = { tunnel?.lanBridge },
                allowInsecureTls = allowInsecureTls,
                e2eSession = e2eSession,
            )
        }
        val ready = CompletableDeferred<DshMux.Generation>()
        val sub = scope.launch { mux.onReady.collect { ready.complete(it) } }
        if (!eventsWatching) {
            eventsWatching = true
            // UNDISPATCHED 保证订阅立即挂到 mux.events，不错过建连首刻重放的 waterfall 请求
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                mux.events.collect { ev ->
                    val kind = ev.str("type")
                    val name = ev.str("event") ?: ""
                    when (kind) {
                        "emit" -> {
                            if (name.startsWith("api-session/") || name == "session/title") {
                                _catalogDirty.tryEmit(Unit)
                            }
                            if (name == "permission-presets/catalog-changed") {
                                scope.launch { runCatching { fetchPermissionCatalog() } }
                            }
                            if (name == "agent-preset/selected") {
                                // 别处（桌面端/其它客户端）切换了当前会话的预设：本地胶囊立即跟上，
                                // 不需要重开会话；目录本身由 watchAgentPresetChanges 触发刷新。
                                val args = ev["args"] as? JsonArray
                                val sid = args?.getOrNull(0)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                                val preset = args?.getOrNull(1)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                                if (!preset.isNullOrBlank() && (sid == null || sid == sessionId)) {
                                    _agentPresetFlow.value = preset
                                }
                            }
                            if (name == "api-session/status") {
                                val args = ev["args"] as? JsonArray
                                val sid = args?.getOrNull(0)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                                val isRun = args?.getOrNull(1)?.let { runCatching { it.jsonPrimitive.content == "true" }.getOrNull() }
                                if (sid != null && isRun != null) {
                                    // 流体云：任一会话 running 翻转都维护锚点（含后台会话）
                                    noteRunningForIsland(sid, isRun)
                                    if (isRun) {
                                        previousRunningSessionIds.add(sid)
                                        unreadCompletedSessionIds.remove(sid)
                                        erroredSessionIds.remove(sid)
                                    } else {
                                        val wasRunning = previousRunningSessionIds.remove(sid)
                                        lastEndedAtBySession[sid] = System.currentTimeMillis()
                                        if (wasRunning && sid != sessionId) {
                                            unreadCompletedSessionIds.add(sid)
                                        }
                                        if (wasRunning) {
                                            // 后台会话（或未走 turn/end 的会话）结束：短延迟等待同刻 api-session/error 或 turn/end 归因，避免误报完成或重复通知
                                            val endedAt = System.currentTimeMillis()
                                            scope.launch {
                                                delay(450)
                                                val alreadyNotified = (lastTurnOutcomeNotifiedAt[sid] ?: 0L) >= endedAt - 2_500L
                                                if (!alreadyNotified && sid !in erroredSessionIds && sid !in previousRunningSessionIds) {
                                                    lastTurnOutcomeNotifiedAt[sid] = System.currentTimeMillis()
                                                    val sTitle = resolveSessionTitle(sid)
                                                    emitNotification(
                                                        kind = NotificationEventKind.COMPLETED,
                                                        sid = sid,
                                                        title = "任务已完成",
                                                        body = if (sTitle.isNotBlank()) "会话「$sTitle」已完成本轮任务" else "AI 已完成本轮任务，点击查看结果",
                                                        dedupKey = "done:$sid:${endedAt / 3000}",
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (sid == sessionId) {
                                        val suppressRun = isRun && System.currentTimeMillis() < cancelSuppressUntilMs
                                        if (!suppressRun) {
                                            transcript.applyStatus(isRun)
                                            _runningFlow.value = transcript.running
                                            _turnStartTimeFlow.value = transcript.activeTurnStartTime
                                            emitItemsChanged(force = true)
                                        }
                                        if (!isRun) {
                                            clearStaleWaterfalls(sid)
                                            reconcileOptimisticAfterTurnEnd()
                                        }
                                    }
                                    _catalogDirty.tryEmit(Unit)
                                }
                            }
                            if (name == "api-session/error") {
                                val args = ev["args"] as? JsonArray
                                val sid = args?.getOrNull(0)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                                val errDetail = args?.getOrNull(1)?.let { el ->
                                    when (el) {
                                        is JsonObject -> el.str("message") ?: el.str("error") ?: el.toString()
                                        is JsonPrimitive -> el.content
                                        else -> el.toString()
                                    }
                                }.orEmpty()
                                if (!sid.isNullOrBlank()) {
                                    erroredSessionIds.add(sid)
                                    lastEndedAtBySession[sid] = System.currentTimeMillis()
                                    _catalogDirty.tryEmit(Unit)
                                    val nowErr = System.currentTimeMillis()
                                    val prevErr = lastTurnOutcomeNotifiedAt[sid] ?: 0L
                                    if (nowErr - prevErr >= 2_500L) {
                                        lastTurnOutcomeNotifiedAt[sid] = nowErr
                                        emitNotification(
                                            kind = NotificationEventKind.ERROR,
                                            sid = sid,
                                            title = "任务运行报错",
                                            body = errDetail.ifBlank { "本轮任务运行出错，请点击查看详情" },
                                            dedupKey = "err:$sid:${nowErr / 3000}",
                                        )
                                    }
                                }
                            }
                        }
                        "waterfall" -> {
                            val eventId = ev.str("eventId") ?: return@collect
                            val agentId = ev.str("agentId") ?: ""
                            val req = ev["request"] as? JsonObject ?: JsonObject(emptyMap())
                            when (name) {
                                "approval/request" -> {
                                    val toolName = req.str("toolName") ?: "tool"
                                    val callId = req.str("callId") ?: ""
                                    val reason = req.str("reason") ?: "工具 $toolName 请求授权执行"
                                    val pa = PendingApproval(eventId, agentId, toolName, callId, reason)
                                    pendingApprovalsById[eventId] = pa
                                    publishApprovals()
                                    _catalogDirty.tryEmit(Unit)
                                    emitNotification(
                                        kind = NotificationEventKind.APPROVAL,
                                        sid = agentId.ifBlank { sessionId },
                                        title = "需要审批：$toolName",
                                        body = reason,
                                        dedupKey = "approval:${callId.ifBlank { eventId }}",
                                    )
                                }
                                "user-questions/request" -> {
                                    DshCards.parseWaterfallQuestion(eventId, req)?.let { card ->
                                        pendingQuestionWaterfalls[eventId] = PendingQuestionWaterfall(eventId, agentId, card)
                                        _cardsFlow.value = mergeCards()
                                        _catalogDirty.tryEmit(Unit)
                                        notifyCardIfNew(agentId.ifBlank { sessionId }, card)
                                    }
                                }
                            }
                        }
                        "cancel" -> {
                            val eventId = ev.str("eventId") ?: return@collect
                            var changed = false
                            if (pendingApprovalsById.remove(eventId) != null) {
                                publishApprovals()
                                changed = true
                            }
                            if (pendingQuestionWaterfalls.remove(eventId) != null) {
                                _cardsFlow.value = mergeCards()
                                changed = true
                            }
                            if (changed) _catalogDirty.tryEmit(Unit)
                        }
                    }
                }
            }
        }
        mux.start()
        watchWorkspaceState()
        watchSessionControl()
        val gen = try {
            withTimeoutOrNull(20_000) { ready.await() } ?: run {
                _status.value = "mux ready 超时"
                sub.cancel()
                return false
            }
        } catch (e: Exception) {
            sub.cancel()
            _status.value = "ready 失败: ${e.message}"
            return false
        }
        sub.cancel()
        _status.value = "ready: ${gen.home}"
        startRenderPump()
        if (!watchingReconnect) {
            watchingReconnect = true
            var statusDebounceJob: Job? = null
            var disconnectAlertJob: Job? = null
            var hadDisconnectAlert = false
            scope.launch {
                mux.state.collect { st ->
                    _muxState.value = st
                    when (st) {
                        DshMux.State.CONNECTING, DshMux.State.RECONNECTING -> {
                            statusDebounceJob?.cancel()
                            statusDebounceJob = scope.launch {
                                // 超过 1.2s 未恢复才更新 UI 连接态，避免 80ms 瞬时重连闪烁，同时杜绝假「已连接」
                                delay(1_200)
                                val cur = mux.state.value
                                if (!sessionClosed && (cur == DshMux.State.RECONNECTING || cur == DshMux.State.CONNECTING)) {
                                    _status.value = "重连中…"
                                }
                            }
                            if (st == DshMux.State.RECONNECTING) {
                                disconnectAlertJob?.cancel()
                                disconnectAlertJob = scope.launch {
                                    // 持续 6 秒未恢复才发送断开通知并升级状态文案，过滤掉瞬时闪断
                                    delay(6_000)
                                    val cur = mux.state.value
                                    if (!sessionClosed && (cur == DshMux.State.RECONNECTING || cur == DshMux.State.CONNECTING)) {
                                        _status.value = "连接已断开，正在重连…"
                                        hadDisconnectAlert = true
                                        emitNotification(
                                            kind = NotificationEventKind.GATEWAY_STATUS,
                                            sid = sessionId,
                                            title = "网关连接已断开",
                                            body = "与远程主机的连接中断，正在后台自动重连…",
                                            dedupKey = "gw-down:$entryId:${System.currentTimeMillis() / 15_000}",
                                        )
                                    }
                                }
                            }
                        }
                        DshMux.State.READY -> {
                            statusDebounceJob?.cancel()
                            statusDebounceJob = null
                            disconnectAlertJob?.cancel()
                            disconnectAlertJob = null
                            consecutiveRpcFailures = 0
                            val homeOrCwd = sessionCwd.ifBlank { mux.generation.value?.home.orEmpty() }
                            _status.value = "ready: $homeOrCwd"
                        }
                        DshMux.State.CLOSED -> {
                            statusDebounceJob?.cancel()
                            statusDebounceJob = null
                            disconnectAlertJob?.cancel()
                            disconnectAlertJob = null
                            _status.value = "closed"
                        }
                        else -> Unit
                    }
                }
            }
            scope.launch {
                mux.onReconnected.collect {
                    android.util.Log.i("DshLive", "mux reconnected → resync follow & catalog")
                    statusDebounceJob?.cancel()
                    statusDebounceJob = null
                    disconnectAlertJob?.cancel()
                    disconnectAlertJob = null
                    consecutiveRpcFailures = 0
                    val homeOrCwd = sessionCwd.ifBlank { mux.generation.value?.home.orEmpty() }
                    _status.value = "ready: $homeOrCwd"
                    // 旧 mux 代际下的 $events waterfall eventId 在服务端已失效，必须立即清掉避免变成僵尸卡积压底部
                    clearStaleWaterfalls(null)
                    cardDismissIntent.clearAll()
                    approvalDismissIntent.clearAll()
                    val recoveredFromLongOutage = hadDisconnectAlert
                    hadDisconnectAlert = false
                    emitNotification(
                        kind = NotificationEventKind.GATEWAY_STATUS,
                        sid = sessionId,
                        title = "网关已恢复连接",
                        body = if (recoveredFromLongOutage) {
                            "已重新连上远程主机，正在同步最新会话与任务状态"
                        } else {
                            "远程网关连接已恢复在线，可正常接收任务与回复"
                        },
                        dedupKey = "gw-up:$entryId:${System.currentTimeMillis() / 5_000}",
                    )
                    // 通知侧边栏立即刷新历史会话列表（修复断线期间历史/新会话不刷新的问题）
                    _catalogDirty.tryEmit(Unit)
                    runCatching { resyncFollow(force = true) }
                    runCatching { refreshProjections() }
                    runCatching { refreshCards() }
                }
            }
        }
        return true
    }

    @Volatile private var resyncing = AtomicBoolean(false)
    @Volatile private var sessionOpened = false
    /** openSession 进行中：此时 onReconnected 的 resyncFollow 必须让路，
     *  否则它会 cancel 掉 openSession 刚打开的 follow job，first 首帧永不到达 → 卡在“加载会话历史”。 */
    @Volatile private var sessionOpening = false
    private val resyncMutex = Mutex()
    /** 当前已成功收到首帧 snapshot 的 follow 流所属的 mux 代际号与会话 id，用于去重冗余 resync。 */
    @Volatile private var activeFollowMuxGen = -1
    @Volatile private var activeFollowSessionId = ""

    /** 会话运行期内存快照：同一次连接内来回切换会话时 0ms 瞬时恢复投影与消息，无白屏闪烁。 */
    private data class RuntimeSessionSnapshot(
        val items: List<ChatTranscript.ChatItem>,
        val cursor: Int,
        val cwd: String,
        val hasMore: Boolean,
        val usage: SessionUsageStats?,
        val permission: String?,
        val cards: List<DshCards.Card>,
        val todos: List<DshCards.Todo>,
    )
    private val runtimeSnapshots = java.util.concurrent.ConcurrentHashMap<String, RuntimeSessionSnapshot>()

    /** 目标会话是否有内存或磁盘缓存可供秒开。 */
    fun hasCachedSession(sid: String): Boolean {
        if (sid.isBlank()) return false
        if (runtimeSnapshots.containsKey(sid)) return true
        return cache?.hasCache(sid) == true
    }

    private fun hasActiveHealthyFollow(sid: String = sessionId): Boolean {
        if (sid.isBlank() || !::mux.isInitialized) return false
        val currentMuxGen = mux.generation.value?.number ?: -1
        return currentMuxGen > 0 &&
            activeFollowMuxGen == currentMuxGen &&
            activeFollowSessionId == sid &&
            followJobs.any { it.isActive }
    }

    /**
     * 回到前台自愈总入口：
     * - 不盲信 `mux.isHealthy()`（移动网络/退后台后 TCP 可能处于半开假连接态）：
     *   若距离上次收到服务端帧已超过 5 秒，主动发一次端到端探活（3.5s 超时），不通则立刻强切重连；
     * - 链路恢复 READY 后，若当前会话的 follow 流已失效或尚未就绪则补拉同步，并刷新历史目录。
     */
    suspend fun resumeHealthy(): Boolean {
        if (!::mux.isInitialized) return startReady()
        if (mux.isHealthy()) {
            val silentMs = System.currentTimeMillis() - mux.lastRxAt
            if (silentMs > 5_000L) {
                val alive = mux.verifyAlive(timeoutMs = 3_500L)
                if (!alive) {
                    android.util.Log.i("DshLive", "resumeHealthy: active probe failed after ${silentMs}ms silence, waiting reconnect")
                    if (!awaitReady(15_000)) return false
                }
            }
        } else {
            mux.ensureConnected()
            if (!awaitReady(15_000)) {
                return false
            }
        }
        // 链路健康后：补建已断开的 follow 流，并通知侧边栏静默刷新目录
        if (sessionId.isNotBlank() && !sessionOpening) {
            if (!hasActiveHealthyFollow(sessionId) || (_runningFlow.value && System.currentTimeMillis() - lastFollowItemAt > 12_000L)) {
                resyncFollow(force = true)
            } else if (sessionOpened) {
                resyncFollow(force = false)
            }
        }
        _catalogDirty.tryEmit(Unit)
        val homeOrCwd = sessionCwd.ifBlank { mux.generation.value?.home.orEmpty() }
        _status.value = "ready: $homeOrCwd"
        return true
    }

    /** 系统网络完全断开时：立即切离假 READY，避免页面继续显示「已连接」。 */
    fun onNetworkLost() {
        if (sessionClosed || !::mux.isInitialized) return
        _status.value = "网络已断开，等待恢复…"
        mux.notifyNetworkLost()
    }

    /** 系统网络恢复或切换（Wi-Fi ↔ 4G/5G）：主动探测旧通道，死链立即重连并 resync。 */
    fun onNetworkChanged() {
        if (sessionClosed || !::mux.isInitialized) return
        mux.notifyNetworkAvailable()
        scope.launch {
            delay(300)
            if (!sessionClosed) {
                runCatching { resumeHealthy() }
            }
        }
    }

    /** 用户手动点击重连横幅或看门狗触发：强制重建底层链路并重新同步当前会话。 */
    fun forceReconnectNow() {
        if (sessionClosed || !::mux.isInitialized) return
        _status.value = "重连中…"
        // 手动重连必须拿到「干净会话」：先失效当前 E2EE sid，让 beforeReconnect 走完整握手，
        // 而不是复用可能已坏的密钥/序号域（旧行为下重连会一直绑在坏会话上）。
        runCatching { e2eSession?.invalidate() }
        mux.forceReconnect(refreshUnderlyingLink = true)
        scope.launch {
            if (awaitReady(15_000) && !sessionClosed) {
                _catalogDirty.tryEmit(Unit)
                if (sessionId.isNotBlank()) {
                    runCatching { resyncFollow(force = true) }
                }
                runCatching { refreshProjections() }
                runCatching { refreshCards() }
            }
        }
    }

    /** 等 mux 到 READY（重连中也算：只有 state 真正为 READY 且底层 ws 打开才放行）。 */
    private suspend fun awaitReady(timeoutMs: Long): Boolean {
        if (::mux.isInitialized && mux.isHealthy()) return true
        if (!::mux.isInitialized) return false
        mux.ensureConnected()
        val ready = CompletableDeferred<Unit>()
        val sub = scope.launch {
            mux.state.collect { st ->
                if (st == DshMux.State.READY && mux.isHealthy()) ready.complete(Unit)
            }
        }
        val ok = withTimeoutOrNull(timeoutMs) { ready.await(); Unit } != null
        sub.cancel()
        return ok && _generationReady()
    }

    /** follow 代际：每次建立 follow（openSession 或 resync）都 +1；旧代际的流一律作废。
     *  这是 resyncFollow 与 openSession 并发时首帧互相丢失的根治手段。 */
    private val followGeneration = AtomicInteger(0)

    /**
     * 统一的 follow 建立：取消旧流、建立新流、等首帧。
     * 由 followGeneration 保证只有最后一次调用存活。
     * @return 首帧 snapshot，超时/失败返回 null
     */
    private suspend fun openFollowStream(
        sid: String,
        timeoutMs: Long,
        onFirst: (() -> Unit)? = null,
        /** snapshot 窗口大小。有本地缓存底座时只拉近期窗口，若有缺口再由 session/page 自动补齐。 */
        maxMessages: Int = 120,
        /** true = 与缓存底座合并（不重放历史）；false = 清空重放 */
        mergeWithCache: Boolean = false,
    ): JsonObject? {
        val gen = followGeneration.incrementAndGet()
        val oldJobs = followJobs.toList()
        followJobs.clear()
        oldJobs.forEach { it.cancel() }

        // 通知 snapshot 分支：本次是增量补帧，不要清空缓存底座
        followMergesCache = mergeWithCache

        val first = CompletableDeferred<JsonObject>()
        val job = scope.launch {
            val (flow, end) = mux.open("session/follow", buildJsonObject {
                put("request", buildJsonObject {
                    put("address", buildJsonObject { put("kind", "session"); put("sessionId", sid) })
                    put("assistantStream", true)
                    put("maxMessages", maxMessages)
                    if (maxMessages >= 20) {
                        put("turnWindow", buildJsonObject {
                            put("minMessages", 3)
                            put("minTurns", 1)
                        })
                    }
                })
            })
            // 流直接 end/error：
            // 1) 首帧未到 → 立即放行重试，不干等超时；
            // 2) 首帧已到但运行期间服务端主动关闭/中断了 follow 流 → 取消空转的 flow.collect 并自动拉起恢复，
            //    彻底杜绝「网关仍在运行输出但 App 卡在旧画面不再刷新」。
            scope.launch {
                val err = runCatching { end.await() }.getOrNull()
                if (gen == followGeneration.get()) {
                    activeFollowMuxGen = -1
                }
                if (!first.isCompleted) {
                    // 关键留痕：首帧未到就 end/error 时，必须把宿主返回的 error 原文打出来。
                    // 之前这里只 catch 不记录，导致「BOT 会话打不开」只能看到 timeout，看不到真正原因。
                    android.util.Log.w("DshLive", "follow stream ended before first frame sid=$sid err=$err")
                    first.completeExceptionally(
                        IllegalStateException("follow stream ended: ${err?.get("error") ?: "no snapshot"}")
                    )
                } else if (gen == followGeneration.get() && !sessionClosed && !sessionOpening && sessionId == sid) {
                    android.util.Log.w("DshLive", "active follow stream ended unexpectedly for $sid (err=$err), scheduling recovery")
                    followJobs.forEach { it.cancel() }
                    followJobs.clear()
                    scheduleFollowRecovery(sid)
                }
            }
            var gotFirst = false
            flow.collect { item ->
                // 已被更新代际取代 / 已经切到别的会话 → 丢弃（避免旧流灌进 transcript）。
                // 只比代际不够：openSession 先改 sessionId，新会话的 openFollowStream 还没起来时
                // followGeneration 仍是旧值，这一段窗口里旧会话的 snapshot / event 会直接写进新会话
                // （实机表现为「A 会话引用的照片/产物出现在 B 会话」并把脏数据落进 B 的缓存）。
                if (gen != followGeneration.get() || sid != sessionId) return@collect
                // 先应用首帧 snapshot 更新 transcript 与 itemsFlow，再触发 first.complete 唤醒调用方
                runCatching { onFollowItem(item, sid) }.onFailure {
                    android.util.Log.e("DshLive", "onFollowItem failed", it)
                }
                if (!gotFirst) {
                    gotFirst = true
                    activeFollowMuxGen = mux.generation.value?.number ?: -1
                    activeFollowSessionId = sid
                    onFirst?.invoke()
                    first.complete(item)
                }
            }
        }
        followJobs += job
        val startedAt = System.currentTimeMillis()
        val snap = runCatching { withTimeoutOrNull(timeoutMs) { first.await() } }.getOrNull()
        if (snap == null && gen == followGeneration.get()) {
            job.cancel()
            followJobs.remove(job)
            activeFollowMuxGen = -1
            // 留痕：这次超时是「流没给首帧」还是「mux 世代已换」，直接决定下一步该不该动链路
            android.util.Log.w(
                "DshLive",
                "openFollowStream timeout sid=$sid waited=${System.currentTimeMillis() - startedAt}ms " +
                    "muxState=${mux.state.value} muxGen=${mux.generation.value?.number ?: -1} gen=$gen/${followGeneration.get()}",
            )
        }
        return snap
    }

    /** 本次 follow 的 snapshot 是否与缓存底座合并（由 openFollowStream 设置）。 */
    @Volatile private var followMergesCache = false

    /**
     * 重连后重新 follow 当前会话：
     * - 单飞锁（resyncMutex）防止 onReconnected 与 resumeHealthy 并发重开两次流互相取消；
     * - 若当前 mux 代际已有正常工作的 follow 流且非强制，直接跳过；
     * - 直接开启 session/follow（省去阻塞式 fetchRemoteCursor HTTP RTT），若有大缺口由 snapshot 自动补齐。
     */
    private suspend fun resyncFollow(force: Boolean = false) {
        if (sessionOpening || sessionId.isBlank()) return
        resyncMutex.withLock {
            if (sessionOpening || sessionId.isBlank()) return
            if (!awaitReady(8_000)) return
            val sid = sessionId
            val currentMuxGen = mux.generation.value?.number ?: -1
            val alreadyFollowing = !force &&
                currentMuxGen > 0 &&
                activeFollowMuxGen == currentMuxGen &&
                activeFollowSessionId == sid &&
                followJobs.any { it.isActive }
            if (alreadyFollowing) {
                return
            }
            val local = transcript.cursor
            val merge = transcript.hasSeed || local >= 0
            val window = 40
            android.util.Log.i(
                "DshLive",
                "resync follow session=$sid local=$local muxGen=$currentMuxGen window=$window merge=$merge"
            )
            val snap = openFollowStream(sid, 15_000, maxMessages = window, mergeWithCache = merge)
            android.util.Log.i("DshLive", "resync follow result snap=${snap != null}")
        }
    }

    /**
     * follow 流在会话运行期间意外结束/卡死时的单飞自动恢复：
     * 先在当前健康 mux 上最多重试 2 次重开 follow；若均失败则判定底层链路僵死，直接强切重连。
     */
    private fun scheduleFollowRecovery(sid: String) {
        if (sessionClosed || sessionOpening || sid.isBlank() || sessionId != sid) return
        if (followRecoveryJob?.isActive == true) return
        followRecoveryJob = scope.launch {
            for (attempt in 1..2) {
                delay(if (attempt == 1) 350L else 1_200L)
                if (sessionClosed || sessionOpening || sessionId != sid) return@launch
                if (hasActiveHealthyFollow(sid)) return@launch
                if (!::mux.isInitialized || !mux.isHealthy()) {
                    // mux 自身正在重连，等待 onReconnected 统一 resync
                    return@launch
                }
                android.util.Log.i("DshLive", "follow recovery attempt=$attempt session=$sid")
                runCatching { resyncFollow(force = true) }
                if (hasActiveHealthyFollow(sid)) return@launch
            }
            if (!sessionClosed && !sessionOpening && sessionId == sid && !hasActiveHealthyFollow(sid)) {
                android.util.Log.w("DshLive", "follow recovery failed twice for $sid, rebuilding mux transport (no link refresh)")
                if (::mux.isInitialized) {
                    // 同上：会话流恢复失败只重建传输，不重做 E2EE 绑定（那会把整条链路打断）。
                    mux.forceReconnect(refreshUnderlyingLink = false)
                }
            }
        }
    }

    /** 每次回到 READY 时调用：有已打开的会话就补齐断线窗口。 */
    private fun scheduleResyncIfNeeded() {
        if (!sessionOpened || sessionOpening || sessionId.isBlank()) return
        if (!resyncing.compareAndSet(false, true)) return
        scope.launch {
            try { resyncFollow(force = false) } catch (e: Exception) {
                android.util.Log.w("DshLive", "resync failed: ${e.message}")
            } finally {
                resyncing.set(false)
            }
        }
    }

    private fun _generationReady(): Boolean = mux.state.value == DshMux.State.READY

    /**
     * 打开或切换会话（无感 Stale-While-Revalidate 模式）：
     * 1. 先把旧会话快照存入内存与磁盘缓存；
     * 2. 先读取目标会话的内存/磁盘缓存，在一次原子状态更新中替换 transcript 与 UI StateFlow（杜绝白屏闪烁）；
     * 3. 若命中缓存，立即触发 [onLocalReady] 让 UI 解除加载态（0ms 秒开可见可操作），随后后台静默建立 follow 流增量同步；
     * 4. 若无缓存，直接建立 follow 流（省去多余的 session/state 探测 RTT）。
     */
    suspend fun openSession(
        sid: String?,
        onLocalReady: (() -> Unit)? = null,
        clearOptimistic: Boolean = true,
        cwd: String? = null,
        workspaceId: String? = null,
        agentPreset: String? = null,
    ): Boolean {
        val myGen = ++openGeneration
        sessionOpening = true
        try {
            // 1) 切走前保存上一个会话的完整运行期快照与磁盘缓存
            if (sessionId.isNotBlank()) {
                saveCache()
            }

            if (!sid.isNullOrBlank()) {
                // 先在后台预加载目标会话缓存（在清旧状态前准备好，避免 UI 先变空白再出内容）
                val memSnap = runtimeSnapshots[sid]
                val diskEntry = if (memSnap == null) cache?.loadEntry(sid) else null
                if (superseded(myGen)) return false

                // 停掉旧会话的 follow 流
                val oldJobs = followJobs.toList()
                followJobs.clear()
                oldJobs.forEach { it.cancel() }
                // 立刻作废旧流代际：取消是协作式的，旧流可能还握着一帧 snapshot/event 没处理完；
                // 同时清空跟随旧会话的流式显示队列，避免旧 token 吐到新会话里。
                followGeneration.incrementAndGet()
                displayQueue.clear()
                displayAttemptId = null
                activeFollowMuxGen = -1
                activeFollowSessionId = ""
                // 切到不同会话时必须清掉上一会话的乐观气泡/队列占位：否则上一会话里刚发出的
                // 带图消息会挂在 B 会话底部（串会话的假消息）。同一会话重开才按 clearOptimistic 保留。
                if (clearOptimistic || sessionId != sid) {
                    optimistic.clear()
                    pendingQueueSubmissions.clear()
                }
                queueRemoveIntent.clearAll()
                queueSteerIntent.clearAll()
                queueEditIntent.clearAll()
                cardDismissIntent.clearAll()
                approvalDismissIntent.clearAll()
                cancelSuppressUntilMs = 0L
                projectedInboxItems = emptyList()
                publishQueue()

                sessionId = sid
                _sessionIdFlow.value = sid
                unreadCompletedSessionIds.remove(sid)
                _agentPresetFlow.value = null
                toolCards.clear()
                projectedCards = emptyList()
                latestProjectedQuestions = emptyList()
                latestProjectedActions = emptyList()
                latestStatsObj = null
                latestUsageObj = null
                latestContextObj = null
                latestCompactionObj = null
                publishApprovals()
                _runningFlow.value = false
                clearRunnerState()
                _turnStartTimeFlow.value = null
                // 交付产物 / 改动摘要缓存必须随会话一起清空：它们是按「事件 seq」缓存的，
                // 不同会话的 seq 会撞号，残留下来就会把上一会话的产物卡片、文件差异显示到新会话。
                _deliverablesFlow.value = emptyMap()
                _changesSummaryFlow.value = emptyMap()
                pendingSummarySeqs.clear()
                lastDeliverablesVersion = -1
                transcript.reset()

                val hasPreloaded = when {
                    memSnap != null && (memSnap.items.isNotEmpty() || memSnap.cards.isNotEmpty()) -> {
                        transcript.seedFromCache(memSnap.items, memSnap.cursor, memSnap.cwd, memSnap.hasMore)
                        sessionCwd = memSnap.cwd
                        _usageFlow.value = memSnap.usage
                        _permissionFlow.value = memSnap.permission
                        projectedCards = memSnap.cards
                        _todosFlow.value = memSnap.todos
                        hasServerGoalProjection = false
                        _goalFlow.value = null
                        _planModeFlow.value = null
                        hydrateGoalFromTranscriptIfAbsent()
                        rebuildUnresolvedToolCardsFromTranscript()
                        _itemsFlow.value = mergedItems()
                        true
                    }
                    diskEntry != null && (diskEntry.items.isNotEmpty() || diskEntry.cards.isNotEmpty()) -> {
                        transcript.seedFromCache(diskEntry.items, diskEntry.cursor, diskEntry.cwd, diskEntry.hasMore)
                        sessionCwd = diskEntry.cwd
                        _usageFlow.value = null
                        _permissionFlow.value = null
                        projectedCards = diskEntry.cards
                        _todosFlow.value = diskEntry.todos
                        hasServerGoalProjection = false
                        _goalFlow.value = null
                        _planModeFlow.value = null
                        hydrateGoalFromTranscriptIfAbsent()
                        rebuildUnresolvedToolCardsFromTranscript()
                        _itemsFlow.value = mergedItems()
                        true
                    }
                    else -> {
                        sessionOpened = false
                        _usageFlow.value = null
                        _permissionFlow.value = null
                        _cardsFlow.value = mergeCards()
                        _todosFlow.value = emptyList()
                        hasServerGoalProjection = false
                        _goalFlow.value = null
                        _planModeFlow.value = null
                        _itemsFlow.value = emptyList()
                        false
                    }
                }

                if (hasPreloaded) {
                    sessionOpened = true
                    _status.value = "ready: $sessionCwd"
                    onLocalReady?.invoke()
                }

                if (!::mux.isInitialized || !_generationReady()) {
                    if (!startReady()) {
                        if (hasPreloaded) _status.value = "离线（显示本地缓存）"
                        return hasPreloaded
                    }
                }
                if (superseded(myGen)) return false

                // 有缓存底座时直接走增量合并流（省去阻塞式 fetchRemoteCursor HTTP RTT）
                if (hasPreloaded) {
                    val snap = openFollowStream(
                        sessionId, 15_000,
                        maxMessages = 80,
                        mergeWithCache = true,
                    )
                    if (superseded(myGen)) return false
                    if (snap != null) {
                        sessionCwd = transcript.headerCwd.ifBlank { sessionCwd }
                        _status.value = "ready: $sessionCwd"
                        sessionOpened = true
                        startUsageLoop()
                        startJobsWatcher(sessionId)
                        return true
                    }
                    android.util.Log.w("DshLive", "incremental follow timed out, falling back to full sync")
                }
            } else {
                // 新建会话：需先确保 mux 就绪再调用 session/create
                if (!::mux.isInitialized || !_generationReady()) {
                    if (!startReady()) return false
                }
                // 单飞：并发“新建会话”只在 Host 上建一个空白会话。
                // 等锁期间先到的那次已经建好同一代空白会话 → 这里直接复用它，绝不再 mint 第二个。
                val createdId = blankSessionMutex.withLock {
                    var result = ""
                    // 空白会话复用键按工作区区分：传了 workspaceId 用它，否则回退 cwd。
                    var reuseId = resolveBlankReuseId(workspaceId ?: cwd)
                    var conflictRetried = false
                    while (true) {
                        try {
                            result = createSession(cwd, workspaceId, agentPreset, reuseId)
                            break
                        } catch (e: Exception) {
                            // 复用号失效（Host 侧它在别的目录 / 已被别的写者占用 / 归属已变）：
                            // 作废换新号再试一次。新建会话不该被一个陈旧号直接打成失败。
                            val conflict = (e as? DshRpc.RpcError)?.code == "session/conflict" ||
                                e.message?.contains("session/conflict", ignoreCase = true) == true
                            if (conflict && !conflictRetried) {
                                conflictRetried = true
                                forgetPendingBlankSession()
                                // 第二次干脆不带 sessionId，让 Host 自己 mint：彻底绕开命名会话
                                // 「必须属于请求目录」的校验，保证新建会话一定成功。
                                reuseId = ""
                                continue
                            }
                            throw e
                        }
                    }
                    result
                }
                // 即使这次已经被更新的切换取代（superseded），也要把建出来的 id 记下来：
                // 下次新建带同一个 id + 同一个目录回去就是“复用这张空白会话”，而不是又留一个孤儿。
                // 传 workspaceId 时服务端以工作区 path 作 cwd；本地也要用它，保证手机端显示与服务端归属一致。
                val effectiveCwd = cwd ?: workspaceId?.let { wid ->
                    _workspaceState.value.workspaces.firstOrNull { it.workspaceId == wid }?.path
                }
                if (createdId.isNotBlank()) {
                    pendingBlankSessionId = createdId
                    pendingBlankSessionCwd = (workspaceId ?: cwd).orEmpty()
                }
                if (createdId.isBlank() || superseded(myGen)) return false
                if (!effectiveCwd.isNullOrBlank()) sessionCwd = effectiveCwd
                _agentPresetFlow.value = agentPreset?.takeIf { it.isNotBlank() }
                val oldJobs = followJobs.toList()
                followJobs.clear()
                oldJobs.forEach { it.cancel() }
                followGeneration.incrementAndGet()
                displayQueue.clear()
                displayAttemptId = null
                activeFollowMuxGen = -1
                activeFollowSessionId = ""
                // 新建会话：旧的乐观气泡一律不能带进新会话。
                optimistic.clear()
                pendingQueueSubmissions.clear()
                queueRemoveIntent.clearAll()
                queueSteerIntent.clearAll()
                queueEditIntent.clearAll()
                cardDismissIntent.clearAll()
                approvalDismissIntent.clearAll()
                cancelSuppressUntilMs = 0L
                projectedInboxItems = emptyList()
                publishQueue()
                sessionId = createdId
                _sessionIdFlow.value = createdId
                // 本地先行把新空白会话补入目录列表并通知侧边栏刷新，避免慢网下新会话迟迟不出
                if (hostSessions.none { it.sessionId == createdId }) {
                    val nowMs = System.currentTimeMillis()
                    hostSessions = listOf(
                        SessionSummary(
                            sessionId = createdId,
                            title = "新会话",
                            cwd = effectiveCwd.orEmpty(),
                            createdAt = nowMs,
                            turns = 0,
                            running = false,
                            blank = true,
                            agentPreset = agentPreset.orEmpty(),
                            endedAt = nowMs,
                        ),
                    ) + hostSessions
                    publishSessions()
                }
                catalogDirtyTrigger()
                _usageFlow.value = null
                _permissionFlow.value = null
                projectedCards = emptyList()
                latestProjectedQuestions = emptyList()
                latestProjectedActions = emptyList()
                latestStatsObj = null
                latestUsageObj = null
                latestContextObj = null
                latestCompactionObj = null
                toolCards.clear()
                publishApprovals()
                _cardsFlow.value = mergeCards()
                _todosFlow.value = emptyList()
                hasServerGoalProjection = false
                _goalFlow.value = null
                _planModeFlow.value = null
                _deliverablesFlow.value = emptyMap()
                _changesSummaryFlow.value = emptyMap()
                pendingSummarySeqs.clear()
                lastDeliverablesVersion = -1
                _runningFlow.value = false
                clearRunnerState()
                _turnStartTimeFlow.value = null
                transcript.reset()
                _itemsFlow.value = if (clearOptimistic) emptyList() else mergedItems()
            }

            // ---- 完整同步：首次打开无缓存会话 / 增量超时降级 ----
            var snap: JsonObject? = null
            var retryDelayMs = 600L
            for (attempt in 1..3) {
                if (attempt > 1) {
                    if (!transcript.hasSeed) _status.value = "重连中…(第${attempt}次)"
                    kotlinx.coroutines.delay(retryDelayMs)
                    retryDelayMs *= 2
                    // 关键修复：follow 流超时是「会话级」问题，绝不能升级成「链路级」重建。
                    // 旧行为在这里 forceReconnect(refreshUnderlyingLink=true) → 重做 E2EE 握手 + 新 bind +
                    // 关掉健康的 mux WS，用户看到的就是「一进 BOT 就断连」，且每次都要重启 App 才恢复。
                    // 现在：mux 健康就只重试 follow；只有 mux 本身不健康时才重建传输，且不刷新底层链路/不换 sid。
                    if (::mux.isInitialized && !mux.isHealthy()) {
                        android.util.Log.w("DshLive", "follow retry attempt=$attempt: mux unhealthy, rebuilding transport only")
                        mux.forceReconnect(refreshUnderlyingLink = false)
                    } else {
                        android.util.Log.i("DshLive", "follow retry attempt=$attempt: mux healthy, retrying follow without link rebuild")
                    }
                }
                if (superseded(myGen)) return false
                if (!awaitReady(12_000)) continue
                snap = openFollowStream(sessionId, 15_000, maxMessages = 40, mergeWithCache = transcript.hasSeed)
                if (superseded(myGen)) return false
                android.util.Log.i("DshLive", "openSession attempt=$attempt snap=${snap != null} status=${_status.value}")
                if (snap != null) break
            }
            if (snap == null) {
                if (transcript.hasSeed) {
                    _status.value = "离线（显示本地缓存）"
                    return true
                }
                _status.value = "follow 超时（已自动重连 3 次）"
                return false
            }

            if (superseded(myGen)) return false
            sessionCwd = transcript.headerCwd.ifBlank { sessionCwd }
            _status.value = "ready: $sessionCwd"
            sessionOpened = true
            onLocalReady?.invoke()
            startUsageLoop()
            startJobsWatcher(sessionId)
            scope.launch {
                refreshSlashCatalog(force = true)
                fetchHostDesktopInfo()
            }
            return true
        } finally {
            if (myGen == openGeneration) {
                sessionOpening = false
            }
        }
    }

    /**
     * 立即清空当前活跃会话的本地画面与订阅（用于 BOT 归档/删除聊天内容、删除最后一个 BOT 等场景）。
     * 避免服务端已将 `bot.sessionId` 置空但屏幕仍残留旧聊天记录/旧卡片/旧运行条。
     */
    fun resetToEmptySession() {
        ++openGeneration
        val oldJobs = followJobs.toList()
        followJobs.clear()
        oldJobs.forEach { it.cancel() }
        activeFollowMuxGen = -1
        activeFollowSessionId = ""
        sessionOpened = false
        optimistic.clear()
        pendingQueueSubmissions.clear()
        queueRemoveIntent.clearAll()
        queueSteerIntent.clearAll()
        queueEditIntent.clearAll()
        cardDismissIntent.clearAll()
        approvalDismissIntent.clearAll()
        cancelSuppressUntilMs = 0L
        projectedInboxItems = emptyList()
        publishQueue()
        val prevSid = sessionId
        sessionId = ""
        _sessionIdFlow.value = ""
        if (prevSid.isNotBlank()) clearStaleWaterfalls(prevSid)
        toolCards.clear()
        projectedCards = emptyList()
        latestProjectedQuestions = emptyList()
        latestProjectedActions = emptyList()
        latestStatsObj = null
        latestUsageObj = null
        latestContextObj = null
        latestCompactionObj = null
        _usageFlow.value = null
        _permissionFlow.value = null
        _cardsFlow.value = emptyList()
        _todosFlow.value = emptyList()
        hasServerGoalProjection = false
        _goalFlow.value = null
        _planModeFlow.value = null
        _approvalsFlow.value = emptyList()
        _deliverablesFlow.value = emptyMap()
        _changesSummaryFlow.value = emptyMap()
        pendingSummarySeqs.clear()
        lastDeliverablesVersion = -1
        _runningFlow.value = false
        _turnStartTimeFlow.value = null
        _activityFlow.value = null
        clearRunnerState()
        transcript.reset()
        displayQueue.clear()
        displayAttemptId = null
        _itemsFlow.value = emptyList()
    }

    /** 同步策略。 */
    enum class SyncPlan {
        /** 本地已是最新，只挂实时增量 */
        UP_TO_DATE,
        /** 远端多出少量事件，只补缺口 */
        INCREMENTAL,
        /** 无缓存或差距过大，走完整 snapshot */
        FULL,
    }

    /** 增量窗口上限：超过这个缺口，零散补帧不如一次完整同步。 */
    private val INCREMENTAL_MAX_GAP = 400

    /** 比较本地缓存 cursor 与远端 cursor，决定同步方式。 */
    private fun decideSyncPlan(cached: SessionCache.Entry?, remoteCursor: Int?): SyncPlan {
        if (cached == null || cached.cursor < 0) return SyncPlan.FULL
        if (remoteCursor == null) return SyncPlan.FULL
        // 远端比缓存旧（例如会话被回滚/分叉重建）→ 必须完整同步，否则会残留陈旧行
        if (remoteCursor < cached.cursor) return SyncPlan.FULL
        if (remoteCursor == cached.cursor) return SyncPlan.UP_TO_DATE
        val gap = remoteCursor - cached.cursor
        return if (gap <= INCREMENTAL_MAX_GAP) SyncPlan.INCREMENTAL else SyncPlan.FULL
    }

    /**
     * 一次性问 Host 当前 session 的 seq（`session/state` → `{cursor,…}`）。
     *
     * 实测 Host 的 Typert 参数形状是 `{request:{sessionId}}`（直传 `{sessionId}`
     * 会被 gateway/arguments-invalid 拒绝）。这里保留一次降级重试，兼容不同版本。
     */
    private suspend fun fetchRemoteCursor(): Int? {
        val shapes = listOf(
            "request" to buildJsonObject { put("request", buildJsonObject { put("sessionId", sessionId) }) },
            "direct" to buildJsonObject { put("sessionId", sessionId) },
        )
        for ((name, args) in shapes) {
            val r = runCatching { rpc.call("session/state", args, timeoutMs = 8_000) }
            val v = r.getOrNull()
            if (v != null) {
                val c = (v["cursor"] as? JsonPrimitive)?.intOrNull
                if (c != null) {
                    android.util.Log.i("DshLive", "remote cursor=$c (shape=$name)")
                    return c
                }
            } else {
                val e = r.exceptionOrNull()
                android.util.Log.w(
                    "DshLive",
                    "session/state failed (shape=$name): ${e?.javaClass?.simpleName}: ${e?.message}"
                )
            }
        }
        return null
    }

    /** 会话统计刷新 + 双平面断流/卡死看门狗（每 10s 交叉核验 HTTP RPC 与 WS follow 流健康度）。 */
    private fun startUsageLoop() {
        usageRefreshJob?.cancel()
        usageRefreshJob = scope.launch {
            runCatching { refreshProjections() }
            runCatching { refreshCards() }
            while (!sessionClosed) {
                delay(10_000)
                if (sessionClosed) break
                val rpcOk = refreshProjections()
                if (rpcOk) {
                    consecutiveRpcFailures = 0
                } else {
                    consecutiveRpcFailures += 1
                    // HTTP 连续 2 次失败但 WS 仍自以为 READY → 主动探活 WS，假连接立即强切重连
                    if (consecutiveRpcFailures >= 2 && ::mux.isInitialized && mux.isHealthy()) {
                        android.util.Log.w("DshLive", "RPC failed $consecutiveRpcFailures times while mux READY, probing WS")
                        val alive = mux.verifyAlive(timeoutMs = 3_500L)
                        if (!alive) {
                            consecutiveRpcFailures = 0
                            continue
                        }
                    }
                }
                runCatching { refreshCards() }

                // 检查当前会话 follow 流是否静默丢失或运行中卡住无刷新
                val sid = sessionId
                if (!sessionClosed && sessionOpened && !sessionOpening && sid.isNotBlank() && ::mux.isInitialized && mux.isHealthy()) {
                    if (!hasActiveHealthyFollow(sid)) {
                        android.util.Log.w("DshLive", "watchdog: follow job inactive for $sid while mux READY, recovering")
                        scheduleFollowRecovery(sid)
                    } else if (_runningFlow.value && lastFollowItemAt > 0L && System.currentTimeMillis() - lastFollowItemAt >= 18_000L) {
                        val remoteCursor = fetchRemoteCursor()
                        if (remoteCursor == null) {
                            // 既收不到 follow 增量，RPC 查 cursor 也超时 → 极可能是半开假连接
                            android.util.Log.w("DshLive", "watchdog: running session silent & cursor probe failed, probing WS")
                            mux.verifyAlive(timeoutMs = 3_500L)
                        } else if (remoteCursor > transcript.cursor) {
                            // 服务端已产生新事件但 follow 流迟迟没收到 → 立即强制重建 follow
                            android.util.Log.w(
                                "DshLive",
                                "watchdog: follow stalled for $sid (localCursor=${transcript.cursor}, remoteCursor=$remoteCursor), forcing resync"
                            )
                            runCatching { resyncFollow(force = true) }
                        }
                    }
                }
            }
        }
    }

    /** Fetch whole-session stats + token usage from DSH (session/projections, unary). */
    suspend fun refreshProjections(): Boolean {
        val sid = sessionId
        if (sid.isBlank()) return true
        return runCatching {
            val v = rpc.call("session/projections", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid) })
            })
            if (sid != sessionId) return@runCatching true
            val values = v["values"] as? JsonObject ?: return true
            applyProjectionValues(values, partial = false)
            true
        }.getOrDefault(false)
    }

    private val controlWatching = AtomicBoolean(false)

    /**
     * 订阅 DSH `session/control` 实时控制流：
     * 服务端每次提交事件引起投影变更（`userQuestions`/`actionCards`/`todos`/`sessionStats`/`tokenUsage`/`permissions`）
     * 会立刻下发 `projection` 增量帧，无需等待 10s 轮询。
     */
    private fun watchSessionControl() {
        if (controlWatching.getAndSet(true)) return
        scope.launch {
            var generation = 0
            launch {
                mux.onReconnected.collect { generation++ }
            }
            while (!sessionClosed) {
                if (!::mux.isInitialized || !_generationReady()) {
                    kotlinx.coroutines.delay(400)
                    continue
                }
                val seen = generation
                val (flow, end) = mux.open("session/control", JsonObject(emptyMap()))
                val job = launch { flow.collect { frame -> applySessionControlFrame(frame) } }
                while (!sessionClosed && job.isActive && !end.isCompleted
                    && generation == seen && _generationReady()) {
                    kotlinx.coroutines.delay(400)
                }
                job.cancel()
                kotlinx.coroutines.delay(500)
            }
        }
    }

    private fun applySessionControlFrame(frame: JsonObject) {
        val sid = sessionId
        when (frame.str("type")) {
            "baseline" -> {
                val projs = (frame["value"] as? JsonObject)?.get("projections") as? JsonObject ?: return
                var backgroundChanged = false
                for ((entrySid, rawBase) in projs) {
                    val values = (rawBase as? JsonObject)?.get("values") as? JsonObject ?: continue
                    val wLabel = detectWaitingLabel(values, entrySid)
                    if (wLabel != null) {
                        if (waitingInteractionBySession.put(entrySid, wLabel) != wLabel) backgroundChanged = true
                    } else if (waitingInteractionBySession.remove(entrySid) != null) {
                        backgroundChanged = true
                    }
                    if (entrySid == sid && sid.isNotBlank()) {
                        applyProjectionValues(values, partial = false)
                    }
                }
                if (backgroundChanged) _catalogDirty.tryEmit(Unit)
            }
            "projection" -> {
                val targetSid = frame.str("sessionId") ?: return
                val changes = frame["changes"] as? JsonArray ?: return
                val patch = buildJsonObject {
                    for (c in changes) {
                        val co = c as? JsonObject ?: continue
                        val k = co.str("key") ?: continue
                        val v = co["val"] ?: continue
                        put(k, v)
                    }
                }
                if (patch.isNotEmpty()) {
                    if (patch.containsKey("actionCards") || patch.containsKey("userQuestions") || patch.containsKey("plan")) {
                        val wLabel = detectWaitingLabel(patch, targetSid)
                        if (wLabel != null) waitingInteractionBySession[targetSid] = wLabel
                        else waitingInteractionBySession.remove(targetSid)
                        _catalogDirty.tryEmit(Unit)
                    }
                    if (targetSid == sid && sid.isNotBlank()) {
                        applyProjectionValues(patch, partial = true)
                    }
                }
            }
        }
    }

    /** 当前已探测生效的模型目录 RPC 端点：DSH 0.3+ 为 `models/catalog`，旧版 0.2.x 回退 `session/modelCatalog`。 */
    @Volatile
    private var modelCatalogEndpoint: String = MODEL_CATALOG_V3

    /** Fetch the model catalog (`models/catalog` on DSH 0.3+, fallback `session/modelCatalog` on DSH 0.2.x). */
    suspend fun fetchModelCatalog(): Boolean {
        if (!::rpc.isInitialized) return false
        return runCatching {
            val v = callModelCatalogWithFallback()
            val groups = v["groups"] as? JsonArray ?: return false
            val options = mutableListOf<ModelOption>()
            for (g in groups) {
                val go = g as? JsonObject ?: continue
                val pid = go.str("id") ?: continue
                val pname = go.str("name") ?: pid
                val models = go["models"] as? JsonArray ?: continue
                for (m in models) {
                    val mo = m as? JsonObject ?: continue
                    val mid = mo.str("id") ?: continue
                    val mname = mo.str("name") ?: mid
                    val desc = mo.str("description") ?: ""
                    val badgeObj = mo["badge"] as? JsonObject
                    val badge = badgeObj.str("label") ?: mo.str("badge") ?: ""
                    val reasoningObj = mo["reasoning"] as? JsonObject
                    val defaultEffort = reasoningObj.str("defaultEffort")
                    val efforts = (reasoningObj?.get("efforts") as? JsonArray).orEmpty().mapNotNull { raw ->
                        val eo = raw as? JsonObject ?: return@mapNotNull null
                        val eid = eo.str("id") ?: return@mapNotNull null
                        val ename = eo.str("name") ?: eid
                        val edesc = eo.str("description") ?: ""
                        ReasoningEffort(eid, ename, edesc)
                    }
                    options += ModelOption(
                        provider = pid,
                        providerName = pname,
                        modelId = mid,
                        modelName = mname,
                        description = desc,
                        badge = badge,
                        efforts = efforts,
                        defaultEffort = defaultEffort,
                        contextWindow = mo.long("contextWindow") ?: mo.long("contextLength"),
                    )
                }
            }
            val def = v["default"] as? JsonObject
            val dProvider = def.str("provider")?.takeIf { it.isNotBlank() }
            val dModel = def.str("model")?.takeIf { it.isNotBlank() }
            val dEffort = def.str("reasoningEffort")?.takeIf { it.isNotBlank() }
            if (dProvider != null && dModel != null) {
                val match = options.firstOrNull { it.provider == dProvider && it.modelId == dModel }
                val defSel = ModelSelection(
                    provider = dProvider,
                    model = dModel,
                    modelName = match?.modelName ?: dModel,
                    reasoningEffort = dEffort ?: match?.defaultEffort,
                )
                _defaultModel.value = defSel
                val cur = _currentModel.value
                if (cur == null) {
                    _currentModel.value = defSel
                } else {
                    val curMatch = options.firstOrNull { it.provider == cur.provider && it.modelId == cur.model }
                    if (curMatch != null) {
                        _currentModel.value = cur.copy(
                            modelName = curMatch.modelName,
                            reasoningEffort = cur.reasoningEffort ?: curMatch.defaultEffort,
                        )
                    }
                }
            }
            _modelCatalog.value = options
            lastModelError = null
            true
        }.getOrElse { e ->
            lastModelError = e.message ?: e.javaClass.simpleName
            false
        }
    }

    private suspend fun callModelCatalogWithFallback(): JsonObject {
        val candidates = modelCatalogCandidates(modelCatalogEndpoint)
        var lastError: Throwable? = null
        for ((idx, endpoint) in candidates.withIndex()) {
            try {
                val res = rpc.call(endpoint, buildJsonObject {})
                modelCatalogEndpoint = endpoint
                return res
            } catch (e: Throwable) {
                lastError = e
                val hasNext = idx < candidates.lastIndex
                if (!hasNext || !isHttp404Error(e)) {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("模型目录请求失败")
    }

    /** Switch the session model (session/selectModel). Returns true on success. */
    suspend fun selectModel(
        provider: String,
        model: String,
        reasoningEffort: String? = null,
        expectedGen: Int? = null,
    ): Boolean {
        val gen = expectedGen ?: modelMutationGen.incrementAndGet()
        if (!::rpc.isInitialized) {
            lastModelError = "RPC 尚未就绪"
            return false
        }
        if (sessionId.isBlank()) {
            val opened = openSession(null, clearOptimistic = false)
            if (!opened || sessionId.isBlank()) {
                lastModelError = "未打开会话"
                return false
            }
        }
        return runCatching {
            val v = rpc.call("session/selectModel", buildJsonObject {
                put("request", buildJsonObject {
                    put("sessionId", sessionId)
                    put("provider", provider)
                    put("model", model)
                    if (!reasoningEffort.isNullOrBlank()) {
                        put("reasoningEffort", reasoningEffort)
                    }
                })
            })
            settledModelGen = maxOf(settledModelGen, gen)
            // 仅当当前没有更新的本地操作时才以服务端确认值刷新投影，绝不用旧返回覆盖新操作
            if (gen >= modelMutationGen.get()) {
                val selected = v["selected"] as? JsonObject
                val selProvider = selected.str("provider") ?: provider
                val selModel = selected.str("model") ?: model
                val selEffort = selected.str("reasoningEffort") ?: reasoningEffort
                val match = _modelCatalog.value
                    ?.firstOrNull { it.provider == selProvider && it.modelId == selModel }
                _currentModel.value = ModelSelection(
                    provider = selProvider,
                    model = selModel,
                    modelName = match?.modelName ?: selModel,
                    reasoningEffort = selEffort ?: match?.defaultEffort,
                )
            }
            lastModelError = null
            true
        }.getOrElse { e ->
            settledModelGen = maxOf(settledModelGen, gen)
            lastModelError = e.message ?: e.javaClass.simpleName
            android.util.Log.w("DshLive", "selectModel failed: $lastModelError")
            false
        }
    }

    private fun formatTokens(n: Long): String {
        return when {
            n >= 1_000_000 -> {
                val v = n / 1_000_000.0
                if (v == v.toLong().toDouble()) "${v.toLong()}M" else "%.1fM".format(v)
            }
            n >= 1_000 -> {
                val v = n / 1_000.0
                if (v == v.toLong().toDouble()) "${v.toLong()}K" else "%.1fK".format(v)
            }
            else -> "$n"
        }
    }

    // ------------------------------------------------------------- 设置 / 账号（实时同步 DSH）

    /**
     * 读取 DSH 的设置表单描述（settings/describe，返回 SettingsDescribeValue），
     * 并顺便将 `ui-conversation.busyEnter` 同步到 `promptMode`。
     */
    suspend fun fetchDshSettings(): JsonObject? = runCatching {
        val v = rpc.call("settings/describe", buildJsonObject {})
        val snap = DshSettingsSnapshot.parse(v)
        snap.busyEnterMode()?.let { promptMode = it }
        v
    }.getOrNull()

    /**
     * 向 DSH 服务器提交按路径增量修改（settings/mutate）。
     * 参数严格对齐 `@deepseek-ai/dsh-api-settings-controller`: `{ ns, ops, expectedRevision }`。
     */
    suspend fun mutateSetting(
        ns: String,
        path: List<String>,
        value: kotlinx.serialization.json.JsonElement? = null,
        unset: Boolean = false,
        expectedRevision: Long? = null,
    ): Result<JsonObject> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        return runCatching {
            val op = buildJsonObject {
                put("op", if (unset) "unset" else "set")
                put("path", buildJsonArray { path.forEach { add(JsonPrimitive(it)) } })
                if (!unset && value != null) put("value", value)
            }
            val args = buildJsonObject {
                put("ns", ns)
                put("ops", buildJsonArray { add(op) })
                if (expectedRevision != null) put("expectedRevision", expectedRevision.toInt())
            }
            val res = rpc.call("settings/mutate", args)
            if (ns == "ui-conversation" && path == listOf("busyEnter")) {
                val m = (res["value"] as? JsonObject).str("busyEnter")
                if (m == "queue" || m == "steer") promptMode = m
            }
            res
        }
    }

    /** 读取 DSH 服务端权限预设目录（permissionPresets/catalog），并统一转为中文名称与说明。 */
    suspend fun fetchPermissionCatalog(): List<PermissionOption> {
        if (!::rpc.isInitialized) return _permissionCatalogFlow.value
        return runCatching {
            val v = rpc.call("permissionPresets/catalog", buildJsonObject {})
            val opts = (v["options"] as? JsonArray).orEmpty().mapNotNull { raw ->
                val o = raw as? JsonObject ?: return@mapNotNull null
                val valStr = o.str("value") ?: return@mapNotNull null
                localizePermissionOption(
                    value = valStr,
                    rawName = o.str("name"),
                    rawDescription = o.str("description"),
                )
            }
            if (opts.isNotEmpty()) _permissionCatalogFlow.value = opts
            opts
        }.getOrElse { _permissionCatalogFlow.value }
    }

    /** 切换服务器级投递方式（ui-conversation.busyEnter = queue | steer）。 */
    suspend fun setBusyEnterMode(mode: String, expectedRevision: Long? = null): Boolean {
        val normalized = if (mode == "steer") "steer" else "queue"
        promptMode = normalized
        val r = mutateSetting(
            ns = "ui-conversation",
            path = listOf("busyEnter"),
            value = JsonPrimitive(normalized),
            unset = false,
            expectedRevision = expectedRevision,
        )
        return r.isSuccess
    }

    /** 描述凭据槽位状态（credentials/describe）。 */
    suspend fun describeCredentials(refs: List<String>): Map<String, CredentialStatus> {
        if (!::rpc.isInitialized || refs.isEmpty()) return emptyMap()
        return runCatching {
            val v = rpc.call("credentials/describe", buildJsonObject {
                put("refs", buildJsonArray { refs.distinct().take(64).forEach { add(JsonPrimitive(it)) } })
            })
            buildMap {
                for ((k, raw) in v) {
                    val o = raw as? JsonObject ?: continue
                    put(
                        k,
                        CredentialStatus(
                            ref = k,
                            configured = o.str("configured") == "true",
                            source = o.str("source") ?: "",
                            writable = o.str("writable") == "true",
                            masked = o.str("masked") ?: "",
                        ),
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun setCredential(ref: String, value: String): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        return runCatching {
            rpc.callRaw("credentials/set", buildJsonObject { put("ref", ref); put("value", value) })
            Unit
        }
    }

    suspend fun unsetCredential(ref: String): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        return runCatching {
            rpc.callRaw("credentials/unset", buildJsonObject { put("ref", ref) })
            Unit
        }
    }

    /** 上游模型发现结果条目（`llm/discoverModels`）。 */
    data class DiscoveredModel(
        val id: String,
        val name: String = "",
        val contextWindow: Long? = null,
        val maxTokens: Long? = null,
        val inputModalities: List<String>? = null,
    )

    /** 拉取提供商上游/适配器可用模型列表（`llm/discoverModels`，不写配置）。 */
    suspend fun discoverModels(
        settingsNs: String,
        provider: String? = null,
        baseURL: String? = null,
        api: String? = null,
        apiKey: String? = null,
    ): Result<List<DiscoveredModel>> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("网关连接尚未就绪"))
        return runCatching {
            val args = buildJsonObject {
                put("settingsNs", settingsNs)
                put("request", buildJsonObject {
                    if (!provider.isNullOrBlank()) put("provider", provider.trim())
                    if (!baseURL.isNullOrBlank()) put("baseURL", baseURL.trim())
                    if (!api.isNullOrBlank()) put("api", api.trim())
                    if (!apiKey.isNullOrBlank()) put("apiKey", apiKey.trim())
                })
            }
            val raw = rpc.callRaw("llm/discoverModels", args)
            val arr = (raw as? JsonArray)
                ?: (raw as? JsonObject)?.get("models") as? JsonArray
                ?: (raw as? JsonObject)?.get("value") as? JsonArray
                ?: JsonArray(emptyList())
            val seen = HashSet<String>()
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                if (!seen.add(id)) return@mapNotNull null
                val mods = (o["inputModalities"] as? JsonArray)?.mapNotNull { m ->
                    runCatching { m.jsonPrimitive.content }.getOrNull()?.takeIf { it == "text" || it == "image" }
                }
                DiscoveredModel(
                    id = id,
                    name = o.str("name") ?: "",
                    contextWindow = o.long("contextWindow"),
                    maxTokens = o.long("maxTokens"),
                    inputModalities = mods,
                )
            }
        }
    }

    /** 模型提供商目录条目（合并 `llm/listProviders` 与 `llm/listConfigurableProviders`）。 */
    data class ProviderDirectoryItem(
        val provider: String,
        val displayName: String,
        val settingsNs: String,
        val settingsPath: List<String>,
        val active: Boolean,
        val declared: Boolean = false,
        val defaultBaseUrl: String = "",
        val baseUrlEnv: List<String> = emptyList(),
    )

    /** 内置插件清单条目（来自 `pluginInventory/list`）。 */
    data class PluginInventoryItem(
        val entryId: String,
        val moduleName: String,
        val title: String,
        val description: String,
        val enabled: Boolean,
        val conditional: Boolean = false,
        val fiberPhase: String = "",
        val diagnostic: String = "",
        val experimental: Boolean = false,
        val builtIn: Boolean = true,
        val origin: String = "",
        val version: String = "",
    )

    data class PluginPresetGroup(
        val id: String,
        val name: String,
        val isDefault: Boolean,
        val broken: String = "",
        val rows: List<PluginInventoryItem>,
    )

    data class PluginInventoryData(
        val managementAvailable: Boolean = false,
        val entries: List<PluginInventoryItem> = emptyList(),
        val agentPresets: List<PluginPresetGroup> = emptyList(),
    )

    /** 插件包条目（对齐 DSH `pluginManager/listBundles` 返回的 `BundleInfo`）。 */
    data class UserPluginItem(
        val id: String,
        val name: String,
        val version: String = "",
        val description: String = "",
        val enabled: Boolean = true,
        val source: String = "",
        val official: Boolean = false,
        val installed: Boolean = true,
        val availability: String = "profile",
        val installTargetSpec: String? = null,
        val removable: Boolean = true,
        val listedByDefault: Boolean = true,
        val errorDiagnostic: String = "",
        val moduleNames: List<String> = emptyList(),
        /** DSH `listBundles` 给出的可更新方式：`registry` / `git`；空串表示不可更新。 */
        val update: String = "",
    ) {
        /** 仅 npm 源安装的第三方插件走 App 内检查更新 + 升级。 */
        val registryUpdatable: Boolean
            get() = update == "registry" && !official && installed && removable
    }

    /** `pluginManager/listBundles` 分组结果：官方可选扩展包 vs 用户已安装插件包。 */
    data class PluginBundlesResult(
        val officialBundles: List<UserPluginItem> = emptyList(),
        val userPlugins: List<UserPluginItem> = emptyList(),
    )

    /** 插件介绍文档（对齐 DSH `pluginManager/readBundleDetail`）。 */
    data class PluginBundleDetail(
        val found: Boolean,
        val origin: String = "",
        val path: String = "",
        val markdown: String = "",
    )

    /** 插件市场/可下载插件条目（对齐 DSH `pluginMarket/search` 返回结构）。 */
    data class MarketPluginItem(
        val id: String,
        val name: String,
        val version: String = "",
        val description: String = "",
        val installed: Boolean = false,
        val installSpec: String = id,
        val registry: String? = null,
    )

    /** DeepSeek 账号登录授权尝试状态。 */
    data class AccountLoginAttempt(
        val id: String? = null,
        val phase: String? = null,
        val authorizeUrl: String? = null,
        val error: String? = null,
        val errorCode: String? = null,
    )

    @Volatile private var lastSignInAttemptId: String? = null
    @Volatile private var activeTurnEpoch: Int = 0
    /** 网关直连/局域网桥接模式的本地登录回调转发器；登录结束或取消时关闭。 */
    @Volatile private var accountRelay: AccountCallbackRelay? = null

    fun clearSignInAttemptCache() {
        lastSignInAttemptId = null
    }

    /** 关掉登录回调转发器（登录成功、失败、取消或超时后由 UI 层调用）。 */
    fun stopAccountRelay() {
        accountRelay?.close()
        accountRelay = null
    }

    /** 回调转发时附带的 Host fence 与已兑换 cookie（宿主 `/oauth/callback` 不校验它们，但保持链路一致）。 */
    private fun accountRelayHeaders(): Map<String, String> = buildMap {
        if (hostHeader.isNotBlank()) put("Host", hostHeader)
        runCatching { cookieJar.loadAllAsHeader() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { put("Cookie", it) }
    }

    /**
     * 解析本次登录要交给 DSH 的 callbackOrigin。
     *
     * DSH `loginOrigin` 只接受 loopback HTTP + 显式端口，并把 `${origin}/oauth/callback` 当
     * OAuth redirect_uri，所以这里不能再用网关 baseUrl（`http://10.0.0.140:3080` 会被拒成
     * `account: protocol`）：
     * - SSH 隧道：手机自带 `127.0.0.1:<localPort>` 转发口，浏览器直达宿主，直接用；
     * - 网关直连 / 局域网桥接：起本地回调转发器，把浏览器回调按原路径转给宿主。
     */
    private fun ensureAccountCallbackOrigin(): String? {
        val tunnelPort = tunnel?.localPort()?.takeIf { it > 0 }
        if (tunnelPort != null) {
            // 隧道口已经能直达宿主 webServer，不需要本地代理
            accountRelay?.close()
            accountRelay = null
            val direct = AccountCallbackRelay.loopbackOrigin(tunnelPort)
            return direct.takeIf { AccountCallbackRelay.isAcceptedCallbackOrigin(it) }
        }
        accountRelay?.let { return it.origin }
        // 网关 baseUrl 本身就是 loopback 且无挂载路径时可直接当回调口
        val baseOrigin = baseUrl?.trimEnd('/')?.takeIf { it.isNotBlank() }
        if (baseOrigin != null && AccountCallbackRelay.isAcceptedCallbackOrigin(baseOrigin)) return baseOrigin
        val target = baseOrigin
            ?: localPort.takeIf { it > 0 }?.let { AccountCallbackRelay.loopbackOrigin(it) }
            ?: return null
        val relay = runCatching {
            AccountCallbackRelay.start(target, ::accountRelayHeaders, allowInsecureTls)
        }.onFailure {
            android.util.Log.w("DshAccount", "callback relay start failed: ${it.message}")
        }.getOrNull() ?: return null
        if (!AccountCallbackRelay.isAcceptedCallbackOrigin(relay.origin)) {
            relay.close()
            return null
        }
        accountRelay = relay
        android.util.Log.i("DshAccount", "callback relay ${relay.origin} -> $target")
        return relay.origin
    }

    /** Agent 预设条目（来自 `agentPresetRegistry/list`）。 */
    data class AgentPresetItem(
        val id: String,
        val name: String,
        val description: String,
        val isDefault: Boolean,
        val builtIn: Boolean,
        val broken: String = "",
    )

    /** 批量修改 DSH 设置（`settings/mutate`），支持单次原子更新多个路径（如自定义提供商配置）。 */
    suspend fun mutateSettings(
        ns: String,
        ops: List<Triple<String, List<String>, kotlinx.serialization.json.JsonElement?>>,
        expectedRevision: Long? = null,
    ): Result<JsonObject> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        return runCatching {
            val opsJson = buildJsonArray {
                for ((opName, path, value) in ops) {
                    add(buildJsonObject {
                        put("op", opName)
                        put("path", buildJsonArray { path.forEach { add(JsonPrimitive(it)) } })
                        if (opName != "unset" && value != null) put("value", value)
                    })
                }
            }
            val args = buildJsonObject {
                put("ns", ns)
                put("ops", opsJson)
                if (expectedRevision != null) put("expectedRevision", expectedRevision.toInt())
            }
            val res = rpc.call("settings/mutate", args)
            if (ns == "ui-conversation") {
                val m = (res["value"] as? JsonObject).str("busyEnter")
                if (m == "queue" || m == "steer") promptMode = m
            }
            res
        }
    }

    /** 拉取模型提供商目录（`llm/listProviders` + `llm/listConfigurableProviders`）；失败返回 null 以便区分空列表。 */
    suspend fun fetchProviderDirectory(): List<ProviderDirectoryItem>? {
        if (!::rpc.isInitialized) return null
        return runCatching {
            val activeRaw = runCatching { rpc.callRaw("llm/listProviders", JsonObject(emptyMap())) as? JsonArray }.getOrNull()
            val configRaw = runCatching { rpc.callRaw("llm/listConfigurableProviders", JsonObject(emptyMap())) as? JsonArray }.getOrNull()
            if (activeRaw == null && configRaw == null) return@runCatching null
            val activeIds = LinkedHashMap<String, String>()
            activeRaw.orEmpty().forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val id = o.str("id") ?: return@forEach
                activeIds[id] = o.str("name") ?: id
            }
            val out = mutableListOf<ProviderDirectoryItem>()
            val seen = HashSet<String>()
            configRaw.orEmpty().forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val pid = o.str("provider") ?: return@forEach
                seen += pid
                val path = (o["settingsPath"] as? JsonArray).orEmpty().mapNotNull { p ->
                    runCatching { p.jsonPrimitive.content }.getOrNull()
                }
                val envList = (o["baseURLEnv"] as? JsonArray).orEmpty().mapNotNull { p ->
                    runCatching { p.jsonPrimitive.content }.getOrNull()
                }
                out += ProviderDirectoryItem(
                    provider = pid,
                    displayName = o.str("displayName") ?: pid,
                    settingsNs = o.str("settingsNs") ?: "",
                    settingsPath = path,
                    active = pid in activeIds,
                    declared = o.str("declared") == "true",
                    defaultBaseUrl = o.str("defaultBaseURL") ?: "",
                    baseUrlEnv = envList,
                )
            }
            for ((id, name) in activeIds) {
                if (id !in seen) {
                    out += ProviderDirectoryItem(
                        provider = id,
                        displayName = name,
                        settingsNs = "",
                        settingsPath = emptyList(),
                        active = true,
                    )
                }
            }
            out.sortedBy {
                when (it.provider) {
                    "deepseek-account" -> 0
                    "deepseek-official" -> 1
                    else -> 2
                }
            }
        }.getOrNull()
    }

    /** 拉取内置插件清单（`pluginInventory/list`）。 */
    suspend fun fetchPluginInventory(): PluginInventoryData? {
        if (!::rpc.isInitialized) return null
        return runCatching {
            val v = rpc.call("pluginInventory/list", buildJsonObject {})
            fun parsePluginRow(o: JsonObject): PluginInventoryItem? {
                val mod = o.str("moduleName") ?: return null
                val meta = o["meta"] as? JsonObject
                val title = resolveLocalizedText(meta?.get("title")).ifBlank { meta.str("title") ?: "" }
                val desc = resolveLocalizedText(meta?.get("description")).ifBlank { meta.str("description") ?: "" }
                val enVal = o.str("enabled")
                val badges = ((o["badges"] as? JsonArray).orEmpty() + (meta?.get("badges") as? JsonArray).orEmpty())
                    .mapNotNull { (it as? JsonPrimitive)?.content }
                val bare = mod.substringAfterLast('/').removePrefix("dsh-")
                val isExp = o.str("experimental") == "true" ||
                    meta.str("experimental") == "true" ||
                    "experimental" in badges ||
                    bare in setOf(
                        "voice-input", "sensevoice", "speech-input",
                        "plugin-index", "custom-plugin-index", "plugin-discovery",
                        "auto-approval-review", "permission-review", "auto-review",
                        "pr-worktree", "github-pr", "worktree",
                    )
                val origin = o.str("origin") ?: o.str("source") ?: ""
                val isBuiltIn = o.str("builtIn")?.let { it == "true" }
                    ?: (origin !in setOf("user", "installed", "npm", "external", "local"))
                return PluginInventoryItem(
                    entryId = o.str("entryId") ?: mod,
                    moduleName = mod,
                    title = title,
                    description = desc,
                    enabled = enVal == "true",
                    conditional = enVal == "conditional",
                    fiberPhase = o.str("fiberPhase") ?: "",
                    diagnostic = o.str("diagnostic") ?: "",
                    experimental = isExp,
                    builtIn = isBuiltIn,
                    origin = origin,
                    version = o.str("version") ?: meta.str("version") ?: "",
                )
            }
            val entries = (v["entries"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parsePluginRow) }
            val presets = (v["agentPresets"] as? JsonArray).orEmpty().mapNotNull { el ->
                val go = el as? JsonObject ?: return@mapNotNull null
                val id = go.str("id") ?: return@mapNotNull null
                val rows = (go["rows"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parsePluginRow) }
                PluginPresetGroup(
                    id = id,
                    name = go.str("name") ?: id,
                    isDefault = go.str("isDefault") == "true",
                    broken = go.str("broken") ?: "",
                    rows = rows,
                )
            }
            PluginInventoryData(
                managementAvailable = v.str("managementAvailable") == "true",
                entries = entries,
                agentPresets = presets,
            )
        }.getOrNull()
    }

    /** 拉取 Agent 预设列表（优先 `agentPresets/list`，兼容 `agentPresetRegistry/list`）。 */
    suspend fun fetchAgentPresets(): List<AgentPresetItem> = fetchAgentPresetsResult().getOrDefault(emptyList())

    /**
     * 拉取 Agent 预设目录，**区分「失败」与「网关就是空的」**。
     *
     * 侧栏/空会话的选择器必须与网关真值一致：网关删掉自定义预设后要能清空本地缓存，
     * 网络失败则保留上一份可用列表，所以这里返回 Result 而不是用空列表兜底。
     */
    suspend fun fetchAgentPresetsResult(): Result<List<AgentPresetItem>> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 通道尚未初始化"))
        return runCatching {
            val raw = runCatching { rpc.call("agentPresets/list", buildJsonObject {}) }.getOrNull()
                ?: rpc.call("agentPresetRegistry/list", buildJsonObject {})
            val arr = (raw["presets"] as? JsonArray) ?: (raw["items"] as? JsonArray)
                ?: throw IllegalStateException("预设目录格式不符")
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.str("id") ?: return@mapNotNull null
                AgentPresetItem(
                    id = id,
                    name = o.str("name") ?: id,
                    description = o.str("description") ?: "",
                    isDefault = o.str("isDefault") == "true",
                    builtIn = id in BUILT_IN_AGENT_PRESET_IDS,
                    broken = o.str("broken") ?: "",
                )
            }
        }
    }

    /**
     * 订阅 Agent 预设目录变更：网关新增/删除预设、插件启停、别处切换默认预设都会回调。
     * 与 `watchSettingsChanges` 相比只关心预设相关事件，用于常驻的轻量同步。
     */
    fun watchAgentPresetChanges(onChanged: () -> Unit): () -> Unit {
        if (!::mux.isInitialized) return {}
        val job = scope.launch {
            mux.events.collect { ev ->
                if (ev.str("type") != "emit") return@collect
                when (ev.str("event")) {
                    "agent-preset/selected",
                    "plugin-manager/changed",
                    "plugin-market/changed",
                    "permission-presets/catalog-changed" -> onChanged()
                    "settings/document-updated" -> {
                        val ns = (ev["args"] as? JsonArray)?.firstOrNull()
                            ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                        if (ns.isNullOrBlank() || ns == "agent-preset-registry") onChanged()
                    }
                }
            }
        }
        // 断线窗口里的事件不会重放，重连即视为可能变过
        val reconnectJob = scope.launch { mux.onReconnected.collect { onChanged() } }
        return {
            job.cancel()
            reconnectJob.cancel()
        }
    }

    /** 切换指定会话（默认当前会话）的 Agent 预设，对齐 DSH `agentPresets/select`。 */
    suspend fun selectAgentPreset(presetId: String, targetSessionId: String = sessionId): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!::rpc.isInitialized) throw IllegalStateException("RPC 通道尚未初始化")
            if (targetSessionId.isBlank()) throw IllegalStateException("会话未打开")
            rpc.call("agentPresets/select", buildJsonObject {
                put("agentId", targetSessionId)
                put("agentPreset", presetId)
            })
            if (targetSessionId == sessionId) {
                _agentPresetFlow.value = presetId
                scope.launch {
                    invalidateSlashCatalog()
                    runCatching { refreshSlashCatalog(force = true) }
                    runCatching { refreshProjections() }
                }
            }
            _catalogDirty.tryEmit(Unit)
            Unit
        }
    }

    /** 原始有序 DSH 事件快照（供右侧官方轨迹账本渲染）。 */
    fun rawEventsSnapshot(): List<ChatTranscript.Event> = transcript.rawEventsSnapshot()

    /** 打开 DSH 设置文档（宿主机文本编辑器）。仅用户主动点击时调用。 */
    suspend fun openDshSettingsDocument(): Boolean = runCatching {
        rpc.call("settings/openSettingsDocument", buildJsonObject {})
        true
    }.getOrDefault(false)

    private fun accountClientMetadata(): JsonObject = buildJsonObject {
        put("version", "dsh-remote-android/0.1")
        put("locale", java.util.Locale.getDefault().language.ifBlank { "zh" })
        put("timezoneOffsetSeconds", java.util.TimeZone.getDefault().rawOffset / 1000)
    }

    /** 读取账号状态（account/getState，无参数）。 */
    suspend fun fetchAccountState(): JsonObject? = runCatching {
        rpc.call("account/getState", buildJsonObject {})
    }.getOrNull()

    /** 解析 `account/getState` 返回中的 `attempt` 字段。 */
    fun parseAccountAttempt(state: JsonObject?): AccountLoginAttempt? {
        val att = state?.get("attempt") as? JsonObject ?: return null
        val id = att.str("id")
        if (!id.isNullOrBlank()) lastSignInAttemptId = id
        val errCode = att.str("errorCode")
        val errMsg = att.str("error") ?: att.str("message") ?: when (errCode) {
            "expired" -> "登录授权已过期，请重试"
            "network" -> "网关请求 DeepSeek 授权服务超时或网络异常"
            "no-response" -> "DeepSeek 授权服务无响应"
            "protocol" -> "回调地址或协议不受当前网关支持"
            "storage" -> "宿主机凭据存储写入失败"
            else -> null
        }
        return AccountLoginAttempt(
            id = id,
            phase = att.str("phase"),
            authorizeUrl = att.str("authorizeUrl"),
            error = errMsg,
            errorCode = errCode,
        )
    }

    /** 读取账号资料与余额；client 元数据对齐 DSH AccountClientMetadata。 */
    suspend fun fetchAccountDetails(): Pair<JsonObject?, JsonObject?> {
        val client = accountClientMetadata()
        val profile = runCatching {
            rpc.call("account/getProfile", buildJsonObject { put("client", client) })
        }.getOrNull()
        val balance = runCatching {
            rpc.call("account/getBalance", buildJsonObject { put("client", client) })
        }.getOrNull()
        return profile to balance
    }

    private fun isMethodUnavailableError(t: Throwable): Boolean {
        val msg = t.message.orEmpty()
        return msg.contains("not found", ignoreCase = true) ||
            msg.contains("unknown method", ignoreCase = true) ||
            msg.contains("METHOD_NOT_FOUND", ignoreCase = true) ||
            msg.contains("404")
    }

    /**
     * 发起 DeepSeek 账号远程登录授权，返回用于手机浏览器跳转的 `authorizeUrl`。
     *
     * 对齐 `@deepseek-ai/dsh-deepseek-account`：
     * `account/startSignIn` 首次调用会同步返回 `attempt.phase == "initializing"`（`authorizeUrl` 尚未生成，
     * 需等服务端异步完成 `auth_init` 后再切到 `"waiting-browser"` 并填充 `authorizeUrl`）。
     * 旧实现只立刻读了一次 `account/getState` 就报错返回，导致必须点两次才能跳转；
     * 这里在 `initializing` 阶段轮询等待 `authorizeUrl` 就绪，一次点击即可直接跳转。
     */
    suspend fun startAccountLogin(): Result<String> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        // 网关（dsh-deepseek-account `loginOrigin`）只认 loopback HTTP + 显式端口；
        // 旧实现把网关 baseUrl 原样当 callbackOrigin，局域网/隧道直连时必然
        // `gateway/internal: account: protocol`。改由 ensureAccountCallbackOrigin 提供
        // 手机侧 loopback 入口（SSH 隧道口或本地回调转发器）。
        val origin = ensureAccountCallbackOrigin()
            ?: return Result.failure(IllegalStateException("当前连接没有可用的登录回调入口"))
        val signInArgs = buildJsonObject {
            put("client", accountClientMetadata())
            put("callbackOrigin", origin)
            put("loginSource", "web")
        }
        val emptyArgs = buildJsonObject {}
        val candidates = linkedSetOf(
            "account/startSignIn",
            "account/beginSignIn",
            "account/startLogin",
            "account/signIn",
            "account/login",
            "account/authorize",
        )
        var lastErr: Throwable? = null

        suspend fun awaitAuthorizeUrl(initialRes: JsonObject): Result<String> {
            val attempt = initialRes["attempt"] as? JsonObject
            val value = initialRes["value"] as? JsonObject
            val attId = attempt?.str("id") ?: value?.str("id") ?: initialRes.str("attemptId")
            if (!attId.isNullOrBlank()) lastSignInAttemptId = attId

            val immediateUrl = initialRes.str("authorizeUrl")
                ?: attempt?.str("authorizeUrl")
                ?: value?.str("authorizeUrl")
            if (!immediateUrl.isNullOrBlank()) return Result.success(immediateUrl)

            var latestPhase = attempt?.str("phase") ?: value?.str("phase")
            var latestErr = parseAccountAttempt(initialRes)?.error
            val terminalFail = setOf("failed", "error", "cancelled", "expired")
            if (latestPhase in terminalFail) {
                return Result.failure(IllegalStateException(latestErr ?: "授权初始化失败 ($latestPhase)"))
            }

            // 最多等待 12 秒（48 * 250ms），等待服务端 auth_init 异步返回 authorizeUrl
            repeat(48) { idx ->
                if (idx > 0) delay(250)
                val st = fetchAccountState()
                if (st?.str("status") == "credential-stored") {
                    return Result.failure(IllegalStateException("ACCOUNT_ALREADY_SIGNED_IN"))
                }
                val polled = parseAccountAttempt(st)
                if (polled != null) {
                    if (!polled.authorizeUrl.isNullOrBlank()) {
                        return Result.success(polled.authorizeUrl)
                    }
                    latestPhase = polled.phase ?: latestPhase
                    latestErr = polled.error ?: latestErr
                    if (polled.phase in terminalFail) {
                        return Result.failure(IllegalStateException(polled.error ?: "授权初始化失败 (${polled.phase})"))
                    }
                }
            }
            return Result.failure(IllegalStateException(latestErr ?: "获取授权链接超时，请重试"))
        }

        suspend fun tryMethods(methods: Iterable<String>): Result<String>? {
            for (method in methods) {
                var r = runCatching { rpc.call(method, signInArgs, timeoutMs = 15_000) }
                if (r.isFailure) {
                    android.util.Log.w("DshDebug", "try1($method, signInArgs) err=${r.exceptionOrNull()?.message}")
                }
                if (r.isFailure && r.exceptionOrNull()?.message?.contains("arguments-invalid", ignoreCase = true) == true) {
                    val reqArgs = buildJsonObject { put("request", signInArgs) }
                    r = runCatching { rpc.call(method, reqArgs, timeoutMs = 15_000) }
                    if (r.isFailure) {
                        android.util.Log.w("DshDebug", "try2($method, reqArgs) err=${r.exceptionOrNull()?.message}")
                    }
                }
                if (r.isFailure && r.exceptionOrNull()?.message?.contains("arguments-invalid", ignoreCase = true) == true) {
                    r = runCatching { rpc.call(method, emptyArgs, timeoutMs = 15_000) }
                }
                if (r.isSuccess) {
                    val awaited = awaitAuthorizeUrl(r.getOrThrow())
                    if (awaited.isSuccess || awaited.exceptionOrNull()?.message == "ACCOUNT_ALREADY_SIGNED_IN") {
                        return awaited
                    }
                    // 若刚刚退出登录或残留旧 attempt 处于 cancelled/failed/expired/超时，清理后重开一轮
                    android.util.Log.w("DshDebug", "startAccountLogin($method) awaitAuthorizeUrl failed: ${awaited.exceptionOrNull()?.message}; retrying fresh attempt")
                    runCatching { cancelAccountLogin() }
                    lastSignInAttemptId = null
                    delay(250)
                    val retryRes = runCatching { rpc.call(method, signInArgs, timeoutMs = 15_000) }
                    if (retryRes.isSuccess) return awaitAuthorizeUrl(retryRes.getOrThrow())
                    return awaited
                }
                val err = r.exceptionOrNull()!!
                android.util.Log.w("DshDebug", "startAccountLogin($method) err=${err.message} details=${(err as? DshRpc.RpcError)?.details}")
                val errMsg = err.message.orEmpty()
                if (method == "account/startSignIn" &&
                    (errMsg.contains("ALREADY_IN_FLIGHT", ignoreCase = true) || errMsg.contains("already running", ignoreCase = true))
                ) {
                    runCatching { cancelAccountLogin() }
                    lastSignInAttemptId = null
                    delay(300)
                    val retryRes = runCatching { rpc.call(method, signInArgs, timeoutMs = 15_000) }
                    if (retryRes.isSuccess) return awaitAuthorizeUrl(retryRes.getOrThrow())
                }
                lastErr = err
                if (!isMethodUnavailableError(err)) return Result.failure(err)
            }
            return null
        }

        tryMethods(candidates)?.let { return it }

        if (tunnel != null) {
            val discovered = tunnel.discoverAccountEndpoints()
                .filter { it !in candidates && (it.contains("signIn", true) || it.contains("login", true) || it.contains("auth", true)) }
            if (discovered.isNotEmpty()) {
                tryMethods(discovered)?.let { return it }
            }
            val cliRes = tunnel.startAccountLoginCli()
            if (cliRes.isSuccess) return cliRes
            lastErr = cliRes.exceptionOrNull() ?: lastErr
        }

        return Result.failure(lastErr ?: IllegalStateException("当前网关不支持远程账号登录"))
    }

    /** 取消正在进行的 DeepSeek 账号登录授权（对齐 `dsh-deepseek-account`：`account/cancelSignIn({ attemptId })`）。 */
    suspend fun cancelAccountLogin(): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        return runCatching {
            val attemptId = lastSignInAttemptId ?: parseAccountAttempt(fetchAccountState())?.id
            val payloads = buildList {
                if (!attemptId.isNullOrBlank()) {
                    add(buildJsonObject { put("attemptId", attemptId) })
                }
                add(buildJsonObject {})
            }
            for (method in listOf("account/cancelSignIn", "account/cancelLogin")) {
                for (args in payloads) {
                    val r = runCatching { rpc.call(method, args) }
                    if (r.isSuccess) return@runCatching
                    val err = r.exceptionOrNull()
                    if (err != null && !err.message.orEmpty().contains("arguments-invalid", ignoreCase = true)) {
                        break
                    }
                }
            }
            Unit
        }
    }

    /** 退出 DeepSeek 账号登录（对齐 `dsh-deepseek-account`：`account/signOut({ client: AccountClientMetadata })`）。 */
    suspend fun signOutAccount(): Result<Unit> {
        // 退出登录即终止任何进行中的授权尝试，本地回调转发器一并回收
        stopAccountRelay()
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        val client = accountClientMetadata()
        val clientArgs = buildJsonObject { put("client", client) }
        val requestArgs = buildJsonObject { put("request", clientArgs) }
        val emptyArgs = buildJsonObject {}
        val candidates = linkedSetOf("account/signOut", "account/logout", "account/clearSession")
        var lastErr: Throwable? = null

        suspend fun trySignOutMethod(method: String): Result<Unit>? {
            var r = runCatching { rpc.call(method, clientArgs) }
            if (r.isFailure && r.exceptionOrNull()?.message?.contains("arguments-invalid", ignoreCase = true) == true) {
                r = runCatching { rpc.call(method, requestArgs) }
            }
            if (r.isFailure && r.exceptionOrNull()?.message?.contains("arguments-invalid", ignoreCase = true) == true) {
                r = runCatching { rpc.call(method, emptyArgs) }
            }
            if (r.isSuccess) return Result.success(Unit)
            val err = r.exceptionOrNull()!!
            lastErr = err
            if (!isMethodUnavailableError(err)) return Result.failure(err)
            return null
        }

        for (method in candidates) {
            trySignOutMethod(method)?.let { res ->
                if (res.isSuccess) lastSignInAttemptId = null
                return res
            }
        }
        if (tunnel != null) {
            val discovered = tunnel.discoverAccountEndpoints()
                .filter { it !in candidates && (it.contains("signOut", true) || it.contains("logout", true)) }
            for (method in discovered) {
                trySignOutMethod(method)?.let { res ->
                    if (res.isSuccess) lastSignInAttemptId = null
                    return res
                }
            }
            val cliRes = tunnel.signOutAccountCli()
            if (cliRes.isSuccess) {
                lastSignInAttemptId = null
                return cliRes
            }
        }
        return Result.failure(lastErr ?: IllegalStateException("当前网关不支持退出登录"))
    }

    /**
     * 拉取插件包列表（对齐 DSH `pluginManager/listBundles`）：
     * 同时返回官方可选扩展包（`officialBundles`）与用户已安装第三方插件包（`userPlugins`）。
     * 若远端网关未挂载 `pluginManager/listBundles`，回退到旧 RPC 或 SSH 宿主机 `package.json` 查询。
     */
    suspend fun fetchPluginBundles(): PluginBundlesResult? {
        if (::rpc.isInitialized) {
            val rawBundles = runCatching { rpc.callRaw("pluginManager/listBundles", buildJsonObject {}) }.getOrNull()
            if (rawBundles != null) {
                return parsePluginBundles(rawBundles)
            }
            for (method in listOf("pluginManager/list", "plugins/list")) {
                val raw = runCatching { rpc.callRaw(method, buildJsonObject {}) }.getOrNull() ?: continue
                return parsePluginBundles(raw)
            }
        }
        val sshList = tunnel?.listUserPlugins() ?: return null
        return PluginBundlesResult(
            officialBundles = emptyList(),
            userPlugins = sshList,
        )
    }

    /** 拉取第三方/用户插件列表（兼容旧调用入口）。 */
    suspend fun fetchUserPlugins(): List<UserPluginItem> =
        fetchPluginBundles()?.userPlugins ?: emptyList()

    /** 搜索或拉取可下载插件目录（对齐 DSH `pluginMarket/listIndexes` + `pluginMarket/search`）。 */
    suspend fun fetchAvailablePlugins(query: String = ""): List<MarketPluginItem> {
        if (!::rpc.isInitialized) return emptyList()
        val installedIds = runCatching {
            val b = fetchPluginBundles()
            (b?.userPlugins.orEmpty().filter { it.installed }.map { it.id } +
                b?.officialBundles.orEmpty().filter { it.installed }.map { it.id }).toHashSet()
        }.getOrDefault(emptySet())

        val indexesRes = runCatching { rpc.call("pluginMarket/listIndexes", buildJsonObject {}) }.getOrNull()
        val indexes = (indexesRes?.get("indexes") as? JsonArray).orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.str("url")?.takeIf { it.isNotBlank() }
        }
        if (indexes.isNotEmpty()) {
            val out = mutableListOf<MarketPluginItem>()
            val seen = HashSet<String>()
            for (url in indexes) {
                val searchArgs = buildJsonObject {
                    put("url", url)
                    put("query", buildJsonObject {
                        if (query.isNotBlank()) put("text", query.trim())
                        put("sort", buildJsonObject {
                            put("kind", if (query.isBlank()) "index" else "relevance")
                        })
                        put("offset", 0)
                        put("limit", 50)
                    })
                }
                val searchRes = runCatching { rpc.call("pluginMarket/search", searchArgs) }.getOrNull() ?: continue
                val entries = searchRes["entries"] as? JsonArray ?: continue
                for (el in entries) {
                    val o = el as? JsonObject ?: continue
                    val pkgName = o.str("name") ?: o.str("id") ?: continue
                    if (!seen.add(pkgName)) continue
                    val versionsArr = o["versions"] as? JsonArray
                    val defaultVer = o.str("defaultVersion") ?: o.str("version") ?: ""
                    val pickedVersionObj = versionsArr?.firstNotNullOfOrNull { vEl ->
                        val vo = vEl as? JsonObject ?: return@firstNotNullOfOrNull null
                        if (defaultVer.isNotBlank() && vo.str("version") == defaultVer) vo else null
                    } ?: versionsArr?.firstOrNull() as? JsonObject
                    val installObj = pickedVersionObj?.get("install") as? JsonObject
                    val installSpec = installObj?.str("spec")
                        ?: o.str("installSpec")
                        ?: pkgName
                    val registry = installObj?.str("registry")
                    val resolvedVersion = pickedVersionObj?.str("version") ?: defaultVer
                    val installationObj = o["installation"] as? JsonObject
                    val installStatus = installationObj?.str("status")
                    val isInstalled = (installStatus != null && installStatus != "not-installed") ||
                        pkgName in installedIds ||
                        installSpec in installedIds
                    val title = resolveLocalizedText(o["title"]).ifBlank { o.str("displayName") ?: pkgName }
                    val desc = resolveLocalizedText(o["description"]).ifBlank { o.str("description") ?: "" }
                    out += MarketPluginItem(
                        id = pkgName,
                        name = title,
                        version = resolvedVersion,
                        description = desc,
                        installed = isInstalled,
                        installSpec = installSpec,
                        registry = registry,
                    )
                }
            }
            return out
        }

        val args = buildJsonObject { if (query.isNotBlank()) put("query", query) }
        for (method in listOf("pluginManager/search", "pluginManager/catalog", "pluginMarket/list")) {
            val raw = runCatching { rpc.callRaw(method, args) }.getOrNull() ?: continue
            val arr = when (raw) {
                is JsonArray -> raw
                is JsonObject -> (raw["plugins"] ?: raw["items"] ?: raw["entries"] ?: raw["results"]) as? JsonArray
                else -> null
            } ?: continue
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o.str("id") ?: o.str("name") ?: o.str("packageName") ?: return@mapNotNull null
                MarketPluginItem(
                    id = id,
                    name = resolveLocalizedText(o["title"]).ifBlank { o.str("displayName") ?: o.str("name") ?: id },
                    version = o.str("version") ?: "",
                    description = resolveLocalizedText(o["description"]).ifBlank { o.str("description") ?: "" },
                    installed = o.str("installed") == "true" || id in installedIds,
                )
            }
        }
        return emptyList()
    }

    private fun extractChangeResultFailure(res: JsonObject, defaultMessage: String): String? {
        val app = res.str("application") ?: return null
        if (app != "failed" && app != "cancelled") return null
        val errObj = res["error"] as? JsonObject
        val pkgRes = res["packageResult"] as? JsonObject
        val errCode = errObj?.str("code")
        val pkgKind = pkgRes?.str("kind")
        val friendlyCode = when (errCode) {
            "already-installed" -> "该插件已安装"
            "not-bundle" -> "该包不是有效的 DSH 插件包"
            "invalid-spec" -> "插件包名称或安装地址格式无效"
            "incompatible-version" -> "该插件版本与当前网关 DSH 版本不兼容"
            "unsupported-platform" -> "该插件不支持当前宿主机平台"
            "management-required" -> "核心管理插件受保护，不能移除"
            "stale-approval" -> "构建脚本审批已失效，请重试"
            "unexpected-package" -> "安装的包与预期插件不符"
            else -> null
        } ?: when (pkgKind) {
            "not-found" -> "在源仓库中未找到该插件包"
            "no-matching-version" -> "未找到匹配版本的插件包"
            "network" -> "网关访问包仓库网络失败"
            "timeout" -> "网关下载插件超时"
            "pnpm-missing" -> "网关宿主机缺少 pnpm 环境"
            "disk-full" -> "网关宿主机磁盘空间不足"
            "permission" -> "网关宿主机目录无写入权限"
            else -> null
        }
        // 源仓库配置为空（JSON null 被读成 "null"）时 pnpm 只会回一句
        // `a registry must be an http(s) URL: null`，这里翻成能直接照做的提示。
        val registryProblem = listOfNotNull(
            errObj?.str("diagnostic"),
            pkgRes?.str("error"),
            pkgRes?.str("output"),
        ).firstOrNull { it.contains("must be an http(s) URL") }
        if (registryProblem != null) {
            return "插件源仓库地址无效（网关 registry 配置为空或不是 http(s) URL），请在网关的插件设置里选择 npm 源后重试"
        }
        // DSH 的 pnpm 缺失偶尔以原始执行错误透传（而不是 packageResult.kind=pnpm-missing），
        // 手机端直接展示会只剩 `Command failed with ENOENT: pnpm add …`。
        val details = listOfNotNull(pkgRes?.str("error"), pkgRes?.str("output"), errObj?.str("diagnostic"))
            .filter { it.isNotBlank() }
        val pnpmMissing = friendlyCode == "网关宿主机缺少 pnpm 环境" || details.any {
            Regex("spawn pnpm ENOENT|ENOENT[^\\n]*pnpm|pnpm: (not found|command not found)", RegexOption.IGNORE_CASE)
                .containsMatchIn(it)
        }
        if (pnpmMissing) {
            return "网关宿主机缺少 pnpm：本机 DSH 会自动补装，远程/外部网关请先在宿主机安装 pnpm 后重试"
        }
        return errObj?.str("diagnostic")?.takeIf { it.isNotBlank() }
            ?: pkgRes?.str("error")?.takeIf { it.isNotBlank() }
            ?: pkgRes?.str("output")?.takeIf { it.isNotBlank() }?.lines()?.lastOrNull { it.isNotBlank() }
            ?: friendlyCode
            ?: errCode?.takeIf { it.isNotBlank() }
            ?: if (app == "cancelled") "操作已取消" else defaultMessage
    }

    /**
     * 启用/停用指定插件包（对齐 DSH `pluginManager/setBundleEnabled`）：
     * - 若目标官方扩展包处于 `availability == "missing"` 且有 `installTargetSpec`，启用时按 DSH `manager-store.ts` 自动走 `installBundle`；
     * - 检查返回的 `ChangeResult.application`，若为 `"failed"` 则提取 `error.diagnostic` 报错。
     */
    suspend fun setUserPluginEnabled(
        pluginId: String,
        enabled: Boolean,
        availability: String = "profile",
        installTargetSpec: String? = null,
    ): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        if (enabled && availability == "missing" && !installTargetSpec.isNullOrBlank()) {
            return installUserPlugin(
                packageSpec = installTargetSpec,
                enabled = true,
                saveExact = !installTargetSpec.startsWith("link:"),
            )
        }
        val bundleArgs = buildJsonObject {
            put("name", pluginId)
            put("enabled", enabled)
        }
        val bundleRes = runCatching { rpc.call("pluginManager/setBundleEnabled", bundleArgs, timeoutMs = 30_000) }
        if (bundleRes.isSuccess) {
            val resObj = bundleRes.getOrThrow()
            val errCode = (resObj["error"] as? JsonObject)?.str("code")
            if (enabled && resObj.str("application") == "failed" && errCode == "not-installed") {
                val targetSpec = installTargetSpec
                    ?: fetchPluginBundles()?.officialBundles?.firstOrNull { it.id == pluginId }?.installTargetSpec
                if (!targetSpec.isNullOrBlank()) {
                    return installUserPlugin(
                        packageSpec = targetSpec,
                        enabled = true,
                        saveExact = !targetSpec.startsWith("link:"),
                    )
                }
            }
            val failMsg = extractChangeResultFailure(resObj, "切换插件状态失败")
            return if (failMsg != null) Result.failure(IllegalStateException(failMsg))
            else Result.success(Unit)
        }
        val bundleErr = bundleRes.exceptionOrNull()!!
        if (!isMethodUnavailableError(bundleErr)) {
            return Result.failure(bundleErr)
        }

        // 回退到单插件开关或 settings/mutate
        val pluginRes = runCatching {
            rpc.call("pluginManager/setPluginEnabled", buildJsonObject {
                put("id", pluginId)
                put("enabled", enabled)
            })
        }
        if (pluginRes.isSuccess) {
            val failMsg = extractChangeResultFailure(pluginRes.getOrThrow(), "切换插件状态失败")
            return if (failMsg != null) Result.failure(IllegalStateException(failMsg))
            else Result.success(Unit)
        }
        val fallback = mutateSettings(
            ns = "plugin-manager",
            ops = listOf(Triple("set", listOf("bundles", pluginId, "enabled"), JsonPrimitive(enabled))),
        )
        if (fallback.isSuccess) return Result.success(Unit)
        if (tunnel != null) {
            val sshRes = tunnel.setUserPluginEnabled(pluginId, enabled)
            if (sshRes.isSuccess) return sshRes
        }
        return Result.failure(bundleErr)
    }

    /** 启停用内置/实验性插件条目（对齐 DSH `pluginManager/setPluginEnabled` 与 `pluginManager/setBundleEnabled`）。 */
    suspend fun setInventoryPluginEnabled(entryId: String, moduleName: String, enabled: Boolean): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        if (moduleName in EXTENSION_BUNDLES || moduleName in MORE_BUNDLES || moduleName.endsWith("-bundle")) {
            return setUserPluginEnabled(moduleName, enabled)
        }
        val pluginRes = runCatching {
            rpc.call("pluginManager/setPluginEnabled", buildJsonObject {
                put("id", entryId)
                put("enabled", enabled)
            })
        }
        if (pluginRes.isSuccess) {
            val resObj = pluginRes.getOrThrow()
            val failMsg = extractChangeResultFailure(resObj, "切换插件状态失败")
            if (failMsg == null) return Result.success(Unit)
        }
        val bundleRes = setUserPluginEnabled(moduleName, enabled)
        if (bundleRes.isSuccess) return bundleRes
        val bare = moduleName.substringAfterLast('/').removePrefix("dsh-")
        val nsRes = mutateSettings(
            ns = bare,
            ops = listOf(Triple("set", listOf("enabled"), JsonPrimitive(enabled))),
        )
        if (nsRes.isSuccess) return Result.success(Unit)
        return bundleRes
    }

    /**
     * 解析插件在注册表中的最新版本（对齐 DSH `pluginManager/inspect`）。
     * 供 BOT 页「一键安装 dsh-quay-bot 最新版」展示版本号并优选源仓库。
     * 只有包名非法、不是插件包这类结构性问题才失败；注册表/旧网关探测不可用时
     * 返回不带版本号的 spec，调用方照旧可以装上最新版。
     */
    suspend fun resolvePluginSpec(packageName: String, timeoutMs: Long = 25_000): Result<PluginBootstrap.ResolvedSpec> {
        if (!::rpc.isInitialized) {
            val name = packageName.trim()
            return Result.success(PluginBootstrap.ResolvedSpec(packageName = name, spec = name))
        }
        return PluginBootstrap(rpc).resolveLatest(packageName, timeoutMs)
    }

    /**
     * 「检查更新」专用的 registry 查询客户端，与网关 RPC 通道分离。
     *
     * 网关的 `pluginManager/inspect` 只服务声明了 `dsh.bundle` 的组合包：
     * 它对注册表包读到此包「没有 dsh.bundle」就直接回 `refused/not-a-bundle`。
     * `@deepseek-ai/dsh` 是 CLI 引擎包、没有 `dsh.bundle`，因此走 inspect 永远查不到版本。
     * 这里改为手机端直接读取 npm registry 的 `/latest` 元数据拿版本号。
     */
    private val updateCheckClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * 查询 DSH 引擎在注册表上的最新稳定版本（供设置页「检查更新」按钮使用）。
     *
     * 手机端直连 npm registry 读取 `@deepseek-ai/dsh` 的 `latest` 版本元数据：
     * 先问 npmmirror（国内更快且通常可达），失败再回退 npmjs 官方源。
     * 作用域包名在 URL 里编码成 `@scope%2fname`。
     * 两个源都取不到时返回 [Result.failure]，调用方展示可读原因即可。
     */
    suspend fun checkDshLatestVersion(timeoutMs: Long = 25_000): Result<String> = withContext(Dispatchers.IO) {
        val encodedName = "@deepseek-ai%2Fdsh"
        val registries = listOf(
            "https://registry.npmmirror.com/$encodedName/latest",
            "https://registry.npmjs.org/$encodedName/latest",
        )
        val client = updateCheckClient.newBuilder()
            .connectTimeout(timeoutMs.coerceAtMost(10_000L), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        val errors = mutableListOf<String>()
        for (url in registries) {
            val host = url.substringAfter("//").substringBefore('/')
            val req = okhttp3.Request.Builder().url(url).header("Accept", "application/json").build()
            val res: okhttp3.Response? = try {
                client.newCall(req).execute()
            } catch (t: Throwable) {
                errors += "$host 连接失败：${t.message.orEmpty()}"
                null
            }
            if (res == null) continue
            res.use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    errors += "$host 返回 HTTP ${r.code}"
                    return@use
                }
                val version = runCatching {
                    json.parseToJsonElement(body).jsonObject["version"]?.jsonPrimitive?.content
                }.getOrNull()
                if (!version.isNullOrBlank() && version != "null") {
                    return@withContext Result.success(version)
                }
                errors += "$host 未返回版本号"
            }
        }
        Result.failure(IllegalStateException(errors.joinToString("；").ifBlank { "检查更新失败" }))
    }

    /**
     * 下载并安装插件包（对齐 DSH `pluginManager/installBundle`）：
     * - 自动探测 `pluginManager/registries` + `pluginRegistryProbe/fastest`（国内自动优选 npmmirror）；
     * - 完整透传 180s HTTP 读写超时（避免被旧 35s readTimeout 误杀），若网关反代超时则通过 `waitForInstall(requestId)` 无缝恢复结果；
     * - 若返回 `application == "failed"` 且存在 `pendingBuilds`（`build-blocked`），自动携带 `approvedBuilds` 重试一次；
     * - 网关不支持该 RPC 时回退到 SSH 宿主机安装。
     */
    suspend fun installUserPlugin(
        packageSpec: String,
        enabled: Boolean = true,
        saveExact: Boolean = false,
        preferredRegistry: String? = null,
    ): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        val spec = packageSpec.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "").trim()
        if (spec.isBlank()) return Result.failure(IllegalArgumentException("插件名称不能为空"))

        // 源仓库必须是 http(s) URL：DSH 用 JSON null 表示「交给 pnpm 自己的配置」，
        // 这类值（包括被读成字符串 "null" 的 null）绝不能透传给 `--registry`。
        val explicitRegistry = preferredRegistry?.trim()?.takeIf { isHttpRegistryUrl(it) }
        val fastestRegistry = explicitRegistry ?: runCatching {
            val regInfo = rpc.call("pluginManager/registries", buildJsonObject {}, timeoutMs = 4_000)
            val configured = regInfo.str("registry") ?: regInfo.str("configured")
            val resolved = regInfo.str("resolved")
            if (configured == null && resolved == "https://registry.npmjs.org/") {
                val probe = rpc.call("pluginRegistryProbe/fastest", buildJsonObject {}, timeoutMs = 4_000)
                probe.str("fastest")?.takeIf { isHttpRegistryUrl(it) }
            } else null
        }.getOrNull()?.takeIf { isHttpRegistryUrl(it) }

        val requestId = UUID.randomUUID().toString()
        fun buildInstallArgs(approvedBuilds: List<String> = emptyList(), minimal: Boolean = false): JsonObject = buildJsonObject {
            put("spec", spec)
            if (!minimal) {
                put("options", buildJsonObject {
                    put("enabled", enabled)
                    if (saveExact) put("saveExact", true)
                    put("requestId", requestId)
                    if (isHttpRegistryUrl(fastestRegistry)) put("registry", fastestRegistry)
                    if (approvedBuilds.isNotEmpty()) {
                        put("approvedBuilds", buildJsonArray { approvedBuilds.forEach { add(JsonPrimitive(it)) } })
                    }
                })
            }
        }

        suspend fun recoverWaitResult(): JsonObject? {
            repeat(24) { idx ->
                if (idx > 0) delay(2_500)
                val waitRes = runCatching {
                    rpc.callRaw(
                        endpoint = "pluginManager/waitForInstall",
                        args = buildJsonObject { put("requestId", requestId) },
                        timeoutMs = 30_000,
                        retryOnTransportError = true,
                    )
                }.getOrNull()
                if (waitRes is JsonObject && waitRes.containsKey("application")) {
                    return waitRes
                }
                // null 代表宿主机的该次安装已经结束：检查是否已出现在已安装列表
                if (waitRes != null) {
                    val bundles = runCatching { fetchPluginBundles() }.getOrNull()
                    val bareName = spec.substringBeforeLast('@').ifBlank { spec }
                    val found = bundles?.userPlugins.orEmpty().any {
                        it.id == spec || it.id == bareName || it.source == spec || spec in it.moduleNames
                    } || bundles?.officialBundles.orEmpty().any {
                        it.id == spec || it.installTargetSpec == spec
                    }
                    if (found) {
                        return buildJsonObject {
                            put("changed", true)
                            put("application", "applied")
                            put("stage", "enable")
                            put("target", bareName)
                        }
                    }
                    return null
                }
            }
            return null
        }

        var r = runCatching {
            rpc.call(
                endpoint = "pluginManager/installBundle",
                args = buildInstallArgs(),
                timeoutMs = 180_000,
                retryOnTransportError = false,
            )
        }
        if (r.isFailure) {
            val firstErr = r.exceptionOrNull()!!
            val msg = firstErr.message.orEmpty()
            if (msg.contains("arguments-invalid", ignoreCase = true) || msg.contains("bad-request", ignoreCase = true)) {
                r = runCatching {
                    rpc.call("pluginManager/installBundle", buildInstallArgs(minimal = true), timeoutMs = 180_000, retryOnTransportError = false)
                }
            } else if (firstErr is DshRpc.ProtocolException) {
                // Gateway 反代超时或连接断流时，通过 waitForInstall(requestId) 拉取正在进行的安装结果
                recoverWaitResult()?.let { recovered -> r = Result.success(recovered) }
            }
        }
        if (r.isSuccess) {
            var resObj = r.getOrThrow()
            if (resObj.str("application") == "failed") {
                val pendingBuilds = (resObj["pendingBuilds"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                    .orEmpty()
                if (pendingBuilds.isNotEmpty()) {
                    val retry = runCatching {
                        rpc.call(
                            endpoint = "pluginManager/installBundle",
                            args = buildInstallArgs(approvedBuilds = pendingBuilds),
                            timeoutMs = 180_000,
                            retryOnTransportError = false,
                        )
                    }
                    if (retry.isSuccess) {
                        resObj = retry.getOrThrow()
                    }
                }
            }
            val failMsg = extractChangeResultFailure(resObj, "下载安装插件失败")
            return if (failMsg != null) Result.failure(IllegalStateException(failMsg))
            else Result.success(Unit)
        }

        val err = r.exceptionOrNull()!!
        if (!isMethodUnavailableError(err)) {
            return Result.failure(err)
        }
        if (tunnel != null) {
            return tunnel.installUserPlugin(spec)
        }
        return Result.failure(
            IllegalStateException("当前直连网关不支持远程安装插件，请使用 SSH 连接或在宿主机安装 (${err.message.orEmpty()})"),
        )
    }

    /**
     * 检查并更新一个已安装的第三方插件到 npm 最新兼容版。
     *
     * 1. `pluginManager/listVersions` 由网关宿主机实时向 npm 查询比当前版本更新的列表；
     * 2. 选取 `latest` 标签 / 最新稳定且兼容当前 DSH 的版本；
     * 3. `pluginManager/updateBundle` 替换安装，失败返回可读原因，待审批构建脚本时自动批准重试一次。
     *
     * @return 已安装版本与最新版本信息；`alreadyLatest=true` 表示无需更新。
     */
    suspend fun updateUserPlugin(pluginId: String, timeoutMs: Long = 180_000): Result<PluginBootstrap.InstalledUpdate> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        val name = pluginId.trim()
        if (name.isBlank()) return Result.failure(IllegalArgumentException("插件名称不能为空"))
        val resolved = PluginBootstrap(rpc).resolveInstalledLatest(name)
        if (resolved.isFailure) {
            return Result.failure(resolved.exceptionOrNull() ?: IllegalStateException("无法检查插件更新"))
        }
        val info = resolved.getOrThrow()
        if (info.alreadyLatest || info.latestVersion.isNullOrBlank()) return Result.success(info)
        val latest = info.latestVersion
        val requestId = UUID.randomUUID().toString()
        fun buildUpdateArgs(approvedBuilds: List<String> = emptyList()): JsonObject = buildJsonObject {
            put("name", name)
            put("version", latest)
            put("options", buildJsonObject {
                put("requestId", requestId)
                if (isHttpRegistryUrl(info.registry)) put("registry", info.registry)
                if (approvedBuilds.isNotEmpty()) {
                    put("approvedBuilds", buildJsonArray { approvedBuilds.forEach { add(JsonPrimitive(it)) } })
                }
            })
        }
        fun changeResultOf(res: JsonObject): JsonObject = (res["result"] as? JsonObject) ?: res

        val first = runCatching {
            rpc.call(
                endpoint = "pluginManager/updateBundle",
                args = buildUpdateArgs(),
                timeoutMs = timeoutMs,
                retryOnTransportError = false,
            )
        }
        if (first.isFailure) {
            val err = first.exceptionOrNull()!!
            return Result.failure(IllegalStateException(
                if (isMethodUnavailableError(err)) "当前网关不支持在线更新插件，请升级 DSH 或删除后重新安装"
                else "更新插件失败：${err.message.orEmpty()}",
            ))
        }
        var resObj = first.getOrThrow()
        var change = changeResultOf(resObj)
        if (change.str("application") == "failed") {
            val pendingBuilds = (change["pendingBuilds"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                .orEmpty()
            if (pendingBuilds.isNotEmpty()) {
                val retry = runCatching {
                    rpc.call(
                        endpoint = "pluginManager/updateBundle",
                        args = buildUpdateArgs(approvedBuilds = pendingBuilds),
                        timeoutMs = timeoutMs,
                        retryOnTransportError = false,
                    )
                }
                if (retry.isSuccess) {
                    resObj = retry.getOrThrow()
                    change = changeResultOf(resObj)
                }
            }
        }
        val failMsg = extractChangeResultFailure(change, "更新插件 $name 到 v$latest 失败")
        return if (failMsg != null) Result.failure(IllegalStateException(failMsg))
        else Result.success(info)
    }

    /** 删除（卸载）已安装的插件包（对齐 DSH `pluginManager/removeBundle`）。 */
    suspend fun uninstallUserPlugin(pluginId: String): Result<Unit> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        val args = buildJsonObject { put("name", pluginId) }
        val r = runCatching { rpc.call("pluginManager/removeBundle", args, timeoutMs = 60_000) }
        if (r.isSuccess) {
            val resObj = r.getOrThrow()
            val failMsg = extractChangeResultFailure(resObj, "删除插件失败")
            return if (failMsg != null) Result.failure(IllegalStateException(failMsg))
            else Result.success(Unit)
        }
        val err = r.exceptionOrNull()!!
        if (!isMethodUnavailableError(err)) {
            return Result.failure(err)
        }
        if (tunnel != null) {
            return tunnel.uninstallUserPlugin(pluginId)
        }
        return Result.failure(
            IllegalStateException("当前直连网关不支持远程删除插件，请使用 SSH 连接或在宿主机卸载 (${err.message.orEmpty()})"),
        )
    }

    /**
     * 读取插件详细介绍文档（对齐 DSH `pluginManager/readBundleDetail`）：
     * - `name`：包名（如 `@deepseek-ai/dsh-experimental-auto-review` 或第三方插件 id）
     * - `language`：如 `zh-CN`，DSH 服务端自动按语言前缀回退到英文 README
     * - `options.npmFileSources`：未本地展开的包按需指定 npm 文件镜像源
     */
    suspend fun fetchPluginBundleDetail(
        bundleName: String,
        fromNpm: Boolean = false,
    ): Result<PluginBundleDetail> {
        if (!::rpc.isInitialized) return Result.failure(IllegalStateException("RPC 尚未就绪"))
        val cleanName = bundleName.trim()
        if (cleanName.isBlank()) return Result.failure(IllegalArgumentException("插件名不能为空"))
        val sources = buildList {
            if (fromNpm) {
                val fastest = runCatching {
                    rpc.callRaw("pluginRegistryProbe/fastest", buildJsonObject {}, timeoutMs = 4_000)
                }.getOrNull()
                val rawFastest = (fastest as? JsonPrimitive)?.content.orEmpty()
                if (rawFastest.contains("npmmirror", ignoreCase = true) || rawFastest.contains("npm.taobao", ignoreCase = true)) {
                    add("npmmirror")
                }
            }
        }
        val lang = java.util.Locale.getDefault().toLanguageTag().ifBlank { "zh-CN" }
        val args = buildJsonObject {
            put("name", cleanName)
            put("language", lang)
            put("options", buildJsonObject {
                put("npmFileSources", buildJsonArray {
                    sources.forEach { add(JsonPrimitive(it)) }
                })
            })
        }
        return runCatching {
            val res = rpc.call("pluginManager/readBundleDetail", args, timeoutMs = 20_000)
            parseBundleDetailStatic(res)
        }
    }

    /**
     * 订阅 DSH 转发的 settings/document-updated 事件。设置页打开期间任何配置变更
     * （桌面端编辑、命令行 patch、本 App 之外写入）都会触发回调重新 describe，做到实时同步。
     */
    fun watchSettingsChanges(onChanged: () -> Unit): () -> Unit {
        // mux 还没建立（连接未就绪）时没有事件源，直接给空的 dispose，别让上层崩
        if (!::mux.isInitialized) return {}
        val job = scope.launch {
            mux.events.collect { ev ->
                if (ev.str("type") != "emit") return@collect
                when (ev.str("event")) {
                    // 配置文档变更（桌面端/命令行/其它客户端写入）
                    "settings/document-updated",
                    // 凭据与模型路由变更会改变配置项的有效值与“已配置”徽标
                    "credentials/reference-updated",
                    "credentials/record-updated",
                    "llm/adapters-updated",
                    "llm/models-updated",
                    // 插件包与插件市场变更
                    "plugin-manager/changed",
                    "plugin-market/changed",
                    // 账号登录态与预设/权限目录变更
                    "deepseek-account/session-expired",
                    "agent-preset/selected",
                    "permission-presets/catalog-changed" -> onChanged()
                }
            }
        }
        // 重连后补一次：断线窗口内的事件不会重放，重连即视为可能变过
        val reconnectJob = scope.launch {
            mux.onReconnected.collect { onChanged() }
        }
        return {
            job.cancel()
            reconnectJob.cancel()
        }
    }

    /**
     * `session/create`。
     *
     * @param reuseId 客户端先落号的空白会话 id。Host 的 claim 语义：这个 id 仍然是空白会话
     *   （没有 turn/start）就复用，否则照常 mint 一个新会话；即“重复请求幂等”，不会每次重试都多一个死会话。
     */
    private suspend fun createSession(
        cwd: String? = null,
        workspaceId: String? = null,
        agentPreset: String? = null,
        reuseId: String = "",
    ): String {
        val args = buildJsonObject { put("request", sessionCreateRequest(cwd, workspaceId, agentPreset, reuseId)) }
        val v = rpc.call("session/create", args)
        return v.str("sessionId") ?: ""
    }

    /** 与 Host mint 的会话 id 同形（`session-<uuid>`），便于日志与列表核对。 */
    private fun mintBlankSessionId(): String = "session-${UUID.randomUUID()}"

    /**
     * 取「本次新建会话要带回去的空白会话 id」。
     *
     * Host 的 `session/create` 只在命名会话**仍空白、且属于请求目录**时复用；命名会话属于
     * 另一个目录会直接报 `session/conflict`（不是 mint 新的）。所以这里必须让号与目录成对：
     * - 目录一致（都为未指定也算一致）→ 复用同一个号，避免连点/重试留孤儿；
     * - 目录变了（换工作区新建）→ 丢弃旧号、换新号，绝不复用别的目录里的空白会话。
     */
    private fun resolveBlankReuseId(cwd: String?): String {
        val want = cwd.orEmpty()
        val existing = pendingBlankSessionId
        if (existing.isNotBlank() && pendingBlankSessionCwd == want) return existing
        return mintBlankSessionId().also {
            pendingBlankSessionId = it
            pendingBlankSessionCwd = want
        }
    }

    /** 作废当前空白会话号（用掉 / 目录不匹配 / Host 报冲突时调用）。 */
    private fun forgetPendingBlankSession() {
        pendingBlankSessionId = ""
        pendingBlankSessionCwd = ""
    }

    private val historyBuffer = mutableListOf<ChatItem>()

    // ------------------------------------------------------------- 发送/控制

    /** 一张待发送的图片（base64 内联，DSH 的 image content block）。 */
    data class OutImage(val mediaType: String, val name: String?, val bytes: ByteArray)

    /** 一个已暂存上传的文件回执（`fileUploads/upload` → `{ type: "file", receiptId }`）。 */
    data class OutFile(val receiptId: String, val name: String, val bytes: Long)

    /**
     * 斜杠指令执行端点的可用性开关。
     *
     * DSH 0.2.x 把指令执行拆进独立 `commands` 插件：目录是 `commands/list`，
     * 执行是 `commands/execute`（扁平参数 `{agentId, line, submittedAttachments}`）。
     * 更老的内核只有 `session/command`（`{request:{sessionId, line, attachments}}`），
     * 打过去会得到 `HTTP 404 … not found`（Typert 未注册端点），正是“指令失败：HTTP404 from /api/session/command”。
     * 这里按实测可用性自适应，并在目录能拉通时直接锁定新端点。
     */
    @Volatile private var useCommandsExecute: Boolean = true

    /** 拉取服务端斜杠命令目录（`commands/list`）。 */
    suspend fun fetchSlashCommands(): List<SlashCommandOption> {
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) return emptyList()
        return runCatching {
            val raw = rpc.callRaw("commands/list", buildJsonObject { put("agentId", sid) }, timeoutMs = 10_000)
            // 能列出目录 ⇒ 同一插件的执行端点也在这个内核里。
            if (raw is JsonArray) useCommandsExecute = true
            val arr = raw as? JsonArray ?: return emptyList()
            val list = arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o.str("name") ?: return@mapNotNull null
                val desc = o.str("description") ?: ""
                val defId = o.str("definitionId")
                val inputObj = o["input"] as? JsonObject
                val hint = inputObj?.str("hint")
                val supportsAtt = (inputObj?.get("attachments") as? JsonPrimitive)?.booleanOrNull == true
                SlashCommandOption(
                    name = name,
                    description = desc,
                    definitionId = defId,
                    inputHint = hint,
                    supportsAttachments = supportsAtt,
                )
            }
            _commandsFlow.value = list
            list
        }.getOrDefault(emptyList())
    }

    /**
     * 用户可调用的 Skill（`skills/list`）。
     *
     * 官方 Web 的 `/` 浮层是**两个来源**合并的：`commands`（order=1）与 `skill`（order=2）。
     * Skill 的选中语义也不同：它不执行指令，而是把 `/名称 ` 填进输入框，发送时作为普通用户消息
     * （服务端 userText 规则把 `/名称` 识别为 skill 引用并注入正文），所以 skills 必须单独列出来、
     * 且发送时必须走 `session/prompt` 而不是 `commands/execute`。
     */
    data class SkillOption(
        val name: String,
        val description: String,
        val whenToUse: String? = null,
        val modelInvocable: Boolean = true,
        val path: String? = null,
    )

    private val _skillsFlow = MutableStateFlow<List<SkillOption>>(emptyList())
    val skillsFlow: StateFlow<List<SkillOption>> = _skillsFlow

    /** 目录最近一次成功刷新的时间；浮层每次打开按节流额度刷新，保证新装的 skill / 插件命令立刻可见。 */
    @Volatile private var catalogFetchedAt: Long = 0L

    /** 拉取用户可调用 Skill 目录（`skills/list` → `{ skills: [...] }`）。 */
    suspend fun fetchSkills(): List<SkillOption> {
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) return emptyList()
        return runCatching {
            val v = rpc.call(
                "skills/list",
                buildJsonObject { put("request", buildJsonObject { put("sessionId", sid) }) },
                timeoutMs = 10_000,
            )
            val arr = v["skills"] as? JsonArray ?: return emptyList()
            val list = arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val name = o.str("name") ?: return@mapNotNull null
                SkillOption(
                    name = name,
                    description = o.str("description") ?: "",
                    whenToUse = o.str("whenToUse"),
                    modelInvocable = (o["modelInvocable"] as? JsonPrimitive)?.booleanOrNull != false,
                    path = o.str("path"),
                )
            }
            _skillsFlow.value = list
            list
        }.getOrDefault(emptyList())
    }

    /**
     * 刷新 `/` 浮层目录（命令 + skills），带 1.2s 节流；`force` 用于显式刷新（如执行了 `/skills import`）。
     * 浮层每次打开都会调用它，所以新装 skill、新启用插件命令无需重连即可出现在列表里。
     */
    suspend fun refreshSlashCatalog(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - catalogFetchedAt < 1_200L) return
        catalogFetchedAt = now
        runCatching { fetchSlashCommands() }
        runCatching { fetchSkills() }
    }

    /** 让下一次 [refreshSlashCatalog] 一定重新拉取（`commands/change`、插件/预设变更后调用）。 */
    fun invalidateSlashCatalog() {
        catalogFetchedAt = 0L
    }

    /** 命令名集合（供输入分派判断“这是真指令还是应当按普通消息发送”）。 */
    fun commandNames(): Set<String> = _commandsFlow.value.mapTo(HashSet()) { it.name }

    /** Skill 名集合（`/名称` 属于 skill 引用时按普通消息发送）。 */
    fun skillNames(): Set<String> = _skillsFlow.value.mapTo(HashSet()) { it.name }

    /** 是否是「网关没注册这个 Typert 端点」的版本差异错误（404 / not found）；只有这种才切换端点。 */
    private fun isEndpointMissing(t: Throwable): Boolean =
        CommandRpc.isEndpointMissing(
            httpStatus = CommandRpc.parseHttpStatus(t.message),
            errorCode = (t as? DshRpc.RpcError)?.code,
            message = t.message,
        )

    /**
     * 执行一条斜杠指令行（含 `/permission` 等内置指令），返回 Host 的 `value` 负载。
     * 端点缺失时在 `commands/execute` ↔ `session/command` 之间自适应切换并重试一次。
     */
    private suspend fun callCommandEndpoint(sid: String, line: String, files: List<OutFile>): JsonObject {
        val receipts = files.map { it.receiptId }
        suspend fun invoke(useNew: Boolean): JsonObject =
            if (useNew) {
                rpc.call(CommandRpc.ENDPOINT_NEW, CommandRpc.newArgs(sid, line, receipts), timeoutMs = 45_000)
            } else {
                rpc.call(CommandRpc.ENDPOINT_OLD, CommandRpc.legacyArgs(sid, line, receipts), timeoutMs = 45_000)
            }
        val first = useCommandsExecute
        return try {
            invoke(first).also { useCommandsExecute = first }
        } catch (t: Throwable) {
            if (!isEndpointMissing(t)) throw t
            try {
                invoke(!first).also { useCommandsExecute = !first }
            } catch (legacy: Throwable) {
                // 两个端点都没注册：网关太旧或 commands 插件没启用，给出可执行的结论而不是裸 404。
                if (isEndpointMissing(legacy)) {
                    throw IllegalStateException(
                        "网关不支持斜杠指令：${CommandRpc.ENDPOINT_NEW} 与 ${CommandRpc.ENDPOINT_OLD} 都不存在（DSH 版本过旧或 commands 插件未启用）"
                    )
                }
                throw legacy
            }
        }
    }

    /** 上传任意文件到服务端暂存区并返回回执（`fileUploads/upload`）。 */
    suspend fun uploadFile(name: String, bytes: ByteArray): Result<OutFile> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionId.isBlank()) {
                val opened = openSession(null, clearOptimistic = false)
                if (!opened || sessionId.isBlank()) {
                    throw IllegalStateException("未打开会话，无法上传文件")
                }
            }
            if (!::rpc.isInitialized) throw IllegalStateException("RPC 通道尚未初始化")
            val b64 = java.util.Base64.getEncoder().encodeToString(bytes)
            val v = rpc.call("fileUploads/upload", buildJsonObject {
                put("agentId", sessionId)
                put("request", buildJsonObject {
                    put("data", b64)
                    if (name.isNotBlank()) put("name", name)
                })
            }, timeoutMs = 60_000)
            val receiptId = v.str("receiptId")
                ?: throw IllegalStateException("服务端未返回上传回执")
            val fileObj = v["file"] as? JsonObject
            OutFile(
                receiptId = receiptId,
                name = fileObj?.str("name") ?: name,
                bytes = fileObj?.long("bytes") ?: bytes.size.toLong(),
            )
        }
    }

    // ------------------------------------------------------------- 会话管理 RPC
    // 端点签名与线参数逐条对齐 DSH 0.2.2-rc.2 的 typert.host.js spec：
    //   session/rename · session/fork · session/openWorkspacePath ·
    //   session/workspacePathApplications · session/canOpenWorkspacePath ·
    //   workspace/pinSession · workspace/unpinSession ·
    //   workspace/archiveSession · workspace/unarchiveSession · workspace/follow
    // 另加 dsh-host-open-in-app 的 webServer 路由 /open-in-app/apps|open。

    private fun sessionRequest(
        sid: String,
        extra: (JsonObjectBuilder.() -> Unit)? = null,
    ) = buildJsonObject {
        put("request", buildJsonObject {
            put("sessionId", sid)
            if (extra != null) extra()
        })
    }

    private fun JsonObject?.stringArray(key: String): List<String> =
        (this?.get(key) as? JsonArray)?.mapNotNull {
            runCatching { it.jsonPrimitive.content }.getOrNull()
        } ?: emptyList()

    private fun applyPinned(v: JsonObject) {
        hostWorkspaceState = hostWorkspaceState.copy(pinnedIds = v.stringArray("pinnedSessionIds"))
        publishWorkspaceState()
    }

    private fun applyArchived(v: JsonObject) {
        hostWorkspaceState = hostWorkspaceState.copy(archivedIds = v.stringArray("archivedSessionIds").toSet())
        publishWorkspaceState()
    }

    /** 订阅 workspace/follow：baseline/replace + archived/pinned 增量，置顶与归档完全以 Host 为准。 */
    private fun watchWorkspaceState() {
        if (workspaceWatching.getAndSet(true)) return
        scope.launch {
            var generation = 0
            launch {
                mux.onReconnected.collect { generation++ }
            }
            while (!sessionClosed) {
                if (!::mux.isInitialized || !_generationReady()) {
                    kotlinx.coroutines.delay(400)
                    continue
                }
                val seen = generation
                val (flow, end) = mux.open("workspace/follow", JsonObject(emptyMap()))
                val job = launch { flow.collect { frame -> applyWorkspaceFrame(frame) } }
                // 流结束、Host 报错、代际切换或断线后都重新订阅（对齐 session/follow 的 resync）
                while (!sessionClosed && job.isActive && !end.isCompleted
                    && generation == seen && _generationReady()) {
                    kotlinx.coroutines.delay(400)
                }
                job.cancel()
                kotlinx.coroutines.delay(300)
            }
        }
    }

    private fun parseWorkspaceFolder(o: JsonObject): WorkspaceFolder? {
        val id = o.str("workspaceId") ?: o.str("id") ?: return null
        val path = o.str("path") ?: ""
        val title = o.str("title") ?: path.substringAfterLast('/').ifBlank { path }
        val sids = o.stringArray("sessionIds")
        return WorkspaceFolder(workspaceId = id, title = title, path = path, sessionIds = sids)
    }

    private fun applyWorkspaceFrame(frame: JsonObject) {
        when (frame.str("type")) {
            "baseline", "replace" -> {
                val v = frame["value"] as? JsonObject ?: return
                val wsList = (v["items"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::parseWorkspaceFolder) }
                    ?: hostWorkspaceState.workspaces
                hostWorkspaceState = WorkspaceState(
                    workspaces = wsList,
                    archivedIds = v.stringArray("archivedSessionIds").toSet(),
                    pinnedIds = v.stringArray("pinnedSessionIds"),
                )
                workspaceBaselineReceived.complete(Unit)
                publishWorkspaceState()
                _catalogDirty.tryEmit(Unit)
            }
            "upsert" -> {
                val wsObj = frame["workspace"] as? JsonObject ?: return
                val folder = parseWorkspaceFolder(wsObj) ?: return
                val cur = hostWorkspaceState.workspaces.toMutableList()
                val idx = cur.indexOfFirst { it.workspaceId == folder.workspaceId }
                if (idx >= 0) cur[idx] = folder else cur.add(0, folder)
                hostWorkspaceState = hostWorkspaceState.copy(workspaces = cur)
                publishWorkspaceState()
                _catalogDirty.tryEmit(Unit)
            }
            "remove" -> {
                val wid = frame.str("workspaceId") ?: return
                hostWorkspaceState = hostWorkspaceState.copy(
                    workspaces = hostWorkspaceState.workspaces.filterNot { it.workspaceId == wid },
                )
                publishWorkspaceState()
                _catalogDirty.tryEmit(Unit)
            }
            "order" -> {
                val orderIds = frame.stringArray("workspaceIds")
                if (orderIds.isNotEmpty()) {
                    val byId = hostWorkspaceState.workspaces.associateBy { it.workspaceId }
                    val ordered = orderIds.mapNotNull { byId[it] } +
                        hostWorkspaceState.workspaces.filter { it.workspaceId !in orderIds }
                    hostWorkspaceState = hostWorkspaceState.copy(workspaces = ordered)
                    publishWorkspaceState()
                    _catalogDirty.tryEmit(Unit)
                }
            }
            "archived" -> applyArchived(frame)
            "pinned" -> applyPinned(frame)
        }
    }

    private fun parseActivity(details: JsonObject): List<SessionActivity> =
        (details["activity"] as? JsonArray)?.mapNotNull { raw ->
            val e = raw as? JsonObject ?: return@mapNotNull null
            SessionActivity(
                kind = e.str("kind") ?: "other",
                items = (e["items"] as? JsonArray)?.mapNotNull { i ->
                    val o = i as? JsonObject ?: return@mapNotNull null
                    o.str("label") ?: o.str("id") ?: ""
                }.orEmpty().filter { it.isNotBlank() },
            )
        } ?: emptyList()

    private fun activityText(list: List<SessionActivity>): String = buildString {
        for (a in list) {
            val n = a.items.size
            val names = a.items.joinToString("、")
            val line = when (a.kind) {
                "turn" -> "进行中的回合"
                "subagent" -> "$n 个运行中的子智能体${if (names.isBlank()) "" else "：$names"}"
                "job" -> "$n 个后台任务${if (names.isBlank()) "" else "：$names"}"
                "schedule" -> "$n 条定时提醒${if (names.isBlank()) "" else "：$names"}"
                else -> "$n 项其他工作（${a.kind}）"
            }
            if (isNotEmpty()) append('\n')
            append("• ").append(line)
        }
    }.ifBlank { "会话仍有正在进行的工作" }

    private inline fun rpcAction(block: () -> ActionResult): ActionResult = try {
        block()
    } catch (e: DshRpc.RpcError) {
        rpcFailure(e)
    } catch (e: Exception) {
        rpcFailure(e)
    }

    /** 统一的 RPC 失败映射：`workspace/session-active` 转成「询问是否停止并归档」，其余为可读错误。 */
    private fun rpcFailure(e: Throwable): ActionResult = when (e) {
        is DshRpc.RpcError -> if (e.code == "workspace/session-active") {
            val list = parseActivity(e.details)
            ActionResult.Active(ActiveArchive(
                sessionId = e.details.str("sessionId") ?: "",
                title = "",
                activity = list,
                text = activityText(list),
            ))
        } else {
            ActionResult.Fail(e.code, e.detail)
        }
        else -> ActionResult.Fail("client/error", e.message ?: e.javaClass.simpleName)
    }

    /**
     * 重命名会话（本地先行）：标题立刻生效并参与列表排序/搜索，Host 列表确认后自动释放意图；
     * 失败回滚到 Host 旧标题并给出可读错误。
     */
    suspend fun renameSession(sid: String, title: String): ActionResult {
        val clean = title.trim()
        if (clean.isEmpty()) return ActionResult.Fail("client/invalid", "标题不能为空")
        val seq = titleIntent.put(sid, clean)
        publishSessions()
        return try {
            rpc.call("session/rename", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid); put("title", clean) })
            })
            catalogDirtyTrigger()
            ActionResult.Ok()
        } catch (e: Throwable) {
            titleIntent.clear(sid, seq)
            publishSessions()
            rpcFailure(e)
        }
    }

    /** 置顶/取消置顶（本地先行）：列表分组与顺序立刻变化，失败回滚。 */
    suspend fun pinSession(sid: String, pin: Boolean): ActionResult {
        val seq = pinIntent.put(sid, pin)
        publishWorkspaceState()
        return try {
            val v = rpc.call(
                if (pin) "workspace/pinSession" else "workspace/unpinSession",
                sessionRequest(sid),
            )
            pinIntent.clear(sid, seq)
            applyPinned(v)
            ActionResult.Ok()
        } catch (e: Throwable) {
            pinIntent.clear(sid, seq)
            publishWorkspaceState()
            rpcFailure(e)
        }
    }

    /**
     * 归档（本地先行）：会话立刻移入「已归档」，Host 拒绝（还有工作在跑）时回滚，
     * 由 UI 弹出活动清单再确认「停止并归档」。
     */
    suspend fun archiveSession(sid: String, stopActivity: Boolean = false): ActionResult {
        if (sid == pendingBlankSessionId) forgetPendingBlankSession()
        val seq = archiveIntent.put(sid, true)
        publishWorkspaceState()
        return try {
            val v = rpc.call("workspace/archiveSession", sessionRequest(sid) {
                if (stopActivity) put("stopActivity", true)
            })
            archiveIntent.clear(sid, seq)
            applyArchived(v)
            catalogDirtyTrigger()
            ActionResult.Ok()
        } catch (e: Throwable) {
            archiveIntent.clear(sid, seq)
            publishWorkspaceState()
            rpcFailure(e)
        }
    }

    /** 撤销归档（本地先行）：会话立刻回到原分组，失败回滚。 */
    suspend fun unarchiveSession(sid: String): ActionResult {
        val seq = archiveIntent.put(sid, false)
        publishWorkspaceState()
        return try {
            val v = rpc.call("workspace/unarchiveSession", sessionRequest(sid))
            archiveIntent.clear(sid, seq)
            applyArchived(v)
            catalogDirtyTrigger()
            ActionResult.Ok()
        } catch (e: Throwable) {
            archiveIntent.clear(sid, seq)
            publishWorkspaceState()
            rpcFailure(e)
        }
    }

    /** 宿主机目录树项（`directoryPicker/list` 或桌面版降级浏览）。 */
    data class HostDirectoryCrumb(val name: String, val path: String, val hidden: Boolean = false)
    data class HostDirectoryEntry(val name: String, val path: String, val hidden: Boolean = false)
    data class HostDirectoryListing(
        val path: String,
        val home: String,
        val crumbs: List<HostDirectoryCrumb>,
        val entries: List<HostDirectoryEntry>,
        val truncated: Boolean = false,
    )

    /** 桌面版 DSH（`native` picker）不支持 `directoryPicker/list` 时记为 true，后续直接走降级通道。 */
    @Volatile
    private var directoryPickerBrowseUnavailable = false

    private fun isDirectoryPickerBrowseUnavailable(e: Throwable): Boolean {
        if (e is DshRpc.RpcError && e.code == "directory-picker/unavailable") return true
        val msg = e.message.orEmpty()
        return msg.contains("directory-picker/unavailable", ignoreCase = true) ||
            msg.contains("needs the browse capability", ignoreCase = true)
    }

    private fun shSingleQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun psSingleQuote(s: String): String = "'" + s.replace("'", "''") + "'"

    private fun buildHostDirectoryCrumbs(path: String): List<HostDirectoryCrumb> {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return emptyList()
        // Windows 盘符路径（例如 C:\Users\foo）
        if (trimmed.length >= 2 && trimmed[1] == ':' && trimmed[0].isLetter()) {
            val normalized = trimmed.replace('/', '\\').trimEnd('\\')
            val driveRoot = "${normalized.substring(0, 2)}\\"
            val rest = normalized.substring(2).trimStart('\\')
            val out = mutableListOf(HostDirectoryCrumb(name = driveRoot, path = driveRoot))
            if (rest.isNotEmpty()) {
                var acc = normalized.substring(0, 2)
                for (seg in rest.split('\\').filter { it.isNotEmpty() }) {
                    acc = "$acc\\$seg"
                    out.add(HostDirectoryCrumb(name = seg, path = acc, hidden = seg.startsWith(".")))
                }
            }
            return out
        }
        // POSIX 路径（macOS / Linux）
        val normalized = if (trimmed == "/") "/" else trimmed.trimEnd('/')
        val out = mutableListOf(HostDirectoryCrumb(name = "/", path = "/"))
        if (normalized == "/") return out
        var acc = ""
        for (seg in normalized.trimStart('/').split('/').filter { it.isNotEmpty() }) {
            acc = "$acc/$seg"
            out.add(HostDirectoryCrumb(name = seg, path = acc, hidden = seg.startsWith(".")))
        }
        return out
    }

    private fun parseTaggedHostListing(decoded: String, fallbackPath: String?): HostDirectoryListing {
        var resolvedPath = fallbackPath.orEmpty()
        var home = ""
        val names = mutableListOf<String>()
        for (rawLine in decoded.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            if (line.startsWith("ERR\t")) {
                throw IllegalStateException(line.removePrefix("ERR\t").ifBlank { "无法读取该目录" })
            } else if (line.startsWith("P\t")) {
                resolvedPath = line.removePrefix("P\t")
            } else if (line.startsWith("H\t")) {
                home = line.removePrefix("H\t")
            } else if (line.startsWith("D\t")) {
                val n = line.removePrefix("D\t")
                if (n.isNotEmpty() && n != "." && n != "..") names.add(n)
            }
        }
        if (resolvedPath.isBlank()) {
            throw IllegalStateException("宿主机目录解析为空")
        }
        val isWin = resolvedPath.length >= 2 && resolvedPath[1] == ':' && resolvedPath[0].isLetter()
        val sep = if (isWin) "\\" else "/"
        val base = if (isWin) resolvedPath.trimEnd('\\', '/') else if (resolvedPath == "/") "" else resolvedPath.trimEnd('/')
        val sorted = names.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
        val cap = 500
        val truncated = sorted.size > cap
        val entries = sorted.take(cap).map { name ->
            val fullPath = if (base.isEmpty()) "/$name" else "$base$sep$name"
            HostDirectoryEntry(name = name, path = fullPath, hidden = name.startsWith("."))
        }
        return HostDirectoryListing(
            path = resolvedPath,
            home = home.ifBlank { hostHome },
            crumbs = buildHostDirectoryCrumbs(resolvedPath),
            entries = entries,
            truncated = truncated,
        )
    }

    private fun buildPosixListScript(path: String?, withSentinels: Boolean = false): String {
        val targetArg = if (path.isNullOrBlank()) "''" else shSingleQuote(path)
        // 纯 POSIX sh（零 python/node 外部依赖，不触发 macOS Xcode CLT 弹窗），兼容 zsh/bash/fish/sh
        val core = "t=\$1; [ -z \"\$t\" ] && t=\"\$HOME\"; " +
            "if ! cd \"\$t\" 2>/dev/null; then printf \"ERR\\t无法访问目录: %s\\n\" \"\$t\"; else " +
            "p=\$(pwd -P 2>/dev/null || pwd); printf \"P\\t%s\\nH\\t%s\\n\" \"\$p\" \"\$HOME\"; " +
            "for d in .* *; do [ \"\$d\" = \".\" ] || [ \"\$d\" = \"..\" ] && continue; " +
            "[ -d \"\$d\" ] && printf \"D\\t%s\\n\" \"\$d\"; done; fi | base64 | tr -d \"\\r\\n\""
        return if (withSentinels) {
            "sh -c 'b=\$($core); printf \"%s%s%s%s%s\\n\" \"__DSH_DIR_\" \"B__\" \"\$b\" \"__DSH_DIR_\" \"E__\"' _ $targetArg"
        } else {
            "sh -c '$core' _ $targetArg"
        }
    }

    private fun buildWindowsListCommand(path: String?): String {
        val targetExpr = if (path.isNullOrBlank()) "\$env:USERPROFILE" else psSingleQuote(path)
        val ps = "\$t=$targetExpr; if(-not (Test-Path -LiteralPath \$t -PathType Container)){ \$o=\"ERR`t无法访问目录: \$t\" } else { " +
            "\$p=(Resolve-Path -LiteralPath \$t).Path; \$lines=@(\"P`t\$p\",\"H`t\$env:USERPROFILE\"); " +
            "Get-ChildItem -LiteralPath \$p -Directory -Force -ErrorAction SilentlyContinue | ForEach-Object { \$lines+=\"D`t\"+\$_.Name }; " +
            "\$o=\$lines -join \"`n\" }; " +
            "\$b=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(\$o)); " +
            "Write-Output (\"__DSH_DIR_\"+\"B__\"+\$b+\"__DSH_DIR_\"+\"E__\")"
        val encoded = android.util.Base64.encodeToString(ps.toByteArray(Charsets.UTF_16LE), android.util.Base64.NO_WRAP)
        return "powershell -NoProfile -NonInteractive -EncodedCommand $encoded"
    }

    private fun buildPosixMkdirScript(parentPath: String, name: String, withSentinels: Boolean = false): String {
        val cleanName = name.trim().trimStart('/').trimEnd('/')
        val full = if (parentPath == "/") "/$cleanName" else "${parentPath.trimEnd('/')}/$cleanName"
        val core = "if mkdir -p -- \"\$1\" 2>/dev/null; then printf \"OK\\t%s\\n\" \"\$1\"; " +
            "else printf \"ERR\\t创建目录失败: %s\\n\" \"\$1\"; fi | base64 | tr -d \"\\r\\n\""
        return if (withSentinels) {
            "sh -c 'b=\$($core); printf \"%s%s%s%s%s\\n\" \"__DSH_DIR_\" \"B__\" \"\$b\" \"__DSH_DIR_\" \"E__\"' _ ${shSingleQuote(full)}"
        } else {
            "sh -c '$core' _ ${shSingleQuote(full)}"
        }
    }

    private fun buildWindowsMkdirCommand(parentPath: String, name: String): String {
        val cleanName = name.trim().trimStart('\\', '/').trimEnd('\\', '/')
        val full = "${parentPath.trimEnd('\\', '/')}\\$cleanName"
        val ps = "try { New-Item -ItemType Directory -Force -Path ${psSingleQuote(full)} | Out-Null; \$o=\"OK`t\"+${psSingleQuote(full)} } " +
            "catch { \$o=\"ERR`t\"+\$_.Exception.Message }; " +
            "\$b=[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(\$o)); " +
            "Write-Output (\"__DSH_DIR_\"+\"B__\"+\$b+\"__DSH_DIR_\"+\"E__\")"
        val encoded = android.util.Base64.encodeToString(ps.toByteArray(Charsets.UTF_16LE), android.util.Base64.NO_WRAP)
        return "powershell -NoProfile -NonInteractive -EncodedCommand $encoded"
    }

    private fun decodeBase64Utf8(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9+/=]"), "")
        if (cleaned.isEmpty()) throw IllegalStateException("宿主机返回空数据")
        val bytes = android.util.Base64.decode(cleaned, android.util.Base64.DEFAULT)
        return String(bytes, Charsets.UTF_8)
    }

    /**
     * 通过 DSH 内置 `terminal/create` + `terminal/attach` + `terminal/close` 在桌面版宿主机静默执行单次目录命令。
     * 命令内部将起止哨兵拆段打印，确保 PTY 输入回显中绝不出现完整哨兵，100% 精准提取结果并立即关闭临时终端。
     */
    private suspend fun runDesktopTerminalProbe(
        posixScript: String,
        windowsCommand: String,
        timeoutMs: Long = 15_000,
    ): String {
        if (!::rpc.isInitialized || !::mux.isInitialized) {
            throw IllegalStateException("网关连接尚未就绪")
        }
        val targetSid = sessionId.takeIf { it.isNotBlank() }
            ?: sessionsFlow.value.firstOrNull()?.sessionId
            ?: throw IllegalStateException("桌面版 DSH 暂不支持目录浏览且当前无可用会话，请先打开或新建一个会话")
        val termId = "dsh-dir-${UUID.randomUUID().toString().take(8)}"
        val created = rpc.call(
            "terminal/create",
            buildJsonObject {
                put("agentId", targetSid)
                put("request", buildJsonObject {
                    put("id", termId)
                    put("cols", 240)
                    put("rows", 24)
                })
            },
            timeoutMs = 12_000,
        )
        val shellName = ((created["shell"] as? JsonObject)?.str("name") ?: "").lowercase()
        val termCwd = created.str("cwd").orEmpty()
        val isWindows = shellName.contains("cmd") || shellName.contains("powershell") || shellName.contains("pwsh") ||
            (termCwd.length >= 2 && termCwd[1] == ':' && termCwd[0].isLetter())

        val handle = mux.openStream(
            "terminal/attach",
            buildJsonObject {
                put("agentId", targetSid)
                put("id", termId)
            },
        )
        val resultDeferred = kotlinx.coroutines.CompletableDeferred<String>()
        val beginMarker = "__DSH_DIR_B__"
        val endMarker = "__DSH_DIR_E__"
        val collectorJob = scope.launch {
            val buf = StringBuilder()
            var commandSent = false
            try {
                handle.flow.collect { frame ->
                    val type = frame.str("type")
                    if (type == "snapshot" && !commandSent) {
                        commandSent = true
                        val cmdLine = if (isWindows) {
                            "$windowsCommand\r"
                        } else {
                            "$posixScript\r"
                        }
                        mux.sendItem(
                            handle.streamId,
                            buildJsonObject {
                                put("type", "write")
                                put("sequence", 1)
                                put("data", cmdLine)
                            },
                        )
                    } else if (type == "output") {
                        val data = frame.str("data").orEmpty()
                        if (data.isNotEmpty()) {
                            buf.append(data)
                            val s = buf.toString()
                            val bIdx = s.indexOf(beginMarker)
                            if (bIdx >= 0) {
                                val eIdx = s.indexOf(endMarker, bIdx + beginMarker.length)
                                if (eIdx > bIdx) {
                                    val payload = s.substring(bIdx + beginMarker.length, eIdx)
                                    resultDeferred.complete(payload)
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!resultDeferred.isCompleted) resultDeferred.completeExceptionally(t)
            }
        }
        return try {
            val rawB64 = kotlinx.coroutines.withTimeout(timeoutMs) {
                resultDeferred.await()
            }
            decodeBase64Utf8(rawB64)
        } finally {
            collectorJob.cancel()
            runCatching { mux.cancelStream(handle.streamId) }
            runCatching {
                rpc.call(
                    "terminal/close",
                    buildJsonObject {
                        put("agentId", targetSid)
                        put("id", termId)
                    },
                    timeoutMs = 5_000,
                    retryOnTransportError = false,
                )
            }
        }
    }

    /** 列出宿主机文件系统目录：优先 `directoryPicker/list`，桌面版（`native` picker）自动降级到 SSH 或 DSH 内置终端。 */
    suspend fun listHostDirectories(path: String? = null): Result<HostDirectoryListing> = withContext(Dispatchers.IO) {
        runCatching {
            if (!::rpc.isInitialized) throw IllegalStateException("网关连接尚未就绪")
            if (!directoryPickerBrowseUnavailable) {
                val args = buildJsonObject {
                    path?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                }
                val nativeRes = runCatching { rpc.call("directoryPicker/list", args, timeoutMs = 15_000) }
                if (nativeRes.isSuccess) {
                    val v = nativeRes.getOrThrow()
                    val crumbs = (v["crumbs"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val o = el as? JsonObject ?: return@mapNotNull null
                        val p = o.str("path") ?: return@mapNotNull null
                        HostDirectoryCrumb(
                            name = o.str("name") ?: p,
                            path = p,
                            hidden = o.str("hidden") == "true",
                        )
                    }
                    val entries = (v["entries"] as? JsonArray).orEmpty().mapNotNull { el ->
                        val o = el as? JsonObject ?: return@mapNotNull null
                        val p = o.str("path") ?: return@mapNotNull null
                        HostDirectoryEntry(
                            name = o.str("name") ?: p.substringAfterLast('/'),
                            path = p,
                            hidden = o.str("hidden") == "true",
                        )
                    }
                    return@runCatching HostDirectoryListing(
                        path = v.str("path") ?: path.orEmpty(),
                        home = v.str("home").orEmpty(),
                        crumbs = crumbs,
                        entries = entries,
                        truncated = v.str("truncated") == "true",
                    )
                }
                val err = nativeRes.exceptionOrNull()!!
                if (!isDirectoryPickerBrowseUnavailable(err)) throw err
                directoryPickerBrowseUnavailable = true
            }

            // 降级通道 1：存在 SSH 隧道时直接通过 SSH 执行零依赖 POSIX 脚本（最快、不创建终端）
            val ssh = tunnel
            if (ssh != null) {
                val sshOut = ssh.runHostScript(buildPosixListScript(path), timeoutMs = 15_000)
                if (sshOut.isSuccess) {
                    val decoded = decodeBase64Utf8(sshOut.getOrThrow())
                    return@runCatching parseTaggedHostListing(decoded, path)
                }
            }

            // 降级通道 2：纯 Gateway 直连桌面版 DSH（Mac / Windows / Linux），通过内置终端静默列出目录
            val decoded = runDesktopTerminalProbe(
                posixScript = buildPosixListScript(path, withSentinels = true),
                windowsCommand = buildWindowsListCommand(path),
                timeoutMs = 15_000,
            )
            parseTaggedHostListing(decoded, path)
        }
    }

    /** 在宿主机指定目录下新建子文件夹：优先 `directoryPicker/createDirectory`，桌面版自动降级到 SSH 或 DSH 内置终端。 */
    suspend fun createHostDirectory(parentPath: String, name: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!::rpc.isInitialized) throw IllegalStateException("网关连接尚未就绪")
            if (!directoryPickerBrowseUnavailable) {
                val nativeRes = runCatching {
                    rpc.callRaw(
                        "directoryPicker/createDirectory",
                        buildJsonObject {
                            put("path", parentPath)
                            put("name", name)
                        },
                        timeoutMs = 15_000,
                    )
                }
                if (nativeRes.isSuccess) {
                    val raw = nativeRes.getOrThrow()
                    return@runCatching runCatching { raw.jsonPrimitive.content }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "$parentPath/$name"
                }
                val err = nativeRes.exceptionOrNull()!!
                if (!isDirectoryPickerBrowseUnavailable(err)) throw err
                directoryPickerBrowseUnavailable = true
            }

            val ssh = tunnel
            val decoded = if (ssh != null) {
                val sshOut = ssh.runHostScript(buildPosixMkdirScript(parentPath, name), timeoutMs = 15_000)
                if (sshOut.isSuccess) {
                    decodeBase64Utf8(sshOut.getOrThrow())
                } else {
                    runDesktopTerminalProbe(
                        posixScript = buildPosixMkdirScript(parentPath, name, withSentinels = true),
                        windowsCommand = buildWindowsMkdirCommand(parentPath, name),
                        timeoutMs = 15_000,
                    )
                }
            } else {
                runDesktopTerminalProbe(
                    posixScript = buildPosixMkdirScript(parentPath, name, withSentinels = true),
                    windowsCommand = buildWindowsMkdirCommand(parentPath, name),
                    timeoutMs = 15_000,
                )
            }
            val line = decoded.lineSequence().firstOrNull { it.isNotBlank() }?.trimEnd('\r').orEmpty()
            if (line.startsWith("ERR\t")) {
                throw IllegalStateException(line.removePrefix("ERR\t"))
            }
            if (line.startsWith("OK\t")) {
                line.removePrefix("OK\t").ifBlank { "$parentPath/$name" }
            } else {
                "$parentPath/$name"
            }
        }
    }

    /**
     * 确保全新 DSH 宿主上存在官方「默认工作区」（`default-workspace`）。
     *
     * - 若宿主已登记至少一个工作区：优先返回 `default-workspace`（否则返回首个工作区）；
     * - 若工作区表为空：优先调用官方 `workspace/initializeDefault`，若宿主因缺少 XDG 或已标记
     *   `initialized: true` 返回空，则按官方目录约定 `<hostHome>/Documents/deepseek-harness/default-workspace`
     *   调用 `workspace/create` 幂等注册默认工作区，避免全新本机 DSH 只落入「未分组」。
     */
    suspend fun ensureDefaultWorkspace(): WorkspaceFolder? = withContext(Dispatchers.IO) {
        if (!::rpc.isInitialized) return@withContext null
        // 事件驱动等待 workspace/follow 首帧基线到达（通常 <50ms），避免固定 1.2s 空等
        if (!workspaceBaselineReceived.isCompleted && hostWorkspaceState.workspaces.isEmpty()) {
            withTimeoutOrNull(1_200L) { workspaceBaselineReceived.await() }
        }
        val existing = hostWorkspaceState.workspaces
        if (existing.isNotEmpty()) {
            return@withContext existing.firstOrNull { it.title == "default-workspace" } ?: existing.first()
        }

        // 1) 优先走 DSH 官方首次启动初始化 RPC
        val initialized = runCatching {
            val v = rpc.call("workspace/initializeDefault", JsonObject(emptyMap()))
            (v["workspace"] as? JsonObject)?.let(::parseWorkspaceFolder)
        }.getOrNull()
        if (initialized != null) {
            upsertHostWorkspace(initialized)
            return@withContext initialized
        }

        // 2) 兜底：若 workspace/initializeDefault 返回空（如 workspace.json 已被置为 initialized:true 但列表为空），
        //    按官方路径约定在宿主 home 下注册 default-workspace。
        val home = hostHome.trimEnd('/')
        if (home.isBlank()) return@withContext null
        val defaultPath = "$home/Documents/deepseek-harness/default-workspace"
        return@withContext createWorkspace(defaultPath).getOrNull()
    }

    private fun upsertHostWorkspace(folder: WorkspaceFolder) {
        val cur = hostWorkspaceState.workspaces.toMutableList()
        val idx = cur.indexOfFirst { it.workspaceId == folder.workspaceId }
        if (idx >= 0) cur[idx] = folder else cur.add(0, folder)
        hostWorkspaceState = hostWorkspaceState.copy(workspaces = cur)
        publishWorkspaceState()
        catalogDirtyTrigger()
    }

    /** 基于宿主机目录新建工作区（`workspace/create`）。 */
    suspend fun createWorkspace(path: String): Result<WorkspaceFolder?> = withContext(Dispatchers.IO) {
        runCatching {
            if (!::rpc.isInitialized) throw IllegalStateException("网关连接尚未就绪")
            val v = rpc.call("workspace/create", buildJsonObject {
                put("request", buildJsonObject { put("path", path) })
            })
            val folder = (v["workspace"] as? JsonObject)?.let(::parseWorkspaceFolder)
            if (folder != null) {
                val cur = hostWorkspaceState.workspaces.toMutableList()
                val idx = cur.indexOfFirst { it.workspaceId == folder.workspaceId }
                if (idx >= 0) cur[idx] = folder else cur.add(0, folder)
                hostWorkspaceState = hostWorkspaceState.copy(workspaces = cur)
                publishWorkspaceState()
            }
            catalogDirtyTrigger()
            folder
        }
    }

    /** 重命名工作区显示名称（本地先行：`workspace/rename`，失败精准回滚）。 */
    suspend fun renameWorkspace(workspaceId: String, title: String): ActionResult {
        val clean = title.trim()
        if (clean.isEmpty()) return ActionResult.Fail("client/invalid", "工作区名称不能为空")
        val seq = workspaceRenameIntent.put(workspaceId, clean)
        publishWorkspaceState()
        return try {
            rpc.call("workspace/rename", buildJsonObject {
                put("request", buildJsonObject {
                    put("workspaceId", workspaceId)
                    put("title", clean)
                })
            })
            workspaceRenameIntent.clear(workspaceId, seq)
            val cur = hostWorkspaceState.workspaces.map { w ->
                if (w.workspaceId == workspaceId) w.copy(title = clean) else w
            }
            hostWorkspaceState = hostWorkspaceState.copy(workspaces = cur)
            publishWorkspaceState()
            catalogDirtyTrigger()
            ActionResult.Ok()
        } catch (e: Throwable) {
            workspaceRenameIntent.clear(workspaceId, seq)
            publishWorkspaceState()
            rpcFailure(e)
        }
    }

    /** 删除工作区文件夹入口（本地先行：`workspace/delete`，仅移除分组，失败精准回滚）。 */
    suspend fun deleteWorkspace(workspaceId: String): ActionResult {
        val seq = workspaceDeleteIntent.put(workspaceId, true)
        publishWorkspaceState()
        return try {
            rpc.call("workspace/delete", buildJsonObject {
                put("request", buildJsonObject { put("workspaceId", workspaceId) })
            })
            workspaceDeleteIntent.clear(workspaceId, seq)
            hostWorkspaceState = hostWorkspaceState.copy(
                workspaces = hostWorkspaceState.workspaces.filterNot { it.workspaceId == workspaceId },
            )
            publishWorkspaceState()
            catalogDirtyTrigger()
            ActionResult.Ok()
        } catch (e: Throwable) {
            workspaceDeleteIntent.clear(workspaceId, seq)
            publishWorkspaceState()
            rpcFailure(e)
        }
    }

    /** 一键归档工作区内全部活跃会话（先批量写入本地归档意图瞬间清空，再逐条同步并只回滚未归档项）。 */
    suspend fun archiveWorkspaceSessions(sessionIds: List<String>, stopActivity: Boolean = false): ActionResult {
        val unique = sessionIds.filter { it.isNotBlank() }.distinct()
        if (unique.isEmpty()) return ActionResult.Ok()
        if (pendingBlankSessionId.isNotBlank() && pendingBlankSessionId in unique) {
            forgetPendingBlankSession()
        }
        val seqBySid = LinkedHashMap<String, Long>(unique.size)
        for (sid in unique) {
            seqBySid[sid] = archiveIntent.put(sid, true)
        }
        publishWorkspaceState()
        var archivedCount = 0
        var activeConflict: ActionResult.Active? = null
        var lastFail: ActionResult.Fail? = null
        for (sid in unique) {
            val seq = seqBySid[sid] ?: continue
            try {
                val v = rpc.call("workspace/archiveSession", sessionRequest(sid) {
                    if (stopActivity) put("stopActivity", true)
                })
                archiveIntent.clear(sid, seq)
                applyArchived(v)
                archivedCount++
            } catch (e: Throwable) {
                archiveIntent.clear(sid, seq)
                publishWorkspaceState()
                when (val r = rpcFailure(e)) {
                    is ActionResult.Active -> if (activeConflict == null) activeConflict = r
                    is ActionResult.Fail -> lastFail = r
                    is ActionResult.Ok -> archivedCount++
                }
            }
        }
        catalogDirtyTrigger()
        return when {
            activeConflict != null && archivedCount == 0 -> activeConflict
            lastFail != null && archivedCount == 0 -> lastFail
            else -> ActionResult.Ok("已归档 $archivedCount/${unique.size} 条会话")
        }
    }

    /** Fork 后按桌面客户端语义给子会话递增标题（避开已被占用的标题）。 */
    suspend fun forkSession(sid: String, atSeq: Int? = null): ActionResult = rpcAction {
        val v = rpc.call("session/fork", sessionRequest(sid) {
            if (atSeq != null && atSeq >= 0) put("atSeq", atSeq)
        })
        val child = v.str("sessionId")?.takeIf { it.isNotBlank() }
            ?: return@rpcAction ActionResult.Fail("session/fork", "Host 未返回新会话 id")
        val rows = runCatching { listSessions() }.getOrDefault(emptyList())
        val sourceTitle = rows.firstOrNull { it.sessionId == sid }?.title
        if (!sourceTitle.isNullOrBlank()) {
            val taken = rows.map { it.title }.toSet()
            var next = increasedForkTitle(sourceTitle)
            while (next in taken) next = increasedForkTitle(next)
            runCatching {
                rpc.call("session/rename", buildJsonObject {
                    put("request", buildJsonObject { put("sessionId", child); put("title", next) })
                })
            }
        }
        catalogDirtyTrigger()
        ActionResult.Ok(child)
    }

    private fun increasedForkTitle(title: String): String {
        val ascii = Regex("""^(.*?)\((\d+)\)$""").find(title)
        if (ascii != null) return ascii.groupValues[1] + "(" + (ascii.groupValues[2].toLong() + 1) + ")"
        val full = Regex("""^(.*?)（(\d+)）$""").find(title)
        if (full != null) return full.groupValues[1] + "（" + (full.groupValues[2].toLong() + 1) + "）"
        return "$title (1)"
    }

    // ------------------------------------------------------------- 在应用中打开

    /** 应用 id → 展示名（对齐 dsh-client-ui-open-in-app 的产品名词典）。 */
    private val appNames = mapOf(
        "finder" to "访达", "explorer" to "文件资源管理器", "filemanager" to "文件管理器",
        "cursor" to "Cursor", "vscode" to "VS Code", "vscodeinsiders" to "VS Code Insiders",
        "windsurf" to "Windsurf", "zed" to "Zed", "sublimetext" to "Sublime Text",
        "xcode" to "Xcode", "androidstudio" to "Android Studio", "intellij" to "IntelliJ IDEA",
        "pycharm" to "PyCharm", "webstorm" to "WebStorm", "phpstorm" to "PhpStorm",
        "goland" to "GoLand", "rider" to "Rider", "rustrover" to "RustRover",
        "fork" to "Fork", "sourcetree" to "Sourcetree", "github" to "GitHub Desktop",
        "tower" to "Tower", "gitkraken" to "GitKraken", "smartgit" to "SmartGit",
        "sublimemerge" to "Sublime Merge", "ghostty" to "Ghostty", "warp" to "Warp",
        "iterm" to "iTerm2", "kitty" to "kitty", "terminal" to "Terminal",
        "windowsterminal" to "Windows Terminal", "gitbash" to "Git Bash",
        "gnometerminal" to "GNOME Terminal", "konsole" to "Konsole",
    )

    /** GET /open-in-app/apps；Host 无该路由时回退到 session/workspacePathApplications。 */
    suspend fun openInAppCatalog(cwd: String): List<OpenApp> = withContext(Dispatchers.IO) {
        val hostApps: List<OpenApp> = rpc.httpGet("/open-in-app/apps")?.let { text ->
            runCatching {
                json.parseToJsonElement(text).jsonObject.stringArray("apps")
                    .map { OpenApp(it, appNames[it] ?: it) }
            }.getOrDefault(emptyList())
        }.orEmpty()
        if (hostApps.isNotEmpty()) return@withContext hostApps
        if (cwd.isBlank()) return@withContext emptyList()
        // 桌面原生文件关联：session/canOpenWorkspacePath + session/workspacePathApplications
        runCatching {
            val can = rpc.callRaw("session/canOpenWorkspacePath", JsonObject(emptyMap()))
            if (can.jsonPrimitive.content != "true") return@withContext emptyList<OpenApp>()
            val v = rpc.callRaw("session/workspacePathApplications", buildJsonObject {
                put("request", buildJsonObject { put("path", cwd) })
            })
            (v as? JsonArray)?.mapNotNull { raw ->
                val o = raw as? JsonObject ?: return@mapNotNull null
                val id = o.str("id") ?: return@mapNotNull null
                OpenApp(id, o.str("name") ?: id, viaHost = false)
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    /** POST /open-in-app/open；OS 关联应用走 session/openWorkspacePath。 */
    suspend fun openInApp(cwd: String, app: OpenApp): ActionResult = rpcAction {
        if (cwd.isBlank()) return@rpcAction ActionResult.Fail("client/error", "会话目录未知")
        if (app.viaHost) {
            val (code, body) = rpc.httpPostJson(
                "/open-in-app/open",
                buildJsonObject { put("app", app.id); put("path", cwd) }.toString(),
            )
            if (code == 200) return@rpcAction ActionResult.Ok()
            val reason = body?.let { text ->
                runCatching {
                    json.parseToJsonElement(text).jsonObject.str("message")
                        ?: json.parseToJsonElement(text).jsonObject.str("code")
                }.getOrNull()
            } ?: "HTTP $code"
            return@rpcAction ActionResult.Fail("open-in-app/open", reason)
        }
        // 该 id 来自桌面文件关联而非 Host 应用目录 → 用 Typert 端点让 Host 打开。
        rpc.call("session/openWorkspacePath", buildJsonObject {
            put("request", buildJsonObject { put("path", cwd); put("application", app.id) })
        })
        ActionResult.Ok()
    }

    suspend fun prompt(
        text: String,
        images: List<OutImage> = emptyList(),
        files: List<OutFile> = emptyList(),
        modeOverride: String? = null,
    ): String {
        // 目标会话在进入本函数时固定：发送链路里有多处挂起（openSession / awaitReady / 重连），
        // 期间用户可能已经切到别的会话；若在真正发 RPC 时再读 sessionId，消息会串到新会话里。
        var boundSessionId = sessionId
        val isBusy = _runningFlow.value || transcript.running
        val rawMode = (modeOverride ?: promptMode).let { if (it == "steer") "steer" else "queue" }
        val effectiveMode = if (isBusy) rawMode else "queue"
        val id = "req-${seq.incrementAndGet()}-${UUID.randomUUID()}"
        val localKey = "opt-${UUID.randomUUID()}"
        // 空闲态立即渲染乐观 User 气泡（0ms 响应）；运行中排队/插话先进入 QueueDock 状态条，避免聊天末尾卡着重复气泡
        var addedToQueue = false

        /** 发送未成功时统一回滚本次本地回显（队列占位 / 乐观气泡），避免留下“幽灵消息”。 */
        fun abandonBeforeSend() {
            if (addedToQueue) {
                pendingQueueSubmissions.removeAll { it.requestId == id }
                publishQueue()
            }
            optimistic.removeAll { it.localKey == localKey }
            emitItemsChanged(force = true)
        }

        if (isBusy) {
            addedToQueue = true
            pendingQueueSubmissions.add(
                QueuedMessageItem(
                    id = id,
                    text = text,
                    imageCount = images.size,
                    fileCount = files.size,
                    editable = false,
                    placement = if (effectiveMode == "steer") "steering" else "sending",
                    requestId = id,
                )
            )
            publishQueue()
        }
        // 无论忙/闲都登记乐观项：忙时它被 QueueDock / inbox 抑制、不画气泡，
        // 但它同时是「服务端到底收没收下这条」的追踪锚点 —— 排队项被服务端静默丢弃时，
        // 靠它把假气泡撤下、把原文回填输入框，而不是永久挂在聊天流末尾。
        optimistic.add(
            Optimistic(
                localKey = localKey,
                text = text,
                images = images.size,
                files = files.size,
                attachments = buildOptimisticAttachments(images, files),
                requestId = id,
                baselineMaxSeq = currentDurableMaxSeq(),
            ),
        )
        if (!isBusy) emitItemsChanged(force = true)

        if (boundSessionId.isBlank()) {
            val opened = openSession(null, clearOptimistic = false)
            if (!opened || sessionId.isBlank()) {
                abandonBeforeSend()
                throw IllegalStateException("未打开会话且新建会话失败")
            }
            // 新建出来的会话就是本次发送的目标；此后任何再次切换都应视为失败，绝不改投别的会话。
            boundSessionId = sessionId
        }

        // 发送前确认链路与 follow 存活：若退后台或网络切换导致 WS 假连，先温和唤醒自愈再重挂 follow
        if (!::mux.isInitialized || !::rpc.isInitialized) {
            if (!startReady()) {
                abandonBeforeSend()
                throw SendAttemptFailed(id, text, IllegalStateException("网关连接尚未就绪"))
            }
        }
        if (!mux.isHealthy()) {
            mux.ensureConnected()
            awaitReady(12_000)
        }
        if (!::rpc.isInitialized) {
            abandonBeforeSend()
            throw SendAttemptFailed(id, text, IllegalStateException("RPC 通道尚未初始化"))
        }
        // 会话已切换：这条消息既不能发给新会话，也不能留在队列/乐观层里冒充本会话内容。
        if (sessionId != boundSessionId) {
            abandonBeforeSend()
            throw SendAttemptFailed(id, text, IllegalStateException("会话已切换，消息未发送"))
        }
        if (boundSessionId.isNotBlank() && followJobs.none { it.isActive }) {
            runCatching { resyncFollow(force = false) }
        }
        val b64 = java.util.Base64.getEncoder()
        val args = buildJsonObject {
            put("request", buildJsonObject {
                put("requestId", id)
                put("sessionId", boundSessionId)
                put("mode", effectiveMode)
                put("content", buildJsonArray {
                    if (text.isNotBlank()) add(buildJsonObject { put("type", "text"); put("text", text) })
                    for (img in images) {
                        add(buildJsonObject {
                            put("type", "image")
                            put("mediaType", img.mediaType)
                            put("data", b64.encodeToString(img.bytes))
                            img.name?.let { put("name", it) }
                        })
                    }
                    for (f in files) {
                        add(buildJsonObject {
                            put("type", "file")
                            put("receiptId", f.receiptId)
                        })
                    }
                })
            })
        }
        try {
            // 禁止传输层自动重发：session/prompt 不是幂等操作。隧道闪断/网关 502/超时后
            // 「原样再发一次」会让 Host 真的收到两条同 requestId 的 prompt，聊天气泡就翻倍。
            // 失败时交给上层提示，真实结果由 follow 回灌的 source.rpcId 对账。
            rpc.call("session/prompt", args, retryOnTransportError = false)
            // 本会话已成功发出新消息：清掉早先残留的「发送失败」红条，避免旧错误一直压在底部
            clearFailedNotices(beforeTimeMillis = System.currentTimeMillis())
            // 这条空白会话已经吃到第一条消息：号被消费掉，下一次「新建会话」必须开新的一张，
            // 否则用户会以为新建了，实际又落回这张已有内容的会话里。
            if (boundSessionId == pendingBlankSessionId) forgetPendingBlankSession()
        } catch (t: Throwable) {
            abandonBeforeSend()
            throw SendAttemptFailed(id, text, t)
        }
        if (addedToQueue) {
            // 严格对齐 DSH InputHub：session/prompt(mode="steer") 由服务端 agent.steer 在下一 step 边界直接消化，
            // 绝不主动强发 session/cancel 中断当前正在执行的输出；并立即刷新 projections/同步临时排队条。
            scope.launch {
                val refreshed = runCatching { refreshProjections() }.getOrDefault(false)
                if (effectiveMode == "steer" && (refreshed || isPromptConfirmed(id))) {
                    kotlinx.coroutines.delay(150)
                    if (pendingQueueSubmissions.removeAll { it.requestId == id }) {
                        publishQueue()
                    }
                }
                kotlinx.coroutines.delay(400)
                if (pendingQueueSubmissions.any { it.requestId == id } && !_runningFlow.value) {
                    pendingQueueSubmissions.removeAll { it.requestId == id }
                    publishQueue()
                }
                // 兜底：排队占位不许永久挂在 Dock 上（见 sweepStaleQueueSubmission）。
                kotlinx.coroutines.delay(30_000)
                runCatching { sweepStaleQueueSubmission(id) }
            }
        }
        // 看门狗：盯住这条 prompt 的最终归属（进了 inbox / 回灌成 user/message / 两者都没有）。
        // “两者都没有”说明服务端并不存在这条消息 —— 撤掉假气泡并把原文交回输入框，用户一键重发即可。
        scope.launch { watchOptimistic(id, localKey) }
        return id
    }

    /**
     * 排队占位收尾：服务端既没把它留在 inbox、也没有 claim 成真实 user 行，
     * 而当前会话又已经不在运行 —— 这条排队项永远不会被执行。
     *
     * 不撤的话它会永久占着输入框上方那条 Dock 的位置：看着像“还有一条在排队”，
     * 但既不能执行也不会消失；用户再发消息就会叠在它后面排队。
     */
    private suspend fun sweepStaleQueueSubmission(requestId: String) {
        if (requestId.isBlank()) return
        if (pendingQueueSubmissions.none { it.requestId == requestId }) return
        val confirmed = isPromptConfirmed(requestId)
        // 还在跑，或者投影证明它还在 inbox → 它在正常排队，不能动。
        var fresh = false
        var inInbox = confirmed
        if (!confirmed && !_runningFlow.value) {
            fresh = refreshProjectionsChecked()
            inInbox = projectedInboxItems.any { it.requestId == requestId }
        }
        if (!shouldSweepQueueEntry(
                confirmed = confirmed,
                running = _runningFlow.value,
                projectionsFresh = fresh,
                inInbox = inInbox,
            )
        ) {
            return
        }
        if (pendingQueueSubmissions.removeAll { it.requestId == requestId }) publishQueue()
    }

    /** 操作排队中的消息：edit（修改纯文本）/ remove（移除）/ steer（转为立即插话），本地先行即时变 UI，失败精准回滚。 */
    suspend fun updateQueueItem(itemId: String, kind: String, editedText: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        val sid = sessionId
        if (sid.isBlank() || itemId.isBlank() || !::rpc.isInitialized) {
            return@withContext Result.failure(IllegalStateException("会话未就绪"))
        }
        val cleanEdit = editedText?.trim().orEmpty()
        val actionObj = when (kind) {
            "edit" -> {
                if (cleanEdit.isEmpty()) return@withContext Result.failure(IllegalArgumentException("消息内容不能为空"))
                buildJsonObject {
                    put("kind", "edit")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", cleanEdit)
                        })
                    })
                }
            }
            "remove" -> buildJsonObject { put("kind", "remove") }
            "steer" -> buildJsonObject { put("kind", "steer") }
            else -> return@withContext Result.failure(IllegalArgumentException("未知队列动作：$kind"))
        }
        // 本地先行：点击移除/插话/编辑瞬间更新 QueueDock，不再干等两个 RTT
        val reqId = projectedInboxItems.firstOrNull { it.id == itemId }?.requestId
            ?: pendingQueueSubmissions.firstOrNull { it.id == itemId }?.requestId
        val removeSeq = if (kind == "remove") queueRemoveIntent.put(itemId, true) else null
        val steerSeq = if (kind == "steer") queueSteerIntent.put(itemId, true) else null
        val editSeq = if (kind == "edit") queueEditIntent.put(itemId, cleanEdit) else null
        var removedOptimisticBackup: Optimistic? = null
        if (kind == "remove" && !reqId.isNullOrBlank()) {
            userRemovedRequests.add(reqId)
            removedOptimisticBackup = optimistic.firstOrNull { it.requestId == reqId && it.failed == null }
            if (removedOptimisticBackup != null) {
                optimistic.remove(removedOptimisticBackup)
                emitItemsChanged(force = true)
            }
        }
        publishQueue()

        fun clearIntents() {
            if (removeSeq != null) queueRemoveIntent.clear(itemId, removeSeq)
            if (steerSeq != null) queueSteerIntent.clear(itemId, steerSeq)
            if (editSeq != null) queueEditIntent.clear(itemId, editSeq)
        }

        val res = runCatching {
            rpc.call("session/updateQueue", buildJsonObject {
                put("request", buildJsonObject {
                    put("sessionId", sid)
                    put("itemId", itemId)
                    put("action", actionObj)
                })
            })
        }
        res.onSuccess {
            runCatching { refreshProjections() }
            clearIntents()
            publishQueue()
        }.onFailure { err ->
            val msg = err.message.orEmpty()
            if (msg.contains("queue-item-not-found") || msg.contains("steer-unavailable")) {
                runCatching { refreshProjections() }
                clearIntents()
                publishQueue()
                if (kind == "steer" || kind == "remove") return@withContext Result.success(Unit)
            } else {
                // 失败回滚本地先行意图
                clearIntents()
                if (kind == "remove" && !reqId.isNullOrBlank()) {
                    userRemovedRequests.remove(reqId)
                    if (removedOptimisticBackup != null) {
                        optimistic.add(removedOptimisticBackup)
                        emitItemsChanged(force = true)
                    }
                }
                publishQueue()
            }
        }.map { }
    }

    /** 按 FIFO 顺序将当前所有排队的 next-turn 消息转为立即插话（本地先行全部切为插话中，再同步服务端）。 */
    suspend fun steerAllQueued(): Result<Unit> = withContext(Dispatchers.IO) {
        val queued = projectedInboxItems.filter { it.placement == "queued" }
        if (queued.isEmpty()) return@withContext Result.success(Unit)
        val seqs = queued.associate { it.id to queueSteerIntent.put(it.id, true) }
        publishQueue()
        try {
            for (item in queued) {
                val r = updateQueueItem(item.id, "steer")
                if (r.isFailure) return@withContext r
            }
            Result.success(Unit)
        } finally {
            for ((id, seq) in seqs) queueSteerIntent.clear(id, seq)
            publishQueue()
        }
    }

    private fun parseInboxProjection(inboxObj: JsonObject?): List<QueuedMessageItem> =
        parseInboxProjectionStatic(inboxObj)

    /** 发送失败：把乐观项原地转成可见错误提示，用户可重新输入。 */
    suspend fun notifySendFailed(
        text: String,
        images: List<OutImage>,
        reason: String,
        files: List<OutFile> = emptyList(),
        requestId: String = "",
    ) {
        // 这条 attempt 的回执已经回灌成真实行 → 消息其实发出去了，不能再挂「发送失败」。
        if (shouldClearFailedNotice(requestId, transcript.items().firstOrNull { it.rpcId == requestId }?.rpcId.orEmpty())) {
            android.util.Log.i("DshPrompt", "send failure ignored: request already delivered")
            return
        }
        val match = (if (requestId.isNotBlank()) {
            optimistic.firstOrNull { it.requestId == requestId && it.failed == null }
        } else null)
            ?: optimistic.lastOrNull {
                it.failed == null && it.text == text && it.images == images.size && it.files == files.size
            }
        if (match != null) {
            match.failed = reason
        } else {
            optimistic.add(
                Optimistic(
                    "opt-fail-${UUID.randomUUID()}", text, images.size, files.size,
                    buildOptimisticAttachments(images, files), failed = reason, requestId = requestId,
                )
            )
        }
        emitItemsChanged(force = true)
    }

    /**
     * 指令已投递、handler 已执行，但它自己返回了 `kind:"error"`。
     * 与传输层失败（RpcError / ProtocolException）区分开：界面上前者是「指令结果」，
     * 后者才是「指令发送失败」。
     */
    class CommandRejected(val text: String) : Exception(text)

    /**
     * 一次 prompt 投递失败，带着本次 attempt 的 requestId。
     *
     * 为什么必须带：同一条消息会出现「已经发出去」和「这次没发出去」两种真相互相打架 ——
     * Host 收下后 follow 回灌一条真实行，而这次 RPC 又在挂起期间被「会话已切换」或传输超时打断。
     * 只按 (文本 + 图片数) 配对失败提示，就会在已经落地的气泡下面再挂一条「⚠ 发送失败」，
     * 用户据此重发，服务端真的收到两条。带上 requestId 后：这条 attempt 到底有没有回执，一查即知。
     */
    class SendAttemptFailed(
        val requestId: String,
        val sendText: String,
        cause: Throwable,
    ) : Exception(cause.message ?: cause.javaClass.simpleName, cause)

    /**
     * 执行 DSH 斜杠指令（新内核 `commands/execute`，旧内核回退 `session/command`），返回服务端结果摘要。
     * 返回值形状：`{commandId, result:{kind, text, sourceEventSeq}}`，旧端点可能直接 `{kind, text}`；
     * 端点返回 `undefined`（指令名/语法没命中）时给明确的“未知指令”，不再伪装成“已执行”。
     */
    suspend fun executeCommand(line: String, files: List<OutFile> = emptyList()): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionId.isBlank()) {
                val opened = openSession(null, clearOptimistic = false)
                if (!opened || sessionId.isBlank()) throw IllegalStateException("未打开会话")
            }
            if (!::rpc.isInitialized) throw IllegalStateException("RPC 通道尚未初始化")
            val v = callCommandEndpoint(sessionId, line, files)
            refreshProjections()
            val outcome = CommandRpc.parse(v)
            if (!outcome.resolved) {
                val name = line.trim().removePrefix("/").substringBefore(' ').trim()
                throw IllegalStateException("未知指令：/${name.ifBlank { line.trim() }}（网关的命令目录里没有它）")
            }
            if (outcome.kind == "error") {
                throw CommandRejected(outcome.text.ifBlank { "指令执行失败" })
            }
            when (val goalUpdate = DshCards.parseGoalFromCommandResult(line, outcome.text, _goalFlow.value)) {
                is DshCards.GoalCommandUpdate.Set -> _goalFlow.value = goalUpdate.goal
                is DshCards.GoalCommandUpdate.Cleared -> _goalFlow.value = null
                is DshCards.GoalCommandUpdate.NoChange -> Unit
            }
            val cmdHead = line.trim().split(Regex("\\s+"), limit = 2).firstOrNull()?.lowercase().orEmpty()
            if (cmdHead == "/plan" || cmdHead == "/计划") {
                val arg = line.trim().split(Regex("\\s+"), limit = 2).getOrNull(1)?.trim()?.lowercase().orEmpty()
                if (arg == "off" || outcome.text.lowercase().contains("plan mode off") || outcome.text.lowercase().contains("exited plan mode")) {
                    _planModeFlow.value = null
                }
            }
            outcome.text.ifBlank { "指令已执行" }
        }
    }

    /** 若服务端未提供 `values.goal` 投影且当前目标为空，从会话轨迹最近一条 goal 上下文注入恢复。 */
    private fun hydrateGoalFromTranscriptIfAbsent() {
        if (_goalFlow.value != null || hasServerGoalProjection) return
        val goalItem = transcript.items().lastOrNull { it.contextKind == "goal" } ?: return
        val parsed = DshCards.parseGoalFromContextText(goalItem.contextDetail.ifBlank { goalItem.text })
        if (parsed != null) _goalFlow.value = parsed
    }

    /** 提交当前会话反馈（`sessionFeedback/record`，不支持时降级走 `/feedback`）。 */
    suspend fun submitFeedback(category: String, note: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (sessionId.isBlank()) {
                val opened = openSession(null, clearOptimistic = false)
                if (!opened || sessionId.isBlank()) throw IllegalStateException("未打开会话")
            }
            if (!::rpc.isInitialized) throw IllegalStateException("RPC 通道尚未初始化")
            val rpcOk = runCatching {
                rpc.call("sessionFeedback/record", buildJsonObject {
                    put("request", buildJsonObject {
                        put("sessionId", sessionId)
                        if (category.isNotBlank()) put("category", category)
                        if (note.isNotBlank()) put("text", note.trim())
                    })
                })
                true
            }.getOrDefault(false)
            if (!rpcOk) {
                val msg = buildString {
                    if (category.isNotBlank()) append("[$category] ")
                    append(note.trim())
                }.trim()
                executeCommand("/feedback $msg").getOrThrow()
            }
            Unit
        }
    }

    // ------------------------------------------------------------- 交付产物与改动摘要（deliverables）

    suspend fun fetchHostDesktopInfo(): DshDeliverables.HostDesktopInfo? {
        if (!::rpc.isInitialized) return null
        val body = rpc.httpGet("/api/present.host") ?: return null
        return DshDeliverables.parsePresentHost(body)?.also { _hostDesktopFlow.value = it }
    }

    suspend fun fetchChangesSummary(seq: Int): DshDeliverables.ChangesSummary? {
        val sid = sessionId
        if (sid.isBlank() || seq < 0 || !::rpc.isInitialized) return null
        _changesSummaryFlow.value[seq]?.let { return it }
        if (!pendingSummarySeqs.add(seq)) return _changesSummaryFlow.value[seq]
        return try {
            val encSid = java.net.URLEncoder.encode(sid, "UTF-8")
            val body = rpc.httpGet("/api/changes.summary?sessionId=$encSid&seq=$seq")
                ?: return null
            // 不同会话的 seq 会撞号：回包时必须确认仍是同一个会话，
            // 否则 A 会话的改动摘要（含图片文件）会被写进 B 会话同 seq 的条目里。
            if (sid != sessionId) return null
            val parsed = DshDeliverables.parseChangesSummary(seq, body) ?: return null
            if (sid != sessionId) return null
            _changesSummaryFlow.value = _changesSummaryFlow.value + (seq to parsed)
            parsed
        } finally {
            if (sid == sessionId) pendingSummarySeqs.remove(seq)
        }
    }

    suspend fun fetchChangesDiff(seq: Int, index: Int): DshDeliverables.ChangesDiff? {
        val sid = sessionId
        if (sid.isBlank() || seq < 0 || index < 0 || !::rpc.isInitialized) return null
        val encSid = java.net.URLEncoder.encode(sid, "UTF-8")
        val body = rpc.httpGet("/api/changes.diff?sessionId=$encSid&seq=$seq&index=$index")
            ?: return null
        return DshDeliverables.parseChangesDiff(body)
    }

    /** 通过官方 `workspaceFiles/read` RPC 分页读取交付物/工作区文件内容供手机端预览。 */
    suspend fun readDeliverableText(path: String, offset: Int = 1, limit: Int = 250): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val sid = sessionId
            if (sid.isBlank() || !::rpc.isInitialized) throw IllegalStateException("会话未就绪")
            val res = rpc.call("workspaceFiles/read", buildJsonObject {
                put("workspaceFileScopeId", sid)
                put("path", path)
                put("range", buildJsonObject {
                    put("offset", offset)
                    put("limit", limit)
                })
            })
            val text = res.str("text") ?: ""
            val eof = (res["eof"] as? JsonPrimitive)?.booleanOrNull ?: true
            if (eof) text else "$text\n\n…（预览仅显示前 $limit 行）"
        }
    }

    /** 已加载的引用图片字节缓存（最多 16MB，按字节大小 LRU 淘汰，切换与滑动零重复请求）。 */
    private val imageBytesCache = object : android.util.LruCache<String, ByteArray>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    /** 将 `file://`、`dsh-resource://file/...`、URL 编码路径等规整为 `workspaceFiles/readBytes` 可识别的路径。 */
    private fun normalizeHostImagePath(rawSource: String): String {
        var s = rawSource.trim()
        if (s.startsWith("dsh-resource://file/absolute/", ignoreCase = true)) {
            s = s.removePrefix("dsh-resource://file/absolute/")
            if (!s.startsWith("/") && !(s.length >= 2 && s[1] == ':')) s = "/$s"
        } else if (s.startsWith("dsh-resource://file/session/", ignoreCase = true)) {
            val rest = s.removePrefix("dsh-resource://file/session/")
            val slash = rest.indexOf('/')
            if (slash >= 0) s = rest.substring(slash + 1)
        } else if (s.startsWith("file://", ignoreCase = true)) {
            s = s.removePrefix("file://")
            if (s.startsWith("localhost/")) s = s.removePrefix("localhost")
            if (s.length >= 3 && s[0] == '/' && s[1].isLetter() && s[2] == ':') {
                s = s.substring(1)
            }
        }
        // 去掉 URL 查询串/锚点（如 photo.png?v=1#top）
        val qIdx = s.indexOfAny(charArrayOf('?', '#'))
        if (qIdx > 0) s = s.substring(0, qIdx)
        // 解码 %20 等路径转义
        if (s.contains('%')) {
            s = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
        }
        if (s.startsWith("~/") && hostHome.isNotBlank()) {
            s = hostHome.trimEnd('/') + s.substring(1)
        }
        return s.trim()
    }

    /**
     * 读取会话中引用的图片字节（供回复底部堆叠图片卡片展示）：
     * 1. `data:image/...;base64,...` 直接解码；
     * 2. `http://` / `https://` 直接拉取外部图片；
     * 3. 宿主机路径 / 工作区相对路径 / `file://` / `dsh-resource://` 首选 `workspaceFiles/readBytes`（官方二进制 RPC），
     *    若失败且存在 SSH 隧道则回退 SSH base64 读取。
     */
    suspend fun loadReferencedImageBytes(rawSource: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val key = "${sessionId}|$rawSource"
            imageBytesCache.get(key)?.let { return@runCatching it }
            val trimmed = rawSource.trim()
            val bytes: ByteArray = when {
                trimmed.startsWith("data:image/", ignoreCase = true) -> {
                    val comma = trimmed.indexOf(',')
                    if (comma < 0) throw IllegalArgumentException("无效的 data URI 图片")
                    android.util.Base64.decode(trimmed.substring(comma + 1), android.util.Base64.DEFAULT)
                }
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) -> {
                    if (!::rpc.isInitialized) throw IllegalStateException("网络连接未就绪")
                    rpc.fetchExternalBytes(trimmed)
                }
                else -> {
                    val sid = sessionId
                    if (sid.isBlank() || !::rpc.isInitialized) throw IllegalStateException("会话未就绪")
                    val normalizedPath = normalizeHostImagePath(trimmed)
                    if (normalizedPath.isBlank()) throw IllegalArgumentException("图片路径为空")
                    val rpcRes = runCatching {
                        val (_, attachments) = rpc.callBinary(
                            "workspaceFiles/readBytes",
                            buildJsonObject {
                                put("workspaceFileScopeId", sid)
                                put("path", normalizedPath)
                                put("options", buildJsonObject {})
                            },
                            timeoutMs = 20_000,
                        )
                        attachments.values.firstOrNull()
                            ?: throw IllegalStateException("未返回图片二进制数据")
                    }
                    if (rpcRes.isSuccess) {
                        rpcRes.getOrThrow()
                    } else {
                        // 兜底：若存在 SSH 隧道且工作区外/特殊路径 readBytes 失败，尝试 SSH 读取
                        val ssh = tunnel
                        if (ssh != null) {
                            val absPath = if (normalizedPath.startsWith("/") || (normalizedPath.length >= 2 && normalizedPath[1] == ':')) {
                                normalizedPath
                            } else if (sessionCwd.isNotBlank()) {
                                "${sessionCwd.trimEnd('/')}/${normalizedPath.trimStart('/', '.')}"
                            } else {
                                normalizedPath
                            }
                            val script = "sh -c 'if [ -f \"\$1\" ]; then base64 < \"\$1\" | tr -d \"\\r\\n\"; else exit 2; fi' _ ${shSingleQuote(absPath)}"
                            val b64 = ssh.runHostScript(script, timeoutMs = 15_000).getOrThrow()
                            val clean = b64.replace(Regex("[^A-Za-z0-9+/=]"), "")
                            if (clean.isEmpty()) throw rpcRes.exceptionOrNull()!!
                            android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
                        } else {
                            throw rpcRes.exceptionOrNull()!!
                        }
                    }
                }
            }
            if (bytes.isEmpty()) throw IllegalStateException("图片内容为空")
            if (bytes.size <= 8 * 1024 * 1024) {
                imageBytesCache.put(key, bytes)
            }
            bytes
        }
    }

    /**
     * 远程下载交付产物文件的完整原始字节（支持代码/文档/压缩包/图片等任意文件）：
     * - 先用 `workspaceFiles/stat` 取文件大小；超过 1 MiB 的大文件按 `range` 窗口
     *   （每次 1 MiB，低于 Host 默认单窗口上限 2 MiB）分块读取再拼接，
     *   绕开整文件 `readBytes` 的 32 MiB 上限（超限报 `workspace-file/too-large`）；
     * - 小文件或 stat 不可用时仍走整文件 `readBytes`；
     * - 失败且存在 SSH 隧道时自动降级为 SSH 读取。
     */
    suspend fun downloadDeliverableBytes(
        path: String,
        onProgress: (suspend (received: Long, total: Long) -> Unit)? = null,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val sid = sessionId
            if (sid.isBlank() || !::rpc.isInitialized) throw IllegalStateException("会话未就绪")
            val normalizedPath = normalizeHostImagePath(path)
            if (normalizedPath.isBlank()) throw IllegalArgumentException("文件路径为空")
            val rpcRes = runCatching {
                val total = runCatching {
                    rpc.call("workspaceFiles/stat", buildJsonObject {
                        put("workspaceFileScopeId", sid)
                        put("path", normalizedPath)
                    }).long("bytes")
                }.getOrNull()
                if (total != null && total > DOWNLOAD_CHUNK_BYTES) {
                    if (total > Int.MAX_VALUE) throw IllegalStateException("文件过大（${total} 字节）")
                    val out = java.io.ByteArrayOutputStream(total.toInt())
                    onProgress?.invoke(0L, total)
                    for ((offset, len) in downloadChunkRanges(total)) {
                        val chunkProgress: (suspend (Long, Long) -> Unit)? =
                            if (onProgress == null) null
                            else { received, _ -> onProgress(offset + received.coerceAtMost(len), total) }
                        val (_, parts) = rpc.callBinary(
                            "workspaceFiles/readBytes",
                            buildJsonObject {
                                put("workspaceFileScopeId", sid)
                                put("path", normalizedPath)
                                put("options", buildJsonObject {
                                    put("range", buildJsonObject {
                                        put("offset", offset)
                                        put("length", len)
                                    })
                                })
                            },
                            timeoutMs = 60_000,
                            onProgress = chunkProgress,
                        )
                        val data = parts.values.firstOrNull()
                            ?: throw IllegalStateException("服务端未返回文件内容")
                        if (data.isEmpty()) throw IllegalStateException("分段读取返回空数据（offset=$offset）")
                        out.write(data)
                        onProgress?.invoke(offset + data.size, total)
                    }
                    out.toByteArray()
                } else {
                    val singleProgress: (suspend (Long, Long) -> Unit)? =
                        if (onProgress == null) null
                        else { received, rawTotal ->
                            val resolvedTotal = rawTotal.takeIf { it > 0L } ?: (total ?: 0L)
                            onProgress(received, resolvedTotal)
                        }
                    val (_, attachments) = rpc.callBinary(
                        "workspaceFiles/readBytes",
                        buildJsonObject {
                            put("workspaceFileScopeId", sid)
                            put("path", normalizedPath)
                            put("options", buildJsonObject {})
                        },
                        timeoutMs = 60_000,
                        onProgress = singleProgress,
                    )
                    attachments.values.firstOrNull()
                        ?: throw IllegalStateException("服务端未返回文件内容")
                }
            }
            if (rpcRes.isSuccess) {
                return@runCatching rpcRes.getOrThrow()
            }
            val ssh = tunnel
            if (ssh != null) {
                val absPath = if (normalizedPath.startsWith("/") || (normalizedPath.length >= 2 && normalizedPath[1] == ':')) {
                    normalizedPath
                } else if (sessionCwd.isNotBlank()) {
                    "${sessionCwd.trimEnd('/')}/${normalizedPath.trimStart('/', '.')}"
                } else {
                    normalizedPath
                }
                val script = "sh -c 'if [ -f \"\$1\" ]; then base64 < \"\$1\" | tr -d \"\\r\\n\"; else exit 2; fi' _ ${shSingleQuote(absPath)}"
                val b64 = ssh.runHostScript(script, timeoutMs = 45_000).getOrThrow()
                val clean = b64.replace(Regex("[^A-Za-z0-9+/=]"), "")
                if (clean.isEmpty()) throw rpcRes.exceptionOrNull()!!
                val decoded = android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
                // SSH base64 兜底是一次拿全量，无法报中间进度；收尾补一帧让卡片收敛到 100%
                onProgress?.invoke(decoded.size.toLong(), decoded.size.toLong())
                return@runCatching decoded
            }
            throw rpcRes.exceptionOrNull()!!
        }
    }

    /** 在宿主机桌面打开交付物（`POST /api/present.open` 或回退 `session/openWorkspacePath`）。 */
    suspend fun openPresentedFile(seq: Int, index: Int, path: String, action: String = "open"): ActionResult = rpcAction {
        val sid = sessionId
        if (sid.isNotBlank() && seq >= 0 && index >= 0) {
            val encSid = java.net.URLEncoder.encode(sid, "UTF-8")
            val url = "/api/present.open?sessionId=$encSid&seq=$seq&index=$index&action=$action"
            val (code, body) = rpc.httpPostJson(url, "{}")
            if (code in 200..299) return@rpcAction ActionResult.Ok()
            if (code == 422 || code == 409) {
                return@rpcAction ActionResult.Fail("present/open", body?.take(120) ?: "宿主机不可用")
            }
        }
        rpc.call("session/openWorkspacePath", buildJsonObject {
            put("request", buildJsonObject {
                put("path", path)
                if (action == "reveal") put("action", "reveal")
            })
        })
        ActionResult.Ok()
    }

    /**
     * 切换当前会话权限：执行 DSH 斜杠命令 `/permission <preset>`（网页端
     * permission-presets 插件就是这么切的：live.command(`/permission ${preset}`)）。
     * preset: read-only（只读）/ workspace-write（工作区写入）/
     * danger-full-access（完全访问）/ auto（自动）。成功后刷新当前权限。
     */
    suspend fun setPermission(preset: String, expectedGen: Int? = null): Boolean {
        val gen = expectedGen ?: permMutationGen.incrementAndGet()
        if (sessionId.isBlank()) {
            settledPermGen = maxOf(settledPermGen, gen)
            return false
        }
        val ok = runCatching {
            callCommandEndpoint(sessionId, "/permission $preset", emptyList())
        }.isSuccess
        settledPermGen = maxOf(settledPermGen, gen)
        if (ok && gen >= permMutationGen.get()) refreshProjections()
        return ok
    }

    /**
     * 把当前消息列表写进内存快照与本地缓存（切会话/关闭/增量落定后调用，下次 0ms 秒开）。
     */
    fun saveCache() {
        val sid = sessionId
        if (sid.isBlank()) return
        val items = transcript.items()
        val cards = _cardsFlow.value.filterNot { it.callId.startsWith("waterfall:") }
        val todos = _todosFlow.value
        if (items.isEmpty() && cards.isEmpty()) return
        // 只持久化真正的 durable 行（排除流式草稿 seq<0 与本地乐观/失败项）：
        // 不能把 mergedItems() 里的乐观气泡写入 runtimeSnapshots 或磁盘缓存，
        // 否则重开会话时 key="opt-..." 与真实 user/message("u:<rpcId>") 无法归并，会永久残留为底部死消息。
        val durable = ChatTranscript.filterPersistableItems(items)
        if (durable.isEmpty() && cards.isEmpty()) return
        val cur = transcript.cursor
        val cwd = transcript.headerCwd.ifBlank { sessionCwd }
        val hasMore = transcript.hasMoreHistory
        runtimeSnapshots[sid] = RuntimeSessionSnapshot(
            items = durable,
            cursor = cur,
            cwd = cwd,
            hasMore = hasMore,
            usage = _usageFlow.value,
            permission = _permissionFlow.value,
            cards = cards,
            todos = todos,
        )
        cache?.save(sid, durable, cur, cwd, hasMore, cards = cards, todos = todos)
    }

    /**
     * 向前拉取更早的历史记录（`session/page`）或补齐断线期间超出 follow 窗口的缺口。
     */
    suspend fun loadMoreHistory(limit: Int = 80): Boolean {
        val sid = sessionId
        val beforeSeq = transcript.minLogSeq
        if (sid.isBlank() || beforeSeq <= 1) return false
        return fetchHistoryPage(sid, beforeSeq, limit)
    }

    private suspend fun fetchHistoryPage(sid: String, beforeSeq: Int, limit: Int = 100): Boolean {
        if (sid.isBlank() || beforeSeq <= 1) return false
        return runCatching {
            val v = rpc.call("session/page", buildJsonObject {
                put("request", buildJsonObject {
                    put("address", buildJsonObject { put("kind", "session"); put("sessionId", sid) })
                    put("beforeSeq", beforeSeq)
                    put("limit", limit)
                })
            }, timeoutMs = 12_000)
            if (sid != sessionId) return@runCatching false
            val events = v["records"]?.let { r ->
                (r as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("event") as? JsonObject }
            } ?: emptyList()
            val hasMore = v.str("hasMore") == "true"
            val evs = events.map { e ->
                ChatTranscript.Event(
                    seq = e.int("seq") ?: 0,
                    type = e.str("type") ?: "",
                    time = e.long("time") ?: 0L,
                    data = e["data"] as? JsonObject ?: JsonObject(emptyMap()),
                )
            }
            if (evs.isNotEmpty()) {
                transcript.prependHistory(evs, hasMore)
                rebuildUnresolvedToolCardsFromTranscript()
                emitItemsChanged(force = true)
                scheduleCacheSave()
            }
            evs.isNotEmpty()
        }.getOrDefault(false)
    }

    /** 终止会话本地先行抑制截止时间戳（防止隧道延迟期间旧状态帧把已点的停止又点亮）。 */
    @Volatile private var cancelSuppressUntilMs: Long = 0L

    /** 立即在本地将运行态切为已停止（0ms 视觉反馈），不等待远端 RPC。 */
    fun applyLocalCancelState(suppressMs: Long = CANCEL_SUPPRESS_INFLIGHT_MS) {
        cancelSuppressUntilMs = System.currentTimeMillis() + suppressMs.coerceAtLeast(1_000L)
        _runningFlow.value = false
        _turnStartTimeFlow.value = null
        _activityFlow.value = null
    }

    suspend fun cancel() {
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) return
        rpc.call("session/cancel", buildJsonObject {
            put("request", buildJsonObject { put("sessionId", sid) })
        }, timeoutMs = 15_000)
    }

    /**
     * 按精确 [targetSessionId] 终止指定会话（急停专用：绝不误伤当前 UI 打开的其他并发会话）。
     */
    suspend fun cancelSessionById(targetSessionId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val sid = targetSessionId.trim()
        if (sid.isBlank() || !::rpc.isInitialized) {
            return@withContext Result.failure(IllegalStateException("目标会话无效或会话尚未就绪"))
        }
        if (sid == sessionId) {
            return@withContext cancelOptimistic()
        }
        runCatching {
            rpc.call("session/cancel", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid) })
            }, timeoutMs = 15_000)
            Unit
        }
    }

    /**
     * 向精确 [targetSessionId] 发送文本续做指令（急停恢复专用）：
     * - 若就是当前打开的会话，复用完整 `prompt()` 链路展示用户气泡并流式跟踪；
     * - 若在后台运行，直接向该会话发 `session/prompt`，不打扰用户当前正在查看的其他会话。
     */
    suspend fun sendPromptToSession(targetSessionId: String, text: String): Result<Unit> = withContext(Dispatchers.IO) {
        val sid = targetSessionId.trim()
        val content = text.trim()
        if (sid.isBlank() || content.isEmpty() || !::rpc.isInitialized) {
            return@withContext Result.failure(IllegalStateException("目标会话无效或连接尚未就绪"))
        }
        if (sid == sessionId) {
            return@withContext runCatching {
                prompt(content)
                Unit
            }
        }
        runCatching {
            val reqId = "req-${seq.incrementAndGet()}-${UUID.randomUUID()}"
            rpc.call(
                "session/prompt",
                buildJsonObject {
                    put("request", buildJsonObject {
                        put("requestId", reqId)
                        put("sessionId", sid)
                        put("mode", "queue")
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", content)
                            })
                        })
                    })
                },
                retryOnTransportError = false,
            )
            Unit
        }
    }

    /** 本地先行终止会话：立即切换 UI 为停止状态，第一时间同步服务端；失败时恢复真值并返回错误。 */
    suspend fun cancelOptimistic(): Result<Unit> = withContext(Dispatchers.IO) {
        val sid = sessionId
        if (sid.isBlank() || !::rpc.isInitialized) {
            return@withContext Result.failure(IllegalStateException("会话尚未就绪"))
        }
        val wasRunning = _runningFlow.value || transcript.running
        val prevTurnStart = _turnStartTimeFlow.value
        applyLocalCancelState(CANCEL_SUPPRESS_INFLIGHT_MS)
        runCatching {
            rpc.call("session/cancel", buildJsonObject {
                put("request", buildJsonObject { put("sessionId", sid) })
            }, timeoutMs = 15_000)
            Unit
        }.onSuccess {
            cancelSuppressUntilMs = System.currentTimeMillis() + CANCEL_SUPPRESS_SETTLE_MS
            scheduleCardsRefresh(sid, immediate = true)
        }.onFailure {
            cancelSuppressUntilMs = 0L
            if (wasRunning && sessionId == sid && transcript.running) {
                _runningFlow.value = true
                _turnStartTimeFlow.value = prevTurnStart ?: transcript.activeTurnStartTime
            }
        }
    }

    /**
     * 切会话 / 新建会话时清掉「上一会话的运行痕迹」。
     *
     * `_jobsFlow` 与 `_runningCommandsFlow` 是 LiveSession 级、不随 `transcript.reset()` 清空，
     * 上一会话那条「XX · 8秒 · 中断」会原样留在输入框上方：位置一直被占着，
     * 命令早就不在执行，点中断也不会结束 —— 看起来就是一条死掉的运行条目。
     * 同时在途的作业订阅也必须停掉，否则它还会把旧会话的 job 行灌回来。
     */
    private fun clearRunnerState() {
        jobsWatchJob?.cancel()
        jobsWatchJob = null
        stoppingCommandIds.clear()
        _jobsFlow.value = emptyList()
        _runningCommandsFlow.value = emptyList()
    }

    /** 订阅 DSH `job/list` 实时流，跟踪当前会话正在运行或停止中的外部异步作业。 */
    private fun startJobsWatcher(targetSid: String) {
        jobsWatchJob?.cancel()
        _jobsFlow.value = emptyList()
        publishRunningCommands()
        if (targetSid.isBlank()) return
        jobsWatchJob = scope.launch {
            while (!sessionClosed && sessionId == targetSid) {
                if (!::mux.isInitialized || !_generationReady()) {
                    delay(500)
                    continue
                }
                val res = runCatching {
                    val (flow, end) = mux.open("job/list", buildJsonObject {
                        put("request", buildJsonObject { put("sessionId", targetSid) })
                    })
                    val collector = launch {
                        flow.collect { frame ->
                            if (sessionId != targetSid) return@collect
                            if (frame.str("type") == "rows") {
                                val arr = frame["jobs"] as? JsonArray ?: JsonArray(emptyList())
                                val liveJobs = arr.mapNotNull { el ->
                                    val o = el as? JsonObject ?: return@mapNotNull null
                                    val st = o.str("status") ?: return@mapNotNull null
                                    if (st != "running" && st != "stopping") return@mapNotNull null
                                    val jid = o.str("id") ?: return@mapNotNull null
                                    RunningCommandItem(
                                        id = jid,
                                        label = o.str("label")?.takeIf { it.isNotBlank() } ?: o.str("kind") ?: jid,
                                        progress = o.str("progress").orEmpty(),
                                        source = "job",
                                        stopping = st == "stopping",
                                    )
                                }
                                _jobsFlow.value = liveJobs
                                publishRunningCommands()
                            }
                        }
                    }
                    end.await()
                    collector.cancel()
                }
                if (res.isFailure) delay(2_000) else delay(800)
            }
        }
    }

    /** 中断单个 DSH 外部后台作业（`job/kill`）。 */
    suspend fun killJob(jobId: String): Result<String> = withContext(Dispatchers.IO) {
        val sid = sessionId
        if (sid.isBlank() || jobId.isBlank() || !::rpc.isInitialized) {
            return@withContext Result.failure(IllegalStateException("会话未就绪"))
        }
        _jobsFlow.value = _jobsFlow.value.map { if (it.id == jobId) it.copy(stopping = true) else it }
        publishRunningCommands()
        runCatching {
            val res = rpc.call("job/kill", buildJsonObject {
                put("request", buildJsonObject {
                    put("sessionId", sid)
                    put("jobId", jobId)
                })
            })
            res.str("outcome") ?: "requested"
        }.onFailure {
            _jobsFlow.value = _jobsFlow.value.map { if (it.id == jobId) it.copy(stopping = false) else it }
            publishRunningCommands()
        }
    }

    /**
     * 增量事件后延迟落盘（合并 2s 内的多次变更）。
     *
     * 不能每帧都写：流式回复每秒几十帧，整份 JSON 重写会拖慢主流程。
     * 关闭/切会话时 [saveCache] 会立即写一次，保证不丢。
     */
    private fun scheduleCacheSave() {
        val sid = sessionId
        if (sid.isBlank() || cacheSavePending.getAndSet(true)) return
        scope.launch {
            kotlinx.coroutines.delay(2000)
            cacheSavePending.set(false)
            // 2 秒内切了会话：旧会话已经在 openSession 里存过；这里再存只会把当前（新）会话的状态
            // 误记到旧调度上，直接跳过。
            if (sid == sessionId) runCatching { saveCache() }
        }
    }

    private val cacheSavePending = AtomicBoolean(false)

    val hasSshHost: Boolean get() = tunnel != null

    /** 通过网关系统信息接口获取宿主机实时系统信息（CPU / 内存 / 磁盘 / 启动时间）。 */
    suspend fun fetchGatewaySystemStats(diskPath: String? = null): Result<com.dsh.remote.ui.screens.chat.DeviceSystemStats> =
        BotModeClient(rpc).fetchSystemInfo(diskPath)

    fun close() {
        stopAccountRelay()
        saveCache()
        sessionClosed = true
        clearLocalFirstIntents()
        followRecoveryJob?.cancel()
        usageRefreshJob?.cancel()
        followJobs.forEach { it.cancel() }
        e2eSession?.onSessionRebound = null
        if (::mux.isInitialized) mux.close()
        tunnel?.close()
        _muxState.value = DshMux.State.CLOSED
        _status.value = "closed"
        scope.cancel()
    }

    @Volatile private var eventsWatching = false
    @Volatile private var watchingReconnect = false
    @Volatile private var workspaceWatching = AtomicBoolean(false)
    @Volatile private var sessionClosed = false

    // ------------------------------------------------------------- follow 事件路由

    private suspend fun onFollowItem(item: JsonObject, sid: String) {
        // 旧会话的流末尾仍可能送出一帧（取消是协作式的，handle 内可能没有挂起点）：
        // 任何写入 transcript / 投影 / 缓存之前先核对会话归属。
        if (sid != sessionId) return
        lastFollowItemAt = System.currentTimeMillis()
        val vType = item.str("type") ?: ""
        when (vType) {
            "snapshot" -> {
                val events = item["records"]?.let { r ->
                    (r as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("event") as? JsonObject }
                } ?: emptyList()
                val cursor = item.str("cursor")?.toIntOrNull() ?: -1
                val hasMore = item.str("hasMore") == "true"
                val cwd = (item["header"] as? JsonObject).str("cwd") ?: ""
                if (cwd.isNotBlank()) sessionCwd = cwd
                val evs = events.map { e ->
                    ChatTranscript.Event(
                        seq = e.int("seq") ?: 0,
                        type = e.str("type") ?: "",
                        time = e.long("time") ?: 0L,
                        data = e["data"] as? JsonObject ?: JsonObject(emptyMap()),
                    )
                }
                // 恢复 snapshot 中正在进行的流式 attempt（重进会话时正在生成的回复）
                val active = (item["assistantStream"] as? JsonObject)?.get("activeAttempt") as? JsonObject
                val attemptId = active.str("attemptId")
                val chunks = mutableListOf<Pair<Int, ChatTranscript.StreamChunk>>()
                (active?.get("chunks") as? JsonArray)?.forEachIndexed { i, c ->
                    val chunkObj = c as? JsonObject ?: return@forEachIndexed
                    val idx = chunkObj.int("index") ?: i
                    chunks += idx to ChatTranscript.parseChunk(chunkObj)
                }
                val prevSeedCursor = transcript.seedCursor
                // 若远端 cursor 比本地缓存 cursor 还小（如会话被分叉重置），强制全量覆盖以防残留陈旧行
                val effectiveMerge = followMergesCache && (prevSeedCursor < 0 || cursor < 0 || cursor >= prevSeedCursor)
                transcript.applySnapshot(
                    evs, cursor, hasMore, cwd,
                    isResync = effectiveMerge,
                    activeAttemptId = attemptId,
                    activeTurn = active.int("turn") ?: 0,
                    activeStep = active.int("step") ?: 0,
                    activeChunks = chunks,
                )
                // 重连/resync 首帧会把刚发出去的 user/message 随 snapshot 重放，
                // 必须同步清掉对应的乐观气泡，否则同一条消息会显示两遍。
                reconcileOptimisticFromSnapshot(evs)
                // 增量合并时自动检测并补齐断线期间可能超出 follow 窗口的缺口（Gap Filling）
                val minSnapSeq = evs.minOfOrNull { it.seq } ?: -1
                if (effectiveMerge && prevSeedCursor > 0 && minSnapSeq > prevSeedCursor + 1) {
                    val gapSize = (minSnapSeq - prevSeedCursor).coerceIn(10, 300)
                    val targetSid = sessionId
                    scope.launch {
                        fetchHistoryPage(targetSid, beforeSeq = minSnapSeq, limit = gapSize)
                    }
                }
                // 首帧 snapshot 自带 projections 基线：立刻同步卡片/todos/统计/权限，
                // 并从 snapshot 中的未结束 ask_user_question / propose_action 工具调用重建阻塞式交互卡片
                ((item["projections"] as? JsonObject)?.get("values") as? JsonObject)?.let { values ->
                    applyProjectionValues(values, partial = false, fromSnapshot = true)
                }
                rebuildUnresolvedToolCardsFromTranscript()
                // 将快照中已有的阻塞式工具卡片记为已见，避免切回历史会话时反复触发旧卡片通知
                for (cid in toolCards.keys) notifiedCardIds.add(cid)
                publishApprovals()
                publishRunningCommands()
                if (sid != sessionId) return
                emitItemsChanged(force = true)
                saveCache()
            }
            "event" -> {
                val ev = item["event"] as? JsonObject ?: return
                val e = ChatTranscript.Event(
                    seq = ev.int("seq") ?: 0,
                    type = ev.str("type") ?: "",
                    time = ev.long("time") ?: 0L,
                    data = ev["data"] as? JsonObject ?: JsonObject(emptyMap()),
                )
                transcript.applyEvent(e)
                // 流体云：维护当前会话最新动作与运行锚点（仅关心工具/回合事件）
                if (e.type == "tool/call" || e.type == "turn/start" || e.type == "turn/end") {
                    updateIslandActivity(e)
                }
                // 运行命令列表只受工具/回合事件影响；普通文本与思考 delta 不扫描历史。
                if (e.type == "tool/call" || e.type == "tool/result" ||
                    e.type == "turn/start" || e.type == "turn/end"
                ) {
                    publishRunningCommands()
                }
                if (e.type == "turn/start") {
                    activeTurnEpoch += 1
                    cancelSuppressUntilMs = 0L
                    clearFailedNotices(beforeTimeMillis = if (e.time > 0L) e.time else System.currentTimeMillis())
                    if (sessionId.isNotBlank()) {
                        erroredSessionIds.remove(sessionId)
                        unreadCompletedSessionIds.remove(sessionId)
                    }
                }
                if (e.type == "turn/end") {
                    activeTurnEpoch += 1
                    cancelSuppressUntilMs = 0L
                    if (sessionId.isNotBlank()) {
                        clearStaleWaterfalls(sessionId)
                    }
                    reconcileOptimisticAfterTurnEnd()
                    val reason = e.data["reason"] as? JsonObject
                    val kind = reason.str("kind") ?: "completed"
                    if (sessionId.isNotBlank()) {
                        lastEndedAtBySession[sessionId] = if (e.time > 0L) e.time else System.currentTimeMillis()
                        if (kind == "error" || kind == "aborted" || kind == "interrupted") {
                            erroredSessionIds.add(sessionId)
                        } else {
                            erroredSessionIds.remove(sessionId)
                        }
                        _catalogDirty.tryEmit(Unit)
                        val nowTurn = System.currentTimeMillis()
                        lastTurnOutcomeNotifiedAt[sessionId] = nowTurn
                        when (kind) {
                            "completed" -> {
                                val preview = transcript.items()
                                    .lastOrNull { it.kind == ChatTranscript.Kind.Assistant && it.text.isNotBlank() }
                                    ?.text?.replace(Regex("\\s+"), " ")?.trim()?.take(90)
                                    .orEmpty()
                                emitNotification(
                                    kind = NotificationEventKind.COMPLETED,
                                    sid = sessionId,
                                    title = "任务已完成",
                                    body = preview.ifBlank { "AI 已完成本轮回复，点击查看详情" },
                                    dedupKey = "turn:$sessionId:${e.seq}",
                                )
                            }
                            "max-tokens" -> {
                                emitNotification(
                                    kind = NotificationEventKind.COMPLETED,
                                    sid = sessionId,
                                    title = "任务完成（输出达上限）",
                                    body = "回答已达到最大输出上限，发送「继续」可接着输出。",
                                    dedupKey = "turn:$sessionId:${e.seq}",
                                )
                            }
                            "aborted", "interrupted", "blocked" -> {
                                val inner = reason?.get("reason") as? JsonObject
                                val body = when {
                                    kind == "aborted" && inner.str("kind") == "hook" &&
                                        inner.str("reason") == "deepseek-account/signed-out" ->
                                        "任务因退出 DeepSeek 登录而中断。"
                                    kind == "interrupted" ->
                                        "任务已中断（DSH 进程在完成前退出，请检查执行状态）"
                                    kind == "blocked" ->
                                        "本轮任务已被阻塞，请查看会话详情"
                                    else ->
                                        "任务已停止/中断"
                                }
                                emitNotification(
                                    kind = NotificationEventKind.INTERRUPTED,
                                    sid = sessionId,
                                    title = "任务已中断",
                                    body = body,
                                    dedupKey = "turn:$sessionId:${e.seq}",
                                )
                            }
                            "error" -> {
                                val err = reason?.get("error") as? JsonObject
                                val code = err.str("code").orEmpty()
                                val msg = when (code) {
                                    "AUTH" -> "API 密钥无效"
                                    "QUOTA", "ACCOUNT_QUOTA" -> "当前请求的额度已用尽"
                                    "ACCOUNT_SIGN_IN_REQUIRED" -> "请先登录 DeepSeek，并确认请求地址支持账号认证。"
                                    "ACCOUNT_SIGNED_OUT" -> "任务已因退出 DeepSeek 登录而停止。"
                                    else -> err.str("message") ?: err?.toString() ?: "未知错误"
                                }
                                val body = if (code.isNotBlank() && code != "AUTH") "$msg（$code）" else msg
                                emitNotification(
                                    kind = NotificationEventKind.ERROR,
                                    sid = sessionId,
                                    title = "任务运行报错",
                                    body = body,
                                    dedupKey = "turn:$sessionId:${e.seq}",
                                )
                            }
                        }
                    }
                }
                // follow 回灌真实用户消息 → 移除对应的乐观项与本地队列占位（避免同一句显示两遍）
                if (e.type == "user/message" &&
                    ((e.data["source"] as? JsonObject)?.str("kind") ?: "user") == "user"
                ) {
                    val mText = mdTextOf(e.data)
                    val mImgs = mdImageCountOf(e.data)
                    val mFiles = mdFileCountOf(e.data)
                    val mRpcId = (e.data["source"] as? JsonObject)?.str("rpcId")
                    val removedOptimistic = confirmOptimistic(mText, mImgs, mFiles, mRpcId.orEmpty(), e.time, e.seq)
                    if (removedOptimistic) emitItemsChanged(force = true)
                    val removedPending = if (!mRpcId.isNullOrBlank()) {
                        pendingQueueSubmissions.removeAll { p -> p.requestId == mRpcId }
                    } else {
                        val mClean = normalizeUserTextForMatch(mText)
                        val candidates = pendingQueueSubmissions.filter { p ->
                            normalizeUserTextForMatch(p.text) == mClean && p.imageCount == mImgs && p.fileCount == mFiles
                        }
                        if (candidates.size == 1) pendingQueueSubmissions.remove(candidates.single()) else false
                    }
                    if (removedPending) publishQueue()
                }
                if (e.type == "agent/inbox/spliced" || e.type == "agent/inbox/claimed") {
                    scheduleCardsRefresh(sid, immediate = true)
                }
                // 卡片事件：投影 + 工具行双通道。
                // 投影（userQuestions/actionCards）只收录 timed 版 ask_user_question，
                // 普通阻塞版只出现在 tool/call 里 —— 所以必须同时从事件里构建卡片。
                var interactiveCardEvent = false
                if (e.type == "tool/call") {
                    val name = e.data.str("name") ?: ""
                    if (name == "ask_user_question" || name == "propose_action") {
                        interactiveCardEvent = true
                        android.util.Log.i("DshCards", "tool/call name=$name args=${e.data.str("arguments")?.take(600)}")
                        onCardToolCall(e)
                        emitItemsChanged(force = true)
                        saveCache()
                    }
                }
                if (e.type == "tool/result" || e.type == "turn/end") {
                    rebuildUnresolvedToolCardsFromTranscript()
                }
                val isUserQuestionReply = e.type == "user/message" &&
                    (e.data["source"] as? JsonObject)?.str("kind") == "user-question-reply"
                if (e.type == "tool/call" || e.type == "tool/result" || isUserQuestionReply) {
                    // 异步节流刷新投影：避免在 follow 流 collect 协程内同步阻塞等待 HTTP 30s 超时
                    scheduleCardsRefresh(sid, immediate = interactiveCardEvent || isUserQuestionReply)
                }
                // 命令/skill 目录变更事件：/skills import、插件启用、预设切换后立刻让浮层数据失效，
                // 下一次打开 `/` 浮层（或下一次发送分派）就拿到最新目录，不用重连。
                if (e.type == "agent-preset/selected" || e.type == "commands/change" ||
                    e.type == "plugin-manager/changed" || e.type == "skills/changed"
                ) {
                    invalidateSlashCatalog()
                    scope.launch { runCatching { refreshSlashCatalog(force = true) } }
                }
                if (sid != sessionId) return
                emitItemsChanged(
                    force = e.type == "deliverables/presented" ||
                        e.type == "workspace/changes" ||
                        e.type == "turn/end",
                )
                // 增量事件到达即落盘：下次打开会话时 cursor 已经追上，可直接跳过同步。
                // 用节流避免每个 token 都写文件（见 scheduleCacheSave）。
                scheduleCacheSave()
            }
            "assistant-stream" -> {
                val frame = item["frame"] as? JsonObject ?: return
                val attemptId = frame.str("attemptId") ?: return
                val turn = frame.int("turn") ?: 0
                val step = frame.int("step") ?: 0
                when (frame.str("type")) {
                    "start" -> {
                        displayQueue.clear()
                        displayAttemptId = attemptId
                        transcript.applyStreamStarted(attemptId, turn, step)
                        emitItemsChanged()
                    }
                    "chunk" -> {
                        val chunk = ChatTranscript.parseChunk(frame)
                        if (transcript.applyChunk(attemptId, chunk.seqIndex, chunk)) {
                            when (chunk.type) {
                                "text-delta" -> {
                                    // 接收端全量累积已完成，这里只入显示队列，不直接推 UI。
                                    displayAttemptId = attemptId
                                    displayQueue.enqueue(chunk.text)
                                }
                                "block-start", "block-end", "tool-call-delta", "reasoning-delta" -> {
                                    // 状态类帧立即放行（不参与匀速化），保证思考块/工具轨迹不延迟。
                                    displayQueue.enqueueUrgent()
                                }
                            }
                            // 流式 tool-call-delta / block-start 仍处于 STREAMING 态，不是实际 RUNNING 的外部 Shell，
                            // 无需在此扫描全量 transcript（等 tool/call 或 tool/result 落定再刷新运行命令）。
                            // 只标记脏，不 force：文本帧等显示泵按节拍吐，避免每帧一次重组。
                            if (chunk.type != "text-delta") emitItemsChanged()
                        }
                    }
                    "end" -> {
                        val outcome = frame["outcome"] as? JsonObject
                        val committed = outcome.str("kind") == "committed"
                        val cseq = outcome.int("seq")
                        transcript.applyStreamEnded(attemptId, committed, cseq)
                        // 不在这里一次性 settle：让显示泵把队列按节拍吐空后再放开，
                        // 避免 end 帧一来就把积压 token 整段"跳"出来（那还是顿挫）。
                        // 队列吐空且 run 结束的条件在 startRenderPump 里统一处理。
                        publishRunningCommands()
                        emitItemsChanged(force = true)
                    }
                }
            }
            "session/status" -> {
                transcript.applyStatus(item.str("running") == "true")
                emitItemsChanged()
            }
        }
    }

    /** 渲染脏标记：非流式变化只置位，零开销。 */
    private val itemsDirty = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 流式显示队列：接收端全量入队，显示端按帧匀速吐出（解耦「到得不匀」）。 */
    private val displayQueue = StreamDisplayQueue()
    /** 当前正在匀速吐字的 attemptId；end/force 时结算。 */
    @Volatile private var displayAttemptId: String? = null

    /**
     * 双速渲染泵：
     * - 流式期间：每 16ms（≈60fps）从 [displayQueue] 取一帧，推进 transcript 的显示上限并发一帧 UI。
     *   队列越长吐得越快（>200 加速追赶，<50 放慢），保证到达不均时显示依然匀速。
     * - 非流式：沿用 [itemsDirty] 脏标记；force 事件（工具/状态/settle）立即刷新一次。
     *
     * 关键：接收端 applyChunk 只做「全量累积 + 入队」，绝不直接推 UI；
     * UI 只在显示泵里以固定节拍变化 —— 这就是「不顿挫」的核心。
     */
    private fun startRenderPump() {
        if (renderPumpStarted.getAndSet(true)) return
        scope.launch {
            while (!sessionClosed) {
                kotlinx.coroutines.delay(16)
                if (sessionClosed) break
                val attempt = displayAttemptId
                var displayChanged = false
                if (attempt != null) {
                    val frame = displayQueue.drainFrame()
                    if (frame.text.isNotEmpty()) {
                        displayChanged = transcript.advanceDisplay(attempt, frame.text.length)
                    }
                    if (frame.urgent) displayChanged = true
                }
                val dirty = itemsDirty.getAndSet(false)
                if (displayChanged || dirty) {
                    runCatching { _itemsFlow.value = mergedItems() }
                }
                // 流结束且队列吐空：结算，放开全部文本，避免最后一个字卡在队列里。
                if (attempt != null && displayQueue.isEmpty && !transcript.running) {
                    transcript.settleDisplay(attempt)
                    displayAttemptId = null
                    runCatching { _itemsFlow.value = mergedItems() }
                }
            }
        }
    }

    private val renderPumpStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    private val deliverablesRefreshRunning = AtomicBoolean(false)
    private val deliverablesRefreshImmediate = AtomicBoolean(false)

    /**
     * 节流/单飞异步归约交付产物：避免每条 `tool/result` 都在 `emitItemsChanged` 内同步锁表拷贝全量事件。
     * `deliverables/presented`、`workspace/changes`、`turn/end` 及首帧快照走 `immediate = true` 立刻刷新。
     */
    private fun refreshDeliverablesIfChanged(immediate: Boolean = false) {
        val ver = transcript.deliverablesVersion
        if (ver == lastDeliverablesVersion) return
        if (immediate) deliverablesRefreshImmediate.set(true)
        if (!deliverablesRefreshRunning.compareAndSet(false, true)) return
        val targetSid = sessionId
        scope.launch {
            try {
                while (!sessionClosed && sessionId == targetSid) {
                    val runNow = deliverablesRefreshImmediate.getAndSet(false)
                    if (!runNow) kotlinx.coroutines.delay(350)
                    if (sessionClosed || sessionId != targetSid) break
                    val curVer = transcript.deliverablesVersion
                    if (curVer == lastDeliverablesVersion) break
                    lastDeliverablesVersion = curVer
                    val next = DshDeliverables.reduceFromEvents(transcript.rawEventsSnapshot())
                    if (sessionId != targetSid) break
                    _deliverablesFlow.value = next
                    val cached = _changesSummaryFlow.value
                    for (td in next.values) {
                        val seq = td.changesSeq ?: continue
                        if (!cached.containsKey(seq) && !pendingSummarySeqs.contains(seq)) {
                            scope.launch { fetchChangesSummary(seq) }
                        }
                    }
                }
            } finally {
                deliverablesRefreshRunning.set(false)
                if (!sessionClosed && sessionId == targetSid && transcript.deliverablesVersion != lastDeliverablesVersion) {
                    refreshDeliverablesIfChanged(immediate = false)
                }
            }
        }
    }

    /**
     * 标记 items 已变化（非阻塞：只置位，不做任何计算/发射）。
     * force=true 立即刷新一次（settle / turn-end 等关键节点，保证不延迟）。
     */
    private fun emitItemsChanged(force: Boolean = false) {
        if (sessionClosed) return
        val suppressRun = transcript.running && System.currentTimeMillis() < cancelSuppressUntilMs
        if (!suppressRun) {
            _runningFlow.value = transcript.running
            _turnStartTimeFlow.value = transcript.activeTurnStartTime
        }
        refreshDeliverablesIfChanged(immediate = force)
        itemsDirty.set(true)
        if (force) {
            itemsDirty.set(false)
            _itemsFlow.value = mergedItems()
        }
    }

    companion object {
        /** 终止请求在途期间的本地状态抑制时长（覆盖 15s session/cancel 超时，防止 5s 回弹）。 */
        internal const val CANCEL_SUPPRESS_INFLIGHT_MS = 16_000L
        /** 终止请求成功后等待 turn/end 到来的本地缓冲时长。 */
        internal const val CANCEL_SUPPRESS_SETTLE_MS = 5_000L

        /** 交付文件分段下载的单窗口字节数：1 MiB，低于 Host `workspaceFiles` 默认 maxBytes（2 MiB）。 */
        internal const val DOWNLOAD_CHUNK_BYTES = 1024L * 1024L

        /** 按 [DOWNLOAD_CHUNK_BYTES] 把 [total] 字节切成 (offset, length) 窗口，末段按剩余字节截断。 */
        internal fun downloadChunkRanges(total: Long): List<Pair<Long, Long>> {
            if (total <= 0L) return emptyList()
            val ranges = ArrayList<Pair<Long, Long>>(((total + DOWNLOAD_CHUNK_BYTES - 1) / DOWNLOAD_CHUNK_BYTES).toInt())
            var offset = 0L
            while (offset < total) {
                val len = minOf(DOWNLOAD_CHUNK_BYTES, total - offset)
                ranges.add(offset to len)
                offset += len
            }
            return ranges
        }

        internal const val MODEL_CATALOG_V3 = "models/catalog"
        internal const val MODEL_CATALOG_LEGACY = "session/modelCatalog"

        /** 返回模型目录 RPC 候选端点顺序：先尝试当前偏好端点，404 时再尝试另一版本端点。 */
        internal fun modelCatalogCandidates(preferred: String): List<String> =
            if (preferred == MODEL_CATALOG_LEGACY) {
                listOf(MODEL_CATALOG_LEGACY, MODEL_CATALOG_V3)
            } else {
                listOf(MODEL_CATALOG_V3, MODEL_CATALOG_LEGACY)
            }

        /** 判断 RPC 失败是否属于服务端未注册该端点的 HTTP 404 错误。 */
        internal fun isHttp404Error(error: Throwable): Boolean {
            val msg = error.message.orEmpty()
            return msg.contains("HTTP 404", ignoreCase = true) ||
                (msg.contains("404") && msg.contains("not found", ignoreCase = true))
        }

        /**
         * DSH 内置预设 id。网关 `agentPresets/list` 不区分内置/自定义，
         * 这里只用于选择器上的「自定义」徽标，不参与可用性判断。
         */
        internal val BUILT_IN_AGENT_PRESET_IDS = setOf("standard", "ptc", "minimal", "cordis")

        /**
         * 构造本地乐观发送行（用户气泡或失败提示）。
         *
         * 必须使用 `seq = -1`（与流式草稿一致，表示尚未分配服务端序号）：
         * 旧实现写死 `seq = Int.MAX_VALUE`，导致 `saveCache()` 的 `seq >= 0` 过滤将其误当 durable 行落盘，
         * 重开会话后在 `mergeById` 的 `TreeMap` 中永远排在所有真实消息末尾，变成压在最新消息下的死气泡。
         */
        internal fun buildOptimisticChatItem(
            localKey: String,
            text: String,
            images: Int,
            files: Int,
            attachments: List<MessageAttachment>,
            requestId: String,
            failed: String?,
        ): ChatTranscript.ChatItem = if (failed != null) {
            ChatTranscript.ChatItem(
                kind = ChatTranscript.Kind.Notice,
                seq = -1,
                key = localKey,
                text = "⚠ 发送失败：$failed（可重新输入）",
                optimistic = true,
                localKey = localKey,
                sendFailed = true,
            )
        } else {
            ChatTranscript.ChatItem(
                kind = ChatTranscript.Kind.User,
                seq = -1,
                key = localKey,
                text = text,
                images = images,
                files = files,
                attachments = attachments,
                optimistic = true,
                localKey = localKey,
                rpcId = requestId,
            )
        }

        /**
         * 渲染兜底去重：当真实 user 行（来自 follow snapshot/增量）已携带某 requestId 时，
         * 抑制同 requestId 的乐观气泡，避免网关卡顿重连时同一条消息显示成两条。
         * 发送失败提示（failed != null）始终保留，方便用户重试。
         */
        internal fun shouldSuppressOptimistic(
            failed: String?,
            requestId: String,
            confirmedRpcIds: Set<String>,
        ): Boolean = failed == null && requestId.isNotBlank() && requestId in confirmedRpcIds

        /**
         * 乐观气泡是否该从聊天流里隐藏（不代表这条消息不存在，只代表“不该由聊天流画它”）。
         * 四类互斥来源：孤儿（服务端没有这条，原文已回填输入框）/ 已回灌真实行 /
         * 仍在服务端 inbox / 仍在本地队列占位。失败提示（failed）始终保留，方便用户重试。
         */
        /**
         * 「发送失败」提示是否必须撤下：真实 user 行已经带着同一个 requestId 回灌了。
         *
         * 现场（手机截图）：带 2 张图的消息已被 Host 收下并起跑 turn 8，
         * 同一 attempt 的 RPC 在挂起期间被「会话已切换」打断 → 又补一条
         * 「⚠ 发送失败：会话已切换，消息未发送（可重新输入）」，底部出现气泡 + 红条两条自相矛盾的行。
         */
        internal fun shouldClearFailedNotice(failedRequestId: String, deliveredRpcId: String): Boolean =
            failedRequestId.isNotBlank() && failedRequestId == deliveredRpcId

        /**
         * 是否可以判定“服务端根本没执行这条消息”（孤儿）。
         *
         * 四个条件必须同时成立，缺一个就是误杀：
         * `delivered=false`（没有落地证据）、`running=false`（会话真的停了）、
         * `inInbox=false`（投影里也没有它）、`projectionsFresh=true`（这次投影确实刷成功）。
         * 缺了 `running` 这条就是手机现场那个 bug：消息刚被 claim 进回合、user/message 还没回灌，
         * 被当成“排队消息未被执行”，原文又塞回输入框 + 弹一条提示。
         */
        internal fun shouldDeclareOrphan(
            delivered: Boolean,
            running: Boolean,
            inInbox: Boolean,
            projectionsFresh: Boolean,
        ): Boolean = !delivered && !running && !inInbox && projectionsFresh

        /**
         * 排队占位是否该从 Dock 上撤掉。
         *
         * 撤的条件只有两种：真实行已经落地（占位纯属重复）；
         * 或者会话已不在运行 + 投影刷新成功且 inbox 里没有它（服务端既没收下也没留下）。
         * 其余一律保留 —— 宁可多显示一条正在排队的，也不能把用户真在排队的消息抹掉。
         */
        internal fun shouldSweepQueueEntry(
            confirmed: Boolean,
            running: Boolean,
            projectionsFresh: Boolean,
            inInbox: Boolean,
        ): Boolean {
            if (confirmed) return true
            if (running) return false
            return projectionsFresh && !inInbox
        }

        internal fun shouldHideOptimistic(
            failed: String?,
            orphaned: Boolean,
            requestId: String,
            confirmedRpcIds: Set<String>,
            queuedRpcIds: Set<String>,
            pendingIds: Set<String>,
            confirmedByContent: Boolean = false,
        ): Boolean {
            if (orphaned) return true
            if (failed == null && confirmedByContent) return true
            if (failed == null && requestId.isNotBlank()) {
                if (requestId in confirmedRpcIds) return true
                if (requestId in queuedRpcIds) return true
                if (requestId in pendingIds) return true
            }
            return false
        }

        /** 归一化用户文本用于乐观气泡配对：剥离 Host/Memory Hub 注入的 `<scene-navigation>`、`<relevant-memories>` 等前缀标签。 */
        internal fun normalizeUserTextForMatch(raw: String): String =
            com.dsh.remote.ui.md.InjectedContext.strip(raw).trim()

        /** 真实用户行是否能证明本次发送已落地；优先用服务端 seq 基线（免疫手机/宿主机时钟偏移），否则走时间门槛保护“同文案再次发送”。 */
        internal fun isMatchingDeliveredUser(
            item: ChatTranscript.ChatItem,
            text: String,
            images: Int,
            files: Int,
            sentAtMillis: Long,
            requestId: String,
            baselineMaxSeq: Int = Int.MIN_VALUE,
        ): Boolean {
            if (item.kind != ChatTranscript.Kind.User || item.optimistic) return false
            // 双方都有非空身份时身份优先：不同 requestId 的同文案消息绝不能互相配对。
            // 若乐观项本身没有 requestId（例如 BOT 模式的 showBotOptimistic），则允许按剥离记忆标签后的内容匹配。
            if (requestId.isNotBlank() && item.rpcId.isNotBlank()) return item.rpcId == requestId
            // 旧缓存可能漏了 rpcId 字段，但稳定 key 仍保留完整身份。
            if (requestId.isNotBlank() && item.key == "u:$requestId") return true
            if (normalizeUserTextForMatch(item.text) != normalizeUserTextForMatch(text) ||
                item.images != images ||
                item.files != files
            ) {
                return false
            }
            if (baselineMaxSeq >= 0 && item.seq >= 0) {
                return item.seq > baselineMaxSeq
            }
            return item.time > 0L && item.time >= sentAtMillis - 5_000L
        }

        /** 工作区三种默认权限预设（简体中文）。 */
        val defaultPermissionOptions: List<PermissionOption> = listOf(
            PermissionOption("read-only", "只读访问", "只能读取工作区文件，不能修改文件或执行命令"),
            PermissionOption("workspace-write", "工作区内修改", "可在工作区内读写文件并执行命令"),
            PermissionOption("danger-full-access", "完全权限", "允许读写全部文件及执行任意命令"),
        )

        /** 将服务端返回的权限预设本地化为简体中文名称与描述。 */
        fun localizePermissionOption(
            value: String,
            rawName: String? = null,
            rawDescription: String? = null,
        ): PermissionOption = when (value) {
            "read-only" -> PermissionOption(
                value = value,
                name = "只读访问",
                description = "只能读取工作区文件，不能修改文件或执行命令",
            )
            "workspace-write" -> PermissionOption(
                value = value,
                name = "工作区内修改",
                description = "可在工作区内读写文件并执行命令",
            )
            "danger-full-access" -> PermissionOption(
                value = value,
                name = "完全权限",
                description = "允许读写全部文件及执行任意命令",
            )
            "auto" -> PermissionOption(
                value = value,
                name = "自动审批",
                description = "按风险策略自动审批高风险操作",
            )
            "custom" -> PermissionOption(
                value = value,
                name = "自定义",
                description = "使用自定义沙箱与审批策略",
            )
            else -> PermissionOption(
                value = value,
                name = rawName?.takeIf { it.isNotBlank() } ?: value,
                description = rawDescription.orEmpty(),
            )
        }

        /** 归一化权限列表：若为空则返回工作区三种中文默认模式。 */
        fun localizePermissionOptions(options: List<PermissionOption>): List<PermissionOption> =
            if (options.isEmpty()) defaultPermissionOptions
            else options.map { localizePermissionOption(it.value, it.name, it.description) }

        /** DSH `dsh-official-bundles/src/plugin-manager.ts`：不对外展示的底层应用宿主包。 */
        val HIDDEN_BUNDLES: Set<String> = setOf(
            "@deepseek-ai/dsh-base",
            "@deepseek-ai/dsh-web-app",
            "@deepseek-ai/dsh-headless",
            "@deepseek-ai/dsh-sdk-app",
            "@deepseek-ai/dsh-acp-app",
            "@deepseek-ai/dsh-sdk-minimal",
            "@deepseek-ai/dsh-experimental-terminal-bundle",
            "@deepseek-ai/dsh-experimental-tool-worktree",
        )

        /** DSH `PluginManagerPage.tsx`：默认优先展示的官方实验性扩展包。 */
        val EXTENSION_BUNDLES: List<String> = listOf(
            "@deepseek-ai/dsh-experimental-voice-input-bundle",
            "@deepseek-ai/dsh-experimental-plugin-market-bundle",
            "@deepseek-ai/dsh-experimental-auto-review",
        )

        /** DSH `dsh-official-bundles`：点击「更多」后展开的官方可选扩展包（未启用时默认在主列表收起）。 */
        val MORE_BUNDLES: List<String> = listOf(
            "@deepseek-ai/dsh-personalized-recommendations",
            "@deepseek-ai/dsh-experimental-inspector-profile",
            "@deepseek-ai/dsh-cua-bundle",
            "@deepseek-ai/dsh-experimental-cot-translation-bundle",
            "@deepseek-ai/dsh-experimental-session-search",
            "@deepseek-ai/dsh-experimental-session-titles-bundle",
            "@deepseek-ai/dsh-experimental-badge-skill-bundle",
            "@deepseek-ai/dsh-experimental-ralph-bundle",
            "@deepseek-ai/dsh-deepseek-chat-import",
            "@deepseek-ai/dsh-subagent-codex",
            "@deepseek-ai/dsh-subagent-claude-code",
            "@deepseek-ai/dsh-subagent-claude",
            "@deepseek-ai/dsh-experimental-mcp",
            "@deepseek-ai/dsh-experimental-browser-agent",
        )

        private val OFFICIAL_BUNDLE_ZH_TITLES: Map<String, Pair<String, String>> = mapOf(
            "@deepseek-ai/dsh-experimental-voice-input-bundle" to (
                "语音输入" to "使用本地 SenseVoice 模型将麦克风语音转写到输入框中"
            ),
            "@deepseek-ai/dsh-experimental-plugin-market-bundle" to (
                "自定义插件索引" to "浏览自定义插件索引，在确认后安装其中列出的包。"
            ),
            "@deepseek-ai/dsh-experimental-auto-review" to (
                "自动审批审查" to "开启智能模式（自动审批），使用大模型评估工具调用风险，自动放行安全操作并拦截高危操作。"
            ),
            "@deepseek-ai/dsh-subagent-codex" to (
                "Codex 子智能体" to "使用 Codex 原生认证和设置委派单个任务。"
            ),
            "@deepseek-ai/dsh-subagent-claude-code" to (
                "Claude Code 子智能体" to "使用 Claude Code 原生认证和设置委派单个任务。"
            ),
            "@deepseek-ai/dsh-subagent-claude" to (
                "Claude Code 子智能体" to "使用 Claude Code 原生认证和设置委派单个任务。"
            ),
            "@deepseek-ai/dsh-experimental-mcp" to (
                "MCP" to "连接外部 Model Context Protocol (MCP) 工具与资源服务器。"
            ),
            "@deepseek-ai/dsh-experimental-browser-agent" to (
                "浏览器智能体" to "赋予 Agent 自动控制与浏览网页的能力。"
            ),
        )

        /** 解析 DSH `LocalizedText`（既可能是纯字符串，也可能是 `{ "zh": "...", "en": "..." }` 对象）。 */
        fun resolveLocalizedText(
            el: kotlinx.serialization.json.JsonElement?,
            preferZh: Boolean = true,
        ): String {
            if (el == null) return ""
            if (el is JsonPrimitive) {
                return el.content.takeIf { it != "null" }.orEmpty().trim()
            }
            if (el is JsonObject) {
                val keys = if (preferZh) {
                    listOf("zh-CN", "zh-Hans", "zh", "en", "en-US")
                } else {
                    listOf("en", "en-US", "zh-CN", "zh-Hans", "zh")
                }
                for (k in keys) {
                    val v = (el[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
                    if (v != null) return v.trim()
                }
                for ((_, v) in el) {
                    val s = (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
                    if (s != null) return s.trim()
                }
            }
            return ""
        }

        /**
         * 解析 `pluginManager/listBundles` 返回的 `BundleInfo[]`（同时兼容旧字典/数组格式），
         * 1:1 复刻 DSH `PluginManagerPage.tsx` 的可见性过滤、官方实验包排序与用户已安装插件分组。
         */
        fun parsePluginBundles(raw: kotlinx.serialization.json.JsonElement): PluginBundlesResult {
            fun JsonObject.strVal(k: String): String? =
                (this[k] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() && it != "null" }
            fun JsonObject.boolVal(k: String): Boolean? =
                (this[k] as? JsonPrimitive)?.let { p ->
                    p.booleanOrNull ?: when (p.content) {
                        "true" -> true
                        "false" -> false
                        else -> null
                    }
                }

            fun parseRow(o: JsonObject, fallbackId: String? = null): UserPluginItem? {
                val id = o.strVal("name") ?: o.strVal("id") ?: o.strVal("packageName") ?: fallbackId ?: return null
                if (id in HIDDEN_BUNDLES) return null
                val official = o.boolVal("official") ?: id.startsWith("@deepseek-ai/")
                val enabled = o.boolVal("enabled") ?: true
                val installed = o.boolVal("installed") ?: true
                val availability = o.strVal("availability") ?: if (installed) "profile" else "missing"
                val installTargetSpec = (o["installTarget"] as? JsonObject)?.strVal("spec")
                val removable = o.boolVal("removable") ?: !official
                val isMoreBundle = id in MORE_BUNDLES
                val listedByDefault = if (isMoreBundle) false else (o.boolVal("listedByDefault") ?: true)
                val rows = (o["rows"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                val anyRowEnabled = rows.any { it.boolVal("enabled") == true }
                val meta = o["meta"] as? JsonObject
                val errObj = (o["error"] as? JsonObject) ?: (meta?.get("error") as? JsonObject)
                val errorDiagnostic = errObj?.strVal("diagnostic") ?: errObj?.strVal("code") ?: ""

                // 对齐 DSH PluginManagerPage.tsx 可见性规则（MORE_BUNDLES 默认收起在「更多」中，但需保留在列表中供展开）
                val visible = (listedByDefault || isMoreBundle || enabled || installed || anyRowEnabled) &&
                    (installed || official || errorDiagnostic.isNotBlank())
                if (!visible) return null

                val zhFallback = OFFICIAL_BUNDLE_ZH_TITLES[id]
                val metaTitle = resolveLocalizedText(meta?.get("title"))
                    .ifBlank { resolveLocalizedText(o["title"]) }
                    .ifBlank { o.strVal("displayName").orEmpty() }
                val displayName = when {
                    metaTitle.isNotBlank() && metaTitle != id -> metaTitle
                    zhFallback != null -> zhFallback.first
                    else -> DshSettingsSnapshot.localizedPluginTitle(id, metaTitle.ifBlank { id })
                }

                val metaDesc = resolveLocalizedText(meta?.get("description"))
                    .ifBlank { resolveLocalizedText(o["description"]) }
                val description = when {
                    metaDesc.isNotBlank() -> metaDesc
                    zhFallback != null -> zhFallback.second
                    else -> ""
                }

                val moduleNames = buildList {
                    add(id)
                    rows.forEach { r -> r.strVal("moduleName")?.let(::add) }
                }.distinct()

                return UserPluginItem(
                    id = id,
                    name = displayName,
                    version = o.strVal("version") ?: "",
                    description = description,
                    enabled = enabled,
                    source = o.strVal("source") ?: "",
                    official = official,
                    installed = installed,
                    availability = availability,
                    installTargetSpec = installTargetSpec,
                    removable = removable,
                    listedByDefault = listedByDefault,
                    errorDiagnostic = errorDiagnostic,
                    moduleNames = moduleNames,
                    update = o.strVal("update") ?: "",
                )
            }

            val allItems: List<UserPluginItem> = when (raw) {
                is JsonArray -> raw.mapNotNull { (it as? JsonObject)?.let(::parseRow) }
                is JsonObject -> {
                    val arr = (raw["bundles"] ?: raw["plugins"] ?: raw["entries"] ?: raw["items"] ?: raw["installed"]) as? JsonArray
                    if (arr != null) {
                        arr.mapNotNull { (it as? JsonObject)?.let(::parseRow) }
                    } else {
                        raw.entries.mapNotNull { (k, v) ->
                            (v as? JsonObject)?.let { parseRow(it, k) }
                        }
                    }
                }
                else -> emptyList()
            }

            val officialRaw = allItems.filter { it.official }
            val byId = officialRaw.associateBy { it.id }
            val extOrdered = EXTENSION_BUNDLES.mapNotNull { byId[it] }
            val moreOrdered = MORE_BUNDLES.mapNotNull { byId[it] }
            val knownSet = (EXTENSION_BUNDLES + MORE_BUNDLES).toHashSet()
            val otherOfficial = officialRaw.filter { it.id !in knownSet }
            val officialBundles = extOrdered + otherOfficial + moreOrdered

            val userPlugins = allItems.filter { !it.official }
            return PluginBundlesResult(
                officialBundles = officialBundles,
                userPlugins = userPlugins,
            )
        }

        /** 解析服务端 `inbox` 投影（`next-step` 即将插话与 `next-turn` 排队消息）。 */
        internal fun parseInboxProjectionStatic(inboxObj: JsonObject?): List<QueuedMessageItem> {
            if (inboxObj == null) return emptyList()
            fun JsonObject.strVal(key: String): String? =
                (get(key) as? JsonPrimitive)?.let { runCatching { it.content }.getOrNull() }?.takeIf { it.isNotBlank() && it != "null" }
            val out = mutableListOf<QueuedMessageItem>()
            fun parseList(arr: JsonArray?, placement: String) {
                if (arr == null) return
                for (el in arr) {
                    val o = el as? JsonObject ?: continue
                    val id = o.strVal("id") ?: continue
                    val blocks = o["content"] as? JsonArray ?: o["blocks"] as? JsonArray
                    var textOnly = true
                    val sb = StringBuilder()
                    var imgCount = 0
                    var fileCount = 0
                    blocks?.forEach { bEl ->
                        val bo = bEl as? JsonObject ?: return@forEach
                        when (bo.strVal("type")) {
                            "text" -> sb.append(bo.strVal("text") ?: "")
                            "image" -> { textOnly = false; imgCount++ }
                            "file" -> { textOnly = false; fileCount++ }
                            else -> textOnly = false
                        }
                    }
                    val source = o["source"] as? JsonObject
                    val rpcId = source?.strVal("rpcId")
                    val cleanText = normalizeUserTextForMatch(sb.toString())
                    out += QueuedMessageItem(
                        id = id,
                        text = cleanText,
                        imageCount = imgCount,
                        fileCount = fileCount,
                        editable = placement == "queued" && textOnly && cleanText.isNotBlank(),
                        placement = placement,
                        requestId = rpcId,
                    )
                }
            }
            parseList(inboxObj["next-step"] as? JsonArray, "steering")
            parseList(inboxObj["next-turn"] as? JsonArray, "queued")
            return out
        }

        /** 解析 `pluginManager/readBundleDetail` 返回结果（found / none）。 */
        internal fun parseBundleDetailStatic(res: JsonObject): PluginBundleDetail {
            fun JsonObject.strVal(key: String): String? =
                (get(key) as? JsonPrimitive)?.let { runCatching { it.content }.getOrNull() }?.takeIf { it.isNotBlank() && it != "null" }
            return if (res.strVal("status") == "found") {
                PluginBundleDetail(
                    found = true,
                    origin = res.strVal("origin").orEmpty(),
                    path = res.strVal("path").orEmpty(),
                    markdown = res.strVal("markdown").orEmpty(),
                )
            } else {
                PluginBundleDetail(found = false)
            }
        }
    }
}

/**
 * 构造 `session/create` 的 request：`workspaceId` 与 `cwd` 互斥（服务端强校验）。
 * 传 workspaceId 时服务端用该工作区 path 作 cwd 且 attachSession，会话才真正归入该工作区；
 * 只传 cwd 时会话只写 header.cwd、落在 Ungrouped。抽成纯函数便于单测锁定这条规则。
 */
internal fun sessionCreateRequest(
    cwd: String?,
    workspaceId: String?,
    agentPreset: String?,
    reuseId: String,
): JsonObject = buildJsonObject {
    val wid = workspaceId?.takeIf { it.isNotBlank() }
    if (wid != null) {
        put("workspaceId", wid)
    } else {
        cwd?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
    }
    agentPreset?.takeIf { it.isNotBlank() }?.let { put("agentPreset", it) }
    reuseId.takeIf { it.isNotBlank() }?.let { put("sessionId", it) }
}
