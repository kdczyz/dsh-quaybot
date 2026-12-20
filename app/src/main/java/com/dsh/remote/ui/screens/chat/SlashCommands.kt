package com.dsh.remote.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.LiveSession

/**
 * 统一 24×24 SVG 矢量图标（用于输入栏 `+` 菜单、`/` 斜杠指令面板、交付物文件卡片）。
 */
internal enum class ComposerSvgGlyph(
    private val paths: List<String>,
    private val strokeWidth: Float = 1.75f,
    private val fillPaths: List<String> = emptyList(),
) {
    ALBUM(
        listOf(
            "M5 3 H19 A2 2 0 0 1 21 5 V19 A2 2 0 0 1 19 21 H5 A2 2 0 0 1 3 19 V5 A2 2 0 0 1 5 3 Z",
            "M10.5 8.5 A1.5 1.5 0 1 1 7.5 8.5 A1.5 1.5 0 1 1 10.5 8.5",
            "M21 15 L16 10 L5 21",
        ),
    ),
    CAMERA(
        listOf(
            "M14.5 4 H9.5 L7.5 7 H4 A2 2 0 0 0 2 9 V18 A2 2 0 0 0 4 20 H20 A2 2 0 0 0 22 18 V9 A2 2 0 0 0 20 7 H16.5 L14.5 4 Z",
            "M15 13 A3 3 0 1 1 9 13 A3 3 0 1 1 15 13",
        ),
    ),
    FILE_CLIP(
        listOf(
            "M21.44 11.05 L12.25 20.24 A6 6 0 0 1 3.76 11.76 L12.95 2.57 A4 4 0 0 1 18.61 8.23 L9.41 17.42 A2 2 0 0 1 6.59 14.59 L15.07 6.1",
        ),
    ),
    FILE_DOC(
        listOf(
            "M14 2.5 H6.5 A2 2 0 0 0 4.5 4.5 V19.5 A2 2 0 0 0 6.5 21.5 H17.5 A2 2 0 0 0 19.5 19.5 V8 L14 2.5 Z",
            "M14 2.5 V8 H19.5",
            "M8.5 13 H15.5",
            "M8.5 17 H13.5",
        ),
    ),
    FILE_CODE(
        listOf(
            "M14 2.5 H6.5 A2 2 0 0 0 4.5 4.5 V19.5 A2 2 0 0 0 6.5 21.5 H17.5 A2 2 0 0 0 19.5 19.5 V8 L14 2.5 Z",
            "M14 2.5 V8 H19.5",
            "M10 12.5 L8 14.5 L10 16.5",
            "M14 12.5 L16 14.5 L14 16.5",
        ),
    ),
    GOAL(
        listOf(
            "M21 12 A9 9 0 1 1 12 3",
            "M17.5 12 A5.5 5.5 0 1 1 12 6.5",
            "M14 12 A2 2 0 1 1 10 12 A2 2 0 1 1 14 12",
            "M19 5 L12 12",
            "M16 4 H20 V8",
        ),
    ),
    PLAN(
        listOf(
            "M14 3 H6 A2 2 0 0 0 4 5 V19 A2 2 0 0 0 6 21 H18 A2 2 0 0 0 20 19 V9 L14 3 Z",
            "M8 10 H16",
            "M8 14 H13",
            "M14 18 L19 13",
        ),
    ),
    FEEDBACK(
        listOf(
            "M21 3 L10 14",
            "M21 3 L14 21 L10 14 L3 10 L21 3 Z",
        ),
    ),
    COMPACT(
        listOf(
            "M12 3 A9 9 0 0 1 20.4 8.8",
            "M20.4 15.2 A9 9 0 0 1 12 21",
            "M3.6 15.2 A9 9 0 0 0 9.5 20.6",
            "M3.6 8.8 A9 9 0 0 1 9.5 3.4",
        ),
    ),
    PERMISSION(
        listOf(
            "M12 2.5 L4.5 5.5 V11.5 C4.5 16.5 7.7 20.3 12 21.5 C16.3 20.3 19.5 16.5 19.5 11.5 V5.5 L12 2.5 Z",
            "M12 8.5 V12.5",
            "M12 15.5 V16",
        ),
    ),
    MODEL(
        listOf(
            "M12 3 L4 7 L12 11 L20 7 L12 3 Z",
            "M4 12 L12 16 L20 12",
            "M4 17 L12 21 L20 17",
        ),
    ),
    EXPORT(
        listOf(
            "M12 3 V15",
            "M7 10 L12 15 L17 10",
            "M4 17 V19 A2 2 0 0 0 6 21 H18 A2 2 0 0 0 20 19 V17",
        ),
    ),
    COMMAND(
        listOf(
            "M4 17 L10 11 L4 5",
            "M12 19 H20",
        ),
    ),
    // ---- 发送菜单四图标：统一 1.5px 线性描边 + 圆角连接，玻璃卡片风格 ----
    SEND_STEER( // 插话：聊天气泡 + 一道闪电（打断注入）
        paths = listOf(
            "M6 5.5 H17 A3 3 0 0 1 20 8.5 V13.5 A3 3 0 0 1 17 16.5 H11 L7.5 20 V16.5 H6 A3 3 0 0 1 3 13.5 V8.5 A3 3 0 0 1 6 5.5 Z",
            "M12.2 7.4 L9.4 11.8 H11.9 L10.7 15",
            "M20.6 2.6 V5.4",
            "M19.2 4 H22",
        ),
        strokeWidth = 1.6f,
    ),
    SEND_QUEUE( // 排队：层叠列表（顶行右端折下，底行收短，表示依次入列）
        paths = listOf(
            "M5 6.5 H16.8 A2.6 2.6 0 0 1 19.4 9.1",
            "M5 11.5 H19",
            "M5 16.5 H13.5",
        ),
        strokeWidth = 1.6f,
    ),
    SEND_STOP( // 中断：八角形停止牌 + 中央实心方块
        paths = listOf(
            "M8.4 3.4 H15.6 L20.6 8.4 V15.6 L15.6 20.6 H8.4 L3.4 15.6 V8.4 L8.4 3.4 Z",
        ),
        strokeWidth = 1.6f,
        fillPaths = listOf(
            "M10.6 9 H13.4 A1.6 1.6 0 0 1 15 10.6 V13.4 A1.6 1.6 0 0 1 13.4 15 H10.6 A1.6 1.6 0 0 1 9 13.4 V10.6 A1.6 1.6 0 0 1 10.6 9 Z",
        ),
    ),
    SEND_FORK( // 分叉发送：上方两节点 + 主干汇入下方单节点
        paths = listOf(
            "M6.5 9.5 A2.6 2.6 0 1 0 6.5 4.3 A2.6 2.6 0 1 0 6.5 9.5",
            "M17.5 9.5 A2.6 2.6 0 1 0 17.5 4.3 A2.6 2.6 0 1 0 17.5 9.5",
            "M12 21.5 A2.6 2.6 0 1 0 12 16.3 A2.6 2.6 0 1 0 12 21.5",
            "M6.5 9.5 V11.5 A2 2 0 0 0 8.5 13.5 H15.5 A2 2 0 0 0 17.5 11.5 V9.5",
            "M12 13.5 V16.3",
        ),
        strokeWidth = 1.6f,
    ),
    ;

    val imageVector: ImageVector by lazy {
        ImageVector.Builder(
            name = "ComposerSvg_$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (d in paths) {
                addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    fill = null,
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = strokeWidth,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
            for (d in fillPaths) {
                addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    fill = SolidColor(Color.White),
                    stroke = null,
                )
            }
        }.build()
    }
}

