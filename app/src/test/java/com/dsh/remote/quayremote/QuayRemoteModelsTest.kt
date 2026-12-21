package com.dsh.remote.quayremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QuayRemote 账号登录纯逻辑契约：
 * - 设备列表解析（含成功/失败/异常字段）；
 * - 会话 Cookie 提取；
 * - base URL 规范化与设备入口 URL 拼装；
 * - 登录态 URL 判定与 hostId 提取。
 */
class QuayRemoteModelsTest {

    @Test
    fun parseSimpleResult_sendCodeSuccessAndErrors() {
        assertTrue(QuayRemoteModels.parseSimpleResult(200, """{"ok":true,"cooldownSec":60}""", "验证码已发送").ok)
        assertFalse(QuayRemoteModels.parseSimpleResult(409, """{"ok":false,"error":"email_exists","message":"该邮箱已注册"}""", "").ok)
        assertEquals("该邮箱已注册，请直接登录", QuayRemoteModels.parseSimpleResult(409, """{"ok":false,"error":"email_exists"}""", "").error)
        assertEquals("该邮箱尚未注册，请先注册", QuayRemoteModels.parseSimpleResult(404, """{"ok":false,"error":"email_not_found"}""", "").error)
        assertFalse(QuayRemoteModels.parseSimpleResult(500, """{"ok":true}""", "").ok) // ok:true 但 HTTP 500 也算失败
    }

    @Test
    fun parseLoginResponse_success_extractsSessionAndHosts() {
        val raw = """{"ok":true,"user":{"email":"appuser@example.com","slug":"appuser","hosts":[{"hostId":"appuser/remote1","label":"主力机","online":true}]}}"""
        val r = QuayRemoteModels.parseLoginResponse(raw, "theme=dark; dsh_hub_user=exp.AAA.sig; Path=/")
        assertTrue(r.ok)
        assertEquals("appuser@example.com", r.email)
        assertEquals("dsh_hub_user=exp.AAA.sig", r.sessionCookie)
        assertEquals(1, r.hosts.size)
        assertEquals("appuser/remote1", r.hosts[0].hostId)
    }

    @Test
    fun parseLoginResponse_mapsCommonErrors() {
        assertEquals("邮箱或密码错误", QuayRemoteModels.parseLoginResponse("""{"ok":false,"error":"invalid_credentials","message":"邮箱或密码错误"}""", null).error)
        assertEquals("客户端凭据无效，请更新 App", QuayRemoteModels.parseLoginResponse("""{"ok":false,"error":"invalid_app_key"}""", null).error)
        assertEquals("登录失败次数过多，请在 60 秒后重试", QuayRemoteModels.parseLoginResponse("""{"ok":false,"error":"too_many_attempts","message":"登录失败次数过多，请在 60 秒后重试"}""", null).error)
        assertEquals("该账号已被禁用", QuayRemoteModels.parseLoginResponse("""{"ok":false,"error":"account_disabled"}""", null).error)
    }

    @Test
    fun parseTicketResponse_successAndFailure() {
        val ok = QuayRemoteModels.parseTicketResponse("""{"ok":true,"ticket":"aaa.bbb","hostId":"u/remote1","expiresInSec":600}""")
        assertTrue(ok.ok)
        assertEquals("aaa.bbb", ok.ticket)
        val fail = QuayRemoteModels.parseTicketResponse("""{"ok":false,"error":"host_not_owned","message":"该设备不属于当前账号"}""")
        assertFalse(fail.ok)
        assertEquals("该设备不属于当前账号", fail.error)
        assertFalse(QuayRemoteModels.parseTicketResponse(null).ok)
    }

