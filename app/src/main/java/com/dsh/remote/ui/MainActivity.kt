package com.dsh.remote.ui

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.zIndex
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import com.dsh.remote.SshKeyStore
import com.dsh.remote.localdsh.LocalDshService
import com.dsh.remote.notify.DshNotificationManager
import com.dsh.remote.ssh.KnownHostsStore
import com.dsh.remote.ui.screens.GatewayApp
import com.dsh.remote.ui.screens.chat.BotScreenInAppFloatingContent
import com.dsh.remote.ui.screens.chat.BotScreenPipContent
import com.dsh.remote.ui.screens.chat.BotScreenPipController
import com.dsh.remote.ui.screens.chat.DshTheme
import com.dsh.remote.ui.screens.chat.FullscreenOverlayController
import com.dsh.remote.ui.screens.chat.HostScreenInAppFloatingContent
import com.dsh.remote.ui.screens.chat.HostScreenPipContent
import com.dsh.remote.ui.screens.chat.HostScreenPipController
import com.dsh.remote.ui.screens.chat.LaunchSplash
import com.dsh.remote.ui.screens.chat.LocalFullscreenOverlayController
import com.dsh.remote.ui.screens.chat.ThinkingEffectPrefs
import com.dsh.remote.ui.motion.LocalQuayMotion
import com.dsh.remote.ui.motion.rememberQuayMotion
import com.dsh.remote.ui.screens.feedback.ShakeFeedbackHost

