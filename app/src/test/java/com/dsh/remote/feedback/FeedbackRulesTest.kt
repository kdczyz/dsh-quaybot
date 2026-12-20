package com.dsh.remote.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackRulesTest {
    @Test
    fun `blank feedback is rejected`() {
        assertNotNull(FeedbackRules.validate(FeedbackDraft(text = "")))
        assertNotNull(FeedbackRules.validate(FeedbackDraft(text = "   \n  ")))
        assertNull(FeedbackRules.validate(FeedbackDraft(text = "希望增加导出功能")))
    }

    @Test
    fun `overlong feedback is rejected`() {
        assertNotNull(
            FeedbackRules.validate(
                FeedbackDraft(text = "a".repeat(FeedbackRules.MAX_TEXT_CHARS + 1)),
            ),
        )
    }

    @Test
    fun `normalize trims fields and drops blanks`() {
        val normalized = FeedbackRules.normalize(
            FeedbackDraft(
                category = "  功能建议 ",
                text = "  增加夜间模式  ",
                contact = "   ",
            ),
        )
        assertEquals("功能建议", normalized.category)
        assertEquals("增加夜间模式", normalized.text)
        assertNull(normalized.contact)
    }

}
