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
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.R

/** 顶栏左右按钮与侧栏顶部圆按钮同尺寸（52dp）：左圆直径、右侧胶囊高度一致。 */
private val TopBarButtonSize: androidx.compose.ui.unit.Dp = 52.dp

/**
 * 悬浮顶栏：左菜单 + 中间连接状态胶囊提示（正在连接中 / 连接成功 / 异常可重连）+ 右上角胶囊
 * （标准模式：左新建会话 / 右三点展开侧边栏；BOT 模式：虚拟屏幕入口）。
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
) {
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
                    imageVector = Icons.Filled.DesktopWindows,
                    contentDescription = "虚拟屏幕",
                    tint = LinkBlue,
                    modifier = Modifier.size(21.dp),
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
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = TopBarButtonSize, height = TopBarButtonSize)
                        .clickable(onClick = onInviteClick),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreHoriz,
                        contentDescription = "更多",
                        tint = TextWhite,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}
