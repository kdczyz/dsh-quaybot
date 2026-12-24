package com.dsh.remote.ui.md

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.ui.screens.chat.DshTheme

/**
 * 轻量 Markdown 渲染（对齐 DSH 回复的编码格式）。
 *
 * 块级：ATX 标题(#~######)、围栏代码块(```lang)、无序/有序列表（支持一级缩进）、
 *      表格（| a | b |）、引用(>)、分隔线(---)、段落。
 * 行内：**粗体**、__粗体__、*斜体*、_斜体_、`行内代码`、~~删除线~~、[文字](链接)、自动链接。
 */
object MdBlocks {
    // ---- 预编译正则（曾经每次 parse 都 new Regex，是 ANR 的直接原因） ----
    private val RE_TABLE_SEP = Regex("^:?-{1,}:?$")
    private val RE_HR = Regex("^(-{3,}|\\*{3,}|_{3,})$")
    private val RE_BULLET = Regex("^[-*+]\\s+.*")
    private val RE_BULLET_INDENT = Regex("^\\s+[-*+]\\s+.*")
    private val RE_BULLET_STRIP = Regex("^[-*+]\\s+")
    private val RE_ORDERED = Regex("^\\d+[.)]\\s+.*")
    private val RE_ORDERED_STRIP = Regex("^\\d+[.)]\\s+")
    private val RE_ACCORDION_HEAD = Regex("^:::\\s*(details|accordion)\\s*.*", RegexOption.IGNORE_CASE)
    private val RE_ACCORDION_STRIP = Regex("^:::\\s*(details|accordion)\\s*", RegexOption.IGNORE_CASE)
    private val RE_TABLE_STREAM_SEP = Regex("\\|[\\s:|-]+\\|")

    data class Block(
        val kind: Kind,
        val text: String = "",
        val lang: String = "",
        val level: Int = 0,
        val items: List<String> = emptyList(),
        // 表格：(表头, 表体, 列对齐)
        val header: List<String> = emptyList(),
        val body: List<List<String>> = emptyList(),
        val aligns: List<Align> = emptyList(),
        // Callout：类型 + 标题（可选）+ 内容（text 字段复用）
        val callout: CalloutKind = CalloutKind.NOTE,
        // Accordion：summary 标题（text 复用为内容）
        val summary: String = "",
        // Accordion 默认是否展开
        val defaultOpen: Boolean = false,
    )

    enum class Kind {
        Heading, Paragraph, Code, BulletList, OrderedList, Table, Quote, Divider, Blank,
        Callout,     // > [!WARNING] 等告警框
        Accordion,   // <details><summary> 可折叠面板
        MathBlock,   // $$ ... $$ / \[ ... \]
        Image,       // 独占一行的 ![alt](path) / <img src="...">：由调用方决定是否内联渲染成缩略图
    }

    /** 告警框类型（GitHub Admonitions 语法）。 */
    enum class CalloutKind { NOTE, TIP, IMPORTANT, WARNING, CAUTION }

    /** GFM 表格列对齐（:--- / :---: / ---:）。 */
    enum class Align { Start, Center, End }

    /** 分隔行判定：| --- | :---: | ---: | */
    private fun isTableDelimiter(line: String): Boolean {
        val t = line.trim()
        if (!t.startsWith("|")) return false
        val cells = splitTableRow(t)
        if (cells.isEmpty()) return false
        return cells.all { it.isNotEmpty() && it.matches(RE_TABLE_SEP) }
    }

