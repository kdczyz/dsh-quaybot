package com.dsh.remote.antigravity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityModelCatalogTest {

    private val modelConfigJson = """
        {
          "clientModelConfigs": [
            {"label":"Gemini Neon (High)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M532"},"modelId":"gemini-4-neon-high","tagDescription":"deep reasoning","quotaInfo":{"remainingFraction":0.10176213,"resetTime":"2026-12-26T23:50:13Z"}},
            {"label":"Gemini Neon (XHigh)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M535"},"modelId":"gemini-4-neon-xhigh"},
            {"label":"Gemini Neon (Medium)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M533"},"modelId":"gemini-4-neon-medium"},
            {"label":"Gemini Neon (Low)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M534"},"modelId":"gemini-4-neon-low"},
            {"label":"Gemini Carbon (High)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M427"},"modelId":"gemini-4-carbon-high"},
            {"label":"Gemini Carbon (Low)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M438"},"modelId":"gemini-4-carbon-low"},
            {"label":"Orchestrator (Neon)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M537"},"modelId":"gemini-pro-orchestrator-neon"},
            {"label":"Claude Opus 5.5 (Low)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M400"},"modelId":"claude-opus-5-5-low"},
            {"label":"Claude Opus 5.5 (High)","modelOrAlias":{"model":"MODEL_PLACEHOLDER_M402"},"modelId":"claude-opus-5-5-high"}
          ],
          "groupedModels": {
            "gemini-4-neon": {
              "displayName": "Gemini Neon",
              "supportedThinkingLevels": [
                {"thinkingSuffix":"low","thinkingDisplayName":"Low"},
                {"thinkingSuffix":"medium","thinkingDisplayName":"Medium"},
                {"thinkingSuffix":"high","thinkingDisplayName":"High"},
                {"thinkingSuffix":"xhigh","thinkingDisplayName":"Extra High"}
              ]
            },
            "gemini-4-carbon": {
              "displayName": "Gemini Carbon",
              "supportedThinkingLevels": [
                {"thinkingSuffix":"low","thinkingDisplayName":"Low"},
                {"thinkingSuffix":"high","thinkingDisplayName":"High"}
              ]
            },
            "claude-opus-5-5": {
              "displayName": "Claude Opus 5.5",
              "supportedThinkingLevels": [
                {"thinkingSuffix":"low","thinkingDisplayName":"Low"},
                {"thinkingSuffix":"medium","thinkingDisplayName":"Medium"},
                {"thinkingSuffix":"high","thinkingDisplayName":"High"}
              ]
            }
          },
          "defaultOverrideModelConfig": {"modelOrAlias":{"model":"MODEL_PLACEHOLDER_M532"}}
        }
    """.trimIndent()

    private val quotaJson = """
        {
          "response": {
            "groups": [
              {
                "displayName": "Gemini Models",
                "description": "Models within this group: Gemini Neon, Gemini Carbon, Orchestrator (Neon).",
                "buckets": [
                  {"bucketId":"gemini-weekly","displayName":"Weekly Limit Remaining","window":"weekly","remainingFraction":0.10176213,"resetTime":"2026-12-26T23:50:13Z"},
                  {"bucketId":"gemini-5h","displayName":"Five Hour Limit Remaining","window":"5h","remainingFraction":0.70723987,"resetTime":"2026-12-23T22:25:13Z"}
                ]
              },
              {
                "displayName": "Claude and GPT models",
                "description": "Models within this group: Claude Opus 5.5, Claude Sonnet 5.5.",
                "buckets": [
                  {"bucketId":"3p-weekly","displayName":"Weekly Limit Remaining","window":"weekly","remainingFraction":0},
                  {"bucketId":"3p-5h","displayName":"Five Hour Limit Remaining","window":"5h","remainingFraction":1,"disabled":true}
                ]
              }
            ],
            "description": "Within each group, models share a weekly limit and a 5-hour limit."
          }
        }
    """.trimIndent()

    @Test
    fun `groups thinking variants into base models with supported levels`() {
        val config = Json.parseToJsonElement(modelConfigJson) as JsonObject
        val quota = parseAntigravityQuotaSummary(Json.parseToJsonElement(quotaJson) as JsonObject)
        val catalog = parseAntigravityModelCatalog(config, quota)

        val neon = catalog.models.firstOrNull { it.id == "gemini-4-neon" }
        assertNotNull(neon)
        assertEquals("Gemini Neon", neon!!.name)
        assertTrue(neon.isDefault)
        assertEquals(listOf("low", "medium", "high", "xhigh"), neon.thinkingLevels.map { it.suffix })
        assertEquals(listOf("低", "中", "高", "超高"), neon.thinkingLevels.map { it.displayName })
        assertEquals("high", neon.defaultThinkingSuffix)
        assertEquals("MODEL_PLACEHOLDER_M535", neon.modelTokenFor("xhigh"))
        assertEquals("MODEL_PLACEHOLDER_M532", neon.modelTokenFor(null))
        assertEquals("gemini-4-neon-xhigh", neon.variants.first { it.suffix == "xhigh" }.modelId)

        // 模型列表不再把思考档位当成独立模型
        assertNull(catalog.models.firstOrNull { it.id == "gemini-4-neon-high" })

        val carbon = catalog.models.firstOrNull { it.id == "gemini-4-carbon" }
        assertNotNull(carbon)
        assertEquals(listOf("low", "high"), carbon!!.thinkingLevels.map { it.suffix })
        assertEquals("high", carbon.defaultThinkingSuffix)

        val claude = catalog.models.firstOrNull { it.id == "claude-opus-5-5" }
        assertNotNull(claude)
        assertEquals(listOf("low", "high"), claude!!.thinkingLevels.map { it.suffix })

        // 未声明思考档位的模型保持独立可选
        val orchestrator = catalog.models.firstOrNull { it.id == "gemini-pro-orchestrator-neon" }
        assertNotNull(orchestrator)
        assertEquals("Orchestrator (Neon)", orchestrator!!.name)
        assertTrue(orchestrator.thinkingLevels.isEmpty())
        assertEquals("MODEL_PLACEHOLDER_M537", orchestrator.modelTokenFor(null))
    }

    @Test
    fun `parses quota buckets and applies remaining percentages to matching models`() {
        val quotaRoot = Json.parseToJsonElement(quotaJson) as JsonObject
        val quota = parseAntigravityQuotaSummary(quotaRoot)
        assertEquals(2, quota.groups.size)

        val geminiGroup = quota.groups[0]
        assertEquals(10, geminiGroup.buckets.first { it.isWeeklyBucket() }.remainingPercent)
        assertEquals(71, geminiGroup.buckets.first { it.isFiveHourBucket() }.remainingPercent)

        val claudeGroup = quota.groups[1]
        assertEquals(0, claudeGroup.buckets.first { it.isWeeklyBucket() }.remainingPercent)
        assertTrue(claudeGroup.buckets.first { it.isFiveHourBucket() }.disabled)
        assertEquals(
            listOf("Claude Opus 5.5", "Claude Sonnet 5.5"),
            parseQuotaGroupModelNames("Models within this group: Claude Opus 5.5, Claude Sonnet 5.5."),
        )

        val config = Json.parseToJsonElement(modelConfigJson) as JsonObject
        val catalog = parseAntigravityModelCatalog(config, quota)
        val neon = catalog.models.first { it.id == "gemini-4-neon" }
        assertEquals(71, neon.fiveHourRemainingPercent)
        assertEquals(10, neon.weeklyRemainingPercent)
        assertFalse(neon.fiveHourDisabled)
        assertFalse(neon.weeklyDisabled)

        val orchestrator = catalog.models.first { it.id == "gemini-pro-orchestrator-neon" }
        assertEquals(71, orchestrator.fiveHourRemainingPercent)
        assertEquals(10, orchestrator.weeklyRemainingPercent)

        val claude = catalog.models.first { it.id == "claude-opus-5-5" }
        assertEquals(0, claude.weeklyRemainingPercent)
        assertEquals(100, claude.fiveHourRemainingPercent)
        assertTrue(claude.fiveHourDisabled)
        assertFalse(claude.weeklyDisabled)
    }

    @Test
    fun `groups flat cli models by thinking suffix and keeps non-thinking names standalone`() {
        val flat = listOf(
            AntigravityModel("gemini-4-neon-high", "Gemini Neon (High)"),
            AntigravityModel("gemini-4-neon-xhigh", "Gemini Neon (XHigh)"),
            AntigravityModel("gemini-4-neon-medium", "Gemini Neon (Medium)"),
            AntigravityModel("gemini-4-neon-low", "Gemini Neon (Low)"),
            AntigravityModel("gemini-pro-orchestrator-neon", "Orchestrator (Neon)"),
            AntigravityModel("gemini-pro-orchestrator", "Orchestrator (Carbon)"),
            AntigravityModel("claude-opus-5-5-low", "Claude Opus 5.5 (Low)"),
            AntigravityModel("claude-opus-5-5-medium", "Claude Opus 5.5 (Medium)"),
            AntigravityModel("claude-opus-5-5-high", "Claude Opus 5.5 (High)"),
        )
        val grouped = groupFlatAntigravityModels(flat)

        val neon = grouped.first { it.id == "gemini-4-neon" }
        assertEquals("Gemini Neon", neon.name)
        assertEquals(listOf("low", "medium", "high", "xhigh"), neon.thinkingLevels.map { it.suffix })
        assertEquals("high", neon.defaultThinkingSuffix)
        assertEquals("gemini-4-neon-xhigh", neon.modelTokenFor("xhigh"))

        val orchestrator = grouped.first { it.id == "gemini-pro-orchestrator-neon" }
        assertEquals("Orchestrator (Neon)", orchestrator.name)
        assertTrue(orchestrator.thinkingLevels.isEmpty())

        val claude = grouped.first { it.id == "claude-opus-5-5" }
        assertEquals(listOf("low", "medium", "high"), claude.thinkingLevels.map { it.suffix })
        assertEquals("claude-opus-5-5-medium", claude.modelTokenFor("medium"))
    }

    @Test
    fun `resolves variant tokens and base model ids to base model plus thinking suffix`() {
        val config = Json.parseToJsonElement(modelConfigJson) as JsonObject
        val catalog = parseAntigravityModelCatalog(config, null)
        val models = catalog.models

        val fromToken = resolveAntigravitySelection(models, "MODEL_PLACEHOLDER_M535")
        assertEquals(AntigravitySelection("gemini-4-neon", "xhigh"), fromToken)

        val fromVariantId = resolveAntigravitySelection(models, "gemini-4-neon-low")
        assertEquals(AntigravitySelection("gemini-4-neon", "low"), fromVariantId)

        val fromBaseWithPreferred = resolveAntigravitySelection(models, "gemini-4-neon", "medium")
        assertEquals(AntigravitySelection("gemini-4-neon", "medium"), fromBaseWithPreferred)

        val fromBaseDefault = resolveAntigravitySelection(models, "gemini-4-neon")
        assertEquals(AntigravitySelection("gemini-4-neon", "high"), fromBaseDefault)

        val standalone = resolveAntigravitySelection(models, "gemini-pro-orchestrator-neon")
        assertEquals(AntigravitySelection("gemini-pro-orchestrator-neon", null), standalone)
    }
}
