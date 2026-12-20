package com.dsh.remote.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecFallbackControllerTest {

    @Test
    fun `default priority strictly orders h265_hw then h264_hw then h264_sw`() {
        val controller = CodecFallbackController()
        val device = listOf("h265_hw", "h264_hw", "h264_sw")
        assertEquals(device, controller.availableProfiles(device))
        assertEquals("h265_hw", controller.preferredProfile(device))
    }

    @Test
    fun `unsupported h265_hw immediately falls back to h264_hw and cools down`() {
        var now = 1_000L
        val controller = CodecFallbackController(
            nowMs = { now },
            unsupportedCooldownMs = 60_000L,
        )
        val device = listOf("h265_hw", "h264_hw", "h264_sw")
        val d = controller.recordFailure(
            profile = "h265_hw",
            kind = CodecFallbackController.FailureKind.UNSUPPORTED,
            reason = "no hevc hw",
            deviceProfiles = device,
        )
        assertTrue(d is CodecFallbackController.Decision.Fallback)
        d as CodecFallbackController.Decision.Fallback
        assertEquals("h265_hw", d.failedProfile)
        assertEquals("h264_hw", d.nextProfile)
        assertTrue(d.unsupported)
        assertEquals(listOf("h264_hw", "h264_sw"), controller.availableProfiles(device))
        assertTrue(controller.isCoolingDown("h265_hw"))

        // 冷却期内新会话仍跳过 h265_hw，避免反复黑屏。
        controller.onNewSession()
        assertEquals("h264_hw", controller.preferredProfile(device))

        // 冷却到期后重新允许尝试 h265_hw。
        now += 61_000L
        assertFalse(controller.isCoolingDown("h265_hw"))
        assertEquals("h265_hw", controller.preferredProfile(device))
    }

    @Test
    fun `network stall never triggers codec fallback`() {
        val controller = CodecFallbackController()
        val device = listOf("h265_hw", "h264_hw", "h264_sw")
        repeat(10) {
            val d = controller.recordFailure(
                profile = "h265_hw",
                kind = CodecFallbackController.FailureKind.NETWORK_STALL,
                reason = "high rtt",
                deviceProfiles = device,
            )
            assertEquals(CodecFallbackController.Decision.Ignore, d)
        }
        assertEquals("h265_hw", controller.preferredProfile(device))
    }

    @Test
    fun `slow decode requests throttle rather than falling back`() {
        val controller = CodecFallbackController()
        val device = listOf("h265_hw", "h264_hw", "h264_sw")
        val d = controller.recordFailure(
            profile = "h265_hw",
            kind = CodecFallbackController.FailureKind.SLOW_DECODE,
            reason = "avgDecMs=40",
            deviceProfiles = device,
        )
        assertTrue(d is CodecFallbackController.Decision.ThrottleFpsOrRes)
        assertEquals("h265_hw", controller.preferredProfile(device))
    }

    @Test
    fun `runtime errors require threshold within window before fallback`() {
        var now = 10_000L
        val controller = CodecFallbackController(
            nowMs = { now },
            runtimeErrorWindowMs = 10_000L,
            runtimeErrorThreshold = 3,
        )
        val device = listOf("h265_hw", "h264_hw", "h264_sw")
        assertTrue(
            controller.recordFailure("h265_hw", CodecFallbackController.FailureKind.RUNTIME_ERROR, "e1", device)
                is CodecFallbackController.Decision.RecoverOnly,
        )
        now += 2_000L
        assertTrue(
            controller.recordFailure("h265_hw", CodecFallbackController.FailureKind.RUNTIME_ERROR, "e2", device)
                is CodecFallbackController.Decision.RecoverOnly,
        )
        now += 2_000L
        val third = controller.recordFailure("h265_hw", CodecFallbackController.FailureKind.RUNTIME_ERROR, "e3", device)
        assertTrue(third is CodecFallbackController.Decision.Fallback)
        assertEquals("h264_hw", (third as CodecFallbackController.Decision.Fallback).nextProfile)
    }

    @Test
    fun `no h264 fallback past h264_sw`() {
        val controller = CodecFallbackController()
        val device = listOf("h264_sw")
        val d = controller.recordFailure("h264_sw", CodecFallbackController.FailureKind.UNSUPPORTED, "fatal", device)
        assertTrue(d is CodecFallbackController.Decision.Fallback)
        assertNull((d as CodecFallbackController.Decision.Fallback).nextProfile)
    }

    @Test
    fun `fallback labels reflect hardware and fallback states`() {
        val controller = CodecFallbackController()
        assertEquals("H.265 硬解", controller.fallbackLabel("h265_hw", hadH265Hw = true, hadH264Hw = true))
        assertEquals("H.264 硬解（回退）", controller.fallbackLabel("h264_hw", hadH265Hw = true, hadH264Hw = true))
        assertEquals("H.264 硬解", controller.fallbackLabel("h264_hw", hadH265Hw = false, hadH264Hw = true))
        assertEquals("H.264 软解（无硬解）", controller.fallbackLabel("h264_sw", hadH265Hw = false, hadH264Hw = false))
    }

    @Test
    fun `encoded frame gate drops p-frames after discontinuity until keyframe or recovery point`() {
        val gate = EncodedFrameGate()
        assertTrue(gate.awaitingRecovery)
        assertFalse(gate.shouldAccept(isKeyframe = false, seq = 1, hasSequenceCheck = true))

        assertTrue(gate.shouldAccept(isKeyframe = true, seq = 10, hasSequenceCheck = true))
        assertFalse(gate.awaitingRecovery)
        assertTrue(gate.shouldAccept(isKeyframe = false, seq = 11, hasSequenceCheck = true))

        // 模拟序号断档（丢了 12 号帧）：13 号 P 帧必须被拒绝且进入等待恢复态。
        assertFalse(gate.shouldAccept(isKeyframe = false, seq = 13, hasSequenceCheck = true))
        assertTrue(gate.awaitingRecovery)
        assertFalse(gate.shouldAccept(isKeyframe = false, seq = 14, hasSequenceCheck = true))

        // 收到恢复点帧后解除锁定。
        assertTrue(gate.shouldAccept(isKeyframe = false, isRecoveryPoint = true, seq = 15, hasSequenceCheck = true))
        assertFalse(gate.awaitingRecovery)
        assertTrue(gate.shouldAccept(isKeyframe = false, seq = 16, hasSequenceCheck = true))

        // 外部主动标记丢帧后，同样拒绝后续 P 帧直到关键帧到达。
        gate.markDiscontinuity()
        assertFalse(gate.shouldAccept(isKeyframe = false, seq = 17, hasSequenceCheck = true))
        assertTrue(gate.shouldAccept(isKeyframe = true, seq = 20, hasSequenceCheck = true))
    }
}
