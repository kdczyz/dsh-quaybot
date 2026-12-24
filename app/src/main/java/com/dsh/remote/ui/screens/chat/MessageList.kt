package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 消息列表：原 ChatReplicaScreen.kt 里主页面 LazyColumn 的原样抽出。
// 浅色模式（豆包 App 浅色风格）：
// 用户气泡右对齐，浅天空蓝 #DCEBFE，深灰黑文字，不对称圆角（左上/左下/右下 18dp，
// 右上 5dp 锐化），最大宽 80%，右下角外侧半重叠一个白色圆形点赞徽章；
// AI 气泡左对齐，浅冷灰 #E9EBEE，大圆角（左上 6dp，其余 18dp），内边距 12/16dp；
// IP 高亮逻辑（203.0.113.20 蓝色+下划线）保持不变；
// 带 card 的消息渲染富媒体/任务卡片：浅灰圆角卡片，上为图片预览区，
// 下为左图标 + 标题（加粗 15sp）+ 副标题（浅灰 12sp）+ 右侧三点。
@Composable
internal fun ReplicaMessageList(
    messages: List<ReplicaMessage>,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = 88.dp,
        bottom = 96.dp,
    ),
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        // 顶部留白给悬浮顶栏（状态栏 + 顶栏约 80dp），底部留白给悬浮输入胶囊
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(messages) { msg ->
            if (msg.card != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .background(BubbleGray, RoundedCornerShape(16.dp))
                            .padding(12.dp)
                    ) {
                        // 上半部分：圆角图片预览区，左右留出内边距
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .background(PreviewGray, RoundedCornerShape(12.dp))
                        ) {
                            Icon(Icons.Filled.Image, contentDescription = "预览", tint = TextGray, modifier = Modifier.size(36.dp))
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        // 下半部分：左图标 + 标题 + 副标题 + 右侧三点
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Description, contentDescription = "文档", tint = TextWhite, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(msg.card.title, color = TextWhite, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text(msg.card.subtitle, color = TextGray, fontSize = 12.sp)
                            }
                            Icon(Icons.Filled.MoreHoriz, contentDescription = "更多", tint = TextGray, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            } else if (msg.isUser) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Box {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.8f)
                                .background(
                                    BubbleBlue,
                                    RoundedCornerShape(topStart = 18.dp, topEnd = 5.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            SelectionContainer {
                                Text(com.dsh.remote.ui.md.InjectedContext.strip(msg.text), color = TextWhite, fontSize = 16.sp, lineHeight = 24.sp)
                            }
                        }
                        // 互动角标：气泡右下角边缘外侧半重叠的迷你圆形白色徽章，内放点赞 emoji
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = 6.dp, y = 6.dp)
                                .size(24.dp)
                                .shadow(2.dp, CircleShape)
                                .background(SurfaceWhite, CircleShape)
                                .border(1.dp, BorderLight, CircleShape)
                        ) {
                            Icon(
                                Icons.Filled.ThumbUp,
                                contentDescription = "点赞",
                                tint = TextGray,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .background(
                                BubbleGray,
                                RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        SelectionContainer {
                            if (msg.text.contains("203.0.113.20")) {
                                Text(
                                    text = buildAnnotatedString {
                                        val parts = msg.text.split("203.0.113.20")
                                        append(parts[0])
                                        withStyle(SpanStyle(color = LinkBlue, textDecoration = TextDecoration.Underline)) { append("203.0.113.20") }
                                        if (parts.size > 1) append(parts[1])
                                    },
                                    color = TextWhite, fontSize = 16.sp, lineHeight = 24.sp
                                )
                            } else {
                                Text(com.dsh.remote.ui.md.InjectedContext.strip(msg.text), color = TextWhite, fontSize = 16.sp, lineHeight = 24.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
