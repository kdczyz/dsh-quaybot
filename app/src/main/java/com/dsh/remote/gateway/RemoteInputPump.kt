package com.dsh.remote.gateway

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 远程屏幕输入队列（RustDesk 风格：移动事件合并 + 离散事件严格保序）。
 *
 * 关键不变量：
 * - 连续 move 只保留最新终点（覆盖式），避免慢链路堆积过期坐标；
 * - 离散事件（down / up / click / key / type / wheel）不丢弃、不越过前面的 move；
 *   例如「move → click」永远按此顺序发送，不会出现点击落在旧坐标上的问题；
 * - 队列超过上限时优先丢弃最老的合并 move，而不是丢弃 mouseup/key 这类收尾事件，
 *   避免远端出现「鼠标键卡住」。
 */
internal class RemoteInputQueue(private val maxEntries: Int = 128) {
    internal data class Entry(
        val text: String,
        val coalesce: Boolean,
        val retriesLeft: Int = if (coalesce) 0 else 1,
    )

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun enqueue(text: String, coalesce: Boolean) {
        if (coalesce && entries.isNotEmpty() && entries.last().coalesce) {
            entries[entries.size - 1] = Entry(text, coalesce = true, retriesLeft = 0)
            return
        }
        entries.addLast(Entry(text, coalesce))
        while (entries.size > maxEntries) {
            val moveIdx = entries.indexOfFirst { it.coalesce }
            if (moveIdx >= 0) entries.removeAt(moveIdx) else entries.removeFirst()
        }
    }

    @Synchronized
    internal fun requeueFront(entry: Entry) {
        entries.addFirst(entry)
    }

    @Synchronized
    internal fun pollEntry(): Entry? = entries.removeFirstOrNull()

    @Synchronized
    fun poll(): String? = entries.removeFirstOrNull()?.text

    @Synchronized
    fun hasPending(): Boolean = entries.isNotEmpty()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

/**
 * 单飞输入泵：同一时刻只允许一条输入在途，发送间隔 [minIntervalMs]；
 * 在途期间新事件只入队，不并发写 WebSocket，保证顺序并给移动事件留出合并窗口。
 */
internal class RemoteInputPump(
    private val scope: CoroutineScope,
    private val minIntervalMs: Long = 12L,
    maxEntries: Int = 128,
    private val send: (String) -> Boolean,
) {
    private val queue = RemoteInputQueue(maxEntries)
    private val lock = Any()
    @Volatile
    private var closed = false
    private var inFlight = false

    fun enqueue(text: String, coalesce: Boolean) {
        if (closed) return
        queue.enqueue(text, coalesce)
        pump()
    }

    private fun pump() {
        val next: RemoteInputQueue.Entry
        synchronized(lock) {
            if (closed || inFlight) return
            next = queue.pollEntry() ?: return
            inFlight = true
        }
        val sent = runCatching { send(next.text) }.getOrDefault(false)
        if (!sent) {
            if (!closed && !next.coalesce && next.retriesLeft > 0) {
                queue.requeueFront(next.copy(retriesLeft = next.retriesLeft - 1))
            }
            if (closed || !queue.hasPending()) {
                synchronized(lock) { inFlight = false }
                return
            }
            // 某条事件发送失败时不能卡死队列，延后一个间隔继续排空（并对关键离散事件重试一次）。
            scope.launch {
                delay(minIntervalMs)
                synchronized(lock) { inFlight = false }
                if (!closed) pump()
            }
            return
        }
        scope.launch {
            delay(minIntervalMs)
            synchronized(lock) { inFlight = false }
            if (!closed) pump()
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            inFlight = false
            queue.clear()
        }
    }
}
