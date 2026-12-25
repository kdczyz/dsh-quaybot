package com.dsh.remote.antigravity

import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayRegistry
import com.dsh.remote.gateway.resolvedAntigravityAppDataDir
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class AntigravityConnectProtocolTest {

    @Test
    fun `discoveryFileNameFor matches official sha256 prefix format`() {
        val name = AntigravityConnectClient.discoveryFileNameFor("agy-hub-ssh")
        assertTrue(name.startsWith("ls_"))
        assertTrue(name.endsWith(".json"))
        assertEquals("ls_".length + 16 + ".json".length, name.length)
        // 确定性哈希
        assertEquals(name, AntigravityConnectClient.discoveryFileNameFor("agy-hub-ssh"))
    }

    @Test
    fun `ConnectEnvelopeCodec decodes plain gzip and end-stream frames`() {
        val f1 = ConnectEnvelopeCodec.encodeFrame("""{"version":"1"}""", flags = 0)

        val gzBytes = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write("""{"diff":{"ok":true}}""".toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val f2 = ByteArray(5 + gzBytes.size).apply {
            this[0] = ConnectEnvelopeCodec.FLAG_COMPRESSED.toByte()
            this[1] = ((gzBytes.size ushr 24) and 0xFF).toByte()
            this[2] = ((gzBytes.size ushr 16) and 0xFF).toByte()
            this[3] = ((gzBytes.size ushr 8) and 0xFF).toByte()
            this[4] = (gzBytes.size and 0xFF).toByte()
            System.arraycopy(gzBytes, 0, this, 5, gzBytes.size)
        }
        val f3 = ConnectEnvelopeCodec.encodeFrame("""{}""", flags = ConnectEnvelopeCodec.FLAG_END_STREAM)

        val input = ByteArrayInputStream(f1 + f2 + f3)
        val r1 = ConnectEnvelopeCodec.readFrame(input)
        assertNotNull(r1)
        assertFalse(r1!!.isEndStream)
        assertEquals("1", r1.json.agsStr("version"))

        val r2 = ConnectEnvelopeCodec.readFrame(input)
        assertNotNull(r2)
        assertFalse(r2!!.isEndStream)
        assertEquals(true, r2.json.agsObj("diff")?.agsBool("ok"))

        val r3 = ConnectEnvelopeCodec.readFrame(input)
        assertNotNull(r3)
        assertTrue(r3!!.isEndStream)
        assertNull(ConnectEnvelopeCodec.readFrame(input))
    }

    @Test
    fun `parseCascadeTrajectorySteps maps user thinking reply command approval and queued steps`() {
        val steps = listOf(
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_DONE")
                put("userInput", buildJsonObject {
                    put("items", buildJsonArray { add(buildJsonObject { put("text", "重构 SSH 远程连接") }) })
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_DONE")
                put("plannerResponse", buildJsonObject {
                    put("thinking", "先分析官方桌面端协议")
                    put("response", "已完成方案梳理")
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_WAITING")
                put("runCommand", buildJsonObject {
                    put("commandLine", "git status")
                    put("stdout", "")
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_PENDING")
                put("userInput", buildJsonObject {
                    put("isQueuedMessage", true)
                    put("items", buildJsonArray { add(buildJsonObject { put("text", "顺便跑一下单测") }) })
                })
            },
        )
        val snap = AntigravityConnectClient.TrajectorySnapshot(
            cascadeId = "cas-1",
            trajectoryId = "traj-1",
            status = "CASCADE_RUN_STATUS_RUNNING",
            steps = steps,
            numTotalSteps = steps.size,
        )
        val parsed = parseCascadeTrajectorySteps(snap)
        assertEquals(4, parsed.messages.size) // user + thinking + assistant + runCommand
        assertEquals(AntigravityRole.USER, parsed.messages[0].role)
        assertEquals("重构 SSH 远程连接", parsed.messages[0].text)
        assertEquals(AntigravityRole.REASONING, parsed.messages[1].role)
        assertEquals(AntigravityRole.ASSISTANT, parsed.messages[2].role)
        assertEquals(AntigravityRole.TOOL, parsed.messages[3].role)
        assertEquals("git status", parsed.messages[3].detail)

        assertEquals(1, parsed.approvals.size)
        assertEquals("run_command", parsed.approvals[0].interactionKind)
        assertEquals(2, parsed.approvals[0].stepIndex)
        assertEquals("git status", parsed.approvals[0].proposedCommand)

        assertEquals(1, parsed.queuedItems.size)
        assertEquals("顺便跑一下单测", parsed.queuedItems[0].text)
    }

    @Test
    fun `GatewayRegistry auto-migrates legacy Antigravity hosts to desktop mode once`() {
        val legacyJson = """
            {
              "entries": [
                {
                  "id": "agy-old",
                  "kind": "antigravity",
                  "name": "My Mac",
                  "sshHost": "me@mac.local",
                  "antigravityUseDesktopData": false
                }
              ]
            }
        """.trimIndent()
        val migrated = GatewayRegistry.decode(legacyJson)
        val entry = migrated.find("agy-old")!!
        assertEquals(ConnectionKind.ANTIGRAVITY, entry.kind)
        assertTrue(entry.antigravityUseDesktopData)
        assertTrue(entry.antigravityDesktopMigrated)
        assertEquals("antigravity", entry.resolvedAntigravityAppDataDir())

        // 用户后续显式改回 CLI 目录后，不应被再次覆盖
        val userChoseCli = GatewayRegistry(
            listOf(
                entry.copy(
                    antigravityUseDesktopData = false,
                    antigravityAppDataDir = "antigravity-cli",
                    antigravityDesktopMigrated = true,
                ),
            ),
        ).encode()
        val reloaded = GatewayRegistry.decode(userChoseCli)
        val entry2 = reloaded.find("agy-old")!!
        assertFalse(entry2.antigravityUseDesktopData)
        assertEquals("antigravity-cli", entry2.resolvedAntigravityAppDataDir())
    }

    @Test
    fun `buildStartCascadeRequest includes interactive source and workspaceUris`() {
        val withPath = AntigravityConnectClient.buildStartCascadeRequest("/home/ubuntu/Desktop/Quay")
        assertEquals("CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE", withPath.agsStr("source"))
        val uris = withPath.agsArr("workspaceUris")
        assertNotNull(uris)
        assertEquals(1, uris!!.size)
        assertEquals("file:///home/ubuntu/Desktop/Quay", uris[0].jsonPrimitive.content)

        val withUri = AntigravityConnectClient.buildStartCascadeRequest("file:///workspace/app")
        assertEquals("file:///workspace/app", withUri.agsArr("workspaceUris")!![0].jsonPrimitive.content)

        val emptyCwd = AntigravityConnectClient.buildStartCascadeRequest("")
        assertEquals("CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE", emptyCwd.agsStr("source"))
        assertNull(emptyCwd.agsArr("workspaceUris"))
    }

    @Test
    fun `buildSendUserCascadeMessageRequest maps enum and string models properly`() {
        val enumReq = AntigravityConnectClient.buildSendUserCascadeMessageRequest(
            cascadeId = "cas-1",
            composedText = "hello",
            modelId = "MODEL_PLACEHOLDER_M1",
            modeId = "plan",
            clientMessageId = "msg-1",
        )
        val planner1 = enumReq.agsObj("cascadeConfig")?.agsObj("plannerConfig")
        assertNotNull(planner1)
        assertEquals("MODEL_PLACEHOLDER_M1", planner1!!.agsObj("requestedModel")?.agsStr("model"))
        assertNull(planner1.agsStr("modelName"))
        assertEquals(false, planner1.agsObj("conversational")?.agsBool("agenticMode"))
        assertEquals("CONVERSATIONAL_PLANNER_MODE_READ_ONLY", planner1.agsObj("conversational")?.agsStr("plannerMode"))

        val aliasReq = AntigravityConnectClient.buildSendUserCascadeMessageRequest(
            cascadeId = "cas-1",
            composedText = "hello",
            modelId = "MODEL_ALIAS_PRO",
            modeId = "default",
            clientMessageId = "msg-2",
        )
        val planner2 = aliasReq.agsObj("cascadeConfig")?.agsObj("plannerConfig")!!
        assertEquals("MODEL_ALIAS_PRO", planner2.agsObj("requestedModel")?.agsStr("alias"))
        assertEquals(true, planner2.agsObj("conversational")?.agsBool("agenticMode"))
        assertEquals("CONVERSATIONAL_PLANNER_MODE_DEFAULT", planner2.agsObj("conversational")?.agsStr("plannerMode"))

        val strReq = AntigravityConnectClient.buildSendUserCascadeMessageRequest(
            cascadeId = "cas-1",
            composedText = "hello",
            modelId = "gemini-2.5-pro",
            modeId = null,
            clientMessageId = "msg-3",
        )
        val planner3 = strReq.agsObj("cascadeConfig")?.agsObj("plannerConfig")!!
        assertEquals("gemini-2.5-pro", planner3.agsStr("modelName"))
        assertNull(planner3.agsObj("requestedModel"))
    }

    @Test
    fun `buildHandleUserInteractionRequest matches cortex proto fields`() {
        val generic = AntigravityApproval(
            requestId = JsonPrimitive("r1"),
            sessionId = "cas-1",
            toolCallId = "t1",
            title = "Confirm",
            detail = "Proceed?",
            options = emptyList(),
            trajectoryId = "traj-1",
            stepIndex = 3,
            interactionKind = "approval",
        )
        val req = AntigravityConnectClient.buildHandleUserInteractionRequest(generic, allow = true)
        assertEquals("cas-1", req.agsStr("cascadeId"))
        val inter = req.agsObj("interaction")!!
        assertEquals("traj-1", inter.agsStr("trajectoryId"))
        assertEquals(3L, inter.agsLong("stepIndex"))
        assertEquals(true, inter.agsObj("approvalInteraction")?.agsBool("confirm"))
        assertNull(inter.agsObj("approvalInteraction")?.agsBool("approved"))

        val filePerm = generic.copy(interactionKind = "file_permission")
        val fpReq = AntigravityConnectClient.buildHandleUserInteractionRequest(filePerm, allow = true, allowAlways = true)
        assertEquals("PERMISSION_SCOPE_CONVERSATION", fpReq.agsObj("interaction")?.agsObj("filePermission")?.agsStr("scope"))
    }

    @Test
    fun `stream and trajectory requests enforce PROD_UI verbosity`() {
        val streamReq = AntigravityConnectClient.buildStreamAgentStateUpdatesRequest("cas-9", "quay-test")
        assertEquals("cas-9", streamReq.agsStr("conversationId"))
        assertEquals("quay-test", streamReq.agsStr("subscriberId"))
        assertEquals("CLIENT_TRAJECTORY_VERBOSITY_PROD_UI", streamReq.agsStr("trajectoryVerbosity"))

        val trajReq = AntigravityConnectClient.buildGetTrajectoryRequest("cas-9")
        assertEquals("CLIENT_TRAJECTORY_VERBOSITY_PROD_UI", trajReq.agsStr("verbosity"))
        assertEquals("CLIENT_TRAJECTORY_VERBOSITY_PROD_UI", trajReq.agsStr("trajectoryVerbosity"))

        val stepsReq = AntigravityConnectClient.buildGetTrajectoryStepsRequest("cas-9", 12)
        assertEquals(12L, stepsReq.agsLong("stepOffset"))
        assertEquals("CLIENT_TRAJECTORY_VERBOSITY_PROD_UI", stepsReq.agsStr("trajectoryVerbosity"))
    }

    @Test
    fun `AntigravityTrajectoryBuffer applies sparse incremental patches and truncations`() {
        val buf = AntigravityTrajectoryBuffer("cas-1")
        // 1. 首帧全量（2 个步骤）
        val frame1 = buildJsonObject {
            put("update", buildJsonObject {
                put("trajectoryId", "traj-1")
                put("status", "CASCADE_RUN_STATUS_RUNNING")
                put("mainTrajectoryUpdate", buildJsonObject {
                    put("stepsUpdate", buildJsonObject {
                        put("indices", buildJsonArray { add(JsonPrimitive(0)); add(JsonPrimitive(1)) })
                        put("steps", buildJsonArray {
                            add(buildJsonObject {
                                put("status", "CORTEX_STEP_STATUS_DONE")
                                put("userInput", buildJsonObject {
                                    put("items", buildJsonArray { add(buildJsonObject { put("text", "hi") }) })
                                })
                            })
                            add(buildJsonObject {
                                put("status", "CORTEX_STEP_STATUS_RUNNING")
                                put("plannerResponse", buildJsonObject { put("response", "Hel") })
                            })
                        })
                        put("totalLength", 2)
                    })
                })
            })
        }
        assertTrue(buf.applyAgentStateUpdate(frame1))
        assertEquals(2, buf.toSnapshot().steps.size)
        assertEquals("CASCADE_RUN_STATUS_RUNNING", buf.toSnapshot().status)

        // 2. 增量补丁（仅更新 index=1 的流式回复，不重传 index=0）
        val frame2 = buildJsonObject {
            put("update", buildJsonObject {
                put("status", "CASCADE_RUN_STATUS_IDLE")
                put("fullyIdle", true)
                put("mainTrajectoryUpdate", buildJsonObject {
                    put("stepsUpdate", buildJsonObject {
                        put("indices", buildJsonArray { add(JsonPrimitive(1)) })
                        put("steps", buildJsonArray {
                            add(buildJsonObject {
                                put("status", "CORTEX_STEP_STATUS_DONE")
                                put("plannerResponse", buildJsonObject { put("response", "Hello world!") })
                            })
                        })
                        put("totalLength", 2)
                    })
                })
            })
        }
        assertTrue(buf.applyAgentStateUpdate(frame2))
        val snap2 = buf.toSnapshot()
        assertEquals("CASCADE_RUN_STATUS_IDLE", snap2.status)
        assertEquals(2, snap2.steps.size)
        assertEquals("Hello world!", snap2.steps[1].agsObj("plannerResponse")?.agsStr("response"))

        // 3. seed(overwriteExisting = false) 不覆盖已有更新流数据
        val stale = AntigravityConnectClient.TrajectorySnapshot("cas-1", "traj-1", "CASCADE_RUN_STATUS_RUNNING", emptyList(), 0)
        assertFalse(buf.seed(stale, overwriteExisting = false))
        assertEquals(2, buf.toSnapshot().steps.size)

        // 4. 步骤回退（totalLength 缩短）
        val frame3 = buildJsonObject {
            put("update", buildJsonObject {
                put("mainTrajectoryUpdate", buildJsonObject {
                    put("stepsUpdate", buildJsonObject {
                        put("totalLength", 1)
                    })
                })
            })
        }
        assertTrue(buf.applyAgentStateUpdate(frame3))
        assertEquals(1, buf.toSnapshot().steps.size)
    }

    @Test
    fun `AntigravityTrajectoryBuffer backfills sparse holes without overwriting newer stream steps and preserves stepIndices`() {
        val buf = AntigravityTrajectoryBuffer("cas-sparse")
        // 首帧仅收到稀疏增量 index=2（前段 0、1 为空洞）
        val sparseFrame = buildJsonObject {
            put("update", buildJsonObject {
                put("status", "CASCADE_RUN_STATUS_RUNNING")
                put("mainTrajectoryUpdate", buildJsonObject {
                    put("stepsUpdate", buildJsonObject {
                        put("indices", buildJsonArray { add(JsonPrimitive(2)) })
                        put("steps", buildJsonArray {
                            add(buildJsonObject {
                                put("status", "CORTEX_STEP_STATUS_RUNNING")
                                put("plannerResponse", buildJsonObject { put("response", "最新流式内容") })
                            })
                        })
                        put("totalLength", 3)
                    })
                })
            })
        }
        assertTrue(buf.applyAgentStateUpdate(sparseFrame))
        assertTrue(buf.hasGaps())
        assertEquals(2, buf.firstRunningStepIndex())
        val partialSnap = buf.toSnapshot()
        assertEquals(listOf(2), partialSnap.stepIndices)
        assertEquals(2, parseCascadeTrajectorySteps(partialSnap).messages.single().stepIndex)

        // 随后 GetCascadeTrajectory 补底：应填满 0、1 空洞，且保留 index=2 的较新流式内容
        val fullSnap = AntigravityConnectClient.TrajectorySnapshot(
            cascadeId = "cas-sparse",
            trajectoryId = "traj-sparse",
            status = "CASCADE_RUN_STATUS_RUNNING",
            steps = listOf(
                buildJsonObject {
                    put("status", "CORTEX_STEP_STATUS_DONE")
                    put("userInput", buildJsonObject {
                        put("items", buildJsonArray { add(buildJsonObject { put("text", "你好") }) })
                    })
                },
                buildJsonObject {
                    put("status", "CORTEX_STEP_STATUS_DONE")
                    put("viewFile", buildJsonObject { put("absolutePathUri", "file:///tmp/a.kt") })
                },
                buildJsonObject {
                    put("status", "CORTEX_STEP_STATUS_RUNNING")
                    put("plannerResponse", buildJsonObject { put("response", "较旧快照内容") })
                },
            ),
            numTotalSteps = 3,
        )
        assertTrue(buf.seed(fullSnap, overwriteExisting = false))
        assertFalse(buf.hasGaps())
        val merged = buf.toSnapshot()
        assertEquals(3, merged.steps.size)
        assertEquals(listOf(0, 1, 2), merged.stepIndices)
        assertEquals("最新流式内容", merged.steps[2].agsObj("plannerResponse")?.agsStr("response"))

        // 仅推送 fullyIdle=true 且不带 status 字段时，必须清除先前的 RUNNING 状态
        val idleOnlyFrame = buildJsonObject {
            put("update", buildJsonObject {
                put("mainTrajectoryUpdate", buildJsonObject {
                    put("fullyIdle", true)
                })
            })
        }
        assertTrue(buf.applyAgentStateUpdate(idleOnlyFrame))
        assertEquals("CASCADE_RUN_STATUS_IDLE", buf.toSnapshot().status)
    }

    @Test
    fun `parseCascadeTrajectorySteps maps modern tool steps taskBoundary and generic fallback`() {
        val steps = listOf(
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_RUNNING")
                put("taskBoundary", buildJsonObject {
                    put("taskName", "校验 Hermes 契约并重新打包 Release APK")
                    put("taskStatus", "正在打包")
                    put("steps", buildJsonArray {
                        add(buildJsonObject { put("title", "校验契约"); put("status", "done") })
                        add(buildJsonObject { put("title", "重新打包"); put("status", "in_progress") })
                    })
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_DONE")
                put("replaceFileContent", buildJsonObject {
                    put("targetFile", "/tmp/HermesClient.kt")
                    put("instruction", "修复发送帧")
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_DONE")
                put("commandStatus", buildJsonObject {
                    put("commandId", "cmd-1")
                    put("status", "DONE")
                    put("output", "BUILD SUCCESSFUL")
                })
            },
            buildJsonObject {
                put("status", "CORTEX_STEP_STATUS_DONE")
                put("type", "CORTEX_STEP_TYPE_CUSTOM_ANALYZER")
                put("customAnalyzer", buildJsonObject {
                    put("description", "分析协议差异")
                })
            },
        )
        val parsed = parseCascadeTrajectorySteps(
            AntigravityConnectClient.TrajectorySnapshot(
                cascadeId = "cas-modern",
                trajectoryId = "traj-modern",
                status = "CASCADE_RUN_STATUS_RUNNING",
                steps = steps,
                numTotalSteps = steps.size,
                stepIndices = listOf(10, 11, 12, 13),
            ),
        )
        assertEquals(4, parsed.messages.size)
        assertEquals("update_goal", parsed.messages[0].toolName)
        assertEquals(10, parsed.messages[0].stepIndex)
        assertEquals("edit", parsed.messages[1].toolName)
        assertEquals("/tmp/HermesClient.kt", parsed.messages[1].detail)
        assertEquals("exec_command", parsed.messages[2].toolName)
        assertEquals("BUILD SUCCESSFUL", parsed.messages[2].text)
        assertEquals("customAnalyzer", parsed.messages[3].toolName)
        assertEquals("分析协议差异", parsed.messages[3].detail)
        assertEquals(2, parsed.todos.size)
        assertEquals("completed", parsed.todos[0].status)
        assertEquals("in_progress", parsed.todos[1].status)
    }
}