    /** 按 | 切分一行（支持 \| 转义），去掉首尾空单元。 */
    private fun splitTableRow(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|")) t = t.dropLast(1)
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '\\' && i + 1 < t.length && t[i + 1] == '|') { sb.append('|'); i += 2; continue }
            if (c == '|') { out += sb.toString().trim(); sb.clear(); i++; continue }
            sb.append(c); i++
        }
        out += sb.toString().trim()
        return out
    }

    private fun parseAligns(delimiterLine: String, cols: Int): List<Align> {
        val cells = splitTableRow(delimiterLine)
        return (0 until cols).map { c ->
            val cell = cells.getOrNull(c) ?: "---"
            when {
                cell.startsWith(":") && cell.endsWith(":") -> Align.Center
                cell.endsWith(":") -> Align.End
                else -> Align.Start
            }
        }
    }

    private val RE_CALLOUT = Regex("^>\\s*\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\\]", RegexOption.IGNORE_CASE)
    private val RE_SUMMARY_INLINE = Regex("<summary[^>]*>(.*?)</summary>", RegexOption.IGNORE_CASE)
    private val RE_IMAGE_LINE = Regex("""^!\[([^\]]*)\]\(\s*(?:<([^>\r\n]+)>|([^\s)\r\n]+))(?:\s+(?:"[^"]*"|'[^']*'))?\s*\)$""")
    private val RE_IMG_TAG_LINE = Regex("""^<img\b[^>]*?\bsrc\s*=\s*(?:"([^"]+)"|'([^']+)')[^>]*>$""", RegexOption.IGNORE_CASE)

    /**
     * 判断一行是不是「独占一行的图片引用」：`![alt](path "title")` 或 `<img src="...">`。
     * 返回 (alt, source)；不是独立图片行返回 null。
     *
     * 与正文里的行内语法区分开：只有独立成行的图片才在回复流里内联成缩略图，
     * 段落中间提到图片仍按原样走文本/链接，避免把句子拆断。
     */
    fun standaloneImageLine(rawLine: String): Pair<String, String>? {
        val line = rawLine.trim()
        if (line.isEmpty()) return null
        RE_IMAGE_LINE.matchEntire(line)?.let { m ->
            val alt = m.groupValues[1]
            val src = m.groupValues[2].ifBlank { m.groupValues[3] }
            if (src.isNotBlank()) return alt to src
        }
        RE_IMG_TAG_LINE.matchEntire(line)?.let { m ->
            val src = m.groupValues[1].ifBlank { m.groupValues[2] }
            if (src.isNotBlank()) return "" to src
        }
        return null
    }

    /** 整段文本里所有独占一行的图片引用（跳过围栏代码块）。供尾部引用图去重使用。 */
    fun standaloneImageLines(md: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var inFence = false
        for (raw in md.lineSequence()) {
            if (raw.trimStart().startsWith("```")) {
                inFence = !inFence
                continue
            }
            if (inFence) continue
            standaloneImageLine(raw)?.let { out += it }
        }
        return out
    }

    fun parse(md: String, streaming: Boolean = false, withImages: Boolean = false): List<Block> {
        // 注入上下文不属于对话内容：先剥离，围栏代码块内原样保留。
        val lines = InjectedContext.strip(md).split('\n')
        val out = mutableListOf<Block>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()

            // 围栏代码块
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim()
                val buf = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    buf.appendLine(lines[i]); i++
                }
                i++ // 跳过结束围栏
                out += Block(Kind.Code, buf.toString().trimEnd('\n'), lang)
                continue
            }
            // 独立成行的图片引用：交给调用方的 imageBlock 槽位渲染成缩略图（无槽位时按正文处理）
            if (withImages) {
                val img = standaloneImageLine(line)
                if (img != null) {
                    out += Block(Kind.Image, text = img.second, summary = img.first)
                    i++
                    continue
                }
            }
            // 可折叠面板：<details><summary>标题</summary> ... </details>
            if (trimmed.startsWith("<details")) {
                val open = trimmed.contains("open", ignoreCase = true)
                var summary = ""
                val body = StringBuilder()
                // 同行 summary
                val inlineSummary = RE_SUMMARY_INLINE.find(trimmed)
                if (inlineSummary != null) {
                    summary = inlineSummary.groupValues[1].trim()
                    val rest = trimmed.substringAfter("</summary>", "")
                    if (rest.contains("</details>", ignoreCase = true)) {
                        body.append(rest.substringBefore("</details>", "").trim())
                        i++
                        out += Block(Kind.Accordion, body.toString(), summary = summary, defaultOpen = open)
                        continue
                    } else if (rest.isNotBlank()) body.appendLine(rest.trim())
                    i++
                } else i++
                while (i < lines.size && !lines[i].contains("</details>", ignoreCase = true)) {
                    val l = lines[i]
                    val sm = RE_SUMMARY_INLINE.find(l)
                    if (sm != null) summary = sm.groupValues[1].trim()
                    else body.appendLine(l)
                    i++
                }
                // 结束行可能还有内容
                if (i < lines.size) {
                    val tail = lines[i].substringBefore("</details>", "").trim()
                    if (tail.isNotBlank()) body.appendLine(tail)
                    i++
                }
                out += Block(Kind.Accordion, body.toString().trimEnd('\n'), summary = summary.ifBlank { "详情" }, defaultOpen = open)
                continue
            }
            // 可折叠面板：:::details 标题 ... :::
            if (trimmed.matches(RE_ACCORDION_HEAD)) {
                val summary = trimmed.replaceFirst(RE_ACCORDION_STRIP, "").trim()
                i++
                val body = StringBuilder()
                while (i < lines.size && !lines[i].trimStart().startsWith(":::")) {
                    body.appendLine(lines[i]); i++
                }
                if (i < lines.size) i++
                out += Block(Kind.Accordion, body.toString().trimEnd('\n'), summary = summary.ifBlank { "详情" })
                continue
            }
            // 数学公式块：$$ ... $$ 或 \[ ... \]
            if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
                val (closeTok, openTok) = if (trimmed.startsWith("$$")) "$$" to "$$" else "\\]" to "\\["
                val buf = StringBuilder()
                var rest = trimmed.removePrefix(openTok)
                if (rest.contains(closeTok)) {
                    buf.append(rest.substringBefore(closeTok)); i++
                    out += Block(Kind.MathBlock, buf.toString().trim())
                    continue
                }
                if (rest.isNotBlank()) buf.appendLine(rest)
                i++
                while (i < lines.size && !lines[i].contains(closeTok)) { buf.appendLine(lines[i]); i++ }
                if (i < lines.size) {
                    buf.append(lines[i].substringBefore(closeTok).trimEnd())
                    i++
                }
                out += Block(Kind.MathBlock, buf.toString().trim())
                continue
            }
            // 标题
            if (trimmed.startsWith("#")) {
                val level = trimmed.takeWhile { it == '#' }.length
                if (level in 1..6 && (trimmed.length == level || trimmed[level] == ' ')) {
                    out += Block(Kind.Heading, trimmed.drop(level).trim(), level = level)
                    i++; continue
                }
            }
            // 分隔线
            if (trimmed.matches(RE_HR)) {
                out += Block(Kind.Divider); i++; continue
            }
            // GFM 表格：表头行 + 分隔行(| :--- | ---: |) + 表体行
            if (trimmed.startsWith("|")) {
                // 完整表格：表头 + 分隔行 + 数据行
                if (i + 1 < lines.size && isTableDelimiter(lines[i + 1])) {
                    val header = splitTableRow(lines[i])
                    val aligns = parseAligns(lines[i + 1], header.size)
                    i += 2
                    val body = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        body += splitTableRow(lines[i]); i++
                    }
                    out += Block(Kind.Table, header = header, body = body, aligns = aligns)
                    continue
                }
                // 流式中分隔行尚未到达：把连续的 | 行先按表格渲染（首行作表头）
                if (streaming) {
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        val r = lines[i].trim()
                        if (!r.matches(RE_TABLE_STREAM_SEP)) rows += splitTableRow(r)
                        i++
                    }
                    if (rows.isNotEmpty()) {
                        out += Block(
                            Kind.Table,
                            header = rows.first(),
                            body = rows.drop(1),
                            aligns = List(rows.first().size) { Align.Start },
                        )
                        continue
                    }
                }
            }
            // 告警框：> [!WARNING] / > [!TIP] ...
            if (trimmed.startsWith(">")) {
                val calloutMatch = RE_CALLOUT.find(trimmed)
                if (calloutMatch != null) {
                    val kind = runCatching {
                        CalloutKind.valueOf(calloutMatch.groupValues[1].uppercase())
                    }.getOrDefault(CalloutKind.NOTE)
                    i++
                    val buf = StringBuilder()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                        buf.appendLine(lines[i].trimStart().removePrefix(">").trim()); i++
                    }
                    out += Block(Kind.Callout, buf.toString().trimEnd('\n'), callout = kind)
                    continue
                }
            }
            // 引用
            if (trimmed.startsWith(">")) {
                val buf = StringBuilder()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    buf.appendLine(lines[i].trimStart().removePrefix(">").trim()); i++
                }
                out += Block(Kind.Quote, buf.toString().trimEnd('\n'))
                continue
            }
            // 无序列表
            if (trimmed.matches(RE_BULLET) || trimmed.matches(RE_BULLET_INDENT)) {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val t = lines[i].trimStart()
                    if (!(t.matches(RE_BULLET))) break
                    items += (if (lines[i].startsWith("  ") || lines[i].startsWith("\t")) "    " else "") +
                        t.replaceFirst(RE_BULLET_STRIP, "")
                    i++
                }
                out += Block(Kind.BulletList, items = items)
                continue
            }
            // 有序列表
            if (trimmed.matches(RE_ORDERED)) {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val t = lines[i].trimStart()
                    if (!t.matches(RE_ORDERED)) break
                    items += t.replaceFirst(RE_ORDERED_STRIP, "")
                    i++
                }
                out += Block(Kind.OrderedList, items = items)
                continue
            }
            if (trimmed.isEmpty()) { out += Block(Kind.Blank); i++; continue }
            // 段落（连续非空行合并）
            val buf = StringBuilder()
            while (i < lines.size && lines[i].trimStart().isNotEmpty() &&
                !lines[i].trimStart().startsWith("#") &&
                !lines[i].trimStart().startsWith("```") &&
                !lines[i].trimStart().startsWith("|") &&
                !lines[i].trimStart().startsWith(">") &&
                !lines[i].trimStart().matches(RE_BULLET) &&
                !lines[i].trimStart().matches(RE_ORDERED) &&
                !(withImages && standaloneImageLine(lines[i]) != null)
            ) {
                if (buf.isNotEmpty()) buf.append(' ')
                buf.append(lines[i].trim())
                i++
            }
            if (buf.isEmpty()) {
                // 兜底：当前行不被任何块级规则认领（如单行 "| a |"）→ 当普通段落消费掉，
                // 否则 while 不前进会造成死循环。
                out += Block(Kind.Paragraph, lines[i].trim())
                i++
            } else {
                out += Block(Kind.Paragraph, buf.toString())
            }
        }
        return out
    }
}

/** 会话内容正文字号与代码字号（由通用设置实时驱动，默认值兼容独立预览与测试）。 */
val LocalDshTextFontSizeSp = compositionLocalOf { 14f }
val LocalDshCodeFontSizeSp = compositionLocalOf { 12f }
val LocalDshFontFamily = compositionLocalOf<FontFamily> { FontFamily.SansSerif }
val LocalDshLetterSpacingSp = compositionLocalOf { 0f }
val LocalDshLineHeightMult = compositionLocalOf { 1.62f }

/** 自定义回复链接使用普通字符串注解，由 ClickableText 直接命中，不创建额外覆盖层。 */
const val MARKDOWN_LINK_TAG = "dsh_reply_link"

/** @提及的字符串注解 tag，item 为被 @ 的名字（不含 @），用于让渲染层注入 bot 形象。 */
const val MARKDOWN_MENTION_TAG = "dsh_mention"

/** 行内矢量图标的字符串注解 tag，item 为图标短码名（如 wave）。 */
const val MARKDOWN_ICON_TAG = "dsh_icon"

/** appendInlineContent 的 id 前缀；id 直接编码名字，同名提及可共用一份胶囊内容。 */
private const val MENTION_CONTENT_PREFIX = "mention:"

/**
 * @提及胶囊里「@ 前面」的 bot 形象插槽：按被 @ 的名字渲染头像。
 * 用 CompositionLocal 注入，保持 md 层不依赖 chat 层；聊天层传入 BotAvatarView，其余场景默认空（只显示 @名字）。
 */
val LocalMentionAvatarSlot = compositionLocalOf<(@Composable (name: String) -> Unit)?> { null }

/** @提及胶囊的荧光基色；聊天层按主题注入，默认青蓝。 */
val LocalMentionTint = compositionLocalOf<Color> { Color(0xFF22D3EE) }

/** 判断一个字符能否作为 @提及名字的一部分（中英文/数字/下划线/连字符）。 */
private fun isMentionNameChar(c: Char): Boolean =
    c == '_' || c == '-' || Character.isLetterOrDigit(c)

