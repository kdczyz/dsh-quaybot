package com.dsh.remote.island

import android.content.Context
import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteAgentLiveSnapshot
import com.dsh.remote.island.DailyUsageTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 把 LiveSession 的多路 flow 汇成 IslandInput。
 * - 负责把 running / token 变化喂给 DailyUsageTracker（今日统计）。
 * - 负责前台状态、划掉冷却时间戳。
 * - 纯装配，不含节流（节流在 Publisher）。
 */
class IslandSource(
    private val context: Context,
    private val scope: CoroutineScope,
    private val live: LiveSession? = null,
    private val remoteSnapshotProvider: (() -> RemoteAgentLiveSnapshot?)? = null,
) {
    @Volatile var appForeground: Boolean = true
    @Volatile var activeSid: String = ""
    @Volatile var dismissedAt: Long = 0L
    /** 当前连接设备名与在线状态，由 GatewayViewModel 在连接/断开时更新。 */
    @Volatile var deviceName: String = ""
    @Volatile var deviceOnline: Boolean = false

    fun loadPrefs(): IslandPrefs = IslandPrefsStore.load(context)

    fun savePrefs(p: IslandPrefs) = IslandPrefsStore.save(context, p)

    /** 订阅 running/token 变化，维护今日统计。 */
    fun startTracking() {
        scope.launch(Dispatchers.IO) {
            DailyUsageTracker.onAppStart(context, System.currentTimeMillis())
            val curLive = live ?: return@launch
            combine(curLive.sessionsFlow, curLive.usageFlow) { sessions, usage ->
                sessions to usage
            }.distinctUntilChanged().collect { (sessions, usage) ->
                val now = System.currentTimeMillis()
                sessions.forEach { s -> DailyUsageTracker.onRunningChanged(context, s.sessionId, s.running, now) }
                usage?.let {
                    if (it.totalTokens > 0 && curLive.sessionId.isNotBlank()) {
                        DailyUsageTracker.onTokensUpdated(context, curLive.sessionId, it.totalTokens, now)
                    }
                }
            }
        }
    }

    /** 根据当前 flow 快照组装 IslandInput（同时支持 DSH LiveSession 与 Codex / Antigravity 桌面远程快照）。 */
    fun buildInput(now: Long = System.currentTimeMillis()): IslandInput {
        val remote = remoteSnapshotProvider?.invoke()
        if (remote != null) {
            val daily = DailyUsageTracker.snapshot(context, now)
            return IslandInput(
                approvals = remote.approvals,
                questions = remote.questions,
                runningSessions = remote.runningSessions,
                activity = remote.activity,
                daily = daily,
                dailyDateLabel = DailyUsageTracker.dateLabel(now),
                deviceName = remote.hostName.ifBlank { deviceName },
                deviceOnline = remote.connected,
                plan = remote.planSteps,
                activeSid = remote.activeSessionId.ifBlank { activeSid },
                appForeground = appForeground,
                dismissedAt = dismissedAt,
                prefs = loadPrefs(),
                oppoSdkAvailable = OppoFluidCloudAdapter.isAvailable(context),
                promotedOngoing = Android16LiveAdapter.isPromotable(context),
                usePanelApi = OppoFluidCloudAdapter.canUsePanelApi(context),
                now = now,
            )
        }
        val curLive = live ?: return IslandInput(
            approvals = emptyList(),
            questions = emptyList(),
            runningSessions = emptyList(),
            activity = null,
            daily = DailyUsageTracker.snapshot(context, now),
            dailyDateLabel = DailyUsageTracker.dateLabel(now),
            deviceName = deviceName,
            deviceOnline = deviceOnline,
            plan = emptyList(),
            activeSid = activeSid,
            appForeground = appForeground,
            dismissedAt = dismissedAt,
            prefs = loadPrefs(),
            oppoSdkAvailable = OppoFluidCloudAdapter.isAvailable(context),
            promotedOngoing = Android16LiveAdapter.isPromotable(context),
            usePanelApi = OppoFluidCloudAdapter.canUsePanelApi(context),
            now = now,
        )
        val sessions = curLive.sessionsFlow.value
        val approvals = curLive.approvalsFlow.value
        val cards = curLive.cardsFlow.value.filter { !it.settled }
        val activity = curLive.activityFlow.value
        val runningSince = curLive.runningSinceSnapshot()

        val runningSeeds = sessions.filter { it.running }.map { s ->
            RunningSeed(
                sid = s.sessionId,
                title = s.title,
                sinceMs = runningSince[s.sessionId] ?: (now - 1000L),
            )
        }.toMutableList()
        // 当前会话在跑但列表尚未刷新时，兜底补一条
        if (curLive.runningFlow.value && curLive.sessionId.isNotBlank() &&
            runningSeeds.none { it.sid == curLive.sessionId }
        ) {
            runningSeeds.add(
                RunningSeed(
                    sid = curLive.sessionId,
                    title = sessions.firstOrNull { it.sessionId == curLive.sessionId }?.title ?: "当前会话",
                    sinceMs = curLive.turnStartTimeFlow.value ?: runningSince[curLive.sessionId] ?: now,
                )
            )
        }

        val othersRunningBase = runningSeeds.size

        val approvalSeeds = approvals.map { pa ->
            ApprovalSeed(
                sid = pa.agentId.ifBlank { curLive.sessionId },
                eventId = pa.eventId,
                callId = pa.callId,
                toolName = pa.toolName,
                reason = pa.reason,
                othersRunning = (othersRunningBase - 1).coerceAtLeast(0),
            )
        }

        val questionSeeds = cards.mapNotNull { c ->
            val kind = when (c.kind) {
                DshCards.Kind.QUESTION -> PendingKind.QUESTION
                DshCards.Kind.PLAN_REVIEW -> PendingKind.PLAN_REVIEW
                DshCards.Kind.ACTION_CARD -> PendingKind.ACTION_CARD
                else -> return@mapNotNull null
            }
            val q = c.questions.firstOrNull()
            QuestionSeed(
                sid = curLive.sessionId,
                callId = c.callId,
                kind = kind,
                title = c.title.ifBlank { kind.name },
                body = q?.question?.ifBlank { c.body } ?: c.body,
                questionId = q?.id.orEmpty(),
                options = q?.options?.map { it.label }.orEmpty(),
                multiSelect = q?.multiSelect == true,
                othersRunning = (othersRunningBase - 1).coerceAtLeast(0),
            )
        }

        val daily = DailyUsageTracker.snapshot(context, now)

        // 当前会话的任务计划（todos 投影）：转成带序号的步骤
        val plan = curLive.todosFlow.value.mapIndexed { idx, todo ->
            PlanStep(content = todo.content, status = todo.status, index = idx + 1)
        }

        return IslandInput(
            approvals = approvalSeeds,
            questions = questionSeeds,
            runningSessions = runningSeeds,
            activity = activity,
            daily = daily,
            dailyDateLabel = DailyUsageTracker.dateLabel(now),
            deviceName = deviceName,
            deviceOnline = deviceOnline,
            plan = plan,
            activeSid = activeSid,
            appForeground = appForeground,
            dismissedAt = dismissedAt,
            prefs = loadPrefs(),   // 每次构建快照时读取，设置改动即时生效
            oppoSdkAvailable = OppoFluidCloudAdapter.isAvailable(context),
            promotedOngoing = Android16LiveAdapter.isPromotable(context),
            usePanelApi = OppoFluidCloudAdapter.canUsePanelApi(context),
            now = now,
        )
    }
}
