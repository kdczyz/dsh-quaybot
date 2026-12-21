package com.dsh.remote.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「进入 App 的加载期点开页面，连接完成后被自动会话恢复抢回会话页」的回归约束。
 *
 * - 主界面必须由同一份 movableContent 在加载分支与已连接分支之间搬运，保留侧栏/设置子页的本地状态；
 * - 侧栏显隐、设置页与账号面板必须提升到宿主层，不以连接状态为界重建；
 * - 加载期间点的新建会话/切模式要记录成导航意图，连接流程先消费用户意图，自动恢复旧会话必须让位。
 */
class LoadingNavigationPersistenceTest {

    private fun source(rel: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = buildList {
            add(File(cwd, rel))
            var p: File? = cwd
            repeat(4) {
                p = p?.parentFile
                if (p != null) add(File(p, "app/$rel")) else return@repeat
            }
        }
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("$rel not found; cwd=$cwd")
    }

    private val app by lazy { source("src/main/java/com/dsh/remote/ui/screens/GatewayApp.kt") }
    private val vm by lazy { source("src/main/java/com/dsh/remote/ui/GatewayViewModel.kt") }
    private val screen by lazy { source("src/main/java/com/dsh/remote/ui/screens/ChatReplicaScreen.kt") }

    @Test
    fun `chat host is moved across loading and connected branches`() {
        assertTrue(
            "ChatReplicaScreen must be hosted by a remembered movableContent",
            "movableContentOf<ChatReplicaHostParams>" in app,
        )
        assertEquals(
            "both loading and connected branches must render the same movable host",
            2,
            Regex("""chatReplicaHost\(""").findAll(app).count(),
        )
    }

    @Test
    fun `sidebar and settings open state are hoisted above loading branch`() {
        assertEquals(
            "both branches must initialize left sidebar visibility from the shared state",
            2,
            Regex("""showLeftSidebar = leftSidebarOpen""").findAll(app).count(),
        )
        assertEquals(
            "both branches must initialize right sidebar visibility from the shared state",
            2,
            Regex("""showRightSidebar = rightSidebarOpen""").findAll(app).count(),
        )
        assertTrue("sidebar visibility must be reported back to the host", "onLeftSidebarVisibilityChanged = { leftSidebarOpen = it }" in app)
        assertTrue("right sidebar visibility must be reported back to the host", "onRightSidebarVisibilityChanged = { rightSidebarOpen = it }" in app)
        assertTrue("ChatReplicaScreen must expose left sidebar visibility changes", "onLeftSidebarVisibilityChanged: (Boolean) -> Unit" in screen)
        assertTrue("ChatReplicaScreen must emit sidebar visibility", "onLeftSidebarVisibilityChanged(left)" in screen)
        assertTrue("settings content must use a stable lambda", "val sidebarSettingsContent: @Composable (onClose: () -> Unit) -> Unit = remember" in app)
    }

    @Test
    fun `loading actions queue a new session instead of being dropped`() {
        val offline = app.substringAfter("val offlineActions = remember(vm)").substringBefore("val offlineState")
        assertTrue("new-session tap during loading must reach the ViewModel", "vm.startNewSession()" in offline)
        assertTrue("new-session intent must be kept while live is null", "pendingNewSessionRequest = PendingNewSessionRequest(cwd, workspaceId, agentPreset)" in vm)
        val startNew = vm.substringAfter("fun startNewSessionWithOptions(").substringBefore("    // ---- 输入栏附件")
        assertTrue("startNewSessionWithOptions must queue when there is no active live", "if (live == null)" in startNew)
    }

    @Test
    fun `connect flow consumes queued navigation before auto restore`() {
        val connect = vm.substringAfter("fun connectAndChat(").substringBefore("var gatewayRestarting")
        val queued = connect.indexOf("pendingNewSessionRequest?.let")
        val autoRestore = connect.indexOf("val savedSid = prefs.getString")
        assertTrue("queued intent consumption missing", queued >= 0)
        assertTrue("queued new-session intent must run before automatic session restore", autoRestore > queued)
        assertTrue("user navigation must invalidate in-flight auto restore", "navGenAtConnect != sessionNavigationGeneration" in connect)
        assertTrue("navigation generation is captured at connect start", "val navGenAtConnect = sessionNavigationGeneration" in connect)
    }
    @Test
    fun `loading send is queued and flushed after the target session opens`() {
        val offline = app.substringAfter("val offlineActions = remember(vm)").substringBefore("val offlineState")
        assertTrue("send during loading must queue instead of dropping the draft", "vm.queueComposerInputForAfterLoad(text)" in offline)
        assertTrue("attachments for a queued send must survive live handoff", "if (!vm.hasQueuedComposerInput()) vm.clearPendingAttachments()" in app)
        assertTrue("queued composer input keeper missing", "queuedComposerInput" in vm)
        assertTrue("connected auto-restore must flush queued input", "flushQueuedComposerInput()" in vm)
    }

}
