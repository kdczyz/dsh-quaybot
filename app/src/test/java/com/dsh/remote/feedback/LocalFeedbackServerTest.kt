package com.dsh.remote.feedback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class LocalFeedbackServerTest {
    private lateinit var tempDir: File
    private lateinit var store: LocalFeedbackStore
    private lateinit var server: LocalFeedbackServer
    private lateinit var endpoint: LocalFeedbackEndpoint

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("quay-feedback-test").toFile()
        store = LocalFeedbackStore(File(tempDir, "feedback.jsonl"))
        val token = "test-token-123"
        server = LocalFeedbackServer(store, token).also { it.start() }
        endpoint = LocalFeedbackEndpoint(port = server.port, token = token)
    }

    @After
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    @Test
    fun `valid feedback is posted to local server and persisted`() {
        val result = LocalFeedbackClient.submit(
            endpoint = endpoint,
            draft = FeedbackDraft(
                category = "功能建议",
                text = "  希望增加导出反馈记录  ",
                contact = "user@example.com",
                appVersion = "1.1.0",
                device = "Test Device",
            ),
        )
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isNotBlank())

        val entries = store.readAll()
        assertEquals(1, entries.size)
        assertEquals("功能建议", entries[0].category)
        assertEquals("希望增加导出反馈记录", entries[0].text)
        assertEquals("user@example.com", entries[0].contact)
        assertTrue(entries[0].createdAt > 0L)
    }

    @Test
    fun `blank feedback never reaches server storage`() {
        val result = LocalFeedbackClient.submit(endpoint, FeedbackDraft(text = "  "))
        assertTrue(result.isFailure)
        assertTrue(store.readAll().isEmpty())
    }

    @Test
    fun `wrong token is rejected`() {
        val bad = endpoint.copy(token = "wrong-token")
        val result = LocalFeedbackClient.submit(bad, FeedbackDraft(text = "hello"))
        assertTrue(result.isFailure)
        assertTrue(store.readAll().isEmpty())
    }

    @Test
    fun `health endpoint responds only with token`() {
        val ok = request("GET", "${endpoint.baseUrl}/health", endpoint.token)
        assertEquals(200, ok.first)
        assertTrue(ok.second.contains("\"ok\":true"))

        val unauthorized = request("GET", "${endpoint.baseUrl}/health", "wrong")
        assertEquals(401, unauthorized.first)
        assertFalse(store.readAll().isNotEmpty())
    }

    private fun request(method: String, url: String, token: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 2_000
            readTimeout = 2_000
            setRequestProperty("X-Quay-Token", token)
        }
        return try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }
}
