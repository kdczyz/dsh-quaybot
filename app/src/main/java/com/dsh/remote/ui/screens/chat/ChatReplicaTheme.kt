package com.dsh.remote.ui.screens.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import com.dsh.remote.gateway.DshSettingsSnapshot.UiPreferences

/**
 * 全局动态主题与展示偏好状态（支持浅色 / 深色 / 跟随系统实时切换，以及字号/字体/工作步骤详略定制）。
 * 各界面组件直接读取 `BgBlack` / `SurfaceWhite` / `TextWhite` 等属性即可自动随设置页实时重组切换。
 *
 * 深浅色解析全部收敛到纯函数 [paletteFor] / [isLightFor]：决议只依赖「偏好 + 系统是否深色」两个入参，
 * 不读也不写任何组合期状态，因此可以在单元测试里逐档断言，也不会在切换系统深浅色时踩组合期写状态。
 */
internal object DshTheme {
    data class Palette(
        val isLight: Boolean,
        val bgBlack: Color,
        val mainBg: Color,
        val sidebarBg: Color,
        val sidebarDivider: Color,
        val sidebarSearchBg: Color,
        val sidebarSelectedBg: Color,
        val sidebarTextPrimary: Color,
        val sidebarTextSelected: Color,
        val sidebarTextMuted: Color,
        val sidebarTextSubtle: Color,
        val sidebarTextMore: Color,
        val sidebarDockBg: Color,
        val sidebarDockBorder: Color,
        val sidebarActionBg: Color,
        val sidebarActionBorder: Color,
        val sidebarActionIcon: Color,
        val sidebarPinAccent: Color,
        val sidebarOnlineDot: Color,
        val devicePanelBg: Color,
        val devicePanelGlow: Color,
        val devicePanelDivider: Color,
        val deviceHeaderText: Color,
        val deviceTextPrimary: Color,
        val deviceTextMuted: Color,
        val deviceAccent: Color,
        val deviceStatusOnline: Color,
        val deviceStatusOffline: Color,
        val deviceBadgeBg: Color,
        val deviceBadgeText: Color,
        val deviceSwitchBg: Color,
        val deviceSwitchActiveBg: Color,
        val deviceSwitchActiveText: Color,
        val deviceSwitchInactiveText: Color,
        val deviceProfilePillBg: Color,
        val bubbleGray: Color,
        val sessionActiveGray: Color,
        val bubbleBlue: Color,
        val textWhite: Color,
        val textGray: Color,
        val linkBlue: Color,
        val surfaceWhite: Color,
        val borderLight: Color,
        val previewGray: Color,
        val chipBg: Color,
        val codeBg: Color,
    )

    val LightPalette = Palette(
        isLight = true,
        bgBlack = Color(0xFFF5F6F7),
        mainBg = Color(0xFFF5F6F7),
        sidebarBg = Color(0xFFF5F6F7),
        sidebarDivider = Color(0xFFE0E3EA),
        sidebarSearchBg = Color(0xFFFFFFFF),
        sidebarSelectedBg = Color(0xFFE4E9F2),
        sidebarTextPrimary = Color(0xFF3B4250),
        sidebarTextSelected = Color(0xFF111827),
        sidebarTextMuted = Color(0xFF6B7280),
        sidebarTextSubtle = Color(0xFF8A93A3),
        sidebarTextMore = Color(0xFF6B7280),
        sidebarDockBg = Color(0xFFFFFFFF),
        sidebarDockBorder = Color(0xFFE0E3EA),
        sidebarActionBg = Color(0xFFE8EEF8),
        sidebarActionBorder = Color(0xFFC9D9F0),
        sidebarActionIcon = Color(0xFF0A7CFF),
        sidebarPinAccent = Color(0xFFD97706),
        sidebarOnlineDot = Color(0xFF10B981),
        devicePanelBg = Color(0xFFFFFFFF),
        devicePanelGlow = Color(0xFFFFFFFF),
        devicePanelDivider = Color(0xFFE6E9EF),
        deviceHeaderText = Color(0xFF111827),
        deviceTextPrimary = Color(0xFF1F2937),
        deviceTextMuted = Color(0xFF7E8390),
        deviceAccent = Color(0xFF0A7CFF),
        deviceStatusOnline = Color(0xFF10B981),
        deviceStatusOffline = Color(0xFF8A93A3),
        deviceBadgeBg = Color(0xFFEEF2F8),
        deviceBadgeText = Color(0xFF6B7280),
        deviceSwitchBg = Color(0xFFEEF1F6),
        deviceSwitchActiveBg = Color(0xFFFFFFFF),
        deviceSwitchActiveText = Color(0xFF111827),
        deviceSwitchInactiveText = Color(0xFF7E8390),
        deviceProfilePillBg = Color(0xFFEEF1F6),
        bubbleGray = Color(0xFFE9EBEE),
        sessionActiveGray = Color(0xFFC9CFD8),
        bubbleBlue = Color(0xFFDCEBFE),
        textWhite = Color(0xFF1F2329),
        textGray = Color(0xFF6B7280),
        linkBlue = Color(0xFF0A7CFF),
        surfaceWhite = Color(0xFFFFFFFF),
        borderLight = Color(0xFFE0E3EA),
        previewGray = Color(0xFFDDE1E6),
        chipBg = Color(0xFFF3F5F8),
        codeBg = Color(0xFFF6F7FA),
    )

