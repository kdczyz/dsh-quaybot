package com.dsh.remote.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.R

/** 顶栏左右按钮与侧栏顶部圆按钮同尺寸（52dp）：左圆直径、右侧胶囊高度一致。 */
private val TopBarButtonSize: androidx.compose.ui.unit.Dp = 52.dp

/** 二级菜单图标统一为 20dp、1.75 描边、圆角端点的 Lucide 线性图标。 */
private val TopBarMenuIconSize = 20.dp
private const val TopBarMenuStrokeWidth = 1.75f

/**
 * 右上角二级菜单共用的 Lucide 图标集。
 * 所有图标保持同一 24×24 viewport、无实心填充、1.75 圆角描边。
 */
private object TopBarMenuIcons {
    private fun lucideIcon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = "TopBarLucide_$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            paths.forEach { pathData ->
                addPath(
                    pathData = PathParser().parsePathString(pathData).toNodes(),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = TopBarMenuStrokeWidth,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val Ellipsis: ImageVector by lazy {
        lucideIcon(
            "Ellipsis",
            "M5 12a1 1 0 1 0 2 0a1 1 0 1 0-2 0",
            "M11 12a1 1 0 1 0 2 0a1 1 0 1 0-2 0",
            "M17 12a1 1 0 1 0 2 0a1 1 0 1 0-2 0",
        )
    }

    // Lucide folder-open
    val FolderOpen: ImageVector by lazy {
        lucideIcon(
            "FolderOpen",
            "m6 14 1.5-2.9A2 2 0 0 1 9.24 10H20a2 2 0 0 1 1.94 2.5l-1.54 6a2 2 0 0 1-1.95 1.5H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H18a2 2 0 0 1 2 2v2",
        )
    }

    // Lucide monitor
    val Monitor: ImageVector by lazy {
        lucideIcon(
            "Monitor",
            "M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z",
            "M8 21h8",
            "M12 17v4",
        )
    }

    // Lucide pin
    val Pin: ImageVector by lazy {
        lucideIcon(
            "Pin",
            "M12 17v5",
            "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1v3.76Z",
        )
    }

    // Lucide pencil
    val Pencil: ImageVector by lazy {
        lucideIcon(
            "Pencil",
            "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z",
            "m15 5 4 4",
        )
    }

    // Lucide copy
    val Copy: ImageVector by lazy {
        lucideIcon(
            "Copy",
            "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2Z",
            "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
        )
    }

    // Lucide archive
    val Archive: ImageVector by lazy {
        lucideIcon(
            "Archive",
            "M3 3h18a1 1 0 0 1 1 1v3a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Z",
            "M4 9v10a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V9",
            "M10 13h4",
        )
    }

    // Lucide archive-arrow-up（取消归档）
    val Unarchive: ImageVector by lazy {
        lucideIcon(
            "ArchiveArrowUp",
            "M12 13v8",
            "M20 8v11a2 2 0 0 1-2 2h-2",
            "M4 8v11a2 2 0 0 0 2 2h2",
            "m9 16 3-3 3 3",
            "M3 3h18a1 1 0 0 1 1 1v3a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Z",
        )
    }
}

/**
 * 悬浮顶栏：左菜单 + 中间连接状态胶囊提示（正在连接中 / 连接成功 / 异常可重连）+ 右上角胶囊
 * （标准模式：左新建会话 / 右三点展开会话二级菜单；BOT 模式：虚拟屏幕入口）。
 */
@Composable
internal fun ReplicaTopBar(
    modifier: Modifier = Modifier,
    avatarExpanded: Boolean = false,
    onAvatarClick: () -> Unit = {},
    avatarSize: androidx.compose.ui.unit.Dp = 44.dp,
    nameExpanded: Boolean = false,
    onNameClick: () -> Unit = {},
    nameHPadding: androidx.compose.ui.unit.Dp = 10.dp,
    nameVPadding: androidx.compose.ui.unit.Dp = 3.dp,
    connectionBannerText: String? = null,
    connectionBannerBusy: Boolean = false,
    connectionBannerSuccess: Boolean = false,
    connectionBannerError: Boolean = false,
    onBannerClick: () -> Unit = {},
    isBotMode: Boolean = false,
    onMenuClick: () -> Unit,
    onNewSessionClick: () -> Unit = {},
    onInviteClick: () -> Unit,
    // 当前会话上下文：三点二级菜单（置顶 / 重命名 / 复制会话串 ID / 归档）需要
    sessionId: String = "",
    sessionTitle: String = "",
    sessionPinned: Boolean = false,
    sessionArchived: Boolean = false,
    onSessionPinToggle: () -> Unit = {},
    onSessionRename: (String) -> Unit = {},
    onSessionArchive: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onOpenTerminal: (() -> Unit)? = null,
    onOpenArtifacts: (() -> Unit)? = null,
    onShowScreen: () -> Unit = {},
) {
    // 重命名弹窗状态放在顶栏作用域：菜单行和弹窗都在这里，避免局部 lambda 状态作用域错位
    var renameOpen by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf(sessionTitle) }
    Box(modifier = modifier.fillMaxWidth().height(TopBarButtonSize)) {
        IconButton(
            onClick = onMenuClick,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(TopBarButtonSize)
                .shadow(
                    elevation = 6.dp,
                    shape = CircleShape,
                    clip = false,
                    ambientColor = Color(0xFF6B7280).copy(alpha = 0.38f),
                    spotColor = Color(0xFF6B7280).copy(alpha = 0.52f),
                )
                .clip(CircleShape)
                .background(TopControlBg),
        ) {
            Icon(Icons.Filled.Menu, contentDescription = "菜单", tint = TextWhite, modifier = Modifier.size(24.dp))
        }

        AnimatedVisibility(
            visible = !connectionBannerText.isNullOrBlank(),
            enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.92f, animationSpec = tween(220)),
            exit = fadeOut(tween(260)) + scaleOut(targetScale = 0.94f, animationSpec = tween(260)),
            // 给右上角双按钮胶囊让位：只占左侧菜单与右侧胶囊之间的可用宽度，窄屏不压字
            modifier = Modifier
                .align(Alignment.Center)
                .padding(start = 56.dp, end = 108.dp),
        ) {
            val dotColor = when {
                connectionBannerError -> Color(0xFFEF4444)
                connectionBannerSuccess -> Color(0xFF22C55E)
                else -> LinkBlue
            }
            val borderColor = when {
                connectionBannerError -> Color(0xFFEF4444).copy(alpha = 0.35f)
                connectionBannerSuccess -> Color(0xFF22C55E).copy(alpha = 0.35f)
                else -> BorderLight
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SurfaceWhite.copy(alpha = 0.95f),
                border = BorderStroke(1.dp, borderColor),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .widthIn(max = 220.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(enabled = connectionBannerError, onClick = onBannerClick),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    if (connectionBannerBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = LinkBlue,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                    }
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = connectionBannerText.orEmpty(),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (isBotMode) {
            IconButton(
                onClick = onInviteClick,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(TopBarButtonSize)
                    .shadow(
                        elevation = 6.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Color(0xFF6B7280).copy(alpha = 0.38f),
                        spotColor = Color(0xFF6B7280).copy(alpha = 0.52f),
                    )
                    .clip(CircleShape)
                    .background(TopControlBg),
            ) {
                Icon(
                    imageVector = TopBarMenuIcons.Monitor,
                    contentDescription = "虚拟屏幕",
                    tint = LinkBlue,
                    modifier = Modifier.size(TopBarMenuIconSize),
                )
            }
        } else {
            // 标准模式右上角胶囊：左「新建会话」（落在当前工作区）+ 右「三点」展开侧边栏。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(TopBarButtonSize)
                    .shadow(
                        elevation = 6.dp,
                        shape = RoundedCornerShape(999.dp),
                        clip = false,
                        ambientColor = Color(0xFF6B7280).copy(alpha = 0.38f),
                        spotColor = Color(0xFF6B7280).copy(alpha = 0.52f),
                    )
                    .clip(RoundedCornerShape(999.dp))
                    .background(TopControlBg),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = TopBarButtonSize, height = TopBarButtonSize)
                        // 外轮廓由父 Row 的胶囊 clip 统一裁切；按钮本体不再单独 clip，避免非对称圆角裁剪影响触控命中
                        .clickable(onClick = onNewSessionClick),
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_sb_compose),
                        contentDescription = "新建会话",
                        tint = TextWhite,
                        modifier = Modifier.size(20.dp),
                    )
                }
                val clipboard = LocalClipboardManager.current
                val context = LocalContext.current
                var moreMenuOpen by remember { mutableStateOf(false) }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = TopBarButtonSize, height = TopBarButtonSize)
                        .clickable {
                            moreMenuOpen = true
                            onInviteClick()
                        },
                ) {
                    Icon(
                        imageVector = TopBarMenuIcons.Ellipsis,
                        contentDescription = "更多",
                        tint = TextWhite,
                        modifier = Modifier.size(TopBarMenuIconSize),
                    )

                    // 右上角三点二级菜单：文件 / 显示屏幕 / 置顶 / 重命名 / 复制会话串 ID / 归档
                    DropdownMenu(
                        expanded = moreMenuOpen,
                        onDismissRequest = { moreMenuOpen = false },
                        containerColor = SurfaceWhite,
                        shape = RoundedCornerShape(16.dp),
                        shadowElevation = 10.dp,
                        modifier = Modifier.width(188.dp),
                    ) {
                        DropdownMenuItem(
                            text = { Text("文件", color = TextWhite, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = TopBarMenuIcons.FolderOpen,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                onOpenFiles()
                            },
                        )
                        if (onOpenTerminal != null) {
                            DropdownMenuItem(
                                text = { Text("终端", color = TextWhite, fontSize = 14.sp) },
                                onClick = {
                                    moreMenuOpen = false
                                    onOpenTerminal.invoke()
                                },
                            )
                        }
                        if (onOpenArtifacts != null) {
                            DropdownMenuItem(
                                text = { Text("产物", color = TextWhite, fontSize = 14.sp) },
                                onClick = {
                                    moreMenuOpen = false
                                    onOpenArtifacts.invoke()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("显示屏幕", color = TextWhite, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = TopBarMenuIcons.Monitor,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                onShowScreen()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (sessionPinned) "取消置顶" else "置顶",
                                    color = TextWhite,
                                    fontSize = 14.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = TopBarMenuIcons.Pin,
                                    contentDescription = null,
                                    tint = if (sessionPinned) LinkBlue else TextWhite,
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                onSessionPinToggle()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("重命名", color = TextWhite, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = TopBarMenuIcons.Pencil,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                renameText = sessionTitle
                                renameOpen = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("复制对话串 ID", color = TextWhite, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = TopBarMenuIcons.Copy,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                if (sessionId.isNotBlank()) {
                                    clipboard.setText(AnnotatedString(sessionId))
                                    android.widget.Toast
                                        .makeText(context, "会话串 ID 已复制", android.widget.Toast.LENGTH_SHORT)
                                        .show()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (sessionArchived) "取消归档" else "归档",
                                    color = Color(0xFFEF4444),
                                    fontSize = 14.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (sessionArchived) {
                                        TopBarMenuIcons.Unarchive
                                    } else {
                                        TopBarMenuIcons.Archive
                                    },
                                    contentDescription = null,
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(TopBarMenuIconSize),
                                )
                            },
                            onClick = {
                                moreMenuOpen = false
                                onSessionArchive()
                            },
                        )
                    }
                }
            }
        }
    }

    // 二级菜单里的重命名会话弹窗：确认后回传给当前会话动作
    if (renameOpen) {
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("重命名会话", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold) },
            confirmButton = {
                TextButton(onClick = {
                    val next = renameText.trim()
                    if (next.isNotBlank() && sessionId.isNotBlank()) onSessionRename(next)
                    renameOpen = false
                }) { Text("保存", color = LinkBlue) }
            },
            dismissButton = {
                TextButton(onClick = { renameOpen = false }) { Text("取消", color = TextGray) }
            },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("会话名称") },
                    modifier = Modifier.width(260.dp),
                )
            },
        )
    }
}
