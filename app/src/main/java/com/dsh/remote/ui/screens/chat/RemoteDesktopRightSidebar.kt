package com.dsh.remote.ui.screens.chat

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.download.LocalDownloadStore
import com.dsh.remote.gateway.ChatTranscript
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteFileEntry
import com.dsh.remote.ssh.RemoteFileListing
import kotlinx.coroutines.launch

/** 远程桌面（Codex / Antigravity）产物条目统一展示模型。 */
data class RemoteArtifactDisplay(
    val id: String,
    val name: String,
    val path: String,
    val subtitle: String = "",
    val previewText: String = "",
    val sizeBytes: Long = 0L,
)

enum class RemoteRightSubpage {
    NONE, FILES, TERMINAL, ARTIFACTS
}

/**
 * 复用 DSH 现有 [ReplicaRightSidebar] 两栏结构（轨迹 / 性能用量），
 * 并在顶部提供「文件 / 终端 / 产物」入口卡片与侧滑子页，完整对齐 DSH 右侧栏体验。
 */
@Composable
fun RemoteDesktopRightSidebar(
    activeSubpage: RemoteRightSubpage,
    onSubpageChange: (RemoteRightSubpage) -> Unit,
    selectedTab: String,
    onSelectTab: (String) -> Unit,
    traceChatItems: List<ChatTranscript.ChatItem>,
    hasMoreHistory: Boolean,
    onLoadOlderHistory: () -> Unit,
    turns: Int,
    steps: Int,
    usageStats: LiveSession.SessionUsageStats?,
    hostHome: String,
    sessionCwd: String,
    remoteFiles: RemoteFileListing?,
    remoteFilesLoading: Boolean,
    remoteFilesError: String?,
    onBrowseFiles: (String?) -> Unit,
    onReadFileBytes: suspend (String) -> ByteArray,
    terminalOutput: String,
    terminalRunning: Boolean,
    terminalError: String?,
    onOpenTerminal: () -> Unit,
    onWriteTerminal: (String) -> Unit,
    onCloseTerminal: () -> Unit,
    artifacts: List<RemoteArtifactDisplay>,
    onRefreshArtifacts: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SidebarBg),
    ) {
        when (activeSubpage) {
            RemoteRightSubpage.NONE -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 入口卡片栏：复用 DSH 风格，一键进入 文件 / 终端 / 产物 子页
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RightToolEntryChip(
                            label = "文件",
                            badge = null,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onBrowseFiles(sessionCwd.ifBlank { hostHome.ifBlank { null } })
                                onSubpageChange(RemoteRightSubpage.FILES)
                            },
                        )
                        RightToolEntryChip(
                            label = "终端",
                            badge = if (terminalRunning) "●" else null,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onOpenTerminal()
                                onSubpageChange(RemoteRightSubpage.TERMINAL)
                            },
                        )
                        RightToolEntryChip(
                            label = "产物",
                            badge = if (artifacts.isNotEmpty()) artifacts.size.toString() else null,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onRefreshArtifacts()
                                onSubpageChange(RemoteRightSubpage.ARTIFACTS)
                            },
                        )
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ReplicaRightSidebar(
                            modifier = Modifier.fillMaxSize(),
                            events = emptyList(),
                            items = traceChatItems,
                            hasMoreHistory = hasMoreHistory,
                            onLoadOlderHistory = onLoadOlderHistory,
                            turns = turns,
                            steps = steps,
                            usageStats = usageStats,
                            selectedTab = selectedTab,
                            onSelectTab = onSelectTab,
                            hostHome = hostHome,
                            sessionCwd = sessionCwd,
                        )
                    }
                }
            }
            RemoteRightSubpage.FILES -> {
                RemoteFilesSubpage(
                    listing = remoteFiles,
                    loading = remoteFilesLoading,
                    error = remoteFilesError,
                    onBrowse = onBrowseFiles,
                    onReadFileBytes = onReadFileBytes,
                    onBack = { onSubpageChange(RemoteRightSubpage.NONE) },
                )
            }
            RemoteRightSubpage.TERMINAL -> {
                RemoteTerminalSubpage(
                    output = terminalOutput,
                    running = terminalRunning,
                    error = terminalError,
                    onReconnect = onOpenTerminal,
                    onWrite = onWriteTerminal,
                    onCloseTerminal = onCloseTerminal,
                    onBack = { onSubpageChange(RemoteRightSubpage.NONE) },
                )
            }
            RemoteRightSubpage.ARTIFACTS -> {
                RemoteArtifactsSubpage(
                    artifacts = artifacts,
                    onRefresh = onRefreshArtifacts,
                    onReadFileBytes = onReadFileBytes,
                    onBack = { onSubpageChange(RemoteRightSubpage.NONE) },
                )
            }
        }
    }
}

