package com.dsh.remote.gateway

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DshCardsGoalPlanTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseGoalSupportsFlatAndNestedShapes() {
        val flat = json.parseToJsonElement(
            """{"objective":"完成接口重构","status":"active","progress":"已完成 2/3","iteration":2,"maxIterations":5}"""
        )
        val g1 = DshCards.parseGoal(flat)
        assertNotNull(g1)
        assertEquals("完成接口重构", g1!!.objective)
        assertTrue(g1.isActive)
        assertEquals(2, g1.iteration)
        assertEquals(5, g1.maxIterations)
        assertEquals("进行中", g1.statusLabel())

        val nested = json.parseToJsonElement(
            """{"active":{"text":"修复目标模式","state":"paused"}}"""
        )
        val g2 = DshCards.parseGoal(nested)
        assertNotNull(g2)
        assertEquals("修复目标模式", g2!!.objective)
        assertTrue(g2.isPaused)
        assertEquals("已暂停", g2.statusLabel())

        val cleared = json.parseToJsonElement("""{"objective":"旧目标","status":"cleared"}""")
        assertNull(DshCards.parseGoal(cleared))
        assertNull(DshCards.parseGoal(null))
    }

    @Test
    fun parseGoalFromCommandResultHandlesLifecycle() {
        val created = DshCards.parseGoalFromCommandResult(
            "/goal 测试一下每隔一分钟巡检",
            "Goal created\nStatus: active\nObjective: \"测试一下每隔一分钟巡检\"",
        )
        assertTrue(created is DshCards.GoalCommandUpdate.Set)
        val g = (created as DshCards.GoalCommandUpdate.Set).goal
        assertEquals("测试一下每隔一分钟巡检", g.objective)
        assertTrue(g.isActive)

        val paused = DshCards.parseGoalFromCommandResult("/goal pause", "Goal paused", previous = g)
        assertTrue(paused is DshCards.GoalCommandUpdate.Set)
        assertTrue((paused as DshCards.GoalCommandUpdate.Set).goal.isPaused)
        assertEquals("测试一下每隔一分钟巡检", paused.goal.objective)

        val resumed = DshCards.parseGoalFromCommandResult("/goal resume", "Goal resumed", previous = paused.goal)
        assertTrue(resumed is DshCards.GoalCommandUpdate.Set)
        assertTrue((resumed as DshCards.GoalCommandUpdate.Set).goal.isActive)

        val edited = DshCards.parseGoalFromCommandResult("/goal edit 新目标", "Goal updated", previous = g)
        assertTrue(edited is DshCards.GoalCommandUpdate.Set)
        assertEquals("新目标", (edited as DshCards.GoalCommandUpdate.Set).goal.objective)

        assertEquals(
            DshCards.GoalCommandUpdate.Cleared,
            DshCards.parseGoalFromCommandResult("/goal clear", "Goal cleared", previous = g),
        )
        assertEquals(
            DshCards.GoalCommandUpdate.NoChange,
            DshCards.parseGoalFromCommandResult("/compact", "ok", previous = g),
        )
    }

    @Test
    fun parseGoalFromContextTextExtractsObjective() {
        val g = DshCards.parseGoalFromContextText("""Objective: "测试一下每隔一分钟检查日志"""")
        assertNotNull(g)
        assertEquals("测试一下每隔一分钟检查日志", g!!.objective)
        assertTrue(g.isActive)
        assertNull(DshCards.parseGoalFromContextText("no objective here"))
    }

    @Test
    fun parsePlanModeFiltersInactiveStates() {
        val active = DshCards.parsePlanMode(
            json.parseToJsonElement("""{"status":"awaiting-review","summary":"重构胶囊组件"}""")
        )
        assertNotNull(active)
        assertTrue(active!!.active)
        assertEquals("待审查", active.statusLabel())
        assertEquals("重构胶囊组件", active.summary)

        assertNull(DshCards.parsePlanMode(json.parseToJsonElement("""{"status":"off"}""")))
        assertNull(DshCards.parsePlanMode(json.parseToJsonElement("""{"active":false,"status":"planning"}""")))
        assertNull(DshCards.parsePlanMode(null))
        assertFalse(DshCards.parsePlanMode(json.parseToJsonElement("""{"status":"idle"}""")) != null)
    }
}
