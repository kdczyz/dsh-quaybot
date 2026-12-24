package com.dsh.remote.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class RemoteSshFoundationTest {

    @Test
    fun `awaitBinaryMarker strips MOTD noise and preserves payload across split chunks`() {
        val marker = byteArrayOf(0x01, 0x7F, -128, 0x42, 0x10, 0x20, 0x30, -1)
        val motd = "Welcome to Ubuntu!\nLast login: Tue Dec 23\n".toByteArray(Charsets.UTF_8)
        val payload = "HTTP/1.1 101 Switching Protocols\r\n\r\n".toByteArray(Charsets.UTF_8)
        val full = motd + marker + payload

        // 模拟极小 3 字节分片 TCP 读取，检验跨分片边界的帧头扫描
        val chunkedInput = object : InputStream() {
            private var pos = 0
            override fun read(): Int = if (pos < full.size) full[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= full.size) return -1
                val n = minOf(3, len, full.size - pos)
                System.arraycopy(full, pos, b, off, n)
                pos += n
                return n
            }
        }

        val aligned = MarkerStreamFilter.awaitBinaryMarker(chunkedInput, marker)
        val rest = aligned.readBytes()
        assertArrayEquals(payload, rest)
    }

    @Test
    fun `toPosixPrintfOctal encodes all bytes as 3-digit octal escapes`() {
        val bytes = byteArrayOf(0x00, 0x41, -1)
        assertEquals("\\000\\101\\377", MarkerStreamFilter.toPosixPrintfOctal(bytes))
    }

    @Test
    fun `parseMarkedLine extracts event even when rc output glues onto start of line`() {
        val marker = "0123456789abcdef01234567"
        val line = "motd-without-newline$marker READY_HUB {\"httpPort\":54321,\"csrfToken\":\"tok\"}\r"
        val parsed = MarkerStreamFilter.parseMarkedLine(line, marker)
        assertNotNull(parsed)
        assertEquals("READY_HUB", parsed!!.event)
        assertEquals("{\"httpPort\":54321,\"csrfToken\":\"tok\"}", parsed.payload)
        assertNull(MarkerStreamFilter.parseMarkedLine("unrelated stdout line", marker))
    }

    @Test
    fun `redactSecrets masks csrf bearer and explicit tokens`() {
        val raw = "POST /rpc Bearer abc.def.ghi {\"csrfToken\":\"super-secret-csrf\"} token=xyz123"
        val safe = RemoteEnvPrelude.redactSecrets(raw, listOf("super-secret-csrf"))
        assertTrue(!safe.contains("abc.def.ghi"))
        assertTrue(!safe.contains("super-secret-csrf"))
        assertTrue(!safe.contains("xyz123"))
    }

    @Test
    fun `reconnect policy exposes bounded exponential backoff`() {
        assertEquals(1_000L, RemoteReconnectPolicy.nextDelayMs(0))
        assertEquals(2_000L, RemoteReconnectPolicy.nextDelayMs(1))
        assertEquals(30_000L, RemoteReconnectPolicy.nextDelayMs(5))
        assertNull(RemoteReconnectPolicy.nextDelayMs(RemoteReconnectPolicy.BACKOFF_DELAYS_MS.size))
    }
}
