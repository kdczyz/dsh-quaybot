package com.dsh.remote.gateway

import com.dsh.remote.antigravity.AntigravityTransportMode
import com.dsh.remote.codex.CodexTransportMode
import com.dsh.remote.ssh.SshSession
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
}
