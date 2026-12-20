package com.dsh.remote.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Computer Use 应用授权审批卡的解析与缓存往返。 */
class DshCardsApprovalTest {

    private val icon = "data:image/png;base64,iVBORw0KGgo="

    private fun cuaRequest(withIntent: Boolean = true): JsonObject {
        val intent = if (!withIntent) "" else """,
            "intent": {
              "kind": "approval",
              "approve": "Allow for this session",
              "reject": "Deny",
              "remember": { "approve": "Always allow", "reject": "Always deny" },
              "subject": { "name": "QQ", "icon": "$icon" },
              "display": {
                "question": {
                  "en": "Allow agent to control this application via computer use?",
                  "zh": "允许智能体自动操作此应用吗？"
                },
                "detail": {
                  "en": "Once allowed, the agent can view and operate this app.",
                  "zh": "允许后，智能体将能够查看并操作此应用。"
                }
              }
            }""".trimIndent()
        val json = """
        {
          "questions": [{
            "id": "cua-app-access",
            "question": "Allow computer use to launch if needed, read, capture, and control QQ?",
            "detail": "Once allowed, the agent can view and operate this app. You can manage app permissions anytime in plugin settings.",
            "options": [
              { "label": "Allow for this session" },
              { "label": "Deny" },
              { "label": "Always allow" },
              { "label": "Always deny" }
            ]$intent
          }]
        }
        """.trimIndent()
        return Json.parseToJsonElement(json) as JsonObject
    }

    @Test
    fun waterfallCuaCardCarriesApprovalIntentAndIcon() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val card = DshCards.parseWaterfallQuestion("evt-1", cuaRequest())
            assertNotNull(card)
            assertEquals(DshCards.Kind.APPROVAL, card!!.kind)
            val q = card.questions.single()
            val info = q.approval
            assertNotNull(info)
            assertEquals("Allow for this session", info!!.approve)
            assertEquals("Deny", info.reject)
            assertEquals("Always allow", info.rememberApprove)
            assertEquals("Always deny", info.rememberReject)
            assertEquals("QQ", info.subjectName)
            assertEquals(icon, info.subjectIcon)
            assertEquals("允许智能体自动操作此应用吗？", info.displayQuestion)
            assertEquals("允许后，智能体将能够查看并操作此应用。", info.displayDetail)
            assertTrue(info.isCuaAppAccess)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun projectionWithoutIntentStillDetectsCuaApprovalFromOptions() {
        val card = DshCards.parseWaterfallQuestion("evt-2", cuaRequest(withIntent = false))
        val info = card!!.questions.single().approval
        assertNotNull(info)
        assertEquals("Allow for this session", info!!.approve)
        assertEquals("Deny", info.reject)
        assertEquals("Always allow", info.rememberApprove)
        assertEquals("QQ", info.subjectName)
        assertTrue(info.isCuaAppAccess)
    }

    @Test
    fun encodeDecodeRoundTripKeepsApprovalInfo() {
        val card = DshCards.parseWaterfallQuestion("evt-3", cuaRequest())!!
        val restored = DshCards.decodeCard(DshCards.encodeCard(card))
        assertNotNull(restored)
        val info = restored!!.questions.single().approval
        assertNotNull(info)
        assertEquals("Always allow", info!!.rememberApprove)
        assertEquals(icon, info.subjectIcon)
        assertEquals("QQ", info.subjectName)
    }

    @Test
    fun answerEncodingUsesOptionLabels() {
        val card = DshCards.parseWaterfallQuestion("evt-4", cuaRequest())!!
        val q = card.questions.single()
        val info = q.approval!!
        val encoded = DshCards.encodeAnswer(
            listOf(DshCards.AnswerItem(id = q.id, selected = listOf(info.rememberApprove!!)))
        )
        val answers = encoded["answers"] as kotlinx.serialization.json.JsonArray
        val item = answers.single() as JsonObject
        assertEquals("cua-app-access", item["id"]!!.toString().trim('"'))
        assertEquals("Always allow", item["selected"]!!.toString().trim('"', '[', ']'))
    }
}
