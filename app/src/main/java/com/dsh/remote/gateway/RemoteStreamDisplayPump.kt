package com.dsh.remote.gateway

/**
 * Antigravity / Codex 共享的 60fps 匀速吐字状态机（基于 DSH 的 [StreamDisplayQueue]）：
 * - 解耦远端到达节奏（Antigravity 整步快照补丁 / Codex WS 突发 delta）与屏幕渲染节奏；
 * - 历史消息调用 [seedSettled] 直接全量显示（绝不对历史记录重演打字机）；
 * - 流式新字符进入 [StreamDisplayQueue] 按 16ms 节拍匀速吐出，积压 >200 字自动最高 8× 追赶；
 * - 状态/工具/审批等非正文变化调用 [markUrgent] 零延迟放行；
 * - 回合结束调用 [markRunFinished] 后平滑吐空，最长 [settleTimeoutMs]（默认 800ms）强制结算防拖尾。
 */
internal class RemoteStreamDisplayPump(
    private val settleTimeoutMs: Long = 800L,
    charsPerFrameBase: Int = 2,
) {
    data class FrameStep(
        val targetId: String?,
        val visibleText: String,
        val changed: Boolean,
        val settled: Boolean,
        val hasMoreWork: Boolean,
    )

    private val lock = Any()
    private val queue = StreamDisplayQueue().apply {
        this.charsPerFrameBase = charsPerFrameBase
    }

    private var targetId: String? = null
    private var fullText: String = ""
    private var displayedLength: Int = 0
    private var runFinishedAtMs: Long? = null
    private var urgentPending: Boolean = false

    /** 会话首次加载或从缓存恢复时调用：把当前最后一条助手消息标记为已完全显示，避免历史文本重播打字机。 */
    fun seedSettled(messageId: String?, text: String) {
        synchronized(lock) {
            queue.clear()
            targetId = messageId
            fullText = text
            displayedLength = text.length
            runFinishedAtMs = null
            urgentPending = false
        }
    }

    /**
     * Antigravity 模式（块状快照补丁 → 提取尾部前缀增量）：
     * - 同一消息前缀增长：仅把新增尾部送入匀速吐字队列；
     * - 非前缀改写（如 `modifiedResponse` 替换/回退）：立即同步并放行，避免错位；
     * - 新消息在运行中出现：从 0 开始匀速吐出。
     */
    fun pushFullText(messageId: String, nextFullText: String, isRunning: Boolean) {
        synchronized(lock) {
            if (messageId != targetId) {
                queue.clear()
                targetId = messageId
                fullText = nextFullText
                runFinishedAtMs = null
                if (isRunning && nextFullText.isNotEmpty()) {
                    displayedLength = 0
                    queue.enqueue(nextFullText)
                } else {
                    displayedLength = nextFullText.length
                }
                return
            }
            if (nextFullText == fullText) return
            if (nextFullText.length > fullText.length && nextFullText.startsWith(fullText)) {
                val delta = nextFullText.substring(fullText.length)
                fullText = nextFullText
                runFinishedAtMs = null
                queue.enqueue(delta)
            } else {
                // 服务端非前缀改写或缩短：立即对齐权威文本并紧急刷新
                queue.clear()
                fullText = nextFullText
                displayedLength = nextFullText.length
                urgentPending = true
                queue.enqueueUrgent()
            }
        }
    }

    /**
     * Codex 模式（原生 WS delta 追加）：写入权威全文并入队匀速吐出。
     */
    fun pushDelta(messageId: String, delta: String) {
        if (delta.isEmpty()) return
        synchronized(lock) {
            if (messageId != targetId) {
                queue.clear()
                targetId = messageId
                fullText = delta
                displayedLength = 0
                runFinishedAtMs = null
                queue.enqueue(delta)
                return
            }
            fullText += delta
            runFinishedAtMs = null
            queue.enqueue(delta)
        }
    }

    /** 工具状态、思考块、审批卡片等非正文事件：零延迟放行，不被积压文本挡住。 */
    fun markUrgent() {
        synchronized(lock) {
            urgentPending = true
            queue.enqueueUrgent()
        }
    }

    /** 标记远端回合已结束：允许队列以自适应 8× 速平滑吐空，最长 [settleTimeoutMs] 强制结算。 */
    fun markRunFinished(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (runFinishedAtMs == null) {
                runFinishedAtMs = nowMs
            }
        }
    }

    /** 立即把队列放空到权威全文（如发生错误或开始新消息前）。 */
    fun settleNow() {
        synchronized(lock) {
            queue.clear()
            displayedLength = fullText.length
            runFinishedAtMs = null
            urgentPending = false
        }
    }

    /** 切会话、新建会话、断开重连时调用：彻底清空，杜绝跨会话字符串台。 */
    fun reset() {
        synchronized(lock) {
            queue.clear()
            targetId = null
            fullText = ""
            displayedLength = 0
            runFinishedAtMs = null
            urgentPending = false
        }
    }

    fun hasPendingWork(): Boolean = synchronized(lock) {
        !queue.isEmpty || displayedLength < fullText.length || urgentPending
    }

    fun activeTargetId(): String? = synchronized(lock) { targetId }

    /**
     * 获取某条消息当前应展示的文本：
     * 仅对正在匀速吐字的 [targetId] 截断至 [displayedLength]，其余消息直接透传权威全文。
     */
    fun visibleTextFor(messageId: String, authoritativeText: String): String = synchronized(lock) {
        if (messageId != targetId) return authoritativeText
        if (displayedLength >= authoritativeText.length) return authoritativeText
        authoritativeText.substring(0, displayedLength.coerceAtLeast(0))
    }

    /** 60fps 渲染泵每 16ms 调用一次，推进本帧显示上限。 */
    fun stepFrame(nowMs: Long = System.currentTimeMillis()): FrameStep = synchronized(lock) {
        val frame = queue.drainFrame()
        var changed = false
        if (frame.text.isNotEmpty()) {
            val nextLen = (displayedLength + frame.text.length).coerceAtMost(fullText.length)
            if (nextLen != displayedLength) {
                displayedLength = nextLen
                changed = true
            }
        }
        if (frame.urgent || urgentPending) {
            urgentPending = false
            changed = true
        }
        var settled = false
        val finishedAt = runFinishedAtMs
        if (finishedAt != null) {
            val timedOut = nowMs - finishedAt >= settleTimeoutMs
            if (queue.isEmpty || timedOut) {
                if (displayedLength != fullText.length) {
                    displayedLength = fullText.length
                    changed = true
                }
                queue.clear()
                runFinishedAtMs = null
                settled = true
            }
        }
        val visible = if (displayedLength >= fullText.length) {
            fullText
        } else {
            fullText.substring(0, displayedLength.coerceAtLeast(0))
        }
        val more = !queue.isEmpty || displayedLength < fullText.length || urgentPending
        FrameStep(
            targetId = targetId,
            visibleText = visible,
            changed = changed,
            settled = settled,
            hasMoreWork = more,
        )
    }
}
