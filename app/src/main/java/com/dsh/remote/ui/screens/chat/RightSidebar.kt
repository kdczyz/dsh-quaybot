package com.dsh.remote.ui.screens.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.LiveSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val TrajPurple = Color(0xFFA855F7)
private val TrajOrange = Color(0xFFF59E0B)
private val TrajCyan = Color(0xFF06B6D4)
private val TrajRed = Color(0xFFF43F5E)
private val CtxMsgBlue = Color(0xFF3B82F6)
private val CtxSysSlate = Color(0xFF9CA3AF)

/** 右侧「性能用量」页签聚合模型，完整对齐 DSH 服务端三组面板（上下文已用 / 会话统计 / Token 用量）。 */
@Immutable
internal data class PerformanceUsageSummary(
    val turns: Int,
    val steps: Int,
    val modelMs: Long,
    val toolMs: Long,
    val avgTtftMs: Double?,
    val speedText: String?,
    val cacheHitPercent: Int?,
    val totalTokens: Long,
    val uncachedInputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val outputTokens: Long,
    val contextUsedTokens: Long,
    val contextWindowTokens: Long,
    val compactionPercent: Int,
    val systemPromptTokens: Long,
    val toolDefTokens: Long,
    val conversationTokens: Long,
)

/** 从轨迹记录中按聊天视口当前停留的 `(turn, seq)` 匹配定位最接近的轨迹节点。 */
internal fun findAnchorTrajectoryRecord(
    records: List<TrajectoryModel.Record>,
    anchorTurn: Int?,
    anchorSeq: Int?,
): TrajectoryModel.Record? {
    if (records.isEmpty()) return null
    val turnPool = if (anchorTurn != null && anchorTurn > 0) {
        records.filter { it.turn == anchorTurn }.ifEmpty { records }
    } else {
        records
    }
    if (anchorSeq != null && anchorSeq > 0) {
        turnPool.firstOrNull { it.seq == anchorSeq }?.let { return it }
        turnPool.filter { it.seq >= anchorSeq }.minByOrNull { it.seq }?.let { return it }
        turnPool.minByOrNull { abs(it.seq - anchorSeq) }?.let { return it }
    }
    return if (anchorTurn != null && anchorTurn > 0) turnPool.last() else records.last()
}

/** 计算指定 `recordId` 在右侧轨迹 `LazyColumn` 中的扁平下标（含历史加载头部与各轮折叠状态）。 */
internal fun computeLazyItemIndexForRecord(
    visibleTurns: List<TrajectoryModel.TurnGroup>,
    recordId: String,
    hasMoreHistory: Boolean,
    isTurnCollapsed: (turnKey: Int, group: TrajectoryModel.TurnGroup) -> Boolean,
): Int? {
    var cursor = if (hasMoreHistory) 1 else 0
    if (visibleTurns.isEmpty()) return null
    visibleTurns.forEachIndexed { turnIdx, tg ->
        val turnKey = tg.turn ?: (-1000 - turnIdx)
        cursor += 1 // TurnHeaderCard
        val collapsed = isTurnCollapsed(turnKey, tg)
        if (!collapsed) {
            val posInTurn = tg.records.indexOfFirst { it.id == recordId }
            if (posInTurn >= 0) return cursor + posInTurn
            cursor += tg.records.size
        } else if (tg.records.any { it.id == recordId }) {
            // 理论上调用前会先展开所属轮次；保底返回该轮次标题位置
            return cursor - 1
        }
    }
    return null
}

/** 汇总 DSH 服务端投影统计与本地事件流，输出性能与用量三卡所需全量指标（纯函数，便于单测）。 */
internal fun computePerformanceUsage(
    ledger: TrajectoryModel.Ledger,
    events: List<ChatTranscript.Event>,
    items: List<ChatTranscript.ChatItem>,
    usage: LiveSession.SessionUsageStats?,
    turnsFallback: Int,
    stepsFallback: Int,
    speedTextFallback: String?,
    cacheHitTextFallback: String?,
    totalTextFallback: String?,
    activeContextWindow: Long?,
): PerformanceUsageSummary {
    val modelRecs = ledger.records.filter { it.kind == TrajectoryModel.RecordKind.MODEL }
    val toolRecs = ledger.records.filter { it.kind == TrajectoryModel.RecordKind.TOOL }

    val turns = maxOf(usage?.turns ?: 0, turnsFallback, ledger.turns.count { it.turn != null && it.turn > 0 })
    val steps = maxOf(usage?.steps ?: 0, stepsFallback, modelRecs.size)

    val modelMs = usage?.modelMs?.takeIf { it > 0L }
        ?: modelRecs.sumOf { it.durationMs ?: 0L }
    val toolMs = usage?.toolMs?.takeIf { it > 0L }
        ?: toolRecs.sumOf { it.durationMs ?: 0L }
    val avgTtftMs = usage?.avgTtftMs ?: extractAvgTtftFromEvents(events)
    val speedText = usage?.speedText ?: speedTextFallback

    val uncached = usage?.uncachedInputTokens?.takeIf { it > 0L }
        ?: modelRecs.sumOf { (it.inputTokens ?: 0).toLong() }
    val cacheRead = usage?.cacheReadTokens?.takeIf { it > 0L }
        ?: modelRecs.sumOf { (it.cacheReadTokens ?: 0).toLong() }
    val cacheWrite = usage?.cacheWriteTokens ?: modelRecs.sumOf { (it.cacheWriteTokens ?: 0).toLong() }
    val output = usage?.outputTokens?.takeIf { it > 0L }
        ?: modelRecs.sumOf { (it.outputTokens ?: 0).toLong() }

    val billed = uncached + cacheRead + cacheWrite
    val totalTokens = usage?.totalTokens?.takeIf { it > 0L } ?: (billed + output).takeIf { it > 0L }
        ?: parseCompactTokensText(totalTextFallback)

    val cacheHitPercent = usage?.cacheHitPercent ?: if (billed > 0L) {
        ((cacheRead * 100.0) / billed).roundToInt().coerceIn(0, 100)
    } else {
        parsePercentText(cacheHitTextFallback)
    }

    val ctxWindow = usage?.contextWindowTokens?.takeIf { it > 0L }
        ?: activeContextWindow?.takeIf { it > 0L }
        ?: 1_048_576L

    // 上下文当前占用：优先服务端上下文投影；其次取最近一次压缩之后的最新模型步总输入+输出
    val lastCompIdx = ledger.records.indexOfLast { it.kind == TrajectoryModel.RecordKind.COMPACTED }
    val postCompRecs = if (lastCompIdx >= 0) ledger.records.drop(lastCompIdx + 1) else ledger.records
    val latestModelInWindow = postCompRecs.lastOrNull { it.kind == TrajectoryModel.RecordKind.MODEL }
    val stepContextTokens = latestModelInWindow?.let { m ->
        (m.inputTokens ?: 0).toLong() +
            (m.cacheReadTokens ?: 0).toLong() +
            (m.cacheWriteTokens ?: 0).toLong() +
            (m.outputTokens ?: 0).toLong()
    }?.takeIf { it > 0L }
    val fallbackCharsTokens = if (stepContextTokens == null && items.isNotEmpty()) {
        val lastItemComp = items.indexOfLast { it.kind == ChatTranscript.Kind.Compaction }
        val activeItems = if (lastItemComp >= 0) items.drop(lastItemComp + 1) else items
        (activeItems.sumOf { (it.text.length + it.reasoning.length + it.toolResult.length).toLong() } / 3L)
    } else 0L

    val ctxUsed = usage?.contextUsedTokens?.takeIf { it > 0L }
        ?: stepContextTokens
        ?: fallbackCharsTokens

    val serverBreakdownSum = (usage?.systemPromptTokens ?: 0L) +
        (usage?.toolDefTokens ?: 0L) +
        (usage?.conversationTokens ?: 0L)
    val (sysTokens, toolDefTokens, convTokens) = if (serverBreakdownSum > 0L) {
        Triple(
            usage?.systemPromptTokens ?: 0L,
            usage?.toolDefTokens ?: 0L,
            usage?.conversationTokens ?: 0L,
        )
    } else if (ctxUsed > 0L) {
        val rawSys = (postCompRecs.filter { it.kind == TrajectoryModel.RecordKind.SYSTEM || it.kind == TrajectoryModel.RecordKind.CONTEXT }
            .sumOf { it.inputDetail.length.toLong() } / 3L).coerceAtMost((ctxUsed * 0.25).toLong())
        val rawConv = ((postCompRecs.filter {
            it.kind == TrajectoryModel.RecordKind.USER || it.kind == TrajectoryModel.RecordKind.MODEL || it.isToolCategory
        }.sumOf {
            (it.inputDetail.length + it.thinkingDetail.length + it.outputDetail.length).toLong()
        }) / 3L).coerceIn(0L, (ctxUsed - rawSys).coerceAtLeast(0L))
        Triple(rawSys, 0L, rawConv)
    } else {
        Triple(0L, 0L, 0L)
    }

    val compactPct = usage?.compactionPercent
        ?: if (ctxUsed > 0L && ctxWindow > 0L) ((ctxUsed * 100.0) / ctxWindow).roundToInt().coerceIn(0, 100) else 0

    return PerformanceUsageSummary(
        turns = turns,
        steps = steps,
        modelMs = modelMs,
        toolMs = toolMs,
        avgTtftMs = avgTtftMs,
        speedText = speedText,
        cacheHitPercent = cacheHitPercent,
        totalTokens = totalTokens,
        uncachedInputTokens = uncached,
        cacheReadTokens = cacheRead,
        cacheWriteTokens = cacheWrite,
        outputTokens = output,
        contextUsedTokens = ctxUsed,
        contextWindowTokens = ctxWindow,
        compactionPercent = compactPct,
        systemPromptTokens = sysTokens,
        toolDefTokens = toolDefTokens,
        conversationTokens = convTokens,
    )
}

private fun extractAvgTtftFromEvents(events: List<ChatTranscript.Event>): Double? {
    val samples = mutableListOf<Double>()
    for (e in events) {
        if (e.type != "assistant/message") continue
        val msg = e.data["message"] as? JsonObject
        val ttft = (e.data["ttftMs"] as? JsonPrimitive)?.doubleOrNull
            ?: (msg?.get("ttftMs") as? JsonPrimitive)?.doubleOrNull
        if (ttft != null && ttft > 0.0) samples += ttft
    }
    return if (samples.isEmpty()) null else samples.average()
}

private fun parsePercentText(text: String?): Int? {
    if (text.isNullOrBlank()) return null
    val digits = Regex("(\\d+)\\s*%").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
    return digits?.coerceIn(0, 100)
}

