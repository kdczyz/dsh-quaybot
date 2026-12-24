package com.dsh.remote.ui.screens.chat

import android.content.Context
import android.graphics.Picture
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private const val BRAND_ICON_DIR = "model_icons"
private const val BRAND_ICON_RASTER_SIZE = 96

/**
 * 官方 SVG 只在首次出现时解析一次，并按「资源 + 当前着色」缓存为矢量 Picture。
 * 浅/深主题下仅单色 `currentColor` 路径会换色，彩色品牌图标保留 SVG 原始配色。
 */
private object ModelBrandIconCache {
    private val pictures = ConcurrentHashMap<String, Picture>()
    private val failed = ConcurrentHashMap.newKeySet<String>()

    fun peek(brand: ModelBrand, tintArgb: Int): Picture? = pictures[cacheKey(brand, tintArgb)]

    fun load(context: Context, brand: ModelBrand, tintArgb: Int): Picture? {
        val key = cacheKey(brand, tintArgb)
        pictures[key]?.let { return it }
        if (key in failed) return null
        return runCatching {
            val raw = context.applicationContext.assets
                .open("$BRAND_ICON_DIR/${brand.asset}")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val tintHex = "#" + (tintArgb and 0x00FFFFFF).toString(16).padStart(6, '0')
            val tinted = raw
                .replace("currentColor", tintHex)
                .replace("currentcolor", tintHex)
            val svg = SVG.getFromString(tinted)
            // 原始资产使用 width="1em" height="1em"；AndroidSVG 会优先按根节点尺寸建视口，
            // 导致 96px Picture 里只画出约 16px 的小点。显式改为目标尺寸后再按 viewBox 缩放。
            svg.setDocumentWidth(BRAND_ICON_RASTER_SIZE.toFloat())
            svg.setDocumentHeight(BRAND_ICON_RASTER_SIZE.toFloat())
            svg.renderToPicture(BRAND_ICON_RASTER_SIZE, BRAND_ICON_RASTER_SIZE)
        }.getOrNull()?.also { pictures[key] = it } ?: run {
            failed += key
            null
        }
    }

    private fun cacheKey(brand: ModelBrand, tintArgb: Int): String = "${brand.asset}#$tintArgb"
}

/**
 * 模型品牌官方 SVG 图标。
 *
 * [brand] 为 null 或资源尚未解析完成时回退到通用星芒；解析完成后替换为官方图标。
 */
@Composable
internal fun ModelBrandIcon(
    brand: ModelBrand?,
    iconSize: Dp,
    modifier: Modifier = Modifier,
    light: Boolean = DshTheme.isLight,
) {
    val context = LocalContext.current
    val tintArgb = if (light) Color(0xFF111827).toArgb() else Color(0xFFF8FAFC).toArgb()
    var picture by remember(brand, tintArgb) {
        mutableStateOf(brand?.let { ModelBrandIconCache.peek(it, tintArgb) })
    }

    LaunchedEffect(brand, tintArgb) {
        if (brand != null && picture == null) {
            picture = withContext(Dispatchers.IO) {
                ModelBrandIconCache.load(context, brand, tintArgb)
            }
        }
    }

    val rendered = picture
    if (brand == null || rendered == null) {
        Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = LinkBlue,
            modifier = modifier.size(iconSize),
        )
    } else {
        Canvas(modifier.size(iconSize)) {
            val target = this.size
            val canvas = drawContext.canvas.nativeCanvas
            val save = canvas.save()
            canvas.scale(
                target.width / BRAND_ICON_RASTER_SIZE,
                target.height / BRAND_ICON_RASTER_SIZE,
            )
            canvas.drawPicture(rendered)
            canvas.restoreToCount(save)
        }
    }
}

/** 圆形品牌图标底座：用于当前模型卡片、常用模型与全量模型列表。 */
@Composable
internal fun ModelBrandBadge(
    brand: ModelBrand?,
    badgeSize: Dp,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    light: Boolean = DshTheme.isLight,
) {
    val badgeBg = when {
        selected && light -> Color(0xFFEAF2FF)
        selected -> Color(0xFF24324A)
        light -> Color(0xFFF1F4F8)
        else -> Color(0xFF272B34)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(badgeSize)
            .clip(CircleShape)
            .background(badgeBg),
    ) {
        when {
            brand != null -> ModelBrandIcon(
                brand = brand,
                iconSize = badgeSize * 0.58f,
                light = light,
            )
            else -> ModelBrandIcon(
                brand = null,
                iconSize = badgeSize * 0.58f,
                light = light,
            )
        }
    }
}
