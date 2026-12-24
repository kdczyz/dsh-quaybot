package com.dsh.remote.ui.screens.chat

import android.content.Context
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.download.DownloadFormat
import com.dsh.remote.download.DownloadTaskState
import com.dsh.remote.download.LocalDownloadStore
import com.dsh.remote.download.presentedDownloadKey
import com.dsh.remote.gateway.DshDeliverables
import com.dsh.remote.ui.md.MarkdownBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val COLLAPSED_DELIVERABLES_COUNT = 4

private data class FileBadgeTheme(
    val glyph: ComposerSvgGlyph,
    val tint: Color,
)

private fun fileBadgeTheme(path: String): FileBadgeTheme {
    return when (DshDeliverables.extensionOf(path)) {
        "kt", "kts", "java", "ts", "tsx", "js", "jsx", "py", "rs", "go", "c", "cpp", "h", "sh", "sql", "json", "yaml", "yml", "xml", "html", "css" ->
            FileBadgeTheme(ComposerSvgGlyph.FILE_CODE, Color(0xFF3B82F6))
        "png", "jpg", "jpeg", "webp", "gif", "svg" ->
            FileBadgeTheme(ComposerSvgGlyph.ALBUM, Color(0xFF10B981))
        "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx", "csv" ->
            FileBadgeTheme(ComposerSvgGlyph.FILE_DOC, Color(0xFFF59E0B))
        else ->
            FileBadgeTheme(ComposerSvgGlyph.FILE_DOC, Color(0xFF6366F1))
    }
}

/**
 * 这一轮的产物区**有没有东西可画**（纯函数）：交付文件、改动文件、写入产物，三者任一非空。
 *
 * 图片也计入：交付卡本身会把图片过滤掉（交给下方「堆叠图片卡片」），但那一轮仍然是
 * 「有产物的一轮」，尾部要能挂住它。用来挑「会话尾部挂哪一轮」，没有内容的轮次
 * 不能把尾部抢过去（否则新一轮一开始、还没产出东西时尾部整块消失）。
 */
internal fun hasRenderableArtifacts(
    deliverables: DshDeliverables.TurnDeliverables?,
    changesSummary: DshDeliverables.ChangesSummary?,
): Boolean {
    if (deliverables != null &&
        (deliverables.presentedFiles.isNotEmpty() || deliverables.producedPaths.isNotEmpty())
    ) {
        return true
    }
    return changesSummary?.files?.isNotEmpty() == true
}

/**
 * AI 回复收尾后的官方交付产物与本轮改动区（1:1 对齐 `@deepseek-ai/dsh-client-ui-deliverables` `Deliverables`）：
 * - 上方：本轮已编辑文件汇总卡（`workspace/changes` + `/api/changes.summary`，单文件或折叠多文件列表 + 增删行数）
 * - 下方：最终产物交付卡片（`deliverables/presented`，超过 4 个自动折叠为「全部 N 个文件」）
 */