private fun parseCompactTokensText(text: String?): Long {
    if (text.isNullOrBlank()) return 0L
    val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*([kKmM])?").find(text.trim()) ?: return 0L
    val num = m.groupValues[1].toDoubleOrNull() ?: return 0L
    val mul = when (m.groupValues.getOrElse(2) { "" }.lowercase(Locale.ROOT)) {
        "m" -> 1_000_000.0
        "k" -> 1_000.0
        else -> 1.0
    }
    return (num * mul).toLong()
}

internal fun formatCommaTokens(tokens: Long): String =
    NumberFormat.getIntegerInstance(Locale.US).format(tokens.coerceAtLeast(0L))

internal fun formatChineseDuration(ms: Long): String {
    if (ms <= 0L) return "0 秒"
    if (ms < 1000L) return "${ms} ms"
    val totalSec = ms / 1000L
    if (totalSec < 60L) {
        return if (ms < 10_000L) String.format(Locale.US, "%.1f 秒", ms / 1000.0)
        else "$totalSec 秒"
    }
    val m = totalSec / 60L
    val s = totalSec % 60L
    if (m < 60L) return "$m 分 $s 秒"
    val h = m / 60L
    val remM = m % 60L
    return "$h 小时 $remM 分 $s 秒"
}

internal fun formatWindowLabel(tokens: Long): String = when {
    tokens <= 0L -> "1M"
    tokens >= 1_000_000L -> {
        val m = tokens / 1_048_576.0
        if (abs(m - m.roundToInt()) < 0.08) "${m.roundToInt()}M"
        else String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    }
    tokens >= 1_000L -> {
        val k = tokens / 1024.0
        if (abs(k - k.roundToInt()) < 0.08) "${k.roundToInt()}K"
        else "${(tokens / 1000.0).roundToInt()}K"
    }
    else -> "$tokens"
}

internal fun formatContextShort(tokens: Long): String = when {
    tokens <= 0L -> "0"
    tokens >= 1_000_000L -> String.format(Locale.US, "~%.2fM", tokens / 1_000_000.0)
    tokens >= 10_000L -> "~${(tokens / 1000.0).roundToInt()}K"
    tokens >= 1_000L -> String.format(Locale.US, "~%.1fK", tokens / 1000.0)
    else -> "$tokens"
}

/** 扁平化轨迹列表项，使 LazyColumn 以单一 items + contentType 高效复用节点、避免嵌套发射开销。 */
@Immutable
internal sealed interface TrajectoryListItem {
    val stableKey: String
    val contentType: String

    data object LoadOlder : TrajectoryListItem {
        override val stableKey: String = "traj-load-older"
        override val contentType: String = "load_older"
    }

    data class Empty(val hasAnyRecords: Boolean) : TrajectoryListItem {
        override val stableKey: String = "traj-empty"
        override val contentType: String = "empty"
    }

    data class TurnHeader(
        val turnKey: Int,
        val group: TrajectoryModel.TurnGroup,
        val collapsed: Boolean,
        val isFirst: Boolean,
    ) : TrajectoryListItem {
        override val stableKey: String = "th#$turnKey"
        override val contentType: String = "turn_header"
    }

    data class RecordItem(
        val record: TrajectoryModel.Record,
        val isFirstInTurn: Boolean,
        val isLastInTurn: Boolean,
        override val stableKey: String,
    ) : TrajectoryListItem {
        override val contentType: String = "record"
    }
}

/** 构造扁平轨迹列表，确保每个条目拥有稳定且唯一的 key，并在单次线性扫描中完成展开态切分。 */
internal fun buildFlatTrajectoryItems(
    visibleTurns: List<TrajectoryModel.TurnGroup>,
    hasMoreHistory: Boolean,
    hasAnyRecords: Boolean,
    isTurnCollapsed: (turnKey: Int, group: TrajectoryModel.TurnGroup) -> Boolean,
): List<TrajectoryListItem> {
    val estimatedSize = (if (hasMoreHistory) 1 else 0) +
        visibleTurns.size +
        visibleTurns.sumOf { it.records.size }
    val out = ArrayList<TrajectoryListItem>(estimatedSize.coerceAtLeast(2))
    if (hasMoreHistory) {
        out += TrajectoryListItem.LoadOlder
    }
    if (visibleTurns.isEmpty()) {
        out += TrajectoryListItem.Empty(hasAnyRecords = hasAnyRecords)
        return out
    }
    val seenIds = HashMap<String, Int>(estimatedSize)
    visibleTurns.forEachIndexed { turnIdx, tg ->
        val turnKey = tg.turn ?: (-1000 - turnIdx)
        val collapsed = isTurnCollapsed(turnKey, tg)
        out += TrajectoryListItem.TurnHeader(
            turnKey = turnKey,
            group = tg,
            collapsed = collapsed,
            isFirst = turnIdx == 0,
        )
        if (!collapsed) {
            val lastIdx = tg.records.lastIndex
            tg.records.forEachIndexed { recIdx, rec ->
                val dupCount = seenIds.getOrDefault(rec.id, 0)
                seenIds[rec.id] = dupCount + 1
                val uniqueKey = if (dupCount == 0) "rec:${rec.id}" else "rec:${rec.id}#$dupCount"
                out += TrajectoryListItem.RecordItem(
                    record = rec,
                    isFirstInTurn = recIdx == 0,
                    isLastInTurn = recIdx == lastIdx,
                    stableKey = uniqueKey,
                )
            }
        }
    }
    return out
}

/** 顶部单 Canvas 微缩时间轴的归一化分段描述（无 Composable 节点开销）。 */
@Immutable
internal data class TimelineSegment(
    val recordId: String,
    val startFraction: Float,
    val endFraction: Float,
    val color: Color,
)

/** 将最近 [maxSegments] 条轨迹记录预计算为归一化分段数组，供单 Canvas 零布局开销绘制与点击命中。 */
internal fun buildTimelineSegments(
    records: List<TrajectoryModel.Record>,
    actualDuration: Boolean = true,
    maxSegments: Int = 48,
): List<TimelineSegment> {
    if (records.isEmpty()) return emptyList()
    val shown = if (records.size > maxSegments) records.subList(records.size - maxSegments, records.size) else records
    val weights = FloatArray(shown.size)
    var totalWeight = 0f
    for (i in shown.indices) {
        val w = if (actualDuration) {
            (shown[i].durationMs ?: 140L).coerceIn(120L, 10_000L).toFloat()
        } else {
            1f
        }
        weights[i] = w
        totalWeight += w
    }
    if (totalWeight <= 0f) return emptyList()
    val out = ArrayList<TimelineSegment>(shown.size)
    var acc = 0f
    for (i in shown.indices) {
        val start = acc / totalWeight
        acc += weights[i]
        val end = acc / totalWeight
        out += TimelineSegment(
            recordId = shown[i].id,
            startFraction = start,
            endFraction = end,
            color = recordAccentColor(shown[i]),
        )
    }
    return out
}

/** 按归一化横向点击比例 `fraction ∈ [0, 1]` 命中对应的微缩时间轴节点。 */
internal fun hitTestTimelineSegment(
    segments: List<TimelineSegment>,
    fraction: Float,
): TimelineSegment? {
    if (segments.isEmpty()) return null
    val f = fraction.coerceIn(0f, 1f)
    var lo = 0
    var hi = segments.lastIndex
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val seg = segments[mid]
        when {
            f < seg.startFraction -> hi = mid - 1
            f > seg.endFraction -> lo = mid + 1
            else -> return seg
        }
    }
    return segments[lo.coerceIn(0, segments.lastIndex)]
}

/**
 * 右侧边栏：DSH 轨迹与性能用量面板（简约高性能版）
 * - 顶部切换：「轨迹」/「性能用量」+ 极简搜索/折叠按钮
 * - 「轨迹」页签：单 Canvas 微缩时间轴 + 无框轻时间线列表（零 IntrinsicSize、扁平 LazyColumn）+ 点击按需展开详卡
 * - 「性能用量」页签：对照 DSH 服务端展示 主机信息 / 上下文已用 / 会话统计 / Token 用量
 * - 底部常驻：精炼汇总 + 圆形上下文压缩进度胶囊
 */
