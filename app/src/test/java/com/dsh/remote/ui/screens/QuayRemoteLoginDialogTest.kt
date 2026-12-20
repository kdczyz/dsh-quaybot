package com.dsh.remote.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h820dp-xhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class QuayRemoteLoginDialogTest {
    @get:Rule
    val composeRule = createComposeRule()


    @Test
    fun githubDeepLinkTicketIsConsumedAndLogsIn() {
        val consumeRequests = AtomicInteger(0)
        var consumeBody = ""
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    runCatching {
                        val reader = client.getInputStream().bufferedReader()
                        val requestLine = reader.readLine().orEmpty()
                        var contentLength = 0
                        var line = reader.readLine()
                        while (!line.isNullOrEmpty()) {
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                            line = reader.readLine()
                        }
                        val body = if (contentLength > 0) {
                            val chars = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = reader.read(chars, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                            String(chars, 0, read)
                        } else {
                            ""
                        }
                        val isConsume = requestLine.contains("/api/auth/app-consume-oauth-ticket")
                        if (isConsume) {
                            consumeRequests.incrementAndGet()
                            consumeBody = body
                            // 模拟真实网络延迟，让 Compose 在请求返回前完成重组。
                            Thread.sleep(800)
                        }
                        val responseBody = if (isConsume) {
                            """{"ok":true,"user":{"email":"oauth@example.com","slug":"oauth","hosts":[]}}"""
                        } else {
                            """{"ok":true,"email":"oauth@example.com","hosts":[]}"""
                        }
                        val setCookie = if (isConsume) {
                            "Set-Cookie: dsh_hub_user=exp.oauth.sig; Path=/; HttpOnly\r\n"
                        } else {
                            ""
                        }
                        val response = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            setCookie +
                            "Content-Length: ${responseBody.toByteArray().size}\r\n" +
                            "Connection: close\r\n\r\n" +
                            responseBody
                        client.getOutputStream().write(response.toByteArray())
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        val baseUrl = "http://127.0.0.1:${server.localPort}"
        val app = RuntimeEnvironment.getApplication()
        com.dsh.remote.quayremote.QuayRemoteAccountStore(app).clear()
        val vm = com.dsh.remote.ui.GatewayViewModel(app)
        vm.handleNotificationIntent(
            Intent(Intent.ACTION_VIEW, Uri.parse("quaybot://auth/callback?ticket=ticket-123&email=oauth%40example.com")),
        )

        try {
            composeRule.setContent {
                MaterialTheme {
                    QuayRemoteLoginDialog(
                        baseUrl = baseUrl,
                        vm = vm,
                        onDismiss = {},
                        onSelectDevice = { _, _ -> },
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.waitUntil(5_000L) {
                composeRule.onAllNodes(hasText("已登录账号")).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, consumeRequests.get())
            assert(consumeBody.contains("ticket-123"))
            assertEquals(null, vm.pendingGithubTicket)
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000)
        }
    }

    @Test
    fun sendCodeShowsCooldownHintAndPreventsImmediateResend() {
        val requestCount = AtomicInteger(0)
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    runCatching {
                        val reader = client.getInputStream().bufferedReader()
                        var contentLength = 0
                        var line = reader.readLine()
                        while (!line.isNullOrEmpty()) {
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                            line = reader.readLine()
                        }
                        repeat(contentLength) { reader.read() }
                        requestCount.incrementAndGet()
                        val body = """{"ok":true}"""
                        val response = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.toByteArray().size}\r\n" +
                            "Connection: close\r\n\r\n" +
                            body
                        client.getOutputStream().write(response.toByteArray())
                        client.getOutputStream().flush()
                    }
                }
            }
        }
        val baseUrl = "http://127.0.0.1:${server.localPort}"

        try {
            composeRule.setContent {
                MaterialTheme {
                    QuayRemoteLoginDialog(
                        baseUrl = baseUrl,
                        onDismiss = {},
                        onSelectDevice = { _, _ -> },
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("注册").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("user@example.com")
            composeRule.waitForIdle()

            composeRule.onNodeWithText("获取验证码").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntil(5_000L) { requestCount.get() == 1 }
            composeRule.waitUntil(5_000L) {
                composeRule.onAllNodes(hasText("后重发", substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNode(hasText("后重发", substring = true)).assertIsDisplayed()
            composeRule.onAllNodes(hasText("秒后可重新发送", substring = true))[0].assertIsDisplayed()

            // 冷却中再次点击不会发出第二次请求。
            composeRule.onNode(hasText("后重发", substring = true)).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(1, requestCount.get())
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000)
        }
    }
}
