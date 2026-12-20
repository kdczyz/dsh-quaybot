package com.dsh.remote.feedback

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 摇一摇反馈提交的内容；由本机反馈服务器落盘保存。 */
@Serializable
data class FeedbackDraft(
    val category: String? = null,
    val text: String = "",
    val contact: String? = null,
    val appVersion: String? = null,
    val device: String? = null,
    val createdAt: Long = 0L,
)

@Serializable
data class FeedbackEntry(
    val id: String,
    val category: String? = null,
    val text: String,
    val contact: String? = null,
    val appVersion: String? = null,
    val device: String? = null,
    val createdAt: Long,
)

/** 反馈内容校验与规范化规则（纯函数，便于单测）。 */
object FeedbackRules {
    const val MAX_TEXT_CHARS = 2000
    const val MAX_CATEGORY_CHARS = 32
    const val MAX_CONTACT_CHARS = 128

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 返回 null 表示通过；否则返回可直接展示的中文原因。 */
    fun validate(draft: FeedbackDraft): String? {
        val text = draft.text.trim()
        if (text.isEmpty()) return "请填写反馈内容"
        if (text.length > MAX_TEXT_CHARS) return "反馈内容不能超过 ${MAX_TEXT_CHARS} 字"
        if ((draft.category?.trim()?.length ?: 0) > MAX_CATEGORY_CHARS) return "反馈分类过长"
        if ((draft.contact?.trim()?.length ?: 0) > MAX_CONTACT_CHARS) return "联系方式不能超过 ${MAX_CONTACT_CHARS} 字"
        return null
    }

    fun normalize(draft: FeedbackDraft): FeedbackDraft = draft.copy(
        category = draft.category?.trim()?.takeIf { it.isNotEmpty() },
        text = draft.text.trim(),
        contact = draft.contact?.trim()?.takeIf { it.isNotEmpty() },
        appVersion = draft.appVersion?.trim()?.takeIf { it.isNotEmpty() },
        device = draft.device?.trim()?.takeIf { it.isNotEmpty() },
    )

}