@Composable
internal fun ReplicaRightSidebar(
    modifier: Modifier = Modifier,
    events: List<ChatTranscript.Event> = emptyList(),
    items: List<ChatTranscript.ChatItem> = emptyList(),
    hasMoreHistory: Boolean = false,
    onLoadOlderHistory: () -> Unit = {},
    turns: Int = 0,
    steps: Int = 0,
    speedText: String? = null,
    cacheHitText: String? = null,
    totalText: String? = null,
    usageStats: LiveSession.SessionUsageStats? = null,
    activeContextWindow: Long? = null,
    selectedTab: String = "trajectory",
    onSelectTab: (String) -> Unit = {},
    anchorTurn: Int? = null,
    anchorSeq: Int? = null,
    hostLabel: String = "",
    hostHome: String = "",
    hostRemoteUrl: String? = null,
    sessionCwd: String = "",
    onFetchGatewaySystemStats: (suspend () -> Result<DeviceSystemStats>)? = null,
    hostScreenSection: (@Composable () -> Unit)? = null,
) {
    val sidebarMotion = com.dsh.remote.ui.screens.LocalSidebarMoving.current
    val sidebarPresence = com.dsh.remote.ui.screens.LocalSidebarPresence.current
    var ledger by remember { mutableStateOf(TrajectoryModel.build(emptyList(), emptyList())) }
    var perf by remember {
        mutableStateOf(
            computePerformanceUsage(
                ledger = ledger,
                events = emptyList(),
                items = emptyList(),
                usage = usageStats,
                turnsFallback = turns,
                stepsFallback = steps,
                speedTextFallback = speedText,
                cacheHitTextFallback = cacheHitText,
                totalTextFallback = totalText,
                activeContextWindow = activeContextWindow,
            ),
        )
    }
    var lastComputeAt by remember { mutableStateOf(0L) }
    LaunchedEffect(
        events,
        items,
        usageStats,
        turns,
        steps,
        speedText,
        cacheHitText,
        totalText,
        activeContextWindow,
        sidebarMotion,
        sidebarPresence,
    ) {
        // 侧边栏收起（常驻挂载）时不做轨迹重建，等重新展开后再继续
        if (!sidebarPresence.rightVisible) {
            androidx.compose.runtime.snapshotFlow { sidebarPresence.rightVisible }.first { it }
        }
        if (sidebarMotion.moving && ledger.records.isNotEmpty()) {
            // 拖动期间冻结轨迹重建；松手后继续本次计算（不靠重组重启 effect）
            androidx.compose.runtime.snapshotFlow { sidebarMotion.moving }
                .first { !it }
        }
        val now = System.currentTimeMillis()
        val elapsed = now - lastComputeAt
        if (ledger.records.isNotEmpty() && elapsed in 1..300) {
            delay(300 - elapsed)
        }
        val (builtLedger, builtPerf) = withContext(Dispatchers.Default) {
            val l = TrajectoryModel.build(events, items)
            val p = computePerformanceUsage(
                ledger = l,
                events = events,
                items = items,
                usage = usageStats,
                turnsFallback = turns,
                stepsFallback = steps,
                speedTextFallback = speedText,
                cacheHitTextFallback = cacheHitText,
                totalTextFallback = totalText,
                activeContextWindow = activeContextWindow,
            )
            l to p
        }
        lastComputeAt = System.currentTimeMillis()
        ledger = builtLedger
        perf = builtPerf
    }

    var showToolsBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(TrajectoryModel.RecordFilter.ALL) }
    var allTurnsCollapsed by remember { mutableStateOf(false) }
    var expandToolsInline by remember { mutableStateOf(false) }
    var showSubCalls by remember { mutableStateOf(true) }
    val turnCollapsedOverrides = remember { mutableStateMapOf<Int, Boolean>() }
    var turnOverridesVersion by remember { mutableIntStateOf(0) }
    val expandedRecordIds = remember { mutableStateMapOf<String, Boolean>() }
    var highlightedRecordId by remember { mutableStateOf<String?>(null) }
    var selectedTimelineRecordId by remember { mutableStateOf<String?>(null) }
    var pendingScrollRecordId by remember { mutableStateOf<String?>(null) }
    var pendingAnimateScroll by remember { mutableStateOf(true) }
    var positionedOnOpen by remember { mutableStateOf(false) }

    val trajListState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    // 搜索词防抖：清空立即响应，输入时 120ms 防抖避免快速键入反复全量筛选
    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) {
            debouncedQuery = ""
        } else {
            delay(120L)
            debouncedQuery = searchQuery
        }
    }

    val visibleTurns = remember(ledger, activeFilter, debouncedQuery, showSubCalls) {
        if (activeFilter == TrajectoryModel.RecordFilter.ALL && debouncedQuery.isBlank() && showSubCalls) {
            ledger.turns
        } else {
            ledger.turns.mapNotNull { tg ->
                val filteredRecords = tg.records.filter { r ->
                    (showSubCalls || r.kind != TrajectoryModel.RecordKind.SUBTOOL) &&
                        r.matchesFilter(activeFilter) &&
                        r.matchesQuery(debouncedQuery)
                }
                if (filteredRecords.isEmpty()) null else tg.copy(records = filteredRecords)
            }
        }
    }

    val timelineRecords = remember(visibleTurns) {
        if (visibleTurns.size == 1) visibleTurns[0].records else visibleTurns.flatMap { it.records }
    }

    val timelineSegments = remember(timelineRecords) {
        buildTimelineSegments(timelineRecords, actualDuration = true)
    }

    val flatItems = remember(visibleTurns, hasMoreHistory, ledger.records.isNotEmpty(), allTurnsCollapsed, turnOverridesVersion) {
        buildFlatTrajectoryItems(
            visibleTurns = visibleTurns,
            hasMoreHistory = hasMoreHistory,
            hasAnyRecords = ledger.records.isNotEmpty(),
        ) { turnKey, _ ->
            turnCollapsedOverrides[turnKey] ?: allTurnsCollapsed
        }
    }

    // 每次打开右侧边栏进入「轨迹」页签时，根据主聊天视口位置定位到对应轨迹节点
    LaunchedEffect(selectedTab, ledger.records, anchorTurn, anchorSeq) {
        if (selectedTab != "trajectory" || positionedOnOpen || visibleTurns.isEmpty()) return@LaunchedEffect
        val target = findAnchorTrajectoryRecord(
            records = timelineRecords.ifEmpty { ledger.records },
            anchorTurn = anchorTurn,
            anchorSeq = anchorSeq,
        )
        if (target != null) {
            val turnIdx = visibleTurns.indexOfFirst { tg -> tg.records.any { it.id == target.id } }
            if (turnIdx >= 0) {
                val turnKey = visibleTurns[turnIdx].turn ?: (-1000 - turnIdx)
                val wasCollapsed = turnCollapsedOverrides[turnKey] ?: allTurnsCollapsed
                highlightedRecordId = target.id
                selectedTimelineRecordId = target.id
                if (wasCollapsed) {
                    turnCollapsedOverrides[turnKey] = false
                    turnOverridesVersion++
                    pendingAnimateScroll = false
                    pendingScrollRecordId = target.id
                } else {
                    val idx = computeLazyItemIndexForRecord(
                        visibleTurns = visibleTurns,
                        recordId = target.id,
                        hasMoreHistory = hasMoreHistory,
                    ) { tk, _ ->
                        turnCollapsedOverrides[tk] ?: allTurnsCollapsed
                    }
                    if (idx != null && idx >= 0) {
                        trajListState.scrollToItem(idx)
                    }
                }
            }
        }
        positionedOnOpen = true
    }

    // 待滚动目标执行器：仅当需要展开折叠轮次后再跳转时触发，避免无意义的 Map 拷贝
    LaunchedEffect(pendingScrollRecordId, flatItems) {
        val targetId = pendingScrollRecordId ?: return@LaunchedEffect
        val flatIdx = flatItems.indexOfFirst { it is TrajectoryListItem.RecordItem && it.record.id == targetId }
        if (flatIdx >= 0) {
            if (pendingAnimateScroll) {
                trajListState.animateScrollToItem(flatIdx)
            } else {
                trajListState.scrollToItem(flatIdx)
            }
        }
        pendingScrollRecordId = null
    }

    val onJumpToRecordId: (String) -> Unit = remember(visibleTurns, hasMoreHistory, allTurnsCollapsed, flatItems) {
        { recId: String ->
            selectedTimelineRecordId = recId
            highlightedRecordId = recId
            val existingIdx = flatItems.indexOfFirst { it is TrajectoryListItem.RecordItem && it.record.id == recId }
            if (existingIdx >= 0) {
                coroutineScope.launch { trajListState.animateScrollToItem(existingIdx) }
            } else {
                val turnIdx = visibleTurns.indexOfFirst { tg -> tg.records.any { it.id == recId } }
                if (turnIdx >= 0) {
                    val turnKey = visibleTurns[turnIdx].turn ?: (-1000 - turnIdx)
                    turnCollapsedOverrides[turnKey] = false
                    turnOverridesVersion++
                    pendingAnimateScroll = true
                    pendingScrollRecordId = recId
                }
            }
        }
    }

    val onToggleRecordExpand: (String) -> Unit = remember {
        { recId: String ->
            val next = expandedRecordIds[recId] != true
            if (next) {
                expandedRecordIds[recId] = true
            } else {
                expandedRecordIds.remove(recId)
            }
            highlightedRecordId = recId
            selectedTimelineRecordId = recId
        }
    }

    val onToggleTurnCollapsed: (Int, Boolean) -> Unit = remember {
        { turnKey: Int, currentlyCollapsed: Boolean ->
            turnCollapsedOverrides[turnKey] = !currentlyCollapsed
            turnOverridesVersion++
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth(0.84f)
            .fillMaxHeight()
            // 由右侧栏自身统一避开状态栏，确保所有调用方（含 GatewayApp 自定义侧栏）都不会被状态栏遮挡
            .statusBarsPadding()
            .navigationBarsPadding()
            .background(Color.Transparent)
            .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
    ) {
        // 1. 极简顶栏：纤薄分段切换 + 轻量搜索/收起按钮
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                RightSidebarModeTabs(
                    selectedTab = selectedTab,
                    onSelectTab = onSelectTab,
                )
            }
            if (selectedTab != "usage") {
                Spacer(Modifier.width(6.dp))
                val filterActive = showToolsBar || searchQuery.isNotBlank() || activeFilter != TrajectoryModel.RecordFilter.ALL
                MinimalIconCircleButton(
                    icon = Icons.Filled.Search,
                    contentDescription = "搜索与筛选",
                    active = filterActive,
                    onClick = { showToolsBar = !showToolsBar },
                )
                Spacer(Modifier.width(5.dp))
                MinimalIconCircleButton(
                    icon = if (allTurnsCollapsed) Icons.Filled.UnfoldMore else Icons.Filled.UnfoldLess,
                    contentDescription = if (allTurnsCollapsed) "展开全部轮次" else "收起全部轮次",
                    active = allTurnsCollapsed,
                    onClick = {
                        allTurnsCollapsed = !allTurnsCollapsed
                        turnCollapsedOverrides.clear()
                        turnOverridesVersion++
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        if (selectedTab == "usage") {
            PerformanceUsageTab(
                perf = perf,
                hostLabel = hostLabel,
                hostRemoteUrl = hostRemoteUrl,
                onFetchGatewaySystemStats = onFetchGatewaySystemStats,
                hostScreenSection = hostScreenSection,
                modifier = Modifier.weight(1f),
            )
        } else {
            // 2. 按需展开的简约搜索/筛选条
            if (showToolsBar || searchQuery.isNotBlank() || activeFilter != TrajectoryModel.RecordFilter.ALL) {
                MinimalTrajectoryFilterBar(
                    searchQuery = searchQuery,
                    onSearchChange = { searchQuery = it },
                    activeFilter = activeFilter,
                    onSelectFilter = { activeFilter = it },
                    errorCount = ledger.errorCount,
                    expandToolsInline = expandToolsInline,
                    onToggleExpandTools = { expandToolsInline = !expandToolsInline },
                    showSubCalls = showSubCalls,
                    onToggleSubCalls = { showSubCalls = !showSubCalls },
                )
            }

            // 3. 单 Canvas 极简微缩时间轨（4dp 柔和细条，0 Composable 节点堆砌）
            if (timelineSegments.size > 1) {
                MinimalTimelineScrubBar(
                    segments = timelineSegments,
                    selectedRecordId = selectedTimelineRecordId,
                    onSelectRecordId = onJumpToRecordId,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                )
            }

            // 4. 扁平化极简时间线列表（零 IntrinsicSize、高复用 contentType）
            LazyColumn(
                state = trajListState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                items(
                    items = flatItems,
                    key = { it.stableKey },
                    contentType = { it.contentType },
                ) { item ->
                    when (item) {
                        TrajectoryListItem.LoadOlder -> {
                            LoadOlderHistoryRow(onClick = onLoadOlderHistory)
                        }
                        is TrajectoryListItem.Empty -> {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp, horizontal = 12.dp),
                            ) {
                                Text(
                                    text = if (!item.hasAnyRecords) "暂无执行轨迹" else "当前筛选下无匹配记录",
                                    color = TextGray.copy(alpha = 0.8f),
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                        is TrajectoryListItem.TurnHeader -> {
                            TurnHeaderCard(
                                group = item.group,
                                collapsed = item.collapsed,
                                turnKey = item.turnKey,
                                onToggle = onToggleTurnCollapsed,
                                modifier = Modifier.padding(
                                    top = if (item.isFirst) 0.dp else 10.dp,
                                    bottom = 4.dp,
                                ),
                            )
                        }
                        is TrajectoryListItem.RecordItem -> {
                            val rec = item.record
                            val isExpanded = expandedRecordIds[rec.id] == true
                            TrajectoryRecordRow(
                                record = rec,
                                isFirstInTurn = item.isFirstInTurn,
                                isLastInTurn = item.isLastInTurn,
                                isExpanded = isExpanded,
                                isHighlighted = highlightedRecordId == rec.id,
                                expandToolInline = expandToolsInline,
                                allowPulseAnimation = !com.dsh.remote.ui.screens.LocalSidebarMoving.current.moving,
                                onToggleExpand = onToggleRecordExpand,
                            )
                        }
                    }
                }
            }
        }

        if (selectedTab != "usage") {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = BorderLight.copy(alpha = 0.65f),
                modifier = Modifier.padding(top = 6.dp, bottom = 7.dp),
            )

            // 5. 极简底部汇总 + 圆形上下文进度胶囊
            BottomStatsAndContextBar(
                ledger = ledger,
                perf = perf,
                onContextRingClick = { onSelectTab("usage") },
            )
        }
    }
}

@Composable
private fun MinimalIconCircleButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(
                when {
                    active -> LinkBlue.copy(alpha = 0.13f)
                    DshTheme.isLight -> ChipBg.copy(alpha = 0.8f)
                    else -> TopControlBg
                }
            )
            .clickable(onClick = onClick),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) LinkBlue else TextGray,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun MinimalTrajectoryFilterBar(
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    activeFilter: TrajectoryModel.RecordFilter,
    onSelectFilter: (TrajectoryModel.RecordFilter) -> Unit,
    errorCount: Int,
    expandToolsInline: Boolean,
    onToggleExpandTools: () -> Unit,
    showSubCalls: Boolean,
    onToggleSubCalls: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(SurfaceWhite)
                .border(0.75.dp, BorderLight.copy(alpha = 0.7f), RoundedCornerShape(9.dp))
                .padding(horizontal = 9.dp, vertical = 6.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = TextGray, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                singleLine = true,
                cursorBrush = SolidColor(LinkBlue),
                textStyle = TextStyle(color = TextWhite, fontSize = 12.sp),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (searchQuery.isEmpty()) Text("筛选工具、思考或 #序号", color = TextGray.copy(alpha = 0.75f), fontSize = 12.sp)
                    inner()
                },
            )
            if (searchQuery.isNotEmpty()) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "清空",
                    tint = TextGray,
                    modifier = Modifier
                        .size(14.dp)
                        .clickable { onSearchChange("") },
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            MinimalFilterChip("全部", activeFilter == TrajectoryModel.RecordFilter.ALL) {
                onSelectFilter(TrajectoryModel.RecordFilter.ALL)
            }
            MinimalFilterChip("模型", activeFilter == TrajectoryModel.RecordFilter.MODEL, dotColor = TrajPurple) {
                onSelectFilter(toggleFilter(activeFilter, TrajectoryModel.RecordFilter.MODEL))
            }
            MinimalFilterChip("工具", activeFilter == TrajectoryModel.RecordFilter.TOOL, dotColor = TraceSuccessGreen) {
                onSelectFilter(toggleFilter(activeFilter, TrajectoryModel.RecordFilter.TOOL))
            }
            if (errorCount > 0) {
                MinimalFilterChip("错误 $errorCount", activeFilter == TrajectoryModel.RecordFilter.ERROR, dotColor = TraceErrorRed) {
                    onSelectFilter(toggleFilter(activeFilter, TrajectoryModel.RecordFilter.ERROR))
                }
            }
            MinimalFilterChip("详参", expandToolsInline, onClick = onToggleExpandTools)
            MinimalFilterChip("子调用", showSubCalls, onClick = onToggleSubCalls)
        }
    }
}