/** 行内 Markdown → AnnotatedString。 */
fun inlineMarkdown(
    src: String,
    codeBg: Color,
    linkColor: Color,
    codeTextColor: Color = Color.Unspecified,
    inlineCodeSizeSp: Float = 13f,
    onLinkClick: ((String) -> Unit)? = null,
): AnnotatedString = buildAnnotatedString {
    val text = src
    var i = 0
    val plain = StringBuilder()

    fun flush() { if (plain.isNotEmpty()) { append(plain.toString()); plain.clear() } }

    while (i < text.length) {
        // 行内代码
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                flush()
                val code = text.substring(i + 1, end)
                // 路径形的行内代码引用（如 `dist/app.apk`、`.fix-backups/20261202-x/`）
                // 与蓝色链接走同一条打开/下载链路；普通代码（SHA、符号名）保持惰性。
                val linkable = onLinkClick != null && isClickableReplyToken(code)
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        fontSize = inlineCodeSizeSp.sp,
                        color = if (linkable) linkColor else codeTextColor,
                        textDecoration = if (linkable) TextDecoration.Underline else null,
                    )
                )
                val codeStart = length
                append(" $code ")
                if (linkable) addStringAnnotation(MARKDOWN_LINK_TAG, code, codeStart, length)
                pop()
                i = end + 1; continue
            }
        }
        // 粗体 **x** 或 __x__
        if (i + 1 < text.length && (text.startsWith("**", i) || text.startsWith("__", i))) {
            val mark = text.substring(i, i + 2)
            val end = text.indexOf(mark, i + 2)
            if (end > i + 2) {
                flush()
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(inlineMarkdown(text.substring(i + 2, end), codeBg, linkColor, codeTextColor, onLinkClick = onLinkClick))
                pop()
                i = end + 2; continue
            }
        }
        // 删除线 ~~x~~
        if (text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                flush()
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                append(text.substring(i + 2, end)); pop()
                i = end + 2; continue
            }
        }
        // 斜体 *x* 或 _x_
        if ((text[i] == '*' || text[i] == '_') && i + 1 < text.length && text[i + 1] != text[i]) {
            val mark = text[i]
            val end = text.indexOf(mark, i + 1)
            if (end > i + 1 && end - i < 200) {
                flush()
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(text.substring(i + 1, end)); pop()
                i = end + 1; continue
            }
        }
        // 链接 [t](u)，同时支持 CommonMark 的 [t](<带空格路径>)
        if (text[i] == '[') {
            val rb = text.indexOf(']', i + 1)
            if (rb > 0 && rb + 1 < text.length && text[rb + 1] == '(') {
                val angleWrapped = rb + 2 < text.length && text[rb + 2] == '<'
                val angleEnd = if (angleWrapped) text.indexOf('>', rb + 3) else -1
                val rp = if (angleWrapped && angleEnd > rb + 2) {
                    text.indexOf(')', angleEnd + 1)
                } else {
                    var depth = 1
                    var pos = rb + 2
                    var close = -1
                    while (pos < text.length) {
                        when (text[pos]) {
                            '\\' -> pos++
                            '(' -> depth++
                            ')' -> {
                                depth--
                                if (depth == 0) {
                                    close = pos
                                    break
                                }
                            }
                        }
                        pos++
                    }
                    close
                }
                if (rp > rb) {
                    flush()
                    val label = text.substring(i + 1, rb)
                    val url = if (angleWrapped && angleEnd in (rb + 3) until rp) {
                        text.substring(rb + 3, angleEnd)
                    } else {
                        text.substring(rb + 2, rp)
                    }
                    val clickable = onLinkClick != null
                    val web = url.startsWith("http://") || url.startsWith("https://")
                    if (clickable) {
                        val start = length
                        pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                        append(label)
                        pop()
                        addStringAnnotation(MARKDOWN_LINK_TAG, url, start, length)
                    } else {
                        if (web) pushLink(androidx.compose.ui.text.LinkAnnotation.Url(url))
                        pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                        append(label)
                        pop()
                        if (web) pop()
                    }
                    i = rp + 1; continue
                }
            }
        }
        // 行内矢量图标短码 :icon(name): —— bot 用它代替 emoji，App 画成 SVG 风格矢量图标。
        if (text[i] == ':' && text.startsWith(":icon(", i)) {
            val end = text.indexOf("):", i + 6)
            if (end > i + 6) {
                val name = text.substring(i + 6, end)
                if (EmojiSvgIcons.has(name)) {
                    flush()
                    val code = name.lowercase()
                    val start = length
                    appendInlineContent(emojiSvgContentId(code), ":$name:")
                    addStringAnnotation(MARKDOWN_ICON_TAG, code, start, length)
                    i = end + 2; continue
                }
            }
        }
        // @提及：@名字（中英文/数字/下划线/连字符）整体作为一个内联胶囊渲染。
        // 胶囊内含 bot 形象 + @名字 + 荧光底色，由渲染层的 inlineContent 实现，保证圆角/内边距可控。
        // 邮箱（a@b.com）不命中：要求 @ 前一字符不是字母/数字。
        if (text[i] == '@' && i + 1 < text.length && isMentionNameChar(text[i + 1])) {
            val prevIsWord = i > 0 && isMentionNameChar(text[i - 1])
            if (!prevIsWord) {
                var j = i + 1
                while (j < text.length && isMentionNameChar(text[j])) j++
                val name = text.substring(i + 1, j)
                if (name.isNotBlank()) {
                    flush()
                    val start = length
                    appendInlineContent(MENTION_CONTENT_PREFIX + name, "@$name")
                    addStringAnnotation(MARKDOWN_MENTION_TAG, name, start, length)
                    i = j; continue
                }
            }
        }
        plain.append(text[i]); i++
    }
    flush()
}

/** 取出一段文本里所有 @提及名字（去重、保持顺序），供渲染层判断是否需要注入头像插槽。 */
fun mentionNamesIn(text: String): List<String> {
    val out = LinkedHashSet<String>()
    var i = 0
    while (i < text.length) {
        if (text[i] == '@' && i + 1 < text.length && isMentionNameChar(text[i + 1])) {
            val prevIsWord = i > 0 && isMentionNameChar(text[i - 1])
            if (!prevIsWord) {
                var j = i + 1
                while (j < text.length && isMentionNameChar(text[j])) j++
                out += text.substring(i + 1, j)
                i = j; continue
            }
        }
        i++
    }
    return out.toList()
}

/** ClickableText 把实际命中的字符下标传到这里，再分派给文件或外部浏览器流程。 */
fun dispatchMarkdownLinkAt(
    text: AnnotatedString,
    offset: Int,
    onLinkClick: (String) -> Unit,
): Boolean {
    if (offset < 0 || offset > text.length) return false
    val exact = text.getStringAnnotations(MARKDOWN_LINK_TAG, offset, offset)
        .firstOrNull()
    if (exact != null) {
        onLinkClick(exact.item)
        return true
    }
    // 真机兜底：手指落点常差 1-2 个字符（点击在链接边缘/紧邻标点上）。
    // 同一行内最近的链接注解按字符距离接管，超过 2 字符仍视为未点中链接。
    val nearest = text.getStringAnnotations(MARKDOWN_LINK_TAG, 0, text.length)
        .filter { lineIndexOf(text, it.start) == lineIndexOf(text, offset) }
        .minByOrNull { annotationDistance(it, offset) }
        ?.takeIf { annotationDistance(it, offset) <= 2 }
        ?: return false
    onLinkClick(nearest.item)
    return true
}

/** 注解区间到命中点的字符距离（区间外为边界差，区间内为 0）。 */
private fun annotationDistance(annotation: androidx.compose.ui.text.AnnotatedString.Range<String>, offset: Int): Int =
    when {
        offset < annotation.start -> annotation.start - offset
        offset > annotation.end -> offset - annotation.end
        else -> 0
    }

/** 文本下标所在行号（以 '\n' 计），用于把容错限制在链接所在行内。 */
private fun lineIndexOf(text: AnnotatedString, index: Int): Int {
    var line = 0
    for (i in 0 until index.coerceAtMost(text.length)) {
        if (text[i] == '\n') line += 1
    }
    return line
}

/**
 * 行内代码引用是否按「可打开目标」处理：与回复链接同一套判定 ——
 * 外部链接（http/https/mailto/tel），或形如宿主机路径的 token
 * （含 `/`，或以 `.扩展名` 结尾且不含空白）。纯代码（SHA、`:app:task`、符号名）不算。
 */
internal fun isClickableReplyToken(value: String): Boolean {
    val v = value.trim()
    if (v.isEmpty() || v.contains(' ') || v.contains('\n')) return false
    val external = v.startsWith("http://", ignoreCase = true) ||
        v.startsWith("https://", ignoreCase = true) ||
        v.startsWith("mailto:", ignoreCase = true) ||
        v.startsWith("tel:", ignoreCase = true)
    if (external) return true
    if (v.length >= 2 && v[0].isLetter() && v[1] == ':') return false // Windows 盘符交给上层路径逻辑，此处仅拦 scheme 形
    if (v.contains('/')) return true
    if (v.startsWith("dsh-resource://file/") || v.startsWith("file://")) return true
    return v.matches(Regex(".*\\.[A-Za-z0-9]{1,8}"))
}

/**
 * 正文行内文字：统一用 [androidx.compose.foundation.text.BasicText] 渲染。
 *
 * 这段曾经在「含链接」时退化成 DisableSelection + ClickableText：结果整段无法选中，
 * 且 ClickableText 每次重组都要重建 gesturing/measure，长回复跨多块时选中拖动非常卡。
 * 现在只用一个 BasicText：文字选择交给外层 SelectionContainer（原生、整段可选，链接文字同样可选），
 * 链接点击用 detectTapGestures 的 onTap（只有真正的点按、不是拖选）按字符坐标命中注解后分派。
 * onTap 与长按拖选由手势库天然互斥，不再互相抢事件。
 */
