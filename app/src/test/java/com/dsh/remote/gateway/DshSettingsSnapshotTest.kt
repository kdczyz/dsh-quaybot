package com.dsh.remote.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * settings/describe 与 account 各端点的线格式投影测试。
 *
 * 夹具按当前安装版 DSH 的 SettingsDescribeValue / AccountView / AccountDetails 手写，
 * 覆盖：命名空间过滤、revision 透传、secret 不回显、余额查询失败不等于 0、未登录态。
 */
class DshSettingsSnapshotTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun parsesDescribeNamespacesAndRevision() {
        val raw = obj(
            """
            {
              "writable": true,
              "hasDocument": true,
              "namespaces": [
                {
                  "ns": "agent-preset-registry",
                  "autoGenerate": true,
                  "applies": "live",
                  "revision": 7,
                  "secrets": [],
                  "value": { "default": "standard", "selectedDefault": "standard" }
                },
                {
                  "ns": "llm-deepseek",
                  "autoGenerate": true,
                  "applies": "live",
                  "revision": 3,
                  "secrets": [ { "path": ["apiKey"], "set": true } ],
                  "value": { "provider": "deepseek" },
                  "user": { "model": "deepseek-chat" }
                }
              ]
            }
            """.trimIndent()
        )
        val v = DshSettingsSnapshot.parse(raw)
        assertTrue(v.writable)
        assertTrue(v.hasDocument)
        assertEquals(2, v.namespaces.size)

        val preset = v.namespaces.first { it.ns == "agent-preset-registry" }
        assertEquals("Agent 预设", preset.displayName)
        assertEquals(7L, preset.revision)
        assertEquals("standard", DshSettingsSnapshot.summary(preset, listOf("selectedDefault", "default")))

