package com.dsh.remote.antigravity

import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.ssh.SshSession
import com.jcraft.jsch.ChannelExec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AntigravityAcpClientTest {

    private val dummyEntry = GatewayEntry(
        id = "agy-test",
        kind = ConnectionKind.ANTIGRAVITY,
        name = "test",
        sshHost = "ubuntu@example.invalid",
    )

    private val noopListener = object : AntigravityAcpClient.Listener {
        override fun onNotification(method: String, params: JsonObject) {}
        override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {}
        override fun onDisconnected(reason: String) {}
    }

    @Test
    fun `request notify respond respondError cancel and close never run socket IO on caller thread`() {
        val callerThread = Thread.currentThread()
        val writeThreads = CopyOnWriteArrayList<Thread>()
        val writtenLines = CopyOnWriteArrayList<String>()
        val closeThread = arrayOfNulls<Thread>(1)
        val closeLatch = CountDownLatch(1)
        val asyncWritesLatch = CountDownLatch(5) // notify + request + respond + respondError + cancel
        val buf = ByteArrayOutputStream()

        val output = object : OutputStream() {
            override fun write(b: Int) {
                buf.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                writeThreads += Thread.currentThread()
                writtenLines += String(b, off, len, Charsets.UTF_8).trim()
                asyncWritesLatch.countDown()
            }

            override fun close() {
                closeThread[0] = Thread.currentThread()
                closeLatch.countDown()
            }
        }

        val client = AntigravityAcpClient(dummyEntry, noopListener)
        client.attachStreamForTest(
            SshSession.ExecStream(
                channel = ChannelExec(),
                input = ByteArrayInputStream(ByteArray(0)),
                output = output,
            ),
        )

        runBlocking {
            client.notify("initialized", buildJsonObject {})
            try {
                client.request("session/list", buildJsonObject {}, timeoutMs = 150)
            } catch (e: IllegalStateException) {
                // Expected timeout because dummy input produces no JSON-RPC response.
                assertTrue(e.message.orEmpty().contains("超时"))
            }
            client.respond(JsonPrimitive(1), buildJsonObject { put("ok", true) })
            client.respondError(JsonPrimitive(2), -32601, "unsupported")
            client.cancel("sess-1")
        }

        assertTrue("Expected all 5 JSON-RPC writes to complete", asyncWritesLatch.await(5, TimeUnit.SECONDS))
        assertEquals(5, writeThreads.size)
        for (thread in writeThreads) {
            assertNotSame("Socket write must not run on caller thread", callerThread, thread)
        }
        assertTrue(writtenLines.any { it.contains("\"method\":\"initialized\"") })
        assertTrue(writtenLines.any { it.contains("\"method\":\"session/list\"") })
        assertTrue(writtenLines.any { it.contains("\"result\":{\"ok\":true}") })
        assertTrue(writtenLines.any { it.contains("\"code\":-32601") })
        assertTrue(writtenLines.any { it.contains("\"method\":\"session/cancel\"") })

        client.close()
        assertTrue("Expected close() to run off caller thread", closeLatch.await(5, TimeUnit.SECONDS))
        assertNotSame("Socket close must not run on caller thread", callerThread, closeThread[0])
    }

    @Test
    fun `request removes pending entry and notifies disconnect when send fails`() {
        val disconnectedLatch = CountDownLatch(1)
        val disconnectReason = arrayOfNulls<String>(1)
        val output = object : OutputStream() {
            override fun write(b: Int) {
                throw IOException("broken pipe")
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                throw IOException("broken pipe")
            }
        }
        val client = AntigravityAcpClient(
            dummyEntry,
            object : AntigravityAcpClient.Listener {
                override fun onNotification(method: String, params: JsonObject) {}
                override fun onServerRequest(requestId: JsonElement, method: String, params: JsonObject) {}
                override fun onDisconnected(reason: String) {
                    disconnectReason[0] = reason
                    disconnectedLatch.countDown()
                }
            },
        )
        client.attachStreamForTest(
            SshSession.ExecStream(
                channel = ChannelExec(),
                input = ByteArrayInputStream(ByteArray(0)),
                output = output,
            ),
        )

        val err = try {
            runBlocking {
                client.request("session/list", buildJsonObject {}, timeoutMs = 500)
            }
            null
        } catch (e: IOException) {
            e
        }
        assertTrue("Expected IOException from failing stream", err is IOException)
        assertTrue("Expected onDisconnected callback on write failure", disconnectedLatch.await(3, TimeUnit.SECONDS))
        assertTrue(disconnectReason[0].orEmpty().contains("broken pipe"))
        client.close()
    }

    @Test
    fun `resolveCwd expands tilde and trims trailing slashes`() {
        val client = AntigravityAcpClient(dummyEntry, noopListener)
        assertEquals("/home/ubuntu/project", client.resolveCwd("/home/ubuntu/project/"))
        assertEquals("/", client.resolveCwd("/"))
        assertEquals("~/project", client.resolveCwd("~/project/"))
        client.close()
    }
}