@Composable
private fun MarkdownInlineText(
    text: AnnotatedString,
    onLinkClick: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight? = null,
    letterSpacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: androidx.compose.ui.text.style.TextOverflow = androidx.compose.ui.text.style.TextOverflow.Clip,
) {
    val hasCustomLinks = onLinkClick != null &&
        text.getStringAnnotations(MARKDOWN_LINK_TAG, 0, text.length).isNotEmpty()
    // 布局结果用于把点击像素坐标换算成字符下标；用 mutableStateOf 触发重组，
    // 但只在布局真正变化时更新（文本不变时不重算），不承担每次流式帧的开销。
    var layoutResult by remember(text) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val style = LocalTextStyle.current.copy(
        color = if (color != Color.Unspecified) color else LocalContentColor.current,
        fontSize = fontSize,
        fontFamily = fontFamily,
        // 暗底光渗让同样字重显粗 10%~15%：暗色下统一减一档（Medium→Normal, SemiBold→Medium, Bold→SemiBold）。
        fontWeight = adjustWeightForDark(fontWeight),
        letterSpacing = letterSpacing,
        lineHeight = lineHeight,
        textAlign = textAlign ?: androidx.compose.ui.text.style.TextAlign.Unspecified,
    )
    val linkHandler = onLinkClick?.takeIf { hasCustomLinks }
    val linkModifier = if (linkHandler != null) {
        Modifier.pointerInput(linkHandler, text) {
            detectTapGestures { pos ->
                val offset = layoutResult?.getOffsetForPosition(pos) ?: return@detectTapGestures
                dispatchMarkdownLinkAt(text, offset, linkHandler)
            }
        }
    } else Modifier

    // @提及胶囊：把每个 mention 的 placeholder 映射成「bot 形象 + @名字 + 荧光底」的圆角胶囊。
    // 只在本文本含 @占位时才构建，零提及场景无任何额外开销。
    val avatarSlot = LocalMentionAvatarSlot.current
    val mentionTint = LocalMentionTint.current
    val mentionNames = remember(text) {
        text.getStringAnnotations(MARKDOWN_MENTION_TAG, 0, text.length).map { it.item }.distinct()
    }
    val iconCodes = remember(text) {
        text.getStringAnnotations(MARKDOWN_ICON_TAG, 0, text.length).map { it.item }.distinct()
    }
    val inlineContents = remember(text, avatarSlot, mentionTint, style.fontSize, iconCodes) {
        val map = mutableMapOf<String, InlineTextContent>()
        mentionNames.forEach { name ->
            map[MENTION_CONTENT_PREFIX + name] = MentionCapsuleInlineContent(
                name = name,
                avatarSlot = avatarSlot,
                tint = mentionTint,
                fontSize = style.fontSize,
            )
        }
        iconCodes.forEach { code ->
            map[emojiSvgContentId(code)] = EmojiSvgInlineContent(code, style.fontSize)
        }
        map
    }
    androidx.compose.foundation.text.BasicText(
        text = text,
        modifier = modifier.then(linkModifier),
        style = style,
        onTextLayout = { layoutResult = it },
        maxLines = maxLines,
        overflow = overflow,
        inlineContent = inlineContents,
    )
}

/**
 * 单个 @提及胶囊：[@ 前的 bot 形象] + @名字，荧光底色圆角胶囊。
 * 用 InlineTextContent 嵌入文字基线，随正文一起换行/选中，不额外占用消息布局。
 */
private fun MentionCapsuleInlineContent(
    name: String,
    avatarSlot: (@Composable (String) -> Unit)?,
    tint: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
): InlineTextContent {
    val sizeSp = if (fontSize.isSp) fontSize.value else 14f
    // 胶囊字号与正文完全一致（fontSize 即正文 bodySp），这里只负责把占位盒撑到足够大，
    // 避免 @名字 被裁。按偏宽的字体度量估算：CJK 1.15em、ASCII 0.68em、其它 1.0em，
    // 再留 8sp 边距；宁可略宽也不能裁字。
    val label = "@$name"
    val textWidthSp = label.sumOf { c ->
        val per = when {
            c.code < 128 && Character.isLetterOrDigit(c) -> 0.68
            c.code < 128 -> 0.62
            else -> 1.15
        }
        per * sizeSp
    }.toFloat()
    val hasAvatar = avatarSlot != null
    val avatarWidthSp = if (hasAvatar) 14f else 0f
    val gapSp = if (hasAvatar) 3f else 0f
    val padSp = 8f
    val capsuleWidthSp = textWidthSp + avatarWidthSp + gapSp + padSp * 2
    // 高度按正文行高给足（1.9em），保证头像 + 同号字不被上下裁切。
    val capsuleHeightSp = sizeSp * 1.9f
    return InlineTextContent(
        placeholder = Placeholder(
            width = capsuleWidthSp.sp,
            height = capsuleHeightSp.sp,
            placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
        ),
        children = {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(50))
                    .background(tint.copy(alpha = 0.22f))
                    .padding(horizontal = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (hasAvatar) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(14.dp)) {
                        avatarSlot!!(name)
                    }
                    Spacer(Modifier.width(3.dp))
                }
                Text(
                    text = label,
                    color = tint,
                    fontSize = fontSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        },
    )
}

/** 单个行内矢量图标占位：随正文基线缩放，替代 emoji 显示。 */
private fun EmojiSvgInlineContent(
    code: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
): InlineTextContent {
    val sizeSp = (if (fontSize.isSp) fontSize.value else 14f) * 1.15f
    return InlineTextContent(
        placeholder = Placeholder(
            width = sizeSp.sp,
            height = sizeSp.sp,
            placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
        ),
        children = {
            EmojiSvgInlineIcon(code, fontSize)
        },
    )
}

