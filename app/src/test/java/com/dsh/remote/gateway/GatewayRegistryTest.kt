package com.dsh.remote.gateway

import com.dsh.remote.net.MemoryCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayRegistryTest {
    @Test
    fun `encode-decode roundtrip preserves QuayRemote account entry`() {
        val entry = GatewayEntry(
            id = "2",
            kind = ConnectionKind.GATEWAY,
            name = "vps",
            url = "https://relay.example.com/host-1",
            accountHostId = "host-1",
            allowInsecureTls = true,
        )
        val back = GatewayRegistry.decode(GatewayRegistry(listOf(entry)).encode())
        assertEquals(1, back.entries.size)
        assertEquals("https://relay.example.com/host-1", back.entries[0].url)
        assertEquals("host-1", back.entries[0].accountHostId)
        assertTrue(back.entries[0].allowInsecureTls)
    }

    @Test
    fun `legacy credentials in old json are ignored`() {
        val legacy = """
            {"entries":[{"id":"2","kind":"gateway","name":"vps","url":"https://dsh.example.com",
            "launchToken":"tok","connectPassword":"pass","sshHost":"u@h:22",
            "createdAt":1700000000000,"lastTestedAt":0,"lastTestSummary":""}]}
        """.trimIndent()
        val back = GatewayRegistry.decode(legacy)
        assertEquals(1, back.entries.size)
        assertEquals("vps", back.entries[0].name)
        assertEquals("", back.entries[0].accountHostId)
    }

    @Test
    fun `decode of garbage yields empty registry`() {
        assertTrue(GatewayRegistry.decode("not json").entries.isEmpty())
    }

    @Test
    fun `name uniqueness is case insensitive on upsert path`() {
        // 模拟 ViewModel.upsert 的过滤逻辑
        val existing = listOf(GatewayEntry(id = "a", kind = ConnectionKind.SSH, name = "Homelab"))
        val incoming = GatewayEntry(id = "b", kind = ConnectionKind.SSH, name = "homelab")
        val merged = existing.filterNot { it.id == incoming.id || it.name.equals(incoming.name, ignoreCase = true) } + incoming
        assertEquals(1, merged.size)
        assertEquals("b", merged[0].id)
    }

    @Test
    fun `normalizeGatewayUrlAndToken extracts token from query string and strips trailing slash`() {
        val (u0, t0) = normalizeGatewayUrlAndToken("https://dsh.161.33.207.91.nip.io:8443/?token=oavw4okzk4BObsX6TrCK4VbSUQFmUM3EJLXR7ZejMgA", "")
        assertEquals("https://dsh.161.33.207.91.nip.io:8443", u0)
        assertEquals("oavw4okzk4BObsX6TrCK4VbSUQFmUM3EJLXR7ZejMgA", t0)
        assertEquals("dsh.161.33.207.91.nip.io:8443", gatewayAuthority(u0))

        val (u1, t1) = normalizeGatewayUrlAndToken("http://192.168.1.173:58967/?token=abc123xyz", "")
        assertEquals("http://192.168.1.173:58967", u1)
        assertEquals("abc123xyz", t1)

        val (u2, t2) = normalizeGatewayUrlAndToken("https://dsh.example.com/dsh/?token=urlTok", "overrideTok")
        assertEquals("https://dsh.example.com/dsh", u2)
        assertEquals("overrideTok", t2)

        val (u3, t3) = normalizeGatewayUrlAndToken("192.168.1.173:3080", "http://192.168.1.173:3080/?token=pastedFullUrl")
        assertEquals("http://192.168.1.173:3080", u3)
        assertEquals("pastedFullUrl", t3)
    }

    @Test
    fun `buildSshHost and parseSshHostParts handle separate username host port and pasted full strings`() {
        assertEquals("ubuntu@192.168.1.173", buildSshHost("ubuntu", "192.168.1.173", ""))
        assertEquals("ubuntu@192.168.1.173", buildSshHost("ubuntu", "192.168.1.173", "22"))
        assertEquals("root@example.com:2222", buildSshHost("root", "example.com", "2222"))
        assertEquals("a1412@192.168.1.173:2202", buildSshHost("", "ssh://a1412@192.168.1.173:2202", ""))

        val (u1, h1, p1) = parseSshHostParts("ubuntu@161.33.207.91:22")
        assertEquals("ubuntu", u1)
        assertEquals("161.33.207.91", h1)
        assertEquals("22", p1)

        val (u2, h2, p2) = parseSshHostParts("root@myhost")
        assertEquals("root", u2)
        assertEquals("myhost", h2)
        assertEquals("", p2)
    }

    @Test
    fun `gatewayAuthority preserves non-default port for DSH host fence and cookie authority`() {
        assertEquals("192.168.1.173:58967", gatewayAuthority("http://192.168.1.173:58967/?token=abc"))
        assertEquals("dsh.example.com:8443", gatewayAuthority("https://dsh.example.com:8443/dsh/"))
        assertEquals("dsh.example.com", gatewayAuthority("https://dsh.example.com/dsh/"))
        assertEquals("192.168.1.173", gatewayAuthority("http://192.168.1.173:80/"))
    }

    @Test
    fun `MemoryCookieJar persists and restores dsh-auth cookie across gateway switches and app restarts`() {
        val authority = "192.168.1.173:58967"
        val jar1 = MemoryCookieJar()
        val futureExpiry = System.currentTimeMillis() + 86_400_000L
        val cookie = Cookie.Builder()
            .name("dsh-auth-testHash")
            .value("v1.payload.sig")
            .domain("192.168.1.173")
            .path("/")
            .expiresAt(futureExpiry)
            .httpOnly()
            .build()
        jar1.putFor(authority, listOf(cookie))

        // 验证 OkHttp WebSocket 握手通过 loadForRequest 能拿到按 host:port 存入的 cookie
        val wsHttpUrl = "http://192.168.1.173:58967/api/remote.mux".toHttpUrl()
        val loaded1 = jar1.loadForRequest(wsHttpUrl)
        assertEquals(1, loaded1.size)
        assertEquals("dsh-auth-testHash", loaded1[0].name)

        // 模拟切换网关或重启 App：导出 JSON 后导入全新的 MemoryCookieJar 实例
        val exported = jar1.exportJson()
        assertTrue(exported.isNotBlank())

        val jar2 = MemoryCookieJar()
        jar2.importJson(exported, defaultAuthority = authority)
        assertTrue(jar2.hasCookieFor(authority))
        assertEquals("dsh-auth-testHash=v1.payload.sig", jar2.loadAllAsHeader())
        val loaded2 = jar2.loadForRequest(wsHttpUrl)
        assertEquals(1, loaded2.size)
        assertEquals("v1.payload.sig", loaded2[0].value)
    }
}
