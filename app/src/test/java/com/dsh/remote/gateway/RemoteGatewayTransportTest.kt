package com.dsh.remote.gateway

import com.dsh.remote.antigravity.AntigravityTransportMode
import com.dsh.remote.codex.CodexTransportMode
import com.dsh.remote.hermes.HermesClient
import com.dsh.remote.ssh.SshSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class RemoteGatewayTransportTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun gatewayEntry_defaultsToSshAndPersistsGatewayTransport() {
        val legacyJson = """{"id":"old-1","kind":"codex","name":"Legacy","sshHost":"u@1.2.3.4"}"""
        val decoded = json.decodeFromString<GatewayEntry>(legacyJson)
        assertEquals(REMOTE_TRANSPORT_SSH, decoded.remoteTransport)
        assertFalse(decoded.isGatewayRemoteTransport())

        val gwEntry = decoded.copy(
            remoteTransport = REMOTE_TRANSPORT_GATEWAY,
            accountHostId = "alice/remote1",
            url = "https://quaybot.cc.cd/alice/remote1",
        )
        val roundTrip = json.decodeFromString<GatewayEntry>(json.encodeToString(gwEntry))
        assertTrue(roundTrip.isGatewayRemoteTransport())
        assertEquals("alice/remote1", roundTrip.accountHostId)
        assertEquals("https://quaybot.cc.cd/alice/remote1", roundTrip.url)
    }

    @Test
    fun crossPlatformCrumbs_handlesWindowsDrivesAndPosixPaths() {
        val winCrumbs = RemoteGatewaySessionProvider.buildCrossPlatformCrumbs("C:\\Users\\alice\\repo")
        assertEquals(listOf("磁盘", "C:\\", "Users", "alice", "repo"), winCrumbs.map { it.name })
        assertEquals("/", winCrumbs[0].path)
        assertEquals("C:\\", winCrumbs[1].path)
        assertEquals("C:\\Users\\alice\\repo", winCrumbs.last().path)

        val driveRoot = RemoteGatewaySessionProvider.buildCrossPlatformCrumbs("__drives__")
        assertEquals(1, driveRoot.size)
        assertEquals("/", driveRoot.first().path)

        val posixCrumbs = RemoteGatewaySessionProvider.buildCrossPlatformCrumbs("/home/ubuntu/Desktop/Quay")
        assertEquals(listOf("/", "home", "ubuntu", "Desktop", "Quay"), posixCrumbs.map { it.name })
        assertEquals("/home/ubuntu/Desktop/Quay", posixCrumbs.last().path)
    }

    @Test
    fun transportModeLabels_reflectLanAndRelayRoutes() {
        assertEquals("网关 · 局域网直连", AntigravityTransportMode.GATEWAY_LAN.label)
        assertEquals("网关 · 中继 E2EE", AntigravityTransportMode.GATEWAY_RELAY.label)
        assertEquals("网关 · 局域网直连", CodexTransportMode.GATEWAY_LAN.label)
        assertEquals("网关 · 中继 E2EE", CodexTransportMode.GATEWAY_RELAY.label)
    }

    @Test
    fun customPtyShell_delegatesResizeConnectedAndClose() {
        var resized: Pair<Int, Int>? = null
        var closed = false
        val shell = SshSession.PtyShell.custom(
            input = ByteArrayInputStream("ok".toByteArray()),
            output = ByteArrayOutputStream(),
            onResize = { c, r -> resized = c to r },
            isConnected = { !closed },
            onClose = { closed = true },
        )
        assertTrue(shell.isConnected)
        shell.resize(120, 40)
        assertEquals(120 to 40, resized)
        shell.close()
        assertFalse(shell.isConnected)
    }

    @Test
    fun hermesCapabilities_andRelayTokenHolder_workAsExpected() {
        val capJson = Json.parseToJsonElement(
            """
            {
              "protocolVersion": 1,
              "platform": "darwin",
              "hermes": {
                "available": true,
                "running": true,
                "transportMode": "CONTROL_SOCKET",
                "codeVersion": "1.1.1",
                "authMode": "basic",
                "authConfigured": true,
                "username": "admin"
              }
            }
            """.trimIndent(),
        ).jsonObject
        val caps = RemoteGatewaySessionProvider.parseAgentGatewayCapabilities(capJson)
        assertTrue(caps.hermesAvailable)
        assertTrue(caps.hermesRunning)
        assertEquals("CONTROL_SOCKET", caps.hermesTransportMode)
        assertEquals("1.1.1", caps.hermesCodeVersion)
        assertEquals("basic", caps.hermesAuthMode)
        assertTrue(caps.hermesAuthConfigured)
        assertEquals("admin", caps.hermesUsername)

        val holder = HermesClient.RelayTokenHolder()
        holder.store("h1|admin|pw1", "at-1", "rt-1")
        assertEquals("at-1", holder.getAccessToken("h1|admin|pw1"))
        assertEquals("rt-1", holder.getRefreshToken("h1|admin|pw1"))
        assertEquals("", holder.getAccessToken("h1|admin|pw2"))
        assertEquals("", holder.getRefreshToken("h1|admin|pw2"))
        holder.clear()
        assertEquals("", holder.getAccessToken("h1|admin|pw1"))
    }

    @Test
    fun hermesRelayEntry_roundTripsThroughRegistryJson() {
        val original = GatewayEntry(
            id = "hm-relay-1",
            kind = ConnectionKind.HERMES,
            name = "Mac Hermes",
            hermesMode = "relay",
            remoteTransport = REMOTE_TRANSPORT_GATEWAY,
            accountHostId = "h4b33eaa/remote10",
            url = "https://quaybot.cc.cd/h4b33eaa/remote10",
            hermesUsername = "admin",
            hermesPassword = "secret",
            hermesScreenHostId = "h4b33eaa/remote10",
        )
        val decoded = json.decodeFromString<GatewayEntry>(json.encodeToString(original))
        assertTrue(decoded.isHermesRelayTransport())
        assertTrue(decoded.hasRemoteScreenHost())
        assertEquals("h4b33eaa/remote10", decoded.accountHostId)
        assertEquals("admin", decoded.hermesUsername)
        assertEquals("secret", decoded.hermesPassword)
    }

    @Test
    fun hermesPromptSubmitParams_includesInputIdAndOmitsProfile() {
        val params = HermesClient.buildPromptSubmitParams(
            sessionId = "local-sess-1",
            text = "你好",
            attachments = listOf("/tmp/a.png" to "image/png"),
            inputId = "req-123",
        )
        assertEquals("local-sess-1", params["session_id"]?.toString()?.trim('"'))
        assertEquals("你好", params["text"]?.toString()?.trim('"'))
        assertEquals("req-123", params["input_id"]?.toString()?.trim('"'))
        assertFalse(params.containsKey("profile"))
        assertTrue(params.containsKey("attachments"))
    }
}
