package com.dsh.remote.gateway

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 帧到达与恢复状态机（纯 Kotlin，无 Android 依赖，便于单测）。
 *
 * 关键不变量（修复 B1/B2）：
 * - 一旦发生任意丢帧、缓冲溢出、截断或解码异常，立即进入 [awaitingRecovery] = true；
 * - 在 [awaitingRecovery] 期间严禁向 MediaCodec 投喂非关键帧/非恢复点（P 帧），
 *   彻底杜绝参考帧缺失造成的马赛克、拖影与发糊；
 * - 只有收到 `isKeyframe == true` 或 `isRecoveryPoint == true` 时才解除锁定并恢复正常解码。
 */
internal class EncodedFrameGate {
    @Volatile
    var awaitingRecovery: Boolean = true
        private set

    @Volatile
    var lastAcceptedSeq: Long = -1L
        private set

    @Volatile
    var lastGoodSeq: Long = -1L
        private set

    /** 当帧被丢弃、截断或解码失败时调用：立刻锁定直到下一个关键帧/恢复点。 */
    fun markDiscontinuity() {
        awaitingRecovery = true
    }

    /** 重置（切编解码器或重挂 Surface 时调用）。 */
    fun reset() {
        awaitingRecovery = true
        lastAcceptedSeq = -1L
        lastGoodSeq = -1L
    }

    /**
     * 判断当前帧是否允许送入解码器。
     * @param seq 可选帧序号（v1 无序号时传 -1L）
     * @param hasSequenceCheck 是否校验序号连续性（v2 开启）
     */
    fun shouldAccept(
        isKeyframe: Boolean,
        isRecoveryPoint: Boolean = false,
        seq: Long = -1L,
        hasSequenceCheck: Boolean = false,
    ): Boolean {
        if (isKeyframe || isRecoveryPoint) {
            awaitingRecovery = false
            if (seq >= 0L) lastAcceptedSeq = seq
            return true
        }
        if (awaitingRecovery) return false
        if (hasSequenceCheck && seq >= 0L && lastAcceptedSeq >= 0L && seq != lastAcceptedSeq + 1L) {
            // 序号断档说明中间有帧丢失，立刻停喂后续 P 帧并请求恢复。
            awaitingRecovery = true
            return false
        }
        if (seq >= 0L) lastAcceptedSeq = seq
        return true
    }

    fun markDecodedOk(seq: Long) {
        if (seq >= 0L) lastGoodSeq = seq
    }
}

/** 物理主屏解码器实时统计快照（供 HUD 与 v2 stats 上报使用）。 */
data class HostScreenStats(
    val rxFps: Int = 0,
    val renderFps: Int = 0,
    val avgDecodeMs: Int = 0,
    val queueDepth: Int = 0,
    val droppedRender: Long = 0L,
    val truncatedDrops: Long = 0L,
    val keyframeRequests: Long = 0L,
    val awaitingRecovery: Boolean = false,
    val actualCodecName: String = "",
    val isHardware: Boolean = false,
    val fallbackLabel: String = "",
)

/**
 * 物理主屏幕异步 MediaCodec 解码管线（`VideoPipeline`）。
 *
 * 相比旧版同步 `HostScreenDecoder`：
 * 1. 使用 `MediaCodec.setCallback(..., HandlerThread("dshv-dec"))` 异步解码，
 *    收包线程只入队不等待，彻底消除 S1 阻塞；
 * 2. 同一轮输出就绪多个帧时只呈现最新帧（旧帧 `releaseOutputBuffer(idx, false)`），
 *    保持参考帧链完整的同时追赶延迟；
 * 3. 显式设置 `KEY_MAX_INPUT_SIZE`，大关键帧超出缓冲时拒绝截断并触发恢复（修复 B2）；
 * 4. 内置 [EncodedFrameGate] 严格等关键帧/恢复点状态机，丢帧后不再送入 P 帧（修复 B1）；
 * 5. 按 [CodecCapabilityProbe] 确切 `codecName` 创建解码器，并按 [CodecFallbackController.FailureKind]
 *    分级上报失败。
 */
