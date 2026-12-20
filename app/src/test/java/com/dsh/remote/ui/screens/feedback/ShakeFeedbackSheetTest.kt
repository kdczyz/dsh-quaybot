package com.dsh.remote.ui.screens.feedback

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ShakeFeedbackSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `closing sheet invokes close callback`() {
        var closed = false
        composeRule.setContent {
            MaterialTheme {
                ShakeFeedbackSheet(
                    onSubmit = { _, _, _ -> Result.success(Unit) },
                    onClose = { closed = true },
                )
            }
        }
        composeRule.onNodeWithText("问题反馈与建议").assertExists()
        composeRule.onNodeWithContentDescription("关闭")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(closed)
    }

    @Test
    fun `typing feedback sends to local server callback and closes`() {
        var closed = false
        var submittedText: String? = null
        var submittedCategory: String? = null
        composeRule.setContent {
            MaterialTheme {
                ShakeFeedbackSheet(
                    onSubmit = { category, text, _ ->
                        submittedCategory = category
                        submittedText = text
                        Result.success(Unit)
                    },
                    onClose = { closed = true },
                )
            }
        }
        composeRule.onNodeWithText("功能建议")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onAllNodes(hasSetTextAction())[0].performTextInput("希望增加导出功能")
        composeRule.onNodeWithText("发送反馈").assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(3_000L) { submittedText != null }
        assertEquals("功能建议", submittedCategory)
        assertEquals("希望增加导出功能", submittedText)
        assertTrue(closed)
    }
}
