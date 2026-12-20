package com.dsh.remote.feedback

import kotlin.math.sqrt

/**
 * 加速度计摇一摇判定（防误触版）：
 * - 低通滤波分离重力，只看线性加速度，避免走路/拿手机的静态重力分量干扰；
 * - 不再只看“瞬时冲击能量”，而是要求线性加速度在阈值以上**连续反向摆动**：
 *   至少 4 次有效挥动、相邻两次方向相反且每个方向持续不少于 40ms、全部发生在 1.1 秒窗口内；
 *   单次磕碰、放下手机、桌面抖动、单向加速、高频细碎震动都不会触发；
 * - 触发后带冷却时间，防止一次摇动连续弹窗。
 *
 * 纯 Kotlin 实现，不依赖 Android，便于确定性单测。
 */
class ShakeDetector(
    private val strokeThresholdG: Float = 0.8f,
    private val requiredStrokes: Int = 4,
    private val windowMs: Long = 1_100L,
    private val minStrokeGapMs: Long = 40L,
    private val cooldownMs: Long = 1_500L,
    private val gravityAlpha: Float = 0.9f,
) {
    private var hasGravity = false
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f

    private var firstStrokeMs = -1L
    private var lastDirX = 0f
    private var lastDirY = 0f
    private var lastDirZ = 0f
    private var candidateDirX = 0f
    private var candidateDirY = 0f
    private var candidateDirZ = 0f
    private var candidateSinceMs = -1L
    private var strokes = 0
    private var lastTriggerMs = -1L
    private var lastTimestampMs = -1L
    private var lastStrongMs = -1L

    fun reset() {
        hasGravity = false
        gravityX = 0f
        gravityY = 0f
        gravityZ = 0f
        clearStrokes()
        lastTriggerMs = -1L
        lastTimestampMs = -1L
        lastStrongMs = -1L
    }

    /**
     * 输入一帧加速度计读数（单位 m/s²）与时间戳（毫秒）。
     * 返回 true 表示本次采样完成了一次完整摇动。
     */
    fun onSample(x: Float, y: Float, z: Float, timestampMs: Long): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        if (lastTimestampMs >= 0L && timestampMs < lastTimestampMs) {
            reset()
        }
        lastTimestampMs = timestampMs

        if (!hasGravity) {
            gravityX = x
            gravityY = y
            gravityZ = z
            hasGravity = true
            return false
        }

        gravityX = gravityAlpha * gravityX + (1f - gravityAlpha) * x
        gravityY = gravityAlpha * gravityY + (1f - gravityAlpha) * y
        gravityZ = gravityAlpha * gravityZ + (1f - gravityAlpha) * z

        val linearX = x - gravityX
        val linearY = y - gravityY
        val linearZ = z - gravityZ
        val linearMagnitude = sqrt(linearX * linearX + linearY * linearY + linearZ * linearZ)
        val linearG = linearMagnitude / EARTH_GRAVITY
        if (linearG < strokeThresholdG || linearMagnitude <= 0f) return false

        // 长时间没有有效挥动（例如放下手机后隔了很久才碰一下）时清空历史，
        // 避免把两次互不相关的动作拼成一次摇动。
        if (lastStrongMs >= 0L && timestampMs - lastStrongMs > maxStrongGapMs) {
            clearStrokes()
        }
        lastStrongMs = timestampMs

        // 冷却期内清空挥动计数，避免冷却刚结束时被冷却期内的残余动作“预充能”。
        if (lastTriggerMs >= 0L && timestampMs >= lastTriggerMs && timestampMs - lastTriggerMs < cooldownMs) {
            clearStrokes()
            return false
        }

        val nx = linearX / linearMagnitude
        val ny = linearY / linearMagnitude
        val nz = linearZ / linearMagnitude

        if (strokes == 0) {
            startStroke(timestampMs, nx, ny, nz)
            return false
        }

        // 超过时间窗口仍未凑齐反向挥动：从当前这一下重新开始。
        if (timestampMs - firstStrokeMs > windowMs) {
            startStroke(timestampMs, nx, ny, nz)
            return false
        }

        val dot = nx * lastDirX + ny * lastDirY + nz * lastDirZ
        if (dot <= REVERSAL_DOT_THRESHOLD) {
            // 方向反转必须持续至少 minStrokeGapMs 才确认；
            // 20Hz 之类的高频细碎抖动在一个方向只停留 20~30ms，不会累计成一次有效挥动。
            val candidateMatches = candidateSinceMs >= 0L &&
                nx * candidateDirX + ny * candidateDirY + nz * candidateDirZ > 0.3f
            if (!candidateMatches) {
                candidateDirX = nx
                candidateDirY = ny
                candidateDirZ = nz
                candidateSinceMs = timestampMs
                return false
            }
            candidateDirX = nx
            candidateDirY = ny
            candidateDirZ = nz
            if (timestampMs - candidateSinceMs < minStrokeGapMs) return false

            strokes += 1
            lastDirX = nx
            lastDirY = ny
            lastDirZ = nz
            candidateSinceMs = -1L
            if (strokes >= requiredStrokes) {
                clearStrokes()
                lastTriggerMs = timestampMs
                return true
            }
        } else {
            // 同方向：跟随当前方向向量，便于检测斜向摇动后的反向。
            candidateSinceMs = -1L
            lastDirX = nx
            lastDirY = ny
            lastDirZ = nz
        }
        return false
    }

    private fun startStroke(timestampMs: Long, nx: Float, ny: Float, nz: Float) {
        firstStrokeMs = timestampMs
        lastDirX = nx
        lastDirY = ny
        lastDirZ = nz
        candidateSinceMs = -1L
        strokes = 1
    }

    private fun clearStrokes() {
        firstStrokeMs = -1L
        lastDirX = 0f
        lastDirY = 0f
        lastDirZ = 0f
        candidateDirX = 0f
        candidateDirY = 0f
        candidateDirZ = 0f
        candidateSinceMs = -1L
        strokes = 0
    }

    private companion object {
        const val EARTH_GRAVITY = 9.80665f
        /** 两次有效挥动之间允许的最大静默间隔。 */
        const val maxStrongGapMs = 180L
        /** 点积 <= -0.25 表示方向夹角超过约 104°，视为反向挥动。 */
        const val REVERSAL_DOT_THRESHOLD = -0.25f
    }
}
