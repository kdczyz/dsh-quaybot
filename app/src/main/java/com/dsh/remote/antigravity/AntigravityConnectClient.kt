package com.dsh.remote.antigravity

import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.gateway.RemoteGatewaySessionProvider
import com.dsh.remote.gateway.isGatewayRemoteTransport
import com.dsh.remote.gateway.parseSshHostParts
import com.dsh.remote.gateway.resolvedAntigravityAppDataDir
import com.dsh.remote.net.E2eWebSocket
import com.dsh.remote.ssh.LocalForwarder
import com.dsh.remote.ssh.MarkerStreamFilter
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import com.dsh.remote.ssh.RemoteDirectoryBrowser
import com.dsh.remote.ssh.RemoteEnvPrelude
import com.dsh.remote.ssh.RemoteFileListing
import com.dsh.remote.ssh.RemoteFileOps
import com.dsh.remote.ssh.RemoteShell
import com.dsh.remote.ssh.SshSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 远端未找到 `language_server`（仅装了旧版 `agy` CLI 时触发降级）。 */
class AntigravityLanguageServerNotFoundException(message: String) : IllegalStateException(message)

/**
 * Connect 协议 5 字节流式信封编解码（`application/connect+json`）：
 * `[flags: 1B | length: 4B big-endian | payload]`
 * - `flags & 0x01`: payload 经 gzip 压缩；
 * - `flags & 0x02`: EndStreamResponse（携带可选 `error` 对象）。
 */
internal object ConnectEnvelopeCodec {
    const val FLAG_COMPRESSED: Int = 0x01
    const val FLAG_END_STREAM: Int = 0x02

    data class Frame(
        val flags: Int,
        val json: JsonObject,
    ) {
        val isEndStream: Boolean get() = (flags and FLAG_END_STREAM) != 0
    }

    fun encodeFrame(payloadJson: String, flags: Int = 0): ByteArray {
        val body = payloadJson.toByteArray(Charsets.UTF_8)
        val out = ByteArray(5 + body.size)
        out[0] = (flags and 0xFF).toByte()
        out[1] = ((body.size ushr 24) and 0xFF).toByte()
        out[2] = ((body.size ushr 16) and 0xFF).toByte()
        out[3] = ((body.size ushr 8) and 0xFF).toByte()
        out[4] = (body.size and 0xFF).toByte()
        System.arraycopy(body, 0, out, 5, body.size)
        return out
    }

    fun readFrame(input: InputStream): Frame? {
        val header = ByteArray(5)
        var read = 0
        while (read < 5) {
            val n = input.read(header, read, 5 - read)
            if (n < 0) {
                if (read == 0) return null
                throw EOFException("Connect 流式信封头不完整")
            }
            read += n
        }
        val flags = header[0].toInt() and 0xFF
        val len = ((header[1].toInt() and 0xFF) shl 24) or
            ((header[2].toInt() and 0xFF) shl 16) or
            ((header[3].toInt() and 0xFF) shl 8) or
            (header[4].toInt() and 0xFF)
        if (len < 0 || len > 32 * 1024 * 1024) {
            throw IllegalStateException("Connect 信封长度异常：$len")
        }
        val raw = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(raw, off, len - off)
            if (n < 0) throw EOFException("Connect 流式帧被截断")
            off += n
        }
        val plain = if ((flags and FLAG_COMPRESSED) != 0) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        } else {
            raw
        }
        val text = plain.toString(Charsets.UTF_8).trim()
        val obj = if (text.isEmpty()) {
            buildJsonObject {}
        } else {
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: buildJsonObject {}
        }
        return Frame(flags = flags, json = obj)
    }
}

/**
 * `StreamAgentStateUpdates` 增量轨迹状态缓冲器：
 * 在内存中按 `stepsUpdate.indices` 局部覆盖/追加步骤，避免每次收到流帧都全量拉取 `GetCascadeTrajectory`。
 */
internal class AntigravityTrajectoryBuffer(
    val cascadeId: String,
) {
    private val steps = ArrayList<JsonObject?>()
    var trajectoryId: String = ""
        private set
    var status: String = ""
        private set
    var fullyIdle: Boolean? = null
        private set
    var totalSteps: Int = 0
        private set

    @Synchronized
    fun seed(snapshot: AntigravityConnectClient.TrajectorySnapshot, overwriteExisting: Boolean = true): Boolean {
        if (!overwriteExisting && steps.isNotEmpty()) {
            // 若流的首帧是稀疏补丁，steps 前段可能留有 null 空洞；此时补齐空洞但不覆盖流已写入的新步骤
            val hasNullHoles = steps.any { it == null }
            val needsMeta = (trajectoryId.isBlank() && snapshot.trajectoryId.isNotBlank()) ||
                (status.isBlank() && snapshot.status.isNotBlank())
            if (!hasNullHoles && !needsMeta) return false
            var changed = false
            if (trajectoryId.isBlank() && snapshot.trajectoryId.isNotBlank()) {
                trajectoryId = snapshot.trajectoryId
                changed = true
            }
            if (status.isBlank() && snapshot.status.isNotBlank()) {
                status = snapshot.status
                fullyIdle = !isStatusActive(snapshot.status)
                changed = true
            }
            if (hasNullHoles) {
                for (i in snapshot.steps.indices) {
                    val idx = snapshot.stepIndices.getOrNull(i) ?: i
                    if (idx < 0) continue
                    while (steps.size <= idx) steps.add(null)
                    if (steps[idx] == null) {
                        steps[idx] = snapshot.steps[i]
                        changed = true
                    }
                }
                val nextTotal = maxOf(totalSteps, snapshot.numTotalSteps, steps.size)
                if (nextTotal != totalSteps) {
                    totalSteps = nextTotal
                    changed = true
                }
            }
            return changed
        }
        if (snapshot.trajectoryId.isNotBlank()) trajectoryId = snapshot.trajectoryId
        if (snapshot.status.isNotBlank()) {
            status = snapshot.status
            fullyIdle = !isStatusActive(snapshot.status)
        }
        steps.clear()
        if (snapshot.stepIndices.size == snapshot.steps.size && snapshot.stepIndices.isNotEmpty()) {
            for (i in snapshot.steps.indices) {
                val idx = snapshot.stepIndices[i]
                if (idx < 0) continue
                while (steps.size <= idx) steps.add(null)
                steps[idx] = snapshot.steps[i]
            }
        } else {
            steps.addAll(snapshot.steps)
        }
        totalSteps = maxOf(snapshot.numTotalSteps, steps.size)
        return true
    }

    @Synchronized
    fun stepCount(): Int = steps.size

    @Synchronized
    fun hasGaps(): Boolean = steps.any { it == null }

    /** 返回最早的仍处于运行/等待态的步骤索引，供增量拉取扩大回看窗口避免漏更新。 */
    @Synchronized
    fun firstRunningStepIndex(): Int {
        for (i in steps.indices) {
            val st = steps[i]?.agsStr("status")?.uppercase().orEmpty()
            if (st.contains("RUNNING") || st.contains("PENDING") || st.contains("GENERATING") || st.contains("WAITING")) {
                return i
            }
        }
        return -1
    }

    private fun isStatusActive(raw: String): Boolean {
        val s = raw.uppercase()
        return s.contains("RUNNING") || s.contains("IN_PROGRESS") || s == "ACTIVE"
    }

    /**
     * 合并一条 `StreamAgentStateUpdatesResponse` 帧；返回 `true` 表示轨迹步骤或运行状态有实际变化。
     */
    @Synchronized
    fun applyAgentStateUpdate(frameJson: JsonObject): Boolean {
        val update = frameJson.agsObj("update") ?: frameJson
        var changed = false

        update.agsStr("trajectoryId")?.takeIf { it.isNotBlank() }?.let {
            if (trajectoryId != it) {
                trajectoryId = it
                changed = true
            }
        }
        val mainTraj = update.agsObj("mainTrajectoryUpdate") ?: update.agsObj("trajectoryUpdate")
        val nextStatus = mainTraj?.agsStr("status")?.takeIf { it.isNotBlank() }
            ?: update.agsStr("status")?.takeIf { it.isNotBlank() }
            ?: update.agsStr("runStatus")?.takeIf { it.isNotBlank() }
        if (nextStatus != null && nextStatus != status) {
            status = nextStatus
            changed = true
        }
        val nextIdle = mainTraj?.agsBool("fullyIdle")
            ?: update.agsBool("fullyIdle")
            ?: mainTraj?.agsBool("notFullyIdle")?.let { !it }
            ?: update.agsBool("notFullyIdle")?.let { !it }
        if (nextIdle != null && nextIdle != fullyIdle) {
            fullyIdle = nextIdle
            changed = true
        }
        // 仅推送 fullyIdle 变化而未携带 status 字段时，同步校正 status，避免旧 RUNNING 一直遮蔽空闲态
        if (nextIdle != null && nextStatus == null) {
            if (nextIdle && isStatusActive(status)) {
                status = "CASCADE_RUN_STATUS_IDLE"
                changed = true
            } else if (!nextIdle && !isStatusActive(status)) {
                status = "CASCADE_RUN_STATUS_RUNNING"
                changed = true
            }
        }

        val stepsUpdate = mainTraj?.agsObj("stepsUpdate") ?: update.agsObj("stepsUpdate")
        if (stepsUpdate != null) {
            val patchSteps = stepsUpdate.agsArr("steps")?.agsObjects().orEmpty()
            val indices = stepsUpdate.agsArr("indices")
                ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                .orEmpty()
            val totalLen = stepsUpdate.agsLong("totalLength")?.toInt()
            val startOffset = (
                stepsUpdate.agsObj("pageBounds")?.agsLong("startIndex")
                    ?: stepsUpdate.agsLong("startIndex")
                )?.toInt()?.coerceAtLeast(0) ?: 0

            if (patchSteps.isNotEmpty()) {
                if (indices.size == patchSteps.size) {
                    for (i in patchSteps.indices) {
                        val idx = indices[i]
                        if (idx < 0) continue
                        while (steps.size <= idx) steps.add(null)
                        steps[idx] = patchSteps[i]
                    }
                } else {
                    for (i in patchSteps.indices) {
                        val idx = startOffset + i
                        while (steps.size <= idx) steps.add(null)
                        steps[idx] = patchSteps[i]
                    }
                }
                changed = true
            }
            if (totalLen != null && totalLen >= 0) {
                while (steps.size > totalLen) {
                    steps.removeAt(steps.size - 1)
                    changed = true
                }
                if (totalSteps != totalLen) {
                    totalSteps = totalLen
                    changed = true
                }
            } else if (steps.size > totalSteps) {
                totalSteps = steps.size
                changed = true
            }
        } else {
            // 兼容整段 trajectory.steps 直接下发的快照帧
            val fullSteps = (mainTraj?.agsObj("trajectory") ?: update.agsObj("trajectory"))
                ?.agsArr("steps")?.agsObjects().orEmpty()
            if (fullSteps.isNotEmpty()) {
                steps.clear()
                steps.addAll(fullSteps)
                totalSteps = fullSteps.size
                changed = true
            }
        }
        return changed
    }

    /** 合并 `GetCascadeTrajectorySteps(stepOffset)` 增量响应。 */
    @Synchronized
    fun applyIncrementalSteps(
        stepOffset: Int,
        tailSteps: List<JsonObject>,
        totalStepsHint: Int? = null,
        statusHint: String? = null,
    ): Boolean {
        var changed = false
        if (!statusHint.isNullOrBlank() && statusHint != status) {
            status = statusHint
            fullyIdle = !isStatusActive(statusHint)
            changed = true
        }
        if (tailSteps.isNotEmpty()) {
            val base = stepOffset.coerceAtLeast(0)
            for (i in tailSteps.indices) {
                val idx = base + i
                while (steps.size <= idx) steps.add(null)
                steps[idx] = tailSteps[i]
            }
            changed = true
        }
        if (totalStepsHint != null && totalStepsHint >= 0) {
            while (steps.size > totalStepsHint) {
                steps.removeAt(steps.size - 1)
                changed = true
            }
            if (totalSteps != totalStepsHint) {
                totalSteps = totalStepsHint
                changed = true
            }
        } else if (steps.size > totalSteps) {
            totalSteps = steps.size
            changed = true
        }
        return changed
    }

    @Synchronized
    fun toSnapshot(): AntigravityConnectClient.TrajectorySnapshot {
        val effectiveStatus = when {
            status.isNotBlank() -> status
            fullyIdle == true -> "CASCADE_RUN_STATUS_IDLE"
            fullyIdle == false -> "CASCADE_RUN_STATUS_RUNNING"
            else -> ""
        }
        val nonNullSteps = ArrayList<JsonObject>(steps.size)
        val nonNullIndices = ArrayList<Int>(steps.size)
        for (i in steps.indices) {
            val step = steps[i] ?: continue
            nonNullSteps.add(step)
            nonNullIndices.add(i)
        }
        return AntigravityConnectClient.TrajectorySnapshot(
            cascadeId = cascadeId,
            trajectoryId = trajectoryId,
            status = effectiveStatus,
            steps = nonNullSteps,
            numTotalSteps = maxOf(totalSteps, steps.size),
            stepIndices = nonNullIndices,
        )
    }
}

