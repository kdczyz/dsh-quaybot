package com.dsh.remote.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.AgentBrand
import com.dsh.remote.ui.screens.chat.AgentBrandMark
import com.dsh.remote.ui.screens.chat.ChipBg
import com.dsh.remote.ui.screens.chat.DshTheme
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite

/**
 * 「添加主机」二级菜单：SSH 链接 / 网关连接 / QuayRemote 账号 / 本机 DSH。
 * 所有添加入口（主机胶囊、空态按钮、横幅）统一先走这里，再进入对应的表单。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddHostMenu(
    onSsh: () -> Unit,
    onGateway: () -> Unit,
    onQuayRemote: () -> Unit,
    onLocalDsh: () -> Unit = {},
    onCodex: () -> Unit = {},
    onAntigravity: () -> Unit = {},
    onHermes: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("添加主机", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                    Spacer(Modifier.height(2.dp))
                    Text("选择连接方式", fontSize = 12.5.sp, color = TextGray)
                }
                Surface(
                    shape = CircleShape,
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "关闭菜单",
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            AddHostMenuItem(
                icon = Icons.Filled.Terminal,
                title = "SSH 链接",
                subtitle = "user@host:port + 密码或私钥，客户端托管隧道",
                onClick = onSsh,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.Terminal,
                title = "Codex 桌面远程（SSH）",
                subtitle = "复刻官方桌面协议挂载共享守护进程，实时同步会话与审批",
                onClick = onCodex,
                brand = AgentBrand.CODEX,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.Terminal,
                title = "Antigravity 桌面远程（SSH）",
                subtitle = "直连远端桌面 language_server（ConnectRPC），实时同步与完整会话管理",
                onClick = onAntigravity,
                brand = AgentBrand.ANTIGRAVITY,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.Cloud,
                title = "Hermes Agent",
                subtitle = "QuayRemote 中继（E2EE）、直连或 SSH 隧道连接 Hermes，沿用账号密码认证",
                onClick = onHermes,
                brand = AgentBrand.HERMES,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.Public,
                title = "网关连接",
                subtitle = "粘贴 https://host/?token=… 或 #k=… 链接，通过 URL 直连网关",
                onClick = onGateway,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.Cloud,
                title = "QuayRemote 账号",
                subtitle = "登录中转账号，自动发现并连接账号下的设备",
                onClick = onQuayRemote,
            )
            Spacer(Modifier.height(8.dp))
            AddHostMenuItem(
                icon = Icons.Filled.PhoneAndroid,
                title = "本机 DSH",
                subtitle = "在手机本机一键部署并自托管 DSH，自动检测并绑定连接",
                onClick = onLocalDsh,
                brand = AgentBrand.DSH,
            )
        }
    }
}

@Composable
private fun AddHostMenuItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    highlight: Boolean = false,
    brand: AgentBrand? = null,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlight) LinkBlue.copy(alpha = 0.12f) else ChipBg,
        border = BorderStroke(1.dp, if (highlight) LinkBlue.copy(alpha = 0.55f) else BorderLight),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (highlight) LinkBlue.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.06f)),
            ) {
                if (brand != null) {
                    AgentBrandMark(
                        brand = brand,
                        light = DshTheme.isLight,
                        size = 20.dp,
                    )
                } else {
                    Icon(icon, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(19.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 11.5.sp, lineHeight = 16.sp, color = TextGray)
            }
        }
    }
}
