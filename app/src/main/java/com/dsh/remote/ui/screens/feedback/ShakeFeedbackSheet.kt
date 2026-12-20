package com.dsh.remote.ui.screens.feedback

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.feedback.FeedbackRules
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.ChipBg
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import kotlinx.coroutines.launch

private val FEEDBACK_CATEGORIES = listOf(
    "功能建议",
    "问题反馈",
    "界面体验",
    "其他",
)

/**
 * 摇一摇反馈抽屉：从屏幕下方弹出「问题反馈与建议」页面。
 *
 * 交互约定：
 * - 内容非空才允许发送，发送请求交给本机反馈服务器；
 * - 关闭后不保留冷却，下次摇动手机可再次弹出。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShakeFeedbackSheet(
    onSubmit: suspend (category: String?, text: String, contact: String?) -> Result<Unit>,
    onClose: () -> Unit,
) {
    var sending by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> !(sending && target == SheetValue.Hidden) },
    )
    val scope = rememberCoroutineScope()
    var category by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || sending) return
        sending = true
        errorMessage = null
        scope.launch {
            val result = onSubmit(
                category,
                trimmed,
                contact.trim().takeIf { it.isNotEmpty() },
            )
            sending = false
            result.onSuccess {
                text = ""
                category = null
                contact = ""
                Toast.makeText(context, "反馈已发送到本机服务器", Toast.LENGTH_SHORT).show()
                onClose()
            }.onFailure { err ->
                errorMessage = err.message?.takeIf { it.isNotBlank() } ?: "发送失败，请稍后重试"
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!sending) onClose()
        },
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
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = LinkBlue.copy(alpha = 0.12f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = null,
                            tint = LinkBlue,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "问题反馈与建议",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextWhite,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "你的反馈会发送到本机服务器",
                        fontSize = 12.5.sp,
                        color = TextGray,
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(enabled = !sending) { onClose() },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "关闭",
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "反馈类型（选填）",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = TextWhite,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FEEDBACK_CATEGORIES.forEach { label ->
                    val active = category == label
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (active) LinkBlue else ChipBg,
                        border = BorderStroke(1.dp, if (active) LinkBlue else BorderLight),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !sending) {
                                category = if (active) null else label
                                errorMessage = null
                            },
                    ) {
                        Text(
                            text = label,
                            color = if (active) Color.White else TextWhite,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = "反馈内容",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = TextWhite,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { value ->
                    if (value.length <= FeedbackRules.MAX_TEXT_CHARS) {
                        text = value
                        errorMessage = null
                    }
                },
                enabled = !sending,
                minLines = 4,
                maxLines = 8,
                shape = RoundedCornerShape(14.dp),
                placeholder = {
                    Text(
                        text = "请描述你遇到的问题、复现步骤或改进建议…",
                        color = TextGray,
                        fontSize = 13.5.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextWhite,
                    unfocusedTextColor = TextWhite,
                    disabledTextColor = TextWhite.copy(alpha = 0.65f),
                    focusedBorderColor = LinkBlue,
                    unfocusedBorderColor = BorderLight,
                    disabledBorderColor = BorderLight.copy(alpha = 0.6f),
                    cursorColor = LinkBlue,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${text.length}/${FeedbackRules.MAX_TEXT_CHARS}",
                color = TextGray,
                fontSize = 11.5.sp,
                modifier = Modifier.align(Alignment.End),
            )

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = contact,
                onValueChange = { value ->
                    if (value.length <= FeedbackRules.MAX_CONTACT_CHARS) {
                        contact = value
                        errorMessage = null
                    }
                },
                enabled = !sending,
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = {
                    Text(
                        text = "联系方式（选填，便于回访）",
                        color = TextGray,
                        fontSize = 13.5.sp,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = TextWhite,
                    unfocusedTextColor = TextWhite,
                    disabledTextColor = TextWhite.copy(alpha = 0.65f),
                    focusedBorderColor = LinkBlue,
                    unfocusedBorderColor = BorderLight,
                    disabledBorderColor = BorderLight.copy(alpha = 0.6f),
                    cursorColor = LinkBlue,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            errorMessage?.let { message ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = message,
                    color = Color(0xFFEF4444),
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { submit() },
                enabled = text.isNotBlank() && !sending,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LinkBlue,
                    contentColor = Color.White,
                    disabledContainerColor = LinkBlue.copy(alpha = 0.35f),
                    disabledContentColor = Color.White.copy(alpha = 0.75f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                if (sending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("发送中…", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("发送反馈", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
