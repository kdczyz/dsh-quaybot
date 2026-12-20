package com.dsh.remote.ui.screens.chat

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import kotlin.math.roundToInt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ViewQuilt
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dsh.remote.ui.md.MarkdownBody
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.DshAccountSnapshot
import com.dsh.remote.gateway.DshSettingsSnapshot
import com.dsh.remote.gateway.DshSettingsSnapshot.SchemaField
import com.dsh.remote.gateway.DshSettingsSnapshot.TabSection
import com.dsh.remote.gateway.DshSettingsSnapshot.UiPreferences
import com.dsh.remote.gateway.LiveSession
import com.dsh.remote.download.DownloadPreferences
import com.dsh.remote.island.IslandPrefs
import com.dsh.remote.island.IslandPrefsStore
import com.dsh.remote.notify.NotificationPreferences
import com.dsh.remote.ui.MainActivity
import com.dsh.remote.update.AppUpdatePreferences
import com.dsh.remote.update.AppUpdateStatus
import com.dsh.remote.update.AppUpdateUiState
import com.dsh.remote.update.GitHubReleaseChecker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class SettingsModelChoice(
    val provider: String,
    val model: String,
    val name: String,
    val providerName: String,
)

/** DSH 设置中心聚合 UI 状态（100% 服务端配置与状态投影）。 */
data class DshSettingsUiState(
    val settings: DshSettingsSnapshot.Value? = null,
    val uiPrefs: UiPreferences = UiPreferences(),
    val account: DshAccountSnapshot.Value? = null,
    val credentials: Map<String, LiveSession.CredentialStatus> = emptyMap(),
    val providerDirectory: List<LiveSession.ProviderDirectoryItem> = emptyList(),
    val pluginInventory: LiveSession.PluginInventoryData? = null,
    val officialBundles: List<LiveSession.UserPluginItem> = emptyList(),
    val userPlugins: List<LiveSession.UserPluginItem> = emptyList(),
    val userPluginsBusy: Boolean = false,
    val marketPlugins: List<LiveSession.MarketPluginItem> = emptyList(),
    val marketPluginsLoading: Boolean = false,
    val agentPresets: List<LiveSession.AgentPresetItem> = emptyList(),
    /** 预设目录是否已成功同步过网关：已同步后即使为空也不再展示内置占位。 */
    val agentPresetsSynced: Boolean = false,
    val accountAuthBusy: Boolean = false,
    val accountAuthStatus: String? = null,
    val gatewayRestarting: Boolean = false,
    val canRestartGateway: Boolean = false,
    val syncStatus: String = "未连接网关",
    val connected: Boolean = false,
    val saving: Boolean = false,
    val changedElsewhere: Boolean = false,
    val currentModel: LiveSession.ModelSelection? = null,
    val defaultModel: LiveSession.ModelSelection? = null,
    val modelCatalog: List<LiveSession.ModelOption> = emptyList(),
    val permission: String = "",
    val permissionCatalog: List<LiveSession.PermissionOption> = emptyList(),
    val promptMode: String = "queue",
    val hostTitle: String = "",
    val liveStatus: String = "",
    val sessionId: String = "",
    val sessionCwd: String = "",
    val cacheEnabled: Boolean = true,
    val cacheUsageText: String = "",
    val startupSessionMode: String = "new",
    /** 连接策略："auto"（自动：同域网→中继降级熔断）/ "relay"（中继连接，默认）/ "lan"（同域网连接）。 */
    val connectionMode: String = "relay",
    val activeRouteLabel: String = "",
    val appVersion: String = "0.2.2-rc.1",
    /** DSH 引擎检查更新状态：idle / checking / upToDate / available / error。 */
    val dshUpdateState: String = "idle",
    val dshLatestVersion: String? = null,
    val dshUpdateError: String? = null,
)

private enum class SettingsPage(val title: String) {
    HOME("设置"),
    ACCOUNT("账号信息"),
    ENGINE("引擎与连接"),
    MODELS("模型"),
    PERMISSIONS("权限"),
    PERSONALIZATION("个性化"),
    CHAT_DISPLAY("工作步骤与展示"),
    CONVERSATION("发送行为"),
    USER_PLUGINS("插件"),
    PRESETS("Agent 预设"),
    NOTIFICATIONS("手机通知"),
    DEVICE_PERMISSIONS("权限设置"),
    APP_UPDATE("应用更新"),
    SYSTEM("系统与存储"),
}

internal data class AddedProviderCardModel(
    val provider: String,
    val displayName: String,
    val settingsNs: String,
    val settingsPath: List<String>,
    val keyConfigured: Boolean,
    val credRef: String,
    val baseUrl: String,
    val defaultBaseUrl: String,
    val removable: Boolean,
)

private data class SearchSettingEntry(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val iconBg: Color,
    val iconTint: Color,
    val keywords: String,
    val onClick: () -> Unit,
)