    /**
     * 深色主题：纯黑系（OLED 友好）。
     *
     * 层级规则：
     * - 页面/画布底 [bgBlack] 固定 #000000，让 OLED 像素真正熄灭（省电、不发灰）；
     * - 卡片/面板/输入栏 [surfaceWhite] 用 #161619 深灰与纯黑底拉开边界；
     * - 次级填充/气泡/chip [bubbleGray]/[chipBg] 再亮一档，形成「底 < 卡片 < 浮层」三级；
     * - 边界靠 1dp 的 [borderLight] 细线勾勒，不依赖阴影（纯黑底上阴影看不见）。
     */
    val DarkPalette = Palette(
        isLight = false,
        bgBlack = Color(0xFF000000),
        mainBg = Color(0xFF0B0C0F),
        sidebarBg = Color(0xFF0F1115),
        sidebarDivider = Color.White.copy(alpha = 0.07f),
        sidebarSearchBg = Color(0xFF1A1D24),
        sidebarSelectedBg = Color(0xFF1A2233),
        sidebarTextPrimary = Color(0xFFCBD5E1),
        sidebarTextSelected = Color(0xFFF1F5F9),
        sidebarTextMuted = Color(0xFF8E95A5),
        sidebarTextSubtle = Color(0xFF5A6270),
        sidebarTextMore = Color(0xFF7A8291),
        sidebarDockBg = Color(0xFF151922),
        sidebarDockBorder = Color(0xFF262C38),
        sidebarActionBg = Color(0xFF1D2739),
        sidebarActionBorder = Color(0xFF2E405F),
        sidebarActionIcon = Color(0xFFE2ECFF),
        sidebarPinAccent = Color(0xFFF59E0B),
        sidebarOnlineDot = Color(0xFF22C55E),
        // 侧边栏「连接设备」展开页与底部按钮同一深灰 #353638
        devicePanelBg = Color(0xFF353638),
        devicePanelGlow = Color(0xFF353638),
        devicePanelDivider = Color.White.copy(alpha = 0.05f),
        deviceHeaderText = Color(0xFFF3F5F8),
        deviceTextPrimary = Color(0xFFE2E6EE),
        deviceTextMuted = Color(0xFF7E8390),
        deviceAccent = Color(0xFF4382FF),
        deviceStatusOnline = Color(0xFF22C55E),
        deviceStatusOffline = Color(0xFF7E8390),
        deviceBadgeBg = Color(0xFF262A33),
        deviceBadgeText = Color(0xFFA7AFBF),
        deviceSwitchBg = Color(0xFF1C1E24),
        deviceSwitchActiveBg = Color(0xFF2D313C),
        deviceSwitchActiveText = Color(0xFFFFFFFF),
        deviceSwitchInactiveText = Color(0xFF7E8390),
        deviceProfilePillBg = Color(0xFF1C1E24),
        bubbleGray = Color(0xFF202024),
        sessionActiveGray = Color(0xFF2C2C31),
        bubbleBlue = Color(0xFF12304F),
        textWhite = Color(0xFFF2F2F5),
        textGray = Color(0xFF9A9AA5),
        linkBlue = Color(0xFF4C9AFF),
        surfaceWhite = Color(0xFF161619),
        borderLight = Color(0xFF2A2A2F),
        previewGray = Color(0xFF1E1E22),
        chipBg = Color(0xFF1F1F23),
        codeBg = Color(0xFF111113),
    )

