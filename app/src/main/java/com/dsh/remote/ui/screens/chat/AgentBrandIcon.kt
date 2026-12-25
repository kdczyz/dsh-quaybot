package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dsh.remote.R
import com.dsh.remote.gateway.ConnectionKind

/** 连接所属 App 的官方品牌标志（几何取自厂商公开的官方 SVG / 官方 Logo，不自绘）。 */
internal enum class AgentBrand {
    DSH,
    CODEX,
    ANTIGRAVITY,
    HERMES,
}

/** 把连接类型归一到四个 App 品牌；SSH / 网关 / 本机自托管都属于 DSH。 */
internal fun ConnectionKind.toAgentBrand(): AgentBrand = when (this) {
    ConnectionKind.CODEX -> AgentBrand.CODEX
    ConnectionKind.ANTIGRAVITY -> AgentBrand.ANTIGRAVITY
    ConnectionKind.HERMES -> AgentBrand.HERMES
    else -> AgentBrand.DSH
}

/**
 * 统一绘制官方 App 图标：
 * DSH 鱼形、Codex（OpenAI）结形按主题前色着色；Antigravity 保留官方渐变原色；
 * Hermes 使用官方 app icon（浅色主题白底、深色主题墨底，取自 hermes-agent 仓库 icon/icon-dark）。
 * [size] 是视觉基准尺寸，内部按各家图形的留白比例做轻微补偿，保证并排看起来一样大。
 */
@Composable
internal fun AgentBrandMark(
    brand: AgentBrand,
    light: Boolean,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val tint = if (light) Color(0xFF181C24) else Color(0xFFF0F2F7)
    val markSize = when (brand) {
        AgentBrand.DSH -> size
        AgentBrand.CODEX -> size * 1.04f
        AgentBrand.ANTIGRAVITY -> size * 1.16f
        AgentBrand.HERMES -> size
    }
    when (brand) {
        AgentBrand.DSH -> Icon(
            painter = painterResource(id = R.drawable.ic_agent_dsh),
            contentDescription = contentDescription,
            tint = tint,
            modifier = modifier.size(markSize),
        )
        AgentBrand.CODEX -> Icon(
            painter = painterResource(id = R.drawable.ic_agent_codex),
            contentDescription = contentDescription,
            tint = tint,
            modifier = modifier.size(markSize),
        )
        AgentBrand.ANTIGRAVITY -> Image(
            painter = painterResource(id = R.drawable.ic_agent_antigravity),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(markSize),
        )
        AgentBrand.HERMES -> Image(
            painter = painterResource(
                id = if (light) R.drawable.ic_agent_hermes_light else R.drawable.ic_agent_hermes_dark,
            ),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(markSize),
        )
    }
}
