package com.dsh.remote.ui.screens.chat

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.DshDeliverables
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min

/** 一张在本轮回复中被引用/产出的图片条目。 */
internal data class TurnImageRef(
    val source: String,
    val label: String,
    val subtitle: String = "",
)

private val IMAGE_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif", "jfif",
)

// Markdown 图片：![alt](<path with spaces> "title") 或 ![alt](target "title")
private val MD_IMAGE_REGEX = Regex(
    """!\[([^\]]*)\]\(\s*(?:<([^>\r\n]+)>|([^\s)\r\n]+))(?:\s+(?:"[^"]*"|'[^']*'))?\s*\)""",
)

// HTML <img src="...">
private val HTML_IMG_REGEX = Regex(
    """<img\b[^>]*?\bsrc\s*=\s*(?:"([^"]+)"|'([^']+)')""",
    RegexOption.IGNORE_CASE,
)

// Markdown 链接：[label](target) —— 仅提取指向图片扩展名的链接
private val MD_LINK_REGEX = Regex(
    """(?<!!)\[([^\]]*)\]\(\s*(?:<([^>\r\n]+)>|([^\s)\r\n]+))(?:\s+(?:"[^"]*"|'[^']*'))?\s*\)""",
)

// 反引号行内代码中的图片路径：`/abs/path/a.png` 或 `dir/pic.jpg`
private val INLINE_CODE_IMAGE_REGEX = Regex(
    """`([^`\r\n]{2,400}\.(?:png|jpe?g|webp|gif|bmp|heic|heif|avif)(?:\?[^`\s]*)?)`""",
    RegexOption.IGNORE_CASE,
)

// 围栏代码块（提取行内代码路径时跳过，避免把示例代码里的假路径当真实照片）
private val FENCED_CODE_BLOCK_REGEX = Regex("""```[\s\S]*?```""")

internal fun isImageFilePath(path: String): Boolean {
    val cleaned = path.trim()
        .substringBefore('?')
        .substringBefore('#')
        .trimEnd('/', '\\')
    val dot = cleaned.lastIndexOf('.')
    if (dot < 0 || dot == cleaned.lastIndex) return false
    val ext = cleaned.substring(dot + 1).lowercase()
    return ext in IMAGE_EXTENSIONS
}

internal fun dedupKeyForImage(source: String): String {
    var s = source.trim()
    if (s.startsWith("file://", ignoreCase = true)) {
        s = s.removePrefix("file://").removePrefix("localhost")
    } else if (s.startsWith("dsh-resource://file/absolute/", ignoreCase = true)) {
        s = s.removePrefix("dsh-resource://file/absolute/")
        if (!s.startsWith("/") && !(s.length >= 2 && s[1] == ':')) s = "/$s"
    }
    val q = s.indexOf('#')
    if (q > 0) s = s.substring(0, q)
    return s
}

private fun defaultLabelForImage(source: String): String {
    if (source.startsWith("data:image/", ignoreCase = true)) return "内嵌图片"
    val clean = source.substringBefore('?').substringBefore('#').trimEnd('/', '\\')
    val base = clean.substringAfterLast('/').substringAfterLast('\\')
    return runCatching { java.net.URLDecoder.decode(base, "UTF-8") }.getOrDefault(base).ifBlank { "图片" }
}

/**
 * 汇总某一轮对话中收到的所有引用图片与图片产物（按首次出现顺序去重）：
 * 1. 本轮所有 Assistant 回复正文中的 Markdown 图片语法 `![alt](...)` 与 `<img src="...">`；
 * 2. 本轮 Assistant 回复中链接 `[...](*.png/jpg/...)` 及行内代码引用的图片文件路径；
 * 3. 本轮 Assistant 消息块自带的 `type == "image"` 内嵌图片；
 * 4. 本轮交付物（`deliverables/presented`）、改动文件与生成产物中的图片文件（产物列表本身已剔除图片，统一在此堆叠展示）。
 */
