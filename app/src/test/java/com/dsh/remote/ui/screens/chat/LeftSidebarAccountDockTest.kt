package com.dsh.remote.ui.screens.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.dsh.remote.gateway.ConnectionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * 侧栏底部连接切换模块回归测试：
 * - 最下方展开按钮主展示当前登录的 Remote 账号 + 当前连接设备状态；
 * - 展开后仅展示所添加和连接的设备列表、快捷编辑/二维码/添加设备及顶栏轻量账号动作。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LeftSidebarAccountDockTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleDevices = listOf(
        ReplicaAccount(
            name = "arm",
            subtitle = "https://quaybot.cc.cd/1206047395/remote1",
            status = "在线",
            online = true,
            kind = ConnectionKind.GATEWAY,
        ),
        ReplicaAccount(
            name = "work-pc",
            subtitle = "root@192.168.1.24:22",
            status = "不在线",
            online = false,
            kind = ConnectionKind.SSH,
        ),
    )

    @Test
    fun bottomTriggerShowsLoggedInRemoteAccountAndExpandedShowsDevices() {
        var selectedIdx = -1
        var loginClicked = false
        var signOutClicked = false
        var addClicked = false
        var editIdx = -1

        composeRule.setContent {
            ReplicaLeftSidebar(
                selectedMode = ChatMode.HARNESS,
                onModeToggle = {},
                onSessionClick = {},
                onSessionPinToggle = {},
                onSessionRename = { _, _ -> },
                onSessionFork = {},
                onSessionArchive = {},
                onNewSession = {},
                onCloseSidebar = {},
                folders = emptyList(),
                currentSessionId = "",
                onFolderToggle = {},
                accountPanelExpanded = true,
                onAccountToggle = {},
                accounts = sampleDevices,
                selectedAccount = 0,
                accountDisplayName = "1206047395@qq.com",
                accountSignedIn = true,
                onAccountSelect = { selectedIdx = it },
                onAccountEdit = { editIdx = it },
                onAccountLogin = { loginClicked = true },
                onAccountSignOut = { signOutClicked = true },
                onAddConnection = { addClicked = true },
                onSettingsClick = {},
            )
        }

        // 展开态：设备行只保留名称/状态，底部个人资料条显示账号与「arm · 在线」
        composeRule.onNodeWithText("1206047395@qq.com").assertIsDisplayed()
        composeRule.onNodeWithText("arm · 在线").assertIsDisplayed()
        composeRule.onAllNodesWithText("arm").assertCountEquals(1)
        composeRule.onNodeWithText("https://quaybot.cc.cd/1206047395/remote1").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("云端设备与账号").assertIsDisplayed()
        composeRule.onNodeWithText("云端").assertDoesNotExist()
        composeRule.onNodeWithText("退出").assertDoesNotExist()

        // 展开区域：标题 + 数量徽标 + 添加按钮 + 设备名称 + 右对齐在线状态
        composeRule.onNodeWithText("连接设备").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText("添加").assertIsDisplayed()
        composeRule.onNodeWithText("work-pc").assertIsDisplayed()
        composeRule.onNodeWithText("不在线").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("添加设备").assertIsDisplayed()
        composeRule.onNodeWithText("添加设备").assertDoesNotExist()

        composeRule.onNodeWithText("work-pc").performClick()
        assertEquals(1, selectedIdx)

        composeRule.onNodeWithContentDescription("云端设备与账号").performClick()
        assertTrue(loginClicked)
        assertEquals(false, signOutClicked)

        composeRule.onNodeWithContentDescription("添加设备").performClick()
        assertTrue(addClicked)

        // 长按设备行进入编辑连接的设备页面
        composeRule.onNodeWithText("work-pc").performTouchInput { longClick() }
        assertEquals(1, editIdx)
    }

    @Test
    fun collapsedBottomBarHidesCloudAndLogoutButtons() {
        composeRule.setContent {
            ReplicaLeftSidebar(
                selectedMode = ChatMode.HARNESS,
                onModeToggle = {},
                onSessionClick = {},
                onSessionPinToggle = {},
                onSessionRename = { _, _ -> },
                onSessionFork = {},
                onSessionArchive = {},
                onNewSession = {},
                onCloseSidebar = {},
                folders = emptyList(),
                currentSessionId = "",
                onFolderToggle = {},
                accountPanelExpanded = false,
                onAccountToggle = {},
                accounts = sampleDevices,
                selectedAccount = 0,
                accountDisplayName = "1206047395@qq.com",
                accountSignedIn = true,
                onAccountSelect = {},
                onAddConnection = {},
                onSettingsClick = {},
            )
        }

        // 收起态设备面板仍保留在组合树里（离屏/透明），因此触发条 + 隐藏列表各有一处 "arm"
        composeRule.onAllNodesWithText("arm").assertCountEquals(2)
        composeRule.onNodeWithText("arm · 在线").assertDoesNotExist()
        composeRule.onNodeWithText("1206047395@qq.com").assertDoesNotExist()
        composeRule.onNodeWithText("https://quaybot.cc.cd/1206047395/remote1").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("云端设备与账号").assertDoesNotExist()
        composeRule.onNodeWithText("云端").assertDoesNotExist()
        composeRule.onNodeWithText("退出").assertDoesNotExist()
    }

    @Test
    fun signedOutShowsRemoteLoginPromptOnBottomAndHeaderActionWhenExpanded() {
        var loginClicked = false

        composeRule.setContent {
            ReplicaLeftSidebar(
                selectedMode = ChatMode.HARNESS,
                onModeToggle = {},
                onSessionClick = {},
                onSessionPinToggle = {},
                onSessionRename = { _, _ -> },
                onSessionFork = {},
                onSessionArchive = {},
                onNewSession = {},
                onCloseSidebar = {},
                folders = emptyList(),
                currentSessionId = "",
                onFolderToggle = {},
                accountPanelExpanded = true,
                onAccountToggle = {},
                accounts = sampleDevices,
                selectedAccount = 0,
                accountDisplayName = "",
                accountSignedIn = false,
                onAccountSelect = {},
                onAccountLogin = { loginClicked = true },
                onAddConnection = {},
                onSettingsClick = {},
            )
        }

        composeRule.onNodeWithText("Remote 未登录").assertIsDisplayed()
        composeRule.onAllNodesWithText("arm").assertCountEquals(1)
        composeRule.onNodeWithText("arm · 在线").assertIsDisplayed()
        composeRule.onNodeWithText("1206047395@qq.com").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("登录 Remote").assertIsDisplayed()
        composeRule.onNodeWithText("登录").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("登录 Remote").performClick()
        assertTrue(loginClicked)
    }

    @Test
    fun expandedDevicePanelShowsModeSwitchOnLeftAndTextlessAddOnRight() {
        var selectedMode: ChatMode? = null

        composeRule.setContent {
            ReplicaLeftSidebar(
                selectedMode = ChatMode.HARNESS,
                onModeToggle = {},
                onSelectMode = { selectedMode = it },
                onSessionClick = {},
                onSessionPinToggle = {},
                onSessionRename = { _, _ -> },
                onSessionFork = {},
                onSessionArchive = {},
                onNewSession = {},
                onCloseSidebar = {},
                folders = emptyList(),
                currentSessionId = "",
                onFolderToggle = {},
                accountPanelExpanded = true,
                onAccountToggle = {},
                accounts = sampleDevices,
                selectedAccount = 0,
                onAccountSelect = {},
                onAddConnection = {},
                onSettingsClick = {},
            )
        }

        composeRule.onNodeWithText("标准").assertIsDisplayed()
        composeRule.onNodeWithText("BOT").assertIsDisplayed()
        composeRule.onNodeWithText("添加设备").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("添加设备").assertIsDisplayed()

        composeRule.onNodeWithText("BOT").performClick()
        assertEquals(ChatMode.BOT, selectedMode)
    }
}