@Composable
private fun RightToolEntryChip(
    label: String,
    badge: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight),
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = TextWhite,
                maxLines = 1,
            )
            if (!badge.isNullOrBlank()) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = badge,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = LinkBlue,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RemoteFilesSubpage(
    listing: RemoteFileListing?,
    loading: Boolean,
    error: String?,
    onBrowse: (String?) -> Unit,
    onReadFileBytes: suspend (String) -> ByteArray,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewContent by remember { mutableStateOf("") }
    var previewPath by remember { mutableStateOf("") }
    var previewBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("远端文件", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onBrowse(listing?.path) }) {
                    Text("刷新", color = LinkBlue, fontSize = 13.sp)
                }
                TextButton(onClick = onBack) {
                    Text("返回", color = LinkBlue, fontSize = 13.sp)
                }
            }
        }
        val curPath = listing?.path.orEmpty()
        if (curPath.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = curPath,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = TextGray,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (curPath != "/") {
                    val parent = curPath.trimEnd('/').substringBeforeLast('/', "").ifBlank { "/" }
                    TextButton(onClick = { onBrowse(parent) }) {
                        Text("上级", fontSize = 12.sp, color = LinkBlue)
                    }
                }
            }
        }
        if (error != null) {
            Text(error, fontSize = 12.sp, color = Color(0xFFDC2626), modifier = Modifier.padding(vertical = 6.dp))
        }
        if (loading && listing == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = LinkBlue)
            }
        } else {
            val entries = listing?.entries.orEmpty()
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(entries, key = { it.path }) { entry ->
                    RemoteFileRow(
                        entry = entry,
                        onClick = {
                            if (entry.isDir) {
                                onBrowse(entry.path)
                            } else {
                                previewTitle = entry.name
                                previewPath = entry.path
                                previewContent = ""
                                previewBusy = true
                                scope.launch {
                                    runCatching { onReadFileBytes(entry.path) }
                                        .onSuccess { bytes ->
                                            previewBusy = false
                                            previewContent = if (bytes.size > 256 * 1024) {
                                                bytes.copyOf(256 * 1024).toString(Charsets.UTF_8) + "\n…（已截断，可点击下方下载完整文件）"
                                            } else {
                                                bytes.toString(Charsets.UTF_8)
                                            }
                                        }
                                        .onFailure { e ->
                                            previewBusy = false
                                            previewContent = "读取失败：${e.message ?: e.javaClass.simpleName}"
                                        }
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    if (previewTitle != null) {
        val fileName = previewTitle!!
        AlertDialog(
            onDismissRequest = { previewTitle = null },
            containerColor = SurfaceWhite,
            title = {
                Text(fileName, color = TextWhite, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            text = {
                Box(modifier = Modifier.fillMaxWidth().height(340.dp)) {
                    if (previewBusy) {
                        CircularProgressIndicator(color = LinkBlue, modifier = Modifier.align(Alignment.Center))
                    } else {
                        Text(
                            text = previewContent,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = TextWhite,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val pathToSave = previewPath
                        scope.launch {
                            runCatching {
                                val bytes = onReadFileBytes(pathToSave)
                                LocalDownloadStore.save(context, fileName, bytes).getOrThrow()
                            }.onSuccess { saved ->
                                Toast.makeText(context, "已保存到 ${saved.location}", Toast.LENGTH_SHORT).show()
                            }.onFailure { e ->
                                Toast.makeText(context, "下载失败：${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text("下载到本地", color = LinkBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { previewTitle = null }) {
                    Text("关闭", color = TextGray)
                }
            },
        )
    }
}

@Composable
private fun RemoteFileRow(entry: RemoteFileEntry, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = (if (entry.isDir) "📁 " else "📄 ") + entry.name,
                fontSize = 13.sp,
                color = TextWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!entry.isDir && entry.sizeBytes > 0L) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = RemoteAttachmentHelper.formatSize(entry.sizeBytes),
                    fontSize = 11.sp,
                    color = TextGray,
                )
            }
        }
    }
}

@Composable
private fun RemoteTerminalSubpage(
    output: String,
    running: Boolean,
    error: String?,
    onReconnect: () -> Unit,
    onWrite: (String) -> Unit,
    onCloseTerminal: () -> Unit,
    onBack: () -> Unit,
) {
    var cmdInput by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    LaunchedEffect(output.length) {
        runCatching { scrollState.scrollTo(scrollState.maxValue) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("远端终端", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { if (running) onCloseTerminal() else onReconnect() }) {
                    Text(if (running) "断开" else "连接", color = LinkBlue, fontSize = 13.sp)
                }
                TextButton(onClick = onBack) {
                    Text("返回", color = LinkBlue, fontSize = 13.sp)
                }
            }
        }
        if (error != null) {
            Text(error, fontSize = 12.sp, color = Color(0xFFDC2626))
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFF0F172A),
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Text(
                text = output.ifBlank { if (running) "已连接到远端 SSH PTY，输入命令后回车执行…" else "终端未连接，点击右上角「连接」启动。" },
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFE2E8F0),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp)
                    .verticalScroll(scrollState)
                    .horizontalScroll(rememberScrollState()),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { onWrite("\u0003") }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("Ctrl+C", fontSize = 11.5.sp, color = TextWhite)
            }
            OutlinedButton(onClick = { onWrite("\t") }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("Tab", fontSize = 11.5.sp, color = TextWhite)
            }
            OutlinedButton(onClick = { onWrite("clear\n") }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text("Clear", fontSize = 11.5.sp, color = TextWhite)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                placeholder = { Text("输入远端命令…", fontSize = 12.5.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (cmdInput.isNotEmpty()) {
                            onWrite(cmdInput + "\n")
                            cmdInput = ""
                        }
                    },
                ),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    onWrite(cmdInput + "\n")
                    cmdInput = ""
                },
                enabled = running,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("执行", fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun RemoteArtifactsSubpage(
    artifacts: List<RemoteArtifactDisplay>,
    onRefresh: () -> Unit,
    onReadFileBytes: suspend (String) -> ByteArray,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<RemoteArtifactDisplay?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("产物与变更", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextWhite)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onRefresh) {
                    Text("刷新", color = LinkBlue, fontSize = 13.sp)
                }
                TextButton(onClick = onBack) {
                    Text("返回", color = LinkBlue, fontSize = 13.sp)
                }
            }
        }
        if (artifacts.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("当前会话暂无产物或文件变更。", fontSize = 13.sp, color = TextGray)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(artifacts, key = { it.id }) { art ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = SurfaceWhite,
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth().clickable { selected = art },
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(art.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = TextWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (art.subtitle.isNotBlank() || art.path.isNotBlank()) {
                                Text(
                                    text = art.subtitle.ifBlank { art.path },
                                    fontSize = 11.5.sp,
                                    color = TextGray,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { art ->
        AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = SurfaceWhite,
            title = { Text(art.name, color = TextWhite, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Box(modifier = Modifier.fillMaxWidth().height(340.dp)) {
                    Text(
                        text = art.previewText.ifBlank { art.path },
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextWhite,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val bytes = if (art.path.startsWith("/")) {
                                    runCatching { onReadFileBytes(art.path) }
                                        .getOrElse { art.previewText.toByteArray(Charsets.UTF_8) }
                                } else {
                                    art.previewText.toByteArray(Charsets.UTF_8)
                                }
                                LocalDownloadStore.save(context, art.name.substringAfterLast('/'), bytes).getOrThrow()
                            }.onSuccess { saved ->
                                Toast.makeText(context, "已导出到 ${saved.location}", Toast.LENGTH_SHORT).show()
                            }.onFailure { e ->
                                Toast.makeText(context, "导出失败：${e.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text("下载/导出", color = LinkBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { selected = null }) {
                    Text("关闭", color = TextGray)
                }
            },
        )
    }
}