@Composable
internal fun TurnDeliverablesTail(
    deliverables: DshDeliverables.TurnDeliverables,
    changesSummary: DshDeliverables.ChangesSummary?,
    light: Boolean,
    onOpenDiff: (seq: Int, fileIndex: Int, file: DshDeliverables.ChangedFile) -> Unit,
    onPreviewPresented: (file: DshDeliverables.PresentedFile) -> Unit,
    onDownloadPresented: ((file: DshDeliverables.PresentedFile) -> Unit)? = null,
    /** 各下载任务的实时状态（进度 / 完成 / 失败），key 由 `presented:<path>` 生成。 */
    downloadTasks: Map<String, DownloadTaskState> = emptyMap(),
    /** 下载完成后的「打开」按钮回调。 */
    onOpenDownloaded: (key: String) -> Unit = {},
) {
    // 图片文件统一由下方的「堆叠图片卡片」展示并支持全屏下载，产物区只保留非图片修改/交付文件
    val nonImageChanges = remember(changesSummary) {
        changesSummary?.files
            ?.mapIndexedNotNull { origIdx, file ->
                if (isImageFilePath(file.path)) null else origIdx to file
            }
            .orEmpty()
    }
    val nonImagePresented = remember(deliverables.presentedFiles) {
        deliverables.presentedFiles.filterNot { isImageFilePath(it.path) }
    }
    if (nonImageChanges.isEmpty() && nonImagePresented.isEmpty()) return

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 6.dp),
    ) {
        if (changesSummary != null && nonImageChanges.isNotEmpty()) {
            ChangedFilesCard(
                seq = changesSummary.seq,
                indexedFiles = nonImageChanges,
                light = light,
                onOpenFile = { origIdx, file -> onOpenDiff(changesSummary.seq, origIdx, file) },
            )
        }
        if (nonImagePresented.isNotEmpty()) {
            PresentedFilesList(
                files = nonImagePresented,
                light = light,
                onPreview = onPreviewPresented,
                onDownload = onDownloadPresented,
                downloadTasks = downloadTasks,
                onOpenDownloaded = onOpenDownloaded,
            )
        }
    }
}