/**
 * 复刻官方 Antigravity Desktop (`dist/remote/` + `dist/languageServer.js`) 的原生 SSH 客户端：
 *
 * 1. **发现优先（与桌面端 100% 实时同进程同步）**：
 *    - 优先扫描 `~/.gemini/<appDataDir>/daemon/hub_*.json`，验证 PID 与 `/healthz` 后直接挂载运行中的桌面版 Hub；
 *    - 桌面端未打开时，检查/拉起官方常驻 SSH `language_server`（`--persistent_mode --workspace_id agy-hub-ssh --app_data_dir <appDataDir>`），发现文件为 `ls_<sha256(workspaceId)[:16]>.json`；
 * 2. **安全转发与 ConnectRPC**：
 *    - 通过 [LocalForwarder] 转发至远端 `127.0.0.1:<httpPort>`；
 *    - 请求携带 `Connect-Protocol-Version: 1`、`x-codeium-csrf-token` 与 `x-antigravity-csrf-token`；
 *    - 使用只读 `GetCascadeTrajectory` + `StreamCascadeReactiveUpdates` 实时同步，**绝不打断桌面端正在运行的任务**；
 *    - 使用 `product.v1.ConversationService` 原生支持标题、置顶、归档、星标、实时 `runState` 与删除。
 */
