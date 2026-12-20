package com.dsh.remote.ui.screens.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dsh.remote.device.AndroidMcpHandler
import com.dsh.remote.device.DeviceControlOverlay
import com.dsh.remote.device.DevicePermissionManager
import com.dsh.remote.device.DevicePermissionsSnapshot
import com.dsh.remote.device.LocalDeviceBridge

/**
 * 记住并随页面 ON_RESUME 自动刷新的手机非 Root 权限快照。
 */
@Composable
internal fun rememberDevicePermissionsSnapshot(): Pair<DevicePermissionsSnapshot, () -> Unit> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var snapshot by remember { mutableStateOf(DevicePermissionManager.inspect(context)) }
    val refresh: () -> Unit = remember(context) {
        { snapshot = DevicePermissionManager.inspect(context) }
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                snapshot = DevicePermissionManager.inspect(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return snapshot to refresh
}

/**
 * 「设置 → 系统 → 权限设置」二级页内容：
 * 本机 DSH 省电开关 + Android 非 Root 权限一站式授权中心。
 *
 * 视觉结构：授权概览 → 省电与后台 → 控制与交互 → 文件、安装与定时 → 硬件与个人数据 → 进阶能力。
 * 图标全部使用 [PermissionIcons] 的 24×24 SVG 线性路径，以单色 tint 渲染。
 */
internal fun LazyListScope.devicePermissionsSettingsItems(
    snapshot: DevicePermissionsSnapshot,
    onRefresh: () -> Unit,
    localDshPowerSave: Boolean,
    onToggleLocalDshPowerSave: (Boolean) -> Unit,
) {
    // 顶部概览卡片 + 紧急接管恢复横幅
    item(key = "dev-perm-summary") {
        val emergencyStopped by DeviceControlOverlay.emergencyStopped.collectAsState()
        val mcpRunning = LocalDeviceBridge.isRunning()
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (emergencyStopped) {
                EmergencyControlBanner()
            }
            PermissionSummaryCard(
                snapshot = snapshot,
                mcpRunning = mcpRunning,
                onRefresh = onRefresh,
            )
        }
    }

    // 分组 1：省电与后台保活
    item(key = "dev-perm-power") {
        val context = LocalContext.current
        val powerGranted = listOf(localDshPowerSave, snapshot.ignoreBatteryOptimizations).count { it }
        Column {
            PermissionSectionHeader(title = "省电与后台", detail = "$powerGranted / 2")
            PermissionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleLocalDshPowerSave(!localDshPowerSave) }
                        .padding(vertical = 13.dp),
                ) {
                    PermissionIconTile(PermissionIcons.Battery)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "省电模式",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = TextWhite,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (localDshPowerSave) {
                                "已开启 · 切后台继续保活，划掉卡片或退出时自动停止本机 DSH 及 PRoot / Node 子进程"
                            } else {
                                "默认关闭 · 退出 App 或划掉后台卡片不会停止本机 DSH 运行"
                            },
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = TextGray,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = localDshPowerSave,
                        onCheckedChange = onToggleLocalDshPowerSave,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = SurfaceWhite,
                            checkedTrackColor = TextWhite,
                            checkedBorderColor = TextWhite,
                            uncheckedThumbColor = TextGray,
                            uncheckedTrackColor = ChipBg,
                            uncheckedBorderColor = BorderLight,
                        ),
                    )
                }
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Leaf,
                    title = "忽略电池优化",
                    subtitle = "加入系统 Doze 白名单，防止熄屏后冻结本机 DSH 进程与定时任务",
                    granted = snapshot.ignoreBatteryOptimizations,
                    grantedLabel = "已放行",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openBatteryOptimizationSettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Leaf,
                    title = "厂商自启动 / 后台锁定",
                    subtitle = "小米、华为、OPPO、vivo、三星等设备需允许自启动与后台运行，并在最近任务里锁定 QuayBot，否则划掉卡片后系统仍会杀进程",
                    granted = false,
                    grantedLabel = "",
                    actionLabel = "去设置",
                    onClick = { DevicePermissionManager.openAutoStartSettings(context) },
                )
            }
        }
    }

    // 分组 2：屏幕与交互
    item(key = "dev-perm-control") {
        val context = LocalContext.current
        val controlGranted = listOf(
            snapshot.accessibilityEnabled,
            snapshot.overlayAllowed,
            snapshot.notificationListenerEnabled,
            snapshot.usageStatsAllowed,
            snapshot.writeSettingsAllowed,
        ).count { it }
        Column {
            PermissionSectionHeader(title = "控制与交互", detail = "$controlGranted / 5")
            PermissionCard {
                PermissionActionRow(
                    icon = PermissionIcons.Accessibility,
                    title = "无障碍控制",
                    subtitle = "推荐优先开启 · 读取屏幕控件树并执行点击、滑动、输入与截屏，已直连本机 DSH 设备桥接",
                    granted = snapshot.accessibilityEnabled,
                    grantedLabel = "已开启",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openAccessibilitySettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Overlay,
                    title = "悬浮窗权限",
                    subtitle = "允许在其他应用上层显示执行状态、急停或人工接管面板，并辅助后台拉起",
                    granted = snapshot.overlayAllowed,
                    grantedLabel = "已授权",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openOverlaySettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Bell,
                    title = "通知读取",
                    subtitle = "后端直连 · 无需下拉通知栏，通过 MCP 直接读取验证码、聊天与日程通知摘要",
                    granted = snapshot.notificationListenerEnabled,
                    grantedLabel = "已开启",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openNotificationListenerSettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Chart,
                    title = "应用使用情况",
                    subtitle = "后端直连 · 通过 MCP 查询各应用今日 / 近期使用时长与最近打开记录，无需翻看系统统计页",
                    granted = snapshot.usageStatsAllowed,
                    grantedLabel = "已授权",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openUsageAccessSettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Sliders,
                    title = "修改系统设置",
                    subtitle = "后端直连 · 通过 MCP 调整屏幕亮度、自动亮度、自动旋转、息屏时长与音量 / 响铃模式，无需进入设置页",
                    granted = snapshot.writeSettingsAllowed,
                    grantedLabel = "已授权",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openWriteSettings(context) },
                )
            }
        }
    }

    // 分组 3：文件、安装与定时
    item(key = "dev-perm-data") {
        val context = LocalContext.current
        val dataGranted = listOf(
            snapshot.allFilesAccess,
            snapshot.installPackagesAllowed,
            snapshot.exactAlarmAllowed,
        ).count { it }
        Column {
            PermissionSectionHeader(title = "文件、安装与定时", detail = "$dataGranted / 3")
            PermissionCard {
                PermissionActionRow(
                    icon = PermissionIcons.Folder,
                    title = "所有文件访问",
                    subtitle = "/sdcard 后端直连 · 授权后 MCP 可直接读写相册、下载与文档，并自动挂载到容器 /sdcard",
                    granted = snapshot.allFilesAccess,
                    grantedLabel = "已授权",
                    actionLabel = "去授权",
                    onClick = { DevicePermissionManager.openAllFilesAccessSettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Install,
                    title = "安装未知来源应用",
                    subtitle = "允许调起系统软件包安装器，安装下载或生成的 APK",
                    granted = snapshot.installPackagesAllowed,
                    grantedLabel = "已授权",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openInstallPackagesSettings(context) },
                )
                PermissionRowDivider()
                PermissionActionRow(
                    icon = PermissionIcons.Alarm,
                    title = "精确闹钟与定时触发",
                    subtitle = "保证本机 DSH 的定时任务与例程在息屏休眠时准时唤醒执行",
                    granted = snapshot.exactAlarmAllowed,
                    grantedLabel = "已授权",
                    actionLabel = "去开启",
                    onClick = { DevicePermissionManager.openExactAlarmSettings(context) },
                )
            }
        }
    }

    // 分组 4：常规硬件与个人数据权限（支持一键批量申请）
    item(key = "dev-perm-runtime") {
        val context = LocalContext.current
        val runtimeLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            onRefresh()
        }
        Column {
            PermissionSectionHeader(
                title = "硬件与个人数据",
                detail = "${snapshot.runtimeGrantedCount} / ${snapshot.runtimeTotalCount} 已授权",
            )
            PermissionCard {
                Column(Modifier.padding(vertical = 16.dp)) {
                    val runtimePermissions = listOf(
                        "相机" to snapshot.cameraGranted,
                        "麦克风" to snapshot.microphoneGranted,
                        "精确定位" to snapshot.locationGranted,
                        "通讯录" to snapshot.contactsGranted,
                        "日历" to snapshot.calendarGranted,
                        "短信" to snapshot.smsGranted,
                        "蓝牙 / 附近设备" to snapshot.bluetoothGranted,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        runtimePermissions.chunked(2).forEach { pair ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                pair.forEach { (label, granted) ->
                                    RuntimePermissionCell(
                                        label = label,
                                        granted = granted,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = BorderLight.copy(alpha = 0.55f))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "包含相机、麦克风、定位、通讯录、日历、短信与蓝牙 / 附近设备。点击「一键申请」将依次弹窗授权；若曾选择「不再询问」，请到系统应用权限页手动开启。",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = TextGray,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                runtimeLauncher.launch(DevicePermissionManager.runtimePermissionsForCurrentSdk())
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = TextWhite,
                                contentColor = SurfaceWhite,
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.25f).height(42.dp),
                        ) {
                            Text(
                                text = "一键申请全部权限",
                                color = SurfaceWhite,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                        OutlinedButton(
                            onClick = { DevicePermissionManager.openAppDetailsSettings(context) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderLight),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.weight(0.9f).height(42.dp),
                        ) {
                            Text(
                                text = "系统详情",
                                color = TextWhite,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

    // 分组 5：进阶无线调试 / Shizuku（非 Root 权限天花板）
    item(key = "dev-perm-shizuku") {
        val context = LocalContext.current
        Column {
            PermissionSectionHeader(title = "进阶能力", detail = "非 Root 上限")
            PermissionCard {
                Column(Modifier.padding(vertical = 16.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        PermissionIconTile(PermissionIcons.Terminal)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (snapshot.shizukuInstalled) "已检测到 Shizuku" else "无线调试 + Shizuku",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = TextWhite,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = if (snapshot.shizukuInstalled) {
                                    "可通过无线调试授权 Shizuku，在非 Root 下获得 ADB shell（UID 2000）权限，解锁静默装卸 APK、读写 Android/data、dumpsys 与后台虚拟副屏。"
                                } else {
                                    "Android 11+ 免电脑开启无线调试并配合 Shizuku，可在非 Root 下获得 ADB shell（UID 2000）权限，解锁静默装卸 APK、读写 Android/data、dumpsys 与后台虚拟副屏。"
                                },
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                                color = TextGray,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { DevicePermissionManager.openShizukuOrGuide(context) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ChipBg,
                                contentColor = TextWhite,
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(40.dp),
                        ) {
                            Text(
                                text = if (snapshot.shizukuInstalled) "打开 Shizuku" else "Shizuku 官网",
                                color = TextWhite,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                        OutlinedButton(
                            onClick = { DevicePermissionManager.openDeveloperOrWirelessDebuggingSettings(context) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderLight),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.weight(1f).height(40.dp),
                        ) {
                            Text(
                                text = if (snapshot.developerOptionsEnabled) "打开开发者选项" else "系统设置 · 开发者",
                                color = TextWhite,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmergencyControlBanner() {
    val red = Color(0xFFE5484D)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = red.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, red.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "AI 控机已紧急暂停",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = red,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "人工接管中。点击、滑动、输入与打开应用工具均已被拦截，恢复后方可继续执行。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = TextGray,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = { DeviceControlOverlay.resumeControl() },
                colors = ButtonDefaults.buttonColors(containerColor = red, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(36.dp),
            ) {
                Text("恢复控制", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun PermissionSummaryCard(
    snapshot: DevicePermissionsSnapshot,
    mcpRunning: Boolean,
    onRefresh: () -> Unit,
) {
    val total = snapshot.totalCount
    val granted = snapshot.totalGrantedCount
    val progress = if (total == 0) 0f else granted.toFloat() / total.toFloat()
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "非 Root 权限中心",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextGray,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = granted.toString(),
                            fontSize = 38.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 40.sp,
                            letterSpacing = (-1).sp,
                            color = TextWhite,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "/ $total 项已授权",
                            fontSize = 13.sp,
                            color = TextGray,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = ChipBg,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onRefresh),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = PermissionIcons.Refresh,
                            contentDescription = "刷新状态",
                            tint = TextWhite.copy(alpha = 0.8f),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(ChipBg),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(TextWhite),
                )
            }
            Spacer(Modifier.height(11.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (mcpRunning) TextWhite.copy(alpha = 0.8f) else TextGray.copy(alpha = 0.45f)),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "Android MCP · ${AndroidMcpHandler.ALL_TOOL_NAMES.size} 个工具 · ${if (mcpRunning) "运行中" else "随本机 DSH 自动启动"}",
                    fontSize = 11.5.sp,
                    color = TextGray,
                )
            }
        }
    }
}

@Composable
private fun PermissionSectionHeader(title: String, detail: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp, bottom = 8.dp),
    ) {
        Text(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = TextGray,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = detail,
            fontSize = 11.5.sp,
            color = TextGray.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun PermissionCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), content = content)
    }
}

@Composable
private fun PermissionIconTile(icon: ImageVector) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(ChipBg),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = TextWhite.copy(alpha = 0.76f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun PermissionRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 52.dp),
        color = BorderLight.copy(alpha = 0.55f),
    )
}

@Composable
private fun PermissionActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    grantedLabel: String,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
    ) {
        PermissionIconTile(icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = TextWhite,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = TextGray,
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (granted) grantedLabel else actionLabel,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (granted) TextGray else LinkBlue,
                maxLines = 1,
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = PermissionIcons.ChevronRight,
                contentDescription = null,
                tint = TextGray.copy(alpha = if (granted) 0.42f else 0.68f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun RuntimePermissionCell(
    label: String,
    granted: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        Icon(
            imageVector = if (granted) PermissionIcons.CheckCircle else PermissionIcons.Circle,
            contentDescription = if (granted) "已授权" else "未授权",
            tint = if (granted) TextWhite.copy(alpha = 0.86f) else TextGray.copy(alpha = 0.5f),
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (granted) FontWeight.Medium else FontWeight.Normal,
            color = if (granted) TextWhite else TextGray,
            maxLines = 1,
        )
    }
}