    @Test
    fun ticketFailure_classifiesOnlyExplicitSessionExpiryAsRelogin() {
        assertTrue(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "账号登录已过期，请重新登录", code = "account_session_required", httpStatus = 401),
            ),
        )
        // 未解析出 JSON 的 401 也属于会话失效
        assertTrue(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "HTTP 401", code = "", httpStatus = 401),
            ),
        )
        // 网络异常、5xx、限流、403 权限/风控、票据签发失败都不能触发重新登录
        assertFalse(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "票据请求失败：timeout", httpStatus = 0),
            ),
        )
        assertFalse(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "票据签发失败", code = "ticket_failed", httpStatus = 500),
            ),
        )
        assertFalse(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "该设备不属于当前账号", code = "host_not_owned", httpStatus = 403),
            ),
        )
        assertFalse(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "请求失败（HTTP 403）", code = "", httpStatus = 403),
            ),
        )
        assertFalse(
            QuayRemoteModels.isAccountSessionExpired(
                QuayRemoteModels.TicketResult(false, "", "获取绑定票据失败", code = "invalid_account_ticket", httpStatus = 401),
            ),
        )
    }

    @Test
    fun parseHosts_success_parsesAllFields() {
        val raw = """
            {"ok":true,"email":"1206047395@qq.com","gatewayUrl":"https://quaybot.cc.cd","hosts":[
              {"hostId":"1206047395/remote1","deviceName":"remote1","label":"主力机","publicUrl":"https://quaybot.cc.cd/1206047395/remote1","entryUrl":"https://quaybot.cc.cd/1206047395/remote1","online":true,"agentConns":2,"disabled":false},
              {"hostId":"1206047395/remote2","deviceName":"remote2","label":"","publicUrl":"","entryUrl":"","online":false,"agentConns":0,"disabled":true}
            ]}
        """.trimIndent()
        val r = QuayRemoteModels.parseHostsResponse(raw)
        assertTrue(r.ok)
        assertEquals("1206047395@qq.com", r.email)
        assertEquals("https://quaybot.cc.cd", r.gatewayUrl)
        assertEquals(2, r.hosts.size)
        val h1 = r.hosts[0]
        assertEquals("1206047395/remote1", h1.hostId)
        assertEquals("主力机", h1.displayName)
        assertTrue(h1.online)
        assertEquals(2, h1.agentConns)
        val h2 = r.hosts[1]
        assertEquals("remote2", h2.displayName) // label 空回落 deviceName
        assertFalse(h2.online)
        assertTrue(h2.disabled)
    }

    @Test
    fun parseHosts_missingHostId_isSkipped() {
        val raw = """{"ok":true,"hosts":[{"label":"无ID"},{"hostId":"ok/remote1","label":"好设备"}]}"""
        val r = QuayRemoteModels.parseHostsResponse(raw)
        assertTrue(r.ok)
        assertEquals(1, r.hosts.size)
        assertEquals("ok/remote1", r.hosts[0].hostId)
    }

    @Test
    fun parseHosts_failure_carriesError() {
        val r = QuayRemoteModels.parseHostsResponse(
            """{"ok":false,"error":"account_session_required","message":"请先登录账号"}""",
        )
        assertFalse(r.ok)
        assertTrue(r.hosts.isEmpty())
        assertTrue(r.error!!.contains("account_session_required"))
        assertTrue(r.error!!.contains("请先登录账号"))
    }

    @Test
    fun parseHosts_emptyOrGarbage_isFailure() {
        assertFalse(QuayRemoteModels.parseHostsResponse(null).ok)
        assertFalse(QuayRemoteModels.parseHostsResponse("").ok)
        assertFalse(QuayRemoteModels.parseHostsResponse("<html>login</html>").ok)
    }

    @Test
    fun parseSessionCookie_extractsHubUser() {
        val cookie = "theme=dark; dsh_hub_user=exp.abc.def; other=1"
        assertEquals("exp.abc.def", QuayRemoteModels.parseSessionCookie(cookie))
    }

    @Test
    fun parseSessionCookie_handlesAliasesAndMissing() {
        assertEquals("tok", QuayRemoteModels.parseSessionCookie("dsh_hub_user=tok"))
        assertNull(QuayRemoteModels.parseSessionCookie("theme=dark; x=1"))
        assertNull(QuayRemoteModels.parseSessionCookie(null))
        assertNull(QuayRemoteModels.parseSessionCookie("dsh_hub_user=   "))
    }

    @Test
    fun normalizeBaseUrl_addsHttpsAndStripsSlash() {
        assertEquals("https://quaybot.cc.cd", QuayRemoteModels.normalizeBaseUrl("quaybot.cc.cd/"))
        assertEquals("https://quaybot.cc.cd", QuayRemoteModels.normalizeBaseUrl("https://quaybot.cc.cd///"))
        assertEquals("http://127.0.0.1:44692", QuayRemoteModels.normalizeBaseUrl("http://127.0.0.1:44692"))
        assertEquals("https://quaybot.cc.cd", QuayRemoteModels.normalizeBaseUrl(null))
    }

    @Test
    fun buildDeviceUrl_appendsHostIdPath() {
        val host = QuayRemoteModels.Host(hostId = "1206047395/remote2")
        assertEquals(
            "https://quaybot.cc.cd/1206047395/remote2",
            QuayRemoteModels.buildDeviceUrl("https://quaybot.cc.cd/", host),
        )
    }

    @Test
    fun parseDeleteHostResponse_successReturnsRemainingHostsAndErrorsAreFriendly() {
        val ok = QuayRemoteModels.parseDeleteHostResponse(
            """{"ok":true,"hostId":"del-a/remote2","deleted":true,"hosts":[{"hostId":"del-a/remote1","online":false}]}""",
        )
        assertTrue(ok.ok)
        assertEquals(listOf("del-a/remote1"), ok.hosts.map { it.hostId })

        val session = QuayRemoteModels.parseDeleteHostResponse(
            """{"ok":false,"error":"account_session_required","message":"请先登录"}""",
            httpCode = 401,
        )
        assertFalse(session.ok)
        assertEquals("登录会话已过期，请重新登录", session.error)
    }

    @Test
    fun hostIdForEntry_prefersBoundHostAndFallsBackToEntryUrl() {
        val base = "https://quaybot.cc.cd"
        assertEquals(
            "1206047395/remote1",
            QuayRemoteModels.hostIdForEntry("", "$base/1206047395/remote1", base),
        )
        assertEquals(
            "bound/remote9",
            QuayRemoteModels.hostIdForEntry("bound/remote9", "https://other.example/device", base),
        )
        assertEquals("", QuayRemoteModels.hostIdForEntry("", "https://other.example/device", base))
    }

    @Test
    fun authAndDevicesUrls_areStable() {
        assertEquals("https://quaybot.cc.cd/auth", QuayRemoteModels.authUrl("quaybot.cc.cd"))
        assertEquals("https://quaybot.cc.cd/devices", QuayRemoteModels.devicesUrl("quaybot.cc.cd"))
    }

    @Test
    fun isLoggedInUrl_devicesAndDeviceEntryOnly() {
        val base = "https://quaybot.cc.cd"
        assertTrue(QuayRemoteModels.isLoggedInUrl(base, "https://quaybot.cc.cd/devices"))
        assertTrue(QuayRemoteModels.isLoggedInUrl(base, "https://quaybot.cc.cd/1206047395/remote1"))
        assertFalse(QuayRemoteModels.isLoggedInUrl(base, "https://quaybot.cc.cd/auth"))
        assertFalse(QuayRemoteModels.isLoggedInUrl(base, "https://quaybot.cc.cd/api/account/hosts"))
        assertFalse(QuayRemoteModels.isLoggedInUrl(base, "https://quaybot.cc.cd/admin"))
        assertFalse(QuayRemoteModels.isLoggedInUrl(base, "https://other.com/devices"))
    }

    @Test
    fun extractHostIdFromUrl_returnsDevicePath() {
        val base = "https://quaybot.cc.cd"
        assertEquals(
            "1206047395/remote1",
            QuayRemoteModels.extractHostIdFromUrl(base, "https://quaybot.cc.cd/1206047395/remote1?x=1#k=abc"),
        )
        assertNull(QuayRemoteModels.extractHostIdFromUrl(base, "https://quaybot.cc.cd/devices"))
        assertNull(QuayRemoteModels.extractHostIdFromUrl(base, "https://quaybot.cc.cd/auth?mode=login"))
    }
}
