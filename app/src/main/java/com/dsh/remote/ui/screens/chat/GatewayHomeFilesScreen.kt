package com.dsh.remote.ui.screens.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dsh.remote.download.DownloadFormat
import com.dsh.remote.download.DownloadPhase
import com.dsh.remote.download.DownloadTaskState
import com.dsh.remote.download.homeFileDownloadKey
import com.dsh.remote.gateway.BotModeModels
import com.dsh.remote.ui.screens.LocalSidebarPresence
import com.dsh.remote.ui.screens.SidebarBackHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

internal enum class HomeFilesSortKey(val label: String) {
    NAME("按名称"),
    SIZE("按大小"),
    DATE("按修改时间"),
    TYPE("按类型"),
}

/** 常见系统目录的中文副标题映射（对应参考图 `Download 下载文件` / `Pictures 图片` / `Documents 文档`）。 */
internal fun homeFolderChineseAlias(name: String): String? = when (name.trim().lowercase(Locale.ROOT)) {
    "download", "downloads" -> "下载文件"
    "pictures", "photos", "dcim" -> "图片"
    "documents", "docs", "my documents" -> "文档"
    "desktop" -> "桌面"
    "music" -> "音乐"
    "movies", "videos" -> "视频"
    "applications", "apps" -> "应用"
    "public" -> "共享"
    else -> null
}

/** 日期格式化：同年显示 `12月17日`，跨年显示 `2025年12月17日`；无时间戳时返回空串。 */
internal fun formatHomeFileDate(mtimeMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (mtimeMs <= 0L) return ""
    val target = Calendar.getInstance().apply { timeInMillis = mtimeMs }
    val now = Calendar.getInstance().apply { timeInMillis = nowMs }
    val year = target.get(Calendar.YEAR)
    val month = target.get(Calendar.MONTH) + 1
    val day = target.get(Calendar.DAY_OF_MONTH)
    return if (year == now.get(Calendar.YEAR)) {
        "${month}月${day}日"
    } else {
        "${year}年${month}月${day}日"
    }
}

/** 面包屑路径拆分：始终以「全部文件 -> ""」开头，后续依次为每级相对路径。 */
internal fun homeFileBreadcrumbs(currentPath: String): List<Pair<String, String>> {
    val clean = currentPath.trim().trim('/')
    val out = mutableListOf("全部文件" to "")
    if (clean.isEmpty()) return out
    val parts = clean.split('/').filter { it.isNotBlank() }
    var acc = ""
    for (part in parts) {
        acc = if (acc.isEmpty()) part else "$acc/$part"
        out += part to acc
    }
    return out
}

/** 纯函数：按隐藏文件开关、关键词、排序键、升降序与「文件夹优先」过滤排序远程目录项。 */
internal fun filterAndSortHomeFiles(
    items: List<BotModeModels.HomeFileEntry>,
    showHidden: Boolean,
    query: String,
    sortBy: HomeFilesSortKey,
    sortAsc: Boolean,
    dirsFirst: Boolean,
): List<BotModeModels.HomeFileEntry> {
    val visible = if (showHidden) items else items.filterNot { it.name.startsWith(".") }
    val q = query.trim().lowercase(Locale.ROOT)
    val matched = if (q.isEmpty()) {
        visible
    } else {
        visible.filter { item ->
            item.name.lowercase(Locale.ROOT).contains(q) ||
                item.path.lowercase(Locale.ROOT).contains(q) ||
                (item.isDir && homeFolderChineseAlias(item.name)?.contains(q) == true)
        }
    }
    val dirCompare = Comparator<BotModeModels.HomeFileEntry> { a, b ->
        if (dirsFirst && a.isDir != b.isDir) {
            return@Comparator if (a.isDir) -1 else 1
        }
        val cmp = when (sortBy) {
            HomeFilesSortKey.NAME -> a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
            HomeFilesSortKey.SIZE -> {
                val sa = if (a.isDir) -1L else a.size
                val sb = if (b.isDir) -1L else b.size
                sa.compareTo(sb)
            }
            HomeFilesSortKey.DATE -> a.mtimeMs.compareTo(b.mtimeMs)
            HomeFilesSortKey.TYPE -> {
                val ta = if (a.isDir) "" else a.extension.ifBlank { a.mimeType }
                val tb = if (b.isDir) "" else b.extension.ifBlank { b.mimeType }
                ta.compareTo(tb).let { if (it != 0) it else a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT)) }
            }
        }
        if (sortAsc) cmp else -cmp
    }
    return matched.sortedWith(dirCompare)
}

private fun isPreviewableHomeFile(entry: BotModeModels.HomeFileEntry): Boolean {
    if (!entry.isFile || entry.size > 4L * 1024L * 1024L) return false
    if (DownloadFormat.isImage(entry.mimeType, entry.name)) return true
    if (entry.mimeType.startsWith("text/", ignoreCase = true)) return true
    if (entry.mimeType in setOf("application/json", "application/xml", "application/yaml")) return true
    return entry.extension in setOf(
        "txt", "md", "markdown", "json", "jsonl", "yaml", "yml", "xml", "csv", "log",
        "kt", "java", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx", "sh", "html", "htm", "css", "sql", "toml", "ini",
    )
}

private data class HomeFilesPalette(
    val bg: Color,
    val cardBg: Color,
    val circleBtnBg: Color,
    val circleBtnBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val accentBlue: Color,
    val accentBlueSoft: Color,
    val divider: Color,
    val chevron: Color,
    val searchBg: Color,
    val dangerRed: Color,
    val dangerSoft: Color,
    val successGreen: Color,
)