@Composable
private fun ChangedFilesCard(
    seq: Int,
    indexedFiles: List<Pair<Int, DshDeliverables.ChangedFile>>,
    light: Boolean,
    onOpenFile: (Int, DshDeliverables.ChangedFile) -> Unit,
) {
    if (indexedFiles.isEmpty()) return
    var expanded by remember(seq) { mutableStateOf(false) }
    val cardBg = if (light) Color(0xFFF7F8FA) else SurfaceWhite
    val headerBg = if (light) Color(0xFFFFFFFF) else BubbleGray
    val tileBg = if (light) Color(0xFFF2F4F7) else ChipBg
    val border = if (light) Color(0xFFE3E6ED) else Color(0xFF323644)
    val ink = if (light) Color(0xFF1F2329) else Color(0xFFECEEF4)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9CA3AF)
    val addedColor = if (light) Color(0xFF16A34A) else Color(0xFF34D399)
    val deletedColor = if (light) Color(0xFFDC2626) else Color(0xFFF87171)

    val totalCount = indexedFiles.size
    val totalAdded = remember(indexedFiles) { indexedFiles.sumOf { it.second.added } }
    val totalDeleted = remember(indexedFiles) { indexedFiles.sumOf { it.second.deleted } }
    val single = if (totalCount == 1) indexedFiles.firstOrNull() else null
    // 多文件（≥2）默认完全折叠：只留标题行（「已编辑 N 个文件 +x -y」已把总量交代清楚），
    // 点「全部 N 个文件」才展开逐条 —— 不再默认摊开占屏幕。
    val foldable = indexedFiles.size > 1
    val visibleFiles = when {
        !foldable -> indexedFiles
        expanded -> indexedFiles
        else -> emptyList()
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            val firstEntry = indexedFiles.first()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBg)
                    .clickable { onOpenFile(firstEntry.first, firstEntry.second) }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                val badge = if (single != null) fileBadgeTheme(single.second.path) else FileBadgeTheme(ComposerSvgGlyph.FILE_CODE, LinkBlue)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tileBg)
                        .clip(RoundedCornerShape(10.dp)),
                ) {
                    ComposerSvgIcon(badge.glyph, tint = badge.tint, size = 20.dp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (single != null) "已编辑 ${DshDeliverables.basename(single.second.path)}" else "已编辑 $totalCount 个文件",
                        color = ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            single?.second?.binary == true -> Text("二进制", color = muted, fontSize = 11.sp)
                            single?.second?.oversized == true -> Text("过大", color = muted, fontSize = 11.sp)
                            else -> {
                                Text("+$totalAdded", color = addedColor, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                                Text("-$totalDeleted", color = deletedColor, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                        Text("点击预览改动", color = muted, fontSize = 11.sp)
                    }
                }
            }

            if (single == null) {
                if (visibleFiles.isNotEmpty()) HorizontalDivider(color = border)
                visibleFiles.forEach { (origIdx, f) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenFile(origIdx, f) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = f.display,
                            color = muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        when {
                            f.binary -> Text("二进制", color = muted, fontSize = 11.sp)
                            f.oversized -> Text("过大", color = muted, fontSize = 11.sp)
                            else -> {
                                Text("+${f.added}", color = addedColor, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                                Spacer(Modifier.width(6.dp))
                                Text("-${f.deleted}", color = deletedColor, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
                if (foldable) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = if (expanded) "收起" else "全部 ${indexedFiles.size} 个文件",
                            color = muted,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = muted,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresentedFilesList(
    files: List<DshDeliverables.PresentedFile>,
    light: Boolean,
    onPreview: (DshDeliverables.PresentedFile) -> Unit,
    onDownload: ((DshDeliverables.PresentedFile) -> Unit)? = null,
    downloadTasks: Map<String, DownloadTaskState> = emptyMap(),
    onOpenDownloaded: (key: String) -> Unit = {},
) {
    var expanded by remember(files) { mutableStateOf(false) }
    val foldable = files.size > COLLAPSED_DELIVERABLES_COUNT
    val visible = if (foldable && !expanded) files.take(COLLAPSED_DELIVERABLES_COUNT) else files

    val cardBg = if (light) Color(0xFFFFFFFF) else SurfaceWhite
    val tileBg = if (light) Color(0xFFF2F4F7) else ChipBg
    val border = if (light) Color(0xFFE3E6ED) else Color(0xFF323644)
    val ink = if (light) Color(0xFF1F2329) else Color(0xFFECEEF4)
    val muted = if (light) Color(0xFF6B7280) else Color(0xFF9CA3AF)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        visible.forEach { file ->
            val badge = fileBadgeTheme(file.path)
            val ext = DshDeliverables.extensionOf(file.path).uppercase().ifBlank { "文件" }
            val subtitle = file.description.ifBlank { ext }
            val taskKey = presentedDownloadKey(file.path)
            val task = downloadTasks[taskKey]
            val running = task?.isRunning == true
            val downloaded = task?.saved?.takeIf { it.canOpen }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cardBg,
                border = BorderStroke(1.dp, border),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onPreview(file) },
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(tileBg),
                        ) {
                            ComposerSvgIcon(badge.glyph, tint = badge.tint, size = 20.dp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = file.fileName,
                                color = ink,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when {
                                    running -> task?.progressDetailText?.takeIf { it.isNotBlank() }
                                        ?: "${task?.percentText.orEmpty()} · ${task?.sizeText.orEmpty()}"
                                    downloaded != null -> "已保存 · ${downloaded.location}"
                                    task?.isFailed == true -> "下载失败 · 点击重试"
                                    else -> subtitle
                                },
                                color = when {
                                    running -> LinkBlue
                                    downloaded != null -> Color(0xFF16A34A)
                                    task?.isFailed == true -> Color(0xFFDC2626)
                                    else -> muted
                                },
                                fontSize = 11.5.sp,
                                maxLines = if (running) 2 else 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        when {
                            downloaded != null -> {
                                Surface(
                                    shape = RoundedCornerShape(9.dp),
                                    color = Color(0xFF16A34A),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .clickable { onOpenDownloaded(taskKey) },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "打开",
                                            color = Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                            running -> Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = LinkBlue.copy(alpha = 0.12f),
                            ) {
                                Text(
                                    text = task?.percentText?.takeIf { it.isNotBlank() } ?: "下载中…",
                                    color = LinkBlue,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                )
                            }
                            onDownload != null -> Surface(
                                shape = RoundedCornerShape(9.dp),
                                color = LinkBlue.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .clickable { onDownload(file) },
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Download,
                                        contentDescription = "下载到本地",
                                        tint = LinkBlue,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        // 手机上只保留「下载 → 百分比 → 打开」这一条链：不再提供「在主机打开」，
                        // 交付物一律落在手机上，点打开交给系统挑选可用的 app。
                        if (downloaded == null && !running) {
                            Text(
                                text = "预览",
                                color = LinkBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                    if (running) {
                        val fraction = task?.fraction
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = LinkBlue,
                                trackColor = LinkBlue.copy(alpha = 0.14f),
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = LinkBlue,
                                trackColor = LinkBlue.copy(alpha = 0.14f),
                            )
                        }
                    }
                }
            }
        }
        if (foldable) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (expanded) "收起" else "全部 ${files.size} 个文件",
                    color = muted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = muted,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * 将远程下载的文件字节保存到手机本地存储（共享给产物预览抽屉与全屏大图查看器复用）。
 *
 * 落盘策略统一收敛到 [LocalDownloadStore]，因此用户在设置里选的下载目录（含 SAF 自定义目录）、
 * 相册偏好都会对所有下载入口生效：
 * - 已设置自定义目录：直接写入该目录；
 * - [asPhoto] = true 且开启相册偏好：保存至系统相册 `Pictures/DSH`；
 * - 其余情况：保存至系统「下载（Download）」目录。
 */
internal suspend fun saveDeliverableToLocalDownloads(
    context: Context,
    fileName: String,
    bytes: ByteArray,
    asPhoto: Boolean = false,
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val fallbackName = if (asPhoto) "dsh-image-${System.currentTimeMillis()}" else "dsh-file-${System.currentTimeMillis()}"
        var name = DownloadFormat.sanitizeFileName(fileName.trim().ifBlank { fallbackName }, fallbackName)
        var mimeHint = ""
        if (asPhoto) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            mimeHint = bounds.outMimeType.orEmpty()
        }
        name = DownloadFormat.ensureExtension(name, LocalDownloadStore.resolveMime(name, mimeHint))
        val saved = LocalDownloadStore.save(
            context = context,
            fileName = name,
            bytes = bytes,
            asPhoto = asPhoto,
            mimeHint = mimeHint,
        ).getOrThrow()
        saved.location
    }
}

/** 最终产物预览底部抽屉：支持在线预览文本/Markdown/图片，并支持远程一键下载保存到手机本地。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeliverablePreviewSheet(
    file: DshDeliverables.PresentedFile,
    loadContent: suspend (String) -> Result<String>,
    loadBytes: suspend (String) -> Result<ByteArray> = { Result.failure(IllegalStateException("暂不支持远程下载")) },
    onDismiss: () -> Unit,
    /** 该文件的下载任务状态（由 ViewModel 驱动，含进度与完成后的可打开文件）。 */
    downloadTask: DownloadTaskState? = null,
    /** 由 ViewModel 执行的下载入口；为空时退化为抽屉内部的直连下载。 */
    onStartDownload: (() -> Unit)? = null,
    /** 下载完成后点击「打开文件」。 */
    onOpenDownloaded: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isImage = remember(file.path) { isImageFilePath(file.path) }
    var loading by remember(file.path) { mutableStateOf(true) }
    var text by remember(file.path) { mutableStateOf<String?>(null) }
    var previewBitmap by remember(file.path) { mutableStateOf<ImageBitmap?>(null) }
    var error by remember(file.path) { mutableStateOf<String?>(null) }
    var downloading by remember(file.path) { mutableStateOf(false) }
    var downloadedLocation by remember(file.path) { mutableStateOf<String?>(null) }
    var downloadError by remember(file.path) { mutableStateOf<String?>(null) }
    // ViewModel 驱动的下载任务：进度、完成后的本地句柄与打开动作都从这里读取
    val taskRunning = downloadTask?.isRunning == true
    val taskSaved = downloadTask?.saved?.takeIf { it.canOpen }
    val savedLocation = taskSaved?.location ?: downloadedLocation
    val busy = taskRunning || downloading
    val clipboard = LocalClipboardManager.current
    var copiedPath by remember(file.path) { mutableStateOf(false) }
    val codeSp = DshTheme.codeFontSizeSp

    LaunchedEffect(file.path) {
        loading = true
        error = null
        text = null
        previewBitmap = null
        if (isImage) {
            loadBytes(file.path)
                .onSuccess { bytes ->
                    val bmp = withContext(Dispatchers.Default) {
                        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
                    }
                    if (bmp != null) previewBitmap = bmp
                    else error = "无法解码图片预览"
                }
                .onFailure { error = it.message ?: "无法加载图片预览" }
        } else {
            loadContent(file.path)
                .onSuccess { text = it }
                .onFailure { error = it.message ?: "无法读取文件预览" }
        }
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                val badge = fileBadgeTheme(file.path)
                ComposerSvgIcon(badge.glyph, tint = badge.tint, size = 20.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(file.fileName, color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(file.path, color = TextGray, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = if (savedLocation != null) Color(0xFF16A34A) else LinkBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable(enabled = !busy) {
                            if (onStartDownload != null) {
                                onStartDownload()
                            } else {
                                downloading = true
                                downloadError = null
                                scope.launch {
                                    val res = loadBytes(file.path).fold(
                                        onSuccess = { bytes ->
                                            saveDeliverableToLocalDownloads(context, file.fileName, bytes)
                                        },
                                        onFailure = { e ->
                                            // 文本已加载时兜底直接保存文本内容
                                            val fallbackText = text
                                            if (!isImage && fallbackText != null) {
                                                saveDeliverableToLocalDownloads(
                                                    context,
                                                    file.fileName,
                                                    fallbackText.toByteArray(Charsets.UTF_8),
                                                )
                                            } else {
                                                Result.failure(e)
                                            }
                                        },
                                    )
                                    downloading = false
                                    res.onSuccess { saved ->
                                        downloadedLocation = saved
                                        Toast.makeText(context, "已保存到本地：$saved", Toast.LENGTH_SHORT).show()
                                    }.onFailure { e ->
                                        downloadError = e.message ?: "下载失败"
                                        Toast.makeText(context, "下载失败：${e.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                strokeWidth = 1.8.dp,
                                color = Color.White,
                                modifier = Modifier.size(13.dp),
                            )
                        } else {
                            Icon(
                                imageVector = if (savedLocation != null) Icons.Filled.Check else Icons.Filled.Download,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                        Text(
                            text = when {
                                taskRunning -> "下载中 ${downloadTask?.percentText.orEmpty()}"
                                downloading -> "下载中…"
                                savedLocation != null -> "已保存到本地"
                                downloadTask?.isFailed == true -> "重新下载"
                                else -> "下载到本地"
                            },
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (taskSaved != null && onOpenDownloaded != null) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = LinkBlue,
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { onOpenDownloaded() },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "打开文件",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
                TextButton(onClick = { clipboard.setText(AnnotatedString(file.path)); copiedPath = true }) {
                    Text(if (copiedPath) "已复制路径" else "复制路径", color = LinkBlue, fontSize = 12.5.sp)
                }
            }
            if (taskRunning) {
                Spacer(Modifier.height(8.dp))
                val fraction = downloadTask?.fraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = LinkBlue,
                        trackColor = LinkBlue.copy(alpha = 0.14f),
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = LinkBlue,
                        trackColor = LinkBlue.copy(alpha = 0.14f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = downloadTask?.progressDetailText?.takeIf { it.isNotBlank() }
                        ?: "${downloadTask?.percentText.orEmpty()} · ${downloadTask?.sizeText.orEmpty()}",
                    color = LinkBlue,
                    fontSize = 11.5.sp,
                )
            } else if (savedLocation != null) {
                Text(
                    text = "已保存至：$savedLocation",
                    color = Color(0xFF16A34A),
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else if (downloadTask?.isFailed == true) {
                Text(
                    text = "下载失败：${downloadTask.error.orEmpty()}",
                    color = Color(0xFFDC2626),
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            } else if (downloadError != null) {
                Text(
                    text = "下载失败：$downloadError",
                    color = Color(0xFFDC2626),
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            HorizontalDivider(color = BorderLight, modifier = Modifier.padding(vertical = 8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = LinkBlue)
                        Spacer(Modifier.width(10.dp))
                        Text("正在加载文件内容…", color = TextGray, fontSize = 13.sp)
                    }
                    previewBitmap != null -> {
                        Image(
                            bitmap = previewBitmap!!,
                            contentDescription = file.fileName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    }
                    error != null -> Text(
                        text = "未能在线预览（${error}）。可点击上方「下载到本地」保存后查看。",
                        color = TextGray,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                    text != null -> SelectionContainer {
                        val ext = DshDeliverables.extensionOf(file.path)
                        if (ext == "md" || ext == "markdown") {
                            MarkdownBody(text.orEmpty(), streaming = false)
                        } else {
                            Text(
                                text = text.orEmpty(),
                                color = TextWhite,
                                fontFamily = FontFamily.Monospace,
                                fontSize = codeSp.sp,
                                lineHeight = (codeSp * 1.52f).sp,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** 改动文件 Diff 审查抽屉：调用 `/api/changes.diff` 渲染增删对比行。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChangesDiffPreviewSheet(
    file: DshDeliverables.ChangedFile,
    seq: Int,
    index: Int,
    loadDiff: suspend (Int, Int) -> DshDeliverables.ChangesDiff?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var loading by remember(seq, index) { mutableStateOf(true) }
    var diff by remember(seq, index) { mutableStateOf<DshDeliverables.ChangesDiff?>(null) }
    val light = DshTheme.isLight
    val addedBg = if (light) Color(0xFFDCFCE7) else Color(0xFF14532D).copy(alpha = 0.45f)
    val deletedBg = if (light) Color(0xFFFEE2E2) else Color(0xFF7F1D1D).copy(alpha = 0.45f)
    val addedFg = if (light) Color(0xFF166534) else Color(0xFF86EFAC)
    val deletedFg = if (light) Color(0xFF991B1B) else Color(0xFFFCA5A5)

    LaunchedEffect(seq, index) {
        loading = true
        diff = loadDiff(seq, index)
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Text(file.display, color = TextWhite, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("+${file.added}  -${file.deleted}", color = TextGray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            HorizontalDivider(color = BorderLight, modifier = Modifier.padding(vertical = 8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                val cur = diff
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = LinkBlue)
                        Spacer(Modifier.width(10.dp))
                        Text("正在读取改动对比…", color = TextGray, fontSize = 13.sp)
                    }
                    cur == null -> Text("这轮改动的内容已不可用", color = TextGray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp))
                    cur.kind == "binary" -> Text("二进制文件，无法显示逐行对比", color = TextGray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp))
                    cur.kind == "oversized" -> Text("文件过大，无法显示逐行对比", color = TextGray, fontSize = 13.sp, modifier = Modifier.padding(vertical = 16.dp))
                    else -> SelectionContainer {
                        val diffCodeSp = DshTheme.codeFontSizeSp
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            cur.hunks.forEach { h ->
                                Text(
                                    text = "@@ -${h.oldStart},${h.oldLines} +${h.newStart},${h.newLines} @@",
                                    color = LinkBlue,
                                    fontSize = (diffCodeSp - 0.5f).coerceAtLeast(10f).sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                                h.lines.forEach { ln ->
                                    val (bg, fg) = when {
                                        ln.startsWith("+") -> addedBg to addedFg
                                        ln.startsWith("-") -> deletedBg to deletedFg
                                        else -> Color.Transparent to TextWhite
                                    }
                                    Text(
                                        text = ln,
                                        color = fg,
                                        fontSize = diffCodeSp.sp,
                                        lineHeight = (diffCodeSp * 1.5f).sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(bg)
                                            .padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
