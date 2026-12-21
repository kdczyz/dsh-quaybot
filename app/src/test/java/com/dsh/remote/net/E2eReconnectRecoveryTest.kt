package com.dsh.remote.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class E2eReconnectRecoveryTest {

    private fun makeTicket(expMs: Long, hostId: String = "acct/remote1"): String {
        val payload = "user@example.com|$hostId|$expMs|nonce123"
        val payloadB64 = E2eCrypto.b64u(payload.toByteArray(Charsets.UTF_8))
        return "$payloadB64.dummySig"
    }

    private fun jsonResp(req: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "ERR")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun detectsExpiredAndNearExpiryAccountTicket() {
        val now = 1_797_000_000_000L
        assertFalse(E2eSession.isAccountTicketNearExpiry(makeTicket(now + 480_000L), nowMs = now))
        assertTrue(E2eSession.isAccountTicketNearExpiry(makeTicket(now + 90_000L), nowMs = now))
        assertTrue(E2eSession.isAccountTicketNearExpiry(makeTicket(now - 5_000L), nowMs = now))
        assertTrue(E2eSession.isAccountTicketNearExpiry("", nowMs = now))
    }

    @Test
    fun rebindAutomaticallyRefreshesExpiredAccountTicketAndNotifiesListener() {
        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 1).toByte() })
        val sid1 = E2eCrypto.b64u(ByteArray(16) { 0x11 })
        val sid2 = E2eCrypto.b64u(ByteArray(16) { 0x22 })
        val tunnelId = "acct/remote1"
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true}"""

        val bindCount = AtomicInteger(0)
        val bindBodies = CopyOnWriteArrayList<String>()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> jsonResp(req, 200, hsBody)
                    "/__dsh/bind" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        bindBodies.add(buf.readUtf8())
                        val n = bindCount.incrementAndGet()
                        val sid = if (n == 1) sid1 else sid2
                        jsonResp(req, 200, """{"v":2,"sid":"$sid","tunnelId":"$tunnelId","auth":"account"}""")
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val now = System.currentTimeMillis()
        val freshTicket1 = makeTicket(now + 600_000L, tunnelId)
        val freshTicket2 = makeTicket(now + 1_200_000L, tunnelId)
        val refreshCalls = AtomicInteger(0)
        var reboundPair: Pair<String?, String>? = null

        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(freshTicket1),
            credentialRefresher = {
                refreshCalls.incrementAndGet()
                E2eSession.E2eCredential.Account(freshTicket2)
            },
        )
        session.onSessionRebound = { oldSid, newSid -> reboundPair = oldSid to newSid }

        val first = session.ensureBound(mockClient)
        assertTrue("first bind should succeed: $first", first is E2eSession.BindResult.Success)
        assertEquals(sid1, session.current()?.sid)
        assertEquals(0, refreshCalls.get())

        // 模拟票据已过期，触发 rebind
        session.credential = E2eSession.E2eCredential.Account(makeTicket(now - 60_000L, tunnelId))
        val second = session.rebind(sid1, mockClient)
        assertTrue("rebind should succeed after auto-refresh: $second", second is E2eSession.BindResult.Success)
        assertEquals(1, refreshCalls.get())
        assertEquals(sid2, session.current()?.sid)
        assertEquals(sid1 to sid2, reboundPair)
        assertEquals(2, bindBodies.size)
        assertTrue("second bind should carry refreshed ticket", bindBodies[1].contains(freshTicket2))
    }

    @Test
    fun bindRetriesOnceWithFreshTicketOn401InvalidAccountTicket() {        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 3).toByte() })
        val sid = E2eCrypto.b64u(ByteArray(16) { 0x33 })
        val tunnelId = "acct/remote1"
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true}"""

        val bindCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> jsonResp(req, 200, hsBody)
                    "/__dsh/bind" -> {
                        val n = bindCount.incrementAndGet()
                        if (n == 1) {
                            jsonResp(req, 401, """{"error":"invalid_account_ticket"}""")
                        } else {
                            jsonResp(req, 200, """{"v":2,"sid":"$sid","tunnelId":"$tunnelId","auth":"account"}""")
                        }
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val now = System.currentTimeMillis()
        val staleTicket = makeTicket(now + 600_000L, tunnelId)
        val renewedTicket = makeTicket(now + 900_000L, tunnelId)
        val refreshCalls = AtomicInteger(0)

        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(staleTicket),
            credentialRefresher = {
                refreshCalls.incrementAndGet()
                E2eSession.E2eCredential.Account(renewedTicket)
            },
        )

        val res = session.ensureBound(mockClient)
        assertTrue("bind should recover from 401 invalid_account_ticket: $res", res is E2eSession.BindResult.Success)
        assertEquals(1, refreshCalls.get())
        assertEquals(sid, session.current()?.sid)
    }

    @Test
    fun oneTimeTicketRejectedBeforeExpiryStillRefreshes() {
        // 一次性 ticket 被 bind 消费后再用会 401，即使尚未到 exp。
        // 这是断线重连的核心场景：旧票时间上"未过期"，但服务端已作废。
        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 7).toByte() })
        val sid = E2eCrypto.b64u(ByteArray(16) { 0x44 })
        val tunnelId = "acct/remote1"
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true}"""

        val bindCount = AtomicInteger(0)
        val bindBodies = CopyOnWriteArrayList<String>()
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> jsonResp(req, 200, hsBody)
                    "/__dsh/bind" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        bindBodies.add(buf.readUtf8())
                        val n = bindCount.incrementAndGet()
                        // 第一次（旧票）被拒，第二次（新票）成功
                        if (n == 1) jsonResp(req, 401, """{"error":"invalid_account_ticket"}""")
                        else jsonResp(req, 200, """{"v":2,"sid":"$sid","tunnelId":"$tunnelId","auth":"account"}""")
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val now = System.currentTimeMillis()
        // 未过期（剩余 10 分钟），时间判断不会触发换票，但服务端已消费过这张票
        val consumedTicket = makeTicket(now + 600_000L, tunnelId)
        val renewedTicket = makeTicket(now + 600_000L, tunnelId)
        val refreshCalls = AtomicInteger(0)

        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(consumedTicket),
            credentialRefresher = {
                refreshCalls.incrementAndGet()
                E2eSession.E2eCredential.Account(renewedTicket)
            },
        )

        val res = session.ensureBound(mockClient)
        assertTrue("consumed one-time ticket should recover via refresher: $res", res is E2eSession.BindResult.Success)
        assertEquals(1, refreshCalls.get())
        assertEquals(sid, session.current()?.sid)
        assertTrue("second bind must carry the renewed ticket", bindBodies[1].contains(renewedTicket))
    }

    @Test
    fun handshakeWithoutAccountAuthModeDoesNotAttemptBind() {
        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 9).toByte() })
        val tunnelId = "acct/remote1"
        // 宿主机没有 accountTicketSecret 时，握手 authModes 不含 account
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true,"authModes":["credential","psk","password"]}"""
        val bindCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> jsonResp(req, 200, hsBody)
                    "/__dsh/bind" -> {
                        bindCount.incrementAndGet()
                        jsonResp(req, 401, """{"error":"invalid_account_ticket"}""")
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(makeTicket(System.currentTimeMillis() + 600_000L, tunnelId)),
        )
        val res = session.ensureBound(mockClient)
        assertTrue("missing account authMode should not try bind: $res", res is E2eSession.BindResult.Unsupported)
        assertEquals(0, bindCount.get())
        assertTrue((res as E2eSession.BindResult.Unsupported).reason.contains("未启用账号免密"))
    }

    @Test
    fun freshTicketRejectedAgainReturnsFailedInsteadOfRollingToLogin() {
        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 11).toByte() })
        val tunnelId = "acct/remote1"
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true,"authModes":["credential","psk","password","account"]}"""
        val bindCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> jsonResp(req, 200, hsBody)
                    "/__dsh/bind" -> {
                        bindCount.incrementAndGet()
                        // 宿主机验票密钥不匹配：新签发的票据仍会被拒
                        jsonResp(req, 401, """{"error":"invalid_account_ticket"}""")
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val refreshCalls = AtomicInteger(0)
        val now = System.currentTimeMillis()
        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(makeTicket(now + 600_000L, tunnelId)),
            credentialRefresher = {
                refreshCalls.incrementAndGet()
                E2eSession.E2eCredential.Account(makeTicket(now + 900_000L, tunnelId))
            },
        )

        val res = session.ensureBound(mockClient)
        assertTrue("repeated ticket rejection must be Failed, not AuthRejected: $res", res is E2eSession.BindResult.Failed)
        assertEquals(2, bindCount.get())
        assertEquals(1, refreshCalls.get())
        val reason = (res as E2eSession.BindResult.Failed).reason
        assertTrue(reason.contains("invalid_account_ticket"))
        assertFalse("host ticket config error must not ask user to re-login", reason.contains("重新登录"))
    }

    @Test
    fun challengeExpiredRetriesHandshakeThenReturnsFailedNotAuthRejected() {
        val serverKp = E2eCrypto.generateEcKeyPair()
        val spk = E2eCrypto.spkiB64u(serverKp)
        val nonce = E2eCrypto.b64u(ByteArray(16) { (it + 13).toByte() })
        val tunnelId = "acct/remote1"
        val hsBody = """{"v":1,"protoMax":3,"kid":"kid-1","spk":"$spk","nonce":"$nonce","tunnelId":"$tunnelId","e2eStrict":true,"authModes":["credential","psk","password","account"]}"""
        val handshakeCount = AtomicInteger(0)
        val bindCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.encodedPath) {
                    "/__dsh/handshake" -> {
                        handshakeCount.incrementAndGet()
                        jsonResp(req, 200, hsBody)
                    }
                    "/__dsh/bind" -> {
                        bindCount.incrementAndGet()
                        jsonResp(req, 401, """{"error":"challenge_expired"}""")
                    }
                    else -> jsonResp(req, 404, """{"error":"not_found"}""")
                }
            }
            .build()

        val refreshCalls = AtomicInteger(0)
        val session = E2eSession(
            rawBaseUrl = "https://quaybot.cc.cd",
            credential = E2eSession.E2eCredential.Account(makeTicket(System.currentTimeMillis() + 600_000L, tunnelId)),
            credentialRefresher = {
                refreshCalls.incrementAndGet()
                E2eSession.E2eCredential.Account(makeTicket(System.currentTimeMillis() + 900_000L, tunnelId))
            },
        )

        val res = session.ensureBound(mockClient)
        assertTrue("challenge expiry must be Failed, not AuthRejected: $res", res is E2eSession.BindResult.Failed)
        assertEquals(2, handshakeCount.get())
        assertEquals(2, bindCount.get())
        assertEquals(0, refreshCalls.get())
    }
}
