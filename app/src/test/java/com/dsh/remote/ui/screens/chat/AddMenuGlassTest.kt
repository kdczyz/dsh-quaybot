package com.dsh.remote.ui.screens.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.dsh.remote.gateway.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * 玻璃版 `+` 功能弹层回归：
 * - 点 + 展开「相册 / 拍照 / 添加文件 / 工作区权限 / 切换模型」；
 * - 三个快捷块分别回调对应动作并收起；
 * - 工作区权限点击展开内联预设，选中预设回传 value 并收起；
 * - 切换模型行回调模型选择。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@ConscryptMode(ConscryptMode.Mode.OFF)
class AddMenuGlassTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun composeComposer(
        onPickAlbum: () -> Unit = {},
        onTakePhoto: () -> Unit = {},
        onPickFile: () -> Unit = {},
        onModelClick: () -> Unit = {},
        onSelectPermission: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            ReplicaInputBar(
                input = "",
                onInputChange = {},
                onSend = {},
                modelName = "workbuddy/cn:deepseek",
                permissionLabel = "完全权限",
                permissionValue = "danger-full-access",
                permissionOptions = LiveSession.defaultPermissionOptions,
                onModelClick = onModelClick,
                onSelectPermission = onSelectPermission,
                onPickAlbum = onPickAlbum,
                onTakePhoto = onTakePhoto,
                onPickFile = onPickFile,
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun plusOpensGlassMenuWithAllSections() {
        composeComposer()
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("相册").assertIsDisplayed()
        composeRule.onNodeWithText("拍照").assertIsDisplayed()
        composeRule.onNodeWithText("添加文件").assertIsDisplayed()
        composeRule.onNodeWithText("工作区权限").assertIsDisplayed()
        composeRule.onNodeWithText("切换模型").assertIsDisplayed()
    }

    @Test
    fun tappingPlusAgainCollapsesMenu() {
        composeComposer()
        val plus = composeRule.onNodeWithContentDescription("添加与控制")
        plus.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("相册").assertIsDisplayed()

        plus.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("相册").assertDoesNotExist()
    }

    @Test
    fun outsideDismissDoesNotReopenFromFollowUpPlusClick() {
        // 非聚焦 Popup：点 + 先来「点外部」收起，同一次抬手再补一个 + 点击。
        assertEquals(false, resolveAddMenuToggle(menuExpanded = true, menuMounted = true))
        assertNull(resolveAddMenuToggle(menuExpanded = false, menuMounted = true))
        assertEquals(true, resolveAddMenuToggle(menuExpanded = false, menuMounted = false))
    }

    @Test
    fun quickTilesInvokeCallbacksAndCanReopen() {
        var album = 0
        var camera = 0
        var file = 0
        composeComposer(
            onPickAlbum = { album++ },
            onTakePhoto = { camera++ },
            onPickFile = { file++ },
        )
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("相册").performClick()
        composeRule.waitForIdle()
        assertEquals(1, album)

        // 收起动画结束后弹层卸载，再点 + 可重新展开并使用其他块。
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("拍照").performClick()
        composeRule.waitForIdle()
        assertEquals(1, camera)

        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("添加文件").performClick()
        composeRule.waitForIdle()
        assertEquals(1, file)
    }

    @Test
    fun permissionRowExpandsPresetsAndSelects() {
        var picked = ""
        composeComposer(onSelectPermission = { picked = it })
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("工作区权限").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("只读访问").assertIsDisplayed()
        composeRule.onNodeWithText("工作区内修改").assertIsDisplayed()
        composeRule.onNodeWithText("工作区内修改").performClick()
        composeRule.waitForIdle()
        assertEquals("workspace-write", picked)
    }

    @Test
    fun modelRowInvokesModelClick() {
        var modelClicks = 0
        composeComposer(onModelClick = { modelClicks++ })
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("切换模型").performClick()
        composeRule.waitForIdle()
        assertTrue(modelClicks == 1)
    }

    @Test
    fun openingPlusMenuKeepsInputFocusAndPickingTileReleasesIt() {
        var album = 0
        composeComposer(onPickAlbum = { album++ })
        // 先聚焦输入框（模拟键盘已打开、光标在输入框里）
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()

        // 点 + 展开卡片：输入框保持焦点（软键盘不收起）
        composeRule.onNodeWithContentDescription("添加与控制").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("相册").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()

        // 点卡片里的快捷按钮之后才释放焦点（随之收起键盘）
        composeRule.onNodeWithText("相册").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
        assertEquals(1, album)
    }
}