internal fun extractTurnReferencedImages(
    assistantItems: List<ChatTranscript.ChatItem>,
    deliverables: DshDeliverables.TurnDeliverables? = null,
    changesSummary: DshDeliverables.ChangesSummary? = null,
): List<TurnImageRef> {
    val map = LinkedHashMap<String, TurnImageRef>()

    fun add(rawSource: String, rawLabel: String = "", subtitle: String = "") {
        val src = rawSource.trim()
        if (src.isEmpty() || src.contains('\n') || src.contains('\r')) return
        val key = dedupKeyForImage(src)
        if (key.isBlank()) return
        val label = rawLabel.trim().ifBlank { defaultLabelForImage(src) }
        val existing = map[key]
        if (existing == null) {
            map[key] = TurnImageRef(source = src, label = label, subtitle = subtitle.trim())
        } else if (existing.subtitle.isBlank() && subtitle.isNotBlank()) {
            map[key] = existing.copy(subtitle = subtitle.trim())
        }
    }

    for (item in assistantItems) {
        // 1) 内嵌 image content block
        for (inlineRef in item.inlineImageRefs) {
            add(inlineRef, "回复附图")
        }
        val text = item.text
        if (text.isBlank()) continue

        // 2) Markdown 图片语法 ![alt](url/path) —— 显式图片语法不限后缀
        MD_IMAGE_REGEX.findAll(text).forEach { m ->
            val alt = m.groupValues[1]
            val target = m.groupValues[2].ifBlank { m.groupValues[3] }
            if (target.isNotBlank()) {
                add(target, alt, subtitle = if (target.startsWith("http", true)) target else "")
            }
        }

        // 3) HTML <img src="...">
        HTML_IMG_REGEX.findAll(text).forEach { m ->
            val target = m.groupValues[1].ifBlank { m.groupValues[2] }
            if (target.isNotBlank()) {
                add(target)
            }
        }

        // 4) Markdown 链接指向图片文件 [text](path/to/photo.png)
        MD_LINK_REGEX.findAll(text).forEach { m ->
            val label = m.groupValues[1]
            val target = m.groupValues[2].ifBlank { m.groupValues[3] }
            if (target.isNotBlank() && isImageFilePath(target)) {
                add(target, label)
            }
        }

        // 5) 非代码块中的反引号图片路径引用 `.../photo.png`
        val strippedCode = FENCED_CODE_BLOCK_REGEX.replace(text, "")
        INLINE_CODE_IMAGE_REGEX.findAll(strippedCode).forEach { m ->
            val candidate = m.groupValues[1].trim()
            val looksLikePath = candidate.contains('/') || candidate.contains('\\') ||
                candidate.startsWith("file://", true) ||
                candidate.startsWith("http://", true) ||
                candidate.startsWith("https://", true)
            if (looksLikePath && !candidate.contains('*') && !candidate.contains(' ')) {
                add(candidate)
            }
        }
    }

    // 6) 本轮交付物（present 工具）中的图片文件
    deliverables?.presentedFiles.orEmpty().forEach { pf ->
        if (isImageFilePath(pf.path)) {
            add(pf.path, pf.fileName, pf.description)
        }
    }

    // 7) 本轮改动/生成产物文件里的图片
    changesSummary?.files.orEmpty().forEach { cf ->
        if (isImageFilePath(cf.path)) {
            add(cf.path, DshDeliverables.basename(cf.path))
        }
    }
    deliverables?.producedPaths.orEmpty().forEach { p ->
        if (isImageFilePath(p)) {
            add(p, DshDeliverables.basename(p))
        }
    }

    return map.values.toList()
}

private fun decodeSampledBitmap(bytes: ByteArray, maxDimension: Int = 1600): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) {
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
    }
    var sample = 1
    var curMax = maxOf(w, h)
    while (curMax / 2 >= maxDimension) {
        sample *= 2
        curMax /= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
    }
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap() }.getOrNull()
}

private sealed interface LoadedImageState {
    data object Loading : LoadedImageState
    data class Ready(val bitmap: ImageBitmap) : LoadedImageState
    data class Failed(val message: String) : LoadedImageState
}