    /**
     * 把调色板映射成 MaterialTheme 的 ColorScheme：
     * 深色下 background/surface 统一为纯黑（根容器不露灰），surfaceContainer 系为深灰卡片，
     * 让未显式指定颜色的 Material 组件也落在同一套「纯黑底 + 深灰卡」层级里。
     * 浅色沿用 Material 默认浅色方案，只注入应用强调色与文字色，避免回归。
     */
    fun colorSchemeFor(p: Palette): ColorScheme = if (p.isLight) {
        lightColorScheme(
            primary = p.linkBlue,
            onSurface = p.textWhite,
            onSurfaceVariant = p.textGray,
            surface = p.surfaceWhite,
            surfaceContainer = p.surfaceWhite,
            surfaceContainerHigh = p.surfaceWhite,
            surfaceContainerHighest = p.chipBg,
            surfaceContainerLow = p.surfaceWhite,
            surfaceContainerLowest = p.surfaceWhite,
            surfaceVariant = p.chipBg,
            outline = p.borderLight,
            outlineVariant = p.borderLight,
        )
    } else {
        darkColorScheme(
            primary = p.linkBlue,
            onPrimary = Color.White,
            onPrimaryContainer = p.textWhite,
            primaryContainer = p.bubbleBlue,
            secondary = p.linkBlue,
            onSecondary = Color.White,
            secondaryContainer = p.chipBg,
            onSecondaryContainer = p.textWhite,
            tertiary = p.linkBlue,
            background = p.bgBlack,
            onBackground = p.textWhite,
            surface = p.bgBlack,
            onSurface = p.textWhite,
            surfaceVariant = p.chipBg,
            onSurfaceVariant = p.textGray,
            surfaceTint = Color.Transparent,
            surfaceContainerLowest = p.bgBlack,
            surfaceContainerLow = p.surfaceWhite,
            surfaceContainer = p.surfaceWhite,
            surfaceContainerHigh = p.surfaceWhite,
            surfaceContainerHighest = p.bubbleGray,
            outline = p.borderLight,
            outlineVariant = p.borderLight,
            error = Color(0xFFFF8A80),
            onError = Color(0xFF2A0A0A),
            errorContainer = Color(0xFF3A1E21),
            onErrorContainer = Color(0xFFFFD6D2),
            scrim = Color.Black,
        )
    }

    var palette by mutableStateOf(LightPalette)
        private set
    var prefs by mutableStateOf(UiPreferences())
        private set

    val isLight: Boolean get() = palette.isLight

    /** 纯函数：把任意来源（本地偏好 / DSH 服务端配置）的外观值归一成 light / dark / system。 */
    fun normalizeMode(raw: String?): String = com.dsh.remote.gateway.DshSettingsSnapshot.normalizeAppearance(raw)

    /**
     * 纯函数：按「偏好 + 系统深色状态」解析最终调色板。
     * 跟随系统（system）以外一律以偏好为准；偏好非法值回落到跟随系统，避免出现「哪档都不亮」的灰态。
     */
    fun paletteFor(uiPrefs: UiPreferences, systemDark: Boolean): Palette =
        when (normalizeMode(uiPrefs.appearance)) {
            "light" -> LightPalette
            "dark" -> DarkPalette
            else -> if (systemDark) DarkPalette else LightPalette
        }

    /** 纯函数：本帧是否浅色（MaterialTheme / 系统栏图标都用它，保证与 [paletteFor] 永远不会不一致）。 */
    fun isLightFor(uiPrefs: UiPreferences, systemDark: Boolean): Boolean = paletteFor(uiPrefs, systemDark).isLight

    /**
     * 把偏好与调色板同步到全局可观察状态。
     * 只能在组合提交之后（SideEffect / 进入组合之前）调用：在组合函数体里写 Compose 状态会引发
     * 「组合期状态被并发修改」类异常，深浅色切换闪退就出在这里。
     */
    fun apply(uiPrefs: UiPreferences, systemDark: Boolean) {
        if (prefs != uiPrefs) prefs = uiPrefs
        val next = paletteFor(uiPrefs, systemDark)
        if (palette != next) palette = next
    }

    val textFontSizeSp: Float get() = prefs.fontSize.toFloat().coerceIn(10f, 22f)
    val codeFontSizeSp: Float get() = prefs.codeFontSize.toFloat().coerceIn(10f, 20f)
    val terminalFontSizeSp: Float get() = prefs.terminalFontSize.toFloat().coerceIn(10f, 20f)
    val typographyStyle: String
        get() = when {
            prefs.textFontFamily.contains("serif", ignoreCase = true) &&
                !prefs.textFontFamily.contains("sans", ignoreCase = true) -> "serif"
            prefs.textFontFamily.contains("mono", ignoreCase = true) -> "mono"
            else -> "default"
        }
    val fontFamily: FontFamily
        get() = when (typographyStyle) {
            "serif" -> FontFamily.Serif
            "mono" -> FontFamily.Monospace
            else -> FontFamily.SansSerif
        }
    val letterSpacingSp: Float
        get() = when (typographyStyle) {
            "serif" -> 0.45f
            "mono" -> 0.2f
            else -> 0f
        }
    val lineHeightMultiplier: Float
        get() = when (typographyStyle) {
            "serif" -> 1.78f
            "mono" -> 1.66f
            else -> 1.62f
        }
}