@Composable
private fun MinimalFilterChip(
    label: String,
    active: Boolean,
    dotColor: Color? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) LinkBlue.copy(alpha = 0.13f) else ChipBg.copy(alpha = 0.7f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = label,
            fontSize = 11.sp,
            color = if (active) LinkBlue else TextGray,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

/**
 * 单 Canvas 微缩时间轴：将数十条轨迹绘制在一条 4dp 柔和胶囊轨中，
 * 零子 Composable 布局开销，支持点击精准定位跳转。
 */
@Composable
private fun MinimalTimelineScrubBar(
    segments: List<TimelineSegment>,
    selectedRecordId: String?,
    onSelectRecordId: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackBg = BorderLight.copy(alpha = 0.32f)
    val selectedIndicator = TextWhite
    Canvas(
        modifier = modifier
            .height(14.dp)
            .pointerInput(segments, onSelectRecordId) {
                detectTapGestures { offset ->
                    if (size.width > 0) {
                        val hit = hitTestTimelineSegment(segments, offset.x / size.width.toFloat())
                        if (hit != null) onSelectRecordId(hit.recordId)
                    }
                }
            },
    ) {
        val barH = 4.dp.toPx()
        val barTop = (size.height - barH) / 2f
        val barRadius = CornerRadius(barH / 2f, barH / 2f)
        val gap = 1.5.dp.toPx()
        val totalW = size.width

        // 柔和底轨
        drawRoundRect(
            color = trackBg,
            topLeft = Offset(0f, barTop),
            size = Size(totalW, barH),
            cornerRadius = barRadius,
        )

        val segRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        for (i in segments.indices) {
            val seg = segments[i]
            val x0 = seg.startFraction * totalW
            val x1 = seg.endFraction * totalW
            val w = (x1 - x0 - gap).coerceAtLeast(2.dp.toPx()).coerceAtMost(totalW - x0)
            if (w <= 0f) continue
            val isSel = seg.recordId == selectedRecordId
            val top = if (isSel) barTop - 1.5.dp.toPx() else barTop
            val h = if (isSel) barH + 3.dp.toPx() else barH
            drawRoundRect(
                color = if (isSel) seg.color else seg.color.copy(alpha = 0.58f),
                topLeft = Offset(x0, top),
                size = Size(w, h),
                cornerRadius = segRadius,
            )
            if (isSel) {
                val dotX = (x0 + w / 2f).coerceIn(2.dp.toPx(), totalW - 2.dp.toPx())
                drawCircle(
                    color = selectedIndicator,
                    radius = 1.5.dp.toPx(),
                    center = Offset(dotX, size.height / 2f),
                )
            }
        }
    }
}

@Composable
private fun LoadOlderHistoryRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(ChipBg.copy(alpha = 0.75f))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp),
    ) {
        Icon(Icons.Filled.History, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text("加载更早轨迹", fontSize = 12.sp, color = LinkBlue, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RightSidebarModeTabs(
    selectedTab: String,
    onSelectTab: (String) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            // 深色模式顶部「轨迹 / 性能用量」卡片统一 #353638 深灰；浅色保持原底色
            .background(if (DshTheme.isLight) BorderLight.copy(alpha = 0.42f) else TopControlBg)
            .padding(3.dp),
    ) {
        SidebarModeTabPill(
            icon = Icons.Filled.Timeline,
            label = "轨迹",
            selected = selectedTab != "usage",
            modifier = Modifier.weight(1f),
            onClick = { onSelectTab("trajectory") },
        )
        SidebarModeTabPill(
            icon = Icons.Filled.Speed,
            label = "性能用量",
            selected = selectedTab == "usage",
            modifier = Modifier.weight(1f),
            onClick = { onSelectTab("usage") },
        )
    }
}

@Composable
private fun SidebarModeTabPill(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(shape)
            .background(
                when {
                    !selected -> Color.Transparent
                    DshTheme.isLight -> SurfaceWhite
                    else -> TopControlBg
                }
            )
            .then(
                if (selected) Modifier.border(0.5.dp, BorderLight.copy(alpha = 0.7f), shape)
                else Modifier,
            )
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) LinkBlue else TextGray,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) TextWhite else TextGray,
            maxLines = 1,
        )
    }
}

internal enum class UsageLayoutTier {
    COMFORTABLE,
    COMPACT,
    ULTRA_COMPACT,
}

/**
 * 性能用量页自适应密度档位（根据实际视口高度、宽度与字体缩放动态决定）：
 * - 常规手机：一页完整展示全部四张卡片（主机信息 / 上下文已用 / 会话统计 / Token 用量），无需滚动
 * - 小屏 / 超小屏：逐级收紧边距、圆环直径与字号，尽最大可能仍一页展示；极端超小屏由 verticalScroll 兜底不截断
 */
internal data class UsagePageLayoutSpec(
    val tier: UsageLayoutTier,
    val cardGapDp: Float,
    val cardPadHDp: Float,
    val cardPadVDp: Float,
    val dividerPadVDp: Float,
    val ringSizeDp: Float,
    val ringStrokeDp: Float,
    val titleFontSp: Float,
    val metricLabelSp: Float,
    val metricValueSp: Float,
    val barHeightDp: Float,
)

internal fun computeUsageLayoutSpec(
    availHeightDp: Float,
    availWidthDp: Float,
    fontScale: Float = 1f,
): UsagePageLayoutSpec {
    val safeScale = fontScale.coerceIn(0.85f, 2.0f)
    val effectiveH = availHeightDp / safeScale
    return when {
        effectiveH >= 560f && availWidthDp >= 280f -> UsagePageLayoutSpec(
            tier = UsageLayoutTier.COMFORTABLE,
            cardGapDp = 9f,
            cardPadHDp = 13f,
            cardPadVDp = 10f,
            dividerPadVDp = 7f,
            ringSizeDp = 48f,
            ringStrokeDp = 4.6f,
            titleFontSp = 13f,
            metricLabelSp = 11.5f,
            metricValueSp = 12f,
            barHeightDp = 6f,
        )
        effectiveH >= 435f && availWidthDp >= 235f -> UsagePageLayoutSpec(
            tier = UsageLayoutTier.COMPACT,
            cardGapDp = 7f,
            cardPadHDp = 11f,
            cardPadVDp = 8f,
            dividerPadVDp = 5.5f,
            ringSizeDp = 41f,
            ringStrokeDp = 4.1f,
            titleFontSp = 12.5f,
            metricLabelSp = 11f,
            metricValueSp = 11.5f,
            barHeightDp = 5.5f,
        )
        else -> UsagePageLayoutSpec(
            tier = UsageLayoutTier.ULTRA_COMPACT,
            cardGapDp = 5f,
            cardPadHDp = 9f,
            cardPadVDp = 6.5f,
            dividerPadVDp = 4.5f,
            ringSizeDp = 35f,
            ringStrokeDp = 3.6f,
            titleFontSp = 12f,
            metricLabelSp = 10.5f,
            metricValueSp = 11f,
            barHeightDp = 5f,
        )
    }
}