/**
 * 本轮回复里的引用 / 产物图片：紧凑缩略条（不再是与产物卡片同量级的整宽大卡片）。
 *
 * 之前是 228dp 高的堆叠舞台卡片，视觉上把「被引用的一张图」抬成了「本轮交付物」；
 * 现在收成一排 52dp 缩略片：引用图只是回复的注脚，不该抢产物卡片的层级。
 * 点任意缩略片打开全屏查看器（保留左右滑动、双指缩放与下载）。
 */
@Composable
internal fun TurnStackedImageDeck(
    images: List<TurnImageRef>,
    light: Boolean,
    loadBytes: suspend (String) -> Result<ByteArray>,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return

    var fullScreenIndex by remember(images) { mutableStateOf<Int?>(null) }

    val cardBg = if (light) Color(0xFFF6F7FB) else SurfaceWhite
    val borderColor = if (light) Color(0xFFE2E6EF) else BorderLight
    val mutedText = if (light) Color(0xFF6B7280) else Color(0xFF9CA3AF)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = mutedText,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = if (images.size == 1) "引用图片" else "引用图片 · ${images.size} 张",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = mutedText,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            images.forEachIndexed { idx, ref ->
                key(ref.source) {
                    ReferencedImageChip(
                        ref = ref,
                        light = light,
                        cardBg = cardBg,
                        borderColor = borderColor,
                        mutedText = mutedText,
                        loadBytes = loadBytes,
                        onClick = { fullScreenIndex = idx },
                    )
                }
            }
        }
    }

    fullScreenIndex?.let { initialIdx ->
        FullScreenImageViewerDialog(
            images = images,
            initialIndex = initialIdx,
            loadBytes = loadBytes,
            onDismiss = { fullScreenIndex = null },
        )
    }
}

