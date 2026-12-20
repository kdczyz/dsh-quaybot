package com.dsh.remote.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新增字段与旧版注册表 JSON 的向后兼容。 */
class GatewayEntryCompatTest {

    @Test
    fun `legacy gateway json without allowInsecureTls decodes to false`() {
        val legacy = """
            {"entries":[{"id":"2","kind":"gateway","name":"vps","url":"https://dsh.example.com",
            "launchToken":"tok","authCookieJson":"","createdAt":1700000000000,"lastTestedAt":0,"lastTestSummary":""}]}
        """.trimIndent()
        val reg = GatewayRegistry.decode(legacy)
        assertEquals(1, reg.entries.size)
        assertFalse(reg.entries[0].allowInsecureTls)
    }

    @Test
    fun `allowInsecureTls survives roundtrip`() {
        val entry = GatewayEntry(
            id = "3",
            kind = ConnectionKind.GATEWAY,
            name = "self-signed",
            url = "https://192.168.1.10:8443",
            allowInsecureTls = true,
        )
        val back = GatewayRegistry.decode(GatewayRegistry(listOf(entry)).encode())
        assertTrue(back.entries[0].allowInsecureTls)
    }

    @Test
    fun `legacy json without connectPassword decodes to empty`() {
        val legacy = """
            {"entries":[{"id":"4","kind":"gateway","name":"old","url":"https://dsh.example.com",
            "launchToken":"tok","authCookieJson":"","createdAt":1700000000000,"lastTestedAt":0,"lastTestSummary":""}]}
        """.trimIndent()
        val reg = GatewayRegistry.decode(legacy)
        assertEquals("", reg.entries[0].connectPassword)
    }

    @Test
    fun `connectPassword survives roundtrip`() {
        val entry = GatewayEntry(
            id = "5",
            kind = ConnectionKind.GATEWAY,
            name = "self-hosted",
            url = "https://tunnel.example.com",
            connectPassword = "my-pass",
        )
        val back = GatewayRegistry.decode(GatewayRegistry(listOf(entry)).encode())
        assertEquals("my-pass", back.entries[0].connectPassword)
    }

    @Test
    fun `parseConnectLink strips path and decodes password`() {
        val (url, password) = parseConnectLink("https://a-b-c.trycloudflare.com/__dsh/connect?password=p%40ss%3D1")!!
        assertEquals("https://a-b-c.trycloudflare.com", url)
        assertEquals("p@ss=1", password)
    }

    @Test
    fun `parseConnectLink ignores normal gateway links`() {
        assertEquals(null, parseConnectLink("https://gw.example.com/?token=abc"))
    }
}