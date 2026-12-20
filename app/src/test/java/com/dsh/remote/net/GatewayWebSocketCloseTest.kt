package com.dsh.remote.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class GatewayWebSocketCloseTest {

    @Test
    fun e2eCloseNotifiesListenerExactlyOnce() {
        val session = E2eSession(
            rawBaseUrl = "https://gateway.example.invalid",
            credential = E2eSession.E2eCredential.Account("dummy-ticket"),
        )
        val closed = AtomicInteger(0)
        var closedCode = -1
        val bridge = E2eWebSocket(
            client = OkHttpClient(),
            e2eSession = session,
            targetPathAndQuery = "/api/remote.mux",
            listener = object : E2eWebSocket.Listener {
                override fun onOpen(response: Response) = Unit
                override fun onClosed(code: Int, reason: String) {
                    closedCode = code
                    closed.incrementAndGet()
                }
            },
        )

        bridge.close(1000, "client-close")
        bridge.close(1000, "client-close")

        assertEquals("close() 重复调用也必须只回调一次终态", 1, closed.get())
        assertEquals(1000, closedCode)
    }

    @Test
    fun gatewayCloseAlwaysEmitsTerminalEvent() = runBlocking {
        val session = E2eSession(
            rawBaseUrl = "https://gateway.example.invalid",
            credential = E2eSession.E2eCredential.Account("dummy-ticket"),
        )
        val sockets = listOf(
            // E2EE 分支：此前 E2eWebSocket.close() 不回调 listener，DshMux 采集协程永不退出。
            GatewayWebSocket(
                client = OkHttpClient(),
                url = "wss://gateway.example.invalid/api/remote.mux",
                e2eSession = session,
            ),
            // 明文分支：不依赖 OkHttp 的异步 onClosed 回调，close() 也立即产生终态。
            GatewayWebSocket(
                client = OkHttpClient(),
                url = "ws://127.0.0.1:1/api/remote.mux",
            ),
        )

        for (ws in sockets) {
            val first = CompletableDeferred<GatewayWebSocket.WsEvent>()
            val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                ws.events.collect { first.complete(it) }
            }
            ws.close()
            val event = withTimeout(2_000) { first.await() }
            assertTrue("close() 必须发出 Closed 终态，实际=$event", event is GatewayWebSocket.WsEvent.Closed)
            assertEquals("client-close", (event as GatewayWebSocket.WsEvent.Closed).reason)
            collector.cancel()
        }
    }
}