        val llm = v.namespaces.first { it.ns == "llm-deepseek" }
        assertEquals(1, llm.secrets.size)
        assertTrue(llm.secrets.first().set)
        assertEquals(listOf("apiKey"), llm.secrets.first().path)
        // user 层存在 ≠ 值缺失：两处都要能取到
        assertEquals("deepseek-chat", DshSettingsSnapshot.scalar(llm.user?.get("model")))
    }

    @Test
    fun unknownNamespaceKeepsRawKey() {
        val v = DshSettingsSnapshot.parse(
            obj("""{"writable":false,"hasDocument":false,"namespaces":[{"ns":"my-plugin","revision":1,"value":{}}]}""")
        )
        assertEquals("my-plugin", v.namespaces.single().displayName)
        assertFalse(v.writable)
        assertFalse(v.hasDocument)
    }

    @Test
    fun malformedDescribeDegradesToEmpty() {
        val v = DshSettingsSnapshot.parse(Json.parseToJsonElement("null"))
        assertFalse(v.writable)
        assertTrue(v.namespaces.isEmpty())
    }

    @Test
    fun parsesAccountStateProfileAndBalance() {
        val state = obj(
            """{"status":"credential-stored","links":{"usageUrl":"https://platform.example/usage",
               "topUpUrl":"https://platform.example/top_up"},"attempt":null}"""
        )
        val profile = obj("""{"status":"ready","value":{"id":"u1","name":"1412","contact":"187******16"}}""")
        val balance = obj(
            """{"status":"ready","value":[{"currency":"CNY","balance":"0.00"}],
               "bonusWallets":[{"currency":"CNY","balance":"0.56"}]}"""
        )
        val acc = DshAccountSnapshot.parse(state, profile, balance)
        assertTrue(acc.signedIn)
        assertEquals("1412", acc.displayName)
        assertEquals("187******16", acc.displayContact)
        assertEquals("0.00", acc.recharge.single().balance)
        assertEquals("0.56", acc.bonus.single().balance)
        assertEquals("https://platform.example/usage", acc.usageUrl)
    }

    @Test
    fun balanceFailureIsNotZeroBalance() {
        val state = obj("""{"status":"credential-stored","links":{"usageUrl":"u","topUpUrl":"t"}}""")
        val profile = obj("""{"status":"failed"}""")
        val balance = obj("""{"status":"failed"}""")
        val acc = DshAccountSnapshot.parse(state, profile, balance)
        assertTrue(acc.signedIn)
        assertNull(acc.name)
        assertTrue(acc.recharge.isEmpty())
        assertTrue(acc.bonus.isEmpty())
    }

    @Test
    fun signedOutHasNoProfile() {
        val state = obj("""{"status":"signed-out","links":{"usageUrl":"u","topUpUrl":"t"},"attempt":null}""")
        val acc = DshAccountSnapshot.parse(state, null, null)
        assertFalse(acc.signedIn)
        assertEquals("DSH 账号", acc.displayName)
    }

    @Test
    fun parsesSchemasterySchemaAndUiConversationBusyEnter() {
        val raw = obj(
            """
            {
              "writable": true,
              "hasDocument": true,
              "namespaces": [
                {
                  "ns": "ui-conversation",
                  "revision": 4,
                  "schema": {
                    "uid": 12,
                    "refs": {
                      "9": { "type": "const", "value": "queue" },
                      "11": { "type": "const", "value": "steer" },
                      "12": { "type": "object", "dict": { "busyEnter": 13 } },
                      "13": { "type": "union", "meta": { "default": "queue", "description": "运行中 Enter 投递方式" }, "list": [9, 11] }
                    }
                  },
                  "value": { "busyEnter": "steer" },
                  "user": { "busyEnter": "steer" }
                },
                {
                  "ns": "permission-presets",
                  "revision": 2,
                  "value": { "defaultPreset": "workspace-write" }
                }
              ]
            }
            """.trimIndent()
        )
        val snap = DshSettingsSnapshot.parse(raw)
        assertEquals("steer", snap.busyEnterMode())
        assertEquals("workspace-write", snap.defaultPermissionPreset())
        val convNs = snap.find("ui-conversation")!!
        assertEquals(DshSettingsSnapshot.TabSection.GENERAL, convNs.section)
        val busyField = convNs.rootSchema!!.children["busyEnter"]!!
        assertEquals("union", busyField.type)
        assertEquals(listOf("queue", "steer"), busyField.enumOptions)
        assertEquals("运行中 Enter 投递方式", busyField.description)
    }

    @Test
    fun extractsUiPreferencesAndWaterfallCardPersistenceRoundTrip() {
        val raw = obj(
            """
            {
              "writable": true,
              "hasDocument": true,
              "namespaces": [
                { "ns": "ui-theme", "revision": 1, "value": { "preference": "dark", "fontSize": 16, "codeFontSize": 13, "terminalFontSize": 15, "textFontFamily": "serif" } },
                { "ns": "ui-chat", "revision": 2, "value": { "transcriptView": "compact", "collapseTiming": "next-input", "foldedReplies": "final", "performanceUsage": "compact" } },
                { "ns": "ui-settings", "revision": 1, "value": { "enabled": false } },
                { "ns": "ui-conversation", "revision": 1, "value": { "busyEnter": "steer" } },
                { "ns": "permission-presets", "revision": 1, "value": { "defaultPreset": "auto" } },
                { "ns": "locale", "revision": 1, "value": { "preference": "zh" } },
                { "ns": "session-log-deepseek", "revision": 1, "value": { "enabled": true } },
                { "ns": "agent-preset-registry", "revision": 1, "value": { "selectedDefault": "ptc" } }
              ]
            }
            """.trimIndent()
        )
        val ui = DshSettingsSnapshot.extractUiPreferences(DshSettingsSnapshot.parse(raw))
        assertEquals("dark", ui.appearance)
        assertEquals(16, ui.fontSize)
        assertEquals(13, ui.codeFontSize)
        assertEquals(15, ui.terminalFontSize)
        assertEquals("serif", ui.textFontFamily)
        assertEquals("partial", ui.transcriptView)
        assertEquals("next-input", ui.collapseTiming)
        assertEquals("final", ui.foldedReplies)
        assertEquals("compact", ui.performanceUsage)
        assertFalse(ui.showCodeView)
        assertEquals("steer", ui.busyEnter)
        assertEquals("auto", ui.defaultPermission)
        assertTrue(ui.uploadSessionLog)
        assertEquals("ptc", ui.defaultPreset)

        val wfReq = obj(
            """{"callId":"q1","questions":[{"id":"step1","header":"部署确认","question":"选择目标环境？","options":[{"label":"预发布","description":"先灰度验证"},{"label":"生产环境","description":"直接全量"}]}]}"""
        )
        val card = DshCards.parseWaterfallQuestion("ev-99", wfReq)!!
        val decoded = DshCards.decodeCard(DshCards.encodeCard(card))!!
        assertEquals("q1", decoded.callId)
        assertEquals(1, decoded.questions.size)
        assertEquals(listOf("预发布", "生产环境"), decoded.questions.first().options.map { it.label })
    }

    @Test
    fun prefersOfficialPermissionNamespaceOverLegacyPermissionPresets() {
        val officialRaw = obj(
            """
            {
              "writable": true,
              "hasDocument": true,
              "namespaces": [
                { "ns": "permission", "revision": 3, "value": { "defaultPreset": "read-only" } },
                { "ns": "permission-presets", "revision": 1, "value": { "defaultPreset": "auto" } }
              ]
            }
            """.trimIndent()
        )
        val officialSnap = DshSettingsSnapshot.parse(officialRaw)
        assertEquals("read-only", officialSnap.defaultPermissionPreset())
        assertEquals("read-only", DshSettingsSnapshot.extractUiPreferences(officialSnap).defaultPermission)
        assertEquals(DshSettingsSnapshot.TabSection.GENERAL, officialSnap.find("permission")?.section)
    }
}