private fun homeFilesPalette(isLight: Boolean): HomeFilesPalette = if (isLight) {
    HomeFilesPalette(
        bg = Color(0xFFF6F7F9),
        cardBg = Color(0xFFFFFFFF),
        circleBtnBg = Color(0xFFFFFFFF),
        circleBtnBorder = Color(0x0D000000),
        primaryText = Color(0xFF1A1D24),
        secondaryText = Color(0xFF8B929F),
        accentBlue = Color(0xFF1989FA),
        accentBlueSoft = Color(0xFFEAF4FF),
        divider = Color(0xFFECEEF2),
        chevron = Color(0xFFB8BFC9),
        searchBg = Color(0xFFFFFFFF),
        dangerRed = Color(0xFFE5484D),
        dangerSoft = Color(0xFFFFECEC),
        successGreen = Color(0xFF1E9E63),
    )
} else {
    HomeFilesPalette(
        bg = BgBlack,
        cardBg = SurfaceWhite,
        circleBtnBg = BubbleGray,
        circleBtnBorder = BorderLight,
        primaryText = TextWhite,
        secondaryText = TextGray,
        accentBlue = LinkBlue,
        accentBlueSoft = DshTheme.palette.bubbleBlue,
        divider = BorderLight,
        chevron = TextGray,
        searchBg = SurfaceWhite,
        dangerRed = Color(0xFFF87171),
        dangerSoft = Color(0xFF3A1E21),
        successGreen = Color(0xFF34D399),
    )
}

/** 网关远程文件侧边栏页面底色（供侧栏与根背板同步配色，避免主页面圆角边缘漏色）。 */
internal fun gatewayHomeFilesBackgroundColor(isLight: Boolean): Color =
    if (isLight) Color(0xFFF6F7F9) else BgBlack

