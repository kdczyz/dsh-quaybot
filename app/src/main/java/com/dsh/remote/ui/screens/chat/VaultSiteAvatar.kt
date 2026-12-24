package com.dsh.remote.ui.screens.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** 站点头像底色：按域名哈希取色，同一站点每次进来颜色一致。 */
private val VaultAvatarTints: List<Color> get() = if (DshTheme.isLight) {
    listOf(
        Color(0xFF3B7BFF), Color(0xFF12A594), Color(0xFFE08A00),
        Color(0xFF8B5CF6), Color(0xFF64748B), Color(0xFF1FA97A),
    )
} else {
    listOf(
        Color(0xFF5B8DFF), Color(0xFF2BBFAB), Color(0xFFF2A33C),
        Color(0xFFA78BFA), Color(0xFF94A3B8), Color(0xFF35C893),
    )
}

/** web 来源里可展示的站点域名；解析不出 host 就截一段可读文本。 */
internal fun vaultSiteHost(origin: String): String = runCatching {
    URI(origin.trim()).host?.takeIf { it.isNotBlank() }
}.getOrNull()
    ?: origin.trim()
        .removePrefix("https://").removePrefix("http://")
        .substringBefore('/')
        .take(64)

/**
 * 站点头像：web 来源优先加载真实 favicon（Google 公共图标服务，超时即弃），
 * 离线或取不到时回落「首字母 + 域名哈希色」底片；App 窗口来源直接用首字母底片。
 * 位图与失败结果按 host 记忆，整个会话内复用，不重复联网。
 */
@Composable
internal fun VaultSiteAvatar(
    origin: String,
    originKind: String,
    modifier: Modifier = Modifier,
    corner: androidx.compose.ui.unit.Dp = 13.dp,
) {
    val isApp = originKind == "app"
    val host = remember(origin) { vaultSiteHost(origin) }
    var bmp by remember(host) { mutableStateOf(VaultFaviconStore.bitmap(host)) }
    LaunchedEffect(host) {
        if (!isApp && host.isNotBlank() && bmp == null && !VaultFaviconStore.isFailed(host)) {
            bmp = VaultFaviconStore.fetch(host)
        }
    }
    val tint = remember(origin) { vaultSiteTint(origin) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(tint.copy(alpha = if (DshTheme.isLight) 0.12f else 0.20f)),
        contentAlignment = Alignment.Center,
    ) {
        val current = bmp
        if (current != null && !isApp) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(6.dp),
            )
        } else {
            Text(
                text = vaultSiteLetter(origin),
                color = tint,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

internal fun vaultSiteLetter(origin: String): String {
    val host = vaultSiteHost(origin).removePrefix("www.")
    return host.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "•"
}

internal fun vaultSiteTint(origin: String): Color {
    val hash = origin.trim().lowercase().fold(0) { acc, c -> (acc * 31 + c.code) and 0x7FFFFFFF }
    val tints = VaultAvatarTints
    return tints[hash % tints.size]
}

/** favicon 抓取与缓存：只有站点图标这一件事，与密码箱数据通路无关。 */
internal object VaultFaviconStore {
    private val cache = ConcurrentHashMap<String, Bitmap>()
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val client by lazy {
        com.dsh.remote.net.QuayHttpPool.isolated(
            connectTimeoutSec = 2,
            readTimeoutSec = 3,
            callTimeoutSec = 5,
        )
    }

    fun bitmap(host: String): Bitmap? = cache[host]

    fun isFailed(host: String): Boolean = failed.contains(host)

    suspend fun fetch(host: String): Bitmap? = withContext(Dispatchers.IO) {
        cache[host]?.let { return@withContext it }
        if (failed.contains(host)) return@withContext null
        val urls = listOf(
            "https://www.google.com/s2/favicons?sz=64&domain=$host",
            "https://icons.duckduckgo.com/ip3/$host.ico",
        )
        for (url in urls) {
            val decoded = runCatching {
                val bytes = com.dsh.remote.net.QuayHttpPool.fetchBytes(
                    client = client,
                    url = url,
                    maxBytes = com.dsh.remote.net.QuayHttpPool.FAVICON_MAX_BYTES,
                    userAgent = "QuayBot",
                ) ?: return@runCatching null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
            if (decoded != null && decoded.width > 0) {
                cache[host] = decoded
                return@withContext decoded
            }
        }
        failed.add(host)
        null
    }
}