/** 空点击反馈：不绘制任何按压效果，用于全局取消灰色涟漪。 */
private object NoRippleIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = NoRippleNode()
    override fun hashCode(): Int = System.identityHashCode(this)
    override fun equals(other: Any?): Boolean = other === this

    // 必须是 class（每次 create 返回新实例）：Modifier.Node 有生命周期与 parent/coordinator 状态，
    // 单例复用会被多个 clickable 同时 attach → IllegalStateException 闪退。
    private class NoRippleNode : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            drawContent()
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var vm: GatewayViewModel
    private var pipSupported = false
    /** 每次从桌面图标启动都 +1，Compose 侧据此重新播放启动动画（热启动也播）。 */
    private var splashRequest by mutableStateOf(0)
    /** 重新播放时让 GatewayApp 重新上报一次「启动就绪」。 */
    private var startupReadySignal by mutableStateOf(0)

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (::vm.isInitialized) {
                vm.refreshNotificationPermission()
            }
        }

    /** 供设置页主动请求通知权限；若系统不再弹窗或 < Android 13，则跳转系统通知设置页。 */
    fun requestNotificationPermissionOrOpenSettings() {
        if (DshNotificationManager.hasNotificationPermission(this)) {
            if (::vm.isInitialized) vm.refreshNotificationPermission()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val askedBefore = DshNotificationManager.hasRequestedPermissionOnce(this)
            val canShowRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            if (!askedBefore || canShowRationale) {
                DshNotificationManager.markPermissionRequested(this)
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        DshNotificationManager.openSystemNotificationSettings(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 每次从桌面图标启动都播放品牌启动动画（冷启动 / 热启动 / 进程恢复都播）；
        // 通知、深链、最近任务返回不播，直接进入目标页。
        val launchedFromLauncher = com.dsh.remote.ui.screens.chat.isLauncherLaunchIntent(
            intent?.action,
            intent?.flags ?: 0,
        )
        val showLaunchSplash = launchedFromLauncher
        if (showLaunchSplash) splashRequest = 1
        // 冒烟闪退诊断：未捕获异常完整堆栈落盘到 files/crash/，下次闪退可直接读取定位。
        CrashLogger.install(applicationContext)
        // 开发者包专用：把 logcat 实时回传开发机（仅 debuggable 构建生效，正式包为空操作）。
        // 端点可用 `adb shell am start -e devlog_endpoint http://IP:8799 ...` 覆盖。
        com.dsh.remote.dev.DevLogUploader.startIfEnabled(this, intent)
        SshKeyStore.init(this)
        SshKeyStore.cleanupTemps()
        KnownHostsStore.init(this)
        ThinkingEffectPrefs.init(this)
        DshNotificationManager.ensureChannels(this)
        enableEdgeToEdge()
        pipSupported = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

        // 应用从后台回到前台：主动触发网关链路自愈（WebSocket/SSH/cookie），
        // 退后台/熄屏时立即落盘未结算卡片与对话缓存，并按需挂载后台连接保活服务。
        vm = ViewModelProvider(this)[GatewayViewModel::class.java]
        HostScreenPipController.enterPip = { screenW, screenH, sourceRect ->
            enterHostScreenPip(screenW, screenH, sourceRect)
        }
        BotScreenPipController.enterPip = { screenW, screenH, sourceRect ->
            enterBotScreenPip(screenW, screenH, sourceRect)
        }
        // 冷启动经 GitHub 深链打开时，intent 在 onCreate 里，需主动处理一次。
        vm.handleNotificationIntent(intent)
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onAppResumed()
                Lifecycle.Event.ON_STOP -> vm.onAppBackgrounded()
                else -> Unit
            }
        })

        // 首次启动时在 Android 13+ 自动申请通知权限，确保任务完成/报错/中断/审批/提问均可及时送达
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !DshNotificationManager.hasNotificationPermission(this) &&
            !DshNotificationManager.hasRequestedPermissionOnce(this)
        ) {
            DshNotificationManager.markPermissionRequested(this)
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // 处理通过点击系统通知冷启动进入指定会话
        vm.handleNotificationIntent(intent)

        // 主题预置：在进入组合之前先算好全局调色板。
        // 组合函数体里绝不能写 Compose 状态（DshTheme.palette 是全局 snapshot state），
        // 否则系统深色/浅色切换触发重组时会出现「组合期状态被并发修改」，表现为 App 闪退。
        DshTheme.apply(vm.uiPrefs, isSystemDarkNow())
        com.dsh.remote.device.DeviceControlOverlay.setAppearancePreference(vm.uiPrefs.appearance)
        com.dsh.remote.device.DeviceControlOverlay.setAppInForeground(this, true)

        setContent {
            // 跟随系统：uiMode 已声明在 AndroidManifest 的 configChanges 中，
            // 系统切深浅色时 Activity 不重建（不再闪一下/闪退），Compose 通过 LocalConfiguration
            // 感知配置变化就地重组，本行随即可拿到新的系统深色状态。
            val sysDark = isSystemInDarkTheme()
            val prefs = vm.uiPrefs
            // 组合提交后再把调色板写回全局状态：BgBlack / TextWhite / SurfaceWhite 等颜色读取点
            // 下一帧统一换色，既有确定顺序，也不会在组合期改状态（组合期写状态正是闪退的根因）。
            SideEffect {
                DshTheme.apply(prefs, sysDark)
                com.dsh.remote.device.DeviceControlOverlay.setAppearancePreference(prefs.appearance)
            }
            // MaterialTheme 与自绘颜色都只读这一份全局调色板，换肤因此是一次原子翻转，
            // 不会出现「背景已变深、文字还是浅色」的中间帧。
            val palette = DshTheme.palette
            // 系统栏图标（时间/电量/手势条）跟着界面深浅色走：深色界面用亮图标，浅色用暗图标。
            // 启动画面始终是深炭黑底，播放期间固定用亮图标；结束后再跟随 App 主题。
            var launchSplashVisible by remember { mutableStateOf(showLaunchSplash) }
            // App 首屏/登录/连接失败等可交互状态就绪后，启动画面立即自动退场。
            var appStartupReady by remember { mutableStateOf(!showLaunchSplash) }
            val request = splashRequest
            LaunchedEffect(request) {
                if (request > 0 && !launchSplashVisible) {
                    appStartupReady = false
                    startupReadySignal += 1
                    launchSplashVisible = true
                }
            }
            LaunchedEffect(palette.isLight, launchSplashVisible) {
                applySystemBarAppearance(light = !launchSplashVisible && palette.isLight)
            }
            val colorScheme = DshTheme.colorSchemeFor(palette)
            MaterialTheme(colorScheme = colorScheme) {
                val fullscreenOverlayController = remember { FullscreenOverlayController() }
                // 全局取消灰色点击涟漪反馈：切换主机、按钮、列表等所有可点击组件统一无 ripple。
                // 同时提供根级全屏浮层宿主，让 BOT 虚拟屏全屏直接渲染在 Activity 的 edge-to-edge
                // 物理全屏窗口上，横竖屏均以纯黑边 100% 铺满整个屏幕。
                val quayMotion = rememberQuayMotion()
                CompositionLocalProvider(
                    LocalIndication provides NoRippleIndication,
                    LocalFullscreenOverlayController provides fullscreenOverlayController,
                    LocalQuayMotion provides quayMotion,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            GatewayApp(
                                vm = vm,
                                startupSignal = startupReadySignal,
                                onStartupReady = { appStartupReady = true },
                            )
                        }
                        // 摇一摇反馈：前台任意页面摇动手机，从底部弹出问题反馈与建议抽屉。
                        ShakeFeedbackHost()
                        val inPip = HostScreenPipController.isInPip
                        val inAppFloating = HostScreenPipController.inAppFloatingVisible
                        val botInPip = BotScreenPipController.isInPip
                        val botInAppFloating = BotScreenPipController.inAppFloatingVisible
                        if (!inPip && inAppFloating) {
                            HostScreenInAppFloatingContent(vm = vm)
                        }
                        if (!botInPip && botInAppFloating) {
                            BotScreenInAppFloatingContent()
                        }
                        fullscreenOverlayController.content?.invoke()
                        if (inPip) {
                            HostScreenPipContent(vm = vm)
                        }
                        if (botInPip) {
                            BotScreenPipContent()
                        }
                        if (launchSplashVisible) {
                            LaunchSplash(
                                appReady = appStartupReady,
                                onFinished = { launchSplashVisible = false },
                                modifier = Modifier.zIndex(100f),
                            )
                        }
                    }
                    if (vm.localDshControlDialogVisible) {
                        val stats = LocalDshService.latestStats
                        AlertDialog(
                            onDismissRequest = { vm.dismissLocalDshControlDialog() },
                            title = { Text("本机 DSH 正在后台运行") },
                            text = {
                                Text(
                                    buildString {
                                        if (stats != null) {
                                            append("主机 ${stats.hostName}\n")
                                            append("CPU ${stats.cpuPercent}% · 内存 ${stats.memorySummary}\n")
                                            append("网络 ${stats.networkSummary}\n\n")
                                        }
                                        append("是否关闭本机 DSH？关闭后将停止后台进程与前台保活服务。")
                                    },
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = { vm.stopLocalDshFromNotification() }) {
                                    Text("关闭本机 DSH")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { vm.dismissLocalDshControlDialog() }) {
                                    Text("取消")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    /** 非组合环境（onCreate 预置主题）读取系统深色状态：uiMode 的 night 位。 */
    private fun isSystemDarkNow(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /**
     * 统一设置系统栏图标的明暗（edge-to-edge 下状态栏/导航栏背景透明，只由图标颜色表达深浅）。
     * 深浅色切换不再重建 Activity，所以这里必须在每次界面变色时主动同步一次。
     */
    private fun applySystemBarAppearance(light: Boolean) {
        runCatching {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = light
            controller.isAppearanceLightNavigationBars = light
        }
    }

    override fun onStart() {
        super.onStart()
        if (::vm.isInitialized) vm.onAppForegroundChanged(true)
    }

    override fun onStop() {
        if (::vm.isInitialized) vm.onAppForegroundChanged(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::vm.isInitialized) {
            vm.handleNotificationIntent(intent)
        }
        // 热启动：App 已在后台时从桌面图标再次进入，也要重播启动动画。
        val fromLauncher = com.dsh.remote.ui.screens.chat.isLauncherLaunchIntent(intent.action, intent.flags)
        if (fromLauncher) splashRequest += 1
    }

    /**
     * 进入 Android 原生画中画（与浏览器视频退出后的悬浮窗同一套系统能力）。
     * 不需要 SYSTEM_ALERT_WINDOW / 受限设置；由系统负责小窗动画、关闭与展开按钮。
     */
    private fun enterHostScreenPip(screenW: Int, screenH: Int, sourceRect: Rect?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported) return false
        if (isInPictureInPictureMode) return true
        if (!::vm.isInitialized) return false

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(clampPipRatio(screenW, screenH))
        if (sourceRect != null && !sourceRect.isEmpty) {
            builder.setSourceRectHint(Rect(sourceRect))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
        }
        val ok = runCatching { enterPictureInPictureMode(builder.build()) }.getOrDefault(false)
        if (ok) {
            vm.openHostScreenWs()
            vm.setHostScreenStreamPaused(false)
            vm.releaseHostScreen()
        }
        return ok
    }

    /** 进入 BOT 虚拟屏原生画中画：复用与标准模式相同的系统小窗能力。 */
    private fun enterBotScreenPip(screenW: Int, screenH: Int, sourceRect: Rect?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported) return false
        if (isInPictureInPictureMode) return true
        if (BotScreenPipController.activeBotId == null) return false

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(clampPipRatio(screenW, screenH))
        if (sourceRect != null && !sourceRect.isEmpty) {
            builder.setSourceRectHint(Rect(sourceRect))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
        }
        return runCatching { enterPictureInPictureMode(builder.build()) }.getOrDefault(false)
    }

    private fun clampPipRatio(screenW: Int, screenH: Int): Rational {
        val w = screenW.coerceAtLeast(1)
        val h = screenH.coerceAtLeast(1)
        val ratio = w.toDouble() / h.toDouble()
        return when {
            ratio > 2.39 -> Rational(239, 100)
            ratio < (1.0 / 2.39) -> Rational(100, 239)
            else -> {
                val g = gcd(w, h)
                Rational(w / g, h / g)
            }
        }
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x.coerceAtLeast(1)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // BOT 虚拟屏 PiP：画面由侧边栏取流协程持续供帧，只切换 PiP 状态即可。
        if (BotScreenPipController.activeBotId != null) {
            BotScreenPipController.isInPip = isInPictureInPictureMode
            return
        }
        HostScreenPipController.isInPip = isInPictureInPictureMode
        if (!::vm.isInitialized) return
        if (isInPictureInPictureMode) {
            vm.openHostScreenWs()
            vm.setHostScreenStreamPaused(false)
            vm.releaseHostScreen()
        } else {
            // 浮窗 / PiP 均为只读展示；回到 App 后恢复应用内浮窗，不持有屏幕控制权。
            vm.releaseHostScreen()
        }
    }

    /**
     * 应用内悬浮窗打开时，用户按 Home / 切到其他应用：自动切入 Android 原生 PiP，
     * 这样 App 与悬浮窗在应用内可同时使用，离开 App 后小窗继续由系统承载。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipSupported) return
        if (isInPictureInPictureMode) return
        if (BotScreenPipController.inAppFloatingVisible) {
            enterBotScreenPip(
                BotScreenPipController.screenWidth.coerceAtLeast(2),
                BotScreenPipController.screenHeight.coerceAtLeast(2),
                null,
            )
            return
        }
        if (!HostScreenPipController.inAppFloatingVisible) return
        val w = vm.hostScreenStreamState.width.coerceAtLeast(2)
        val h = vm.hostScreenStreamState.height.coerceAtLeast(2)
        enterHostScreenPip(w, h, null)
    }

    override fun onDestroy() {
        HostScreenPipController.enterPip = null
        BotScreenPipController.enterPip = null
        val wasInPip = HostScreenPipController.isInPip
        HostScreenPipController.isInPip = false
        HostScreenPipController.inAppFloatingVisible = false
        BotScreenPipController.isInPip = false
        BotScreenPipController.closeInApp()
        if (::vm.isInitialized && (wasInPip || isFinishing)) {
            vm.releaseHostScreen()
            vm.closeHostScreenWs()
        }
        super.onDestroy()
    }
}