/**
 * 侧边栏原地展示的网关远程文件浏览器（BOT 侧栏右上角按钮 / 标准模式「文件」按钮进入后，侧边栏直接切换为本页）：
 * - 对接 dsh-quay-bot `/botmode/api/home-files/...`（浏览 / 单文件与文件夹 ZIP 远程下载 / 访问权限配置）
 * - 系统返回键与左上角返回按钮统一逐级返回上级目录，到达根目录时直接切回侧边栏。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GatewayHomeFilesPage(
    onListHomeFiles: suspend (String) -> Result<BotModeModels.HomeFilesListing>,
    onFetchHomeFilesConfig: suspend () -> Result<BotModeModels.HomeFilesAccessConfig>,
    onSaveHomeFilesConfig: suspend (Boolean, Boolean, List<String>) -> Result<BotModeModels.HomeFilesAccessConfig>,
    onPreviewHomeFile: suspend (String) -> Result<BotModeModels.DownloadedHomeFile>,
    onDownloadHomeFile: (BotModeModels.HomeFileEntry) -> Unit,
    onDownloadHomeFolderZip: (path: String, displayName: String) -> Unit,
    downloadTasks: Map<String, DownloadTaskState>,
    onOpenDownloaded: (String) -> Unit,
    onCancelDownload: (String) -> Unit = {},
    onOpenDownloadDirectory: () -> Unit = {},
    onUploadArtifact: (() -> Unit)? = null,
    onOpenArtifacts: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val isLight = DshTheme.isLight
    val palette = remember(isLight) { homeFilesPalette(isLight) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val sidebarPresence = LocalSidebarPresence.current
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnListHomeFiles by rememberUpdatedState(onListHomeFiles)

    fun hapticTap() {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    var currentPath by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<BotModeModels.HomeFileEntry>>(emptyList()) }
    var truncated by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var accessDeniedConfig by remember { mutableStateOf<BotModeModels.HomeFilesAccessConfig?>(null) }
    var whitelistOnlyRoot by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    // 记录访问过的子目录条目数，让返回上级时文件夹行也能展示「N项 | 日期」
    val folderCounts = remember { mutableStateMapOf<String, Int>() }

    // 视图与排序状态
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf(HomeFilesSortKey.NAME) }
    var sortAsc by remember { mutableStateOf(true) }
    var dirsFirst by remember { mutableStateOf(true) }
    var showHidden by remember { mutableStateOf(false) }

    // 菜单与弹窗状态
    var plusMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var accessDialogOpen by remember { mutableStateOf(false) }
    var actionSheetEntry by remember { mutableStateOf<BotModeModels.HomeFileEntry?>(null) }
    var previewEntry by remember { mutableStateOf<BotModeModels.HomeFileEntry?>(null) }

    fun navigateTo(targetPath: String) {
        val clean = targetPath.trim().trim('/')
        if (clean == currentPath) {
            refreshNonce++
        } else {
            currentPath = clean
            searchQuery = ""
        }
    }

    fun navigateUpOrClose() {
        if (searchOpen && searchQuery.isNotBlank()) {
            searchQuery = ""
            return
        }
        val clean = currentPath.trim().trim('/')
        if (clean.isEmpty()) {
            currentOnBack()
        } else {
            val parent = if (clean.contains('/')) clean.substringBeforeLast('/') else ""
            currentPath = parent
            searchQuery = ""
        }
    }

    // 仅当右侧边栏处于可见态时拦截系统返回键：逐级返回上级目录，根目录直接切回侧边栏（叶子读取避免滑动初段整页重组）。
    SidebarBackHandler(active = { sidebarPresence.rightVisible }) {
        navigateUpOrClose()
    }

    // 加载当前目录
    LaunchedEffect(currentPath, refreshNonce) {
        loading = true
        errorMessage = null
        accessDeniedConfig = null
        whitelistOnlyRoot = false
        val targetPath = currentPath
        val result = currentOnListHomeFiles(targetPath)
        result.onSuccess { listing ->
            items = listing.items
            truncated = listing.truncated
            if (targetPath.isNotEmpty()) {
                folderCounts[targetPath] = listing.items.count { !it.name.startsWith(".") }
            }
        }.onFailure { err ->
            val denied = err as? BotModeModels.HomeFilesAccessDeniedException
            val cfg = denied?.access
            if (targetPath.isEmpty() && cfg != null && cfg.enabled && cfg.allowedPaths.isNotEmpty()) {
                whitelistOnlyRoot = true
                accessDeniedConfig = cfg
                items = cfg.allowedPaths.map { raw ->
                    val rel = raw.trim().trim('/')
                    BotModeModels.HomeFileEntry(
                        name = rel.substringAfterLast('/').ifBlank { rel },
                        kind = "dir",
                        path = rel,
                    )
                }
                errorMessage = null
            } else {
                items = emptyList()
                accessDeniedConfig = cfg
                errorMessage = err.message ?: "读取远程目录失败"
            }
        }
        loading = false
    }

    val shownItems = remember(items, showHidden, searchQuery, sortBy, sortAsc, dirsFirst) {
        filterAndSortHomeFiles(
            items = items,
            showHidden = showHidden,
            query = searchQuery,
            sortBy = sortBy,
            sortAsc = sortAsc,
            dirsFirst = dirsFirst,
        )
    }

    val visibleBaseCount = remember(items, showHidden) {
        if (showHidden) items.size else items.count { !it.name.startsWith(".") }
    }

    val breadcrumbs = remember(currentPath) { homeFileBreadcrumbs(currentPath) }
    val headerTitle = remember(currentPath) {
        val clean = currentPath.trim().trim('/')
        if (clean.isEmpty()) "全部文件" else clean.substringAfterLast('/')
    }
    val headerSubtitle = remember(loading, shownItems.size, visibleBaseCount, searchQuery) {
        when {
            loading && items.isEmpty() -> "加载中…"
            searchQuery.isNotBlank() -> "匹配 ${shownItems.size} / ${visibleBaseCount} 项"
            else -> "共${shownItems.size}项"
        }
    }

    // 活跃的远程文件下载任务，用于底部简洁状态条
    val activeHomeDownloads = remember(downloadTasks) {
        downloadTasks.values
            .filter { it.key.startsWith("homefile:") && it.isRunning }
            .sortedByDescending { it.startedAt }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // =================================================================
        // 顶部导航栏：左圆返回 + 标题/项数 + 右侧三枚圆形悬浮按钮（+ / 搜索 / 更多）
        // =================================================================
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        ) {
            HomeFilesCircleButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = if (currentPath.isEmpty()) "返回侧栏" else "上一级",
                palette = palette,
                onClick = { navigateUpOrClose() },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, end = 6.dp),
            ) {
                Text(
                    text = headerTitle,
                    color = palette.primaryText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = headerSubtitle,
                    color = palette.secondaryText,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // + 快捷操作按钮
                Box {
                    HomeFilesCircleButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "传输操作",
                        palette = palette,
                        onClick = { plusMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = plusMenuOpen,
                        onDismissRequest = { plusMenuOpen = false },
                        containerColor = palette.cardBg,
                    ) {
                        if (currentPath.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text("打包下载当前文件夹 (ZIP)", color = palette.primaryText, fontSize = 14.sp) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = palette.accentBlue, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    plusMenuOpen = false
                                    hapticTap()
                                    onDownloadHomeFolderZip(currentPath, headerTitle)
                                },
                            )
                        }
                        if (onUploadArtifact != null) {
                            DropdownMenuItem(
                                text = { Text("上传本机文件给 BOT", color = palette.primaryText, fontSize = 14.sp) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.UploadFile, contentDescription = null, tint = palette.accentBlue, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    plusMenuOpen = false
                                    onUploadArtifact.invoke()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("刷新当前目录", color = palette.primaryText, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                plusMenuOpen = false
                                refreshNonce++
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("网关访问权限配置", color = palette.primaryText, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                plusMenuOpen = false
                                accessDialogOpen = true
                            },
                        )
                    }
                }

                // 搜索按钮
                HomeFilesCircleButton(
                    icon = Icons.Rounded.Search,
                    contentDescription = "搜索文件",
                    palette = palette,
                    highlighted = searchOpen || searchQuery.isNotBlank(),
                    onClick = {
                        if (searchOpen) {
                            searchQuery = ""
                            searchOpen = false
                        } else {
                            searchOpen = true
                        }
                    },
                )

                // 更多菜单按钮
                Box {
                    HomeFilesCircleButton(
                        icon = Icons.Rounded.MoreVert,
                        contentDescription = "更多选项",
                        palette = palette,
                        onClick = { moreMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = moreMenuOpen,
                        onDismissRequest = { moreMenuOpen = false },
                        containerColor = palette.cardBg,
                    ) {
                        HomeFilesSortKey.entries.forEach { key ->
                            val selected = sortBy == key
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = key.label,
                                            color = if (selected) palette.accentBlue else palette.primaryText,
                                            fontSize = 14.sp,
                                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (selected) {
                                            Text(
                                                text = if (sortAsc) "↑" else "↓",
                                                color = palette.accentBlue,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    if (sortBy == key) sortAsc = !sortAsc
                                    else {
                                        sortBy = key
                                        sortAsc = key == HomeFilesSortKey.NAME || key == HomeFilesSortKey.TYPE
                                    }
                                    moreMenuOpen = false
                                },
                            )
                        }
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                        DropdownMenuItem(
                            text = { Text("文件夹优先", color = palette.primaryText, fontSize = 14.sp) },
                            trailingIcon = {
                                if (dirsFirst) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.accentBlue, modifier = Modifier.size(16.dp))
                                }
                            },
                            onClick = {
                                dirsFirst = !dirsFirst
                                moreMenuOpen = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("显示隐藏文件", color = palette.primaryText, fontSize = 14.sp) },
                            trailingIcon = {
                                if (showHidden) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = palette.accentBlue, modifier = Modifier.size(16.dp))
                                }
                            },
                            onClick = {
                                showHidden = !showHidden
                                moreMenuOpen = false
                            },
                        )
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                        DropdownMenuItem(
                            text = { Text("访问权限配置", color = palette.primaryText, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(17.dp))
                            },
                            onClick = {
                                moreMenuOpen = false
                                accessDialogOpen = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("打开本机下载目录", color = palette.primaryText, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(17.dp))
                            },
                            onClick = {
                                moreMenuOpen = false
                                onOpenDownloadDirectory()
                            },
                        )
                        if (onOpenArtifacts != null) {
                            DropdownMenuItem(
                                text = { Text("查看网关产物", color = palette.primaryText, fontSize = 14.sp) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Archive, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(17.dp))
                                },
                                onClick = {
                                    moreMenuOpen = false
                                    currentOnBack()
                                    onOpenArtifacts.invoke()
                                },
                            )
                        }
                        if (currentPath.isNotEmpty()) {
                            HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                            DropdownMenuItem(
                                text = { Text("返回侧栏", color = palette.primaryText, fontSize = 14.sp) },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = palette.secondaryText, modifier = Modifier.size(17.dp))
                                },
                                onClick = {
                                    moreMenuOpen = false
                                    currentOnBack()
                                },
                            )
                        }
                    }
                }
            }
        }

        // 展开式搜索栏
        AnimatedVisibility(
            visible = searchOpen,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.searchBg,
                border = BorderStroke(0.5.dp, palette.circleBtnBorder),
                shadowElevation = if (isLight) 1.5.dp else 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = palette.secondaryText,
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "搜索当前目录文件名或路径…",
                                color = palette.secondaryText,
                                fontSize = 13.5.sp,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(color = palette.primaryText, fontSize = 13.5.sp),
                            cursorBrush = SolidColor(palette.accentBlue),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除搜索",
                            tint = palette.secondaryText,
                            modifier = Modifier
                                .size(17.dp)
                                .clip(CircleShape)
                                .clickable { searchQuery = "" },
                        )
                    }
                }
            }
        }

        // =================================================================
        // 面包屑导航条（参考图左上蓝色「全部文件」）
        // =================================================================
        val crumbScroll = rememberScrollState()
        LaunchedEffect(breadcrumbs.size) {
            crumbScroll.animateScrollTo(crumbScroll.maxValue)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(crumbScroll)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            breadcrumbs.forEachIndexed { idx, (label, path) ->
                val isCurrent = idx == breadcrumbs.lastIndex
                if (idx > 0) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = palette.chevron,
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .size(14.dp),
                    )
                }
                Text(
                    text = label,
                    color = if (isCurrent) palette.accentBlue else palette.secondaryText,
                    fontSize = 13.sp,
                    fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = !isCurrent) {
                            hapticTap()
                            navigateTo(path)
                        }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                )
            }
        }

        if (whitelistOnlyRoot) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.accentBlueSoft,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "网关当前仅开放以下白名单目录，可在右上角「访问权限配置」中调整",
                    color = palette.accentBlue,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        // =================================================================
        // 主内容区：加载态 / 错误态 / 空态 / 文件列表
        // =================================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                loading && items.isEmpty() -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        CircularProgressIndicator(
                            color = palette.accentBlue,
                            strokeWidth = 2.4.dp,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("正在从网关加载远程文件…", color = palette.secondaryText, fontSize = 13.sp)
                    }
                }

                errorMessage != null -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 22.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(palette.dangerSoft),
                        ) {
                            Icon(
                                imageVector = if (accessDeniedConfig != null) Icons.Rounded.Lock else Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = palette.dangerRed,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (accessDeniedConfig != null) "网关拒绝访问该目录" else "无法读取远程目录",
                            color = palette.primaryText,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = errorMessage.orEmpty(),
                            color = palette.secondaryText,
                            fontSize = 12.5.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 18.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { refreshNonce++ },
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text("重试", color = palette.primaryText)
                            }
                            if (accessDeniedConfig != null) {
                                Button(
                                    onClick = { accessDialogOpen = true },
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentBlue),
                                ) {
                                    Text("配置权限", color = Color.White)
                                }
                            }
                        }
                    }
                }

                shownItems.isEmpty() -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 22.dp),
                    ) {
                        HomeFolderGlyph(folderName = "", modifier = Modifier.size(width = 52.dp, height = 43.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (searchQuery.isNotBlank()) "未找到匹配「$searchQuery」的文件" else "当前文件夹为空",
                            color = palette.secondaryText,
                            fontSize = 13.5.sp,
                        )
                        if (searchQuery.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { searchQuery = "" }) {
                                Text("清除筛选", color = palette.accentBlue)
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(top = 2.dp, bottom = 18.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(
                            items = shownItems,
                            key = { _, item -> "${item.kind}:${item.path}" },
                        ) { index, entry ->
                            val taskKey = homeFileDownloadKey(entry.path)
                            val task = downloadTasks[taskKey]
                            val cachedCount = if (entry.isDir) folderCounts[entry.path] else null
                            HomeFileListRow(
                                entry = entry,
                                cachedItemCount = cachedCount,
                                downloadTask = task,
                                palette = palette,
                                onRowClick = {
                                    hapticTap()
                                    if (entry.isDir) {
                                        navigateTo(entry.path)
                                    } else {
                                        actionSheetEntry = entry
                                    }
                                },
                                onRowLongClick = {
                                    hapticTap()
                                    actionSheetEntry = entry
                                },
                                onQuickDownload = {
                                    hapticTap()
                                    if (entry.isDir) {
                                        onDownloadHomeFolderZip(entry.path, entry.name)
                                    } else {
                                        onDownloadHomeFile(entry)
                                    }
                                },
                                onOpenDownloaded = {
                                    onOpenDownloaded(taskKey)
                                },
                                onCancelDownload = {
                                    onCancelDownload(taskKey)
                                },
                            )
                            if (index < shownItems.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = palette.divider,
                                    modifier = Modifier.padding(start = 66.dp, end = 12.dp),
                                )
                            }
                        }
                        if (truncated) {
                            item(key = "__truncated__") {
                                Text(
                                    text = "目录项过多，已仅展示前 ${items.size} 项",
                                    color = palette.secondaryText,
                                    fontSize = 11.5.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 底部实时传输状态浮条（有正在下载的远程文件时显示）
        if (activeHomeDownloads.isNotEmpty()) {
            val topTask = activeHomeDownloads.first()
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.cardBg,
                border = BorderStroke(0.5.dp, palette.circleBtnBorder),
                shadowElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = palette.accentBlue,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "正在下载 ${topTask.fileName}",
                            color = palette.primaryText,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (activeHomeDownloads.size > 1) {
                            Text(
                                text = "+${activeHomeDownloads.size - 1}",
                                color = palette.accentBlue,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Surface(
                            onClick = { onCancelDownload(topTask.key) },
                            shape = RoundedCornerShape(999.dp),
                            color = palette.dangerSoft,
                        ) {
                            Text(
                                text = "取消",
                                color = palette.dangerRed,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = topTask.progressDetailText,
                        color = palette.secondaryText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(5.dp))
                    val frac = topTask.fraction
                    if (frac != null) {
                        LinearProgressIndicator(
                            progress = { frac },
                            color = palette.accentBlue,
                            trackColor = palette.divider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            color = palette.accentBlue,
                            trackColor = palette.divider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }
            }
        }
    }

    // 文件 / 文件夹底部操作面板
    val selectedEntry = actionSheetEntry
    if (selectedEntry != null) {
        val taskKey = homeFileDownloadKey(selectedEntry.path)
        val task = downloadTasks[taskKey]
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actionSheetEntry = null },
            sheetState = sheetState,
            containerColor = palette.cardBg,
            contentColor = palette.primaryText,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selectedEntry.isDir) {
                        HomeFolderGlyph(
                            folderName = selectedEntry.name,
                            modifier = Modifier.size(width = 42.dp, height = 36.dp),
                        )
                    } else {
                        HomeFileGlyph(
                            entry = selectedEntry,
                            modifier = Modifier.size(width = 42.dp, height = 36.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedEntry.name,
                            color = palette.primaryText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        val detail = buildList {
                            if (selectedEntry.isFile) add(DownloadFormat.formatBytes(selectedEntry.size))
                            else add("文件夹")
                            val date = formatHomeFileDate(selectedEntry.mtimeMs)
                            if (date.isNotEmpty()) add(date)
                        }.joinToString(" · ")
                        Text(
                            text = detail,
                            color = palette.secondaryText,
                            fontSize = 12.5.sp,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "~/${selectedEntry.path}",
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                Spacer(Modifier.height(6.dp))

                if (selectedEntry.isDir) {
                    HomeFileSheetActionItem(
                        icon = Icons.Rounded.FolderOpen,
                        label = "打开文件夹",
                        palette = palette,
                        onClick = {
                            actionSheetEntry = null
                            navigateTo(selectedEntry.path)
                        },
                    )
                    HomeFileSheetActionItem(
                        icon = Icons.Rounded.FolderZip,
                        label = if (task?.isFinished == true) "重新打包下载文件夹 (ZIP)" else "打包下载整个文件夹 (ZIP) 到本机",
                        tint = palette.accentBlue,
                        palette = palette,
                        onClick = {
                            actionSheetEntry = null
                            onDownloadHomeFolderZip(selectedEntry.path, selectedEntry.name)
                        },
                    )
                    if (task?.isFinished == true) {
                        HomeFileSheetActionItem(
                            icon = Icons.Rounded.Visibility,
                            label = "打开已下载的 ZIP",
                            tint = palette.successGreen,
                            palette = palette,
                            onClick = {
                                actionSheetEntry = null
                                onOpenDownloaded(taskKey)
                            },
                        )
                    }
                } else {
                    if (task?.isFinished == true) {
                        HomeFileSheetActionItem(
                            icon = Icons.Rounded.FolderOpen,
                            label = "打开已下载文件（${task.saved?.location.orEmpty()}）",
                            tint = palette.successGreen,
                            palette = palette,
                            onClick = {
                                actionSheetEntry = null
                                onOpenDownloaded(taskKey)
                            },
                        )
                    }
                    HomeFileSheetActionItem(
                        icon = Icons.Rounded.Download,
                        label = if (task?.isFinished == true) "重新从网关下载到本机" else "从网关下载到本机",
                        tint = palette.accentBlue,
                        palette = palette,
                        onClick = {
                            actionSheetEntry = null
                            onDownloadHomeFile(selectedEntry)
                        },
                    )
                    if (isPreviewableHomeFile(selectedEntry)) {
                        HomeFileSheetActionItem(
                            icon = Icons.Rounded.Visibility,
                            label = "在线预览",
                            palette = palette,
                            onClick = {
                                actionSheetEntry = null
                                previewEntry = selectedEntry
                            },
                        )
                    }
                }

                HomeFileSheetActionItem(
                    icon = Icons.Rounded.ContentCopy,
                    label = "复制远程路径",
                    palette = palette,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("path", "~/${selectedEntry.path}"))
                        actionSheetEntry = null
                    },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    // 在线预览弹窗
    val previewTarget = previewEntry
    if (previewTarget != null) {
        HomeFilePreviewDialog(
            entry = previewTarget,
            palette = palette,
            onLoadPreview = { onPreviewHomeFile(previewTarget.path) },
            onDownload = {
                hapticTap()
                previewEntry = null
                onDownloadHomeFile(previewTarget)
            },
            onDismiss = { previewEntry = null },
        )
    }

    // 网关文件访问权限配置弹窗
    if (accessDialogOpen) {
        HomeFilesAccessDialog(
            palette = palette,
            initial = accessDeniedConfig,
            onLoadConfig = onFetchHomeFilesConfig,
            onSaveConfig = { enabled, allowRoot, paths ->
                val res = onSaveHomeFilesConfig(enabled, allowRoot, paths)
                if (res.isSuccess) {
                    accessDialogOpen = false
                    refreshNonce++
                }
                res
            },
            onDismiss = { accessDialogOpen = false },
        )
    }
}

@Composable
private fun HomeFilesCircleButton(
    icon: ImageVector,
    contentDescription: String,
    palette: HomeFilesPalette,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        shape = CircleShape,
        color = if (highlighted) palette.accentBlueSoft else palette.circleBtnBg,
        border = BorderStroke(0.5.dp, if (highlighted) palette.accentBlue.copy(alpha = 0.35f) else palette.circleBtnBorder),
        shadowElevation = 2.5.dp,
        modifier = Modifier.size(36.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (highlighted) palette.accentBlue else palette.primaryText,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeFileListRow(
    entry: BotModeModels.HomeFileEntry,
    cachedItemCount: Int?,
    downloadTask: DownloadTaskState?,
    palette: HomeFilesPalette,
    onRowClick: () -> Unit,
    onRowLongClick: () -> Unit,
    onQuickDownload: () -> Unit,
    onOpenDownloaded: () -> Unit,
    onCancelDownload: () -> Unit = {},
) {
    val alias = remember(entry.name, entry.isDir) {
        if (entry.isDir) homeFolderChineseAlias(entry.name) else null
    }
    val dateText = remember(entry.mtimeMs) { formatHomeFileDate(entry.mtimeMs) }
    val baseMetaText = remember(entry, cachedItemCount, dateText) {
        val left = if (entry.isDir) {
            if (cachedItemCount != null) "${cachedItemCount}项" else "文件夹"
        } else {
            DownloadFormat.formatBytes(entry.size)
        }
        if (dateText.isNotEmpty()) "$left  |  $dateText" else left
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onRowClick,
                onLongClick = onRowLongClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (entry.isDir) {
            HomeFolderGlyph(
                folderName = entry.name,
                modifier = Modifier.size(width = 42.dp, height = 35.dp),
            )
        } else {
            HomeFileGlyph(
                entry = entry,
                modifier = Modifier.size(width = 42.dp, height = 35.dp),
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.name,
                    color = palette.primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!alias.isNullOrBlank()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = alias,
                        color = palette.secondaryText,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            when {
                downloadTask != null && downloadTask.isRunning -> {
                    Text(
                        text = downloadTask.progressDetailText,
                        color = palette.accentBlue,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    val frac = downloadTask.fraction
                    if (frac != null) {
                        LinearProgressIndicator(
                            progress = { frac },
                            color = palette.accentBlue,
                            trackColor = palette.divider,
                            modifier = Modifier
                                .fillMaxWidth(0.92f)
                                .height(2.8.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            color = palette.accentBlue,
                            trackColor = palette.divider,
                            modifier = Modifier
                                .fillMaxWidth(0.92f)
                                .height(2.8.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }

                downloadTask != null && downloadTask.isFailed -> {
                    Text(
                        text = "下载失败 · ${downloadTask.error.orEmpty().ifBlank { "点击重试" }}",
                        color = palette.dangerRed,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                downloadTask != null && downloadTask.isFinished -> {
                    Text(
                        text = "$baseMetaText  ·  已下载",
                        color = palette.secondaryText,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                else -> {
                    Text(
                        text = baseMetaText,
                        color = palette.secondaryText,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        // 右侧操作区：文件夹保持参考图的极简右箭头（ZIP 下载中/完成时展示状态），文件提供一键下载/打开按钮
        when {
            downloadTask != null && downloadTask.isRunning -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = downloadTask.percentText,
                        color = palette.accentBlue,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Surface(
                        onClick = onCancelDownload,
                        shape = RoundedCornerShape(999.dp),
                        color = palette.dangerSoft,
                    ) {
                        Text(
                            text = "取消",
                            color = palette.dangerRed,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            downloadTask != null && downloadTask.isFinished -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.accentBlueSoft,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenDownloaded),
                    ) {
                        Text(
                            text = "打开",
                            color = palette.accentBlue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        )
                    }
                    if (entry.isDir) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = palette.chevron,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            downloadTask != null && downloadTask.isFailed -> {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.dangerSoft,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onQuickDownload),
                ) {
                    Text(
                        text = "重试",
                        color = palette.dangerRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                    )
                }
            }

            entry.isDir -> {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.chevron,
                    modifier = Modifier.size(20.dp),
                )
            }

            else -> {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(palette.accentBlueSoft)
                        .clickable(onClick = onQuickDownload),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "下载到本机",
                        tint = palette.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * 复刻参考图的天蓝色圆角文件夹图标，并为常见目录（Download/Pictures/Documents 等）绘制内置浅深蓝徽章。
 */
