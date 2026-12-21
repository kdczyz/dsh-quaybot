package com.dsh.remote.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `/compact` 这类「指令已送达、handler 报了结论」的文案处理回归。
 *
 * 现场日志（session-9944e53d, 2026-11-25 16:59:47 / 17:00:07）：
 * `compaction/end error: summary is not smaller than the shadowed content (967 estimated framed tokens >= 902)`
 * → 界面原本显示成「指令失败」，看起来像发不出去。
 */
class CommandResultTextTest {

    @Test
    fun `compaction refusal is translated and keeps the token detail`() {
        val raw = "Compaction could not produce a useful summary. The attempt is recorded in the session log."
        val zh = CommandResultText.humanize(raw)
        assertTrue(zh.contains("剩余历史太小"))
        assertFalse(zh.contains("Compaction could not"))
        assertTrue(CommandResultText.isBenignNoop(raw))
    }

    @Test
    fun `shadowed-content detail keeps both token counts`() {
        val raw = "summary is not smaller than the shadowed content (967 estimated framed tokens >= 902)"
        val zh = CommandResultText.humanize(raw)
        assertTrue(zh.contains("967"))
        assertTrue(zh.contains("902"))
        assertTrue(zh.contains("拒绝应用"))
        assertTrue(CommandResultText.isBenignNoop(raw))
    }

    @Test
    fun `busy compaction is translated`() {
        val raw = "Compaction is unavailable because this process has an active compaction, or the agent is not idle."
        assertTrue(CommandResultText.humanize(raw).contains("已有压缩在进行"))
        assertFalse(CommandResultText.isBenignNoop(raw))
    }

    @Test
    fun `unknown text passes through untouched`() {
        val raw = "preset read-only"
        assertEquals(raw, CommandResultText.humanize(raw))
        assertFalse(CommandResultText.isBenignNoop(raw))
    }

    @Test
    fun `blank text gets a neutral sentence instead of an empty toast`() {
        assertEquals("指令已送达，但服务端未给出结论", CommandResultText.humanize(null))
        assertEquals("指令已送达，但服务端未给出结论", CommandResultText.humanize("  "))
    }

    @Test
    fun `goal errors are translated into actionable chinese`() {
        assertTrue(CommandResultText.humanize("No active goal found").contains("没有进行中的目标"))
        assertTrue(CommandResultText.humanize("Usage: /goal <objective>").contains("/goal"))
        assertTrue(CommandResultText.humanize("Goal plugin is not enabled").contains("tool-goal"))
        assertTrue(CommandResultText.humanize("Missing objective").contains("请输入目标内容"))
    }

    @Test
    fun `goal and plan success results become concise chinese notices`() {
        assertEquals(
            "已开启目标模式",
            CommandResultText.humanizeSuccess("/goal 测试", "Goal created\nStatus: active\nObjective: \"测试\""),
        )
        assertEquals(
            "目标已暂停",
            CommandResultText.humanizeSuccess("/goal pause", "Goal paused\nStatus: paused"),
        )
        assertEquals(
            "目标已恢复",
            CommandResultText.humanizeSuccess("/goal resume", "Goal resumed\nStatus: active"),
        )
        assertEquals(
            "目标已清除",
            CommandResultText.humanizeSuccess("/goal clear", "Goal cleared"),
        )
        assertEquals(
            "已退出计划模式",
            CommandResultText.humanizeSuccess("/plan off", "Plan mode off"),
        )
    }
}