internal class HostScreenDecoder(
    private val onDecodeFailure: (
        profile: String,
        codecName: String,
        kind: CodecFallbackController.FailureKind,
        reason: String,
    ) -> Unit,
    private val onNeedKeyframe: (lastGoodSeq: Long) -> Unit,
    private val onStatsUpdate: (HostScreenStats) -> Unit = {},
) {
    private data class QueuedFrame(
        val data: ByteArray,
        val ptsMs: Long,
        val isKeyframe: Boolean,
        val isRecoveryPoint: Boolean,
        val seq: Long,
        val enqueueNs: Long,
    )

    private val lock = Any()
    private val released = AtomicBoolean(false)
    private val gate = EncodedFrameGate()

    private val decoderThread = HandlerThread("dshv-dec").apply { start() }
    private val decoderHandler = Handler(decoderThread.looper)

    @Volatile private var codec: MediaCodec? = null
    @Volatile private var currentSurface: Surface? = null
    @Volatile private var currentProfile: String = ""
    @Volatile private var currentCodecShort: String = ""
    @Volatile private var currentCodecName: String = ""
    @Volatile private var actualCodecName: String = ""
    @Volatile private var actualIsHardware: Boolean = false
    @Volatile private var currentWidth: Int = 0
    @Volatile private var currentHeight: Int = 0
    @Volatile private var currentFps: Int = 60

    /** 有界编码帧队列（按字节限额 8MB，而非固定 4 帧，避免大帧误丢或无界膨胀）。 */
    private val inputQueue = ArrayDeque<QueuedFrame>()
    private var inputQueueBytes = 0L
    private val availableInputIndices = ArrayDeque<Int>()
    private val pendingOutputIndices = ArrayDeque<Pair<Int, Long>>()

    private var pendingKeyframeData: ByteArray? = null
    private var pendingKeyframePtsMs: Long = 0L

    private var rxCountWindow = AtomicInteger(0)
    private var renderCountWindow = AtomicInteger(0)
    private var droppedRenderTotal = AtomicLong(0L)
    private var truncatedDropsTotal = AtomicLong(0L)
    private var keyframeRequestsTotal = AtomicLong(0L)
    private var lastStatsMs = System.currentTimeMillis()
    private var lastKeyframeReqMs = 0L
    private var decodeMsAccum = 0L
    private var decodeSamples = 0
    private var slowDecodeSinceMs = 0L

    private var inFlightPtsNs = HashMap<Long, Long>()
    private var diagSubmitCount = 0
    private var diagRenderCount = 0
    private var diagOutputCount = 0
    private var firstFrameRetryCount = 0
    private val firstFrameRetryTask = Runnable {
        val lastSeq: Long
        val shouldRetry: Boolean
        synchronized(lock) {
            shouldRetry = !released.get() && codec != null && currentSurface?.isValid == true && diagRenderCount == 0 && firstFrameRetryCount < FIRST_FRAME_RETRY_DELAYS_MS.size
            lastSeq = gate.lastGoodSeq
            if (shouldRetry) firstFrameRetryCount += 1
        }
        if (shouldRetry) {
            requestKeyframeThrottled(lastSeq, force = true)
            scheduleFirstFrameWatchdogLockedOrPost()
        }
    }

    companion object {
        private const val MAX_INPUT_QUEUE_BYTES = 8L * 1024L * 1024L
        private const val MIN_KEY_INPUT_SIZE = 2 * 1024 * 1024
        private const val KEYFRAME_REQ_COOLDOWN_MS = 500L
        private const val STATS_INTERVAL_MS = 1_000L
        private val FIRST_FRAME_RETRY_DELAYS_MS = longArrayOf(350L, 900L, 1_800L)

        /** 兼容旧调用点：返回按 `h265_hw → h264_hw → h264_sw` 排序的可用档位。 */
        fun probeSupportedProfiles(): List<String> = CodecCapabilityProbe.probe().defaultProfiles()
    }

    fun attachSurface(surface: Surface?) {
        val replayData: ByteArray?
        val replayPts: Long
        var needKf = false
        var lastSeq = -1L
        synchronized(lock) {
            if (currentSurface === surface) return
            currentSurface = surface
            if (surface == null) {
                stopCodecLocked()
                return
            }
            if (currentCodecShort.isNotEmpty() && currentWidth > 0 && currentHeight > 0) {
                reconfigureLocked(currentProfile, currentCodecShort, currentWidth, currentHeight, currentFps)
                replayData = pendingKeyframeData
                replayPts = pendingKeyframePtsMs
                lastSeq = gate.lastGoodSeq
                needKf = true
            } else {
                replayData = null
                replayPts = 0L
            }
        }
        if (replayData != null) {
            submitFrame(replayData, replayPts, isKeyframe = true)
        }
        if (needKf) {
            requestKeyframeThrottled(lastSeq, force = true)
        }
    }

    fun detachSurface(surface: Surface) {
        synchronized(lock) {
            if (currentSurface !== surface) return
            currentSurface = null
            stopCodecLocked()
        }
    }

    fun configure(profile: String, codecName: String, width: Int, height: Int, fps: Int = 60) {
        var needKf = false
        synchronized(lock) {
            if (released.get()) return
            val nextShort = codecName.lowercase()
            val nextW = width.coerceAtLeast(2)
            val nextH = height.coerceAtLeast(2)
            val sameConfig = currentProfile == profile && currentCodecShort == nextShort &&
                currentWidth == nextW && currentHeight == nextH
            currentProfile = profile
            currentCodecShort = nextShort
            currentCodecName = ""
            currentWidth = nextW
            currentHeight = nextH
            currentFps = fps.coerceIn(15, 120)
            gate.reset()
            if (!sameConfig) {
                pendingKeyframeData = null
            }
            clearQueuesLocked()
            if (currentSurface != null) {
                reconfigureLocked(currentProfile, currentCodecShort, currentWidth, currentHeight, currentFps)
                needKf = true
            }
        }
        if (needKf) {
            requestKeyframeThrottled(-1L, force = true)
        }
    }

    private fun scheduleFirstFrameWatchdogLockedOrPost() {
        val idx = firstFrameRetryCount.coerceIn(0, FIRST_FRAME_RETRY_DELAYS_MS.lastIndex)
        if (firstFrameRetryCount < FIRST_FRAME_RETRY_DELAYS_MS.size && !released.get()) {
            decoderHandler.removeCallbacks(firstFrameRetryTask)
            decoderHandler.postDelayed(firstFrameRetryTask, FIRST_FRAME_RETRY_DELAYS_MS[idx])
        }
    }

    private fun reconfigureLocked(
        profile: String,
        codecShort: String,
        width: Int,
        height: Int,
        fps: Int,
    ) {
        stopCodecLocked()
        val surface = currentSurface ?: return
        val mime = CodecCapabilityProbe.MIME_BY_CODEC[codecShort] ?: run {
            onDecodeFailure(profile, codecShort, CodecFallbackController.FailureKind.UNSUPPORTED, "Unsupported mime: $codecShort")
            return
        }

        val summary = CodecCapabilityProbe.probe(width, height, fps)
        val candidate = summary.candidateFor(profile, codecShort)
        val preferHw = profile.endsWith("_hw") || !profile.endsWith("_sw")
        // 如果客户端要求硬解但探测结果显示没有该硬解，直接报 UNSUPPORTED 走下一级。
        if (preferHw && candidate != null && !candidate.isHardware) {
            onDecodeFailure(
                profile,
                candidate.codecName,
                CodecFallbackController.FailureKind.UNSUPPORTED,
                "No hardware decoder for $codecShort",
            )
            return
        }

        val chosenName = candidate?.codecName.orEmpty()
        val maxInputSize = maxOf(width * height * 3 / 2, MIN_KEY_INPUT_SIZE)

        fun buildFormat(withOptionalLowLatency: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputSize)
                if (withOptionalLowLatency) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (candidate?.supportsLowLatency != false)) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                }
            }

        var lastError: Throwable? = null
        // 最多两次尝试：第一次带低延迟扩展键；失败则剥离可选扩展键重试一次。
        for (attempt in 0..1) {
            var mc: MediaCodec? = null
            try {
                mc = if (chosenName.isNotEmpty()) {
                    MediaCodec.createByCodecName(chosenName)
                } else {
                    MediaCodec.createDecoderByType(mime)
                }
                val activeMc = mc
                activeMc.setCallback(object : MediaCodec.Callback() {
                    override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
                        synchronized(lock) {
                            if (c !== codec) return
                            availableInputIndices.addLast(index)
                            feedInputLocked()
                        }
                    }

                    override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                        synchronized(lock) {
                            if (c !== codec) return
                            diagOutputCount += 1
                            if (diagOutputCount <= 5) {
                                android.util.Log.i("HostScreen", "onOutput idx=$index size=${info.size} pts=${info.presentationTimeUs} flags=${info.flags}")
                            }
                            pendingOutputIndices.addLast(index to info.presentationTimeUs)
                            drainOutputsLatestOnlyLocked(c)
                        }
                    }

                    override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                        val prof: String
                        val cName: String
                        synchronized(lock) {
                            if (c !== codec) return
                            prof = currentProfile.ifEmpty { currentCodecShort }
                            cName = actualCodecName
                            gate.markDiscontinuity()
                        }
                        onDecodeFailure(
                            prof,
                            cName,
                            CodecFallbackController.FailureKind.RUNTIME_ERROR,
                            e.diagnosticInfo ?: e.message ?: "MediaCodec async error",
                        )
                    }

                    override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) = Unit
                }, decoderHandler)

                activeMc.configure(buildFormat(withOptionalLowLatency = attempt == 0), surface, null, 0)
                activeMc.start()
                codec = activeMc
                currentCodecName = chosenName
                actualCodecName = runCatching { activeMc.name }.getOrDefault(chosenName.ifEmpty { mime })
                actualIsHardware = candidate?.isHardware ?: !CodecCapabilityProbe.isSoftwareDecoderName(actualCodecName)
                diagSubmitCount = 0
                diagOutputCount = 0
                diagRenderCount = 0
                firstFrameRetryCount = 0
                android.util.Log.i(
                    "HostScreen",
                    "configured profile=$profile short=$codecShort chosen=$chosenName actual=$actualCodecName hw=$actualIsHardware ${width}x$height@$fps attempt=$attempt surfaceValid=${surface.isValid}",
                )
                gate.reset()
                slowDecodeSinceMs = 0L
                scheduleFirstFrameWatchdogLockedOrPost()
                return
            } catch (t: Throwable) {
                lastError = t
                runCatching { mc?.stop() }
                runCatching { mc?.release() }
            }
        }
        stopCodecLocked()
        onDecodeFailure(
            profile,
            chosenName.ifEmpty { mime },
            CodecFallbackController.FailureKind.UNSUPPORTED,
            lastError?.message ?: "MediaCodec configure failed",
        )
    }

    /** 通知解码管线外部发生丢包/队列溢出：立刻停喂 P 帧并请求恢复。 */
    fun markExternalDrop() {
        val lastSeq: Long
        synchronized(lock) {
            gate.markDiscontinuity()
            lastSeq = gate.lastGoodSeq
        }
        requestKeyframeThrottled(lastSeq, force = false)
    }

    fun submitFrame(
        data: ByteArray,
        ptsMs: Long,
        isKeyframe: Boolean,
        isRecoveryPoint: Boolean = false,
        seq: Long = -1L,
        hasSequenceCheck: Boolean = false,
    ) {
        if (released.get() || data.isEmpty()) return
        rxCountWindow.incrementAndGet()
        var needKf = false
        var lastSeq = -1L
        synchronized(lock) {
            if (isKeyframe) {
                pendingKeyframeData = data
                pendingKeyframePtsMs = ptsMs
            }
            if (codec == null) return

            if (!gate.shouldAccept(isKeyframe, isRecoveryPoint, seq, hasSequenceCheck)) {
                needKf = true
                lastSeq = gate.lastGoodSeq
            } else {
                // 队列接近字节上限时：如果是新关键帧，清空积压旧帧直接追新；否则停止喂 P 帧并请求恢复。
                if (inputQueueBytes + data.size > MAX_INPUT_QUEUE_BYTES) {
                    if (isKeyframe || isRecoveryPoint) {
                        clearInputQueueLocked()
                    } else {
                        gate.markDiscontinuity()
                        needKf = true
                        lastSeq = gate.lastGoodSeq
                    }
                }
                if (!needKf) {
                    val frame = QueuedFrame(
                        data = data,
                        ptsMs = ptsMs,
                        isKeyframe = isKeyframe,
                        isRecoveryPoint = isRecoveryPoint,
                        seq = seq,
                        enqueueNs = System.nanoTime(),
                    )
                    inputQueue.addLast(frame)
                    inputQueueBytes += data.size
                    feedInputLocked()
                }
            }
        }
        if (needKf) {
            requestKeyframeThrottled(lastSeq, force = false)
        }
        maybeEmitStats()
    }

    private fun feedInputLocked() {
        val mc = codec ?: return
        while (availableInputIndices.isNotEmpty() && inputQueue.isNotEmpty()) {
            val frame = inputQueue.first()
            val idx = availableInputIndices.first()
            val buf = try {
                mc.getInputBuffer(idx)
            } catch (_: Throwable) {
                null
            }
            if (buf == null) {
                availableInputIndices.removeFirst()
                continue
            }
            buf.clear()
            if (frame.data.size > buf.remaining()) {
                // 绝不静默截断（修复 B2）：丢弃本帧并锁定等待关键帧。
                inputQueue.removeFirst()
                inputQueueBytes = (inputQueueBytes - frame.data.size).coerceAtLeast(0L)
                truncatedDropsTotal.incrementAndGet()
                gate.markDiscontinuity()
                val lastSeq = gate.lastGoodSeq
                decoderHandler.post { requestKeyframeThrottled(lastSeq, force = true) }
                continue
            }
            inputQueue.removeFirst()
            inputQueueBytes = (inputQueueBytes - frame.data.size).coerceAtLeast(0L)
            availableInputIndices.removeFirst()
            try {
                buf.put(frame.data, 0, frame.data.size)
                val ptsUs = frame.ptsMs * 1000L
                inFlightPtsNs[ptsUs] = frame.enqueueNs
                val flags = if (frame.isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                mc.queueInputBuffer(idx, 0, frame.data.size, ptsUs, flags)
                diagSubmitCount += 1
                if (diagSubmitCount <= 5 || frame.isKeyframe) {
                    val head = frame.data.take(8).joinToString(" ") { "%02x".format(it) }
                    android.util.Log.i("HostScreen", "queued #$diagSubmitCount len=${frame.data.size} key=${frame.isKeyframe} pts=${frame.ptsMs} head=[$head]")
                }
                if (frame.seq >= 0L) gate.markDecodedOk(frame.seq)
            } catch (t: Throwable) {
                gate.markDiscontinuity()
                val prof = currentProfile.ifEmpty { currentCodecShort }
                val cName = actualCodecName
                decoderHandler.post {
                    onDecodeFailure(
                        prof,
                        cName,
                        CodecFallbackController.FailureKind.RUNTIME_ERROR,
                        t.message ?: "queueInputBuffer failed",
                    )
                }
                return
            }
        }
    }

    /** 只呈现最新一帧：如果队列里积压了多个输出，旧帧只 release 不上屏（参考帧链完整）。 */
    private fun drainOutputsLatestOnlyLocked(mc: MediaCodec) {
        if (pendingOutputIndices.isEmpty()) return
        val nowNs = System.nanoTime()
        while (pendingOutputIndices.size > 1) {
            val (staleIdx, stalePts) = pendingOutputIndices.removeFirst()
            inFlightPtsNs.remove(stalePts)
            runCatching { mc.releaseOutputBuffer(staleIdx, false) }
            droppedRenderTotal.incrementAndGet()
        }
        val (latestIdx, latestPts) = pendingOutputIndices.removeFirst()
        val enqNs = inFlightPtsNs.remove(latestPts)
        if (enqNs != null && enqNs <= nowNs) {
            val decMs = ((nowNs - enqNs) / 1_000_000L).coerceIn(0L, 10_000L)
            decodeMsAccum += decMs
            decodeSamples += 1
        }
        runCatching {
            mc.releaseOutputBuffer(latestIdx, true)
            renderCountWindow.incrementAndGet()
            diagRenderCount += 1
            decoderHandler.removeCallbacks(firstFrameRetryTask)
            if (diagRenderCount <= 5) {
                android.util.Log.i("HostScreen", "rendered #$diagRenderCount idx=$latestIdx surfaceValid=${currentSurface?.isValid}")
            }
        }.onFailure { err ->
            android.util.Log.w("HostScreen", "releaseOutputBuffer failed: ${err.message}")
        }
    }

    private fun requestKeyframeThrottled(lastGoodSeq: Long, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastKeyframeReqMs < KEYFRAME_REQ_COOLDOWN_MS) return
        lastKeyframeReqMs = now
        keyframeRequestsTotal.incrementAndGet()
        onNeedKeyframe(lastGoodSeq)
    }

    private fun maybeEmitStats() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastStatsMs
        if (elapsed < STATS_INTERVAL_MS) return
        lastStatsMs = now
        val scale = 1000f / elapsed.coerceAtLeast(1L)
        val rxFps = (rxCountWindow.getAndSet(0) * scale).toInt()
        val renderFps = (renderCountWindow.getAndSet(0) * scale).toInt()
        val avgDecMs: Int
        val qDepth: Int
        val prof: String
        val cName: String
        val isHw: Boolean
        val awaiting: Boolean
        synchronized(lock) {
            avgDecMs = if (decodeSamples > 0) (decodeMsAccum / decodeSamples).toInt() else 0
            decodeMsAccum = 0L
            decodeSamples = 0
            qDepth = inputQueue.size
            prof = currentProfile
            cName = actualCodecName
            isHw = actualIsHardware
            awaiting = gate.awaitingRecovery
            // 慢解码检测（只对硬解生效）：持续超过 1.5× 帧间隔且有积压时上报节流信号，不盲目降级。
            val frameBudgetMs = (1000f / currentFps.coerceAtLeast(15)).toInt()
            if (isHw && qDepth >= 3 && avgDecMs > (frameBudgetMs * 1.5f).toInt()) {
                if (slowDecodeSinceMs == 0L) slowDecodeSinceMs = now
                else if (now - slowDecodeSinceMs >= 3_000L) {
                    slowDecodeSinceMs = now
                    decoderHandler.post {
                        onDecodeFailure(
                            prof,
                            cName,
                            CodecFallbackController.FailureKind.SLOW_DECODE,
                            "avgDecMs=$avgDecMs qDepth=$qDepth",
                        )
                    }
                }
            } else {
                slowDecodeSinceMs = 0L
            }
        }
        android.util.Log.i(
            "HostScreen",
            "stats codec=$cName hw=$isHw rx=$rxFps ren=$renderFps dec=${avgDecMs}ms q=$qDepth drop=${droppedRenderTotal.get()} trunc=${truncatedDropsTotal.get()} kf=${keyframeRequestsTotal.get()} wait=$awaiting",
        )
        onStatsUpdate(
            HostScreenStats(
                rxFps = rxFps,
                renderFps = renderFps,
                avgDecodeMs = avgDecMs,
                queueDepth = qDepth,
                droppedRender = droppedRenderTotal.get(),
                truncatedDrops = truncatedDropsTotal.get(),
                keyframeRequests = keyframeRequestsTotal.get(),
                awaitingRecovery = awaiting,
                actualCodecName = cName,
                isHardware = isHw,
            ),
        )
    }

    private fun clearInputQueueLocked() {
        inputQueue.clear()
        inputQueueBytes = 0L
    }

    private fun clearQueuesLocked() {
        clearInputQueueLocked()
        availableInputIndices.clear()
        pendingOutputIndices.clear()
        inFlightPtsNs.clear()
    }

    private fun stopCodecLocked() {
        val old = codec
        codec = null
        decoderHandler.removeCallbacks(firstFrameRetryTask)
        clearQueuesLocked()
        gate.reset()
        if (old != null) {
            runCatching { old.stop() }
            runCatching { old.release() }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        synchronized(lock) {
            currentSurface = null
            stopCodecLocked()
        }
        runCatching { decoderThread.quitSafely() }
    }
}