@Composable
private fun HomeFolderGlyph(
    folderName: String,
    modifier: Modifier = Modifier,
) {
    val badgeKind = remember(folderName) {
        when (folderName.trim().lowercase(Locale.ROOT)) {
            "download", "downloads" -> "download"
            "pictures", "photos", "dcim" -> "pictures"
            "documents", "docs", "my documents" -> "documents"
            "music" -> "music"
            "movies", "videos" -> "videos"
            else -> ""
        }
    }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val r = w * 0.11f

        // 文件夹背部标签
        val backPath = Path().apply {
            moveTo(0f, h * 0.14f)
            quadraticTo(0f, 0f, r, 0f)
            lineTo(w * 0.34f, 0f)
            quadraticTo(w * 0.41f, 0f, w * 0.45f, h * 0.08f)
            lineTo(w * 0.49f, h * 0.15f)
            lineTo(w - r, h * 0.15f)
            quadraticTo(w, h * 0.15f, w, h * 0.15f + r)
            lineTo(w, h - r)
            quadraticTo(w, h, w - r, h)
            lineTo(r, h)
            quadraticTo(0f, h, 0f, h - r)
            close()
        }
        drawPath(
            path = backPath,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF47B3F8), Color(0xFF399FE8)),
                startY = 0f,
                endY = h * 0.45f,
            ),
        )

        // 前盖主体（柔和天蓝渐变）
        val frontTop = h * 0.19f
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF83D4FF), Color(0xFF5DC1FE)),
                startY = frontTop,
                endY = h,
            ),
            topLeft = Offset(0f, frontTop),
            size = Size(w, h - frontTop),
            cornerRadius = CornerRadius(r, r),
        )

        // 顶部柔和反光边线
        drawRoundRect(
            color = Color(0x66FFFFFF),
            topLeft = Offset(w * 0.04f, frontTop + h * 0.02f),
            size = Size(w * 0.92f, h * 0.045f),
            cornerRadius = CornerRadius(r * 0.5f, r * 0.5f),
        )

        // 内置目录特征图标或左上短横线（还原参考图细节）
        val emblemColor = Color(0xFF2186DF).copy(alpha = 0.72f)
        val cx = w * 0.5f
        val cy = frontTop + (h - frontTop) * 0.52f
        val strokeW = (w * 0.048f).coerceAtLeast(1.8f)

        when (badgeKind) {
            "download" -> {
                val stemTop = cy - h * 0.16f
                val stemBot = cy + h * 0.08f
                drawLine(emblemColor, Offset(cx, stemTop), Offset(cx, stemBot), strokeWidth = strokeW, cap = StrokeCap.Round)
                drawLine(emblemColor, Offset(cx - w * 0.11f, cy - h * 0.02f), Offset(cx, stemBot), strokeWidth = strokeW, cap = StrokeCap.Round)
                drawLine(emblemColor, Offset(cx + w * 0.11f, cy - h * 0.02f), Offset(cx, stemBot), strokeWidth = strokeW, cap = StrokeCap.Round)
                drawLine(
                    emblemColor,
                    Offset(cx - w * 0.14f, cy + h * 0.17f),
                    Offset(cx + w * 0.14f, cy + h * 0.17f),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }

            "pictures" -> {
                val rw = w * 0.34f
                val rh = h * 0.32f
                val left = cx - rw / 2f
                val top = cy - rh / 2f
                drawRoundRect(
                    color = emblemColor,
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    cornerRadius = CornerRadius(w * 0.05f, w * 0.05f),
                )
                drawCircle(
                    color = Color(0xFF7FD2FF),
                    radius = w * 0.038f,
                    center = Offset(left + rw * 0.30f, top + rh * 0.34f),
                )
                val mountain = Path().apply {
                    moveTo(left + rw * 0.14f, top + rh * 0.84f)
                    lineTo(left + rw * 0.42f, top + rh * 0.48f)
                    lineTo(left + rw * 0.62f, top + rh * 0.68f)
                    lineTo(left + rw * 0.74f, top + rh * 0.54f)
                    lineTo(left + rw * 0.88f, top + rh * 0.84f)
                    close()
                }
                drawPath(mountain, color = Color(0xFF7FD2FF))
            }

            "documents" -> {
                val rw = w * 0.27f
                val rh = h * 0.36f
                val left = cx - rw / 2f
                val top = cy - rh / 2f
                drawRoundRect(
                    color = emblemColor,
                    topLeft = Offset(left, top),
                    size = Size(rw, rh),
                    cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
                )
                val lineColor = Color(0xFF7FD2FF)
                val lStroke = (w * 0.032f).coerceAtLeast(1.4f)
                drawLine(lineColor, Offset(left + rw * 0.22f, top + rh * 0.36f), Offset(left + rw * 0.78f, top + rh * 0.36f), lStroke, StrokeCap.Round)
                drawLine(lineColor, Offset(left + rw * 0.22f, top + rh * 0.56f), Offset(left + rw * 0.78f, top + rh * 0.56f), lStroke, StrokeCap.Round)
                drawLine(lineColor, Offset(left + rw * 0.22f, top + rh * 0.76f), Offset(left + rw * 0.58f, top + rh * 0.76f), lStroke, StrokeCap.Round)
            }

            "music" -> {
                drawCircle(emblemColor, radius = w * 0.065f, center = Offset(cx - w * 0.05f, cy + h * 0.11f))
                drawLine(emblemColor, Offset(cx + w * 0.01f, cy + h * 0.11f), Offset(cx + w * 0.01f, cy - h * 0.14f), strokeW, StrokeCap.Round)
                drawLine(emblemColor, Offset(cx + w * 0.01f, cy - h * 0.14f), Offset(cx + w * 0.12f, cy - h * 0.09f), strokeW, StrokeCap.Round)
            }

            "videos" -> {
                val tri = Path().apply {
                    moveTo(cx - w * 0.07f, cy - h * 0.13f)
                    lineTo(cx + w * 0.12f, cy)
                    lineTo(cx - w * 0.07f, cy + h * 0.13f)
                    close()
                }
                drawPath(tri, color = emblemColor, style = Stroke(width = strokeW, join = StrokeJoin.Round))
                drawPath(tri, color = emblemColor)
            }

            else -> {
                // 默认文件夹左上短横装饰线（对应参考图普通文件夹）
                drawRoundRect(
                    color = Color(0xFF3FA3E8).copy(alpha = 0.55f),
                    topLeft = Offset(w * 0.11f, frontTop + h * 0.16f),
                    size = Size(w * 0.16f, h * 0.065f),
                    cornerRadius = CornerRadius(h * 0.03f, h * 0.03f),
                )
            }
        }
    }
}