@Composable
private fun PerformanceUsageTab(
    perf: PerformanceUsageSummary,
    hostLabel: String = "",
    hostRemoteUrl: String? = null,
    onFetchGatewaySystemStats: (suspend () -> Result<DeviceSystemStats>)? = null,
    hostScreenSection: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val sidebarMotion = com.dsh.remote.ui.screens.LocalSidebarMoving.current
    val sidebarPresence = com.dsh.remote.ui.screens.LocalSidebarPresence.current
    var deviceStats by remember(onFetchGatewaySystemStats) { mutableStateOf<DeviceSystemStats?>(null) }
    var statsError by remember(onFetchGatewaySystemStats) { mutableStateOf<String?>(null) }

    LaunchedEffect(onFetchGatewaySystemStats, sidebarMotion, sidebarPresence) {
        if (onFetchGatewaySystemStats == null) {
            deviceStats = null
            statsError = null
            return@LaunchedEffect
        }
        while (isActive) {
            if (!sidebarMotion.moving && sidebarPresence.rightVisible) {
                onFetchGatewaySystemStats()
                    .onSuccess { stats ->
                        deviceStats = stats
                        statsError = null
                    }
                    .onFailure { err ->
                        statsError = err.message ?: "网关系统信息获取失败"
                    }
            }
            delay(2_500L)
        }
    }

    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val layoutSpec = computeUsageLayoutSpec(
            availHeightDp = maxHeight.value,
            availWidthDp = maxWidth.value,
            fontScale = fontScale,
        )
        // 一页完整呈现四张核心卡片；超小屏或特大字体自动切换更紧凑档位并由 verticalScroll 兜底防截断
        Column(
            verticalArrangement = Arrangement.spacedBy(layoutSpec.cardGapDp.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            // 卡片 0（顶部）：物理主屏幕实时显示 / 横屏 / 接管（位于「主机信息」正上方）
            hostScreenSection?.invoke()

            // 卡片 1：网关宿主机实时状态（CPU / 内存 / 磁盘 / 运行时长与启动时间）
            GatewayHostSystemCard(
                stats = deviceStats,
                errorMessage = statsError,
                hostLabel = hostLabel,
                hostRemoteUrl = hostRemoteUrl,
                compact = true,
                layoutSpec = layoutSpec,
            )

            // 卡片 2：上下文已用（占比 + 分段进度条 + 三项明细）
            BotContextUsageCard(
                perf = perf,
                compact = true,
                layoutSpec = layoutSpec,
            )

            // 卡片 3：会话统计（2×2 紧凑网格：模型用时 / 工具用时 / 首字 TTFT / 输出速度 TPS）
            SessionStatsCompactCard(
                perf = perf,
                layoutSpec = layoutSpec,
            )

            // 卡片 4：Token 用量（总 Token + 2×2 紧凑网格）
            BotTokenUsageCard(
                perf = perf,
                compact = true,
                layoutSpec = layoutSpec,
            )
        }
    }
}

/** 性能用量卡片统一的柔和语义图标徽章，取代生硬的纯单色图标。 */
@Composable
private fun UsageCardIconBadge(
    icon: ImageVector,
    tint: Color,
    isUltra: Boolean,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(if (isUltra) 20.dp else 22.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(tint.copy(alpha = 0.12f)),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (isUltra) 12.dp else 13.dp),
        )
    }
}