internal val BgBlack: Color get() = DshTheme.palette.bgBlack
internal val MainBg: Color get() = DshTheme.palette.mainBg
internal val SidebarBg: Color get() = DshTheme.palette.sidebarBg
internal val SidebarDivider: Color get() = DshTheme.palette.sidebarDivider
internal val SidebarSearchBg: Color get() = DshTheme.palette.sidebarSearchBg
internal val SidebarSelectedBg: Color get() = DshTheme.palette.sidebarSelectedBg
internal val SidebarTextPrimary: Color get() = DshTheme.palette.sidebarTextPrimary
internal val SidebarTextSelected: Color get() = DshTheme.palette.sidebarTextSelected
internal val SidebarTextMuted: Color get() = DshTheme.palette.sidebarTextMuted
internal val SidebarTextSubtle: Color get() = DshTheme.palette.sidebarTextSubtle
internal val SidebarTextMore: Color get() = DshTheme.palette.sidebarTextMore
internal val SidebarDockBg: Color get() = DshTheme.palette.sidebarDockBg
internal val SidebarDockBorder: Color get() = DshTheme.palette.sidebarDockBorder
internal val SidebarActionBg: Color get() = DshTheme.palette.sidebarActionBg
internal val SidebarActionBorder: Color get() = DshTheme.palette.sidebarActionBorder
internal val SidebarActionIcon: Color get() = DshTheme.palette.sidebarActionIcon
internal val SidebarPinAccent: Color get() = DshTheme.palette.sidebarPinAccent
internal val SidebarOnlineDot: Color get() = DshTheme.palette.sidebarOnlineDot
internal val DevicePanelBg: Color get() = DshTheme.palette.devicePanelBg
internal val DevicePanelGlow: Color get() = DshTheme.palette.devicePanelGlow
internal val DevicePanelDivider: Color get() = DshTheme.palette.devicePanelDivider
internal val DeviceHeaderText: Color get() = DshTheme.palette.deviceHeaderText
internal val DeviceTextPrimary: Color get() = DshTheme.palette.deviceTextPrimary
internal val DeviceTextMuted: Color get() = DshTheme.palette.deviceTextMuted
internal val DeviceAccent: Color get() = DshTheme.palette.deviceAccent
internal val DeviceStatusOnline: Color get() = DshTheme.palette.deviceStatusOnline
internal val DeviceStatusOffline: Color get() = DshTheme.palette.deviceStatusOffline
internal val DeviceBadgeBg: Color get() = DshTheme.palette.deviceBadgeBg
internal val DeviceBadgeText: Color get() = DshTheme.palette.deviceBadgeText
internal val DeviceSwitchBg: Color get() = DshTheme.palette.deviceSwitchBg
internal val DeviceSwitchActiveBg: Color get() = DshTheme.palette.deviceSwitchActiveBg
internal val DeviceSwitchActiveText: Color get() = DshTheme.palette.deviceSwitchActiveText
internal val DeviceSwitchInactiveText: Color get() = DshTheme.palette.deviceSwitchInactiveText
internal val DeviceProfilePillBg: Color get() = DshTheme.palette.deviceProfilePillBg
internal val BubbleGray: Color get() = DshTheme.palette.bubbleGray
internal val SessionActiveGray: Color get() = DshTheme.palette.sessionActiveGray
internal val BubbleBlue: Color get() = DshTheme.palette.bubbleBlue
internal val TextWhite: Color get() = DshTheme.palette.textWhite
internal val TextGray: Color get() = DshTheme.palette.textGray
internal val LinkBlue: Color get() = DshTheme.palette.linkBlue
internal val SurfaceWhite: Color get() = DshTheme.palette.surfaceWhite

/** 深色模式下侧边栏顶部搜索胶囊与主页面顶栏按钮的统一底色（#353638 深灰）；浅色保持纯白。 */
internal val TopControlBg: Color
    get() = if (DshTheme.isLight) SurfaceWhite else Color(0xFF353638)
internal val BorderLight: Color get() = DshTheme.palette.borderLight
internal val PreviewGray: Color get() = DshTheme.palette.previewGray
internal val ChipBg: Color get() = DshTheme.palette.chipBg
internal val CodeBg: Color get() = DshTheme.palette.codeBg

data class ReplicaCard(val title: String, val subtitle: String)

data class ReplicaMessage(val text: String, val isUser: Boolean, val card: ReplicaCard? = null)

internal fun initialMessages() = listOf(
    ReplicaMessage(
        text = "2 台在线，2 台离线。",
        isUser = false
    ),
)
