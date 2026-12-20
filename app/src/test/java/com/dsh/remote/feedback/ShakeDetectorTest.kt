package com.dsh.remote.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ShakeDetectorTest {
    private val gravity = 9.80665f

    @Test
    fun `steady phone held in hand does not trigger`() {
        val detector = ShakeDetector()
        var t = 0L
        repeat(30) {
            assertFalse(detector.onSample(0f, gravity, 0f, t))
            t += 20L
        }
    }

    @Test
    fun `single bump does not trigger`() {
        val detector = ShakeDetector()
        assertFalse(detector.onSample(0f, gravity, 0f, 0L))
        // 一次强磕碰/放下手机：只有单方向冲击，没有连续反向挥动
        assertFalse(detector.onSample(0f, gravity + 25f, 0f, 20L))
        assertFalse(detector.onSample(0f, gravity + 20f, 0f, 40L))
        assertFalse(detector.onSample(0f, gravity, 0f, 60L))
        assertFalse(detector.onSample(0f, gravity, 0f, 80L))
    }

    @Test
    fun `one direction repeated jolts do not trigger`() {
        val detector = ShakeDetector()
        var t = 0L
        assertFalse(detector.onSample(0f, gravity, 0f, t))
        t += 20L
        repeat(5) {
            // 反复向同一个方向震动（例如桌面持续颠簸），不应被当成摇一摇
            assertFalse(detector.onSample(0f, gravity + 24f, 0f, t))
            t += 20L
            assertFalse(detector.onSample(0f, gravity + 24f, 0f, t))
            t += 20L
            repeat(3) {
                assertFalse(detector.onSample(0f, gravity, 0f, t))
                t += 20L
            }
        }
    }

    @Test
    fun `single back and forth movement does not trigger`() {
        val detector = ShakeDetector()
        assertFalse(detector.onSample(0f, gravity, 0f, 0L))
        // 正向一下 + 反向一下：只完成两次挥动，不足以触发
        assertFalse(detector.onSample(0f, gravity + 22f, 0f, 20L))
        assertFalse(detector.onSample(0f, gravity + 22f, 0f, 40L))
        assertFalse(detector.onSample(0f, gravity - 12f, 0f, 120L))
        assertFalse(detector.onSample(0f, gravity - 12f, 0f, 140L))
        assertFalse(detector.onSample(0f, gravity, 0f, 180L))
    }

    @Test
    fun `isolated motions separated by long quiet period do not combine`() {
        val detector = ShakeDetector()
        assertFalse(detector.onSample(0f, gravity, 0f, 0L))
        // 先正向碰一下
        assertFalse(detector.onSample(0f, gravity + 22f, 0f, 20L))
        assertFalse(detector.onSample(0f, gravity + 22f, 0f, 40L))
        // 静止很久后再反向碰一下，不应与很久之前的动作拼成摇动
        var t = 60L
        repeat(25) {
            assertFalse(detector.onSample(0f, gravity, 0f, t))
            t += 20L
        }
        assertFalse(detector.onSample(0f, gravity - 12f, 0f, t))
        assertFalse(detector.onSample(0f, gravity - 12f, 0f, t + 20L))
    }

    @Test
    fun `high frequency jitter does not trigger`() {
        val detector = ShakeDetector()
        var t = 0L
        // 20Hz 高频细碎抖动：每个方向只持续 20~30ms，小于 40ms 的防误触最小持续时间
        repeat(150) {
            val y = gravity + 18f * sin(2.0 * PI * 20.0 * t / 1000.0).toFloat()
            assertFalse(detector.onSample(0f, y, 0f, t))
            t += 10L
        }
    }

    @Test
    fun `realistic five hz hand shake triggers`() {
        val detector = ShakeDetector()
        val triggerAt = shakeUntilTriggered(detector, startAt = 0L, maxMs = 1_500L)
        assertNotNull("5Hz 连续晃动应触发摇一摇", triggerAt)
    }

    @Test
    fun `moderate five hz hand shake also triggers`() {
        val detector = ShakeDetector()
        val triggerAt = shakeUntilTriggered(
            detector,
            startAt = 0L,
            maxMs = 1_500L,
            amplitude = 12f,
        )
        assertNotNull("中等力度 5Hz 晃动也应触发", triggerAt)
    }

    @Test
    fun `cooldown blocks immediate retrigger`() {
        val detector = ShakeDetector(cooldownMs = 1_500L)
        val first = shakeUntilTriggered(detector, startAt = 0L, maxMs = 1_500L)
        assertNotNull(first)
        val t1 = first!!

        val second = shakeUntilTriggered(detector, startAt = t1 + 100L, maxMs = 2_500L)
        assertNotNull(second)
        assertTrue("冷却期内不应重复触发", second!! - t1 >= 1_500L)
    }

    @Test
    fun `can trigger again after reset`() {
        val detector = ShakeDetector()
        assertNotNull(shakeUntilTriggered(detector, 0L, 1_500L))
        detector.reset()
        assertNotNull(shakeUntilTriggered(detector, 2_000L, 1_500L))
    }

    @Test
    fun `invalid sensor values are ignored`() {
        val detector = ShakeDetector()
        assertFalse(detector.onSample(Float.NaN, 0f, 0f, 0L))
        assertFalse(detector.onSample(0f, Float.POSITIVE_INFINITY, 0f, 20L))
    }

    private fun shakeUntilTriggered(
        detector: ShakeDetector,
        startAt: Long,
        maxMs: Long,
        amplitude: Float = 16f,
        frequencyHz: Double = 5.0,
    ): Long? {
        var t = startAt
        val end = startAt + maxMs
        while (t < end) {
            val y = gravity + amplitude * sin(2.0 * PI * frequencyHz * (t - startAt) / 1000.0).toFloat()
            if (detector.onSample(0f, y, 0f, t)) return t
            t += 20L
        }
        return null
    }
}