/** 紧凑引用图缩略片：52dp 缩略图 + 单行文件名，整块高度与一行正文相当。 */
@Composable
private fun ReferencedImageChip(
    ref: TurnImageRef,
    light: Boolean,
    cardBg: Color,
    borderColor: Color,
    mutedText: Color,
    loadBytes: suspend (String) -> Result<ByteArray>,
    onClick: () -> Unit,
) {
    var reloadNonce by remember(ref.source) { mutableIntStateOf(0) }
    var state by remember(ref.source) { mutableStateOf<LoadedImageState>(LoadedImageState.Loading) }
    LaunchedEffect(ref.source, reloadNonce) {
        state = LoadedImageState.Loading
        state = loadBytes(ref.source).fold(
            onSuccess = { bytes ->
                val bmp = withContext(Dispatchers.Default) { decodeSampledBitmap(bytes, maxDimension = 320) }
                if (bmp != null) LoadedImageState.Ready(bmp) else LoadedImageState.Failed("无法解码")
            },
            onFailure = { e -> LoadedImageState.Failed(e.message?.take(40) ?: "加载失败") },
        )
    }
    val shape = RoundedCornerShape(12.dp)
    Surface(
        shape = shape,
        color = cardBg,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(6.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (light) Color(0xFFEBEEF5) else ChipBg),
            ) {
                when (val s = state) {
                    is LoadedImageState.Ready -> Image(
                        bitmap = s.bitmap,
                        contentDescription = ref.label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    is LoadedImageState.Loading -> CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = LinkBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    is LoadedImageState.Failed -> Icon(
                        imageVector = Icons.Filled.BrokenImage,
                        contentDescription = null,
                        tint = mutedText,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.widthIn(max = 132.dp)) {
                Text(
                    text = ref.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (light) Color(0xFF1F2937) else TextWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        state is LoadedImageState.Failed -> "加载失败，点开重试"
                        ref.subtitle.isNotBlank() -> ref.subtitle
                        else -> "点击查看大图"
                    },
                    fontSize = 10.5.sp,
                    color = mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 回复正文内联图片：独占一行的图片引用在原位显示成缩略图（上限 200×120dp）。
 * 随正文段落一起出现（流式期间命中稳定前缀即渲染），不再等到回复结束后和产物卡片一起堆在尾部。
 */
@Composable
internal fun ReplyMarkdownImage(
    alt: String,
    source: String,
    light: Boolean,
    loadBytes: suspend (String) -> Result<ByteArray>,
    modifier: Modifier = Modifier,
) {
    val label = alt.trim().ifBlank { defaultLabelForImage(source) }
    var reloadNonce by remember(source) { mutableIntStateOf(0) }
    var state by remember(source) { mutableStateOf<LoadedImageState>(LoadedImageState.Loading) }
    var fullScreen by remember(source) { mutableStateOf(false) }
    LaunchedEffect(source, reloadNonce) {
        state = LoadedImageState.Loading
        state = loadBytes(source).fold(
            onSuccess = { bytes ->
                val bmp = withContext(Dispatchers.Default) { decodeSampledBitmap(bytes, maxDimension = 900) }
                if (bmp != null) LoadedImageState.Ready(bmp) else LoadedImageState.Failed("图片无法解码")
            },
            onFailure = { e -> LoadedImageState.Failed(e.message?.take(60) ?: "图片加载失败") },
        )
    }

    val size: Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> = when (val s = state) {
        is LoadedImageState.Ready -> {
            val maxW = 200f
            val maxH = 120f
            val bw = s.bitmap.width.toFloat().coerceAtLeast(1f)
            val bh = s.bitmap.height.toFloat().coerceAtLeast(1f)
            val scale = min(maxW / bw, maxH / bh)
            val w = (bw * scale).coerceAtLeast(48f)
            val h = (bh * scale).coerceAtLeast(36f)
            w.dp to h.dp
        }
        else -> 120.dp to 56.dp
    }
    val shape = RoundedCornerShape(10.dp)
    val chipBg = if (light) Color(0xFFF6F7FB) else SurfaceWhite
    val chipBorder = if (light) Color(0xFFE2E6EF) else BorderLight
    Surface(
        shape = shape,
        color = chipBg,
        border = BorderStroke(1.dp, chipBorder),
        modifier = modifier
            .padding(vertical = 4.dp)
            .size(size.first, size.second)
            .clip(shape)
            .clickable(enabled = state is LoadedImageState.Ready) { fullScreen = true },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            when (val s = state) {
                is LoadedImageState.Ready -> Image(
                    bitmap = s.bitmap,
                    contentDescription = label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                is LoadedImageState.Loading -> Text(
                    text = label,
                    fontSize = 11.sp,
                    color = if (light) Color(0xFF6B7280) else Color(0xFF9CA3AF),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
                is LoadedImageState.Failed -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .clickable { reloadNonce++ },
                ) {
                    Icon(Icons.Filled.BrokenImage, null, tint = Color(0xFF9CA3AF), modifier = Modifier.size(16.dp))
                    Text("重试", fontSize = 11.sp, color = LinkBlue, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
    if (fullScreen) {
        FullScreenImageViewerDialog(
            images = listOf(TurnImageRef(source = source, label = label)),
            initialIndex = 0,
            loadBytes = loadBytes,
            onDismiss = { fullScreen = false },
        )
    }
}

/** 点击堆叠卡片后的全屏大图查看器（支持左右滑动切换、双指缩放、双击还原与一键下载保存到本地相册）。 */
@Composable
private fun FullScreenImageViewerDialog(
    images: List<TurnImageRef>,
    initialIndex: Int,
    loadBytes: suspend (String) -> Result<ByteArray>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(initialIndex.coerceIn(0, images.lastIndex)) }
    var scale by remember(index) { mutableFloatStateOf(1f) }
    var pan by remember(index) { mutableStateOf(Offset.Zero) }
    var dragAccum by remember(index) { mutableFloatStateOf(0f) }

    val ref = images[index]
    var downloading by remember(ref.source) { mutableStateOf(false) }
    var savedLocation by remember(ref.source) { mutableStateOf<String?>(null) }
    var state by remember(ref.source) { mutableStateOf<LoadedImageState>(LoadedImageState.Loading) }
    LaunchedEffect(ref.source) {
        state = LoadedImageState.Loading
        val res = loadBytes(ref.source)
        state = res.fold(
            onSuccess = { bytes ->
                val bmp = withContext(Dispatchers.Default) { decodeSampledBitmap(bytes, maxDimension = 2400) }
                if (bmp != null) LoadedImageState.Ready(bmp)
                else LoadedImageState.Failed("图片无法解码")
            },
            onFailure = { e -> LoadedImageState.Failed(e.message ?: "加载失败") },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(index) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.1f) {
                                    scale = 1f
                                    pan = Offset.Zero
                                } else {
                                    scale = 2.4f
                                }
                            },
                        )
                    }
                    .pointerInput(index, images.size) {
                        detectTransformGestures { _, panChange, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = newScale
                            if (newScale > 1.05f) {
                                pan += panChange
                                dragAccum = 0f
                            } else {
                                pan = Offset.Zero
                                dragAccum += panChange.x
                                if (images.size > 1 && abs(dragAccum) > 120f) {
                                    index = if (dragAccum < 0) {
                                        (index + 1) % images.size
                                    } else {
                                        (index - 1 + images.size) % images.size
                                    }
                                    dragAccum = 0f
                                }
                            }
                        }
                    },
            ) {
                when (val s = state) {
                    is LoadedImageState.Ready -> {
                        Image(
                            bitmap = s.bitmap,
                            contentDescription = ref.label,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = pan.x
                                    translationY = pan.y
                                },
                        )
                    }
                    is LoadedImageState.Loading -> {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp)
                    }
                    is LoadedImageState.Failed -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Filled.BrokenImage, null, tint = Color.White.copy(alpha = 0.6f), modifier = Modifier.size(36.dp))
                            Spacer(Modifier.height(8.dp))
                            Text(s.message, color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                        }
                    }
                }
            }

            // 顶栏（页码 + 下载 + 关闭）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (images.size > 1) {
                    Text(
                        text = "${index + 1} / ${images.size}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                // 下载保存到手机本地相册按钮
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (savedLocation != null) Color(0xFF16A34A).copy(alpha = 0.85f)
                            else Color.White.copy(alpha = 0.18f),
                        )
                        .clickable(enabled = !downloading) {
                            downloading = true
                            scope.launch {
                                val fileName = ref.label.ifBlank { defaultLabelForImage(ref.source) }
                                val res = loadBytes(ref.source).fold(
                                    onSuccess = { bytes ->
                                        saveDeliverableToLocalDownloads(
                                            context = context,
                                            fileName = fileName,
                                            bytes = bytes,
                                            asPhoto = true,
                                        )
                                    },
                                    onFailure = { Result.failure(it) },
                                )
                                downloading = false
                                res.onSuccess { saved ->
                                    savedLocation = saved
                                    Toast.makeText(context, "已保存：$saved", Toast.LENGTH_SHORT).show()
                                }.onFailure { e ->
                                    Toast.makeText(context, "保存失败：${e.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    if (downloading) {
                        CircularProgressIndicator(
                            strokeWidth = 1.8.dp,
                            color = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (savedLocation != null) Icons.Filled.Check else Icons.Filled.Download,
                            contentDescription = "下载图片",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = when {
                            downloading -> "保存中…"
                            savedLocation != null -> "已保存"
                            else -> "下载"
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f)),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White)
                }
            }

            // 底部名称与左右切图按钮
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = ref.label,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = ref.subtitle.ifBlank { ref.source.take(120) },
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (images.size > 1) {
                    IconButton(
                        onClick = { index = (index - 1 + images.size) % images.size },
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f)),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张", tint = Color.White)
                    }
                    IconButton(
                        onClick = { index = (index + 1) % images.size },
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f)),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张", tint = Color.White)
                    }
                }
            }
        }
    }
}