/** 与文件夹图标比例一致的圆角文件类型图标。 */
@Composable
private fun HomeFileGlyph(
    entry: BotModeModels.HomeFileEntry,
    modifier: Modifier = Modifier,
) {
    val ext = entry.extension
    val isImage = DownloadFormat.isImage(entry.mimeType, entry.name)
    val badgeColor = remember(ext, isImage, entry.mimeType) {
        when {
            isImage -> Color(0xFF34A853)
            ext == "pdf" -> Color(0xFFE5484D)
            ext in setOf("zip", "gz", "tar", "rar", "7z") -> Color(0xFF7C5CFF)
            ext in setOf("mp4", "mov", "webm", "mkv", "avi") || entry.mimeType.startsWith("video/") -> Color(0xFFF59E0B)
            ext in setOf("mp3", "wav", "flac", "m4a", "ogg") || entry.mimeType.startsWith("audio/") -> Color(0xFFEC4899)
            ext in setOf("doc", "docx", "md", "txt", "rtf") -> Color(0xFF2563EB)
            ext in setOf("xls", "xlsx", "csv") -> Color(0xFF16A34A)
            ext in setOf("json", "yaml", "yml", "xml", "kt", "java", "py", "js", "ts", "sh", "html", "css") -> Color(0xFF0EA5E9)
            else -> Color(0xFF6B7280)
        }
    }
    val tag = remember(ext, isImage) {
        when {
            ext.isNotBlank() && ext.length <= 4 -> ext.uppercase(Locale.ROOT)
            isImage -> "IMG"
            else -> "FILE"
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier,
    ) {
        Canvas(modifier = Modifier.size(width = 36.dp, height = 40.dp)) {
            val w = size.width
            val h = size.height
            val fold = w * 0.28f
            val r = w * 0.14f
            val body = Path().apply {
                moveTo(r, 0f)
                lineTo(w - fold, 0f)
                lineTo(w, fold)
                lineTo(w, h - r)
                quadraticTo(w, h, w - r, h)
                lineTo(r, h)
                quadraticTo(0f, h, 0f, h - r)
                lineTo(0f, r)
                quadraticTo(0f, 0f, r, 0f)
                close()
            }
            drawPath(body, color = Color(0xFFFFFFFF))
            drawPath(body, color = Color(0xFFD5DAE3), style = Stroke(width = 1.4f))

            val corner = Path().apply {
                moveTo(w - fold, 0f)
                lineTo(w - fold, fold)
                lineTo(w, fold)
                close()
            }
            drawPath(corner, color = Color(0xFFE6EAF2))
        }
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = badgeColor,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 6.dp),
        ) {
            Text(
                text = tag,
                color = Color.White,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
private fun HomeFileSheetActionItem(
    icon: ImageVector,
    label: String,
    palette: HomeFilesPalette,
    tint: Color = palette.primaryText,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 4.dp, vertical = 13.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeFilePreviewDialog(
    entry: BotModeModels.HomeFileEntry,
    palette: HomeFilesPalette,
    onLoadPreview: suspend () -> Result<BotModeModels.DownloadedHomeFile>,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    var loading by remember(entry.path) { mutableStateOf(true) }
    var error by remember(entry.path) { mutableStateOf<String?>(null) }
    var imageBitmap by remember(entry.path) { mutableStateOf<ImageBitmap?>(null) }
    var textBody by remember(entry.path) { mutableStateOf<String?>(null) }

    LaunchedEffect(entry.path) {
        loading = true
        error = null
        imageBitmap = null
        textBody = null
        onLoadPreview().onSuccess { dl ->
            val isImg = DownloadFormat.isImage(dl.mimeType, dl.filename)
            if (isImg) {
                val bmp = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(dl.bytes, 0, dl.bytes.size)?.asImageBitmap()
                }
                if (bmp != null) imageBitmap = bmp else error = "图片解码失败"
            } else {
                val limit = 128 * 1024
                val slice = if (dl.bytes.size > limit) dl.bytes.copyOf(limit) else dl.bytes
                val decoded = slice.toString(Charsets.UTF_8)
                textBody = if (dl.bytes.size > limit) "$decoded\n\n…（文件较大，仅预览前 128 KB，可点击下载查看完整内容）" else decoded
            }
        }.onFailure { err ->
            error = err.message ?: "加载预览失败"
        }
        loading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.cardBg,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(min = 240.dp, max = 560.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = entry.name,
                        color = palette.primaryText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onDownload) {
                        Text("下载", color = palette.accentBlue, fontWeight = FontWeight.Medium)
                    }
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.secondaryText,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                    )
                }
                HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                Spacer(Modifier.height(10.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 180.dp),
                ) {
                    when {
                        loading -> CircularProgressIndicator(color = palette.accentBlue, strokeWidth = 2.2.dp, modifier = Modifier.size(26.dp))
                        error != null -> Text(error.orEmpty(), color = palette.dangerRed, fontSize = 13.sp, textAlign = TextAlign.Center)
                        imageBitmap != null -> Image(
                            bitmap = imageBitmap!!,
                            contentDescription = entry.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        textBody != null -> SelectionContainer {
                            Text(
                                text = textBody.orEmpty(),
                                color = palette.primaryText,
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 18.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeFilesAccessDialog(
    palette: HomeFilesPalette,
    initial: BotModeModels.HomeFilesAccessConfig?,
    onLoadConfig: suspend () -> Result<BotModeModels.HomeFilesAccessConfig>,
    onSaveConfig: suspend (Boolean, Boolean, List<String>) -> Result<BotModeModels.HomeFilesAccessConfig>,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }
    var allowRoot by remember { mutableStateOf(initial?.allowRoot ?: true) }
    var pathsText by remember { mutableStateOf(initial?.allowedPaths?.joinToString("\n").orEmpty()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        loading = true
        onLoadConfig().onSuccess { cfg ->
            enabled = cfg.enabled
            allowRoot = cfg.allowRoot
            pathsText = cfg.allowedPaths.joinToString("\n")
        }.onFailure { err ->
            notice = err.message ?: "读取权限配置失败"
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = palette.cardBg,
        titleContentColor = palette.primaryText,
        textContentColor = palette.primaryText,
        title = { Text("网关文件访问权限", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "控制 dsh-quay-bot 网关允许浏览和下载的宿主机用户目录范围。",
                    color = palette.secondaryText,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(color = palette.accentBlue, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Text("正在读取网关配置…", color = palette.secondaryText, fontSize = 12.5.sp)
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("启用远程文件传输", color = palette.primaryText, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("允许访问用户主目录", color = palette.primaryText, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Switch(checked = allowRoot, onCheckedChange = { allowRoot = it })
                    }
                    Text(
                        text = "白名单子目录（每行一个相对路径，留空表示整个主目录）",
                        color = palette.secondaryText,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = pathsText,
                        onValueChange = { pathsText = it },
                        placeholder = { Text("Documents\nDownloads", fontSize = 13.sp) },
                        minLines = 3,
                        maxLines = 5,
                        textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!notice.isNullOrBlank()) {
                    Text(notice.orEmpty(), color = palette.dangerRed, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !loading && !saving,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentBlue),
                onClick = {
                    saving = true
                    notice = null
                    scope.launch {
                        val list = pathsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        onSaveConfig(enabled, allowRoot, list).onFailure { err ->
                            notice = err.message ?: "保存失败"
                        }
                        saving = false
                    }
                },
            ) {
                Text(if (saving) "保存中…" else "保存", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text("取消", color = palette.secondaryText)
            }
        },
    )
}