@Composable
internal fun ComposerSvgIcon(
    glyph: ComposerSvgGlyph,
    tint: Color,
    size: Dp = 18.dp,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    Icon(
        imageVector = glyph.imageVector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

internal enum class SlashSection(val title: String) {
    ADD("添加"),
    COMMANDS("指令"),
    SKILLS("技能"),
}

/** `/` 浮层条目的来源：服务端指令（执行）与用户 Skill（填入并作为消息发送）语义完全不同。 */
internal enum class SlashEntryKind { COMMAND, SKILL }

internal data class SlashCommandDescriptor(
    val name: String,
    val label: String,
    val description: String,
    val section: SlashSection,
    val glyph: ComposerSvgGlyph,
    val zhToken: String = label,
    val inputHint: String? = null,
    val supportsAttachments: Boolean = false,
    val openClientModal: Boolean = false,
    val kind: SlashEntryKind = SlashEntryKind.COMMAND,
)

internal data class SlashTriggerMatch(
    val start: Int,
    val end: Int,
    val query: String,
    val isLeading: Boolean,
)

/**
 * 纯函数：`@deepseek-ai/dsh-client-ui-input-trigger/src/core/detect.ts` 的 1:1 触发识别：
 * - 仅在草稿开头、空白符后或非字母数字标点后打开 `/`
 * - 跳过 URL 协议后的 `://` 与连续 `//`
 */
internal fun detectSlashTrigger(draft: String, caret: Int = draft.length): SlashTriggerMatch? {
    val safeCaret = caret.coerceIn(0, draft.length)
    val firstNonWs = draft.indexOfFirst { !it.isWhitespace() }
    var i = safeCaret - 1
    while (i >= 0) {
        val ch = draft[i]
        if (ch.isWhitespace()) return null
        if (ch == '/' && slashBoundaryOk(draft, i)) {
            return SlashTriggerMatch(
                start = i,
                end = safeCaret,
                query = draft.substring(i + 1, safeCaret),
                isLeading = firstNonWs == i,
            )
        }
        i--
    }
    return null
}

private fun slashBoundaryOk(draft: String, index: Int): Boolean {
    if (index == 0) return true
    val prev = draft[index - 1]
    if (prev.isWhitespace()) return true
    if (prev.isLetterOrDigit() || prev == '_') return false
    if (prev == '/') return false
    if (prev == ':' && index >= 2 && !draft[index - 2].isWhitespace()) return false
    return true
}

/** @提及触发识别：光标前的 `@` + 允许的字符（中英文/数字/_-），@ 前需是开头或空白/标点边界。 */
internal data class MentionTriggerMatch(
    val start: Int,
    val end: Int,
    val query: String,
)

internal fun detectMentionTrigger(draft: String, caret: Int = draft.length): MentionTriggerMatch? {
    val safeCaret = caret.coerceIn(0, draft.length)
    var i = safeCaret - 1
    // 从光标往回收集 @名字 的合法字符；遇到 @ 且边界合法即命中。
    while (i >= 0) {
        val ch = draft[i]
        if (ch == '@') {
            if (mentionBoundaryOk(draft, i)) {
                return MentionTriggerMatch(i, safeCaret, draft.substring(i + 1, safeCaret))
            }
            return null
        }
        if (!(ch == '_' || ch == '-' || Character.isLetterOrDigit(ch))) return null
        i--
    }
    return null
}

private fun mentionBoundaryOk(draft: String, index: Int): Boolean {
    if (index == 0) return true
    val prev = draft[index - 1]
    if (prev.isWhitespace()) return true
    // 邮箱/用户名中的 @（前面是字母数字或 _）不触发提及抽屉。
    return !(prev.isLetterOrDigit() || prev == '_')
}

/** 纯函数：用选中的成员名字替换草稿里的 @触发串，得到新文本与光标位置。 */
internal data class MentionReplacement(val text: String, val caret: Int)

internal fun applyMentionReplacement(
    draft: String,
    trigger: MentionTriggerMatch,
    name: String,
): MentionReplacement {
    val before = draft.substring(0, trigger.start)
    val after = draft.substring(trigger.end)
    val suffix = if (after.startsWith(" ")) "" else " "
    val replacement = "@$name$suffix"
    val nextText = before + replacement + after
    return MentionReplacement(nextText, (before.length + replacement.length).coerceIn(0, nextText.length))
}

private val OFFICIAL_ADD_ORDER = listOf("file", "goal", "plan", "feedback")
private val OFFICIAL_COMMANDS_ORDER = listOf("compact", "permission", "model", "export")

private data class BuiltinSlashMeta(
    val label: String,
    val description: String,
    val zhToken: String,
    val glyph: ComposerSvgGlyph,
    val defaultInputHint: String? = null,
    val defaultAttachments: Boolean = false,
    val openClientModal: Boolean = false,
)

private val BUILTIN_SLASH_META = mapOf(
    "file" to BuiltinSlashMeta("文件", "", "文件", ComposerSvgGlyph.FILE_CLIP, openClientModal = true),
    "goal" to BuiltinSlashMeta(
        label = "目标",
        description = "设置或查看长期任务目标",
        zhToken = "目标",
        glyph = ComposerSvgGlyph.GOAL,
        defaultInputHint = "[<目标内容>|clear|edit <内容>|pause|resume]",
        defaultAttachments = true,
    ),
    "plan" to BuiltinSlashMeta(
        label = "计划",
        description = "进入或退出计划模式",
        zhToken = "计划",
        glyph = ComposerSvgGlyph.PLAN,
        defaultInputHint = "[off|任务说明]",
        defaultAttachments = true,
    ),
    "feedback" to BuiltinSlashMeta(
        label = "反馈",
        description = "发送关于当前会话的反馈",
        zhToken = "反馈",
        glyph = ComposerSvgGlyph.FEEDBACK,
        defaultInputHint = "<反馈内容>",
        openClientModal = true,
    ),
    "compact" to BuiltinSlashMeta("压缩", "压缩以上对话内容", "压缩", ComposerSvgGlyph.COMPACT),
    "permission" to BuiltinSlashMeta(
        label = "权限",
        description = "切换权限预设（沙箱模式与审批策略）",
        zhToken = "权限",
        glyph = ComposerSvgGlyph.PERMISSION,
        openClientModal = true,
    ),
    "model" to BuiltinSlashMeta("模型", "选择本会话使用的模型", "模型", ComposerSvgGlyph.MODEL, openClientModal = true),
    "export" to BuiltinSlashMeta("下载日志", "将当前会话内容导出为 ZIP", "导出", ComposerSvgGlyph.EXPORT),
)

private val BUILTIN_ZH_TO_CANONICAL = mapOf(
    "文件" to "file",
    "目标" to "goal",
    "计划" to "plan",
    "反馈" to "feedback",
    "压缩" to "compact",
    "权限" to "permission",
    "模型" to "model",
    "下载日志" to "export",
    "导出" to "export",
)

/**
 * 合并服务端 `commands/list` 目录与 DSH 官方内置 `/` 项，按截图与官方 `presentation.ts` 顺序分组并过滤。
 */
internal fun buildSlashMenuEntries(
    hostCommands: List<LiveSession.SlashCommandOption>,
    skills: List<LiveSession.SkillOption> = emptyList(),
    query: String,
    isLeading: Boolean = true,
): List<SlashCommandDescriptor> {
    val hostByName = hostCommands.associateBy { it.name }
    val allMap = LinkedHashMap<String, SlashCommandDescriptor>()

    fun addItem(name: String, section: SlashSection, hostOpt: LiveSession.SlashCommandOption?) {
        val meta = BUILTIN_SLASH_META[name]
        val desc = meta?.description ?: hostOpt?.description.orEmpty()
        allMap[name] = SlashCommandDescriptor(
            name = name,
            label = meta?.label ?: name,
            description = desc,
            section = section,
            glyph = meta?.glyph ?: ComposerSvgGlyph.COMMAND,
            zhToken = meta?.zhToken ?: name,
            inputHint = hostOpt?.inputHint ?: meta?.defaultInputHint,
            supportsAttachments = hostOpt?.supportsAttachments ?: meta?.defaultAttachments ?: false,
            openClientModal = meta?.openClientModal ?: false,
        )
    }

    // 1. 「添加」分区：file, goal, plan, feedback
    for (name in OFFICIAL_ADD_ORDER) {
        addItem(name, SlashSection.ADD, hostByName[name])
    }
    // 2. 「指令」分区：compact, permission, model, export（若未连接到服务端，也保留完整内置指令，export 仅在服务端声明或默认列出时展示）
    for (name in OFFICIAL_COMMANDS_ORDER) {
        if (name == "export" && hostCommands.isNotEmpty() && !hostByName.containsKey("export")) continue
        if (name == "export" && hostCommands.isEmpty()) continue
        addItem(name, SlashSection.COMMANDS, hostByName[name])
    }
    // 3. 服务端额外插件命令全部归入「指令」末尾（保持服务端返回顺序：官方列表按名字排序）
    val known = OFFICIAL_ADD_ORDER.toSet() + OFFICIAL_COMMANDS_ORDER.toSet()
    for (cmd in hostCommands) {
        if (cmd.name !in known) {
            addItem(cmd.name, SlashSection.COMMANDS, cmd)
        }
    }
    // 4. 「技能」分区：官方 `/` 浮层的第二个来源（dsh-client-ui-skill，order=2），
    //    名称与描述原样来自 `skills/list`；非模型可调用的标「仅用户」。
    for (skill in skills) {
        if (skill.name in allMap || skill.name in known) continue
        allMap[skill.name] = SlashCommandDescriptor(
            name = skill.name,
            label = skill.name,
            description = if (skill.modelInvocable) skill.description else "仅用户 · ${skill.description}",
            section = SlashSection.SKILLS,
            glyph = ComposerSvgGlyph.COMMAND,
            zhToken = skill.name,
            inputHint = null,
            supportsAttachments = true,
            openClientModal = false,
            kind = SlashEntryKind.SKILL,
        )
    }

    // 非行首（`/a b` 已经带参数）时只保留不需要输入参数的条目，避免误点补全把参数打乱
    val visible = allMap.values.filter { isLeading || (it.inputHint == null && it.kind == SlashEntryKind.COMMAND) }
    val q = query.trim().lowercase()
    if (q.isEmpty()) return visible

    return visible
        .mapNotNull { item ->
            val n = item.name.lowercase()
            val l = item.label.lowercase()
            val z = item.zhToken.lowercase()
            val d = item.description.lowercase()
            val score = when {
                n == q || l == q || z == q -> 0
                n.startsWith(q) || l.startsWith(q) || z.startsWith(q) -> 1
                n.contains(q) || l.contains(q) || z.contains(q) -> 2
                d.contains(q) -> 3
                else -> return@mapNotNull null
            }
            score to item
        }
        .sortedBy { it.first }
        .map { it.second }
}

/** 将 `/目标 xxx`、`/计划 off` 等中文斜杠指令映射为服务端规范指令名 `/goal xxx`、`/plan off`。 */
internal fun resolveCanonicalSlashCommand(
    rawLine: String,
    hostCommands: List<LiveSession.SlashCommandOption> = emptyList(),
): String {
    val trimmed = rawLine.trim()
    if (!trimmed.startsWith("/")) return trimmed
    val ws = trimmed.indexOfFirst { it.isWhitespace() }
    val token = if (ws < 0) trimmed.substring(1) else trimmed.substring(1, ws)
    val rest = if (ws < 0) "" else trimmed.substring(ws)
    val exactHost = hostCommands.firstOrNull { it.name == token }?.name
    val canonical = exactHost ?: BUILTIN_ZH_TO_CANONICAL[token] ?: token
    return "/$canonical$rest"
}

/**
 * 官方 `/` 指令浮层（锚定在输入框上方，精确还原官方「添加」/「指令」分段卡片）。
 */
@Composable
internal fun SlashCommandPopup(
    visible: Boolean,
    entries: List<SlashCommandDescriptor>,
    isLight: Boolean,
    onSelect: (SlashCommandDescriptor) -> Unit,
    modifier: Modifier = Modifier,
) {
    val panelBg = if (isLight) Color(0xFFFFFFFF) else SurfaceWhite
    val panelBorder = if (isLight) Color(0xFFE4E7EC) else Color.White.copy(alpha = 0.09f)
    val sectionColor = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val activeRowBg = if (isLight) Color(0xFFF3F5F8) else Color.White.copy(alpha = 0.08f)
    val titleColor = TextWhite
    val aliasColor = TextGray
    val descColor = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val shadowColor = if (isLight) Color(0xFF0F172A).copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.45f)

    AnimatedVisibility(
        visible = visible && entries.isNotEmpty(),
        enter = fadeIn(tween(150, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) +
            slideInVertically(tween(180, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) { it / 5 },
        exit = fadeOut(tween(120)) +
            slideOutVertically(tween(140)) { it / 6 },
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(18.dp)
        Surface(
            shape = shape,
            color = panelBg,
            border = BorderStroke(1.dp, panelBorder),
            modifier = Modifier
                .fillMaxWidth()
                .shadow(elevation = if (isLight) 10.dp else 14.dp, shape = shape, ambientColor = shadowColor, spotColor = shadowColor),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 316.dp)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                entries.forEachIndexed { idx, item ->
                    val prevSection = entries.getOrNull(idx - 1)?.section
                    if (item.section != prevSection) {
                        item(key = "section-${item.section.name}") {
                            if (idx > 0) Spacer(Modifier.height(6.dp))
                            Text(
                                text = item.section.title,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = sectionColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    item(key = "${item.section.name}-${item.name}") {
                        val highlighted = idx == 0
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .then(if (highlighted) Modifier.background(activeRowBg) else Modifier)
                                .clickable { onSelect(item) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            ComposerSvgIcon(
                                glyph = item.glyph,
                                tint = titleColor.copy(alpha = 0.88f),
                                size = 17.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = item.label,
                                color = titleColor,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                            if (!item.label.equals(item.name, ignoreCase = true)) {
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = item.name,
                                    color = aliasColor,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            if (item.description.isNotBlank()) {
                                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                    Text(
                                        text = item.description,
                                        color = descColor,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val FEEDBACK_CATEGORIES = listOf(
    "task-result" to "任务结果",
    "instruction-following" to "指令遵循",
    "product-interaction" to "交互体验",
    "service-stability" to "服务稳定性",
    "resource-cost" to "额度与消耗",
    "security-privacy-permission" to "安全与权限",
    "other" to "其他",
)

/** 官方 `/feedback` 会话反馈弹窗（对齐 `dsh-client-ui-message-feedback`）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionFeedbackDialog(
    onSubmit: (category: String, note: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var category by remember { mutableStateOf("task-result") }
    var note by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        titleContentColor = TextWhite,
        textContentColor = TextWhite,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ComposerSvgIcon(ComposerSvgGlyph.FEEDBACK, tint = LinkBlue, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text("发送会话反馈", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FEEDBACK_CATEGORIES.forEach { (id, label) ->
                        val active = category == id
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) LinkBlue else ChipBg,
                            border = BorderStroke(1.dp, if (active) LinkBlue else BorderLight),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { category = id },
                        ) {
                            Text(
                                text = label,
                                color = if (active) Color.White else TextWhite,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    minLines = 3,
                    maxLines = 6,
                    placeholder = { Text("描述本次会话的问题或改进建议…", color = TextGray, fontSize = 13.5.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextWhite,
                        unfocusedTextColor = TextWhite,
                        focusedBorderColor = LinkBlue,
                        unfocusedBorderColor = BorderLight,
                        cursorColor = LinkBlue,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(category, note) },
                enabled = note.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
            ) {
                Text("提交反馈", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = TextGray)
            }
        },
    )
}

/**
 * 群聊 @提及抽屉：输入 @ 时向上展开，列出该群所有 BOT（头像 + 名字 + 角色），
 * 点选后由调用方把 @名字 填进输入框。与斜杠指令菜单同一套视觉语言。
 */
@Composable
internal fun MentionMemberPopup(
    visible: Boolean,
    entries: List<MentionCandidate>,
    isLight: Boolean,
    onSelect: (MentionCandidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val panelBg = if (isLight) Color(0xFFFFFFFF) else SurfaceWhite
    val panelBorder = if (isLight) Color(0xFFE4E7EC) else Color.White.copy(alpha = 0.09f)
    val activeRowBg = if (isLight) Color(0xFFF3F5F8) else Color.White.copy(alpha = 0.08f)
    val titleColor = TextWhite
    val roleColor = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val headerColor = if (isLight) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val shadowColor = if (isLight) Color(0xFF0F172A).copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.45f)

    AnimatedVisibility(
        visible = visible && entries.isNotEmpty(),
        enter = fadeIn(tween(150, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) +
            slideInVertically(tween(180, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) { it / 5 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 6 },
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(18.dp)
        Surface(
            shape = shape,
            color = panelBg,
            border = BorderStroke(1.dp, panelBorder),
            modifier = Modifier
                .fillMaxWidth()
                .shadow(elevation = if (isLight) 10.dp else 14.dp, shape = shape, ambientColor = shadowColor, spotColor = shadowColor),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 316.dp)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "群成员 · 选择要提及的 BOT",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = headerColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(entries, key = { it.id }) { member ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelect(member) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(LinkBlue.copy(alpha = if (isLight) 0.14f else 0.24f)),
                            ) {
                                if (member.avatarPrefs != null) {
                                    BotAvatarView(
                                        prefs = member.avatarPrefs!!,
                                        stateKey = "idle",
                                        animated = false,
                                        modifier = Modifier.size(26.dp),
                                    )
                                } else {
                                    Text(
                                        text = member.name.take(1).uppercase(),
                                        color = LinkBlue,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = member.name,
                                color = titleColor,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                            if (member.role.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = member.role,
                                    color = roleColor,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
