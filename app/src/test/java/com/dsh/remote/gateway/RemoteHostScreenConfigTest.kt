package com.dsh.remote.gateway

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteHostScreenConfigTest {

    private fun entry(
        kind: ConnectionKind,
        remoteTransport: String = REMOTE_TRANSPORT_SSH,
        hermesScreenHostId: String = "",
    ) = GatewayEntry(
        id = "entry-1",
        kind = kind,
        name = "test",
        remoteTransport = remoteTransport,
        hermesScreenHostId = hermesScreenHostId,
    )

    @Test
    fun `dsh connections always expose remote screen backend`() {
        assertTrue(entry(ConnectionKind.GATEWAY).hasRemoteScreenHost())
        assertTrue(entry(ConnectionKind.SSH).hasRemoteScreenHost())
        assertTrue(entry(ConnectionKind.LOCAL).hasRemoteScreenHost())
    }

    @Test
    fun `codex and antigravity only expose remote screen in quayremote gateway mode`() {
        assertFalse(entry(ConnectionKind.CODEX).hasRemoteScreenHost())
        assertFalse(entry(ConnectionKind.ANTIGRAVITY).hasRemoteScreenHost())
        assertTrue(
            entry(ConnectionKind.CODEX, remoteTransport = REMOTE_TRANSPORT_GATEWAY)
                .hasRemoteScreenHost(),
        )
        assertTrue(
            entry(ConnectionKind.ANTIGRAVITY, remoteTransport = REMOTE_TRANSPORT_GATEWAY)
                .hasRemoteScreenHost(),
        )
    }

    @Test
    fun `hermes remote screen requires explicit acdRemote screen host binding`() {
        assertFalse(entry(ConnectionKind.HERMES).hasRemoteScreenHost())
        assertFalse(entry(ConnectionKind.HERMES, hermesScreenHostId = "   ").hasRemoteScreenHost())
        assertTrue(entry(ConnectionKind.HERMES, hermesScreenHostId = "host-abc").hasRemoteScreenHost())
    }

    @Test
    fun `hermes screen host binding round trips through registry json`() {
        val original = entry(ConnectionKind.HERMES, hermesScreenHostId = "host-abcd")
        val encoded = Json.encodeToString(original)
        val decoded = Json.decodeFromString<GatewayEntry>(encoded)
        assertEquals("host-abcd", decoded.hermesScreenHostId)
        assertTrue(decoded.hasRemoteScreenHost())
    }

    @Test
    fun `hermes relay mode exposes remote screen host without separate binding`() {
        val byMode = entry(ConnectionKind.HERMES).copy(hermesMode = "relay")
        assertTrue(byMode.isHermesRelayTransport())
        assertTrue(byMode.hasRemoteScreenHost())

        val byTransport = entry(ConnectionKind.HERMES, remoteTransport = REMOTE_TRANSPORT_GATEWAY)
        assertTrue(byTransport.isHermesRelayTransport())
        assertTrue(byTransport.hasRemoteScreenHost())

        val direct = entry(ConnectionKind.HERMES).copy(hermesMode = "gateway", hermesGatewayUrl = "http://127.0.0.1:9120")
        assertFalse(direct.isHermesRelayTransport())
        assertFalse(direct.hasRemoteScreenHost())

        val ssh = entry(ConnectionKind.HERMES).copy(hermesMode = "ssh", sshHost = "u@host")
        assertFalse(ssh.isHermesRelayTransport())
        assertFalse(ssh.hasRemoteScreenHost())
    }

    @Test
    fun `host screen state parses holder stream and nested state object`() {
        val root = Json.parseToJsonElement(
            """
            {
              "enabled": true,
              "available": true,
              "running": true,
              "platform": "darwin",
              "viewers": 1,
              "holder": {"clientId": "android_1", "label": "Pixel"},
              "stream": {
                "activeCodec": "h264_hw",
                "hw": true,
                "width": 2560,
                "height": 1440,
                "fps": 60
              }
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = parseHostScreenInfoJson(root)
        assertTrue(parsed.enabled)
        assertTrue(parsed.available)
        assertTrue(parsed.running)
        assertEquals("darwin", parsed.platform)
        assertEquals(1, parsed.viewers)
        assertEquals("android_1", parsed.holderClientId)
        assertEquals("Pixel", parsed.holderLabel)
        assertEquals("h264_hw", parsed.activeCodec)
        assertTrue(parsed.hw)
        assertEquals(2560, parsed.width)
        assertEquals(1440, parsed.height)
        assertEquals(60, parsed.fps)
    }
}
