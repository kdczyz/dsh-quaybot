package com.dsh.remote.island

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dsh.remote.gateway.DshCards
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteIslandActionHandler
import com.dsh.remote.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 流体云动作回调：批准 / 拒绝 / 回答 / 查看 / 停止 / 划掉。
 * 锁屏时一律不直接执行工具调用或提问回答，改为拉起 App 待解锁。
 */
object IslandActionReceiver {

    const val EXTRA_OP = "island_op"
    const val EXTRA_EVENT_ID = "island_event_id"
    const val EXTRA_CALL_ID = "island_call_id"
    const val EXTRA_QUESTION_ID = "island_question_id"
    const val EXTRA_OPTION_INDEX = "island_option_index"
    const val EXTRA_SID = "island_sid"
    const val OP_DISMISS = "com.dsh.remote.island.DISMISS"

    /** 由 GatewayViewModel 在 activeLive 就绪时注入。 */
    @Volatile var liveProvider: () -> LiveSession? = { null }
    /** 由 GatewayViewModel 注入的多态远端动作分发器（Codex / Antigravity 一键审批/回答/停止）。 */
    @Volatile var remoteActionHandlerProvider: () -> RemoteIslandActionHandler? = { null }
    /** 由 GatewayViewModel 注入，用于跨会话打开深链。 */
    @Volatile var openSession: (String) -> Unit = {}
    /** 岛被划掉时通知发布器进入冷却。 */
    @Volatile var onDismiss: (() -> Unit)? = null
}

class IslandActionBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra(IslandActionReceiver.EXTRA_OP) ?: intent.action ?: return
        if (op == IslandActionReceiver.OP_DISMISS) {
            IslandActionReceiver.onDismiss?.invoke()
            return
        }

        val eventId = intent.getStringExtra(IslandActionReceiver.EXTRA_EVENT_ID).orEmpty()
        val callId = intent.getStringExtra(IslandActionReceiver.EXTRA_CALL_ID).orEmpty()
        val questionId = intent.getStringExtra(IslandActionReceiver.EXTRA_QUESTION_ID).orEmpty()
        val optionIndex = intent.getIntExtra(IslandActionReceiver.EXTRA_OPTION_INDEX, -1)
        val sid = intent.getStringExtra(IslandActionReceiver.EXTRA_SID).orEmpty()

        val kg = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val locked = kg?.isDeviceLocked == true || kg?.isKeyguardLocked == true

        // 查看：无需解锁，直接进 App
        if (op == "open") {
            openApp(context, sid)
            return
        }

        // 需要执行的操作：锁屏一律拉起 App 待解锁
        if (locked) {
            openApp(context, sid)
            return
        }

        val remoteHandler = IslandActionReceiver.remoteActionHandlerProvider()
        val live = IslandActionReceiver.liveProvider()
        if (remoteHandler == null && live == null) {
            openApp(context, sid)
            return
        }

        // goAsync：respondApproval / answerQuestion 是 suspend，不能堵在广播主线程
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (remoteHandler != null) {
                    when (op) {
                        "approve" -> remoteHandler.handleApprove(eventId, approved = true)
                        "deny" -> remoteHandler.handleApprove(eventId, approved = false)
                        "answer" -> remoteHandler.handleAnswer(callId, questionId, optionIndex)
                        "stop" -> remoteHandler.handleStop(sid)
                    }
                } else if (live != null) {
                    when (op) {
                        "approve" -> if (eventId.isNotBlank()) live.respondApproval(eventId, true)
                        "deny" -> if (eventId.isNotBlank()) live.respondApproval(eventId, false)
                        "answer" -> {
                            val card = live.cardsFlow.value.firstOrNull { it.callId == callId }
                            val q = card?.questions?.firstOrNull { it.id == questionId }
                                ?: card?.questions?.firstOrNull()
                            if (card != null && q != null) {
                                val selected = if (optionIndex in q.options.indices) {
                                    listOf(q.options[optionIndex].label)
                                } else emptyList()
                                val answer = DshCards.AnswerItem(
                                    id = q.id,
                                    selected = selected,
                                    custom = null,
                                )
                                live.answerQuestion(callId, listOf(answer))
                            }
                        }
                        "stop" -> if (sid.isBlank() || sid == live.sessionId) live.cancel()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun openApp(context: Context, sid: String) {
        if (sid.isNotBlank()) IslandActionReceiver.openSession(sid)
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).apply {
                    action = "com.dsh.remote.OPEN_ISLAND"
                    putExtra("dsh_notify_session_id", sid)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
