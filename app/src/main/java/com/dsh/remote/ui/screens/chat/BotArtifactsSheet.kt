package com.dsh.remote.ui.screens.chat

import android.graphics.BitmapFactory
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.download.BUNDLE_DOWNLOAD_KEY
import com.dsh.remote.download.DownloadPhase
import com.dsh.remote.download.DownloadTaskState
import com.dsh.remote.download.artifactDownloadKey
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.ui.md.MarkdownBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 网关产物收发面板（对接 `/botmode/api/artifacts*`）：
 * - 查看当前 BOT/群聊或全部托管产物
 * - 单文件经网关流式下载（支持中文文件名）
 * - 批量打包 ZIP 经网关下载（含 `manifest.json`）
 * - 从手机选择文件上传至网关发送给 BOT
 * - 在线预览文本/Markdown/代码/图片与删除产物
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BotArtifactsSheet(
    title: String,
    scopeBotId: String? = null,
    scopeRoomId: String? = null,
    artifacts: List<BotModeModels.BotArtifact>,
    loading: Boolean,
    errorMessage: String?,
    busyId: String?,
    onRefresh: (botId: String?, roomId: String?) -> Unit,
    onDownloadArtifact: (BotModeModels.BotArtifact) -> Unit,
    onLoadPreview: suspend (artifactId: String, botId: String?) -> Result<BotModeModels.DownloadedArtifact>,
    onDownloadBundle: (ids: List<String>, botId: String?, roomId: String?, filename: String) -> Unit,
    onUploadArtifact: ((botId: String, roomId: String?) -> Unit)? = null,
    onDeleteArtifact: (artifactId: String, botId: String?) -> Unit,
    onDismiss: () -> Unit,
    /** 下载任务的实时状态（key = `artifact:<id>` / `bundle`），用于进度条与「打开」按钮。 */
    downloadTasks: Map<String, DownloadTaskState> = emptyMap(),
    /** 下载完成后打开本地文件。 */
    onOpenDownloaded: (key: String) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val hasScope = !scopeBotId.isNullOrBlank() || !scopeRoomId.isNullOrBlank()
    var showAll by remember { mutableStateOf(!hasScope) }
    var previewTarget by remember { mutableStateOf<BotModeModels.BotArtifact?>(null) }

    val filterBotId = if (showAll) null else scopeBotId
    val filterRoomId = if (showAll) null else scopeRoomId

    LaunchedEffect(filterBotId, filterRoomId) {
        onRefresh(filterBotId, filterRoomId)
    }

    val displayed = remember(artifacts, filterBotId, filterRoomId) {
        artifacts.filter { art ->
            val botOk = filterBotId.isNullOrBlank() || art.botId.isBlank() || art.botId == filterBotId
            val roomOk = filterRoomId.isNullOrBlank() || art.roomId == filterRoomId
            botOk && roomOk
        }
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.Archive,
                    contentDescription = null,
                    tint = LinkBlue,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = TextWhite,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "网关托管收发 · 共 ${displayed.size} 项产物",
                        color = TextGray,
                        fontSize = 11.5.sp,
                    )
                }
                IconButton(
                    onClick = { onRefresh(filterBotId, filterRoomId) },
                    enabled = !loading,
                    modifier = Modifier.size(34.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 1.8.dp,
                            color = LinkBlue,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "刷新产物",
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭",
                        tint = TextGray,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 顶部操作条：范围切换 + 上传发送 + 打包 ZIP 下载
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                if (hasScope) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (!showAll) LinkBlue.copy(alpha = 0.16f) else ChipBg,
                        border = BorderStroke(1.dp, if (!showAll) LinkBlue else BorderLight.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { showAll = false },
                    ) {
                        Text(
                            text = if (!scopeRoomId.isNullOrBlank()) "当前群聊" else "当前 BOT",
                            color = if (!showAll) LinkBlue else TextGray,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (showAll) LinkBlue.copy(alpha = 0.16f) else ChipBg,
                        border = BorderStroke(1.dp, if (showAll) LinkBlue else BorderLight.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { showAll = true },
                    ) {
                        Text(
                            text = "全部产物",
                            color = if (showAll) LinkBlue else TextGray,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }

                if (onUploadArtifact != null && !scopeBotId.isNullOrBlank()) {
                    val uploading = busyId == "__upload__"
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = LinkBlue.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !uploading) {
                                onUploadArtifact(scopeBotId, scopeRoomId)
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            if (uploading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.6.dp,
                                    color = LinkBlue,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.UploadFile,
                                    contentDescription = null,
                                    tint = LinkBlue,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (uploading) "发送中…" else "发送文件到网关",
                                color = LinkBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                if (displayed.isNotEmpty()) {
                    val bundleTask = downloadTasks[BUNDLE_DOWNLOAD_KEY]
                    val bundling = busyId == "__bundle__" || bundleTask?.isRunning == true
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = ChipBg,
                        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !bundling) {
                                onDownloadBundle(
                                    displayed.map { it.id },
                                    filterBotId,
                                    filterRoomId,
                                    "agent-artifacts.zip",
                                )
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            if (bundling) {
                                val frac = bundleTask?.fraction
                                if (frac != null) {
                                    CircularProgressIndicator(
                                        progress = { frac },
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.6.dp,
                                        color = LinkBlue,
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.6.dp,
                                        color = LinkBlue,
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.FolderZip,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (bundling) {
                                    "打包中 ${bundleTask?.percentText.orEmpty()}".trim()
                                } else {
                                    "打包 ZIP 下载"
                                },
                                color = TextWhite,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // 下载任务概览：实时进度 / 已完成可直接打开（单文件与打包 ZIP 共用）
            val activeTasks = downloadTasks.values
                .filter { it.isRunning || it.phase == DownloadPhase.DONE }
                .sortedByDescending { it.startedAt }
                .take(3)
            if (activeTasks.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    activeTasks.forEach { task ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ChipBg,
                            border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = task.fileName,
                                            color = TextWhite,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (task.isRunning) {
                                                task.progressDetailText
                                            } else {
                                                "已保存 · ${task.saved?.location.orEmpty()}"
                                            },
                                            color = if (task.isRunning) LinkBlue else Color(0xFF16A34A),
                                            fontSize = 11.sp,
                                            maxLines = if (task.isRunning) 2 else 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (task.isFinished) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = Color(0xFF16A34A),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onOpenDownloaded(task.key) },
                                        ) {
                                            Text(
                                                text = "打开",
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                                if (task.isRunning) {
                                    Spacer(Modifier.height(5.dp))
                                    val frac = task.fraction
                                    if (frac != null) {
                                        LinearProgressIndicator(
                                            progress = { frac },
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
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = errorMessage,
                    color = Color(0xFFEF4444),
                    fontSize = 12.sp,
                )
            }

            HorizontalDivider(color = BorderLight.copy(alpha = 0.65f), modifier = Modifier.padding(vertical = 10.dp))

            if (loading && displayed.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = LinkBlue)
                    Spacer(Modifier.width(10.dp))
                    Text("正在从网关读取产物列表…", color = TextGray, fontSize = 13.sp)
                }
            } else if (displayed.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                ) {
                    Text("暂无托管产物", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Agent 回复中的 <artifact>、交付文件或上传的文件会统一托管在此，支持单文件下载与 ZIP 打包。",
                        color = TextGray,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                ) {
                    items(displayed, key = { it.id }) { art ->
                        val taskKey = artifactDownloadKey(art.id)
                        val task = downloadTasks[taskKey]
                        BotArtifactRow(
                            artifact = art,
                            task = task,
                            busy = busyId == art.id || task?.isRunning == true,
                            onPreview = { previewTarget = art },
                            onDownload = { onDownloadArtifact(art) },
                            onOpen = { onOpenDownloaded(taskKey) },
                            onDelete = { onDeleteArtifact(art.id, art.botId.takeIf { it.isNotBlank() }) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    previewTarget?.let { target ->
        val previewKey = artifactDownloadKey(target.id)
        val previewTask = downloadTasks[previewKey]
        BotArtifactPreviewSheet(
            artifact = target,
            task = previewTask,
            downloading = busyId == target.id || previewTask?.isRunning == true,
            onLoadPreview = { onLoadPreview(target.id, target.botId.takeIf { it.isNotBlank() }) },
            onDownload = { onDownloadArtifact(target) },
            onOpen = { onOpenDownloaded(previewKey) },
            onDismiss = { previewTarget = null },
        )
    }
}

@Composable
private fun BotArtifactRow(
    artifact: BotModeModels.BotArtifact,
    task: DownloadTaskState?,
    busy: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val ext = artifact.effectiveFilename.substringAfterLast('.', "").uppercase().ifBlank {
        artifact.artifactType.uppercase().ifBlank { "FILE" }
    }
    val running = task?.isRunning == true
    val saved = task?.saved?.takeIf { it.canOpen }
    val meta = buildList {
        add(ext)
        if (artifact.sizeBytes > 0L) add(formatArtifactSize(artifact.sizeBytes))
        if (artifact.botName.isNotBlank()) add(artifact.botName)
        if (artifact.source == "gateway") add("网关")
    }.joinToString(" · ")

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onPreview),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = artifact.displayTitle,
                        color = TextWhite,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (artifact.filename.isNotBlank() && artifact.filename != artifact.displayTitle) {
                        Text(
                            text = artifact.filename,
                            color = TextGray,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = when {
                            running -> task?.progressDetailText.orEmpty()
                            saved != null -> "已保存 · ${saved.location}"
                            task?.isFailed == true -> "下载失败 · 点击重试"
                            else -> meta
                        },
                        color = when {
                            running -> LinkBlue
                            saved != null -> Color(0xFF16A34A)
                            task?.isFailed == true -> Color(0xFFDC2626)
                            else -> TextGray
                        },
                        fontSize = 11.sp,
                        maxLines = if (running) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                when {
                    saved != null -> {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF16A34A),
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .clickable(onClick = onOpen),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "打开",
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    running -> {
                        val frac = task?.fraction
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(34.dp),
                        ) {
                            if (frac != null) {
                                CircularProgressIndicator(
                                    progress = { frac },
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.2.dp,
                                    color = LinkBlue,
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.2.dp,
                                    color = LinkBlue,
                                )
                            }
                        }
                    }
                    else -> Surface(
                        shape = CircleShape,
                        color = LinkBlue.copy(alpha = 0.14f),
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !busy, onClick = onDownload),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (busy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 1.8.dp,
                                    color = LinkBlue,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = "经网关下载",
                                    tint = LinkBlue,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = onDelete,
                    enabled = !busy,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "删除产物",
                        tint = TextGray,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            if (running) {
                val frac = task?.fraction
                if (frac != null) {
                    LinearProgressIndicator(
                        progress = { frac },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BotArtifactPreviewSheet(
    artifact: BotModeModels.BotArtifact,
    task: DownloadTaskState?,
    downloading: Boolean,
    onLoadPreview: suspend () -> Result<BotModeModels.DownloadedArtifact>,
    onDownload: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val running = task?.isRunning == true
    val saved = task?.saved?.takeIf { it.canOpen }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var loading by remember(artifact.id) { mutableStateOf(true) }
    var text by remember(artifact.id) { mutableStateOf<String?>(null) }
    var bitmap by remember(artifact.id) { mutableStateOf<ImageBitmap?>(null) }
    var error by remember(artifact.id) { mutableStateOf<String?>(null) }
    val codeSp = DshTheme.codeFontSizeSp

    LaunchedEffect(artifact.id) {
        loading = true
        text = null
        bitmap = null
        error = null
        onLoadPreview()
            .onSuccess { dl ->
                val isImg = dl.mimeType.startsWith("image/", ignoreCase = true) || isImageFilePath(dl.filename)
                if (isImg) {
                    val bmp = withContext(Dispatchers.Default) {
                        runCatching { BitmapFactory.decodeByteArray(dl.bytes, 0, dl.bytes.size)?.asImageBitmap() }.getOrNull()
                    }
                    if (bmp != null) bitmap = bmp else error = "无法解码图片预览"
                } else if (dl.bytes.size <= 512 * 1024 && isLikelyText(dl.mimeType, dl.filename, dl.bytes)) {
                    text = dl.bytes.toString(Charsets.UTF_8)
                } else {
                    error = "二进制或大文件（${formatArtifactSize(dl.bytes.size.toLong())}），请点击「下载到本地」查看"
                }
            }
            .onFailure { err ->
                error = err.message ?: "读取网关产物失败"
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
                Column(Modifier.weight(1f)) {
                    Text(
                        text = artifact.displayTitle,
                        color = TextWhite,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artifact.effectiveFilename,
                        color = TextGray,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (saved != null) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF16A34A),
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .clickable(onClick = onOpen),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("打开", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = LinkBlue,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .clickable(enabled = !downloading && !running, onClick = onDownload),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    ) {
                        if (downloading || running) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.6.dp, color = Color.White)
                        } else {
                            Icon(Icons.Filled.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = when {
                                running -> "下载中 ${task?.percentText.orEmpty()}"
                                downloading -> "下载中…"
                                saved != null -> "重新下载"
                                else -> "下载到本地"
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            if (running) {
                Spacer(Modifier.height(8.dp))
                val frac = task?.fraction
                if (frac != null) {
                    LinearProgressIndicator(
                        progress = { frac },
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
                    text = task?.progressDetailText.orEmpty(),
                    color = LinkBlue,
                    fontSize = 11.5.sp,
                )
            } else if (saved != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "已保存至：${saved.location}",
                    color = Color(0xFF16A34A),
                    fontSize = 11.5.sp,
                )
            } else if (task?.isFailed == true) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "下载失败：${task.error.orEmpty()}",
                    color = Color(0xFFDC2626),
                    fontSize = 11.5.sp,
                )
            }
            HorizontalDivider(color = BorderLight.copy(alpha = 0.65f), modifier = Modifier.padding(vertical = 8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 440.dp)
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
                        Text("正在通过网关拉取预览…", color = TextGray, fontSize = 13.sp)
                    }
                    bitmap != null -> Image(
                        bitmap = bitmap!!,
                        contentDescription = artifact.effectiveFilename,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    error != null -> Text(
                        text = error!!,
                        color = TextGray,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                    text != null -> SelectionContainer {
                        val ext = artifact.effectiveFilename.substringAfterLast('.', "").lowercase()
                        if (ext == "md" || ext == "markdown" || artifact.artifactType.equals("markdown", ignoreCase = true)) {
                            MarkdownBody(text.orEmpty(), streaming = false)
                        } else {
                            Text(
                                text = text.orEmpty(),
                                color = TextWhite,
                                fontFamily = FontFamily.Monospace,
                                fontSize = codeSp.sp,
                                lineHeight = (codeSp * 1.5f).sp,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = TextGray)
                }
            }
        }
    }
}

private fun isLikelyText(mimeType: String, filename: String, bytes: ByteArray): Boolean {
    val m = mimeType.lowercase()
    if (m.startsWith("text/") || m.contains("json") || m.contains("xml") || m.contains("javascript") || m.contains("yaml")) {
        return true
    }
    val ext = filename.substringAfterLast('.', "").lowercase()
    if (ext in setOf("txt", "md", "markdown", "json", "html", "htm", "css", "js", "ts", "kt", "java", "py", "sh", "yaml", "yml", "xml", "csv", "sql", "svg", "log")) {
        return true
    }
    val sample = bytes.take(512)
    return sample.none { it == 0.toByte() }
}

private fun formatArtifactSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