/**
 * 移动端原生分级设置中心（排版对齐参考图二，纯简体中文无代码，全量对接 DSH 服务端配置）：
 * - 首页：圆形返回键 + 大号「设置」标题 + 「搜索设置」胶囊框 + 账号与引擎卡片 + AI / 能力 / 对话与展示 / 系统 分组卡片
 * - 二级子页：模型（简约：已添加提供商 + 添加模型提供商）、权限、个性化、工作步骤与展示、发送行为、插件、Agent 预设、账号、引擎与存储
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    dsh: DshSettingsUiState,
    embedded: Boolean = false,
    onClose: () -> Unit,
    onDisconnect: () -> Unit,
    onRefresh: () -> Unit,
    onSilentRefresh: () -> Unit = onRefresh,
    onAcknowledgeChange: () -> Unit,
    onOpenDocument: () -> Unit,
    onMutateSetting: (ns: String, path: List<String>, value: JsonElement?, unset: Boolean) -> Unit,
    onMutateSettingBatch: (ns: String, ops: List<Triple<String, List<String>, JsonElement?>>) -> Unit = { _, _ -> },
    onSaveProviderConfig: ((
        ns: String,
        ops: List<Triple<String, List<String>, JsonElement?>>,
        credRef: String,
        newKey: String,
        clearKey: Boolean,
    ) -> Unit)? = null,
    onRemoveProviderConfig: ((
        provider: String,
        ns: String,
        path: List<String>,
        credRef: String,
    ) -> Unit)? = null,
    onSetPromptMode: (String) -> Unit,
    onSelectModel: (provider: String, model: String, effort: String?) -> Unit,
    onSetPermission: (String) -> Unit,
    onSaveCredential: (ref: String, secret: String) -> Unit,
    onClearCredential: (ref: String) -> Unit,
    onToggleCache: (Boolean) -> Unit = {},
    onClearCache: () -> Unit = {},
    onUpdateStartupSessionMode: (String) -> Unit = {},
    onToggleLanBridge: (Boolean) -> Unit = {},
    lanBridgeEnabled: Boolean = false,
    onUpdateConnectionMode: (String) -> Unit = {},
    /** QuayRemote 中继服务根地址（自托管）：传入则显示可编辑输入框。 */
    quayBaseUrl: String? = null,
    onQuayBaseUrlChange: ((String) -> Unit)? = null,
    onToggleLocalDshPowerSave: (Boolean) -> Unit = {},
    localDshPowerSave: Boolean = false,
    onResetKnownHosts: () -> Unit = {},
    knownHostsCount: Int = 0,
    onOpenKeyManager: (() -> Unit)? = null,
    onDiscoverModels: suspend (
        settingsNs: String,
        provider: String?,
        baseUrl: String?,
        api: String?,
        apiKey: String?,
    ) -> Result<List<LiveSession.DiscoveredModel>> = { _, _, _, _, _ ->
        Result.failure(IllegalStateException("网关未连接"))
    },
    onStartAccountLogin: (onOpenUrl: (String) -> Unit) -> Unit = {},
    onCancelAccountLogin: () -> Unit = {},
    onSignOutAccount: () -> Unit = {},
    onRestartGateway: () -> Unit = {},
    onCheckDshUpdate: () -> Unit = {},
    onOpenDshRelease: (version: String) -> Unit = {},
    onToggleUserPlugin: (pluginId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onToggleInventoryPlugin: (entryId: String, moduleName: String, enabled: Boolean) -> Unit = { _, _, _ -> },
    onInstallUserPlugin: (packageSpec: String, preferredRegistry: String?) -> Unit = { _, _ -> },
    onUpdateUserPlugin: (pluginId: String) -> Unit = {},
    onUninstallUserPlugin: (pluginId: String) -> Unit = {},
    onSearchMarketPlugins: (query: String) -> Unit = {},
    onLoadPluginDetail: suspend (bundleName: String, fromNpm: Boolean) -> Result<LiveSession.PluginBundleDetail> = { _, _ ->
        Result.failure(IllegalStateException("网关未连接"))
    },
    notificationPrefs: NotificationPreferences = NotificationPreferences(),
    hasNotificationPermission: Boolean = true,
    onUpdateNotificationPrefs: ((NotificationPreferences) -> NotificationPreferences) -> Unit = {},
    onSendTestNotification: () -> Unit = {},
    onOpenSystemNotificationSettings: () -> Unit = {},
    /** 流体云偏好变更回调：通知发布器立即按新偏好刷新/撤销岛。 */
    onIslandPrefsChanged: () -> Unit = {},
    /** 产物下载偏好：下载目录、进度/完成通知、图片相册偏好。 */
    downloadPrefs: DownloadPreferences = DownloadPreferences(),
    onUpdateDownloadPrefs: ((DownloadPreferences) -> DownloadPreferences) -> Unit = {},
    onPickDownloadDirectory: () -> Unit = {},
    onResetDownloadDirectory: () -> Unit = {},
    onOpenDownloadDirectory: () -> Unit = {},
    /** 客户端应用更新状态与偏好（GitHub Releases 检查、自动检查、下载与安装）。 */
    appUpdateState: AppUpdateUiState = AppUpdateUiState(),
    appUpdatePrefs: AppUpdatePreferences = AppUpdatePreferences(),
    onCheckAppUpdate: () -> Unit = {},
    onOpenAppUpdateDialog: () -> Unit = {},
    onOpenAppReleasePage: () -> Unit = {},
    onUpdateAppUpdatePrefs: ((AppUpdatePreferences) -> AppUpdatePreferences) -> Unit = {},
    onClearIgnoredAppUpdate: () -> Unit = {},
) {
    val context = LocalContext.current
    // 流体云偏好：本地读写，IslandSource 每次快照重新读取，改动即时生效
    var islandPrefs by remember { mutableStateOf(IslandPrefsStore.load(context)) }
    fun updateIsland(transform: (IslandPrefs) -> IslandPrefs) {
        islandPrefs = transform(islandPrefs)
        IslandPrefsStore.save(context, islandPrefs)
        onIslandPrefsChanged()
    }
    var currentPage by remember { mutableStateOf(SettingsPage.HOME) }
    var searchQuery by remember { mutableStateOf("") }
    var userPluginSearch by remember { mutableStateOf("") }
    var showMoreFonts by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var showInstallPluginDialog by remember { mutableStateOf(false) }
    var installPluginInput by remember { mutableStateOf("") }
    var selectedMarketRegistry by remember { mutableStateOf<String?>(null) }
    var confirmUninstallPluginId by remember { mutableStateOf<String?>(null) }
    var quayBaseUrlInput by remember(quayBaseUrl) { mutableStateOf(quayBaseUrl.orEmpty()) }

    var editingTextField by remember { mutableStateOf<Triple<DshSettingsSnapshot.Namespace, SchemaField, String>?>(null) }
    var editingProviderKey by remember { mutableStateOf<String?>(null) }
    var showAddProviderDialog by remember { mutableStateOf(false) }
    var viewingPresetGuide by remember { mutableStateOf<LiveSession.AgentPresetItem?>(null) }
    var viewingPluginDetail by remember { mutableStateOf<PluginDetailTarget?>(null) }
    val expandedPlugins = remember { mutableStateMapOf<String, Boolean>() }

    BackHandler(enabled = currentPage != SettingsPage.HOME) {
        currentPage = SettingsPage.HOME
    }

    LaunchedEffect(currentPage, dsh.connected) {
        if (!dsh.connected) return@LaunchedEffect
        when (currentPage) {
            SettingsPage.USER_PLUGINS -> onRefresh()
            SettingsPage.MODELS -> onSilentRefresh()
            else -> Unit
        }
    }

    val settings = dsh.settings
    val writable = settings?.writable == true
    val uiPrefs = dsh.uiPrefs
    val addedProviders = remember(dsh.providerDirectory, settings, dsh.credentials, dsh.modelCatalog) {
        buildAddedProviders(dsh)
    }
    val isLight = DshTheme.isLight
    val iconBlueBg = if (isLight) Color(0xFFE7F0FE) else Color(0xFF21344F)
    val iconBlueTint = if (isLight) Color(0xFF0A7CFF) else Color(0xFF7CB7FF)
    val iconAmberBg = if (isLight) Color(0xFFFEF3C7) else Color(0xFF3E3018)
    val iconAmberTint = if (isLight) Color(0xFFD97706) else Color(0xFFFBBF24)
    val iconPurpleBg = if (isLight) Color(0xFFEDE9FE) else Color(0xFF2F2849)
    val iconPurpleTint = if (isLight) Color(0xFF6D28D9) else Color(0xFFB79CFF)
    val iconSlateBg = if (isLight) Color(0xFFE9EBEE) else Color(0xFF2A2E39)
    val iconSlateTint = if (isLight) Color(0xFF4B5563) else Color(0xFFB0B7C6)
    val iconGreenBg = if (isLight) Color(0xFFD1FAE5) else Color(0xFF133329)
    val iconGreenTint = if (isLight) Color(0xFF059669) else Color(0xFF34D399)
    val (devicePermSnapshot, refreshDevicePerms) = rememberDevicePermissionsSnapshot()

    // ---- 公共弹窗 ----
    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("断开网关连接", color = TextWhite) },
            text = { Text("确定要断开当前网关连接并返回列表吗？", color = TextGray, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { confirmDisconnect = false; onDisconnect() }) {
                    Text("断开连接", color = Color(0xFFDC2626))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = false }) { Text("取消", color = LinkBlue) }
            },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("退出 DeepSeek 登录", color = TextWhite) },
            text = { Text("退出后将无法使用账号登录态模型，正在运行的账号任务会停止，确定退出吗？", color = TextGray, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { confirmSignOut = false; onSignOutAccount() }) {
                    Text("退出登录", color = Color(0xFFDC2626))
                }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("取消", color = LinkBlue) } },
        )
    }

    confirmUninstallPluginId?.let { targetPluginId ->
        AlertDialog(
            onDismissRequest = { confirmUninstallPluginId = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("删除插件", color = TextWhite) },
            text = { Text("确定要删除插件「$targetPluginId」吗？删除后相关扩展能力将不可用。", color = TextGray, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val id = targetPluginId
                    confirmUninstallPluginId = null
                    if (viewingPluginDetail?.id == id) viewingPluginDetail = null
                    onUninstallUserPlugin(id)
                }) {
                    Text("删除", color = Color(0xFFDC2626))
                }
            },
            dismissButton = { TextButton(onClick = { confirmUninstallPluginId = null }) { Text("取消", color = LinkBlue) } },
        )
    }

    if (showInstallPluginDialog) {
        AlertDialog(
            onDismissRequest = { if (!dsh.userPluginsBusy) showInstallPluginDialog = false },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = { Text("下载并安装插件", color = TextWhite) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("输入插件包名或安装标识（如 npm 包名），由网关下载安装。", color = TextGray, fontSize = 13.sp)
                    OutlinedTextField(
                        value = installPluginInput,
                        onValueChange = {
                            installPluginInput = it
                            selectedMarketRegistry = null
                        },
                        singleLine = true,
                        placeholder = { Text("例如 @scope/dsh-plugin-xxx", color = TextGray) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (dsh.marketPluginsLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = LinkBlue)
                            Text("正在加载插件市场目录…", fontSize = 12.sp, color = TextGray)
                        }
                    } else if (dsh.marketPlugins.isNotEmpty()) {
                        Text("可用插件目录", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = TextGray)
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            dsh.marketPlugins.take(6).forEach { mp ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(enabled = !mp.installed) {
                                            installPluginInput = mp.installSpec.ifBlank { mp.id }
                                            selectedMarketRegistry = mp.registry
                                        },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(mp.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (mp.version.isNotBlank()) {
                                                    Text("v${mp.version}", fontSize = 11.sp, color = TextGray)
                                                }
                                            }
                                            if (mp.description.isNotBlank()) {
                                                Text(mp.description, fontSize = 11.5.sp, color = TextGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                        if (mp.installed) {
                                            Text("已安装", fontSize = 11.5.sp, color = Color(0xFF10B981))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = installPluginInput.isNotBlank() && !dsh.userPluginsBusy,
                    onClick = {
                        val spec = installPluginInput.trim()
                        val reg = selectedMarketRegistry
                        showInstallPluginDialog = false
                        installPluginInput = ""
                        selectedMarketRegistry = null
                        onInstallUserPlugin(spec, reg)
                    },
                ) {
                    Text("下载安装", color = LinkBlue)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !dsh.userPluginsBusy,
                    onClick = { showInstallPluginDialog = false },
                ) {
                    Text("取消", color = TextGray)
                }
            },
        )
    }

    editingTextField?.let { (ns, field, initialVal) ->
        FieldEditDialog(
            title = DshSettingsSnapshot.localizedFieldLabel(field.key),
            description = sanitizeChineseHint(field.description),
            initialValue = initialVal,
            numeric = field.type == "number" || field.type == "integer",
            isSecret = field.isSecret,
            onDismiss = { editingTextField = null },
            onSave = { rawInput ->
                val el: JsonElement = when (field.type) {
                    "integer" -> JsonPrimitive(rawInput.toLongOrNull() ?: 0L)
                    "number" -> JsonPrimitive(rawInput.toDoubleOrNull() ?: 0.0)
                    else -> JsonPrimitive(rawInput)
                }
                onMutateSetting(ns.ns, field.path, el, false)
                editingTextField = null
            },
        )
    }

    val saveProviderBundle: (
        ns: String,
        ops: List<Triple<String, List<String>, JsonElement?>>,
        credRef: String,
        newKey: String,
        clearKey: Boolean,
    ) -> Unit = onSaveProviderConfig ?: { ns, ops, credRef, newKey, clearKey ->
        if (clearKey && credRef.isNotBlank()) onClearCredential(credRef)
        else if (newKey.isNotBlank() && credRef.isNotBlank()) onSaveCredential(credRef, newKey)
        if (ops.isNotEmpty() && ns.isNotBlank()) onMutateSettingBatch(ns, ops)
    }
    val removeProviderBundle: (
        provider: String,
        ns: String,
        path: List<String>,
        credRef: String,
    ) -> Unit = onRemoveProviderConfig ?: { _, ns, path, credRef ->
        if (ns.isNotBlank() && path.isNotEmpty()) onMutateSettingBatch(ns, listOf(Triple("unset", path, null)))
        if (credRef.isNotBlank()) onClearCredential(credRef)
    }

    val activeEditingProvider = editingProviderKey?.let { key ->
        addedProviders.firstOrNull { "${it.provider}#${it.settingsNs}" == key }
    }
    LaunchedEffect(editingProviderKey, activeEditingProvider) {
        if (editingProviderKey != null && activeEditingProvider == null) {
            editingProviderKey = null
        }
    }

    activeEditingProvider?.let { prov ->
        BackHandler { editingProviderKey = null }
        ProviderEditorPage(
            provider = prov,
            dsh = dsh,
            embedded = embedded,
            onDiscoverModels = onDiscoverModels,
            onSave = { newKey, clearKey, newBaseUrl, customDisplayName, customProto, modelsArray, resetModels, dsThinking, dsEffort ->
                val ops = mutableListOf<Triple<String, List<String>, JsonElement?>>()
                if (prov.settingsNs.isNotBlank()) {
                    val basePath = prov.settingsPath + "baseURL"
                    if (newBaseUrl.isNotBlank()) {
                        ops += Triple("set", basePath, JsonPrimitive(newBaseUrl.trim()))
                    } else if (prov.baseUrl.isNotBlank()) {
                        ops += Triple("unset", basePath, null)
                    }
                    if (prov.credRef.isNotBlank() && newKey.isNotBlank()) {
                        ops += Triple("set", prov.settingsPath + "apiKeyEnv", JsonPrimitive(prov.credRef))
                    }
                    if (!customDisplayName.isNullOrBlank()) {
                        ops += Triple("set", prov.settingsPath + "displayName", JsonPrimitive(customDisplayName.trim()))
                    }
                    if (!customProto.isNullOrBlank()) {
                        ops += Triple("set", prov.settingsPath + "api", JsonPrimitive(customProto))
                    }
                    if (resetModels) {
                        ops += Triple("unset", prov.settingsPath + "models", null)
                    } else if (modelsArray != null) {
                        ops += Triple("set", prov.settingsPath + "models", modelsArray)
                    }
                    if (dsThinking != null) {
                        ops += Triple("set", prov.settingsPath + "thinking", JsonPrimitive(if (dsThinking) "enabled" else "disabled"))
                    }
                    if (!dsEffort.isNullOrBlank()) {
                        ops += Triple("set", prov.settingsPath + "reasoningEffort", JsonPrimitive(dsEffort))
                    }
                }
                saveProviderBundle(
                    prov.settingsNs,
                    ops,
                    prov.credRef,
                    newKey.trim(),
                    clearKey,
                )
                editingProviderKey = null
            },
            onRemove = {
                removeProviderBundle(prov.provider, prov.settingsNs, prov.settingsPath, prov.credRef)
                editingProviderKey = null
            },
            onBack = { editingProviderKey = null },
        )
        return
    }

    if (showAddProviderDialog) {
        BackHandler { showAddProviderDialog = false }
        val addedKeys = remember(addedProviders) {
            addedProviders.mapTo(HashSet()) { it.provider }
        }
        val availableCatalog = dsh.providerDirectory.filter {
            it.provider !in addedKeys && it.settingsNs.isNotBlank() && !it.declared
        }
        AddProviderPage(
            catalogOptions = availableCatalog,
            connected = dsh.connected,
            embedded = embedded,
            onDiscoverModels = onDiscoverModels,
            onAddCatalog = { item, apiKey, baseUrl, modelsArray ->
                val credRef = derivedCredRef(item.provider)
                val ops = mutableListOf<Triple<String, List<String>, JsonElement?>>()
                if (item.settingsNs.isNotBlank()) {
                    ops += Triple("set", item.settingsPath + "apiKeyEnv", JsonPrimitive(credRef))
                    if (baseUrl.isNotBlank()) {
                        ops += Triple("set", item.settingsPath + "baseURL", JsonPrimitive(baseUrl.trim()))
                    }
                    if (modelsArray != null) {
                        ops += Triple("set", item.settingsPath + "models", modelsArray)
                    }
                }
                saveProviderBundle(
                    item.settingsNs,
                    ops,
                    credRef,
                    apiKey.trim(),
                    false,
                )
                showAddProviderDialog = false
            },
            onAddCustom = { displayName, protocol, baseUrl, apiKey, modelsArray ->
                val routeId = "custom_${System.currentTimeMillis() % 100000}"
                val credRef = "CUSTOM_${routeId.uppercase()}_API_KEY"
                val profileObj = buildJsonObject {
                    put("displayName", displayName.trim())
                    put("api", protocol)
                    put("baseURL", baseUrl.trim())
                    if (apiKey.isNotBlank()) put("apiKeyEnv", credRef)
                    put("models", modelsArray)
                }
                saveProviderBundle(
                    "llm-pi-ai",
                    listOf(Triple("set", listOf("providers", routeId), profileObj)),
                    if (apiKey.isNotBlank()) credRef else "",
                    apiKey.trim(),
                    false,
                )
                showAddProviderDialog = false
            },
            onBack = { showAddProviderDialog = false },
        )
        return
    }

    viewingPluginDetail?.let { target ->
        BackHandler { viewingPluginDetail = null }
        val allPluginNs = remember(settings) {
            settings?.namespaces.orEmpty().filter { it.section == TabSection.PLUGINS }
        }
        val matchedNs = remember(target, allPluginNs) {
            (listOf(target.id) + target.moduleNames).firstNotNullOfOrNull { mod ->
                findMatchingNamespaceForPlugin(mod, allPluginNs)
            }
        }
        val liveItem = remember(target, dsh.officialBundles, dsh.userPlugins) {
            (dsh.officialBundles + dsh.userPlugins).firstOrNull { it.id == target.id }
        }
        val liveEnabled = liveItem?.enabled ?: target.enabled
        PluginDetailSubpage(
            target = target.copy(
                enabled = liveEnabled,
                errorDiagnostic = liveItem?.errorDiagnostic ?: target.errorDiagnostic,
            ),
            connected = dsh.connected,
            busy = dsh.userPluginsBusy,
            embedded = embedded,
            matchingNs = matchedNs,
            writable = writable,
            onMutateSetting = onMutateSetting,
            onEditText = { ns, f, cur -> editingTextField = Triple(ns, f, cur) },
            onToggleEnabled = { nextEnabled ->
                if (target.source.startsWith("inventory-fallback:")) {
                    val entryId = target.source.removePrefix("inventory-fallback:")
                    onToggleInventoryPlugin(entryId, target.id, nextEnabled)
                } else {
                    onToggleUserPlugin(target.id, nextEnabled)
                }
            },
            onRequestUninstall = {
                confirmUninstallPluginId = target.id
            },
            onRequestUpdate = { onUpdateUserPlugin(target.id) },
            onLoadDetail = onLoadPluginDetail,
            onBack = { viewingPluginDetail = null },
        )
        return
    }

    viewingPresetGuide?.let { preset ->
        AlertDialog(
            onDismissRequest = { viewingPresetGuide = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            textContentColor = TextWhite,
            title = {
                Text(localizedPresetTitle(preset.id, preset.name), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(localizedPresetDescription(preset.id, preset.description), fontSize = 13.5.sp, lineHeight = 20.sp, color = TextWhite)
                    Text(localizedPresetUsageHint(preset.id), fontSize = 12.5.sp, lineHeight = 19.sp, color = TextGray)
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingPresetGuide = null }) { Text("知道了", color = LinkBlue) }
            },
        )
    }

    // ---- 主视图框架 ----
    val permDisplay = DshSettingsSnapshot.localizedOptionLabel(uiPrefs.defaultPermission)
    val appearanceDisplay = DshSettingsSnapshot.localizedOptionLabel(uiPrefs.appearance)
    val transcriptDisplay = DshSettingsSnapshot.localizedOptionLabel(uiPrefs.transcriptView)
    val busyDisplay = DshSettingsSnapshot.localizedOptionLabel(dsh.promptMode.ifBlank { uiPrefs.busyEnter })
    val presetDisplay = localizedPresetTitle(uiPrefs.defaultPreset, "")
    val langDisplay = if (uiPrefs.language.startsWith("en", true)) "英文" else "简体中文"

    Column(
        modifier = if (embedded) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .background(BgBlack)
                .statusBarsPadding()
        },
    ) {
        // 顶部返回圈按钮 + 右侧状态/快捷操作
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = SurfaceWhite,
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable {
                        if (currentPage != SettingsPage.HOME) {
                            currentPage = SettingsPage.HOME
                        } else {
                            onClose()
                        }
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = TextWhite,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (currentPage != SettingsPage.HOME) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = currentPage.title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextWhite,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (dsh.connected) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SurfaceWhite,
                    border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onRefresh(); onAcknowledgeChange() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        val dotColor = if (dsh.syncStatus.startsWith("同步中")) Color(0xFFF59E0B) else Color(0xFF22C55E)
                        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (dsh.syncStatus.startsWith("已同步")) "已同步" else dsh.syncStatus.take(12),
                            fontSize = 11.5.sp,
                            color = TextGray,
                        )
                    }
                }
            }
        }

        if (dsh.saving) {
            LinearProgressIndicator(
                color = LinkBlue,
                trackColor = BorderLight,
                modifier = Modifier.fillMaxWidth().height(2.dp),
            )
        }

        if (dsh.changedElsewhere) {
            Surface(
                color = LinkBlue.copy(alpha = 0.1f),
                border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text("配置已在其他终端更新", fontSize = 12.5.sp, color = TextWhite, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { onRefresh(); onAcknowledgeChange() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("重新加载", color = LinkBlue, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = if (embedded) 94.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (currentPage) {
                // ==================== 设置主页（图二原版排版风格） ====================
                SettingsPage.HOME -> {
                    item(key = "home-title-search") {
                        Column {
                            Text(
                                text = "设置",
                                fontSize = 30.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextWhite,
                            )
                            Spacer(Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = SurfaceWhite,
                                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.8f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                ) {
                                    Icon(Icons.Filled.Search, contentDescription = null, tint = TextGray, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(9.dp))
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        cursorBrush = SolidColor(LinkBlue),
                                        textStyle = TextStyle(color = TextWhite, fontSize = 15.sp),
                                        modifier = Modifier.weight(1f),
                                        decorationBox = { inner ->
                                            if (searchQuery.isEmpty()) Text("搜索设置", color = TextGray, fontSize = 15.sp)
                                            inner()
                                        },
                                    )
                                    if (searchQuery.isNotEmpty()) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "清除",
                                            tint = TextGray,
                                            modifier = Modifier.size(17.dp).clickable { searchQuery = "" },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 搜索命中过滤结果
                    if (searchQuery.isNotBlank()) {
                        val allItems = listOf(
                            SearchSettingEntry("模型", "已添加的模型提供商与 API 密钥管理", Icons.Filled.AutoAwesome, iconBlueBg, iconBlueTint, "模型 提供商 api key 密钥 添加 编辑") {
                                currentPage = SettingsPage.MODELS
                            },
                            SearchSettingEntry("权限", "默认权限模式与当前会话授权", Icons.Filled.Shield, iconBlueBg, iconBlueTint, "权限 只读 工作区 完全 访问 自动 审批") {
                                currentPage = SettingsPage.PERMISSIONS
                            },
                            SearchSettingEntry("个性化", "浅色、深色、跟随系统与字号字体", Icons.Filled.Palette, iconBlueBg, iconBlueTint, "个性化 外观 主题 深色 浅色 系统 字号 字体") {
                                currentPage = SettingsPage.PERSONALIZATION
                            },
                            SearchSettingEntry("工作步骤展示与回复", "默认折叠、点开的细节、收起时机与回复保留", Icons.Filled.Tune, iconAmberBg, iconAmberTint, "工作步骤 折叠 展开 收起 摘要 简洁 标准 详细 回复") {
                                currentPage = SettingsPage.CHAT_DISPLAY
                            },
                            SearchSettingEntry("繁忙时发送行为", "排队发送或立即插话", Icons.Filled.SwapHoriz, iconBlueBg, iconBlueTint, "发送 排队 插话 繁忙 投递") {
                                currentPage = SettingsPage.CONVERSATION
                            },
                            SearchSettingEntry("插件", "插件启停用开关、下载安装与删除管理", Icons.Filled.Widgets, iconAmberBg, iconAmberTint, "插件 扩展 下载 安装 删除 启停 开关") {
                                currentPage = SettingsPage.USER_PLUGINS
                            },
                            SearchSettingEntry("Agent 预设", "标准模式、PTC 模式、极简模式、创造模式", Icons.Filled.Hub, iconAmberBg, iconAmberTint, "agent 预设 模式 标准 ptc 极简 创造") {
                                currentPage = SettingsPage.PRESETS
                            },
                            SearchSettingEntry("账号信息", "登录状态、用户名与余额", Icons.Filled.Person, iconBlueBg, iconBlueTint, "账号 余额 登录 钱包") {
                                currentPage = SettingsPage.ACCOUNT
                            },
                            SearchSettingEntry("引擎与连接", "连接设置、自动/中继/同域网、网关状态与更新", Icons.Filled.Storage, iconSlateBg, iconSlateTint, "引擎 网关 连接设置 自动 中继 同域网 局域网 降级 熔断 直连 配置文件 同步 更新 重启 版本") {
                                currentPage = SettingsPage.ENGINE
                            },
                            SearchSettingEntry("手机通知", "任务完成、中断、报错、审批与提问提醒", Icons.Filled.Notifications, iconAmberBg, iconAmberTint, "通知 推送 提醒 审批 提问 报错 中断 完成 后台 保活") {
                                currentPage = SettingsPage.NOTIFICATIONS
                            },
                            SearchSettingEntry(
                                "权限设置（省电模式 / 手机全部授权）",
                                "省电模式、无障碍控制、所有文件、悬浮窗、通知读取与常用硬件权限",
                                Icons.Filled.Security,
                                iconGreenBg,
                                iconGreenTint,
                                "权限 省电 电池 无障碍 控制 手机 所有文件 sdcard 悬浮窗 通知读取 应用使用 闹钟 相机 麦克风 定位 通讯录 日历 短信 蓝牙 shizuku 无线调试 本机 dsh 后台 退出 划掉",
                            ) {
                                currentPage = SettingsPage.DEVICE_PERMISSIONS
                            },
                            SearchSettingEntry("系统与存储", "启动页面、语言、对话日志与本地缓存", Icons.Filled.Language, iconSlateBg, iconSlateTint, "系统 启动 新建 上次退出 页面 语言 中文 英文 日志 缓存 密钥 ssh") {
                                currentPage = SettingsPage.SYSTEM
                            },
                            SearchSettingEntry("应用更新", "检查 GitHub 最新版本安装包、自动更新提醒", Icons.Filled.SystemUpdate, iconBlueBg, iconBlueTint, "应用 更新 版本 检查更新 github release apk 升级 下载") {
                                currentPage = SettingsPage.APP_UPDATE
                            },
                        ).filter {
                            it.title.contains(searchQuery, true) ||
                                it.subtitle.contains(searchQuery, true) ||
                                it.keywords.contains(searchQuery, true)
                        }
                        if (allItems.isEmpty()) {
                            item(key = "search-empty") {
                                EmptySectionHint("没有找到匹配的设置项")
                            }
                        } else {
                            item(key = "search-results") {
                                SettingsGroupCard {
                                    allItems.forEachIndexed { idx, entry ->
                                        if (idx > 0) SettingsRowDivider()
                                        SettingsNavRow(
                                            icon = entry.icon,
                                            iconBg = entry.iconBg,
                                            iconTint = entry.iconTint,
                                            title = entry.title,
                                            trailingText = entry.subtitle,
                                            onClick = entry.onClick,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // 1. 账号与网关引擎卡片（对齐图二顶部大卡片）
                        item(key = "home-account-engine") {
                            SettingsGroupCard {
                                val acc = dsh.account
                                val accTitle = when {
                                    acc == null -> if (dsh.connected) "DSH 账号" else "未连接账号"
                                    acc.displayContact.isNotBlank() && acc.displayContact != "—" -> acc.displayContact
                                    else -> acc.displayName
                                }
                                val accBalanceText = when {
                                    acc == null -> if (dsh.connected) "点击查看账号与余额" else "连接网关后同步"
                                    !acc.signedIn -> "未登录"
                                    else -> {
                                        val firstWallet = (acc.recharge + acc.bonus).firstOrNull()
                                        if (firstWallet != null) {
                                            val sym = if (firstWallet.currency.equals("USD", true)) "$" else "¥"
                                            "余额 $sym${com.dsh.remote.gateway.DshAccountSnapshot.formatBalance(firstWallet.balance)}"
                                        } else "已登录"
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { currentPage = SettingsPage.ACCOUNT }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                ) {
                                    AccountAvatar(
                                        avatarUrl = acc?.avatarUrl,
                                        displayName = acc?.displayName.orEmpty(),
                                        signedIn = acc?.signedIn == true,
                                        size = 44.dp,
                                        fallbackBg = iconBlueBg,
                                        fallbackTint = iconBlueTint,
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(accTitle, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                                        Spacer(Modifier.height(2.dp))
                                        Text(accBalanceText, fontSize = 13.sp, color = TextGray)
                                    }
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextGray, modifier = Modifier.size(20.dp))
                                }

                                SettingsRowDivider()

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { currentPage = SettingsPage.ENGINE }
                                        .padding(horizontal = 16.dp, vertical = 13.dp),
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Box(
                                            Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (dsh.connected) Color(0xFF4ADE80) else TextGray),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    val hostName = dsh.hostTitle.ifBlank { "远程网关" }
                                    val runState = if (dsh.connected) "运行中" else "未连接"
                                    Text(
                                        text = "$hostName · $runState · ${dsh.appVersion}",
                                        fontSize = 13.sp,
                                        color = TextGray,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextGray, modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        // 2. 「AI」分组（模型 / 权限 / 个性化）
                        item(key = "home-group-ai") {
                            SettingsGroupHeader("AI")
                            Spacer(Modifier.height(6.dp))
                            SettingsGroupCard {
                                val modelTrail = if (addedProviders.isNotEmpty()) "${addedProviders.size} 个提供商" else ""
                                SettingsNavRow(
                                    icon = Icons.Filled.AutoAwesome,
                                    iconBg = iconBlueBg,
                                    iconTint = iconBlueTint,
                                    title = "模型",
                                    trailingText = modelTrail,
                                    onClick = { currentPage = SettingsPage.MODELS },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Shield,
                                    iconBg = iconBlueBg,
                                    iconTint = iconBlueTint,
                                    title = "权限",
                                    trailingText = permDisplay,
                                    onClick = { currentPage = SettingsPage.PERMISSIONS },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Palette,
                                    iconBg = iconBlueBg,
                                    iconTint = iconBlueTint,
                                    title = "个性化",
                                    trailingText = "$appearanceDisplay · ${uiPrefs.fontSize}像素",
                                    onClick = { currentPage = SettingsPage.PERSONALIZATION },
                                )
                            }
                        }

                        // 3. 「能力」分组（插件 / Agent 预设 / 工作步骤展示 / 发送行为）
                        item(key = "home-group-cap") {
                            SettingsGroupHeader("能力")
                            Spacer(Modifier.height(6.dp))
                            SettingsGroupCard {
                                val userPluginCount = dsh.userPlugins.size
                                val enabledUserPlugins = dsh.userPlugins.count { it.enabled }
                                SettingsNavRow(
                                    icon = Icons.Filled.Widgets,
                                    iconBg = iconAmberBg,
                                    iconTint = iconAmberTint,
                                    title = "插件",
                                    trailingText = if (userPluginCount > 0) "$enabledUserPlugins/$userPluginCount 已启用" else "",
                                    onClick = { currentPage = SettingsPage.USER_PLUGINS },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Hub,
                                    iconBg = iconAmberBg,
                                    iconTint = iconAmberTint,
                                    title = "Agent 预设",
                                    trailingText = presetDisplay,
                                    onClick = { currentPage = SettingsPage.PRESETS },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Tune,
                                    iconBg = iconAmberBg,
                                    iconTint = iconAmberTint,
                                    title = "工作步骤展示",
                                    trailingText = transcriptDisplay,
                                    onClick = { currentPage = SettingsPage.CHAT_DISPLAY },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.SwapHoriz,
                                    iconBg = iconAmberBg,
                                    iconTint = iconAmberTint,
                                    title = "繁忙时发送行为",
                                    trailingText = busyDisplay,
                                    onClick = { currentPage = SettingsPage.CONVERSATION },
                                )
                            }
                        }

                        // 4. 「通用与系统」分组（手机通知 / 语言与存储）
                        item(key = "home-group-system") {
                            SettingsGroupHeader("系统")
                            Spacer(Modifier.height(6.dp))
                            SettingsGroupCard {
                                SettingsNavRow(
                                    icon = Icons.Filled.Notifications,
                                    iconBg = iconAmberBg,
                                    iconTint = iconAmberTint,
                                    title = "手机通知",
                                    trailingText = when {
                                        !hasNotificationPermission -> "未授权"
                                        notificationPrefs.enabled -> "已开启"
                                        else -> "已关闭"
                                    },
                                    onClick = { currentPage = SettingsPage.NOTIFICATIONS },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Security,
                                    iconBg = iconGreenBg,
                                    iconTint = iconGreenTint,
                                    title = "权限设置",
                                    trailingText = buildString {
                                        if (localDshPowerSave) append("省电开 · ")
                                        append("已授 ${devicePermSnapshot.totalGrantedCount}/${devicePermSnapshot.totalCount}")
                                    },
                                    onClick = {
                                        refreshDevicePerms()
                                        currentPage = SettingsPage.DEVICE_PERMISSIONS
                                    },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.SystemUpdate,
                                    iconBg = iconBlueBg,
                                    iconTint = iconBlueTint,
                                    title = "应用更新",
                                    trailingText = when {
                                        appUpdateState.status == AppUpdateStatus.CHECKING -> "检查中…"
                                        appUpdateState.status == AppUpdateStatus.DOWNLOADING -> "下载中 ${appUpdateState.downloadProgress}%"
                                        appUpdateState.hasUpdate && appUpdateState.latestRelease != null ->
                                            "发现 v${appUpdateState.latestRelease.versionName}"
                                        else -> "v${appUpdateState.currentVersion.trimStart('v', 'V')}"
                                    },
                                    highlightTrailing = appUpdateState.hasUpdate && appUpdateState.latestRelease != null,
                                    onClick = { currentPage = SettingsPage.APP_UPDATE },
                                )
                                SettingsRowDivider()
                                SettingsNavRow(
                                    icon = Icons.Filled.Language,
                                    iconBg = iconSlateBg,
                                    iconTint = iconSlateTint,
                                    title = "语言与存储",
                                    trailingText = langDisplay,
                                    onClick = { currentPage = SettingsPage.SYSTEM },
                                )
                            }
                        }
                    }
                }

                // ==================== 二级页：模型（简约：已添加 + 添加模型提供商） ====================
                SettingsPage.MODELS -> {
                    item(key = "sub-mod-header") {
                        Text(
                            "填入各提供商的 API 密钥即可使用其模型。",
                            fontSize = 13.5.sp,
                            color = TextGray,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                    if (addedProviders.isEmpty()) {
                        item(key = "sub-mod-empty") {
                            EmptySectionHint(
                                if (dsh.connected) "暂未添加模型提供商，请点击下方按钮添加。" else "连接网关后可查看并管理已添加的模型提供商。"
                            )
                        }
                    } else {
                        items(addedProviders, key = { "prov#${it.provider}#${it.settingsNs}" }) { prov ->
                            val modelCount = remember(dsh.modelCatalog, settings, prov) {
                                val fromSettings = (resolveJsonObject(settings?.find(prov.settingsNs)?.user, prov.settingsPath)?.get("models") as? kotlinx.serialization.json.JsonArray)?.size
                                fromSettings ?: dsh.modelCatalog.count { it.provider == prov.provider }
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = SurfaceWhite,
                                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { editingProviderKey = "${prov.provider}#${prov.settingsNs}" },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                prov.displayName,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = TextWhite,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(if (prov.keyConfigured) Color(0xFF22C55E) else Color(0xFFF59E0B)),
                                            )
                                        }
                                        val subParts = buildList {
                                            if (modelCount > 0) add("$modelCount 个模型")
                                            add(if (prov.keyConfigured) "已配置密钥" else "未配置密钥")
                                            if (prov.baseUrl.isNotBlank()) add(prov.baseUrl.removePrefix("https://").removePrefix("http://"))
                                        }.joinToString(" · ")
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            subParts,
                                            fontSize = 12.sp,
                                            color = TextGray,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ChipBg,
                                        border = BorderStroke(1.dp, BorderLight),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { editingProviderKey = "${prov.provider}#${prov.settingsNs}" },
                                    ) {
                                        Text("编辑", fontSize = 13.sp, color = TextWhite, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                                    }
                                }
                            }
                        }
                    }
                    item(key = "sub-mod-add") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = SurfaceWhite,
                            border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(enabled = dsh.connected) { showAddProviderDialog = true },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(vertical = 14.dp),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = if (dsh.connected) TextWhite else TextGray, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("添加模型提供商", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (dsh.connected) TextWhite else TextGray)
                            }
                        }
                    }
                }

                // ==================== 二级页：权限 ====================
                SettingsPage.PERMISSIONS -> {
                    item(key = "sub-perm") {
                        val presets = if (dsh.permissionCatalog.isNotEmpty()) dsh.permissionCatalog else listOf(
                            LiveSession.PermissionOption("read-only", "只读访问", "只能读取文件，不能修改或运行命令"),
                            LiveSession.PermissionOption("workspace-write", "工作区内修改", "可在工作区内读写文件并运行命令"),
                            LiveSession.PermissionOption("danger-full-access", "完全权限", "允许完全读写文件与运行命令"),
                            LiveSession.PermissionOption("auto", "自动审批", "按操作风险自动判断授权"),
                        )
                        SettingsCard {
                            SettingOptionList(
                                title = "新会话默认权限",
                                subtitle = "新建对话时默认采用的权限级别",
                                options = presets.map {
                                    Triple(
                                        it.value,
                                        DshSettingsSnapshot.localizedOptionLabel(it.value).ifBlank { it.name },
                                        it.description,
                                    )
                                },
                                selectedId = uiPrefs.defaultPermission,
                                onSelect = { preset ->
                                    onMutateSetting("permission", listOf("defaultPreset"), JsonPrimitive(preset), false)
                                    if (dsh.sessionId.isNotBlank()) onSetPermission(preset)
                                },
                            )
                        }
                    }
                }

                // ==================== 二级页：个性化（外观 / 字号 / 更多字体） ====================
                SettingsPage.PERSONALIZATION -> {
                    item(key = "sub-pers-appearance") {
                        SettingsCard {
                            Text("外观", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                AppearanceTile(Icons.Filled.LightMode, "浅色", uiPrefs.appearance == "light", Modifier.weight(1f)) {
                                    onMutateSetting("ui-theme", listOf("preference"), JsonPrimitive("light"), false)
                                }
                                AppearanceTile(Icons.Filled.DarkMode, "深色", uiPrefs.appearance == "dark", Modifier.weight(1f)) {
                                    onMutateSetting("ui-theme", listOf("preference"), JsonPrimitive("dark"), false)
                                }
                                AppearanceTile(Icons.Filled.Computer, "跟随系统", uiPrefs.appearance == "system", Modifier.weight(1f)) {
                                    onMutateSetting("ui-theme", listOf("preference"), JsonPrimitive("system"), false)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (uiPrefs.appearance == "system") {
                                    "当前跟随手机：在系统设置里切换深色/浅色，本界面立即跟着变，不用重开 App。"
                                } else {
                                    "选了浅色/深色后界面固定这一档；想跟着手机走就点「跟随系统」。"
                                },
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = TextGray,
                            )
                        }
                    }

                    // 思考动效个性化：10 种效果实时预览，点击即切换，聊天轨迹立即跟随
                    item(key = "sub-pers-thinking-effect") {
                        SettingsCard {
                            Text("思考动效", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "智能体思考时的点阵效果 · 速度 1，选中即在对话中生效；下方格子实时预览当前粒子设置",
                                fontSize = 11.5.sp, lineHeight = 16.sp, color = TextGray,
                            )
                            Spacer(Modifier.height(12.dp))
                            val currentEffect = ThinkingEffectPrefs.presetId.value
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                ThinkingEffects.PRESETS.forEach { p ->
                                    val selected = currentEffect == p.id
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                        modifier = Modifier
                                            .width(96.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (selected) p.color.copy(alpha = 0.12f) else ChipBg)
                                            .border(
                                                width = if (selected) 1.5.dp else 0.5.dp,
                                                color = if (selected) p.color else BorderLight,
                                                shape = RoundedCornerShape(12.dp),
                                            )
                                            .clickable { ThinkingEffectPrefs.set(context, p.id) }
                                            .padding(vertical = 10.dp, horizontal = 4.dp),
                                    ) {
                                        ThinkingEffectCanvas(
                                            presetId = p.id,
                                            active = true,
                                            modifier = Modifier.size(36.dp),
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "${p.code} ${p.title}",
                                            fontSize = 10.5.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) p.color else TextGray,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            HorizontalDivider(color = BorderLight.copy(alpha = 0.6f))
                            Spacer(Modifier.height(10.dp))

                            // 密度滑杆：5/7/9/11/13 奇数点阵
                            ThinkingSliderRow(
                                title = "粒子密度",
                                subtitle = "点阵网格数，越密粒子越细",
                                value = ThinkingEffectPrefs.gridSize.value.toFloat(),
                                valueRange = 5f..13f,
                                steps = 3, // 5,7,9,11,13 共5档 → 4段 → steps=3
                                valueLabel = { "${it.roundToInt()}×${it.roundToInt()}" },
                                onChange = { ThinkingEffectPrefs.setGrid(context, it.roundToInt()) },
                            )
                            Spacer(Modifier.height(10.dp))
                            // 粒子大小滑杆：0.6..1.6 系数
                            ThinkingSliderRow(
                                title = "粒子大小",
                                subtitle = "单个粒子（小方块）的边长系数",
                                value = ThinkingEffectPrefs.particleScale.value,
                                valueRange = 0.6f..1.6f,
                                steps = 9, // 每 0.1 一档
                                valueLabel = { String.format("%.1f×", it) },
                                onChange = { ThinkingEffectPrefs.setScale(context, it) },
                            )
                        }
                    }

                    item(key = "sub-pers-fonts") {
                        SettingsCard {
                            FontStepperRow(
                                title = "字号大小",
                                subtitle = "仅影响会话内容的字号",
                                value = uiPrefs.fontSize,
                                min = 10,
                                max = 22,
                                unit = "像素",
                                onChange = { onMutateSetting("ui-theme", listOf("fontSize"), JsonPrimitive(it), false) },
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showMoreFonts = !showMoreFonts }
                                    .padding(vertical = 6.dp),
                            ) {
                                Text("更多字体设置", fontSize = 13.5.sp, color = LinkBlue, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                Icon(
                                    if (showMoreFonts) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = LinkBlue,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            if (showMoreFonts) {
                                Spacer(Modifier.height(8.dp))
                                FontStepperRow(
                                    title = "代码字号",
                                    subtitle = "用于代码块、行内代码、文件预览与工具代码输出",
                                    value = uiPrefs.codeFontSize,
                                    min = 10,
                                    max = 20,
                                    unit = "像素",
                                    onChange = { onMutateSetting("ui-theme", listOf("codeFontSize"), JsonPrimitive(it), false) },
                                )
                                Spacer(Modifier.height(10.dp))
                                FontStepperRow(
                                    title = "终端与轨迹字号",
                                    subtitle = "用于聊天轨迹步骤、思考推理与终端命令输出",
                                    value = uiPrefs.terminalFontSize,
                                    min = 10,
                                    max = 20,
                                    unit = "像素",
                                    onChange = { onMutateSetting("ui-theme", listOf("terminalFontSize"), JsonPrimitive(it), false) },
                                )
                                Spacer(Modifier.height(10.dp))
                                val curStyle = when {
                                    uiPrefs.textFontFamily.contains("serif", true) &&
                                        !uiPrefs.textFontFamily.contains("sans", true) -> "serif"
                                    uiPrefs.textFontFamily.contains("mono", true) -> "mono"
                                    else -> "default"
                                }
                                SettingSegmentRow(
                                    title = "正文排版风格",
                                    subtitle = "应用于聊天界面与长文阅读正文",
                                    options = listOf("default" to "默认无衬线", "serif" to "衬线阅读", "mono" to "等宽字体"),
                                    selectedId = curStyle,
                                    enabled = true,
                                    onSelect = { style ->
                                        val fam = when (style) {
                                            "serif" -> "serif"
                                            "mono" -> "monospace"
                                            else -> ""
                                        }
                                        onMutateSetting("ui-theme", listOf("textFontFamily"), JsonPrimitive(fam), false)
                                    },
                                )
                                Spacer(Modifier.height(12.dp))
                                // 实时所见即所得排版预览卡片：调节字号/代码字号/终端字号/正文排版风格时即时反馈
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(0.5.dp, BorderLight),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.padding(12.dp),
                                    ) {
                                        Text("排版实时预览", fontSize = 11.5.sp, color = TextGray, fontWeight = FontWeight.Medium)
                                        Text(
                                            text = "正文效果：DeepSeek Harness 远程助手（abc 123）",
                                            fontFamily = DshTheme.fontFamily,
                                            fontSize = DshTheme.textFontSizeSp.sp,
                                            letterSpacing = DshTheme.letterSpacingSp.sp,
                                            lineHeight = (DshTheme.textFontSizeSp * DshTheme.lineHeightMultiplier).sp,
                                            color = TextWhite,
                                        )
                                        Text(
                                            text = "val code = \"代码字号 ${uiPrefs.codeFontSize}px\"",
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontSize = DshTheme.codeFontSizeSp.sp,
                                            color = LinkBlue,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(CodeBg)
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                        )
                                        Text(
                                            text = "$ 终端与轨迹字号 ${uiPrefs.terminalFontSize}px · 运行命令 ls -la",
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontSize = DshTheme.terminalFontSizeSp.sp,
                                            color = TextGray,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ==================== 二级页：工作步骤与展示 ====================
                SettingsPage.CHAT_DISPLAY -> {
                    item(key = "sub-chat-steps") {
                        WorkStepsSettings(
                            transcriptView = uiPrefs.transcriptView,
                            collapseTiming = uiPrefs.collapseTiming,
                            foldedReplies = uiPrefs.foldedReplies,
                            onTranscriptViewChange = {
                                onMutateSetting("ui-chat", listOf("transcriptView"), JsonPrimitive(it), false)
                            },
                            onCollapseTimingChange = {
                                onMutateSetting("ui-chat", listOf("collapseTiming"), JsonPrimitive(it), false)
                            },
                            onFoldedRepliesChange = {
                                onMutateSetting("ui-chat", listOf("foldedReplies"), JsonPrimitive(it), false)
                            },
                        )
                    }
                }

                // ==================== 二级页：繁忙时发送行为 ====================
                SettingsPage.CONVERSATION -> {
                    item(key = "sub-conv") {
                        SettingsCard {
                            SettingSegmentRow(
                                title = "繁忙时的发送行为",
                                subtitle = "智能体运行中点击发送时的处理策略",
                                options = listOf("queue" to "排队发送", "steer" to "立即插话"),
                                selectedId = dsh.promptMode.ifBlank { uiPrefs.busyEnter },
                                enabled = true,
                                onSelect = onSetPromptMode,
                            )
                        }
                    }
                }

                // ==================== 二级页：插件（只保留已安装插件：内置插件配置与实验性插件分组已移除） ====================
                SettingsPage.USER_PLUGINS -> {
                    item(key = "sub-up-header") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = SurfaceWhite,
                                border = BorderStroke(1.dp, BorderLight),
                                modifier = Modifier.weight(1f),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Icon(Icons.Filled.Search, contentDescription = null, tint = TextGray, modifier = Modifier.size(17.dp))
                                    Spacer(Modifier.width(8.dp))
                                    BasicTextField(
                                        value = userPluginSearch,
                                        onValueChange = { userPluginSearch = it },
                                        singleLine = true,
                                        cursorBrush = SolidColor(LinkBlue),
                                        textStyle = TextStyle(color = TextWhite, fontSize = 14.sp),
                                        modifier = Modifier.weight(1f),
                                        decorationBox = { inner ->
                                            if (userPluginSearch.isEmpty()) Text("搜索插件", color = TextGray, fontSize = 14.sp)
                                            inner()
                                        },
                                    )
                                    if (userPluginSearch.isNotEmpty()) {
                                        Icon(Icons.Filled.Close, contentDescription = "清除", tint = TextGray, modifier = Modifier.size(16.dp).clickable { userPluginSearch = "" })
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = LinkBlue.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(22.dp))
                                    .clickable(enabled = dsh.connected && !dsh.userPluginsBusy) {
                                        onSearchMarketPlugins("")
                                        showInstallPluginDialog = true
                                    },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                                ) {
                                    if (dsh.userPluginsBusy) {
                                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = LinkBlue)
                                    } else {
                                        Icon(Icons.Filled.Add, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(17.dp))
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (dsh.userPluginsBusy) "安装中" else "添加插件", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = LinkBlue)
                                }
                            }
                        }
                        if (dsh.userPluginsBusy) {
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = LinkBlue.copy(alpha = 0.10f),
                                border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.30f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = LinkBlue)
                                    Spacer(Modifier.width(8.dp))
                                    Text("正在从网关下载并安装插件，请稍候…", fontSize = 12.5.sp, color = LinkBlue)
                                }
                            }
                        }
                    }

                    // 1) 已安装插件所需的命名空间与清单（内置插件配置与实验性插件分组已移除）
                    val allPluginNamespaces = settings?.namespaces.orEmpty()
                        .filter { it.section == TabSection.PLUGINS }
                    val allInventoryRows = buildList {
                        val inv = dsh.pluginInventory
                        if (inv != null) {
                            addAll(inv.entries)
                            inv.agentPresets.forEach { addAll(it.rows) }
                        }
                    }.distinctBy { it.moduleName }

                    // 2) 已安装插件（对齐 DSH PluginManagerPage.tsx 的 mine 分组：来自 pluginManager/listBundles 的非官方已安装插件包）
                    val coveredUserModules = dsh.userPlugins
                        .flatMap { listOf(it.id) + it.moduleNames }
                        .toHashSet()
                    val inventoryInstalled = allInventoryRows
                        .filter { !it.builtIn && !it.experimental && it.moduleName !in coveredUserModules }
                        .map { item ->
                            LiveSession.UserPluginItem(
                                id = item.moduleName,
                                name = DshSettingsSnapshot.localizedPluginTitle(item.moduleName, item.title),
                                version = item.version,
                                description = localizedPluginDescription(item.moduleName, item.description),
                                enabled = item.enabled,
                                source = item.origin,
                                errorDiagnostic = item.diagnostic,
                                moduleNames = listOf(item.moduleName),
                            )
                        }
                    val mergedInstalled = (dsh.userPlugins + inventoryInstalled)
                        .distinctBy { it.id }
                        .filter { item ->
                            userPluginSearch.isBlank() ||
                                item.name.contains(userPluginSearch, true) ||
                                item.id.contains(userPluginSearch, true) ||
                                item.description.contains(userPluginSearch, true)
                        }

                    item(key = "sub-up-installed-hdr") {
                        SettingsGroupHeader("已安装插件")
                    }

                    if (mergedInstalled.isEmpty()) {
                        item(key = "sub-up-empty") {
                            EmptySectionHint(
                                if (!dsh.connected) "连接网关后可查看与管理已安装插件"
                                else if (userPluginSearch.isBlank()) "暂无已安装的第三方插件，点击右上角「添加插件」下载安装"
                                else "未找到匹配的已安装插件",
                            )
                        }
                    } else {
                        items(mergedInstalled, key = { "user-plugin#${it.id}" }) { plugin ->
                            val matchingNs = (listOf(plugin.id) + plugin.moduleNames).firstNotNullOfOrNull { mod ->
                                findMatchingNamespaceForPlugin(mod, allPluginNamespaces)
                            }
                            val expanded = expandedPlugins[plugin.id] ?: false
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = SurfaceWhite,
                                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        viewingPluginDetail = PluginDetailTarget(
                                            id = plugin.id,
                                            title = plugin.name,
                                            version = plugin.version,
                                            description = plugin.description,
                                            enabled = plugin.enabled,
                                            experimental = false,
                                            removable = plugin.removable,
                                            installed = plugin.installed,
                                            source = plugin.source,
                                            errorDiagnostic = plugin.errorDiagnostic,
                                            moduleNames = plugin.moduleNames,
                                            updatable = plugin.registryUpdatable,
                                        )
                                    },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconBadge(Icons.Filled.Widgets, iconPurpleBg, iconPurpleTint)
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = plugin.name,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = TextWhite,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (plugin.version.isNotBlank()) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = ChipBg,
                                                    ) {
                                                        Text(
                                                            text = "v${plugin.version}",
                                                            fontSize = 10.5.sp,
                                                            color = TextGray,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            if (plugin.id != plugin.name) {
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    text = plugin.id,
                                                    fontSize = 11.sp,
                                                    color = TextGray.copy(alpha = 0.85f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Switch(
                                            checked = plugin.enabled,
                                            enabled = dsh.connected && !dsh.userPluginsBusy,
                                            onCheckedChange = { onToggleUserPlugin(plugin.id, it) },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Color.White,
                                                checkedTrackColor = LinkBlue,
                                            ),
                                        )
                                    }
                                    if (plugin.description.isNotBlank()) {
                                        Text(
                                            text = plugin.description,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = TextGray,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (plugin.errorDiagnostic.isNotBlank()) {
                                        Text(
                                            text = plugin.errorDiagnostic,
                                            fontSize = 11.5.sp,
                                            color = Color(0xFFDC2626),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = "查看介绍",
                                            fontSize = 11.5.sp,
                                            color = LinkBlue,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = LinkBlue,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.weight(1f))
                                        if (matchingNs != null) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = ChipBg,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable { expandedPlugins[plugin.id] = !expanded },
                                            ) {
                                                Text(
                                                    text = if (expanded) "收起配置" else "配置",
                                                    fontSize = 11.5.sp,
                                                    color = TextGray,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                        if (plugin.registryUpdatable) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = LinkBlue.copy(alpha = 0.10f),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable(enabled = dsh.connected && !dsh.userPluginsBusy) {
                                                        onUpdateUserPlugin(plugin.id)
                                                    },
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Refresh,
                                                        contentDescription = "更新插件",
                                                        tint = LinkBlue,
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                    Text(
                                                        text = "更新",
                                                        fontSize = 11.5.sp,
                                                        color = LinkBlue,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                            }
                                        }
                                        if (plugin.removable) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = Color(0xFFDC2626).copy(alpha = 0.1f),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable(enabled = dsh.connected && !dsh.userPluginsBusy) {
                                                        confirmUninstallPluginId = plugin.id
                                                    },
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.DeleteOutline,
                                                        contentDescription = "删除插件",
                                                        tint = Color(0xFFDC2626),
                                                        modifier = Modifier.size(13.dp),
                                                    )
                                                    Text(
                                                        text = "删除",
                                                        fontSize = 11.5.sp,
                                                        color = Color(0xFFDC2626),
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (expanded && matchingNs != null) {
                                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = BorderLight.copy(alpha = 0.6f))
                                        SchemaNamespaceFields(
                                            ns = matchingNs,
                                            writable = writable,
                                            onMutate = onMutateSetting,
                                            onEditText = { f, cur -> editingTextField = Triple(matchingNs, f, cur) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ==================== 二级页：Agent 预设 ====================
                SettingsPage.PRESETS -> {
                    item(key = "sub-preset-intro") {
                        Text(
                            "选择 Agent 的工具和工作方式。日常任务用「标准模式」，扩展能力用「创造模式」。",
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            color = TextGray,
                        )
                    }
                    // 网关真值优先：已同步过就照网关展示（含空），只有从未同步成功时才用内置占位
                    val presetsList = when {
                        dsh.agentPresets.isNotEmpty() -> dsh.agentPresets
                        dsh.agentPresetsSynced -> emptyList()
                        else -> fallbackAgentPresets(uiPrefs.defaultPreset)
                    }
                    if (presetsList.isEmpty()) {
                        item(key = "sub-preset-empty") {
                            Text(
                                "网关没有返回任何 Agent 预设，请检查 DSH 的预设注册表配置。",
                                fontSize = 12.5.sp,
                                color = TextGray,
                            )
                        }
                    }
                    items(presetsList, key = { "preset#${it.id}" }) { preset ->
                        val isDefault = preset.isDefault || uiPrefs.defaultPreset == preset.id
                        AgentPresetCard(
                            preset = preset,
                            isDefault = isDefault,
                            canSwitch = writable && preset.broken.isBlank(),
                            onSetDefault = {
                                onMutateSetting("agent-preset-registry", listOf("selectedDefault"), JsonPrimitive(preset.id), false)
                            },
                            onViewGuide = { viewingPresetGuide = preset },
                        )
                    }
                }

                // ==================== 二级页：账号信息 ====================
                SettingsPage.ACCOUNT -> {
                    item(key = "sub-acc") {
                        val acc = dsh.account
                        SettingsCard(title = "DeepSeek 账号与额度") {
                            if (acc == null && !dsh.connected) {
                                Text(
                                    "连接网关后可查看账号登录态与余额",
                                    color = TextGray,
                                    fontSize = 13.5.sp,
                                )
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp),
                                ) {
                                    AccountAvatar(
                                        avatarUrl = acc?.avatarUrl,
                                        displayName = acc?.displayName.orEmpty(),
                                        signedIn = acc?.signedIn == true,
                                        size = 54.dp,
                                        fallbackBg = iconBlueBg,
                                        fallbackTint = iconBlueTint,
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = if (acc?.signedIn == true) acc.displayName else "未登录 DeepSeek 账号",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextWhite,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = if (acc?.signedIn == true) acc.displayContact else "点击下方按钮跳转浏览器完成授权登录",
                                            fontSize = 12.5.sp,
                                            color = TextGray,
                                        )
                                    }
                                }
                                if (acc != null) {
                                    InfoKVRow("登录状态", if (acc.signedIn) "已登录" else "未登录")
                                    if (acc.signedIn) {
                                        InfoKVRow("账号名称", acc.displayName)
                                        InfoKVRow("联系方式", acc.displayContact)
                                        if (acc.recharge.isEmpty() && acc.bonus.isEmpty()) {
                                            InfoKVRow("钱包余额", "—")
                                        } else {
                                            acc.recharge.forEach { w ->
                                                val sym = if (w.currency.equals("USD", true)) "$" else "¥"
                                                InfoKVRow("充值钱包", "$sym${com.dsh.remote.gateway.DshAccountSnapshot.formatBalance(w.balance)}")
                                            }
                                            acc.bonus.forEach { w ->
                                                val sym = if (w.currency.equals("USD", true)) "$" else "¥"
                                                InfoKVRow("赠送额度", "$sym${com.dsh.remote.gateway.DshAccountSnapshot.formatBalance(w.balance)}")
                                            }
                                        }
                                    }
                                }
                                if (dsh.accountAuthBusy && !dsh.accountAuthStatus.isNullOrBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = LinkBlue)
                                        Spacer(Modifier.width(8.dp))
                                        Text(dsh.accountAuthStatus.orEmpty(), fontSize = 12.5.sp, color = LinkBlue, modifier = Modifier.weight(1f))
                                    }
                                }
                                if (dsh.connected) {
                                    Spacer(Modifier.height(14.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (acc?.signedIn == true) {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = Color(0xFFDC2626).copy(alpha = 0.1f),
                                                border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.3f)),
                                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { confirmSignOut = true },
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                                    Icon(Icons.Filled.Logout, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("退出登录", fontSize = 13.sp, color = Color(0xFFDC2626))
                                                }
                                            }
                                        } else if (dsh.accountAuthBusy) {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = ChipBg,
                                                border = BorderStroke(1.dp, BorderLight),
                                                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onCancelAccountLogin),
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                                    Icon(Icons.Filled.Close, contentDescription = null, tint = TextGray, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("取消授权", fontSize = 13.sp, color = TextGray)
                                                }
                                            }
                                        } else {
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = LinkBlue,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable {
                                                        onStartAccountLogin { url ->
                                                            runCatching {
                                                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                                }
                                                                context.startActivity(intent)
                                                            }
                                                        }
                                                    },
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                                                    Icon(Icons.Filled.Login, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("登录 DeepSeek 账号", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.White)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // ==================== 二级页：引擎与连接 ====================
                SettingsPage.ENGINE -> {
                    item(key = "sub-eng-route") {
                        SettingsCard(title = "连接设置") {
                            val modeSubtitle = when (dsh.connectionMode) {
                                "auto" -> "优先尝试同域网直连；探测失败或 45s 内重连 ≥2 次自动熔断降级至中继连接（默认新装/升级仍为中继连接）"
                                "lan" -> "强制使用同域网直连，不自动降级到中继；需与宿主机处于同一局域网"
                                else -> "始终使用中继连接（新装与旧包升级默认项，稳定优先，不探测局域网）"
                            }
                            SettingSegmentRow(
                                title = "连接方式",
                                subtitle = modeSubtitle,
                                options = listOf(
                                    "auto" to "自动",
                                    "relay" to "中继连接",
                                    "lan" to "同域网连接",
                                ),
                                selectedId = dsh.connectionMode,
                                enabled = true,
                                onSelect = onUpdateConnectionMode,
                            )
                            if (dsh.connected && dsh.activeRouteLabel.isNotBlank()) {
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                InfoKVRow("当前链路", dsh.activeRouteLabel)
                            }
                        }
                    }
                    item(key = "sub-eng") {
                        SettingsCard(title = "宿主机与网关引擎") {
                            InfoKVRow("当前网关", dsh.hostTitle.ifBlank { "未选择" })
                            InfoKVRow("连接状态", dsh.liveStatus.ifBlank { dsh.syncStatus })
                            InfoKVRow("同步状态", dsh.syncStatus)
                            InfoKVRow("引擎版本", dsh.appVersion)
                            if (dsh.dshUpdateState == "available") {
                                dsh.dshLatestVersion?.takeIf { it.isNotBlank() }?.let { InfoKVRow("最新版本", it) }
                            }
                            if (dsh.dshUpdateState == "error") {
                                dsh.dshUpdateError?.takeIf { it.isNotBlank() }?.let { InfoKVRow("检查失败", it) }
                            }
                            if (dsh.sessionCwd.isNotBlank()) InfoKVRow("工作目录", dsh.sessionCwd)
                            Spacer(Modifier.height(12.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LinkBlue.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(
                                            enabled = dsh.dshUpdateState != "checking",
                                            onClick = {
                                                if (dsh.dshUpdateState == "available") {
                                                    onOpenDshRelease(dsh.dshLatestVersion.orEmpty())
                                                } else {
                                                    onCheckDshUpdate()
                                                }
                                            },
                                        ),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                        if (dsh.dshUpdateState == "checking") {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = LinkBlue)
                                        } else {
                                            Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(15.dp))
                                        }
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            when (dsh.dshUpdateState) {
                                                "checking" -> "正在检查…"
                                                "upToDate" -> "已是最新版本 · 再次检查"
                                                "available" -> "发现新版本 · 点击查看"
                                                else -> "检查更新"
                                            },
                                            fontSize = 13.sp,
                                            color = LinkBlue,
                                        )
                                    }
                                }
                                if (dsh.canRestartGateway) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = LinkBlue.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.35f)),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = !dsh.gatewayRestarting, onClick = onRestartGateway),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                            if (dsh.gatewayRestarting) {
                                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = LinkBlue)
                                            } else {
                                                Icon(Icons.Filled.RestartAlt, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(15.dp))
                                            }
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                if (dsh.gatewayRestarting) "正在重启…" else "重启网关",
                                                fontSize = 13.sp,
                                                color = LinkBlue,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "sub-eng-local-power") {
                        SettingsCard(title = "本机 DSH 后台运行") {
                            SettingSwitchRow(
                                title = "省电模式",
                                subtitle = "默认关闭（退出或划掉 App 时本机 DSH 后台继续运行）；开启后切后台保活，划掉 App 卡片或退出时自动优雅停止本机 DSH 及 PRoot/Node 子进程",
                                checked = localDshPowerSave,
                                onCheckedChange = onToggleLocalDshPowerSave,
                            )
                        }
                    }
                }

                // ==================== 二级页：手机通知 ====================
                SettingsPage.NOTIFICATIONS -> {
                    if (!hasNotificationPermission) {
                        item(key = "sub-notif-perm") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFFFEF3C7),
                                border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Notifications,
                                        contentDescription = null,
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "尚未开启系统通知权限",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF92400E),
                                        )
                                        Text(
                                            "授权后可在任务完成、中断、报错、审批与提问，以及 BOT 审批/提问/接管时实时推送到通知栏",
                                            fontSize = 12.sp,
                                            color = Color(0xFF92400E).copy(alpha = 0.85f),
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFFD97706),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                val act = context as? MainActivity
                                                if (act != null) {
                                                    act.requestNotificationPermissionOrOpenSettings()
                                                } else {
                                                    onOpenSystemNotificationSettings()
                                                }
                                            },
                                    ) {
                                        Text(
                                            "去开启",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "sub-notif-master") {
                        SettingsCard {
                            SettingSwitchRow(
                                title = "启用手机系统通知",
                                subtitle = "点击通知可直接跳转回对应的远程会话",
                                checked = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(enabled = checked) }
                                },
                            )
                        }
                    }

                    item(key = "sub-notif-events") {
                        SettingsGroupHeader("通知场景")
                        Spacer(Modifier.height(6.dp))
                        SettingsCard {
                            SettingSwitchRow(
                                title = "任务完成",
                                subtitle = "AI 完整完成一轮任务后发送通知",
                                checked = notificationPrefs.notifyCompleted,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyCompleted = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "任务中断",
                                subtitle = "任务被停止、阻塞或异常中断时发送通知",
                                checked = notificationPrefs.notifyInterrupted,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyInterrupted = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "任务报错",
                                subtitle = "本轮运行失败、认证或额度错误时发送高优通知",
                                checked = notificationPrefs.notifyError,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyError = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "需要审批",
                                subtitle = "工具越权审批、行动确认或计划审查等待你处理时发送高优通知",
                                checked = notificationPrefs.notifyApproval,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyApproval = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "提问问题",
                                subtitle = "AI 发起提问卡片等待你的回复时发送高优通知",
                                checked = notificationPrefs.notifyQuestion,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyQuestion = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "网关连接状态",
                                subtitle = "远程网关断线重连及恢复连接时发送状态通知",
                                checked = notificationPrefs.notifyGatewayStatus,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyGatewayStatus = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "BOT 需要审批",
                                subtitle = "BOT 请求工具/行动审批等待你确认时发送高优通知",
                                checked = notificationPrefs.notifyBotApproval,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyBotApproval = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "BOT 提问",
                                subtitle = "BOT 向你发起提问等待回复时发送高优通知",
                                checked = notificationPrefs.notifyBotQuestion,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyBotQuestion = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "BOT 申请接管",
                                subtitle = "虚拟屏运行到需人工介入时，BOT 申请接管会发送高优通知",
                                checked = notificationPrefs.notifyBotTakeover,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyBotTakeover = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "应用版本更新",
                                subtitle = "检测到 GitHub 发布最新版客户端安装包时推送通知并提示更新",
                                checked = notificationPrefs.notifyAppUpdate,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyAppUpdate = checked) }
                                },
                            )
                        }
                    }

                    item(key = "sub-notif-island") {
                        SettingsGroupHeader("流体云 / 灵动岛（ColorOS）")
                        Spacer(Modifier.height(6.dp))
                        SettingsCard {
                            SettingSwitchRow(
                                title = "显示运行状态胶囊",
                                subtitle = "状态栏胶囊显示运行中会话个数或当前动作；展开查看审批、提问与今日工作统计",
                                checked = islandPrefs.enabled,
                                onCheckedChange = { checked -> updateIsland { it.copy(enabled = checked) } },
                            )
                            if (islandPrefs.enabled) {
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                SettingSwitchRow(
                                    title = "退出 App 后常驻上岛",
                                    subtitle = "开启后无会话运行时退到后台也显示今日概览胶囊（关闭则空闲即收起）",
                                    checked = islandPrefs.alwaysOn,
                                    onCheckedChange = { checked -> updateIsland { it.copy(alwaysOn = checked) } },
                                )
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                SettingSwitchRow(
                                    title = "展开显示今日概览",
                                    subtitle = "无待审批或提问时，面板显示今日工作时长与消耗的 token",
                                    checked = islandPrefs.showDailyStats,
                                    onCheckedChange = { checked -> updateIsland { it.copy(showDailyStats = checked) } },
                                )
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                SettingSwitchRow(
                                    title = "仅在有待办时显示",
                                    subtitle = "开启后只上审批与提问，平时（含今日概览）不显示——与「退出后常驻」互斥，以本项为准",
                                    checked = islandPrefs.approvalOnly,
                                    onCheckedChange = { checked -> updateIsland { it.copy(approvalOnly = checked) } },
                                )
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                SettingSwitchRow(
                                    title = "显示思考摘要",
                                    subtitle = "默认关闭：单会话思考时胶囊只显示「思考中」，不展示思考内容",
                                    checked = islandPrefs.showThinking,
                                    onCheckedChange = { checked -> updateIsland { it.copy(showThinking = checked) } },
                                )
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                SettingSwitchRow(
                                    title = "前台同会话也显示",
                                    subtitle = "关闭时你正在查看的会话不在状态栏重复显示轨迹（审批与提问不受影响）",
                                    checked = islandPrefs.inForeground,
                                    onCheckedChange = { checked -> updateIsland { it.copy(inForeground = checked) } },
                                )
                            }
                        }
                    }

                    item(key = "sub-notif-behavior") {
                        SettingsGroupHeader("提醒与保活")
                        Spacer(Modifier.height(6.dp))
                        SettingsCard {
                            SettingSwitchRow(
                                title = "后台连接保活",
                                subtitle = "切出 App 或锁屏时挂载静默前台服务，防止系统断网漏收通知",
                                checked = notificationPrefs.backgroundKeepAlive,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(backgroundKeepAlive = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "前台当前会话也弹窗提醒",
                                subtitle = "关闭时仅在后台、锁屏或其他会话触发时推送，避免打扰当前阅读",
                                checked = notificationPrefs.notifyInForeground,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyInForeground = checked) }
                                },
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 12.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LinkBlue,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onSendTestNotification),
                                ) {
                                    Text(
                                        "发送测试通知",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onOpenSystemNotificationSettings),
                                ) {
                                    Text(
                                        "系统通知渠道设置",
                                        fontSize = 13.sp,
                                        color = TextWhite,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // ==================== 二级页：权限设置（省电模式 + 手机非 Root 全部权限） ====================
                SettingsPage.DEVICE_PERMISSIONS -> {
                    devicePermissionsSettingsItems(
                        snapshot = devicePermSnapshot,
                        onRefresh = refreshDevicePerms,
                        localDshPowerSave = localDshPowerSave,
                        onToggleLocalDshPowerSave = onToggleLocalDshPowerSave,
                    )
                }

                // ==================== 二级页：应用更新（GitHub Releases） ====================
                SettingsPage.APP_UPDATE -> {
                    item(key = "sub-app-update-info") {
                        val lastCheckedText = remember(appUpdateState.lastCheckedAt) {
                            if (appUpdateState.lastCheckedAt <= 0L) {
                                "尚未检查"
                            } else {
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                    .format(Date(appUpdateState.lastCheckedAt))
                            }
                        }
                        SettingsCard(title = "客户端版本") {
                            InfoKVRow("当前版本", "v${appUpdateState.currentVersion.trimStart('v', 'V')}")
                            InfoKVRow("构建类型", appUpdateState.buildType)
                            InfoKVRow("发布仓库", GitHubReleaseChecker.DEFAULT_GITHUB_REPO)
                            InfoKVRow("上次检查", lastCheckedText)
                            if (appUpdateState.hasUpdate && appUpdateState.latestRelease != null) {
                                InfoKVRow("最新版本", "v${appUpdateState.latestRelease.versionName}")
                            } else if (appUpdateState.status == AppUpdateStatus.UP_TO_DATE) {
                                InfoKVRow("检查结果", "已是最新版本")
                            }
                            appUpdateState.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                                InfoKVRow("状态提示", err)
                            }
                            Spacer(Modifier.height(12.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (appUpdateState.hasUpdate && appUpdateState.latestRelease != null) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = LinkBlue,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(onClick = onOpenAppUpdateDialog),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.Download,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = if (appUpdateState.status == AppUpdateStatus.DOWNLOADING) {
                                                    "查看下载进度 (${appUpdateState.downloadProgress}%)"
                                                } else {
                                                    "更新到 v${appUpdateState.latestRelease.versionName}"
                                                },
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LinkBlue.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(
                                            enabled = appUpdateState.status != AppUpdateStatus.CHECKING &&
                                                appUpdateState.status != AppUpdateStatus.DOWNLOADING,
                                            onClick = onCheckAppUpdate,
                                        ),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    ) {
                                        if (appUpdateState.status == AppUpdateStatus.CHECKING) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = LinkBlue,
                                            )
                                        } else {
                                            Icon(
                                                Icons.Filled.Refresh,
                                                contentDescription = null,
                                                tint = LinkBlue,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = when (appUpdateState.status) {
                                                AppUpdateStatus.CHECKING -> "正在检查…"
                                                AppUpdateStatus.UP_TO_DATE -> "已是最新 · 再次检查"
                                                else -> "检查更新"
                                            },
                                            fontSize = 13.sp,
                                            color = LinkBlue,
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(onClick = onOpenAppReleasePage),
                                ) {
                                    Text(
                                        text = "前往 GitHub Releases",
                                        fontSize = 13.sp,
                                        color = TextWhite,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }

                    item(key = "sub-app-update-prefs") {
                        SettingsGroupHeader("自动检查与通知")
                        Spacer(Modifier.height(6.dp))
                        SettingsCard {
                            SettingSwitchRow(
                                title = "自动检查新版本",
                                subtitle = "应用启动、切回前台及后台存活期间定期检测 GitHub 最新发布包",
                                checked = appUpdatePrefs.autoCheckEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateAppUpdatePrefs { it.copy(autoCheckEnabled = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "发现新版本时发送系统通知",
                                subtitle = "检测到新版本安装包时在通知栏推送更新提醒，点击可直达更新弹窗",
                                checked = notificationPrefs.notifyAppUpdate,
                                enabled = notificationPrefs.enabled,
                                onCheckedChange = { checked ->
                                    onUpdateNotificationPrefs { it.copy(notifyAppUpdate = checked) }
                                },
                            )
                            if (appUpdatePrefs.ignoredVersion.isNotBlank()) {
                                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = BorderLight.copy(alpha = 0.6f))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "已忽略版本 v${appUpdatePrefs.ignoredVersion}",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = TextWhite,
                                        )
                                        Text(
                                            text = "自动检查将跳过该版本，清除后可重新接收提醒",
                                            fontSize = 12.sp,
                                            color = TextGray,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ChipBg,
                                        border = BorderStroke(1.dp, BorderLight),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(onClick = onClearIgnoredAppUpdate),
                                    ) {
                                        Text(
                                            text = "恢复提醒",
                                            fontSize = 12.5.sp,
                                            color = LinkBlue,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ==================== 二级页：系统与存储 ====================
                SettingsPage.SYSTEM -> {
                    item(key = "sub-sys-downloads") {
                        SettingsGroupHeader("下载与存储")
                        Spacer(Modifier.height(6.dp))
                        SettingsCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = LinkBlue,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "产物下载目录",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = TextWhite,
                                    )
                                    Text(
                                        downloadPrefs.directoryLabel,
                                        fontSize = 12.sp,
                                        color = TextGray,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 12.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LinkBlue,
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onPickDownloadDirectory),
                                ) {
                                    Text(
                                        if (downloadPrefs.hasCustomDirectory) "更换目录" else "选择下载目录",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpenDownloadDirectory),
                                ) {
                                    Text(
                                        "打开目录",
                                        fontSize = 13.sp,
                                        color = TextWhite,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                                if (downloadPrefs.hasCustomDirectory) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = ChipBg,
                                        border = BorderStroke(1.dp, BorderLight),
                                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onResetDownloadDirectory),
                                    ) {
                                        Text(
                                            "恢复默认",
                                            fontSize = 13.sp,
                                            color = TextGray,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "选择自定义目录后，所有产物（含打包 ZIP）都会直接下载到该目录；未选择时使用系统下载目录。",
                                fontSize = 11.5.sp,
                                color = TextGray,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(top = 10.dp),
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "通知栏显示下载进度",
                                subtitle = "下载时长文件时在通知栏展示实时进度与速度字节数",
                                checked = downloadPrefs.notifyProgress,
                                onCheckedChange = { checked ->
                                    onUpdateDownloadPrefs { it.copy(notifyProgress = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "下载完成通知",
                                subtitle = "下载结束后发送通知，点击通知或「打开」按钮可直接打开文件",
                                checked = downloadPrefs.notifyCompleted,
                                onCheckedChange = { checked ->
                                    onUpdateDownloadPrefs { it.copy(notifyCompleted = checked) }
                                },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "图片默认保存到相册",
                                subtitle = "未设置自定义目录时，图片类产物保存至相册 Pictures/DSH",
                                checked = downloadPrefs.galleryForImages,
                                enabled = !downloadPrefs.hasCustomDirectory,
                                onCheckedChange = { checked ->
                                    onUpdateDownloadPrefs { it.copy(galleryForImages = checked) }
                                },
                            )
                        }
                    }

                    item(key = "sub-sys") {
                        SettingsCard {
                            SettingSegmentRow(
                                title = "启动时进入页面",
                                subtitle = "每次打开软件自动连接主机后默认显示的对话页",
                                options = listOf("new" to "新建会话页", "resume" to "上次退出页"),
                                selectedId = if (dsh.startupSessionMode == "resume") "resume" else "new",
                                enabled = true,
                                onSelect = onUpdateStartupSessionMode,
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSegmentRow(
                                title = "语言",
                                subtitle = "界面与服务端文案显示语言",
                                options = listOf("zh" to "简体中文", "en" to "英文"),
                                selectedId = if (uiPrefs.language.startsWith("en", true)) "en" else "zh",
                                enabled = true,
                                onSelect = { onMutateSetting("locale", listOf("preference"), JsonPrimitive(it), false) },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "在使用官方模型 API 时上传对话日志",
                                subtitle = "帮助改进 DeepSeek 模型与产品",
                                checked = uiPrefs.uploadSessionLog,
                                onCheckedChange = { onMutateSetting("session-log-deepseek", listOf("enabled"), JsonPrimitive(it), false) },
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "本地对话缓存",
                                subtitle = if (dsh.cacheUsageText.isNotBlank()) "已占用 ${dsh.cacheUsageText}，断网或重启后快速恢复卡片与历史" else "快速恢复会话历史与未处理卡片",
                                checked = dsh.cacheEnabled,
                                onCheckedChange = onToggleCache,
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "本机 DSH 省电模式",
                                subtitle = "默认关闭（退出或划掉 App 保持本机 DSH 后台运行）；开启后退出或划掉后台 App 时自动停止本机 DSH",
                                checked = localDshPowerSave,
                                onCheckedChange = onToggleLocalDshPowerSave,
                            )
                            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                            SettingSwitchRow(
                                title = "局域网分片直连（实验）",
                                subtitle = "绕开单 TCP 40KB 断流；桥接为明文 HTTP 且会转发会话 Cookie，仅限完全可信内网",
                                checked = lanBridgeEnabled,
                                onCheckedChange = onToggleLanBridge,
                            )
                            if (onQuayBaseUrlChange != null) {
                                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = BorderLight.copy(alpha = 0.6f))
                                Text("中继服务地址（QuayRemote）", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = TextWhite)
                                Text(
                                    "自托管 dsh-remote 时填写服务根地址；留空恢复默认官方地址。修改后重新登录账号生效。",
                                    fontSize = 11.5.sp, color = TextGray,
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = quayBaseUrlInput,
                                    onValueChange = { quayBaseUrlInput = it },
                                    label = { Text("https://quaybot.cc.cd") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                                        onQuayBaseUrlChange(quayBaseUrlInput)
                                    },
                                ) {
                                    Text(
                                        "保存中继地址",
                                        fontSize = 13.sp,
                                        color = LinkBlue,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 10.dp),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ChipBg,
                                    border = BorderStroke(1.dp, BorderLight),
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onResetKnownHosts),
                                ) {
                                    Text(
                                        if (knownHostsCount > 0) "重置 SSH 主机密钥（$knownHostsCount）" else "重置 SSH 主机密钥",
                                        fontSize = 13.sp,
                                        color = TextWhite,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 10.dp),
                            ) {
                                if (dsh.cacheUsageText.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = ChipBg,
                                        border = BorderStroke(1.dp, BorderLight),
                                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClearCache),
                                    ) {
                                        Text("清空本地缓存", fontSize = 13.sp, color = TextWhite, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                                    }
                                }
                                if (onOpenKeyManager != null) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = ChipBg,
                                        border = BorderStroke(1.dp, BorderLight),
                                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpenKeyManager),
                                    ) {
                                        Text("SSH 密钥管理", fontSize = 13.sp, color = TextWhite, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 分组卡片与列表行组件 ====================

@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.Medium,
        color = TextGray,
        modifier = Modifier.padding(start = 6.dp, top = 2.dp),
    )
}

@Composable
private fun SettingsGroupCard(
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 60.dp, end = 16.dp),
        color = BorderLight.copy(alpha = 0.55f),
    )
}

@Composable
private fun IconBadge(icon: ImageVector, bg: Color, tint: Color) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(34.dp).clip(CircleShape).background(bg),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    trailingText: String = "",
    highlightTrailing: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
    ) {
        IconBadge(icon, iconBg, iconTint)
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 15.5.sp, color = TextWhite, modifier = Modifier.weight(1f))
        if (trailingText.isNotBlank()) {
            if (highlightTrailing) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(LinkBlue),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = trailingText,
                fontSize = 13.5.sp,
                fontWeight = if (highlightTrailing) FontWeight.SemiBold else FontWeight.Normal,
                color = if (highlightTrailing) LinkBlue else TextGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextGray, modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun SettingOptionList(
    title: String,
    subtitle: String,
    options: List<Triple<String, String, String>>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.5.sp, color = TextGray)
        options.forEach { (id, label, desc) ->
            val sel = id == selectedId
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (sel) LinkBlue.copy(alpha = 0.12f) else ChipBg,
                border = BorderStroke(1.dp, if (sel) LinkBlue else BorderLight),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onSelect(id) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 14.5.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium, color = if (sel) LinkBlue else TextWhite)
                        if (desc.isNotBlank()) Text(desc, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
                    }
                    if (sel) Icon(Icons.Filled.Check, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private fun derivedCredRef(provider: String): String =
    provider.uppercase().replace(Regex("[^A-Z0-9]+"), "_") + "_API_KEY"

private fun buildAddedProviders(dsh: DshSettingsUiState): List<AddedProviderCardModel> {
    val settings = dsh.settings
    val dir = dsh.providerDirectory
    val out = mutableListOf<AddedProviderCardModel>()
    val seenProviders = HashSet<String>()

    for (entry in dir) {
        if (entry.provider == "deepseek-account") continue
        val nsObj = settings?.find(entry.settingsNs)
        val userProfile = resolveJsonObject(nsObj?.user, entry.settingsPath)
        val valProfile = resolveJsonObject(nsObj?.value, entry.settingsPath)
        val isOfficialDeepSeek = entry.provider == "deepseek-official"
        if (!entry.active && userProfile == null && valProfile == null && !isOfficialDeepSeek) continue

        seenProviders += entry.provider
        val apiKeyEnv = (valProfile?.get("apiKeyEnv") as? JsonPrimitive)?.content
            ?: derivedCredRef(entry.provider)
        val credConfigured = dsh.credentials[apiKeyEnv]?.configured == true ||
            (entry.provider == "deepseek-official" && dsh.credentials["DEEPSEEK_API_KEY"]?.configured == true) ||
            entry.active
        val baseUrl = (valProfile?.get("baseURL") as? JsonPrimitive)?.content.orEmpty()
        val display = when (entry.provider) {
            "deepseek-official" -> "DeepSeek"
            else -> ((valProfile?.get("displayName") as? JsonPrimitive)?.content ?: entry.displayName)
                .ifBlank { entry.provider }
        }
        out += AddedProviderCardModel(
            provider = entry.provider,
            displayName = display,
            settingsNs = entry.settingsNs,
            settingsPath = entry.settingsPath,
            keyConfigured = credConfigured,
            credRef = if (entry.provider == "deepseek-official" && apiKeyEnv.isBlank()) "DEEPSEEK_API_KEY" else apiKeyEnv,
            baseUrl = baseUrl,
            defaultBaseUrl = entry.defaultBaseUrl,
            removable = userProfile != null,
        )
    }

    // 补充 settings 中已存在但 providerDirectory 尚未刷新到的 pi-ai 自定义路由
    val piAiNs = settings?.find("llm-pi-ai")
    val piAiProviders = piAiNs?.value?.get("providers") as? JsonObject
    val piAiUserProviders = piAiNs?.user?.get("providers") as? JsonObject
    piAiProviders?.entries?.forEach { (pid, el) ->
        if (pid in seenProviders) return@forEach
        val obj = el as? JsonObject ?: return@forEach
        seenProviders += pid
        val apiKeyEnv = (obj["apiKeyEnv"] as? JsonPrimitive)?.content ?: derivedCredRef(pid)
        val baseUrl = (obj["baseURL"] as? JsonPrimitive)?.content.orEmpty()
        val display = (obj["displayName"] as? JsonPrimitive)?.content?.ifBlank { null }
            ?: (obj["name"] as? JsonPrimitive)?.content?.ifBlank { null }
            ?: pid
        out += AddedProviderCardModel(
            provider = pid,
            displayName = display,
            settingsNs = "llm-pi-ai",
            settingsPath = listOf("providers", pid),
            keyConfigured = dsh.credentials[apiKeyEnv]?.configured == true,
            credRef = apiKeyEnv,
            baseUrl = baseUrl,
            defaultBaseUrl = "",
            removable = piAiUserProviders?.containsKey(pid) == true,
        )
    }

    if (out.isEmpty() && (dsh.connected || dsh.modelCatalog.isNotEmpty() || dsh.credentials["DEEPSEEK_API_KEY"] != null)) {
        val dsCred = dsh.credentials["DEEPSEEK_API_KEY"]
        out += AddedProviderCardModel(
            provider = "deepseek-official",
            displayName = "DeepSeek",
            settingsNs = "llm-deepseek",
            settingsPath = emptyList(),
            keyConfigured = dsCred?.configured == true || dsh.modelCatalog.isNotEmpty(),
            credRef = "DEEPSEEK_API_KEY",
            baseUrl = (settings?.find("llm-deepseek")?.value?.get("baseURL") as? JsonPrimitive)?.content.orEmpty(),
            defaultBaseUrl = "https://api.deepseek.com/anthropic",
            removable = false,
        )
    }
    return out
}

@Composable
private fun AgentPresetCard(
    preset: LiveSession.AgentPresetItem,
    isDefault: Boolean,
    canSwitch: Boolean,
    onSetDefault: () -> Unit,
    onViewGuide: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, if (isDefault) LinkBlue.copy(alpha = 0.55f) else BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(localizedPresetTitle(preset.id, preset.name), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                if (isDefault) {
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(6.dp), color = ChipBg, border = BorderStroke(1.dp, BorderLight)) {
                        Text("新任务默认", fontSize = 11.sp, color = TextGray, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                } else if (preset.builtIn) {
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(6.dp), color = ChipBg) {
                        Text("内置", fontSize = 11.sp, color = TextGray, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                if (!isDefault && canSwitch) {
                    TextButton(onClick = onSetDefault, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("设为默认", fontSize = 12.5.sp, color = LinkBlue, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(localizedPresetDescription(preset.id, preset.description), fontSize = 13.sp, lineHeight = 19.sp, color = TextGray)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("模式说明", fontSize = 12.5.sp, color = LinkBlue, modifier = Modifier.clickable(onClick = onViewGuide))
                Text("如何使用", fontSize = 12.5.sp, color = TextGray, modifier = Modifier.clickable(onClick = onViewGuide))
            }
        }
    }
}

private fun localizedPresetTitle(id: String, rawName: String): String = when (id) {
    "standard" -> "标准模式"
    "ptc" -> "PTC 模式"
    "minimal" -> "极简模式"
    "cordis" -> "创造模式"
    else -> rawName.ifBlank { id }
}

private fun localizedPresetDescription(id: String, rawDesc: String): String = when (id) {
    "standard" -> "处理代码、文件和资料，适合大多数任务。智能体会按需使用检索、编辑和终端等工具。"
    "ptc" -> "包含标准模式的所有能力，更适合批量调用工具，并对结果进行筛选、整理、去重、统计或汇总的任务。"
    "minimal" -> "智能体使用终端和图片读取工具，并支持上下文压缩，适合测试和对比其基础表现。"
    "cordis" -> "用对话定制功能：让智能体编写插件，添加新功能或界面；也能组合工具和提示词，创建自己的模式。"
    else -> sanitizeChineseHint(rawDesc).ifBlank { "自定义工作模式预设" }
}

private fun localizedPresetUsageHint(id: String): String = when (id) {
    "standard" -> "适用场景：日常代码开发、文档整理、问题排查与网页检索。设为默认后，新创建的会话将以标准模式启动。"
    "ptc" -> "适用场景：需要连续执行多步代码分析、批量处理多个文件或聚合多条查询结果时选择 PTC 模式效率更高。"
    "minimal" -> "适用场景：测试基础对话与命令执行能力，不加载额外扩展工具以减少上下文占用。"
    "cordis" -> "适用场景：需要让智能体为你长期扩展新能力、创建自动化流程或编写个性化插件时切换到创造模式。"
    else -> "设为默认后，新创建的会话将自动使用此模式配置的工具集与系统规则。"
}

private fun localizedPluginDescription(moduleName: String, serverDesc: String): String {
    val clean = sanitizeChineseHint(serverDesc)
    if (clean.isNotBlank()) return clean
    val bare = moduleName.substringAfterLast('/').removePrefix("dsh-")
    return when (bare) {
        "persona" -> "为当前智能体提供组合中定义的角色与行为说明。"
        "agent-instructions" -> "自动读取工作区指令说明文件，为助手提供项目规范。"
        "time-context" -> "在每步推理时同步当前时间、时区与距离上一条消息的间隔。"
        "tool-bash", "bash-local", "bash-sandbox" -> "让智能体执行终端命令，并按配置管理后台任务与权限申请。"
        "tool-fs", "tool-fs-search" -> "支持读取、搜索工作区文件目录与匹配内容。"
        "tool-str-replace-editor" -> "精准修改与写入文件内容，并返回清晰的改动对比。"
        "tool-ask-user" -> "在需要用户决定或补充信息时弹出交互问答卡片。"
        else -> ""
    }
}

private fun findMatchingNamespaceForPlugin(
    moduleName: String,
    candidates: List<DshSettingsSnapshot.Namespace>,
): DshSettingsSnapshot.Namespace? {
    val bare = moduleName.substringAfterLast('/').removePrefix("dsh-")
    return candidates.firstOrNull { it.ns == bare || it.ns == moduleName }
}

private fun sanitizeChineseHint(raw: String): String {
    if (raw.isBlank()) return ""
    val hasChinese = raw.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
    if (!hasChinese) return ""
    return raw.replace("`", "").trim()
}

@Composable
private fun SchemaNamespaceFields(
    ns: DshSettingsSnapshot.Namespace,
    writable: Boolean,
    onMutate: (ns: String, path: List<String>, value: JsonElement?, unset: Boolean) -> Unit,
    onEditText: (SchemaField, String) -> Unit,
) {
    val root = ns.rootSchema
    val fields = root?.children?.values?.filter { !it.isSecret }?.toList().orEmpty()
    if (fields.isEmpty()) {
        val visibleKeys = ns.value.entries.filter { (_, v) -> v is JsonPrimitive }.take(6)
        if (visibleKeys.isEmpty()) {
            Text("当前组件无需手动调整参数", fontSize = 12.5.sp, color = TextGray)
            return
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            visibleKeys.forEach { (k, v) ->
                val p = v as? JsonPrimitive
                val boolVal = p?.booleanOrNull
                val label = DshSettingsSnapshot.localizedFieldLabel(k)
                if (boolVal != null) {
                    SettingSwitchRow(
                        title = label,
                        subtitle = "",
                        checked = boolVal,
                        enabled = writable,
                        onCheckedChange = { checked -> onMutate(ns.ns, listOf(k), JsonPrimitive(checked), false) },
                    )
                } else {
                    InfoKVRow(label, DshSettingsSnapshot.localizedOptionLabel(p?.content.orEmpty()))
                }
            }
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        fields.forEach { field ->
            val valEl = ns.value[field.key]
            val curStr = (valEl as? JsonPrimitive)?.content.orEmpty()
            val label = DshSettingsSnapshot.localizedFieldLabel(field.key)
            val desc = sanitizeChineseHint(field.description)
            when {
                field.type == "boolean" -> {
                    val checked = (valEl as? JsonPrimitive)?.booleanOrNull
                        ?: (field.defaultValue as? JsonPrimitive)?.booleanOrNull
                        ?: false
                    SettingSwitchRow(
                        title = label,
                        subtitle = desc,
                        checked = checked,
                        enabled = writable,
                        onCheckedChange = { v -> onMutate(ns.ns, field.path, JsonPrimitive(v), false) },
                    )
                }
                field.enumOptions.isNotEmpty() -> {
                    SettingChipPickerRow(
                        title = label,
                        subtitle = desc,
                        options = field.enumOptions.map { it to DshSettingsSnapshot.localizedOptionLabel(it) },
                        selectedId = curStr,
                        enabled = writable,
                        onSelect = { opt -> onMutate(ns.ns, field.path, JsonPrimitive(opt), false) },
                    )
                }
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
                            val shown = DshSettingsSnapshot.localizedOptionLabel(
                                curStr.ifBlank { DshSettingsSnapshot.scalar(field.defaultValue).orEmpty() },
                            ).ifBlank { "未配置" }
                            Text(shown, fontSize = 12.5.sp, color = TextGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (writable && field.type in setOf("string", "number", "integer")) {
                            IconButton(onClick = { onEditText(field, curStr) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Filled.Edit, contentDescription = "修改", tint = LinkBlue, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceTile(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) LinkBlue.copy(alpha = 0.14f) else ChipBg,
        border = BorderStroke(1.dp, if (selected) LinkBlue else BorderLight),
        modifier = modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp)) {
            Icon(icon, contentDescription = label, tint = if (selected) LinkBlue else TextWhite, modifier = Modifier.size(18.dp))
            Spacer(Modifier.height(5.dp))
            Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) LinkBlue else TextWhite)
        }
    }
}

@Composable
private fun ThinkingSliderRow(
    title: String,
    subtitle: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    valueLabel: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = valueLabel(value),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = LinkBlue,
            )
        }
        Slider(
            value = value,
            valueRange = valueRange,
            steps = steps,
            onValueChange = onChange,
            colors = SliderDefaults.colors(
                thumbColor = LinkBlue,
                activeTrackColor = LinkBlue,
                inactiveTrackColor = BorderLight,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FontStepperRow(
    title: String,
    subtitle: String,
    value: Int,
    min: Int,
    max: Int,
    unit: String,
    onChange: (Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(8.dp))
        Surface(shape = RoundedCornerShape(10.dp), color = ChipBg, border = BorderStroke(1.dp, BorderLight)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                IconButton(onClick = { if (value > min) onChange(value - 1) }, enabled = value > min, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Filled.Remove, contentDescription = "减小", tint = if (value > min) TextWhite else TextGray, modifier = Modifier.size(15.dp))
                }
                Text("$value $unit", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite, modifier = Modifier.padding(horizontal = 6.dp))
                IconButton(onClick = { if (value < max) onChange(value + 1) }, enabled = value < max, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = "增大", tint = if (value < max) TextWhite else TextGray, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = LinkBlue,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = BorderLight,
            ),
        )
    }
}

@Composable
internal fun SettingsCard(
    title: String? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (!title.isNullOrBlank()) {
                Text(title, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
private fun SettingSegmentRow(
    title: String,
    subtitle: String,
    options: List<Pair<String, String>>,
    selectedId: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    // 未启用时整行变暗并拒绝点击；具体原因由该设置项的说明文字承担。
    Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f)) {
        Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            options.forEach { (id, label) ->
                val selected = selectedId == id
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) LinkBlue.copy(alpha = 0.14f) else ChipBg,
                    border = BorderStroke(1.dp, if (selected) LinkBlue else BorderLight),
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled) { onSelect(id) },
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp)) {
                        Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) LinkBlue else TextWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingChipPickerRow(
    title: String,
    subtitle: String,
    options: List<Pair<String, String>>,
    selectedId: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = TextWhite)
        if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = TextGray, lineHeight = 17.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            options.forEach { (id, label) ->
                val selected = selectedId == id
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) LinkBlue.copy(alpha = 0.14f) else ChipBg,
                    border = BorderStroke(1.dp, if (selected) LinkBlue else BorderLight),
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled) { onSelect(id) },
                ) {
                    Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) LinkBlue else TextWhite, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                }
            }
        }
    }
}

@Composable
private fun InfoKVRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, fontSize = 13.sp, color = TextGray, modifier = Modifier.width(96.dp))
        Text(value, fontSize = 13.sp, color = TextWhite, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun EmptySectionHint(text: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, fontSize = 13.5.sp, color = TextGray, modifier = Modifier.padding(16.dp))
    }
}

@Composable
private fun FieldEditDialog(
    title: String,
    description: String,
    initialValue: String,
    numeric: Boolean,
    isSecret: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(title, initialValue) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceWhite,
        titleContentColor = TextWhite,
        textContentColor = TextWhite,
        title = { Text("修改 $title", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                if (description.isNotBlank()) {
                    Text(description, fontSize = 12.5.sp, color = TextGray)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (!numeric || it.isEmpty() || it.matches(Regex("^-?\\d*(\\.\\d*)?$"))) text = it },
                    singleLine = true,
                    visualTransformation = if (isSecret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(text) }, colors = ButtonDefaults.buttonColors(containerColor = LinkBlue)) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = TextGray) }
        },
    )
}

private object AvatarImageCache {
    private val cache = LruCache<String, ImageBitmap>(16)
    private val http = okhttp3.OkHttpClient()

    suspend fun load(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val req = okhttp3.Request.Builder().url(url).build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val bytes = resp.body?.bytes() ?: return@use null
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@use null
                    bmp.asImageBitmap().also { cache.put(url, it) }
                }
            }.getOrNull()
        }
    }
}

@Composable
internal fun AccountAvatar(
    avatarUrl: String?,
    displayName: String,
    signedIn: Boolean,
    size: androidx.compose.ui.unit.Dp,
    fallbackBg: Color,
    fallbackTint: Color,
) {
    val cleanUrl = avatarUrl?.trim().takeIf { !it.isNullOrBlank() && (it.startsWith("http://") || it.startsWith("https://")) }
    var bitmap by remember(cleanUrl) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(cleanUrl) {
        bitmap = if (cleanUrl != null) AvatarImageCache.load(cleanUrl) else null
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(fallbackBg),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = displayName.ifBlank { "DeepSeek 账号头像" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape),
            )
        } else if (signedIn && displayName.isNotBlank()) {
            Text(
                text = displayName.first().uppercase(),
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Bold,
                color = fallbackTint,
            )
        } else {
            Icon(
                imageVector = Icons.Filled.Person,
                contentDescription = null,
                tint = fallbackTint,
                modifier = Modifier.size(size * 0.55f),
            )
        }
    }
}

private data class PluginDetailTarget(
    val id: String,
    val title: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val experimental: Boolean,
    val removable: Boolean,
    val installed: Boolean,
    val source: String,
    val errorDiagnostic: String,
    val moduleNames: List<String>,
    val updatable: Boolean = false,
)

@Composable
private fun PluginDetailSubpage(
    target: PluginDetailTarget,
    connected: Boolean,
    busy: Boolean,
    embedded: Boolean,
    matchingNs: DshSettingsSnapshot.Namespace?,
    writable: Boolean,
    onMutateSetting: (String, List<String>, JsonElement?, Boolean) -> Unit,
    onEditText: (DshSettingsSnapshot.Namespace, SchemaField, String) -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRequestUninstall: () -> Unit,
    onRequestUpdate: () -> Unit = {},
    onLoadDetail: suspend (bundleName: String, fromNpm: Boolean) -> Result<LiveSession.PluginBundleDetail>,
    onBack: () -> Unit,
) {
    var loading by remember(target.id) { mutableStateOf(true) }
    var detail by remember(target.id) { mutableStateOf<LiveSession.PluginBundleDetail?>(null) }
    var loadError by remember(target.id) { mutableStateOf<String?>(null) }
    var reloadKey by remember(target.id) { mutableIntStateOf(0) }

    LaunchedEffect(target.id, connected, reloadKey) {
        if (!connected) {
            loading = false
            loadError = "连接网关后可读取完整插件介绍"
            return@LaunchedEffect
        }
        loading = true
        loadError = null
        onLoadDetail(target.id, !target.installed)
            .onSuccess {
                detail = it
                loading = false
            }
            .onFailure { err ->
                loadError = err.message ?: "读取插件介绍失败"
                loading = false
            }
    }

    val iconBg = if (target.experimental) Color(0xFFEAF2FF) else Color(0xFFF3ECFF)
    val iconTint = if (target.experimental) LinkBlue else Color(0xFF7C3AED)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgBlack)
            .then(if (embedded) Modifier else Modifier.statusBarsPadding()),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = TextWhite,
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = target.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (target.enabled) LinkBlue.copy(alpha = 0.14f) else ChipBg,
            ) {
                Text(
                    text = if (target.enabled) "已启用" else "未启用",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (target.enabled) LinkBlue else TextGray,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = if (embedded) 96.dp else 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceWhite,
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(
                            icon = if (target.experimental) Icons.Filled.Extension else Icons.Filled.Widgets,
                            bg = iconBg,
                            tint = iconTint,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = target.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (target.experimental) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = LinkBlue.copy(alpha = 0.14f),
                                    ) {
                                        Text(
                                            text = "实验性",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = LinkBlue,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                } else if (target.version.isNotBlank()) {
                                    Surface(shape = RoundedCornerShape(6.dp), color = ChipBg) {
                                        Text(
                                            text = "v${target.version}",
                                            fontSize = 10.5.sp,
                                            color = TextGray,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            if (target.id.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = target.id,
                                    fontSize = 11.5.sp,
                                    color = TextGray,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = target.enabled,
                            enabled = connected && !busy,
                            onCheckedChange = onToggleEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = LinkBlue,
                            ),
                        )
                    }
                    if (target.description.isNotBlank()) {
                        Text(
                            text = target.description,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = TextGray,
                        )
                    }
                    if (target.errorDiagnostic.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFDC2626).copy(alpha = 0.1f),
                        ) {
                            Text(
                                text = target.errorDiagnostic,
                                fontSize = 12.sp,
                                color = Color(0xFFDC2626),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    if (target.removable || target.updatable) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (target.updatable) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = LinkBlue.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(enabled = connected && !busy, onClick = onRequestUpdate),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Refresh,
                                            contentDescription = null,
                                            tint = LinkBlue,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text("更新插件", fontSize = 12.5.sp, color = LinkBlue, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                            if (target.removable) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFDC2626).copy(alpha = 0.1f),
                                border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.3f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = connected && !busy, onClick = onRequestUninstall),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.DeleteOutline,
                                        contentDescription = null,
                                        tint = Color(0xFFDC2626),
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text("删除插件", fontSize = 12.5.sp, color = Color(0xFFDC2626), fontWeight = FontWeight.Medium)
                                }
                            }
                            }
                        }
                    }
                }
            }

            if (matchingNs != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SurfaceWhite,
                    border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("插件配置", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                        SchemaNamespaceFields(
                            ns = matchingNs,
                            writable = writable,
                            onMutate = onMutateSetting,
                            onEditText = { f, cur -> onEditText(matchingNs, f, cur) },
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceWhite,
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.85f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Description, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("插件介绍", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite, modifier = Modifier.weight(1f))
                        if (!loading && detail?.path?.isNotBlank() == true) {
                            Text(
                                text = detail?.path.orEmpty(),
                                fontSize = 11.sp,
                                color = TextGray,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    HorizontalDivider(color = BorderLight.copy(alpha = 0.55f))
                    when {
                        loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(vertical = 8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = LinkBlue)
                                Text("正在加载插件介绍…", fontSize = 13.sp, color = TextGray)
                            }
                        }
                        loadError != null -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(loadError.orEmpty(), fontSize = 12.5.sp, color = TextGray)
                                if (target.description.isNotBlank()) {
                                    Text(target.description, fontSize = 13.5.sp, lineHeight = 20.sp, color = TextWhite)
                                }
                                TextButton(onClick = { reloadKey += 1 }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                    Text("重新加载", color = LinkBlue, fontSize = 12.5.sp)
                                }
                            }
                        }
                        detail?.found == true && detail?.markdown?.isNotBlank() == true -> {
                            MarkdownBody(
                                md = detail!!.markdown,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        else -> {
                            Text(
                                text = target.description.ifBlank { "该插件暂未提供额外说明文档。" },
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                color = TextGray,
                            )
                        }
                    }
                }
            }
        }
    }
}
