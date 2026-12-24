package com.dsh.remote.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuayMotionTest {

    @Test
    fun `default tokens match the motion plan`() {
        val motion = QuayMotion()
        assertEquals(180, motion.spatialFastMs)
        assertEquals(260, motion.spatialStandardMs)
        assertEquals(150, motion.effectsMs)
        assertEquals(0.97f, motion.pressScale, 0.0001f)
        assertEquals(180, motion.durationMs(motion.spatialFastMs))
    }

    @Test
    fun `reduced motion snaps durations and skips press scale`() {
        val motion = QuayMotion(reducedMotion = true)
        assertEquals(0, motion.durationMs(260))
        assertEquals(1f, motion.pressScaleOrRest(pressed = true), 0.0001f)
        assertEquals(1f, motion.pressScaleOrRest(pressed = false), 0.0001f)
    }

    @Test
    fun `press scale applies only while pressed`() {
        val motion = QuayMotion()
        assertEquals(0.97f, motion.pressScaleOrRest(pressed = true), 0.0001f)
        assertEquals(1f, motion.pressScaleOrRest(pressed = false), 0.0001f)
        assertEquals(0.92f, motion.pressScaleOrRest(pressed = true, scaleDown = 0.92f), 0.0001f)
    }

    @Test
    fun `send guard swallows taps inside the morph window`() {
        val until = composerGuardUntil(1_000L, 220L)
        assertEquals(1_220L, until)
        assertFalse(composerActionAllowed(1_000L, until))
        assertFalse(composerActionAllowed(1_219L, until))
        assertTrue(composerActionAllowed(1_220L, until))
        assertTrue(composerActionAllowed(1_000L, 0L))
    }
}
