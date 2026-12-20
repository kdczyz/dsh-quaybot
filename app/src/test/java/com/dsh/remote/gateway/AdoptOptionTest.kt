package com.dsh.remote.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「接管已有实例」选项：必须能随连接条目一起持久化，
 * 因为它是用户对某台远端机器的长期策略，不能每次连接重新勾选。
 */
class AdoptOptionTest {

    private fun sshEntry(adopt: Boolean) = GatewayEntry(
        id = "e1",
        kind = ConnectionKind.SSH,
        name = "arm",
        sshHost = "ubuntu@161.33.207.91:22",
        adopt = adopt,
    )

    @Test
    fun `adopt survives encode-decode roundtrip`() {
        val reg = GatewayRegistry(listOf(sshEntry(true)))
        val back = GatewayRegistry.decode(reg.encode())
        assertTrue(back.entries.single().adopt)
    }

    @Test
    fun `adopt defaults to false`() {
        val reg = GatewayRegistry(listOf(sshEntry(false)))
        val back = GatewayRegistry.decode(reg.encode())
        assertFalse(back.entries.single().adopt)
    }

    @Test
    fun `old registries without adopt field still decode`() {
        // 兼容旧版本落盘的 JSON（没有 adopt 键）
        val legacy = """
            {"entries":[{"id":"e1","kind":"ssh","name":"old","sshHost":"u@h:22"}]}
        """.trimIndent()
        val back = GatewayRegistry.decode(legacy)
        assertEquals(1, back.entries.size)
        assertFalse(back.entries.single().adopt)
    }

    @Test
    fun `gateway entries are unaffected by adopt`() {
        val reg = GatewayRegistry(
            listOf(GatewayEntry(id = "g1", kind = ConnectionKind.GATEWAY, name = "g", url = "http://h:3080"))
        )
        val back = GatewayRegistry.decode(reg.encode())
        assertEquals(ConnectionKind.GATEWAY, back.entries.single().kind)
        assertFalse(back.entries.single().adopt)
    }
}