/** 性能用量卡片通用的浅底微瓦片：上下结构清晰隔离相邻指标，彻底解决两列文字粘连串行问题。 */
@Composable
private fun UsageMetricTile(
    label: String,
    value: String,
    dotColor: Color? = null,
    valueColor: Color = TextWhite,
    monoValue: Boolean = false,
    isUltra: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.78f else 0.55f))
            .padding(
                horizontal = if (isUltra) 7.dp else 10.dp,
                vertical = if (isUltra) 5.dp else 7.dp,
            ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(if (isUltra) 5.dp else 5.5.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                fontSize = if (isUltra) 9.5.sp else 10.5.sp,
                color = TextGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(if (isUltra) 2.dp else 3.dp))
        Text(
            text = value,
            fontSize = if (isUltra) 11.5.sp else 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = if (monoValue) FontFamily.Monospace else FontFamily.SansSerif,
            style = TextStyle(fontFeatureSettings = "tnum"),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SessionStatsCompactCard(
    perf: PerformanceUsageSummary,
    layoutSpec: UsagePageLayoutSpec,
    modifier: Modifier = Modifier,
) {
    val isUltra = layoutSpec.tier == UsageLayoutTier.ULTRA_COMPACT
    val tileGap = if (isUltra) 5.dp else 7.dp
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(0.65.dp, BorderLight.copy(alpha = 0.65f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(
                horizontal = layoutSpec.cardPadHDp.dp,
                vertical = (layoutSpec.cardPadVDp + 1f).dp,
            ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                UsageCardIconBadge(
                    icon = Icons.Filled.Speed,
                    tint = TraceSuccessGreen,
                    isUltra = isUltra,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "会话统计",
                    fontSize = layoutSpec.titleFontSp.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${perf.turns} 轮 · ${perf.steps} 步",
                    fontSize = if (isUltra) 10.sp else 11.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = TextWhite.copy(alpha = 0.82f),
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.85f else 0.6f))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                )
            }
            Spacer(Modifier.height(if (isUltra) 7.dp else 10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(tileGap),
                modifier = Modifier.fillMaxWidth(),
            ) {
                UsageMetricTile(
                    label = "模型用时",
                    value = formatChineseDuration(perf.modelMs),
                    monoValue = false,
                    isUltra = isUltra,
                    modifier = Modifier.weight(1f),
                )
                UsageMetricTile(
                    label = "工具用时",
                    value = formatChineseDuration(perf.toolMs),
                    monoValue = false,
                    isUltra = isUltra,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(tileGap))
            Row(
                horizontalArrangement = Arrangement.spacedBy(tileGap),
                modifier = Modifier.fillMaxWidth(),
            ) {
                UsageMetricTile(
                    label = "首字 TTFT",
                    value = perf.avgTtftMs?.let { formatChineseDuration(it.roundToInt().toLong()) } ?: "—",
                    monoValue = false,
                    isUltra = isUltra,
                    modifier = Modifier.weight(1f),
                )
                UsageMetricTile(
                    label = "输出速度",
                    value = perf.speedText ?: "—",
                    valueColor = if (perf.speedText != null) LinkBlue else TextGray,
                    monoValue = true,
                    isUltra = isUltra,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 上下文已用卡片（支持根据屏幕尺寸自适应的一页紧凑展示）。
 */
@Composable
internal fun BotContextUsageCard(
    perf: PerformanceUsageSummary,
    compact: Boolean = false,
    layoutSpec: UsagePageLayoutSpec? = null,
    modifier: Modifier = Modifier,
) {
    val padH = (layoutSpec?.cardPadHDp ?: if (compact) 13f else 14f).dp
    val padV = ((layoutSpec?.cardPadVDp ?: if (compact) 10f else 14f) + if (compact) 1f else 0f).dp
    val isUltra = layoutSpec?.tier == UsageLayoutTier.ULTRA_COMPACT
    val pctColor = when {
        perf.compactionPercent >= 85 -> TrajRed
        perf.compactionPercent >= 65 -> TrajOrange
        else -> CtxMsgBlue
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(0.65.dp, BorderLight.copy(alpha = if (compact) 0.65f else 0.85f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (compact) {
            Column(Modifier.padding(horizontal = padH, vertical = padV)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    UsageCardIconBadge(
                        icon = AgentTraceGlyph.CONTEXT_INJECTION.imageVector,
                        tint = CtxMsgBlue,
                        isUltra = isUltra,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "上下文已用",
                        fontSize = (layoutSpec?.titleFontSp ?: 13f).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextWhite,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${perf.compactionPercent}%",
                        fontSize = if (isUltra) 11.sp else 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = pctColor,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(pctColor.copy(alpha = 0.11f))
                            .padding(horizontal = 5.5.dp, vertical = 1.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${formatContextShort(perf.contextUsedTokens)} / ${formatWindowLabel(perf.contextWindowTokens)}",
                        fontSize = (layoutSpec?.metricValueSp ?: 11.5f).sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(if (isUltra) 7.dp else 9.dp))
                SegmentedContextBar(
                    totalWindow = perf.contextWindowTokens,
                    usedTotal = perf.contextUsedTokens,
                    systemTokens = perf.systemPromptTokens,
                    toolTokens = perf.toolDefTokens,
                    conversationTokens = perf.conversationTokens,
                    barHeight = (layoutSpec?.barHeightDp ?: 6f).dp,
                )
                Spacer(Modifier.height(if (isUltra) 7.dp else 9.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (isUltra) 5.dp else 6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CompactContextLegendCell(CtxSysSlate, "系统提示词", formatContextShort(perf.systemPromptTokens), isUltra, Modifier.weight(1f))
                    CompactContextLegendCell(TrajPurple, "工具定义", formatContextShort(perf.toolDefTokens), isUltra, Modifier.weight(1f))
                    CompactContextLegendCell(CtxMsgBlue, "对话消息", formatContextShort(perf.conversationTokens), isUltra, Modifier.weight(1f))
                }
            }
        } else {
            Column(Modifier.padding(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    UsageCardIconBadge(
                        icon = AgentTraceGlyph.CONTEXT_INJECTION.imageVector,
                        tint = CtxMsgBlue,
                        isUltra = false,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text("上下文已用", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${perf.compactionPercent}%",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = pctColor,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${formatContextShort(perf.contextUsedTokens)} / ${formatWindowLabel(perf.contextWindowTokens)}",
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray,
                    )
                }

                Spacer(Modifier.height(10.dp))
                SegmentedContextBar(
                    totalWindow = perf.contextWindowTokens,
                    usedTotal = perf.contextUsedTokens,
                    systemTokens = perf.systemPromptTokens,
                    toolTokens = perf.toolDefTokens,
                    conversationTokens = perf.conversationTokens,
                )
                Spacer(Modifier.height(12.dp))

                ContextLegendRow(CtxSysSlate, "系统提示词", formatContextShort(perf.systemPromptTokens))
                Spacer(Modifier.height(6.dp))
                ContextLegendRow(TrajPurple, "工具定义", formatContextShort(perf.toolDefTokens))
                Spacer(Modifier.height(6.dp))
                ContextLegendRow(CtxMsgBlue, "对话消息", formatContextShort(perf.conversationTokens))
            }
        }
    }
}

@Composable
private fun CompactContextLegendCell(
    dotColor: Color,
    label: String,
    value: String,
    ultraCompact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.Start,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.78f else 0.55f))
            .padding(horizontal = if (ultraCompact) 6.dp else 8.dp, vertical = if (ultraCompact) 4.5.dp else 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(if (ultraCompact) 5.dp else 5.5.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(if (ultraCompact) 3.5.dp else 4.5.dp))
            Text(
                text = label,
                fontSize = if (ultraCompact) 9.5.sp else 10.sp,
                color = TextGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(if (ultraCompact) 1.5.dp else 2.5.dp))
        Text(
            text = value,
            fontSize = if (ultraCompact) 11.5.sp else 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = TextWhite,
            maxLines = 1,
        )
    }
}

/** 单 Canvas 绘制 Token 构成比例条（缓存读取青绿 / 未缓存输入蓝 / 输出紫），直观呈现缓存命中效率。 */
@Composable
private fun TokenBreakdownBar(
    cacheRead: Long,
    uncachedInput: Long,
    output: Long,
    cacheWrite: Long,
    barHeight: androidx.compose.ui.unit.Dp = 5.5.dp,
) {
    val total = (cacheRead + uncachedInput + output + cacheWrite).coerceAtLeast(0L)
    val trackColor = BorderLight.copy(alpha = 0.42f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        if (total <= 0L) return@Canvas
        val w = size.width
        val h = size.height
        val gap = 1.5.dp.toPx()
        var x = 0f
        fun drawSeg(amount: Long, color: Color) {
            if (amount <= 0L || x >= w) return
            val frac = amount.toFloat() / total.toFloat()
            val segW = (w * frac).coerceAtLeast(3.dp.toPx()).coerceAtMost(w - x)
            if (segW > 0f) {
                drawRect(color = color, topLeft = Offset(x, 0f), size = Size(segW, h))
                x += segW + gap
            }
        }
        drawSeg(cacheRead, TraceSuccessGreen)
        drawSeg(uncachedInput, CtxMsgBlue)
        drawSeg(cacheWrite, TrajOrange)
        drawSeg(output, TrajPurple)
    }
}

/**
 * Token 用量卡片（支持根据屏幕尺寸自适应的一页紧凑展示）。
 */
@Composable
internal fun BotTokenUsageCard(
    perf: PerformanceUsageSummary,
    compact: Boolean = false,
    layoutSpec: UsagePageLayoutSpec? = null,
    showInlineMeta: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val padH = (layoutSpec?.cardPadHDp ?: if (compact) 13f else 14f).dp
    val padV = ((layoutSpec?.cardPadVDp ?: if (compact) 10f else 14f) + if (compact) 1f else 0f).dp
    val titleSp = layoutSpec?.titleFontSp ?: 13f
    val isUltra = layoutSpec?.tier == UsageLayoutTier.ULTRA_COMPACT
    val tileGap = if (isUltra) 5.dp else 7.dp
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(0.65.dp, BorderLight.copy(alpha = if (compact) 0.65f else 0.85f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (compact) {
            Column(Modifier.padding(horizontal = padH, vertical = padV)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    UsageCardIconBadge(
                        icon = Icons.Filled.Storage,
                        tint = TrajPurple,
                        isUltra = isUltra,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text("Token 用量", fontSize = titleSp.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                    val meta = buildList {
                        if (perf.turns > 0 || perf.steps > 0) add("${perf.turns}轮${perf.steps}步")
                        perf.speedText?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }.joinToString(" · ")
                    if (meta.isNotBlank() && showInlineMeta) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = meta,
                            fontSize = 10.sp,
                            color = TextGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = formatCommaTokens(perf.totalTokens),
                        fontSize = if (isUltra) 12.sp else 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = TextWhite,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(2.5.dp))
                    Text(
                        text = "tok",
                        fontSize = if (isUltra) 9.5.sp else 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(if (isUltra) 7.dp else 9.dp))
                TokenBreakdownBar(
                    cacheRead = perf.cacheReadTokens,
                    uncachedInput = perf.uncachedInputTokens,
                    output = perf.outputTokens,
                    cacheWrite = perf.cacheWriteTokens,
                    barHeight = (layoutSpec?.barHeightDp ?: 5.5f).dp,
                )
                Spacer(Modifier.height(if (isUltra) 7.dp else 9.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(tileGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val hitColor = when {
                        (perf.cacheHitPercent ?: 0) >= 75 -> TraceSuccessGreen
                        (perf.cacheHitPercent ?: 0) >= 40 -> LinkBlue
                        else -> TextWhite
                    }
                    UsageMetricTile(
                        label = "缓存命中",
                        value = perf.cacheHitPercent?.let { "$it%" } ?: "—",
                        dotColor = TraceSuccessGreen,
                        valueColor = if (perf.cacheHitPercent != null) hitColor else TextGray,
                        monoValue = true,
                        isUltra = isUltra,
                        modifier = Modifier.weight(1f),
                    )
                    UsageMetricTile(
                        label = "未缓存输入",
                        value = formatCommaTokens(perf.uncachedInputTokens),
                        dotColor = CtxMsgBlue,
                        monoValue = true,
                        isUltra = isUltra,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(tileGap))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(tileGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    UsageMetricTile(
                        label = "缓存读取",
                        value = formatCommaTokens(perf.cacheReadTokens),
                        dotColor = TraceSuccessGreen,
                        monoValue = true,
                        isUltra = isUltra,
                        modifier = Modifier.weight(1f),
                    )
                    UsageMetricTile(
                        label = "输出",
                        value = formatCommaTokens(perf.outputTokens),
                        dotColor = TrajPurple,
                        monoValue = true,
                        isUltra = isUltra,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (perf.cacheWriteTokens > 0L) {
                    Spacer(Modifier.height(tileGap))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.78f else 0.55f))
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(TrajOrange))
                        Spacer(Modifier.width(5.dp))
                        Text("缓存写入", fontSize = 10.5.sp, color = TextGray, modifier = Modifier.weight(1f))
                        Text(
                            "${formatCommaTokens(perf.cacheWriteTokens)} tok",
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            color = TextWhite,
                        )
                    }
                }
            }
        } else {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    UsageCardIconBadge(icon = Icons.Filled.Storage, tint = TrajPurple, isUltra = false)
                    Spacer(Modifier.width(7.dp))
                    Text("Token 用量", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite, modifier = Modifier.weight(1f))
                    Text(
                        "${formatCommaTokens(perf.totalTokens)} tok",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = TextWhite,
                    )
                }
                Spacer(Modifier.height(10.dp))
                TokenBreakdownBar(
                    cacheRead = perf.cacheReadTokens,
                    uncachedInput = perf.uncachedInputTokens,
                    output = perf.outputTokens,
                    cacheWrite = perf.cacheWriteTokens,
                )
                Spacer(Modifier.height(10.dp))
                UsageStatRow("缓存命中", perf.cacheHitPercent?.let { "$it%" } ?: "—")
                Spacer(Modifier.height(7.dp))
                UsageStatRow("未缓存输入", "${formatCommaTokens(perf.uncachedInputTokens)} tok")
                Spacer(Modifier.height(7.dp))
                UsageStatRow("缓存读取", "${formatCommaTokens(perf.cacheReadTokens)} tok")
                if (perf.cacheWriteTokens > 0L) {
                    Spacer(Modifier.height(7.dp))
                    UsageStatRow("缓存写入", "${formatCommaTokens(perf.cacheWriteTokens)} tok")
                }
                Spacer(Modifier.height(7.dp))
                UsageStatRow("输出", "${formatCommaTokens(perf.outputTokens)} tok")
            }
        }
    }
}

/**
 * 统一网关主机信息卡片：数据 100% 来自网关 `/botmode/api/system`（含 CPU / 内存 / 磁盘 / 开机时长与电脑启动时间）。
 */
@Composable
internal fun GatewayHostSystemCard(
    stats: DeviceSystemStats?,
    errorMessage: String? = null,
    hostLabel: String = "",
    hostRemoteUrl: String? = null,
    compact: Boolean = false,
    layoutSpec: UsagePageLayoutSpec? = null,
    modifier: Modifier = Modifier,
) {
    val resolvedHost = stats?.hostLabel?.takeIf { it.isNotBlank() }
        ?: hostLabel.takeIf { it.isNotBlank() }
        ?: hostRemoteUrl?.removePrefix("https://")?.removePrefix("http://")?.substringBefore('/')?.takeIf { it.isNotBlank() }
    val bootTimeStr = remember(stats?.bootTimeIso, compact) {
        formatBootTimeLocal(stats?.bootTimeIso, compact = compact)
    }
    val uptimeStr = stats?.let { s ->
        s.uptimeFormatted?.takeIf { it.isNotBlank() } ?: formatUptimeDuration(s.uptimeMs)
    }
    val isLive = stats != null
    val statusColor = when {
        isLive -> TraceSuccessGreen
        !errorMessage.isNullOrBlank() -> TrajOrange
        else -> TextGray
    }
    val statusText = when {
        isLive -> "实时"
        !errorMessage.isNullOrBlank() -> "待连接"
        else -> "获取中"
    }
    val padH = (layoutSpec?.cardPadHDp ?: if (compact) 13f else 14f).dp
    val padV = ((layoutSpec?.cardPadVDp ?: if (compact) 10f else 14f) + if (compact) 1f else 0f).dp
    val titleSp = layoutSpec?.titleFontSp ?: if (compact) 13f else 14f
    val isUltra = layoutSpec?.tier == UsageLayoutTier.ULTRA_COMPACT

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(0.65.dp, BorderLight.copy(alpha = if (compact) 0.65f else 0.85f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = padH, vertical = padV)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                UsageCardIconBadge(
                    icon = Icons.Filled.Memory,
                    tint = LinkBlue,
                    isUltra = isUltra,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "主机信息",
                    fontSize = titleSp.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite,
                )
                if (resolvedHost != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = resolvedHost,
                        fontSize = if (isUltra) 9.5.sp else 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.85f else 0.6f))
                            .padding(horizontal = 5.5.dp, vertical = 1.5.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.11f))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(statusText, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = statusColor)
                }
            }

            Spacer(Modifier.height(if (isUltra) 8.dp else 11.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (isUltra) 5.dp else 7.dp),
            ) {
                UsageRingGauge(
                    percent = stats?.cpuPercent ?: 0,
                    label = "CPU",
                    detail = stats?.let { "${it.cpuCores} 核" } ?: "—",
                    baseColor = LinkBlue,
                    compact = compact,
                    ringSizeOverrideDp = layoutSpec?.ringSizeDp,
                    strokeOverrideDp = layoutSpec?.ringStrokeDp,
                    ultraCompact = isUltra,
                    modifier = Modifier.weight(1f),
                )
                UsageRingGauge(
                    percent = stats?.memoryPercent ?: 0,
                    label = "内存",
                    detail = stats?.let {
                        "${formatBytesCompact(it.memoryUsedBytes)}/${formatBytesCompact(it.memoryTotalBytes)}"
                    } ?: "—",
                    baseColor = TrajPurple,
                    compact = compact,
                    ringSizeOverrideDp = layoutSpec?.ringSizeDp,
                    strokeOverrideDp = layoutSpec?.ringStrokeDp,
                    ultraCompact = isUltra,
                    modifier = Modifier.weight(1f),
                )
                UsageRingGauge(
                    percent = stats?.diskPercent ?: 0,
                    label = "磁盘",
                    detail = stats?.let {
                        "${formatBytesCompact(it.diskUsedBytes)}/${formatBytesCompact(it.diskTotalBytes)}"
                    } ?: "—",
                    baseColor = TraceSuccessGreen,
                    compact = compact,
                    ringSizeOverrideDp = layoutSpec?.ringSizeDp,
                    strokeOverrideDp = layoutSpec?.ringStrokeDp,
                    ultraCompact = isUltra,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(if (isUltra) 7.dp else 10.dp))

            if (compact) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.75f else 0.52f))
                        .padding(horizontal = 9.dp, vertical = if (isUltra) 4.5.dp else 6.dp),
                ) {
                    if (stats == null && !errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            fontSize = if (isUltra) 10.sp else 10.5.sp,
                            color = TextGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Icon(
                            Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = TextGray.copy(alpha = 0.85f),
                            modifier = Modifier.size(12.dp),
                        )
                        Spacer(Modifier.width(4.5.dp))
                        Text(
                            text = uptimeStr?.let { "运行 $it" } ?: "获取主机状态中…",
                            fontSize = if (isUltra) 10.sp else 10.5.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            color = TextGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (!bootTimeStr.isNullOrBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "启动 $bootTimeStr",
                                fontSize = if (isUltra) 9.5.sp else 10.5.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                color = TextWhite.copy(alpha = 0.78f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            } else {
                UsageStatRow(
                    label = "开机时长",
                    value = uptimeStr ?: "—",
                )
                if (!bootTimeStr.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    UsageStatRow(
                        label = "启动时间",
                        value = bootTimeStr,
                    )
                }
                if (stats == null && !errorMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = errorMessage,
                        fontSize = 11.sp,
                        color = TextGray,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageRingGauge(
    percent: Int,
    label: String,
    detail: String,
    baseColor: Color = LinkBlue,
    compact: Boolean = false,
    ringSizeOverrideDp: Float? = null,
    strokeOverrideDp: Float? = null,
    ultraCompact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val clamped = percent.coerceIn(0, 100)
    val animatedFraction by animateFloatAsState(
        targetValue = clamped / 100f,
        animationSpec = tween(durationMillis = 450),
        label = "usageRingFraction",
    )
    val arcColor = when {
        clamped >= 85 -> TrajRed
        clamped >= 70 -> TrajOrange
        else -> baseColor
    }
    val trackColor = BorderLight.copy(alpha = if (DshTheme.isLight) 0.55f else 0.42f)
    val ringSize = (ringSizeOverrideDp ?: if (compact) 46f else 58f).dp
    val strokeDp = ((strokeOverrideDp ?: if (compact) 4.6f else 5.5f) + 0.4f).dp

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(ChipBg.copy(alpha = if (DshTheme.isLight) 0.65f else 0.45f))
            .padding(
                horizontal = if (ultraCompact) 3.dp else 5.dp,
                vertical = if (ultraCompact) 5.dp else 7.dp,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(ringSize),
        ) {
            Canvas(modifier = Modifier.size(ringSize)) {
                val stroke = strokeDp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                if (animatedFraction > 0f) {
                    drawArc(
                        color = arcColor,
                        startAngle = -90f,
                        sweepAngle = 360f * animatedFraction,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
            Text(
                text = "$clamped%",
                fontSize = if (ultraCompact) 10.sp else if (compact) 11.5.sp else 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = TextWhite,
            )
        }
        Spacer(Modifier.height(if (ultraCompact) 3.dp else if (compact) 4.5.dp else 6.dp))
        Text(
            text = label,
            fontSize = if (ultraCompact) 10.sp else if (compact) 11.sp else 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextWhite,
            maxLines = 1,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = detail,
            fontSize = if (ultraCompact) 8.5.sp else if (compact) 9.sp else 10.sp,
            fontFamily = FontFamily.Monospace,
            color = TextGray,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SegmentedContextBar(
    totalWindow: Long,
    usedTotal: Long,
    systemTokens: Long,
    toolTokens: Long,
    conversationTokens: Long,
    barHeight: androidx.compose.ui.unit.Dp = 7.dp,
) {
    val window = totalWindow.coerceAtLeast(1L).toFloat()
    val sysF = (systemTokens.toFloat() / window).coerceIn(0f, 1f)
    val toolF = (toolTokens.toFloat() / window).coerceIn(0f, (1f - sysF))
    val convF = (conversationTokens.toFloat() / window).coerceIn(0f, (1f - sysF - toolF))
    val extraUsedF = ((usedTotal - systemTokens - toolTokens - conversationTokens).coerceAtLeast(0L).toFloat() / window)
        .coerceIn(0f, (1f - sysF - toolF - convF).coerceAtLeast(0f))

    val trackColor = BorderLight.copy(alpha = 0.45f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        val w = size.width
        val h = size.height
        var x = 0f
        fun drawSeg(fraction: Float, color: Color) {
            if (fraction <= 0f) return
            val segW = (w * fraction).coerceAtLeast(3.dp.toPx()).coerceAtMost(w - x)
            if (segW > 0f) {
                drawRect(color = color, topLeft = androidx.compose.ui.geometry.Offset(x, 0f), size = androidx.compose.ui.geometry.Size(segW, h))
                x += segW + 1.5.dp.toPx()
            }
        }
        drawSeg(sysF, CtxSysSlate)
        drawSeg(toolF, TrajPurple)
        drawSeg(convF, CtxMsgBlue)
        if (sysF + toolF + convF == 0f && extraUsedF > 0f) {
            drawSeg(extraUsedF, CtxMsgBlue)
        }
    }
}

@Composable
private fun ContextLegendRow(dotColor: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(dotColor),
        )
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 13.sp, color = TextGray, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextWhite)
    }
}

@Composable
private fun UsageStatRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 13.sp, color = TextGray, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextWhite)
    }
}

@Composable
private fun BottomStatsAndContextBar(
    ledger: TrajectoryModel.Ledger,
    perf: PerformanceUsageSummary,
    onContextRingClick: () -> Unit,
) {
    val isDetailedPerf = DshTheme.prefs.performanceUsage != "compact"
    val primaryLine = remember(perf.turns, perf.steps, ledger.callCount, ledger.subCallCount, ledger.errorCount, isDetailedPerf) {
        if (!isDetailedPerf) {
            "上下文 ${formatContextShort(perf.contextUsedTokens)} / ${formatWindowLabel(perf.contextWindowTokens)}"
        } else {
            buildString {
                append("${perf.turns}轮 ${perf.steps}步 · ${ledger.callCount}调用")
                if (ledger.subCallCount > 0) append("+${ledger.subCallCount}")
                if (ledger.errorCount > 0) append(" · ${ledger.errorCount}错")
            }
        }
    }
    val secondaryLine = remember(
        perf.speedText,
        perf.totalTokens,
        perf.cacheHitPercent,
        perf.contextUsedTokens,
        perf.contextWindowTokens,
        isDetailedPerf,
    ) {
        buildList {
            perf.speedText?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (isDetailedPerf && perf.totalTokens > 0L) add(formatContextShort(perf.totalTokens).removePrefix("~"))
            perf.cacheHitPercent?.let { add("缓存 $it%") }
            if (isDetailedPerf) {
                add("${formatContextShort(perf.contextUsedTokens)}/${formatWindowLabel(perf.contextWindowTokens)}")
            }
        }.joinToString(" · ")
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = primaryLine,
                color = TextWhite.copy(alpha = 0.84f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (secondaryLine.isNotEmpty()) {
                Text(
                    text = secondaryLine,
                    color = TextGray.copy(alpha = 0.88f),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        // 精巧上下文进度微胶囊，点击直达「性能用量」页
        val chipShape = RoundedCornerShape(10.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(chipShape)
                .background(ChipBg.copy(alpha = 0.85f))
                .border(0.5.dp, BorderLight.copy(alpha = 0.7f), chipShape)
                .clickable(onClick = onContextRingClick)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            CircularContextRing(percent = perf.compactionPercent)
            Spacer(Modifier.width(5.dp))
            Text(
                text = "${perf.compactionPercent}%",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = TextWhite,
            )
        }
    }
}

@Composable
private fun CircularContextRing(percent: Int) {
    val fraction = (percent.coerceIn(0, 100)) / 100f
    val arcColor = when {
        percent >= 85 -> TrajRed
        percent >= 65 -> TrajOrange
        else -> LinkBlue
    }
    val trackColor = BorderLight
    Canvas(modifier = Modifier.size(16.dp)) {
        val stroke = 2.4.dp.toPx()
        val inset = stroke / 2f
        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        if (fraction > 0f) {
            drawArc(
                color = arcColor,
                startAngle = -90f,
                sweepAngle = 360f * fraction,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

private fun toggleFilter(current: TrajectoryModel.RecordFilter, target: TrajectoryModel.RecordFilter): TrajectoryModel.RecordFilter =
    if (current == target) TrajectoryModel.RecordFilter.ALL else target

/** 轨迹节点克制语义配色：模型步用淡紫区分思考主干，工具步用柔和青绿，错误用红、运行中用蓝。 */
private fun recordAccentColor(rec: TrajectoryModel.Record): Color = when {
    rec.isError -> TraceErrorRed
    rec.isRunning -> TraceRunningBlue
    rec.kind == TrajectoryModel.RecordKind.MODEL -> TrajPurple
    rec.kind == TrajectoryModel.RecordKind.COMPACTED -> TrajCyan
    rec.isInputCategory -> LinkBlue
    else -> TraceSuccessGreen
}

@Composable
private fun TurnHeaderCard(
    group: TrajectoryModel.TurnGroup,
    collapsed: Boolean,
    turnKey: Int,
    onToggle: (turnKey: Int, currentlyCollapsed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val stateColor = traceStateColor(isError = group.errorCount > 0, isRunning = group.hasRunning)
    val summaryParts = remember(group.hasRunning, group.callCount, group.durationLabel, group.errorCount) {
        buildList {
            if (group.hasRunning) add("运行中")
            if (group.callCount > 0) add("${group.callCount}调用")
            if (group.durationLabel.isNotEmpty()) add(group.durationLabel)
            if (group.errorCount > 0) add("${group.errorCount}错")
        }.joinToString(" · ")
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(ChipBg.copy(alpha = 0.65f))
            .clickable { onToggle(turnKey, collapsed) }
            .padding(horizontal = 8.dp, vertical = 5.5.dp),
    ) {
        Icon(
            imageVector = if (collapsed) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = TextGray,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(stateColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = group.title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextWhite,
            modifier = Modifier.weight(1f),
        )
        if (summaryParts.isNotEmpty()) {
            Text(
                text = summaryParts,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                color = if (group.errorCount > 0 || group.hasRunning) stateColor else TextGray,
                maxLines = 1,
            )
        }
    }
}

/**
 * 极简无框时间线节点行：
 * - 完全消除 `IntrinsicSize.Min`、多余嵌套 `Surface` 和默认 `animateFloatAsState`，大幅降低滑动掉帧；
 * - 左侧连续时间轴通过 `drawBehind` 在绘制阶段零测量开销绘制；
 * - 平时保持高密度极简两行排版，仅在点击展开时渲染精致轻卡片详单。
 */
@Composable
private fun TrajectoryRecordRow(
    record: TrajectoryModel.Record,
    isFirstInTurn: Boolean,
    isLastInTurn: Boolean,
    isExpanded: Boolean,
    isHighlighted: Boolean,
    expandToolInline: Boolean,
    allowPulseAnimation: Boolean,
    onToggleExpand: (String) -> Unit,
) {
    val glyph = glyphForTrajectoryRecord(record)
    val accent = recordAccentColor(record)
    val isSubTool = record.kind == TrajectoryModel.RecordKind.SUBTOOL
    val railColor = BorderLight.copy(alpha = 0.72f)
    val nodeDiameter = if (isSubTool) 18.dp else 20.dp
    val iconSize = if (isSubTool) 10.5.dp else 11.5.dp
    val leftIndent = if (isSubTool) 12.dp else 0.dp
    val rowShape = RoundedCornerShape(10.dp)

    val rowBg = when {
        record.isError -> TraceErrorRed.copy(alpha = if (isExpanded) 0.07f else 0.04f)
        record.isRunning -> TraceRunningBlue.copy(alpha = if (isExpanded) 0.08f else 0.04f)
        isExpanded -> SurfaceWhite
        isHighlighted -> SurfaceWhite.copy(alpha = 0.85f)
        else -> Color.Transparent
    }

    val rowBorderColor = when {
        record.isError -> TraceErrorRed.copy(alpha = 0.35f)
        record.isRunning -> TraceRunningBlue.copy(alpha = 0.35f)
        isExpanded -> BorderLight.copy(alpha = 0.85f)
        isHighlighted -> accent.copy(alpha = 0.32f)
        else -> Color.Transparent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val railX = (leftIndent + 12.dp).toPx()
                val nodeCenterY = 19.dp.toPx()
                val halfNodeGap = (nodeDiameter / 2 + 2.dp).toPx()
                val strokePx = 1.25.dp.toPx()
                if (!isFirstInTurn) {
                    val topEnd = (nodeCenterY - halfNodeGap).coerceAtLeast(0f)
                    if (topEnd > 0f) {
                        drawLine(
                            color = railColor,
                            start = Offset(railX, 0f),
                            end = Offset(railX, topEnd),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                if (!isLastInTurn) {
                    val bottomStart = (nodeCenterY + halfNodeGap).coerceAtMost(size.height)
                    if (size.height > bottomStart) {
                        drawLine(
                            color = railColor,
                            start = Offset(railX, bottomStart),
                            end = Offset(railX, size.height),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
            .padding(start = leftIndent, top = 2.dp, bottom = if (isExpanded) 6.dp else 2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(rowBg)
                .then(
                    if (rowBorderColor != Color.Transparent) {
                        Modifier.border(0.75.dp, rowBorderColor, rowShape)
                    } else {
                        Modifier
                    },
                )
                .clickable { onToggleExpand(record.id) }
                .padding(start = 2.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        ) {
            // 左侧 20dp 轻量语义节点圆点
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp),
            ) {
                if (record.isRunning && allowPulseAnimation) {
                    AgentSvgBadge(
                        glyph = glyph,
                        overrideColor = accent,
                        boxSize = nodeDiameter,
                        iconSize = iconSize,
                        cornerRadius = nodeDiameter / 2,
                        tintedBadge = true,
                        activePulse = true,
                    )
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(nodeDiameter)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.12f)),
                    ) {
                        AgentSvgIcon(
                            glyph = glyph,
                            tint = accent,
                            modifier = Modifier.size(iconSize),
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            // 右侧主内容：两行极简信息排布
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "#${record.index}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray.copy(alpha = 0.78f),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = record.title,
                        fontSize = 12.5.sp,
                        fontWeight = if (record.isModelCategory || isExpanded) FontWeight.SemiBold else FontWeight.Medium,
                        color = when {
                            record.isError -> TraceErrorRed
                            record.isRunning -> TraceRunningBlue
                            else -> TextWhite
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))

                    // 右侧极简指标：Token + 纯文本耗时（仅运行中/报错突出语义色，告别满屏绿框）
                    val tok = record.compactTokenLabel
                    if (tok != null) {
                        Text(
                            text = tok,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = TextGray.copy(alpha = 0.72f),
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(5.dp))
                    }
                    val statusOrDur = when {
                        record.isRunning -> "运行中"
                        record.isError && record.durationLabel != "—" -> "报错·${record.durationLabel}"
                        record.isError -> "报错"
                        record.durationLabel != "—" -> record.durationLabel
                        else -> ""
                    }
                    if (statusOrDur.isNotEmpty()) {
                        Text(
                            text = statusOrDur,
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (record.isError || record.isRunning) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                record.isError -> TraceErrorRed
                                record.isRunning -> TraceRunningBlue
                                else -> TextGray.copy(alpha = 0.82f)
                            },
                            maxLines = 1,
                        )
                    }
                }

                if (record.summary.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = record.summary,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray.copy(alpha = 0.85f),
                        maxLines = if (isExpanded) 3 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (expandToolInline && !isExpanded && record.isToolCategory && record.inputDetail.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = record.inputDetail.take(160),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextGray,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(CodeBg)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }

                // 仅在点击展开后才挂载详情树，平时 0 隐藏子树开销
                if (isExpanded) {
                    InlineTrajectoryDetail(record = record)
                }
            }
        }
    }
}

@Composable
private fun InlineTrajectoryDetail(record: TrajectoryModel.Record) {
    val clipboard = LocalClipboardManager.current
    val initialTab = if (record.inputDetail.isBlank() && (record.outputDetail.isNotBlank() || record.thinkingDetail.isNotBlank())) 1 else 0
    var tab by remember(record.id) { mutableIntStateOf(initialTab) }
    val tabs = remember { listOf("输入", "输出与思考", "JSON") }

    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = BorderLight.copy(alpha = 0.65f),
            modifier = Modifier.padding(vertical = 7.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            tabs.forEachIndexed { idx, label ->
                val active = tab == idx
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) LinkBlue else TextGray,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (active) LinkBlue.copy(alpha = 0.12f) else ChipBg.copy(alpha = 0.7f))
                        .clickable { tab = idx }
                        .padding(horizontal = 8.dp, vertical = 3.5.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = "seq ${record.seq}",
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = TextGray.copy(alpha = 0.75f),
            )
        }
        Spacer(Modifier.height(7.dp))
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            when (tab) {
                0 -> {
                    DetailMetaRow("类型", record.kind.name)
                    if (record.toolName.isNotBlank()) DetailMetaRow("工具", record.toolName)
                    if (record.callId.isNotBlank()) DetailMetaRow("Call ID", record.callId)
                    if (record.inputTokens != null || record.outputTokens != null) {
                        DetailMetaRow(
                            "Token",
                            "入 ${record.inputTokens ?: 0} · 缓存 ${record.cacheReadTokens ?: 0} · 出 ${record.outputTokens ?: 0}" +
                                if ((record.thinkTokens ?: 0) > 0) " · 思 ${record.thinkTokens}" else "",
                        )
                    }
                    if (record.errorMessage.isNotBlank()) {
                        DetailCodeBox("错误信息", record.errorMessage, isError = true) {
                            clipboard.setText(AnnotatedString(record.errorMessage))
                        }
                    }
                    DetailCodeBox("输入 / 参数", record.inputDetail.ifBlank { "无" }) {
                        clipboard.setText(AnnotatedString(record.inputDetail))
                    }
                }
                1 -> {
                    if (record.thinkingDetail.isNotBlank()) {
                        DetailCodeBox("模型思考", record.thinkingDetail) {
                            clipboard.setText(AnnotatedString(record.thinkingDetail))
                        }
                    }
                    DetailCodeBox("输出 / 结果", record.outputDetail.ifBlank { "无输出" }) {
                        clipboard.setText(AnnotatedString(record.outputDetail))
                    }
                }
                else -> {
                    // 仅在真正打开 JSON 标签时按需序列化，避免列表构建期 GC 抖动
                    val resolvedJson = remember(record.id, record.rawJson, record.rawEventData) {
                        record.resolveRawJson().ifBlank { "{}" }
                    }
                    DetailCodeBox("原始事件 JSON", resolvedJson) {
                        clipboard.setText(AnnotatedString(resolvedJson))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 11.sp, color = TextGray, modifier = Modifier.width(52.dp))
        Text(value, fontSize = 11.5.sp, color = TextWhite, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun DetailCodeBox(
    label: String,
    body: String,
    isError: Boolean = false,
    onCopy: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = if (isError) TrajRed else TextGray, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.ContentCopy, contentDescription = "复制", tint = LinkBlue, modifier = Modifier.size(13.dp).clickable(onClick = onCopy))
        }
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(if (isError) TrajRed.copy(alpha = 0.08f) else CodeBg)
                .padding(7.dp),
        ) {
            val monoSp = (DshTheme.terminalFontSizeSp - 1.5f).coerceIn(10f, 17f)
            Text(
                text = body.take(6000),
                fontSize = monoSp.sp,
                lineHeight = (monoSp + 4f).sp,
                fontFamily = FontFamily.Monospace,
                color = if (isError) TrajRed else TextWhite,
            )
        }
    }
}
