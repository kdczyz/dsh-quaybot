package com.dsh.remote.ui.screens.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height as dpHeight
import androidx.compose.ui.unit.width as dpWidth
import com.dsh.remote.gateway.DshSettingsSnapshot.UiPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

/**
 * 聊天页右上角胶囊回归测试：
 * - 标准模式：胶囊左「新建会话」、右三点展开侧边栏，两个按钮各走各的回调；
 * - 尺寸：左圆直径与侧栏顶部圆按钮一致（52dp），右侧胶囊同高（两段各 52dp）；
 * - BOT 模式：保持「虚拟屏幕」圆钮入口（同尺寸）；
 * - 接线：顶栏「新建会话」复用 actions.onNewSession，网关宿主落到 vm.startNewSession()（当前工作区新建）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class TopBarCapsuleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun standardModeShowsCapsuleWithNewSessionAndMore() {
        var newSessionClicks = 0
        var moreClicks = 0
        var menuClicks = 0

        composeRule.setContent {
            ReplicaTopBar(
                isBotMode = false,
                onMenuClick = { menuClicks++ },
                onNewSessionClick = { newSessionClicks++ },
                onInviteClick = { moreClicks++ },
            )
        }

        composeRule.onNodeWithContentDescription("菜单").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("新建会话").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("更多").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("虚拟屏幕").assertDoesNotExist()

        // 与侧栏顶部圆按钮同尺寸：左圆直径 52dp，右侧胶囊高度 52dp（两段各 52dp）
        val menuBounds = composeRule.onNodeWithContentDescription("菜单").getUnclippedBoundsInRoot()
        assertEquals(52f, menuBounds.dpWidth.value, 0.5f)
        assertEquals(52f, menuBounds.dpHeight.value, 0.5f)
        val newSessionBounds = composeRule.onNodeWithContentDescription("新建会话").getUnclippedBoundsInRoot()
        assertEquals(52f, newSessionBounds.dpWidth.value, 0.5f)
        assertEquals(52f, newSessionBounds.dpHeight.value, 0.5f)
        val moreBounds = composeRule.onNodeWithContentDescription("更多").getUnclippedBoundsInRoot()
        assertEquals(52f, moreBounds.dpWidth.value, 0.5f)
        assertEquals(52f, moreBounds.dpHeight.value, 0.5f)

        composeRule.onNodeWithContentDescription("新建会话").performClick()
        assertEquals(1, newSessionClicks)
        assertEquals(0, moreClicks)
        assertEquals(0, menuClicks)

        composeRule.onNodeWithContentDescription("更多").performClick()
        assertEquals(1, moreClicks)

        // 三点不再展开右侧栏，改为顶栏内弹出二级菜单（文件 / 显示屏幕 / 会话动作）
        composeRule.onNodeWithText("文件").assertIsDisplayed()
        composeRule.onNodeWithText("显示屏幕").assertIsDisplayed()
        composeRule.onNodeWithText("置顶").assertIsDisplayed()
        composeRule.onNodeWithText("重命名").assertIsDisplayed()
        composeRule.onNodeWithText("复制对话串 ID").assertIsDisplayed()
        composeRule.onNodeWithText("归档").assertIsDisplayed()
    }

    @Test
    fun botModeKeepsVirtualScreenEntry() {
        var moreClicks = 0
        composeRule.setContent {
            ReplicaTopBar(
                isBotMode = true,
                onMenuClick = {},
                onNewSessionClick = {},
                onInviteClick = { moreClicks++ },
            )
        }

        composeRule.onNodeWithContentDescription("菜单").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("虚拟屏幕").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("新建会话").assertDoesNotExist()

        val screenBounds = composeRule.onNodeWithContentDescription("虚拟屏幕").getUnclippedBoundsInRoot()
        assertEquals(52f, screenBounds.dpWidth.value, 0.5f)
        assertEquals(52f, screenBounds.dpHeight.value, 0.5f)

        composeRule.onNodeWithContentDescription("虚拟屏幕").performClick()
        assertEquals(1, moreClicks)
    }

    private fun readSource(relInApp: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = buildList {
            var p: File? = cwd
            add(File(cwd, relInApp))
            add(File(cwd, "app/$relInApp"))
            repeat(4) {
                p = p?.parentFile
                if (p != null) {
                    add(File(p, relInApp))
                    add(File(p, "app/$relInApp"))
                }
            }
        }
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("$relInApp not found; cwd=$cwd, tried=$candidates")
    }

    @Test
    fun topBarNewSessionWiresToCurrentWorkspaceNewSessionAction() {
        val chatScreen = readSource("src/main/java/com/dsh/remote/ui/screens/ChatReplicaScreen.kt")
        assertTrue(
            "ChatReplicaScreen 必须把顶栏新建回调接到 actions.onNewSession()",
            Regex("onNewSessionClick\\s*=\\s*\\{[^}]*actions\\.onNewSession\\(\\)", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(chatScreen),
        )

        val gatewayApp = readSource("src/main/java/com/dsh/remote/ui/screens/GatewayApp.kt")
        assertTrue(
            "GatewayApp 的 onNewSession 必须走 vm.startNewSession()（按当前会话所属工作区新建）",
            Regex("override fun onNewSession\\(\\)\\s*\\{[^}]*vm\\.startNewSession\\(\\)", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(gatewayApp),
        )

        val vm = readSource("src/main/java/com/dsh/remote/ui/GatewayViewModel.kt")
        assertTrue(
            "ViewModel 的 startNewSession 必须解析当前会话归属工作区",
            "fun startNewSession()" in vm &&
                "wid.sessionIds.contains(currentSid)" in vm &&
                "wid.path.trimEnd('/') == currentCwd" in vm,
        )
    }

    @Test
    fun topBarSecondaryMenuUsesUnifiedLucideOutlineIcons() {
        val topBar = readSource("src/main/java/com/dsh/remote/ui/screens/chat/TopBar.kt")

        assertTrue("二级菜单应使用 Lucide 图标集", "private object TopBarMenuIcons" in topBar)
        assertTrue("描边宽度应为 1.75", "private const val TopBarMenuStrokeWidth = 1.75f" in topBar)
        assertTrue("图标尺寸应统一为 20dp", "private val TopBarMenuIconSize = 20.dp" in topBar)
        assertEquals(
            "每个 Lucide path 都必须使用圆角端点",
            1,
            Regex("strokeLineCap = StrokeCap.Round").findAll(topBar).count(),
        )
        assertEquals(
            "每个 Lucide path 都必须使用圆角连接",
            1,
            Regex("strokeLineJoin = StrokeJoin.Round").findAll(topBar).count(),
        )
        assertTrue("Lucide path 不得使用实心填充", "fill = null" in topBar)
        assertEquals(
            "菜单六个语义动作必须保持在同一 Lucide 对象内",
            listOf("FolderOpen", "Monitor", "Pin", "Pencil", "Copy", "Archive").all { "val $it: ImageVector" in topBar },
            true,
        )
        assertTrue("取消归档应使用 Lucide archive-arrow-up 的线性变体", "val Unarchive: ImageVector" in topBar)
        assertTrue(
            "二级菜单不能再引用 Material Filled 图标",
            listOf(
                "Icons.Filled.FolderOpen",
                "Icons.Filled.DesktopWindows",
                "Icons.Filled.PushPin",
                "Icons.Filled.Edit",
                "Icons.Filled.ContentCopy",
                "Icons.Filled.Archive",
                "Icons.Filled.Unarchive",
            ).none { it in topBar },
        )
        assertEquals(
            "顶栏更多、虚拟屏幕及六个二级菜单项都必须直接使用 20dp Lucide 尺寸",
            8,
            Regex("Modifier\\.size\\(TopBarMenuIconSize\\)").findAll(topBar).count(),
        )
    }

    @Test
    fun darkTopControlsUseDarkGray353638WhileLightStaysWhite() {
        try {
            DshTheme.apply(UiPreferences(appearance = "light"), systemDark = false)
            assertEquals(Color(0xFFFFFFFF), TopControlBg)
            // 浅色保持原样（白底卡片）
            assertEquals(Color(0xFFFFFFFF), DshTheme.palette.devicePanelBg)

            DshTheme.apply(UiPreferences(appearance = "dark"), systemDark = false)
            assertEquals(Color(0xFF353638), TopControlBg)
            // 侧边栏「连接设备」展开页（设备管理卡片 + 底部个人资料条）与底部按钮同色
            assertEquals(Color(0xFF353638), DshTheme.palette.devicePanelBg)
            assertEquals(Color(0xFF353638), DshTheme.palette.devicePanelGlow)
        } finally {
            DshTheme.apply(UiPreferences(), systemDark = false)
        }

        // 主页面顶栏三处按钮底（菜单圆钮 / BOT 虚拟屏幕圆钮 / 标准模式胶囊）都走统一 token
        val topBar = readSource("src/main/java/com/dsh/remote/ui/screens/chat/TopBar.kt")
        assertEquals(3, Regex("\\.background\\(TopControlBg\\)").findAll(topBar).count())
        // 侧边栏顶部搜索胶囊同 token
        val sidebar = readSource("src/main/java/com/dsh/remote/ui/screens/chat/LeftSidebar.kt")
        assertTrue(".background(TopControlBg)" in sidebar)
    }

    @Test
    fun darkBottomDockAndRightSidebarTopUse353638() {
        DshTheme.apply(UiPreferences(appearance = "dark"), systemDark = false)
        try {
            assertEquals(Color(0xFF353638), TopControlBg)
        } finally {
            DshTheme.apply(UiPreferences(), systemDark = false)
        }

        // 左侧边栏底部三按钮（设置 / 设备胶囊 / 新建会话）：深色 Dock 底色走 #353638 token
        val sidebar = readSource("src/main/java/com/dsh/remote/ui/screens/chat/LeftSidebar.kt")
        assertTrue("val bgColor = TopControlBg" in sidebar)
        assertTrue("else -> TopControlBg" in sidebar)

        // 右侧边栏顶部：轨迹 / 性能用量卡片与顶部图标圆钮走 #353638 token
        val right = readSource("src/main/java/com/dsh/remote/ui/screens/chat/RightSidebar.kt")
        assertTrue(
            ".background(if (DshTheme.isLight) BorderLight.copy(alpha = 0.42f) else TopControlBg)" in right
        )
        assertEquals(2, Regex("else -> TopControlBg").findAll(right).count())
    }
}
