package com.dsh.remote.ui.screens.chat

import android.content.Intent
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LaunchSplashTimelineTest {

    @Test
    fun `rotation covers every built-in bot for one second each`() {
        assertEquals(BotAvatarCatalog.items.size, LaunchSplashSlotCount)
        assertEquals(BotAvatarCatalog.items.size.toFloat(), LaunchSplashRotationEndSec, 0.0001f)
        assertEquals(LaunchSplashRotationEndSec + LaunchSplashExitSec, LaunchSplashTotalSec, 0.0001f)
        assertEquals(LaunchSplashRotationEndSec + LaunchSplashReducedExitSec, LaunchSplashReducedTotalSec, 0.0001f)
        assertEquals(0.16f, LaunchSplashAppReadyExitSec, 0.0001f)
        assertTrue(LaunchSplashSlotCount >= 2)
    }

    @Test
    fun `normal start keeps backdrop visible and hides avatar`() {
        val frame = launchSplashFrame(0f, reducedMotion = false)
        assertEquals(1f, frame.rootAlpha, 0.0001f)
        assertEquals(0f, frame.avatarAlpha, 0.0001f)
        assertEquals(0.88f, frame.avatarScale, 0.0001f)
        assertEquals(12f, frame.avatarOffsetDp, 0.0001f)
        assertEquals(0f, frame.wordAlpha, 0.0001f)
        assertFalse(frame.finished)
    }

    @Test
    fun `normal entrance settles avatar before wordmark finishes`() {
        val frame = launchSplashFrame(0.42f, reducedMotion = false)
        assertEquals(1f, frame.avatarAlpha, 0.0001f)
        assertEquals(1f, frame.avatarScale, 0.0001f)
        assertEquals(0f, frame.avatarOffsetDp, 0.0001f)
        assertTrue("字标应比形象晚一点入场", frame.wordAlpha in 0.2f..0.9f)
        assertTrue(frame.wordOffsetDp > 0f)
    }

    @Test
    fun `normal hold stays fully visible between slots`() {
        val frame = launchSplashFrame(LaunchSplashRotationEndSec - 0.5f, reducedMotion = false)
        assertEquals(1f, frame.rootAlpha, 0.0001f)
        assertEquals(1f, frame.avatarAlpha, 0.0001f)
        assertEquals(1f, frame.avatarScale, 0.0001f)
        assertEquals(0f, frame.avatarOffsetDp, 0.0001f)
        assertEquals(1f, frame.wordAlpha, 0.0001f)
        assertEquals(0f, frame.wordOffsetDp, 0.0001f)
        assertFalse(frame.finished)
    }

    @Test
    fun `normal exit fades whole splash and lifts avatar`() {
        val frame = launchSplashFrame(LaunchSplashTotalSec, reducedMotion = false)
        assertEquals(0f, frame.rootAlpha, 0.0001f)
        assertEquals(1f, frame.avatarAlpha, 0.0001f)
        assertEquals(1.04f, frame.avatarScale, 0.0001f)
        assertEquals(-8f, frame.avatarOffsetDp, 0.0001f)
        assertEquals(-6f, frame.wordOffsetDp, 0.0001f)
        assertTrue(frame.finished)
    }

    @Test
    fun `reduced motion keeps a static composition while bots rotate`() {
        val frame = launchSplashFrame(LaunchSplashRotationEndSec - 0.5f, reducedMotion = true)
        assertEquals(1f, frame.avatarAlpha, 0.0001f)
        assertEquals(1f, frame.avatarScale, 0.0001f)
        assertEquals(0f, frame.avatarOffsetDp, 0.0001f)
        assertEquals(1f, frame.wordAlpha, 0.0001f)
        assertEquals(0f, frame.wordOffsetDp, 0.0001f)
        assertEquals(1f, frame.rootAlpha, 0.0001f)
        assertFalse(frame.finished)
    }

    @Test
    fun `reduced motion fades out and finishes earlier`() {
        val frame = launchSplashFrame(LaunchSplashReducedTotalSec, reducedMotion = true)
        assertEquals(0f, frame.rootAlpha, 0.0001f)
        assertEquals(1f, frame.avatarAlpha, 0.0001f)
        assertEquals(1f, frame.avatarScale, 0.0001f)
        assertEquals(0f, frame.avatarOffsetDp, 0.0001f)
        assertTrue(frame.finished)
    }

    @Test
    fun `slot frame fades in and out inside its one second`() {
        val start = launchSlotFrame(0f, slot = 0, reducedMotion = false)
        assertEquals(0f, start.alpha, 0.0001f)
        assertEquals(0.92f, start.scale, 0.0001f)

        val settled = launchSlotFrame(0.22f, slot = 0, reducedMotion = false)
        assertEquals(1f, settled.alpha, 0.0001f)
        assertEquals(1f, settled.scale, 0.0001f)

        val leaving = launchSlotFrame(1f, slot = 0, reducedMotion = false)
        assertEquals(0f, leaving.alpha, 0.0001f)
        assertEquals(1.06f, leaving.scale, 0.0001f)
    }

    @Test
    fun `last slot stays visible for the natural exit`() {
        val lastSlot = LaunchSplashSlotCount - 1
        val frame = launchSlotFrame(LaunchSplashSlotCount.toFloat(), slot = lastSlot, reducedMotion = false)
        assertEquals(1f, frame.alpha, 0.0001f)
        assertEquals(1f, frame.scale, 0.0001f)
    }

    @Test
    fun `reduced motion slot frame changes opacity only`() {
        val frame = launchSlotFrame(0.10f, slot = 0, reducedMotion = true)
        assertEquals(1f, frame.scale, 0.0001f)
        assertTrue(frame.alpha in 0f..1f)
    }

    @Test
    fun `app ready skip exit fades in 160ms`() {
        assertEquals(0f, launchSkipExitProgress(-1f), 0.0001f)
        assertEquals(0f, launchSkipExitProgress(0f), 0.0001f)
        val mid = launchSkipExitProgress(0.08f)
        assertTrue(mid in 0.01f..0.99f)
        assertEquals(1f, launchSkipExitProgress(LaunchSplashAppReadyExitSec), 0.0001f)
        assertEquals(1f, launchSkipExitProgress(1f), 0.0001f)
    }

    @Test
    fun `app ready waits for the minimum one second before exiting`() {
        assertEquals(1f, launchReadyExitDelay(0f), 0.0001f)
        assertEquals(0.6f, launchReadyExitDelay(0.4f), 0.0001f)
        assertEquals(0f, launchReadyExitDelay(1f), 0.0001f)
        assertEquals(0f, launchReadyExitDelay(2f), 0.0001f)
    }

    @Test
    fun `splash background follows light and dark mode`() {
        assertEquals(LaunchSplashBgLight, launchSplashBg(isLight = true))
        assertEquals(LaunchSplashBgDark, launchSplashBg(isLight = false))
        assertEquals(Color(0xFF191919), LaunchSplashBgLight)
        assertEquals(Color(0xFF000000), LaunchSplashBgDark)
    }

    @Test
    fun `launcher detection covers cold and warm starts but not notifications`() {
        assertTrue(isLauncherLaunchIntent(Intent.ACTION_MAIN, 0))
        assertTrue(isLauncherLaunchIntent(Intent.ACTION_MAIN, Intent.FLAG_ACTIVITY_NEW_TASK))
        assertFalse(isLauncherLaunchIntent(Intent.ACTION_MAIN, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertFalse(isLauncherLaunchIntent(Intent.ACTION_VIEW, 0))
        assertFalse(isLauncherLaunchIntent("com.dsh.remote.OPEN_SESSION_NOTIFICATION", 0))
        assertFalse(isLauncherLaunchIntent(null, 0))
    }

    @Test
    fun `plans cover every built-in bot starting with the brand default`() {
        val plans = buildLaunchBotPlans(Random(7))
        val expectedIds = listOf(BotAvatarCatalog.DEFAULT_ID) +
            BotAvatarCatalog.items.map { it.id }.filterNot { it == BotAvatarCatalog.DEFAULT_ID }
        assertEquals(expectedIds, plans.map { it.avatarId })
        plans.forEach { plan ->
            assertTrue(plan.stateKey in LaunchBotStatesForTest)
            assertTrue(plan.mood in LaunchBotMoodsForTest.getValue(plan.stateKey))
            assertEquals("plush", plan.prefs.material)
            assertTrue(plan.prefs.clay)
            assertFalse(plan.prefs.orbit)
            assertFalse(plan.prefs.badge)
            val palette = launchPaletteFor(plan.avatarId)
            assertEquals(palette, plan.palette)
            assertEquals(palette.base, plan.prefs.color)
            assertEquals(palette.eye, plan.prefs.eyeColor)
            assertTrue(plan.yaw in -0.1501f..0.1501f)
            assertTrue(plan.pitch in -0.1001f..0.1001f)
        }
    }

    @Test
    fun `built-in palette mapping matches Image-bot paletteFor`() {
        assertEquals("coral", launchPaletteFor("shape-sphere").id)
        assertEquals("#ff6a1a", launchPaletteFor("shape-sphere").base)
        assertEquals("indigo", launchPaletteFor("ghost").id)
        assertEquals("#4f46e5", launchPaletteFor("ghost").base)
        assertEquals("teal", launchPaletteFor("guardian").id)
        assertEquals("obsidian", launchPaletteFor("neko").id)
        assertEquals("#fafaff", launchPaletteFor("neko").eye)
        assertEquals("cobalt", launchPaletteFor("shape-star").id)
    }

    @Test
    fun `launch never uses particle-bearing states`() {
        val plans = buildLaunchBotPlans(Random(11))
        plans.forEach { plan ->
            assertFalse(plan.stateKey == "thinking")
            assertFalse(plan.stateKey == "done")
            assertFalse(plan.stateKey == "blocked")
        }
    }

    @Test
    fun `random animation plans differ between launches`() {
        val first = buildLaunchBotPlans(Random(1)).map { Triple(it.stateKey, it.mood, it.yaw) }
        val second = buildLaunchBotPlans(Random(2)).map { Triple(it.stateKey, it.mood, it.yaw) }
        assertTrue(first != second)
    }

    // 测试侧镜像，避免把实现里的私有池暴露成公共 API。
    private val LaunchBotStatesForTest = listOf("idle", "working", "waiting", "alert")
    private val LaunchBotMoodsForTest: Map<String, List<AvatarMood>> = mapOf(
        "idle" to listOf(AvatarMood.HAPPY, AvatarMood.JOY, AvatarMood.NEUTRAL, AvatarMood.CURIOUS),
        "working" to listOf(AvatarMood.FOCUSED, AvatarMood.SMUG, AvatarMood.JOY, AvatarMood.NEUTRAL),
        "waiting" to listOf(AvatarMood.SHY, AvatarMood.CURIOUS, AvatarMood.NEUTRAL),
        "alert" to listOf(AvatarMood.SURPRISED, AvatarMood.FOCUSED),
    )
}