@Composable
fun MarkdownBody(
    md: String,
    modifier: Modifier = Modifier,
    maxBlocks: Int = 200,
    streaming: Boolean = false,
    onLinkClick: ((String) -> Unit)? = null,
    /**
     * 独占一行的图片引用槽位：传入后 `![alt](path)` / `<img src>` 在原位置渲染，
     * 由调用方决定缩略尺寸与点击放大；不传时保持原来的文本渲染。
     */
    imageBlock: (@Composable (alt: String, source: String) -> Unit)? = null,
    /**
     * 宽度策略：默认 false（根 Column fillMaxWidth，铺满父容器，用于回复正文等场景）。
     * true 时根 Column 按内容宽度包裹（wrapContentWidth），用于发送气泡这类「气泡长度随内容变化」的场景。
     * 块级元素（代码块 / 表格 / 分割线）内部仍按自身需要占宽，气泡还有 widthIn(max=) 上限兜底。
     */
    wrapWidth: Boolean = false,
) {
    // 流式文本每帧都变，走缓存会持续 churn（每次新 key）→ 直接解析
    // streaming=true 时表格解析容忍缺失的分隔行，边收边渲染成表格
    val withImages = imageBlock != null
    val allBlocks = if (streaming) {
        androidx.compose.runtime.remember(md, withImages) { MdBlocks.parse(md, streaming = true, withImages = withImages) }
    } else {
        rememberMdBlocks(md, withImages)
    }
    // 超长消息只渲染前 maxBlocks 块（避免单条消息块数过多拖垮测量）
    val blocks = if (allBlocks.size <= maxBlocks) allBlocks else allBlocks.take(maxBlocks)
    val lightBg = isLightBackground(MaterialTheme.colorScheme.onSurface)
    val codeBg = if (lightBg) Color(0xFFE6E9EF) else MaterialTheme.colorScheme.surface
    val codeTextColor = MaterialTheme.colorScheme.onSurface
    val linkColor = if (lightBg) Color(0xFF0A7CFF) else MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val bodySp = LocalDshTextFontSizeSp.current
    val inlineCodeSp = LocalDshCodeFontSizeSp.current.coerceIn(10f, 20f)
    val letterSp = LocalDshLetterSpacingSp.current
    val bodyLineSp = (bodySp * LocalDshLineHeightMult.current).coerceAtLeast(bodySp + 6f)
    val fontFam = LocalDshFontFamily.current

    val rootWidthModifier = if (wrapWidth) Modifier.wrapContentWidth() else Modifier.fillMaxWidth()
    Column(rootWidthModifier.then(modifier)) {
        blocks.forEachIndexed { idx, b ->
            when (b.kind) {
                MdBlocks.Kind.Heading -> {
                    if (idx > 0) Spacer(Modifier.height(10.dp))
                    val hSp = when (b.level) {
                        1 -> bodySp + 6f
                        2 -> bodySp + 3.5f
                        3 -> bodySp + 1.5f
                        else -> bodySp + 0.5f
                    }
                    val rendered = remember(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                        inlineMarkdown(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick)
                    }
                    MarkdownInlineText(
                        text = rendered,
                        onLinkClick = onLinkClick,
                        fontWeight = FontWeight.Bold,
                        fontFamily = fontFam,
                        fontSize = hSp.sp,
                        letterSpacing = letterSp.sp,
                        lineHeight = (hSp * 1.38f).sp,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                MdBlocks.Kind.Paragraph -> {
                    val rendered = remember(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                        inlineMarkdown(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick)
                    }
                    MarkdownInlineText(
                        text = rendered,
                        onLinkClick = onLinkClick,
                        fontFamily = fontFam,
                        fontSize = bodySp.sp,
                        letterSpacing = letterSp.sp,
                        lineHeight = bodyLineSp.sp,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                MdBlocks.Kind.Code -> CodeCard(b.lang, b.text)
                MdBlocks.Kind.BulletList -> Column(Modifier.padding(vertical = 2.dp)) {
                    val renderedItems = remember(b.items, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                        b.items.map { inlineMarkdown(it.trim(), codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) }
                    }
                    renderedItems.forEach { rendered ->
                        Row(Modifier.padding(bottom = 3.dp)) {
                            Text("•", fontFamily = fontFam, fontSize = bodySp.sp, lineHeight = bodyLineSp.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 10.dp))
                            MarkdownInlineText(
                                text = rendered,
                                onLinkClick = onLinkClick,
                                fontFamily = fontFam,
                                fontSize = bodySp.sp,
                                letterSpacing = letterSp.sp,
                                lineHeight = bodyLineSp.sp,
                            )
                        }
                    }
                }
                MdBlocks.Kind.OrderedList -> Column(Modifier.padding(vertical = 2.dp)) {
                    val renderedItems = remember(b.items, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                        b.items.map { inlineMarkdown(it, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) }
                    }
                    renderedItems.forEachIndexed { n, rendered ->
                        Row(Modifier.padding(bottom = 3.dp)) {
                            Text("${n + 1}.", fontFamily = fontFam, fontSize = bodySp.sp, lineHeight = bodyLineSp.sp,
                                color = muted, modifier = Modifier.padding(end = 8.dp))
                            MarkdownInlineText(
                                text = rendered,
                                onLinkClick = onLinkClick,
                                fontFamily = fontFam,
                                fontSize = bodySp.sp,
                                letterSpacing = letterSp.sp,
                                lineHeight = bodyLineSp.sp,
                            )
                        }
                    }
                }
                MdBlocks.Kind.Table -> TableView(b.header, b.body, b.aligns, codeBg, linkColor, onLinkClick)
                MdBlocks.Kind.Callout -> CalloutView(b.callout, b.text, codeBg, linkColor, onLinkClick)
                MdBlocks.Kind.Accordion -> AccordionView(b.summary, b.text, b.defaultOpen, onLinkClick)
                MdBlocks.Kind.MathBlock -> MathView(b.text)
                MdBlocks.Kind.Image -> {
                    val slot = imageBlock
                    if (slot != null) {
                        slot(b.summary, b.text)
                    } else {
                        val rendered = remember(b.summary, b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                            inlineMarkdown("![${b.summary}](${b.text})", codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick)
                        }
                        MarkdownInlineText(
                            text = rendered,
                            onLinkClick = onLinkClick,
                            fontFamily = fontFam,
                            fontSize = bodySp.sp,
                            letterSpacing = letterSp.sp,
                            lineHeight = bodyLineSp.sp,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                }
                MdBlocks.Kind.Quote -> Row(Modifier.height(IntrinsicSize.Min).padding(vertical = 4.dp)) {
                    val rendered = remember(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
                        inlineMarkdown(b.text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick)
                    }
                    Box(
                        Modifier.width(3.dp).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(2.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    MarkdownInlineText(
                        text = rendered,
                        onLinkClick = onLinkClick,
                        fontFamily = fontFam,
                        fontSize = (bodySp - 1f).coerceAtLeast(10f).sp,
                        letterSpacing = letterSp.sp,
                        lineHeight = ((bodySp - 1f).coerceAtLeast(10f) * LocalDshLineHeightMult.current).sp,
                        color = muted,
                    )
                }
                MdBlocks.Kind.Divider -> {
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Spacer(Modifier.height(6.dp))
                }
                MdBlocks.Kind.Blank -> Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/**
 * 流式回复正文（匀速吐字版）。
 *
 * 核心纪律：流式期间**不**对每个 token 做 Markdown 解析/全量重排。
 * - 稳定前缀（段落边界之前）：走 [MarkdownBody] 的 LRU 缓存，文本不变时 Compose 直接跳过重组。
 * - 活跃尾段：纯文本追加重排，使用 [inlineMarkdown] 只处理行内样式与链接，**不**做块级 Markdown 解析；
 *   每来一帧用 120ms 的淡入 + 轻微上浮做「水墨晕染」入场，相邻帧天然错开（帧间 16ms 递进）。
 * - 回答落定（streaming=false）：调用方切到完整 [MarkdownBlock]，**一次**全量渲染块级结构。
 *
 * 这一段是「渲染得不匀」的修复点：旧实现对活跃尾段每 token 都 `MdBlocks.parse(streaming=true)`，
 * 长回答越到后面每帧解析越重 → 掉帧顿挫。改为纯文本追加后，每帧成本与总长度无关。
 *
 * @param stablePrefix 稳定切点（字符下标，开发层用 streamingStablePrefix 算出）。
 */
@Composable
fun StreamingMarkdownBody(
    md: String,
    stablePrefix: Int,
    modifier: Modifier = Modifier,
    onLinkClick: ((String) -> Unit)? = null,
    imageBlock: (@Composable (alt: String, source: String) -> Unit)? = null,
) {
    val cut = stablePrefix.coerceIn(0, md.length)
    val head = if (cut > 0) md.substring(0, cut) else ""
    val tail = if (cut < md.length) md.substring(cut) else ""
    Column(modifier.fillMaxWidth()) {
        if (head.isNotEmpty()) {
            MarkdownBody(md = head, onLinkClick = onLinkClick, imageBlock = imageBlock)
        }
        if (tail.isNotEmpty()) {
            // key 按文本长度：每吐一帧重建尾段动画（120ms 淡入 + 轻微上浮 = 水墨晕染）。
            // 节点数恒定为 1，不随回答长度增长。
            androidx.compose.runtime.key(tail.length) {
                StreamingTailText(text = tail, onLinkClick = onLinkClick)
            }
        }
    }
}

/**
 * 活跃尾段：纯文本 + 行内链接，带「水墨晕染」入场。
 *
 * - 不做块级 Markdown 解析（标题/列表/表格等结构等落定时一次渲染），每帧成本 O(尾部增量)。
 * - 入场动画：新内容整体 alpha 0→1、translateY 3dp→0，120ms，cubic-bezier(.16,1,.3,1)。
 *   这是 Compose 里对 CSS blur(6px)→0 的等价低成本实现：文字渲染不做逐字 blur（那会撑爆图层），
 *   用短促淡入 + 极小位移呈现同样的「晕开」质感；相邻帧因 16ms 依次触发自然错开约 30ms 的观感。
 * - 动画只作用于**整个尾段容器**，不是每个字一个 span；长回答 DOM/节点数恒定。
 */
@Composable
private fun StreamingTailText(
    text: String,
    onLinkClick: ((String) -> Unit)? = null,
) {
    val progress by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(durationMillis = 120, easing = InkEasing),
        label = "ink-reveal",
    )
    val lightBg = isLightBackground(MaterialTheme.colorScheme.onSurface)
    val codeBg = if (lightBg) Color(0xFFE6E9EF) else MaterialTheme.colorScheme.surface
    val linkColor = if (lightBg) Color(0xFF0A7CFF) else MaterialTheme.colorScheme.primary
    val inlineCodeSp = LocalDshCodeFontSizeSp.current.coerceIn(10f, 20f)
    val codeTextColor = MaterialTheme.colorScheme.onSurface
    val rendered = remember(text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick) {
        inlineMarkdown(text, codeBg, linkColor, codeTextColor, inlineCodeSp, onLinkClick)
    }
    val bodySp = LocalDshTextFontSizeSp.current
    val lineSp = (bodySp * LocalDshLineHeightMult.current).coerceAtLeast(bodySp + 6f)
    val offsetY = (3f * (1f - progress)).dp
    MarkdownInlineText(
        text = rendered,
        onLinkClick = onLinkClick,
        modifier = Modifier
            .graphicsLayer { alpha = 0.35f + 0.65f * progress; translationY = offsetY.toPx() },
        fontSize = bodySp.sp,
        fontFamily = LocalDshFontFamily.current,
        letterSpacing = LocalDshLetterSpacingSp.current.sp,
        lineHeight = lineSp.sp,
    )
}

/** cubic-bezier(.16,1,.3,1) 的等价实现（Android 端缓动：低起点快速爬升、末尾平稳收住）。 */
private val InkEasing: androidx.compose.animation.core.Easing =
    androidx.compose.animation.core.Easing { t ->
        val c = 1f - t
        1f - (c * c * c * c)
    }

/** 暗底减一档字重：抵消光渗导致的视觉偏粗（wght 500 在暗底显粗 ~10-15%）。 */
private fun adjustWeightForDark(w: FontWeight?): FontWeight? {
    if (w == null || DshTheme.isLight) return w
    return when (w.weight) {
        in 700..Int.MAX_VALUE -> FontWeight.SemiBold
        in 600..699 -> FontWeight.Medium
        in 500..599 -> FontWeight.Normal
        else -> w
    }
}

/** 解析结果 LRU 缓存（同一文本多次重组只解析一次；上限 60 篇，防内存膨胀）。 */
private object MdCache {
    private val map = object : LinkedHashMap<String, List<MdBlocks.Block>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MdBlocks.Block>>) = size > 60
    }
    /** 锁外解析，避免主线程长持锁（原实现在 synchronized 块内 parse → ANR）。 */
    fun get(md: String, withImages: Boolean): List<MdBlocks.Block> {
        val key = if (withImages) "img|$md" else "txt|$md"
        synchronized(map) { map[key] }?.let { return it }
        val parsed = MdBlocks.parse(md, withImages = withImages) // 锁外
        synchronized(map) { map.put(key, parsed) }
        return parsed
    }
}

@Composable
private fun rememberMdBlocks(md: String, withImages: Boolean): List<MdBlocks.Block> =
    androidx.compose.runtime.remember(md, withImages) { MdCache.get(md, withImages) }

/** 代码块：语言标签 + 语法高亮 / Diff 行着色 / Mermaid 图。 */
@Composable
private fun CodeCard(lang: String, code: String) {
    // Mermaid：文本 DSL → WebView 渲染流程图/时序图
    if (lang.equals("mermaid", ignoreCase = true)) {
        MermaidView(code)
        return
    }
    val isDiff = lang.equals("diff", ignoreCase = true) ||
        code.lineSequence().take(8).any { it.startsWith("@@") || it.startsWith("+++") || it.startsWith("---") }
    val lines = remember(code) { code.lines() }
    val scheme = MaterialTheme.colorScheme
    // diff 行文字色也按底色亮度分流（浅底用深绿/深红，深底用原来的亮绿/亮红）
    val lightBg = isLightBackground(scheme.onSurface)
    val cardBg = if (lightBg) Color.White else scheme.surface
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember(code) { mutableStateOf(false) }
    // 复制反馈：明确利落——scale 用短促 spring（不拖泥带水），与流式淡入的缓动刻意不同。
    val copyScale by animateFloatAsState(
        targetValue = if (copied) 1.06f else 1f,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.5f, stiffness = 600f
        ),
        label = "copy-pop",
    )
    val codeSp = LocalDshCodeFontSizeSp.current
    val codeLineSp = (codeSp * 1.5f).coerceAtLeast(codeSp + 4f)
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(cardBg)
            .then(if (lightBg) Modifier.border(1.dp, Color(0xFFE2E5EE), RoundedCornerShape(10.dp)) else Modifier)
    ) {
        // 顶部语言标签 + 行号统计 + 复制（不纳入长按选区）
        DisableSelection {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    lang.ifBlank { if (isDiff) "diff" else "text" },
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = scheme.primary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "${lines.size} 行",
                    fontSize = 11.sp,
                    // 计数数字锁等宽，代码块行数/计时变化时宽度不抖。
                    style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (copied) "✓ 已复制" else "复制",
                    fontSize = 11.sp,
                    color = if (copied) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier
                        .graphicsLayer { scaleX = copyScale; scaleY = copyScale }
                        .clickable {
                            clipboard.setText(AnnotatedString(code))
                            copied = true
                        },
                )
            }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
        Column(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp)
        ) {
            if (isDiff) {
                lines.forEachIndexed { idx, line ->
                    val diffColor = when {
                        line.startsWith("+") && !line.startsWith("+++") -> Color(0xFF2E7D32).copy(alpha = 0.22f)
                        line.startsWith("-") && !line.startsWith("---") -> Color(0xFFC62828).copy(alpha = 0.22f)
                        line.startsWith("@@") -> Color(0xFF1565C0).copy(alpha = 0.20f)
                        else -> Color.Transparent
                    }
                    Row(
                        Modifier.fillMaxWidth().background(diffColor)
                            .padding(horizontal = 10.dp, vertical = 1.dp),
                    ) {
                        DisableSelection {
                            Text(
                                "%3d".format(idx + 1),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 10.dp),
                            )
                        }
                        Text(
                            line,
                            fontSize = codeSp.sp,
                            lineHeight = codeLineSp.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when {
                                line.startsWith("+") && !line.startsWith("+++") -> if (lightBg) Color(0xFF2E7D32) else Color(0xFF81C784)
                                line.startsWith("-") && !line.startsWith("---") -> if (lightBg) Color(0xFFC62828) else Color(0xFFE57373)
                                else -> scheme.onSurface
                            },
                        )
                    }
                }
            } else {
                // 分块合并渲染行号与语法高亮：避免长代码生成数百个 Row/Text 造成滚动/首帧掉帧
                val chunks = remember(lines, lang, scheme.onSurface) {
                    val baseIdx = lines.indices.chunked(24)
                    baseIdx.map { idxGroup ->
                        val nums = buildString {
                            idxGroup.forEachIndexed { k, lineIdx ->
                                if (k > 0) append('\n')
                                append("%3d".format(lineIdx + 1))
                            }
                        }
                        val blockAnnotated = buildAnnotatedString {
                            idxGroup.forEachIndexed { k, lineIdx ->
                                if (k > 0) append('\n')
                                append(highlightCode(lines[lineIdx], lang, scheme.onSurface))
                            }
                        }
                        nums to blockAnnotated
                    }
                }
                chunks.forEach { (nums, blockText) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 1.dp)) {
                        DisableSelection {
                            Text(
                                nums,
                                fontSize = codeSp.sp,
                                lineHeight = codeLineSp.sp,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.padding(end = 10.dp),
                            )
                        }
                        Text(
                            text = blockText,
                            fontSize = codeSp.sp,
                            lineHeight = codeLineSp.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

private val CODE_KWS = Regex(
    "\\b(fun|val|var|class|object|if|else|when|for|while|return|import|package|" +
        "def|async|await|function|const|let|public|private|static|void|new|try|catch|" +
        "throw|interface|enum|struct|impl|match|use|pub|fn|select|from|where|TRUE|FALSE)\\b"
)
private val CODE_STR = Regex("\"[^\"]*\"|'[^']*'|`[^`]*`")
private val CODE_NUM = Regex("\\b\\d+(\\.\\d+)?\\b")

/** 判断默认文字色是不是深色（即当前是不是浅色页）：深色文字 → 浅底，代码高亮用深色。
 * 不用 Color.luminance()（本工程 Compose 版本没有它），用红绿蓝加权和近似；
 * onSurface 在深色主题约 0.88、浅色主题约 0.11，0.5 分界足够稳。 */
private fun isLightBackground(textColor: Color): Boolean {
    val lum = 0.2126f * textColor.red + 0.7152f * textColor.green + 0.0722f * textColor.blue
    return lum < 0.5f
}

/** 轻量语法高亮：字符串/注释/关键字/数字（预编译静态正则，覆盖常见语言，零额外对象分配）。 */
private fun highlightCode(line: String, lang: String, base: Color): AnnotatedString = buildAnnotatedString {
    val lightBg = isLightBackground(base)
    val keyword = if (lightBg) Color(0xFF7C4DFF) else Color(0xFFC792EA)     // 紫
    val stringC = if (lightBg) Color(0xFF2E7D32) else Color(0xFFC3E88D)     // 绿
    val comment = Color(0xFF676E95)     // 灰蓝
    val number = if (lightBg) Color(0xFFD84315) else Color(0xFFF78C6C)      // 橙
    // 整行注释优先
    val t = line.trimStart()
    if (t.startsWith("//") || t.startsWith("#") || t.startsWith("/*") || t.startsWith("*")) {
        pushStyle(SpanStyle(color = comment)); append(line); pop(); return@buildAnnotatedString
    }
    val matches = mutableListOf<Triple<Int, Int, Color>>()
    CODE_STR.findAll(line).forEach { matches += Triple(it.range.first, it.range.last + 1, stringC) }
    CODE_KWS.findAll(line).forEach { matches += Triple(it.range.first, it.range.last + 1, keyword) }
    CODE_NUM.findAll(line).forEach { matches += Triple(it.range.first, it.range.last + 1, number) }
    // 去掉被字符串覆盖的 keyword/number
    val covered = matches.filter { m -> m.third == stringC }
    val final = matches.filterNot { m -> m.third != stringC && covered.any { c -> m.first >= c.first && m.second <= c.second } }
        .sortedBy { it.first }
    var pos = 0
    for ((a, b, c) in final) {
        if (a < pos) continue
        append(line.substring(pos, a))
        pushStyle(SpanStyle(color = c)); append(line.substring(a, b)); pop()
        pos = b
    }
    if (pos < line.length) append(line.substring(pos))
    // 保证默认色
    addStyle(SpanStyle(color = base), 0, length)
}

/**
 * Mermaid 图表：WebView + mermaid.js 把文本 DSL 渲染成 SVG 流程图/时序图。
 * 离线或加载失败时降级为等宽文本块。
 */

// ---------------------------------------------------------------- WebView 安全基线

/**
 * 图表 / 公式 WebView 的公共安全基线：
 * - 完全离线：脚本、样式、字体全部来自 assets/web/，禁止任何网络加载；
 * - 关闭 file/content 访问、混合内容与多窗口，避免模型输出拼出的 HTML 获得本地读取能力；
 * - 不使用 addJavascriptInterface（高度回读改走 document.title → WebChromeClient）。
 */
private const val WEB_ASSET_BASE = "file:///android_asset/web/"

private fun android.webkit.WebView.hardenForOfflineContent() {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = false
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.allowFileAccessFromFileURLs = false
    settings.allowUniversalAccessFromFileURLs = false
    settings.blockNetworkLoads = true
    settings.blockNetworkImage = true
    settings.loadsImagesAutomatically = true
    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
}

/**
 * 把任意文本安全地放进 JS 模板字符串 / 内联脚本：
 * 先转义反斜杠、反引号、`$`，再把 `</` 变成 `<\/`，避免 `</script>` 提前闭合标签。
 */
private fun escapeForInlineScript(raw: String): String =
    raw.replace("\\", "\\\\")
        .replace("`", "\\`")
        .replace("$", "\\$")
        .replace("</", "<\\/")

/** 高度回读：页面把高度写进 document.title，WebChromeClient 收到后同步到 Compose 状态。 */
private fun attachHeightReporter(webView: android.webkit.WebView, onHeight: (Int) -> Unit) {
    webView.webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onReceivedTitle(view: android.webkit.WebView, title: String?) {
            if (title == null || !title.startsWith("dsheight:")) return
            title.removePrefix("dsheight:").toIntOrNull()?.let(onHeight)
        }
    }
}

private fun heightReportScript(maxPx: Int): String = """
    function dshReport() {
      var h = Math.max(document.body.scrollHeight, document.documentElement.scrollHeight);
      if (h > 0) document.title = 'dsheight:' + Math.min(h, $maxPx);
    }
    dshReport();
    setTimeout(dshReport, 300);
    setTimeout(dshReport, 1200);
    setTimeout(dshReport, 2400);
""".trimIndent()

@Composable
private fun MermaidView(code: String) {
    val scheme = MaterialTheme.colorScheme
    // 图表的 mermaid 主题必须在初始化时定下来，深浅色切换时重建 WebView 才能真的换色
    val lightTheme = DshTheme.isLight
    var webOk by remember(code) { mutableStateOf(true) }
    var heightPx by remember(code) { mutableStateOf(360) }
    if (!webOk) {
        CodeCardFallback(code, scheme)
        return
    }
    androidx.compose.runtime.key(lightTheme) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.webkit.WebView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    hardenForOfflineContent()
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    attachHeightReporter(this) { heightPx = it.coerceIn(120, 2400) }
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onReceivedError(
                            view: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                            error: android.webkit.WebResourceError,
                        ) {
                            if (request.isForMainFrame) webOk = false
                        }
                    }
                    val escaped = escapeForInlineScript(code)
                    val html = """
                        <!doctype html><html><head><meta charset="utf-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1">
                        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:">
                        <style>html,body{margin:0;padding:8px;background:transparent;overflow-x:auto}
                        .mermaid{background:transparent}</style>
                        <script src="mermaid.min.js"></script>
                        </head><body>
                        <pre class="mermaid">`$escaped`</pre>
                        <script>
                          mermaid.initialize({startOnLoad:true, theme:${if (lightTheme) "'default'" else "'dark'"}, securityLevel:'strict', htmlLabels:false});
                          ${heightReportScript(2400)}
                        </script></body></html>
                    """.trimIndent()
                    loadDataWithBaseURL(WEB_ASSET_BASE, html, "text/html", "utf-8", null)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).height((heightPx / 2.4f).dp),
        )
    }
}

@Composable
private fun CodeCardFallback(code: String, scheme: androidx.compose.material3.ColorScheme) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(8.dp)).background(scheme.surface).padding(12.dp)
    ) {
        Text(code, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
            color = scheme.onSurfaceVariant)
    }
}

