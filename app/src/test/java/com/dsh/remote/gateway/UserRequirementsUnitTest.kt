package com.dsh.remote.gateway

import com.dsh.remote.ui.screens.chat.formatRelativeTimeZh
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class UserRequirementsUnitTest {
    @Test
    fun `formatBalance formats scientific notation and decimals to two places`() {
        assertEquals("0.00", DshAccountSnapshot.formatBalance("0E-16"))
        assertEquals("0.00", DshAccountSnapshot.formatBalance("0e+0"))
        assertEquals("0.00", DshAccountSnapshot.formatBalance("0.001"))
        assertEquals("1000.00", DshAccountSnapshot.formatBalance("1e+3"))
        assertEquals("12.35", DshAccountSnapshot.formatBalance("12.345"))
        assertEquals("8.50", DshAccountSnapshot.formatBalance("8.5"))
        assertEquals("0.00", DshAccountSnapshot.formatBalance(""))
    }

    @Test
    fun `DshAccountSnapshot parse normalizes recharge and bonus wallet balances`() {
        val state = Json.parseToJsonElement("""{"status":"credential-stored"}""").jsonObject
        val profile = Json.parseToJsonElement("""{"status":"ready","value":{"name":"Alice","contact":"13800138000"}}""").jsonObject
        val balance = Json.parseToJsonElement(
            """{"status":"ready","value":[{"currency":"CNY","balance":"0E-16"}],"bonusWallets":[{"currency":"CNY","balance":"12.5"}]}""",
        ).jsonObject
        val parsed = DshAccountSnapshot.parse(state, profile, balance)
        assertEquals("0.00", parsed.recharge.first().balance)
        assertEquals("12.50", parsed.bonus.first().balance)
    }

    @Test
    fun `withUpdatedValue preserves concurrent optimistic settings mutations`() {
        val raw = Json.parseToJsonElement(
            """
            {
              "writable": true,
              "hasDocument": true,
              "namespaces": [
                {
                  "ns": "ui-chat",
                  "revision": 1,
                  "value": { "transcriptView": "detailed", "performanceUsage": "detailed", "nested": { "a": false } }
                },
                {
                  "ns": "agent-preset-registry",
                  "revision": 2,
                  "value": { "selectedDefault": "standard" }
                }
              ]
            }
            """.trimIndent(),
        )
        var snap = DshSettingsSnapshot.parse(raw)
        snap = DshSettingsSnapshot.withUpdatedValue(snap, "ui-chat", listOf("transcriptView"), JsonPrimitive("partial"), bumpRevision = true)!!
        snap = DshSettingsSnapshot.withUpdatedValue(snap, "ui-chat", listOf("performanceUsage"), JsonPrimitive("compact"), bumpRevision = true)!!
        snap = DshSettingsSnapshot.withUpdatedValue(snap, "ui-chat", listOf("nested", "a"), JsonPrimitive(true), bumpRevision = true)!!
        snap = DshSettingsSnapshot.withUpdatedValue(snap, "agent-preset-registry", listOf("selectedDefault"), JsonPrimitive("custom-research"), bumpRevision = true)!!

        val uiChat = snap.find("ui-chat")
        assertNotNull(uiChat)
        assertEquals("partial", uiChat?.value?.get("transcriptView")?.jsonPrimitive?.content)
        assertEquals("compact", uiChat?.value?.get("performanceUsage")?.jsonPrimitive?.content)
        assertEquals(true, uiChat?.value?.get("nested")?.jsonObject?.get("a")?.jsonPrimitive?.booleanOrNull)
        assertEquals(4L, uiChat?.revision)

        val prefs = DshSettingsSnapshot.extractUiPreferences(snap)
        assertEquals("partial", prefs.transcriptView)
        assertEquals("compact", prefs.performanceUsage)
        assertEquals("custom-research", prefs.defaultPreset)
    }

    @Test
    fun `formatRelativeTimeZh produces concise relative Chinese strings`() {
        val now = 1_700_000_000_000L
        assertEquals("", formatRelativeTimeZh(0L, now))
        assertEquals("刚刚", formatRelativeTimeZh(now - 20_000L, now))
        assertEquals("5分钟前", formatRelativeTimeZh(now - 5 * 60_000L, now))
        assertEquals("2小时前", formatRelativeTimeZh(now - 2 * 3600_000L, now))
        assertEquals("4天前", formatRelativeTimeZh(now - 4 * 86_400_000L, now))
    }
}
