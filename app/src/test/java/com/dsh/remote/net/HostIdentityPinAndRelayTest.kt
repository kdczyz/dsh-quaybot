package com.dsh.remote.net

import com.dsh.remote.quayremote.QuayRemoteClient
import com.dsh.remote.quayremote.QuayRemoteModels
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class HostIdentityPinAndRelayTest {

    @Test
    fun backupRelayUrlsContainAllEightDomains() {
        val expected = listOf(
            "https://quay.us.ci",
            "https://quay.bot.cd",
            "https://quay.new.tg",
            "https://quay.ccwu.cc",
            "https://quay.kz.ci",
            "https://quay.xyz.ci",
            "https://quay.pc.ci",
            "https://quay.nl0.net",
        )
        assertEquals(expected, QuayRemoteModels.BACKUP_BASE_URLS)
        assertEquals(9, QuayRemoteModels.ALL_BASE_URLS.size)
        assertEquals(QuayRemoteModels.DEFAULT_BASE_URL, QuayRemoteModels.ALL_BASE_URLS.first())
    }

    @Test
    fun identityPinStorePinsMatchesRejectsMismatchAndRevokes() {
        val store = HostIdentityPinStore(backingFile = null)
        val first = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-1", kid = "k1")
        assertTrue(first is HostIdentityPinStore.PinResult.Trusted && first.firstUse)

        val same = store.verifyOrPin("H0123456789ABCDEF", fingerprint = "aa11bb22", spk = "spk-1", kid = "k2")
        assertTrue(same is HostIdentityPinStore.PinResult.Trusted && !same.firstUse)

        val badFp = store.verifyOrPin("h0123456789abcdef", fingerprint = "deadbeef", spk = "spk-1")
        assertTrue(badFp is HostIdentityPinStore.PinResult.Mismatch)

        val badSpk = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-evil")
        assertTrue(badSpk is HostIdentityPinStore.PinResult.Mismatch)

        store.revoke("h0123456789abcdef", reason = "compromised")
        val afterRevoke = store.verifyOrPin("h0123456789abcdef", fingerprint = "aa11bb22", spk = "spk-1")
        assertTrue(afterRevoke is HostIdentityPinStore.PinResult.Revoked)
        val repinRevoked = store.repin("h0123456789abcdef", fingerprint = "newfp1234", spk = "spk-new")
        assertTrue(repinRevoked is HostIdentityPinStore.PinResult.Revoked)
        assertFalse(store.clearPin("h0123456789abcdef"))

        // 非撤销设备可通过 repin 信任新指纹，或通过 clearPin 重置
        val first2 = store.verifyOrPin("h9999888877776666/remote1", fingerprint = "oldfp1", spk = "spk-old", kid = "k1")
        assertTrue(first2 is HostIdentityPinStore.PinResult.Trusted)
        val mismatch2 = store.verifyOrPin("h9999888877776666/remote1", fingerprint = "newfp2", spk = "spk-new", kid = "k2")
        assertTrue(mismatch2 is HostIdentityPinStore.PinResult.Mismatch)
        mismatch2 as HostIdentityPinStore.PinResult.Mismatch
        assertEquals("oldfp1", mismatch2.pinnedFingerprint)
        assertEquals("newfp2", mismatch2.remoteFingerprint)
        assertEquals("spk-new", mismatch2.remoteSpk)

        val repinned = store.repin("h9999888877776666/remote1", fingerprint = "newfp2", spk = "spk-new", kid = "k2")
        assertTrue(repinned is HostIdentityPinStore.PinResult.Trusted)
        val trustedAfterRepin = store.verifyOrPin("h9999888877776666/remote1", fingerprint = "newfp2", spk = "spk-new", kid = "k2")
        assertTrue(trustedAfterRepin is HostIdentityPinStore.PinResult.Trusted && !trustedAfterRepin.firstUse)

        assertTrue(store.clearPin("h9999888877776666/remote1"))
        val rePinnedAfterClear = store.verifyOrPin("h9999888877776666/remote1", fingerprint = "fp3", spk = "spk-3", kid = "k3")
        assertTrue(rePinnedAfterClear is HostIdentityPinStore.PinResult.Trusted && rePinnedAfterClear.firstUse)
    }

    @Test
    fun fourTierTransportPlanFollowsCanonicalOrder() {
        val full = EndpointSelector.buildTransportPlan(
            lanAvailable = true,
            hasLanCandidates = true,
            webrtcEnabled = true,
            forceRelay = false,
            turnAvailable = true,
        )
        assertEquals(
            listOf(
                EndpointSelector.TransportTier.LAN,
                EndpointSelector.TransportTier.P2P,
                EndpointSelector.TransportTier.TURN,
                EndpointSelector.TransportTier.RELAY,
            ),
            full.tiers,
        )

        val relayOnly = EndpointSelector.buildTransportPlan(
            lanAvailable = true,
            hasLanCandidates = true,
            webrtcEnabled = true,
            forceRelay = true,
            turnAvailable = true,
        )
        assertEquals(listOf(EndpointSelector.TransportTier.RELAY), relayOnly.tiers)
    }

    @Test
    fun relayCircuitBreakerIsolatesCustomDomainAndHandlesCooldownWithoutDoubleEscalation() {
        val official = RelayCircuitBreaker.buildCandidateList("https://quay.us.ci")
        assertEquals("https://quay.us.ci", official.first())
        assertEquals(9, official.size)

        val custom = RelayCircuitBreaker.buildCandidateList("https://private.example.com")
        assertEquals(listOf("https://private.example.com"), custom)

        var now = 1_000_000L
        val cb = RelayCircuitBreaker(failureThreshold = 2, baseCooldownMs = 60_000L, maxCooldownMs = 300_000L, clock = { now })
        assertFalse(cb.recordFailure("https://a.test", "err1").opened)
        val open1 = cb.recordFailure("https://a.test", "err2")
        assertTrue(open1.opened)
        assertTrue(cb.isOpen("https://a.test"))
        val concurrent = cb.recordFailure("https://a.test", "err3", immediateOpen = true)
        assertEquals(open1.openUntilMs, concurrent.openUntilMs)

        cb.recordSuccess("https://b.test")
        assertEquals(
            listOf("https://b.test", "https://c.test", "https://a.test"),
            cb.orderCandidates(listOf("https://a.test", "https://c.test", "https://b.test")),
        )

        now += 61_000L
        assertFalse(cb.isOpen("https://a.test"))
    }

    @Test
    fun quayRemoteClientFailsOverOn503AndTimeoutButNot401AndIsolatesCustomDomains() = runBlocking {
        val jsonType = "application/json".toMediaType()
        val hits = mutableListOf<String>()
        val cb = RelayCircuitBreaker(failureThreshold = 2, baseCooldownMs = 60_000L)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val host = "${req.url.scheme}://${req.url.host}"
                hits += "$host${req.url.encodedPath}"
                when {
                    req.url.host == "quaybot.cc.cd" && req.url.encodedPath == "/api/account/hosts" ->
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(503).message("Unavailable")
                            .body("""{"ok":false,"error":"upstream_down"}""".toResponseBody(jsonType))
                            .build()
                    req.url.host == "quaybot.cc.cd" && req.url.encodedPath == "/api/auth/app-ticket" ->
                        throw SocketTimeoutException("connect timed out")
                    req.url.host == "quay.us.ci" && req.url.encodedPath == "/api/account/hosts" ->
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"ok":true,"email":"u@example.com","gatewayUrl":"https://quay.us.ci","hosts":[]}""".toResponseBody(jsonType))
                            .build()
                    req.url.host == "quay.us.ci" && req.url.encodedPath == "/api/auth/app-ticket" ->
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"ok":true,"ticket":"tkt-ok-123"}""".toResponseBody(jsonType))
                            .build()
                    req.url.host == "quay.us.ci" && req.url.encodedPath == "/api/auth/app-login" ->
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
                            .body("""{"ok":false,"error":"invalid_credentials"}""".toResponseBody(jsonType))
                            .build()
                    else ->
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(503).message("Down")
                            .body("""{"ok":false}""".toResponseBody(jsonType))
                            .build()
                }
            }
            .build()

        val client = QuayRemoteClient(
            baseUrl = "https://quaybot.cc.cd",
            client = mockHttp,
            circuit = cb,
        )
        // 1) fetchHosts 遇主域 503 自动熔断切到 quay.us.ci 并成功
        val hostsRes = client.fetchHosts("dsh_hub_user=tok123")
        assertTrue(hostsRes.ok)
        assertTrue(cb.isOpen("https://quaybot.cc.cd"))
        assertEquals(listOf("https://quaybot.cc.cd/api/account/hosts", "https://quay.us.ci/api/account/hosts"), hits)

        // 2) 后续 appLogin 返回 401 不触发熔断、不切换域名
        hits.clear()
        val loginRes = client.appLogin("u@example.com", "wrong")
        assertFalse(loginRes.ok)
        assertFalse(cb.isOpen("https://quay.us.ci"))
        assertEquals(listOf("https://quay.us.ci/api/auth/app-login"), hits)

        // 3) 新熔断器下 fetchTicket 遇主域超时立即熔断切到 quay.us.ci
        val cb2 = RelayCircuitBreaker(failureThreshold = 2, baseCooldownMs = 60_000L)
        hits.clear()
        val client2 = QuayRemoteClient(baseUrl = "https://quaybot.cc.cd", client = mockHttp, circuit = cb2)
        val tktRes = client2.fetchTicket("dsh_hub_user=tok123", "h1/remote1")
        assertTrue(tktRes.ok)
        assertEquals("tkt-ok-123", tktRes.ticket)
        assertTrue(cb2.isOpen("https://quaybot.cc.cd"))
        assertEquals(listOf("https://quaybot.cc.cd/api/auth/app-ticket", "https://quay.us.ci/api/auth/app-ticket"), hits)

        // 4) 自定义私有域故障时绝不发往官方 9 域名
        val cbCustom = RelayCircuitBreaker(failureThreshold = 2, baseCooldownMs = 60_000L)
        hits.clear()
        val customClient = QuayRemoteClient(baseUrl = "https://private.example.com", client = mockHttp, circuit = cbCustom)
        val customRes = customClient.fetchHosts("dsh_hub_user=tok123")
        assertFalse(customRes.ok)
        assertEquals(listOf("https://private.example.com/api/account/hosts"), hits)
    }
}
