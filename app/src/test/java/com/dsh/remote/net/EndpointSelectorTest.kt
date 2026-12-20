package com.dsh.remote.net

import com.dsh.remote.quayremote.QuayRemoteModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointSelectorTest {

    @Test
    fun `parses lanEndpoints and e2e fingerprint from hosts response`() {
        val raw = """
            {
              "ok": true,
              "email": "a@b.com",
              "hosts": [
                {
                  "hostId": "alice/remote1",
                  "online": true,
                  "e2eKid": "k1",
                  "e2eFingerprint": "sha256:abc",
                  "lanEndpoints": [
                    { "ip": "192.168.1.20", "port": 44692, "proto": "http", "cidr": "192.168.1.0/24" },
                    { "ip": "192.168.1.21", "port": 99999, "proto": "http" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val res = QuayRemoteModels.parseHostsResponse(raw)
        assertTrue(res.ok)
        assertEquals(1, res.hosts.size)
        val h = res.hosts.first()
        assertEquals("k1", h.e2eKid)
        assertEquals("sha256:abc", h.e2eFingerprint)
        assertEquals(1, h.lanEndpoints.size)
        assertEquals("http://192.168.1.20:44692", h.lanEndpoints.first().baseUrl())
    }

    @Test
    fun `rankCandidates prioritizes same subnet ipv4 and drops public ips`() {
        val eps = listOf(
            QuayRemoteModels.LanEndpoint("8.8.8.8", 44692, "http", 4),
            QuayRemoteModels.LanEndpoint("fd00::10", 44692, "http", 6),
            QuayRemoteModels.LanEndpoint("10.0.5.9", 44692, "http", 4),
            QuayRemoteModels.LanEndpoint("192.168.3.20", 44692, "http", 4),
        )
        val ranked = EndpointSelector.rankCandidates(eps, localPrefixes = listOf("192.168.3.100/24"))
        assertEquals(listOf("192.168.3.20", "10.0.5.9", "fd00::10"), ranked.map { it.ip })
    }

    @Test
    fun `verifyHealthIdentity rejects mismatched host or fingerprint`() {
        assertTrue(
            EndpointSelector.verifyHealthIdentity(
                body = """{"ok":true,"hostId":"alice/remote1","e2e":{"fingerprint":"sha256:good","kid":"k1"}}""",
                expectedHostId = "alice/remote1",
                expectedFingerprint = "sha256:good",
                expectedKid = "k1",
            ),
        )
        assertFalse(
            EndpointSelector.verifyHealthIdentity(
                body = """{"ok":true,"hostId":"bob/remote1","e2e":{"fingerprint":"sha256:evil"}}""",
                expectedHostId = "alice/remote1",
                expectedFingerprint = "sha256:good",
                expectedKid = "k1",
            ),
        )
        assertFalse(
            EndpointSelector.verifyHealthIdentity(
                body = """{"ok":true}""",
                expectedHostId = "alice/remote1",
                expectedFingerprint = "",
                expectedKid = "",
            ),
        )
        // 兼容 dsh-remote 真实 /__dsh/health 响应格式（无 hostId，tunnelId 是独立随机/派生 ID）
        assertTrue(
            EndpointSelector.verifyHealthIdentity(
                body = """{"ok":true,"service":"dsh-remote","tunnelId":"random-tun-999","fingerprint":"sha256:real","pskKid":"k_real"}""",
                expectedHostId = "alice/remote1",
                expectedFingerprint = "sha256:real",
                expectedKid = "k_real",
            ),
        )
    }

    @Test
    fun `hysteresis prevents relay lan flapping`() {
        assertTrue(EndpointSelector.shouldUpgradeRelayToLan(lanRttMs = 4, relayRttMs = 45))
        assertFalse(EndpointSelector.shouldUpgradeRelayToLan(lanRttMs = 18, relayRttMs = 25))
    }

    @Test
    fun `connection mode always defaults to auto on fresh install and upgrade`() {
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref(null))
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref(""))
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref("unknown"))
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref("relay"))
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref("auto"))
        assertEquals(EndpointSelector.ConnectionMode.AUTO, EndpointSelector.ConnectionMode.fromPref("lan"))
    }
}
