package com.dsh.remote.net

import okhttp3.CookieJar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QuayHttpPoolTest {

    @Test
    fun `only http and https urls are allowed`() {
        assertTrue(QuayHttpPool.isAllowedHttpUrl("https://cdn.example/avatar.png"))
        assertTrue(QuayHttpPool.isAllowedHttpUrl("HTTP://example.com/a"))
        assertFalse(QuayHttpPool.isAllowedHttpUrl("file:///sdcard/secret"))
        assertFalse(QuayHttpPool.isAllowedHttpUrl("javascript:alert(1)"))
        assertFalse(QuayHttpPool.isAllowedHttpUrl("data:image/png;base64,aaaa"))
        assertFalse(QuayHttpPool.isAllowedHttpUrl("ftp://example.com/a"))
        assertFalse(QuayHttpPool.isAllowedHttpUrl("  "))
    }

    @Test
    fun `shared and isolated clients never store cookies`() {
        assertSame(CookieJar.NO_COOKIES, QuayHttpPool.shared.cookieJar)
        val isolated = QuayHttpPool.isolated(connectTimeoutSec = 2, readTimeoutSec = 3, callTimeoutSec = 5)
        assertSame(CookieJar.NO_COOKIES, isolated.cookieJar)
        assertSame(QuayHttpPool.shared.connectionPool, isolated.connectionPool)
        assertNotSame(QuayHttpPool.shared, isolated)
        assertEquals(2_000, isolated.connectTimeoutMillis)
        assertEquals(3_000, isolated.readTimeoutMillis)
        assertEquals(5_000, isolated.callTimeoutMillis)
    }

    @Test
    fun `shared client has bounded timeouts`() {
        assertEquals(8_000, QuayHttpPool.shared.connectTimeoutMillis)
        assertEquals(10_000, QuayHttpPool.shared.readTimeoutMillis)
        assertEquals(15_000, QuayHttpPool.shared.callTimeoutMillis)
        assertFalse(QuayHttpPool.shared.followSslRedirects)
    }

    @Test
    fun `fetchBytes rejects non-http urls without touching the network`() {
        assertNull(QuayHttpPool.fetchBytes(QuayHttpPool.shared, "file:///tmp/x", 1024))
        assertNull(QuayHttpPool.fetchBytes(QuayHttpPool.shared, "https://example.com/a", 0))
    }
}