class AntigravityConnectClient(
    private val entry: GatewayEntry,
    private val gatewayProviderFactory: ((GatewayEntry) -> RemoteGatewaySessionProvider)? = null,
) {
    companion object {
        const val REMOTE_LS_WORKSPACE_ID = "agy-hub-ssh"
        const val LS_API_SERVER_URL = "https://generativelanguage.googleapis.com"
        const val LS_CLOUD_CODE_ENDPOINT = "https://daily-cloudcode-pa.googleapis.com"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val CONNECT_STREAM_MEDIA = "application/connect+json".toMediaType()

        const val VERBOSITY_PROD_UI = "CLIENT_TRAJECTORY_VERBOSITY_PROD_UI"

        /** 对齐官方 `bootstrapProtocol.js`: `ls_${sha256(workspaceId).slice(0, 16)}.json`。 */
        fun discoveryFileNameFor(workspaceId: String = REMOTE_LS_WORKSPACE_ID): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(workspaceId.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }
            return "ls_${hex.take(16)}.json"
        }

        /** 构造 `exa.jetski_cortex_pb.StreamAgentStateUpdatesRequest`（官方桌面 Hub 实时增量流）。 */
        internal fun buildStreamAgentStateUpdatesRequest(
            conversationId: String,
            subscriberId: String = "quay-${UUID.randomUUID().toString().take(8)}",
        ): JsonObject = buildJsonObject {
            put("conversationId", conversationId)
            put("subscriberId", subscriberId)
            put("trajectoryVerbosity", VERBOSITY_PROD_UI)
        }

        /** 构造精简版 `GetCascadeTrajectoryRequest`（强制 `PROD_UI`，避免回传数 MB 调试元数据）。 */
        internal fun buildGetTrajectoryRequest(cascadeId: String): JsonObject = buildJsonObject {
            put("cascadeId", cascadeId)
            put("verbosity", VERBOSITY_PROD_UI)
            put("trajectoryVerbosity", VERBOSITY_PROD_UI)
        }

        /** 构造增量 `GetCascadeTrajectoryStepsRequest`（仅拉取 `stepOffset` 之后的步骤）。 */
        internal fun buildGetTrajectoryStepsRequest(cascadeId: String, stepOffset: Int): JsonObject = buildJsonObject {
            put("cascadeId", cascadeId)
            put("stepOffset", stepOffset.coerceAtLeast(0))
            put("verbosity", VERBOSITY_PROD_UI)
            put("trajectoryVerbosity", VERBOSITY_PROD_UI)
        }

        /**
         * 构造 `exa.language_server_pb.StartCascadeRequest`：
         * 必须携带非 `UNSPECIFIED` 的 `source`（桌面端交互会话为 `CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE`），
         * 否则 `language_server` 返回 HTTP 400 `CortexTrajectorySource is unspecified`。
         */
        internal fun buildStartCascadeRequest(cleanCwd: String): JsonObject = buildJsonObject {
            put("source", "CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE")
            if (cleanCwd.isNotBlank()) {
                val uri = if (cleanCwd.startsWith("file://")) cleanCwd else "file://$cleanCwd"
                put("workspaceUris", buildJsonArray { add(JsonPrimitive(uri)) })
            }
        }

        /**
         * 构造 `exa.language_server_pb.SendUserCascadeMessageRequest`：
         * 区分 protobuf 枚举型模型 (`MODEL_*` / `MODEL_ALIAS_*` → `requestedModel`) 与字符串型模型 (`modelName`)。
         */
        internal fun buildSendUserCascadeMessageRequest(
            cascadeId: String,
            composedText: String,
            attachments: List<RemoteAttachmentPayload> = emptyList(),
            modelId: String? = null,
            modeId: String? = null,
            clientMessageId: String = UUID.randomUUID().toString(),
        ): JsonObject = buildJsonObject {
            put("cascadeId", cascadeId)
            put(
                "items",
                buildJsonArray {
                    if (composedText.isNotBlank()) {
                        add(buildJsonObject { put("text", composedText) })
                    }
                },
            )
            val imgs = attachments.filter { it.isImage && it.bytes.isNotEmpty() }
            if (imgs.isNotEmpty()) {
                put(
                    "images",
                    buildJsonArray {
                        imgs.forEach { img ->
                            add(
                                buildJsonObject {
                                    put("base64Data", RemoteAttachmentHelper.encodeBase64(img.bytes))
                                    put("mimeType", img.mediaType.ifBlank { "image/jpeg" })
                                    put("caption", img.name)
                                },
                            )
                        }
                    },
                )
            }
            if (!modelId.isNullOrBlank() || !modeId.isNullOrBlank()) {
                put(
                    "cascadeConfig",
                    buildJsonObject {
                        put(
                            "plannerConfig",
                            buildJsonObject {
                                if (!modelId.isNullOrBlank()) {
                                    when {
                                        modelId.startsWith("MODEL_ALIAS_") -> put(
                                            "requestedModel",
                                            buildJsonObject { put("alias", modelId) },
                                        )
                                        modelId.startsWith("MODEL_") -> put(
                                            "requestedModel",
                                            buildJsonObject { put("model", modelId) },
                                        )
                                        else -> put("modelName", modelId)
                                    }
                                }
                                if (!modeId.isNullOrBlank()) {
                                    val isReadOnly = modeId == "plan" || modeId == "readonly"
                                    put(
                                        "conversational",
                                        buildJsonObject {
                                            put("agenticMode", !isReadOnly)
                                            put(
                                                "plannerMode",
                                                if (isReadOnly) {
                                                    "CONVERSATIONAL_PLANNER_MODE_READ_ONLY"
                                                } else {
                                                    "CONVERSATIONAL_PLANNER_MODE_DEFAULT"
                                                },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
            put("clientMessageId", clientMessageId)
        }

        /**
         * 构造 `exa.language_server_pb.HandleCascadeUserInteractionRequest`：
         * 严格对齐 `exa.cortex_pb.CascadeUserInteraction` oneof 字段定义（`ApprovalInteraction` 使用 `confirm`）。
         */
        internal fun buildHandleUserInteractionRequest(
            approval: AntigravityApproval,
            allow: Boolean,
            allowAlways: Boolean = false,
        ): JsonObject {
            val scopeValue = if (allowAlways) "PERMISSION_SCOPE_CONVERSATION" else "PERMISSION_SCOPE_ONCE"
            val interaction = buildJsonObject {
                if (approval.trajectoryId.isNotBlank()) put("trajectoryId", approval.trajectoryId)
                if (approval.stepIndex >= 0) put("stepIndex", approval.stepIndex)
                when (approval.interactionKind.lowercase()) {
                    "run_command", "runcommand" -> put(
                        "runCommand",
                        buildJsonObject {
                            put("confirm", allow)
                            if (approval.proposedCommand.isNotBlank()) {
                                put("proposedCommandLine", approval.proposedCommand)
                                put("submittedCommandLine", approval.proposedCommand)
                            }
                        },
                    )
                    "file_permission", "filepermission" -> put(
                        "filePermission",
                        buildJsonObject {
                            put("allow", allow)
                            put("scope", scopeValue)
                        },
                    )
                    "permission" -> put(
                        "permission",
                        buildJsonObject {
                            put("allow", allow)
                            put("scope", scopeValue)
                        },
                    )
                    "mcp" -> put(
                        "mcp",
                        buildJsonObject { put("confirm", allow) },
                    )
                    else -> put(
                        "approvalInteraction",
                        buildJsonObject { put("confirm", allow) },
                    )
                }
            }
            return buildJsonObject {
                put("cascadeId", approval.sessionId)
                put("interaction", interaction)
            }
        }
    }

    data class ConnectProgress(
        val sshAuthenticated: Boolean = false,
        val discoveryDetail: String = "",
        val transportMode: AntigravityTransportMode = AntigravityTransportMode.DESKTOP_HUB,
        val tunnelDetail: String = "",
        val authDetail: String = "",
    )

    data class DiscoveryResult(
        val pid: Long,
        val httpPort: Int,
        val httpsPort: Int,
        val csrfToken: String,
        val lsVersion: String,
        val transportMode: AntigravityTransportMode,
        val remoteHome: String,
    )

    data class TrajectorySnapshot(
        val cascadeId: String,
        val trajectoryId: String,
        val status: String,
        val steps: List<JsonObject>,
        val numTotalSteps: Int,
        val stepIndices: List<Int> = emptyList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var closed = false
    @Volatile private var discovery: DiscoveryResult? = null
    @Volatile private var activeStreamCall: Call? = null
    @Volatile private var activeGatewayStreamWs: E2eWebSocket? = null
    @Volatile private var gatewayProvider: RemoteGatewaySessionProvider? = null

    private var ssh: SshSession? = null
    private var forwarder: LocalForwarder? = null
    private var httpClient: OkHttpClient? = null
    private var streamClient: OkHttpClient? = null
    private var appDataDir: String = entry.resolvedAntigravityAppDataDir()
    /** 单条轨迹补查的工作区缓存（CLI/官方远程会话不在全局轨迹接口里）。 */
    private val sessionWorkspaceCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun connect(onProgress: ((ConnectProgress) -> Unit)? = null): AntigravityConnectionInfo =
        withContext(Dispatchers.IO) {
            appDataDir = entry.resolvedAntigravityAppDataDir()
            if (entry.isGatewayRemoteTransport()) {
                return@withContext connectViaGateway(onProgress)
            }
            val (user, host, portRaw) = parseSshHostParts(entry.sshHost)
            val sshPort = portRaw.toIntOrNull() ?: 22
            if (user.isBlank() || host.isBlank()) {
                throw IllegalStateException("SSH 主机格式应为 user@host[:port]")
            }
            val session = SshSession.connect(user, host, sshPort, entry.password, entry.keyName)
            ssh = session
            var progress = ConnectProgress(sshAuthenticated = true)
            onProgress?.invoke(progress)
            try {
                val disc = bootstrapLanguageServer(session, appDataDir)
                discovery = disc
                progress = progress.copy(
                    transportMode = disc.transportMode,
                    discoveryDetail = when (disc.transportMode) {
                        AntigravityTransportMode.DESKTOP_HUB -> "已挂载运行中的桌面 Hub（PID ${disc.pid}，端口 ${disc.httpPort}）"
                        AntigravityTransportMode.PERSISTENT_LS -> "已连接常驻桌面守护进程（PID ${disc.pid}，端口 ${disc.httpPort}）"
                        AntigravityTransportMode.GATEWAY_LAN -> "已通过局域网网关直连宿主机"
                        AntigravityTransportMode.GATEWAY_RELAY -> "已通过中继 E2EE 网关连接宿主机"
                        AntigravityTransportMode.ACP_FALLBACK -> "ACP 降级"
                    },
                )
                onProgress?.invoke(progress)

                val fwd = LocalForwarder.bind { LocalForwarder.Target(session, "127.0.0.1", disc.httpPort) }
                forwarder = fwd
                val sharedPool = ConnectionPool(8, 5, TimeUnit.MINUTES)
                httpClient = OkHttpClient.Builder()
                    .connectionPool(sharedPool)
                    .retryOnConnectionFailure(true)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    .build()
                streamClient = OkHttpClient.Builder()
                    .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
                    .retryOnConnectionFailure(true)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    .build()

                val healthy = checkHealth(timeoutMs = 8_000L)
                if (!healthy) {
                    throw IllegalStateException("已建立 SSH 本地转发（127.0.0.1:${fwd.port}），但远端 language_server /healthz 未通过")
                }
                progress = progress.copy(tunnelDetail = "127.0.0.1:${fwd.port} → 远端 127.0.0.1:${disc.httpPort}（/healthz 200）")
                onProgress?.invoke(progress)

                val authNote = runCatching {
                    val auth = unaryCall("exa.language_server_pb.LanguageServerService/GetAuthStatus", buildJsonObject {}, 10_000L)
                    auth.agsStr("email") ?: auth.agsObj("userStatus")?.agsStr("email") ?: "已校验 CSRF 与登录态"
                }.getOrDefault("CSRF 鉴权通过")
                progress = progress.copy(authDetail = authNote)
                onProgress?.invoke(progress)

                AntigravityConnectionInfo(
                    agentName = "Antigravity Language Server",
                    version = disc.lsVersion,
                    userAgent = "antigravity-ls/${disc.lsVersion}",
                    transportMode = disc.transportMode,
                    httpPort = disc.httpPort,
                    appDataDir = appDataDir,
                    remoteHome = disc.remoteHome,
                )
            } catch (e: Throwable) {
                close()
                throw e
            }
        }

    /**
     * 发现或按官方 `remoteLsArgs` 启动远端 `language_server`：
     * 1. 优先挂载运行中桌面版 `hub_*.json`；
     * 2. 次选复用常驻 `ls_<sha256('agy-hub-ssh')[:16]>.json`；
     * 3. 再次定位桌面版/缓存中的 `language_server` 并常驻拉起；
     * 4. 若远端无 `language_server`，抛出 [AntigravityLanguageServerNotFoundException] 供上层降级 ACP。
     */
    private suspend fun bootstrapLanguageServer(session: SshSession, dataDir: String): DiscoveryResult {
        val marker = MarkerStreamFilter.newHexMarker()
        val discName = discoveryFileNameFor(REMOTE_LS_WORKSPACE_ID)
        val configured = RemoteShell.shQuote(entry.antigravityPath.trim())
        val script = buildString {
            appendLine("umask 077")
            append(RemoteEnvPrelude.shellSnippet())
            appendLine("M=${RemoteShell.shQuote(marker)}")
            appendLine("APPDIR=${RemoteShell.shQuote(dataDir)}")
            appendLine("DISCNAME=${RemoteShell.shQuote(discName)}")
            appendLine("DAEMON=\"\$HOME/.gemini/\$APPDIR/daemon\"")
            appendLine("LOGDIR=\"\$HOME/.quay-antigravity\"")
            appendLine("mkdir -p \"\$DAEMON\" \"\$LOGDIR\" 2>/dev/null || true")
            appendLine("printf '%s HOME %s\\n' \"\$M\" \"\$HOME\"")
            appendLine("_health_ok() {")
            appendLine("  P=\"\$1\"")
            appendLine("  [ -n \"\$P\" ] && [ \"\$P\" -gt 0 ] 2>/dev/null || return 1")
            appendLine("  if command -v curl >/dev/null 2>&1; then")
            appendLine("    curl -fsS --max-time 2 \"http://127.0.0.1:\$P/healthz\" >/dev/null 2>&1 && return 0")
            appendLine("  elif command -v python3 >/dev/null 2>&1; then")
            appendLine("    python3 - \"\$P\" <<'PY' 2>/dev/null && return 0")
            appendLine("import urllib.request, sys")
            appendLine("urllib.request.urlopen(f'http://127.0.0.1:{sys.argv[1]}/healthz', timeout=2).read()")
            appendLine("PY")
            appendLine("  elif command -v nc >/dev/null 2>&1; then")
            appendLine("    nc -z 127.0.0.1 \"\$P\" >/dev/null 2>&1 && return 0")
            appendLine("  fi")
            appendLine("  return 1")
            appendLine("}")
            appendLine("_check_disc_file() {")
            appendLine("  F=\"\$1\"")
            appendLine("  [ -f \"\$F\" ] || return 1")
            appendLine("  J=\$(tr -d '\\r\\n' < \"\$F\" 2>/dev/null)")
            appendLine("  case \"\$J\" in *'\"httpPort\"'*'\"csrfToken\"'*|*'\"csrfToken\"'*'\"httpPort\"'*) ;; *) return 1 ;; esac")
            appendLine("  PID=\$(printf '%s' \"\$J\" | sed -n 's/.*\"pid\"[[:space:]]*:[[:space:]]*\\([0-9][0-9]*\\).*/\\1/p')")
            appendLine("  HPORT=\$(printf '%s' \"\$J\" | sed -n 's/.*\"httpPort\"[[:space:]]*:[[:space:]]*\\([0-9][0-9]*\\).*/\\1/p')")
            appendLine("  [ -n \"\$PID\" ] && kill -0 \"\$PID\" 2>/dev/null || return 1")
            appendLine("  _health_ok \"\$HPORT\" || return 1")
            appendLine("  printf '%s' \"\$J\"")
            appendLine("  return 0")
            appendLine("}")
            // 优先级 1：扫描运行中的桌面 Hub（按修改时间从新到旧）
            appendLine("for hf in \$(ls -1t \"\$DAEMON\"/hub_*.json 2>/dev/null); do")
            appendLine("  OUT=\$(_check_disc_file \"\$hf\") && { printf '%s READY_HUB %s\\n' \"\$M\" \"\$OUT\"; exit 0; }")
            appendLine("done")
            // 优先级 2：复用常驻 SSH LS
            appendLine("OUT=\$(_check_disc_file \"\$DAEMON/\$DISCNAME\") && { printf '%s READY_LS %s\\n' \"\$M\" \"\$OUT\"; exit 0; }")
            // 优先级 3：定位 language_server 二进制并按官方 remoteLsArgs 拉起
            appendLine("CFG=$configured")
            appendLine("case \"\$CFG\" in \"~\") CFG=\"\$HOME\" ;; \"~/\"*) CFG=\"\$HOME/\${CFG#~/}\" ;; esac")
            appendLine("LS_BIN=\"\"")
            appendLine("if [ -n \"\$CFG\" ]; then")
            appendLine("  for cand in \"\$CFG\" \"\$CFG/language_server\" \"\$CFG/resources/bin/language_server\" \"\$CFG/Contents/Resources/bin/language_server\"; do")
            appendLine("    if [ -f \"\$cand\" ] && [ -x \"\$cand\" ]; then LS_BIN=\"\$cand\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$LS_BIN\" ]; then")
            appendLine("  for cand in /opt/Antigravity-App-*/resources/bin/language_server /opt/antigravity*/resources/bin/language_server '/Applications/Antigravity.app/Contents/Resources/bin/language_server' \"\$HOME/Applications/Antigravity.app/Contents/Resources/bin/language_server\" \$(ls -1t \"\$HOME/.antigravity-hub-server\"/bin/*/language_server 2>/dev/null); do")
            appendLine("    if [ -f \"\$cand\" ] && [ -x \"\$cand\" ]; then LS_BIN=\"\$cand\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$LS_BIN\" ]; then printf '%s ERROR_NOLS language_server not found\\n' \"\$M\"; exit 127; fi")
            appendLine("CSRF=\"\$(cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen 2>/dev/null || printf '%s-%s' \"\$(date +%s)\" \"\$\$\")\"")
            appendLine("rm -f \"\$DAEMON/\$DISCNAME\" 2>/dev/null || true")
            appendLine("nohup \"\$LS_BIN\" --standalone --override_ide_name antigravity --subclient_type hub --override_user_agent_name antigravity --http_server_port 0 --https_server_port 0 --csrf_token \"\$CSRF\" --app_data_dir \"\$APPDIR\" --api_server_url $LS_API_SERVER_URL --cloud_code_endpoint $LS_CLOUD_CODE_ENDPOINT --enable_sidecars --persistent_mode --workspace_id $REMOTE_LS_WORKSPACE_ID </dev/null >>\"\$LOGDIR/ls.log\" 2>&1 &")
            appendLine("LPID=\$!")
            appendLine("i=0")
            appendLine("while [ \"\$i\" -lt 40 ]; do")
            appendLine("  OUT=\$(_check_disc_file \"\$DAEMON/\$DISCNAME\") && { printf '%s READY_LS %s\\n' \"\$M\" \"\$OUT\"; exit 0; }")
            appendLine("  if ! kill -0 \"\$LPID\" 2>/dev/null; then")
            appendLine("    TAIL=\$(tail -n 15 \"\$LOGDIR/ls.log\" 2>/dev/null | tr '\\n' ' ')")
            appendLine("    printf '%s ERROR_START %s\\n' \"\$M\" \"\$TAIL\"")
            appendLine("    exit 1")
            appendLine("  fi")
            appendLine("  sleep 0.5 2>/dev/null || sleep 1")
            appendLine("  i=\$((i+1))")
            appendLine("done")
            appendLine("printf '%s ERROR_START timeout waiting for discovery file\\n' \"\$M\"")
            appendLine("exit 1")
        }
        val res = session.run(script, 40_000)
        var home = ""
        for (line in res.stdout.lineSequence()) {
            val ev = MarkerStreamFilter.parseMarkedLine(line, marker) ?: continue
            when (ev.event) {
                "HOME" -> home = ev.payload.trim()
                "READY_HUB", "READY_LS" -> {
                    val mode = if (ev.event == "READY_HUB") {
                        AntigravityTransportMode.DESKTOP_HUB
                    } else {
                        AntigravityTransportMode.PERSISTENT_LS
                    }
                    return parseDiscoveryJson(ev.payload, mode, home)
                }
                "ERROR_NOLS" -> throw AntigravityLanguageServerNotFoundException("远端未找到 Antigravity 桌面版 language_server")
                "ERROR_START" -> {
                    val clean = RemoteEnvPrelude.redactSecrets(ev.payload).take(400)
                    throw IllegalStateException("远端 Antigravity language_server 启动失败：$clean")
                }
            }
        }
        if (res.exitCode == 127) {
            throw AntigravityLanguageServerNotFoundException("远端未找到 Antigravity 桌面版 language_server")
        }
        val detail = RemoteEnvPrelude.redactSecrets(
            listOf(res.stderr, res.stdout).joinToString("\n").trim(),
        ).takeLast(400)
        throw IllegalStateException("远端 Antigravity 桌面服务引导失败${if (detail.isNotBlank()) "：$detail" else ""}")
    }

    /** 网关模式连接：经 QuayRemote E2EE v2（同局域网直连优先 + 多中继容灾）对接宿主机 `agent-bridge`。 */
    private suspend fun connectViaGateway(
        onProgress: ((ConnectProgress) -> Unit)?,
    ): AntigravityConnectionInfo {
        val provider = gatewayProviderFactory?.invoke(entry) ?: RemoteGatewaySessionProvider(entry)
        gatewayProvider = provider
        try {
            val conn = provider.connect()
            val mode = if (conn.isLan) AntigravityTransportMode.GATEWAY_LAN else AntigravityTransportMode.GATEWAY_RELAY
            var progress = ConnectProgress(
                sshAuthenticated = true,
                transportMode = mode,
                tunnelDetail = "${conn.routeLabel}（${conn.baseUrl}）",
            )
            onProgress?.invoke(progress)

            val caps = provider.fetchCapabilities()
            if (!caps.antigravityAvailable) {
                throw IllegalStateException(
                    "远端宿主机未检测到 Antigravity language_server（网关模式不走 SSH ACP 降级，请在电脑端启动 Antigravity 桌面版）",
                )
            }
            val disc = DiscoveryResult(
                pid = 0L,
                httpPort = 0,
                httpsPort = 0,
                csrfToken = "",
                lsVersion = caps.antigravityLsVersion,
                transportMode = mode,
                remoteHome = caps.home,
            )
            discovery = disc
            val hostDetail = buildString {
                append(if (caps.antigravityRunning) "宿主机 Antigravity 运行中" else "宿主机已安装 Antigravity（按需拉起）")
                if (caps.platform.isNotBlank()) append(" · ${caps.platform}")
                if (caps.antigravityLsVersion.isNotBlank()) append(" · v${caps.antigravityLsVersion}")
            }
            progress = progress.copy(discoveryDetail = hostDetail)
            onProgress?.invoke(progress)

            val authNote = runCatching {
                val auth = unaryCall("exa.language_server_pb.LanguageServerService/GetAuthStatus", buildJsonObject {}, 12_000L)
                auth.agsStr("email") ?: auth.agsObj("userStatus")?.agsStr("email") ?: "宿主机本地 CSRF 鉴权通过"
            }.getOrDefault("E2EE 网关通道就绪")
            progress = progress.copy(authDetail = authNote)
            onProgress?.invoke(progress)

            return AntigravityConnectionInfo(
                agentName = "Antigravity Language Server",
                version = caps.antigravityLsVersion,
                userAgent = "antigravity-gateway/${caps.antigravityLsVersion}",
                transportMode = mode,
                httpPort = 0,
                appDataDir = appDataDir,
                remoteHome = caps.home,
                notice = if (conn.isLan) "当前通过局域网直连 E2EE 网关" else null,
            )
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** 仅在 App 回到前台且当前挂载的是常驻 LS、无运行中任务时调用一次，检查是否新出现了桌面 Hub。 */
    suspend fun isDesktopHubNewlyAvailable(): Boolean {
        if (gatewayProvider != null) return false
        val session = ssh ?: return false
        if (closed || !session.isAlive()) return false
        if (discovery?.transportMode == AntigravityTransportMode.DESKTOP_HUB) return false
        val script = buildString {
            appendLine("DAEMON=\"\$HOME/.gemini/${appDataDir}/daemon\"")
            appendLine("for hf in \$(ls -1t \"\$DAEMON\"/hub_*.json 2>/dev/null); do")
            appendLine("  [ -f \"\$hf\" ] || continue")
            appendLine("  J=\$(tr -d '\\r\\n' < \"\$hf\" 2>/dev/null)")
            appendLine("  PID=\$(printf '%s' \"\$J\" | sed -n 's/.*\"pid\"[[:space:]]*:[[:space:]]*\\([0-9][0-9]*\\).*/\\1/p')")
            appendLine("  HPORT=\$(printf '%s' \"\$J\" | sed -n 's/.*\"httpPort\"[[:space:]]*:[[:space:]]*\\([0-9][0-9]*\\).*/\\1/p')")
            appendLine("  if [ -n \"\$PID\" ] && kill -0 \"\$PID\" 2>/dev/null && [ -n \"\$HPORT\" ]; then")
            appendLine("    if command -v curl >/dev/null 2>&1 && curl -fsS --max-time 2 \"http://127.0.0.1:\$HPORT/healthz\" >/dev/null 2>&1; then")
            appendLine("      echo 'QUAY_HUB_UP'; exit 0")
            appendLine("    fi")
            appendLine("  fi")
            appendLine("done")
        }
        val res = runCatching { session.run(script, 5_000) }.getOrNull() ?: return false
        return res.stdout.contains("QUAY_HUB_UP")
    }

    internal fun parseDiscoveryJson(
        rawJson: String,
        mode: AntigravityTransportMode,
        home: String,
    ): DiscoveryResult {
        val obj = runCatching { Json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: throw IllegalStateException("无法解析远端 Antigravity 发现文件")
        val httpPort = obj.agsLong("httpPort")?.toInt() ?: 0
        val httpsPort = obj.agsLong("httpsPort")?.toInt() ?: 0
        val csrf = obj.agsStr("csrfToken").orEmpty()
        val pid = obj.agsLong("pid") ?: 0L
        val ver = obj.agsStr("lsVersion").orEmpty()
        if (httpPort !in 1..65535 || csrf.isBlank()) {
            throw IllegalStateException("远端 Antigravity 发现文件缺少有效的 httpPort 或 csrfToken")
        }
        return DiscoveryResult(
            pid = pid,
            httpPort = httpPort,
            httpsPort = httpsPort,
            csrfToken = csrf,
            lsVersion = ver,
            transportMode = mode,
            remoteHome = home,
        )
    }

    // ---------------------------------------------------------------------
    // ConnectRPC HTTP+JSON 与 Server-Streaming 通信
    // ---------------------------------------------------------------------

    private fun baseUrl(): String {
        val fwd = forwarder ?: throw IllegalStateException("SSH 转发隧道尚未建立")
        return "http://127.0.0.1:${fwd.port}"
    }

    private fun csrfToken(): String = discovery?.csrfToken
        ?: throw IllegalStateException("缺少 Antigravity CSRF 凭证")

    suspend fun checkHealth(timeoutMs: Long = 8_000L): Boolean = withContext(Dispatchers.IO) {
        if (closed) return@withContext false
        val gw = gatewayProvider
        if (gw != null) {
            return@withContext runCatching { gw.checkHealth().ok }.getOrDefault(false)
        }
        val hc = httpClient ?: return@withContext false
        val fwd = forwarder ?: return@withContext false
        if (ssh?.isAlive() != true) return@withContext false
        runCatching {
            val probeClient = hc.newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("http://127.0.0.1:${fwd.port}/healthz")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp -> resp.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun unaryCall(
        serviceMethod: String,
        body: JsonObject,
        timeoutMs: Long = 25_000L,
    ): JsonObject = withContext(Dispatchers.IO) {
        val path = serviceMethod.trimStart('/')
        val gw = gatewayProvider
        if (gw != null) {
            val encodedDir = URLEncoder.encode(appDataDir, "UTF-8")
            val res = gw.requestJson(
                method = "POST",
                pathAndQuery = "/__agent/antigravity/rpc/$path?appDataDir=$encodedDir",
                jsonBody = body.toString(),
                readTimeoutMs = timeoutMs,
            )
            if (res.code !in 200..299) {
                val parsedErr = runCatching { Json.parseToJsonElement(res.bodyText) as? JsonObject }.getOrNull()
                val msg = parsedErr?.agsStr("message") ?: parsedErr?.agsStr("error") ?: res.bodyText.take(300)
                throw IllegalStateException("Antigravity 网关 RPC 失败（HTTP ${res.code}）：$msg")
            }
            if (res.bodyText.isBlank()) return@withContext buildJsonObject {}
            return@withContext runCatching { Json.parseToJsonElement(res.bodyText) as? JsonObject }.getOrNull()
                ?: buildJsonObject {}
        }
        val hc = httpClient ?: throw IllegalStateException("Antigravity HTTP 客户端未就绪")
        val token = csrfToken()
        val req = Request.Builder()
            .url("${baseUrl()}/$path")
            .header("Content-Type", "application/json")
            .header("Connect-Protocol-Version", "1")
            .header("x-codeium-csrf-token", token)
            .header("x-antigravity-csrf-token", token)
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        val callClient = hc.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        callClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val parsedErr = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                val msg = parsedErr?.agsStr("message") ?: raw.take(300)
                val safe = RemoteEnvPrelude.redactSecrets(msg, listOf(token))
                throw IllegalStateException("Antigravity RPC 失败（HTTP ${resp.code}）：$safe")
            }
            if (raw.isBlank()) return@withContext buildJsonObject {}
            runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: buildJsonObject {}
        }
    }

    /**
     * 订阅官方桌面端实时增量流 `StreamAgentStateUpdates`（5 字节信封帧 `application/connect+json`）：
     * - 显式携带 `Accept-Encoding: identity` 与 `Connect-Accept-Encoding: identity` 防止流式分块被 gzip 缓冲攒批；
     * - 服务端直接推送 `update.mainTrajectoryUpdate.stepsUpdate` 局部增量补丁，**零额外 HTTP 往返**。
     */
    suspend fun streamAgentStateUpdates(
        cascadeId: String,
        onUpdate: suspend (JsonObject) -> Unit,
        onReactiveTick: (suspend (JsonObject) -> Unit)? = null,
    ) {
        val gw = gatewayProvider
        if (gw != null) {
            streamAntigravityOverGatewayWs(gw, cascadeId, onUpdate, onReactiveTick)
            return
        }
        openConnectServerStream(
            serviceMethod = "exa.language_server_pb.LanguageServerService/StreamAgentStateUpdates",
            reqBody = buildStreamAgentStateUpdatesRequest(cascadeId),
            onMessage = onUpdate,
        )
    }

    /** 网关模式实时流：经 `/__dsh/ws` → `/__agent/antigravity/stream` 规避中继 HTTP 空闲超时。 */
    private suspend fun streamAntigravityOverGatewayWs(
        gw: RemoteGatewaySessionProvider,
        cascadeId: String,
        onUpdate: suspend (JsonObject) -> Unit,
        onReactiveTick: (suspend (JsonObject) -> Unit)?,
    ) = withContext(Dispatchers.IO) {
        val events = Channel<Pair<String, JsonObject>>(Channel.UNLIMITED)
        val encodedId = URLEncoder.encode(cascadeId, "UTF-8")
        val encodedDir = URLEncoder.encode(appDataDir, "UTF-8")
        val targetPath = "/__agent/antigravity/stream?cascadeId=$encodedId&appDataDir=$encodedDir"

        activeGatewayStreamWs?.close(1000, "resubscribe")
        val ws = gw.openWebSocket(
            targetPathAndQuery = targetPath,
            compress = true,
            listener = object : E2eWebSocket.Listener {
                override fun onOpen(response: okhttp3.Response) {}

                override fun onText(text: String) {
                    val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                    val kind = obj.agsStr("kind").orEmpty()
                    when (kind) {
                        "agent_state", "reactive_tick" -> {
                            val frame = obj.agsObj("frame") ?: buildJsonObject {}
                            events.trySend(kind to frame)
                        }
                        "end" -> {
                            val err = obj.agsObj("error")
                            if (err != null) {
                                val msg = err.agsStr("message") ?: err.toString()
                                events.close(IllegalStateException("实时流结束：$msg"))
                            } else {
                                events.close()
                            }
                        }
                    }
                }

                override fun onClosed(code: Int, reason: String) {
                    events.close()
                }

                override fun onFailure(error: Throwable, response: okhttp3.Response?) {
                    events.close(error)
                }
            },
        )
        activeGatewayStreamWs = ws
        try {
            for ((kind, frame) in events) {
                if (closed) break
                if (kind == "reactive_tick") {
                    onReactiveTick?.invoke(frame) ?: onUpdate(frame)
                } else {
                    onUpdate(frame)
                }
            }
        } finally {
            if (activeGatewayStreamWs === ws) {
                activeGatewayStreamWs = null
            }
            runCatching { ws.close(1000, "stream-done") }
        }
    }

    /**
     * 旧版流降级回退：`StreamCascadeReactiveUpdates`（仅推送变更信号，需配合增量 `getTrajectorySteps`）。
     */
    suspend fun streamCascadeReactiveUpdates(
        cascadeId: String,
        onUpdate: suspend (JsonObject) -> Unit,
    ) = openConnectServerStream(
        serviceMethod = "exa.language_server_pb.LanguageServerService/StreamCascadeReactiveUpdates",
        reqBody = buildJsonObject {
            put("protocolVersion", 1)
            put("id", cascadeId)
            put("subscriberId", "quay-${UUID.randomUUID().toString().take(8)}")
        },
        onMessage = onUpdate,
    )

    private suspend fun openConnectServerStream(
        serviceMethod: String,
        reqBody: JsonObject,
        onMessage: suspend (JsonObject) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sc = streamClient ?: return@withContext
        val token = csrfToken()
        val path = serviceMethod.trimStart('/')
        val framed = ConnectEnvelopeCodec.encodeFrame(reqBody.toString())
        val req = Request.Builder()
            .url("${baseUrl()}/$path")
            .header("Content-Type", "application/connect+json")
            .header("Connect-Protocol-Version", "1")
            .header("Accept-Encoding", "identity")
            .header("Connect-Accept-Encoding", "identity")
            .header("x-codeium-csrf-token", token)
            .header("x-antigravity-csrf-token", token)
            .post(framed.toRequestBody(CONNECT_STREAM_MEDIA))
            .build()
        val call = sc.newCall(req)
        activeStreamCall?.cancel()
        activeStreamCall = call
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("$path 失败（HTTP ${resp.code}）")
            }
            val input = resp.body?.byteStream() ?: return@withContext
            while (!closed) {
                val frame = ConnectEnvelopeCodec.readFrame(input) ?: break
                if (frame.isEndStream) {
                    val err = frame.json.agsObj("error")
                    if (err != null) {
                        val code = err.agsStr("code").orEmpty()
                        val msg = err.agsStr("message") ?: err.toString()
                        throw IllegalStateException(
                            "实时流结束${if (code.isNotBlank()) "($code)" else ""}：${RemoteEnvPrelude.redactSecrets(msg, listOf(token))}",
                        )
                    }
                    break
                }
                onMessage(frame.json)
            }
        }
    }

    fun cancelActiveStream() {
        activeStreamCall?.cancel()
        activeStreamCall = null
        activeGatewayStreamWs?.close(1000, "cancel")
        activeGatewayStreamWs = null
    }

    // ---------------------------------------------------------------------
    // 高层官方 RPC（ConversationService + LanguageServerService）
    // ---------------------------------------------------------------------

    /**
     * 并发合并 `product.v1.ConversationService/ListConversations` 与 `GetAllCascadeTrajectories`，
     * 耗时直接减半，一次性拿到完整的标题、置顶、归档、星标、工作区 CWD 与实时运行态。
     */
    suspend fun listSessions(): List<AntigravitySessionSummary> = coroutineScope {
        val byId = LinkedHashMap<String, AntigravitySessionSummary>()
        val home = discovery?.remoteHome.orEmpty()

        val convDeferred = async {
            runCatching {
                unaryCall(
                    "product.v1.ConversationService/ListConversations",
                    buildJsonObject {
                        put("pageSize", 100)
                        put("includeArchived", true)
                    },
                    15_000L,
                )
            }.getOrNull()
        }
        val trajDeferred = async {
            runCatching {
                unaryCall(
                    "exa.language_server_pb.LanguageServerService/GetAllCascadeTrajectories",
                    buildJsonObject { put("excludeSubtrajectories", true) },
                    15_000L,
                )
            }.getOrNull()
        }

        // 1. ConversationService（权威用户注解：title / pinned / archived / starred / runState）
        val convRes = convDeferred.await()
        convRes?.agsArr("conversations")?.agsObjects().orEmpty().forEach { c ->
            val id = c.agsStr("id")?.takeIf { it.isNotBlank() } ?: return@forEach
            val meta = c.agsObj("metadata")
            val ann = c.agsObj("annotations")
            val st = c.agsObj("state")
            val title = ann?.agsStr("title")?.takeIf { it.isNotBlank() }
                ?: st?.agsStr("summary").orEmpty()
            byId[id] = AntigravitySessionSummary(
                id = id,
                cwd = "",
                title = title,
                updatedAt = parseIsoTime(st?.agsStr("updateTime") ?: meta?.agsStr("createTime")),
                pinned = ann?.agsBool("pinned") == true,
                archived = ann?.agsBool("archived") == true,
                starred = ann?.agsBool("starred") == true,
                runState = st?.agsStr("runState").orEmpty(),
                projectId = meta?.agsStr("projectId"),
            )
        }

        // 2. GetAllCascadeTrajectories（补充 workspaces CWD、精确运行态与未被 ConversationService 返回的轨迹）
        val trajRes = trajDeferred.await()
        val summariesMap = trajRes?.agsObj("trajectorySummaries")
        val trajectoryIds = HashSet<String>()
        if (summariesMap != null) {
            for ((cid, el) in summariesMap) {
                val s = el as? JsonObject ?: continue
                if (s.agsBool("killed") == true) continue
                trajectoryIds += cid
                val ann = s.agsObj("annotations")
                val cwd = primaryWorkspaceCwd(s.agsArr("workspaces")?.agsObjects().orEmpty(), home)
                val statusStr = s.agsStr("status").orEmpty()
                val isRunning = statusStr == "CASCADE_RUN_STATUS_RUNNING" || s.agsBool("notFullyIdle") == true
                val title = ann?.agsStr("title")?.takeIf { it.isNotBlank() }
                    ?: s.agsStr("summary").orEmpty()
                val updated = parseIsoTime(s.agsStr("lastModifiedTime") ?: s.agsStr("createdTime"))
                val existing = byId[cid]
                if (existing != null) {
                    byId[cid] = existing.copy(
                        cwd = existing.cwd.ifBlank { cwd },
                        title = existing.title.ifBlank { title },
                        updatedAt = maxOf(existing.updatedAt, updated),
                        pinned = existing.pinned || ann?.agsBool("pinned") == true,
                        archived = existing.archived || ann?.agsBool("archived") == true,
                        starred = existing.starred || ann?.agsBool("starred") == true,
                        runState = if (isRunning) "RUN_STATE_RUNNING" else existing.runState.ifBlank { statusStr },
                    )
                } else {
                    byId[cid] = AntigravitySessionSummary(
                        id = cid,
                        cwd = cwd,
                        title = title,
                        updatedAt = updated,
                        pinned = ann?.agsBool("pinned") == true,
                        archived = ann?.agsBool("archived") == true,
                        starred = ann?.agsBool("starred") == true,
                        runState = if (isRunning) "RUN_STATE_RUNNING" else statusStr,
                        projectId = ann?.agsStr("projectId"),
                    )
                }
            }
        }

        // 3. 补全只存在于 ConversationService 的会话（官方远程 / `agy` CLI 写入的 default-cli-project 会话）：
        //    全局轨迹接口不返回它们，cwd 缺失会被 UI 归进「默认目录」。按单条轨迹接口补 metadata.workspaces。
        val missingWorkspace = byId.values
            .filter { it.cwd.isBlank() && it.id !in trajectoryIds }
            .take(48)
        if (missingWorkspace.isNotEmpty()) {
            val fetched = missingWorkspace.chunked(4).flatMap { chunk ->
                chunk.map { item ->
                    async {
                        val cached = sessionWorkspaceCache[item.id]
                        val cwd = if (cached != null) {
                            cached
                        } else {
                            runCatching { fetchSessionWorkspaceCwd(item.id, home) }
                                .getOrNull()
                                ?.also { sessionWorkspaceCache[item.id] = it }
                                .orEmpty()
                        }
                        item.id to cwd
                    }
                }.awaitAll()
            }
            if (sessionWorkspaceCache.size > 512) {
                sessionWorkspaceCache.clear()
            }
            for ((id, cwd) in fetched) {
                if (cwd.isBlank()) continue
                val cur = byId[id] ?: continue
                if (cur.cwd.isBlank()) byId[id] = cur.copy(cwd = cwd)
            }
        }

        byId.values.sortedWith(
            compareByDescending<AntigravitySessionSummary> { it.updatedAt }.thenByDescending { it.id },
        )
    }

    private suspend fun fetchSessionWorkspaceCwd(cascadeId: String, home: String): String {
        val res = unaryCall(
            "exa.language_server_pb.LanguageServerService/GetCascadeTrajectory",
            buildGetTrajectoryRequest(cascadeId),
            10_000L,
        )
        return trajectoryMetadataCwd(res, home)
    }

    suspend fun getTrajectory(cascadeId: String): TrajectorySnapshot {
        val res = unaryCall(
            "exa.language_server_pb.LanguageServerService/GetCascadeTrajectory",
            buildGetTrajectoryRequest(cascadeId),
            25_000L,
        )
        val traj = res.agsObj("trajectory")
        val steps = traj?.agsArr("steps")?.agsObjects().orEmpty()
        return TrajectorySnapshot(
            cascadeId = traj?.agsStr("cascadeId")?.takeIf { it.isNotBlank() } ?: cascadeId,
            trajectoryId = traj?.agsStr("trajectoryId").orEmpty(),
            status = res.agsStr("status").orEmpty(),
            steps = steps,
            numTotalSteps = res.agsLong("numTotalSteps")?.toInt() ?: steps.size,
        )
    }

    /** 仅增量拉取 `stepOffset` 之后的步骤（旧版流降级回退时避免全量下载）。 */
    suspend fun getTrajectorySteps(cascadeId: String, stepOffset: Int): List<JsonObject> {
        val res = unaryCall(
            "exa.language_server_pb.LanguageServerService/GetCascadeTrajectorySteps",
            buildGetTrajectoryStepsRequest(cascadeId, stepOffset),
            15_000L,
        )
        return res.agsArr("steps")?.agsObjects().orEmpty()
    }

    suspend fun startCascade(cwd: String): String {
        val cleanCwd = resolveCwd(cwd)
        val body = buildStartCascadeRequest(cleanCwd)
        val res = unaryCall("exa.language_server_pb.LanguageServerService/StartCascade", body, 20_000L)
        return res.agsStr("cascadeId")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("StartCascade 未返回 cascadeId")
    }

    suspend fun sendUserMessage(
        cascadeId: String,
        text: String,
        attachments: List<RemoteAttachmentPayload> = emptyList(),
        modelId: String? = null,
        modeId: String? = null,
    ) {
        val composed = RemoteAttachmentHelper.composePromptText(text, attachments)
        val body = buildSendUserCascadeMessageRequest(
            cascadeId = cascadeId,
            composedText = composed,
            attachments = attachments,
            modelId = modelId,
            modeId = modeId,
        )
        unaryCall("exa.language_server_pb.LanguageServerService/SendUserCascadeMessage", body, 30_000L)
    }

    suspend fun cancelCascade(cascadeId: String) {
        unaryCall(
            "exa.language_server_pb.LanguageServerService/CancelCascadeInvocation",
            buildJsonObject { put("cascadeId", cascadeId) },
            15_000L,
        )
    }

    suspend fun deleteQueuedStep(cascadeId: String, stepIndex: Int) {
        unaryCall(
            "exa.language_server_pb.LanguageServerService/DeleteQueuedUserInputStep",
            buildJsonObject {
                put("cascadeId", cascadeId)
                put("stepIndex", stepIndex)
            },
            15_000L,
        )
    }

    suspend fun handleUserInteraction(
        approval: AntigravityApproval,
        allow: Boolean,
        allowAlways: Boolean = false,
    ) {
        val body = buildHandleUserInteractionRequest(
            approval = approval,
            allow = allow,
            allowAlways = allowAlways,
        )
        unaryCall(
            "exa.language_server_pb.LanguageServerService/HandleCascadeUserInteraction",
            body,
            20_000L,
        )
    }

    suspend fun updateConversation(
        conversationId: String,
        title: String? = null,
        pinned: Boolean? = null,
        archived: Boolean? = null,
        starred: Boolean? = null,
    ) {
        val ann = buildJsonObject {
            title?.let { put("title", it) }
            pinned?.let { put("pinned", it) }
            archived?.let { put("archived", it) }
            starred?.let { put("starred", it) }
        }
        unaryCall(
            "product.v1.ConversationService/UpdateConversation",
            buildJsonObject {
                put("conversationId", conversationId)
                put("annotations", ann)
            },
            15_000L,
        )
    }

    suspend fun forkConversation(sourceCascadeId: String, cwd: String?): String {
        val res = unaryCall(
            "exa.language_server_pb.LanguageServerService/ForkConversation",
            buildJsonObject {
                put("sourceCascadeId", sourceCascadeId)
                if (!cwd.isNullOrBlank()) {
                    val uri = if (cwd.startsWith("file://")) cwd else "file://$cwd"
                    put("sourceWorkspaceUris", buildJsonArray { add(JsonPrimitive(uri)) })
                }
            },
            25_000L,
        )
        return res.agsStr("newCascadeId")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("ForkConversation 未返回 newCascadeId")
    }

    suspend fun deleteConversation(conversationId: String) {
        runCatching {
            unaryCall(
                "product.v1.ConversationService/DeleteConversation",
                buildJsonObject { put("conversationId", conversationId) },
                15_000L,
            )
        }.onFailure {
            unaryCall(
                "exa.language_server_pb.LanguageServerService/DeleteCascadeTrajectory",
                buildJsonObject { put("cascadeId", conversationId) },
                15_000L,
            )
        }
    }

    /**
     * 读取模型目录与配额：
     * - `GetCascadeModelConfigData` 返回按思考档位拆分的 `clientModelConfigs` + `groupedModels`；
     * - `RetrieveUserQuotaSummary` 返回每个配额组的五小时 / 每周剩余额度；
     * - 两者合并后输出按基础模型分组的目录，思考档位由模型自身的 `thinkingLevels` 声明。
     */
    suspend fun fetchModelCatalog(): AntigravityModelCatalog {
        val config = runCatching {
            unaryCall(
                "exa.language_server_pb.LanguageServerService/GetCascadeModelConfigData",
                buildJsonObject {},
                15_000L,
            )
        }.getOrNull()
        val quota = runCatching { fetchQuotaSummary() }.getOrNull()
        val parsed = parseAntigravityModelCatalog(config, quota)
        if (parsed.models.isNotEmpty()) return parsed

        // 旧版 language_server 兼容回退
        val legacy = runCatching {
            unaryCall(
                "exa.language_server_pb.LanguageServerService/ListAvailableModels",
                buildJsonObject {},
                15_000L,
            )
        }.getOrNull()
        val legacyModels = parseLegacyAntigravityModels(legacy)
        if (legacyModels.isEmpty()) return AntigravityModelCatalog(emptyList(), quota, null)
        val grouped = applyAntigravityQuota(groupFlatAntigravityModels(legacyModels), quota)
        return AntigravityModelCatalog(
            models = grouped,
            quota = quota,
            defaultModelId = grouped.firstOrNull { it.isDefault }?.id,
        )
    }

    suspend fun fetchQuotaSummary(): AntigravityQuotaSummary? {
        val res = runCatching {
            unaryCall(
                "exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary",
                buildJsonObject {},
                12_000L,
            )
        }.getOrNull() ?: return null
        return parseAntigravityQuotaSummary(res).takeIf { it.groups.isNotEmpty() }
    }

    suspend fun listModels(): List<AntigravityModel> = fetchModelCatalog().models

    private fun parseLegacyAntigravityModels(res: JsonObject?): List<AntigravityModel> {
        val seen = LinkedHashMap<String, AntigravityModel>()
        res?.agsArr("models")?.agsObjects().orEmpty().forEach { m ->
            val id = m.agsStr("modelId")?.takeIf { it.isNotBlank() }
                ?: m.agsStr("model")?.takeIf { it.isNotBlank() }
                ?: return@forEach
            val name = m.agsStr("displayName")?.takeIf { it.isNotBlank() } ?: id
            seen.putIfAbsent(
                id,
                AntigravityModel(
                    id = id,
                    name = name,
                    description = m.agsStr("description").orEmpty(),
                    isDefault = m.agsBool("isDefault") == true,
                ),
            )
        }
        return seen.values.toList()
    }

    suspend fun listSkillsAndWorkflows(): List<AntigravitySkill> {
        val out = LinkedHashMap<String, AntigravitySkill>()
        val wfRes = runCatching {
            unaryCall("exa.language_server_pb.LanguageServerService/GetAllWorkflows", buildJsonObject {}, 12_000L)
        }.getOrNull()
        wfRes?.agsArr("workflows")?.agsObjects().orEmpty().forEach { w ->
            val name = w.agsStr("name")?.takeIf { it.isNotBlank() } ?: return@forEach
            out.putIfAbsent(name, AntigravitySkill(name = name, description = w.agsStr("description").orEmpty(), isWorkflow = true))
        }
        val skRes = runCatching {
            unaryCall("exa.language_server_pb.LanguageServerService/GetAllSkills", buildJsonObject {}, 12_000L)
        }.getOrNull()
        skRes?.agsArr("skills")?.agsObjects().orEmpty().forEach { s ->
            val name = s.agsStr("name")?.takeIf { it.isNotBlank() } ?: return@forEach
            out.putIfAbsent(name, AntigravitySkill(name = name, description = s.agsStr("description").orEmpty(), isWorkflow = false))
        }
        return out.values.toList()
    }

    suspend fun listArtifacts(cascadeId: String): List<AntigravityArtifact> {
        val res = runCatching {
            unaryCall(
                "exa.language_server_pb.LanguageServerService/ListAgentArtifacts",
                buildJsonObject {
                    put("agentId", cascadeId)
                    put("pageSize", 100)
                },
                12_000L,
            )
        }.getOrNull() ?: return emptyList()
        return res.agsArr("artifacts")?.agsObjects().orEmpty().mapNotNull { a ->
            val path = a.agsStr("path")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AntigravityArtifact(
                name = a.agsStr("name")?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/'),
                path = path,
                sizeBytes = a.agsLong("sizeBytes") ?: 0L,
                topicTitle = a.agsStr("topicTitle").orEmpty(),
            )
        }
    }

    // ---------------------------------------------------------------------
    // 公共 SSH 目录 / 文件 / 附件 / PTY 终端
    // ---------------------------------------------------------------------

    fun isAlive(): Boolean {
        if (closed || discovery == null) return false
        val gw = gatewayProvider
        if (gw != null) return gw.current?.e2eSession?.isActive() == true
        return forwarder != null && ssh?.isAlive() == true
    }

    fun currentTransportMode(): AntigravityTransportMode =
        discovery?.transportMode ?: AntigravityTransportMode.PERSISTENT_LS

    fun remoteHome(): String = discovery?.remoteHome.orEmpty()

    fun resolveCwd(raw: String): String {
        val home = remoteHome()
        val normalized = normalizeAntigravityCwd(raw, home)
        return normalized.ifBlank { normalizeAntigravityCwd(home) }
    }

    fun remoteCwd(): String = resolveCwd(entry.antigravityCwd)

    suspend fun listHostDirectories(path: String?): LiveSession.HostDirectoryListing {
        gatewayProvider?.let { return it.listHostDirectories(path) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.listDirectories(session, path)
    }

    suspend fun createHostDirectory(parentPath: String, name: String): String {
        gatewayProvider?.let { return it.createHostDirectory(parentPath, name) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteDirectoryBrowser.createDirectory(session, parentPath, name)
    }

    suspend fun listRemoteFiles(path: String?): RemoteFileListing {
        gatewayProvider?.let { return it.listRemoteFiles(path) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteFileOps.listFiles(session, path)
    }

    suspend fun readRemoteFileBytes(path: String): ByteArray {
        gatewayProvider?.let { return it.readRemoteFileBytes(path) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteFileOps.readFileBytes(session, path)
    }

    suspend fun openPtyShell(cols: Int = 80, rows: Int = 24, cwd: String? = null): SshSession.PtyShell {
        gatewayProvider?.let { return it.openPtyShell(cols, rows, cwd) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return session.openPtyShell(cols, rows, cwd)
    }

    suspend fun uploadAttachment(fileName: String, bytes: ByteArray): String {
        gatewayProvider?.let { return it.uploadAttachment(".quay-antigravity/attachments", fileName, bytes) }
        val session = ssh ?: throw IllegalStateException("SSH 尚未连接")
        return RemoteAttachmentHelper.uploadToRemote(
            session = session,
            subdir = ".quay-antigravity/attachments",
            fileName = fileName,
            bytes = bytes,
        )
    }

    private fun parseIsoTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
    }

    fun close() {
        if (closed) return
        closed = true
        discovery = null
        val call = activeStreamCall
        activeStreamCall = null
        val gwWs = activeGatewayStreamWs
        activeGatewayStreamWs = null
        val gw = gatewayProvider
        gatewayProvider = null
        val hc = httpClient
        httpClient = null
        val sc = streamClient
        streamClient = null
        val fwd = forwarder
        forwarder = null
        val session = ssh
        ssh = null
        runCatching { scope.cancel() }
        Thread({
            runCatching { call?.cancel() }
            runCatching { gwWs?.close(1000, "client-close") }
            runCatching { gw?.close() }
            runCatching { hc?.connectionPool?.evictAll() }
            runCatching { sc?.connectionPool?.evictAll() }
            runCatching { hc?.dispatcher?.executorService?.shutdown() }
            runCatching { sc?.dispatcher?.executorService?.shutdown() }
            runCatching { fwd?.close() }
            runCatching { session?.disconnect() }
        }, "agy-connect-close").apply {
            isDaemon = true
            start()
        }
    }
}