/**
 * GFM 表格 → 原生网格布局（参考 dsh-Go/主流客户端的表格渲染）。
 *
 * - 表头：深色底 + 加粗
 * - 网格：单元格绘制右/下 1px 细线，外框圆角
 * - 列宽：按内容长度加权（0.28~0.72 之间），窄屏自动折行
 * - 对齐：遵循 `:---` / `:---:` / `---:`
 */
@Composable
private fun TableView(
    header: List<String>,
    body: List<List<String>>,
    aligns: List<MdBlocks.Align>,
    codeBg: Color,
    linkColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
) {
    if (header.isEmpty()) return
    val cols = maxOf(header.size, body.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    val allRows = listOf(header) + body

    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val tableFontFam = LocalDshFontFamily.current
    val tableSp = (LocalDshTextFontSizeSp.current - 1f).coerceIn(10f, 20f)
    val tableCodeSp = LocalDshCodeFontSizeSp.current.coerceIn(10f, 20f)
    val tableLetterSp = LocalDshLetterSpacingSp.current
    val cellStyle = androidx.compose.ui.text.TextStyle(fontSize = tableSp.sp, fontFamily = tableFontFam)
    val hPadDp = 10.dp
    val hPad = with(density) { (hPadDp * 2).toPx() }
    val minW = with(density) { 76.dp.toPx() }
    val maxW = with(density) { 340.dp.toPx() }

    val colWidths = androidx.compose.runtime.remember(header, body, tableSp, tableFontFam) {
        IntArray(cols) { c ->
            val widest = allRows.maxOfOrNull { row ->
                val txt = (row.getOrNull(c) ?: "").ifBlank { " " }
                runCatching { measurer.measure(txt, cellStyle).size.width }.getOrDefault(txt.length * tableSp.toInt())
            } ?: 0
            (widest + hPad).toInt().coerceIn(minW.toInt(), maxW.toInt())
        }
    }
    val totalPx = colWidths.sum()
    val xOffsets = IntArray(cols + 1).also { arr ->
        var acc = 0
        for (c in 0 until cols) { acc += colWidths[c]; arr[c + 1] = acc }
    }

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val headerBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val bodyBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)

    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, gridColor, RoundedCornerShape(10.dp))
            .horizontalScroll(androidx.compose.foundation.rememberScrollState())
    ) {
        Column(Modifier.width(with(density) { totalPx.toDp() })) {
            allRows.forEachIndexed { ri, row ->
                val isHeader = ri == 0
                Row(
                    Modifier
                        .width(with(density) { totalPx.toDp() })
                        .background(if (isHeader) headerBg else bodyBg)
                        .drawBehind {
                            // 列分隔线（按累计宽度精确落位）
                            for (c in 1 until cols) {
                                val x = xOffsets[c].toFloat() - 0.5.dp.toPx()
                                drawLine(gridColor,
                                    androidx.compose.ui.geometry.Offset(x, 0f),
                                    androidx.compose.ui.geometry.Offset(x, size.height),
                                    1.dp.toPx())
                            }
                            // 行分隔线
                            if (ri < allRows.size - 1) {
                                val y = size.height - 0.5.dp.toPx()
                                drawLine(gridColor,
                                    androidx.compose.ui.geometry.Offset(0f, y),
                                    androidx.compose.ui.geometry.Offset(size.width, y),
                                    1.dp.toPx())
                            }
                        },
                ) {
                    for (c in 0 until cols) {
                        val cell = row.getOrNull(c) ?: ""
                        val align = aligns.getOrNull(c) ?: MdBlocks.Align.Start
                        MarkdownInlineText(
                            text = inlineMarkdown(cell, MaterialTheme.colorScheme.surface, linkColor, MaterialTheme.colorScheme.onSurface, tableCodeSp, onLinkClick),
                            onLinkClick = onLinkClick,
                            fontFamily = tableFontFam,
                            fontSize = tableSp.sp,
                            letterSpacing = tableLetterSp.sp,
                            lineHeight = (tableSp * 1.48f).sp,
                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isHeader) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = when (align) {
                                MdBlocks.Align.Center -> androidx.compose.ui.text.style.TextAlign.Center
                                MdBlocks.Align.End -> androidx.compose.ui.text.style.TextAlign.End
                                else -> androidx.compose.ui.text.style.TextAlign.Start
                            },
                            modifier = Modifier
                                .width(with(density) { colWidths[c].toDp() })
                                .padding(horizontal = hPadDp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TableBlock(rows: List<String>, codeBg: Color, linkColor: Color) {
    if (rows.isEmpty()) return
    val measured = androidx.compose.runtime.remember(rows) {
        val cells = rows.map { r -> r.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() } }
        val cols = cells.maxOf { it.size }
        val widths = IntArray(cols) { c -> cells.maxOf { row -> (row.getOrNull(c) ?: "").length } }
        Triple(cells, cols, widths)
    }
    val cells = measured.first
    val cols = measured.second
    val widths = measured.third
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .background(codeBg, RoundedCornerShape(8.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        cells.forEachIndexed { ri, row ->
            Row {
                for (c in 0 until cols) {
                    val cell = row.getOrNull(c) ?: ""
                    val pad = widths[c] - cell.length
                    Text(
                        text = inlineMarkdown(cell, codeBg, linkColor) +
                            AnnotatedString(" ".repeat(maxOf(2, pad + 2))),
                        fontSize = 12.5.sp,
                        lineHeight = 20.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (ri == 0) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
            if (ri == 0) {
                Box(Modifier.fillMaxWidth().height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)))
            }
        }
    }
}


// ---------------------------------------------------------------- 告警框（Callouts）

private data class CalloutStyle(val label: String, val icon: String, val color: Color)

@Composable
private fun CalloutView(kind: MdBlocks.CalloutKind, body: String, codeBg: Color, linkColor: Color, onLinkClick: ((String) -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    val style = when (kind) {
        MdBlocks.CalloutKind.NOTE -> CalloutStyle("注意", "ℹ️", scheme.primary)
        MdBlocks.CalloutKind.TIP -> CalloutStyle("提示", "💡", Color(0xFF4CAF50))
        MdBlocks.CalloutKind.IMPORTANT -> CalloutStyle("重要", "❗", Color(0xFF7C4DFF))
        MdBlocks.CalloutKind.WARNING -> CalloutStyle("警告", "⚠️", Color(0xFFFF9800))
        MdBlocks.CalloutKind.CAUTION -> CalloutStyle("危险", "🛑", scheme.error)
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(style.color.copy(alpha = 0.10f))
    ) {
        // 左侧色条
        Box(Modifier.width(3.dp).fillMaxHeight().background(style.color))
        val fontFam = LocalDshFontFamily.current
        val bodySp = LocalDshTextFontSizeSp.current
        val inlineCodeSp = LocalDshCodeFontSizeSp.current.coerceIn(10f, 20f)
        val letterSp = LocalDshLetterSpacingSp.current
        val bodyLineSp = (bodySp * LocalDshLineHeightMult.current).coerceAtLeast(bodySp + 5f)
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(style.icon, fontSize = (bodySp - 1f).coerceAtLeast(11f).sp)
                Spacer(Modifier.width(5.dp))
                Text(
                    style.label,
                    fontFamily = fontFam,
                    fontSize = (bodySp - 1f).coerceAtLeast(11f).sp,
                    letterSpacing = letterSp.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = style.color,
                )
            }
            if (body.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                // 嵌套渲染（支持列表/代码/行内格式）
                val inner = androidx.compose.runtime.remember(body) { MdBlocks.parse(body) }
                Column {
                    inner.forEach { b ->
                        when (b.kind) {
                            MdBlocks.Kind.BulletList -> Column {
                                b.items.forEach { item ->
                                    Row(Modifier.padding(bottom = 2.dp)) {
                                        Text("•", fontFamily = fontFam, fontSize = bodySp.sp, lineHeight = bodyLineSp.sp,
                                            color = scheme.onSurfaceVariant,
                                            modifier = Modifier.padding(end = 8.dp))
                                        MarkdownInlineText(
                                            text = inlineMarkdown(item.trim(), codeBg, linkColor, scheme.onSurface, inlineCodeSp, onLinkClick),
                                            onLinkClick = onLinkClick,
                                            fontFamily = fontFam,
                                            fontSize = bodySp.sp,
                                            letterSpacing = letterSp.sp,
                                            lineHeight = bodyLineSp.sp,
                                        )
                                    }
                                }
                            }
                            MdBlocks.Kind.Code -> CodeCard(b.lang, b.text)
                            MdBlocks.Kind.Blank -> {}
                            else -> MarkdownInlineText(
                                text = inlineMarkdown(b.text, codeBg, linkColor, scheme.onSurface, inlineCodeSp, onLinkClick),
                                onLinkClick = onLinkClick,
                                fontFamily = fontFam,
                                fontSize = bodySp.sp,
                                letterSpacing = letterSp.sp,
                                lineHeight = bodyLineSp.sp,
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 可折叠面板（Accordion）

@Composable
private fun AccordionView(summary: String, body: String, defaultOpen: Boolean, onLinkClick: ((String) -> Unit)? = null) {
    var open by remember(body.hashCode()) { mutableStateOf(defaultOpen) }
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.35f))
    ) {
        val accFont = LocalDshFontFamily.current
        val accBodySp = LocalDshTextFontSizeSp.current
        val accCodeSp = LocalDshCodeFontSizeSp.current.coerceIn(10f, 20f)
        val accLetterSp = LocalDshLetterSpacingSp.current
        val accLineSp = (accBodySp * LocalDshLineHeightMult.current).coerceAtLeast(accBodySp + 5f)
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (open) "▾" else "▸",
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(
                summary,
                fontFamily = accFont,
                fontSize = accBodySp.sp,
                letterSpacing = accLetterSp.sp,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (open) "收起" else "展开",
                fontSize = 11.sp,
                color = scheme.primary,
            )
        }
        if (open) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
            Box(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                // 内容递归渲染
                val inner = androidx.compose.runtime.remember(body) { MdBlocks.parse(body) }
                Column {
                    inner.forEach { b ->
                        when (b.kind) {
                            MdBlocks.Kind.Blank -> Spacer(Modifier.height(4.dp))
                            MdBlocks.Kind.Code -> CodeCard(b.lang, b.text)
                            else -> MarkdownInlineText(
                                text = inlineMarkdown(b.text, scheme.surface, scheme.primary, scheme.onSurface, accCodeSp, onLinkClick),
                                onLinkClick = onLinkClick,
                                fontFamily = accFont,
                                fontSize = accBodySp.sp,
                                letterSpacing = accLetterSp.sp,
                                lineHeight = accLineSp.sp,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 数学公式

/**
 * 数学公式：优先用 WebView + KaTeX 渲染；
 * WebView 不可用或离线时降级为等宽文本块。
 */

@Composable
private fun MathView(formula: String) {
    val scheme = MaterialTheme.colorScheme
    val lightTheme = DshTheme.isLight
    var webOk by remember(formula) { mutableStateOf(true) }
    var heightPx by remember(formula) { mutableStateOf(120) }
    if (webOk) {
        androidx.compose.runtime.key(lightTheme) {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx ->
                    android.webkit.WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        hardenForOfflineContent()
                        attachHeightReporter(this) { heightPx = it.coerceIn(60, 2000) }
                        webViewClient = object : android.webkit.WebViewClient() {
                            override fun onReceivedError(
                                view: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                                error: android.webkit.WebResourceError,
                            ) {
                                if (request.isForMainFrame) webOk = false
                            }
                        }
                        val escaped = escapeForInlineScript(formula)
                        val html = """
                            <!doctype html><html><head><meta charset="utf-8">
                            <meta name="viewport" content="width=device-width, initial-scale=1">
                            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:">
                            <link rel="stylesheet" href="katex.min.css">
                            <script src="katex.min.js"></script>
                            <style>body{margin:0;padding:6px 2px;background:transparent;color:${if (lightTheme) "#1F2329" else "#ddd"};
                              font-size:15px;overflow-x:auto}
                              .katex{color:${if (lightTheme) "#1F2329" else "#e6e6e6"}}</style></head><body>
                            <div id="m"></div>
                            <script>
                              try {
                                katex.render(`$escaped`, document.getElementById('m'),
                                  {displayMode:true, throwOnError:false});
                              } catch(e) { document.getElementById('m').textContent = `$escaped`; }
                              ${heightReportScript(2000)}
                            </script></body></html>
                        """.trimIndent()
                        loadDataWithBaseURL(WEB_ASSET_BASE, html, "text/html", "utf-8", null)
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).height((heightPx / 2.4f).dp),
            )
        }
    } else {
        // 降级：等宽文本块
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(scheme.surface)
                .padding(12.dp)
        ) {
            Text(formula, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                color = scheme.onSurfaceVariant)
        }
    }
}
