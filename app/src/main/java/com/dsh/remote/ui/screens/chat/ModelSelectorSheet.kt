package com.dsh.remote.ui.screens.chat

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.gateway.BotModeModelSync
import com.dsh.remote.gateway.LiveSession

private val SheetBg: Color get() = SurfaceWhite
private val CardBg: Color get() = SurfaceWhite
private val CardBorder: Color get() = BorderLight
private val InkPrimary: Color get() = TextWhite
private val InkSecondary: Color get() = TextGray
private val AccentBlue: Color get() = LinkBlue
private val TrackBg: Color get() = ChipBg

private enum class ModelSheetPane { MAIN, ALL_MODELS, PERMISSIONS, DELIVERY }

internal data class GroupedModels(
    val favourites: List<LiveSession.ModelOption>,
    val othersByProvider: Map<String, List<LiveSession.ModelOption>>,
) {
    val isEmpty: Boolean get() = favourites.isEmpty() && othersByProvider.isEmpty()
}

/**
 * 过滤、去重并把已收藏模型置顶拆分：
 * - [GroupedModels.favourites]：匹配当前搜索词且已收藏的模型，始终排在列表最前；
 * - [GroupedModels.othersByProvider]：其余匹配模型，保持按提供方分组。
 */
internal fun partitionAndGroupModels(
    catalog: List<LiveSession.ModelOption>,
    query: String,
    favouriteIds: Set<String>,
): GroupedModels {
    val q = query.trim()
    val unique = catalog.distinctBy { "${it.provider}/${it.modelId}" }
    val filtered = if (q.isEmpty()) {
        unique
    } else {
        unique.filter {
            it.modelName.contains(q, ignoreCase = true) ||
                it.modelId.contains(q, ignoreCase = true) ||
                it.providerName.contains(q, ignoreCase = true) ||
                it.provider.contains(q, ignoreCase = true)
        }
    }
    val (favs, others) = filtered.partition { "${it.provider}/${it.modelId}" in favouriteIds }
    return GroupedModels(
        favourites = favs,
        othersByProvider = others.groupBy { it.providerName },
    )
}

/** 本地持久化收藏模型集合（与 DSH 共用 `dsh-remote` SharedPreferences，按端独立 key）。 */
@Composable
internal fun rememberPersistedFavouriteModels(prefsKey: String): MutableState<Set<String>> {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences("dsh-remote", Context.MODE_PRIVATE)
    }
    return remember(prefs, prefsKey) {
        mutableStateOf(prefs.getStringSet(prefsKey, emptySet())?.toSet().orEmpty())
    }
}

internal fun togglePersistedFavouriteModel(
    context: Context,
    prefsKey: String,
    state: MutableState<Set<String>>,
    provider: String,
    modelId: String,
) {
    val key = "$provider/$modelId"
    val next = if (key in state.value) state.value - key else state.value + key
    state.value = next
    context.applicationContext
        .getSharedPreferences("dsh-remote", Context.MODE_PRIVATE)
        .edit()
        .putStringSet(prefsKey, next)
        .apply()
}

/**
 * 模型与推理配置底部弹窗（参考图四布局，浅色高对比适配聊天页，全量对接 DSH 服务端）：
 * - 当前模型 & 所有模型：`session/modelCatalog` + `session/selectModel` + `values.modelSelection`
 * - 思考深度：模型声明的 `reasoning.efforts` 分段选择器与快捷开关（直连 `session/selectModel`）
 * - 投递方式：对接 DSH `settings/mutate` (`ui-conversation.busyEnter`: `queue` / `steer`) 与 `session/prompt.mode`
 * - 权限预设：对接 DSH `permissionPresets/catalog` + `/permission <preset>` 命令与 `values.permissions`
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSelectorSheet(
    modelCatalog: List<LiveSession.ModelOption>?,
    currentModel: LiveSession.ModelSelection?,
    defaultModel: LiveSession.ModelSelection?,
    favouriteIds: Set<String>,
    promptMode: String,
    permission: String?,
    permissionCatalog: List<LiveSession.PermissionOption>,
    permissionLabel: String,
    onSelectModel: (provider: String, model: String, effort: String?) -> Unit,
    onSelectEffort: ((provider: String, model: String, effort: String) -> Unit)? = null,
    onToggleFavourite: (provider: String, model: String) -> Unit,
    onSetPromptMode: (String) -> Unit,
    onSetPermission: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onDismiss: () -> Unit,
    isBotMode: Boolean = false,
    isFollowingDefault: Boolean = false,
    onSelectFollowDefault: (() -> Unit)? = null,
    botApprovalPolicy: String? = null,
    onSetBotApprovalPolicy: ((String) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pane by remember { mutableStateOf(ModelSheetPane.MAIN) }
    var searchQuery by remember { mutableStateOf("") }

    val catalog = modelCatalog.orEmpty()
    val currentOption = remember(catalog, currentModel) {
        currentModel?.let { cur ->
            catalog.firstOrNull { it.provider == cur.provider && it.modelId == cur.model }
        }
    }
    val effectivePermissionLabel = if (isBotMode) {
        BotModeModelSync.approvalPolicyLabel(botApprovalPolicy)
    } else {
        permissionLabel
    }
    val effortSelect: (String, String, String) -> Unit = onSelectEffort
        ?: { provider, model, effort -> onSelectModel(provider, model, effort) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SheetBg,
        contentColor = InkPrimary,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        when (pane) {
            ModelSheetPane.MAIN -> ModelMainPane(
                catalog = catalog,
                loading = modelCatalog == null,
                currentModel = currentModel,
                currentOption = currentOption,
                defaultModel = defaultModel,
                favouriteIds = favouriteIds,
                promptMode = promptMode,
                permissionLabel = effectivePermissionLabel,
                isBotMode = isBotMode,
                isFollowingDefault = isFollowingDefault,
                onSelectFollowDefault = onSelectFollowDefault,
                onOpenAllModels = { pane = ModelSheetPane.ALL_MODELS },
                onSelectModel = onSelectModel,
                onSelectEffort = effortSelect,
                onOpenDeliveryPane = { pane = ModelSheetPane.DELIVERY },
                onOpenPermissionPane = { pane = ModelSheetPane.PERMISSIONS },
                onRefreshCatalog = onRefreshCatalog,
                onToggleFavourite = onToggleFavourite,
            )
            ModelSheetPane.ALL_MODELS -> AllModelsPane(
                catalog = catalog,
                loading = modelCatalog == null,
                currentModel = currentModel,
                isBotMode = isBotMode,
                isFollowingDefault = isFollowingDefault,
                favouriteIds = favouriteIds,
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
                onBack = { pane = ModelSheetPane.MAIN },
                onRefresh = onRefreshCatalog,
                onSelectModel = { p, m, e ->
                    onSelectModel(p, m, e)
                    pane = ModelSheetPane.MAIN
                },
                onToggleFavourite = onToggleFavourite,
            )
            ModelSheetPane.PERMISSIONS -> if (isBotMode && onSetBotApprovalPolicy != null) {
                BotApprovalPolicyPane(
                    currentPolicy = BotModeModelSync.normalizeApprovalPolicy(botApprovalPolicy),
                    onSelectPolicy = { policy ->
                        onSetBotApprovalPolicy(policy)
                        pane = ModelSheetPane.MAIN
                    },
                    onBack = { pane = ModelSheetPane.MAIN },
                )
            } else {
                ServerPermissionsPane(
                    currentPermission = permission,
                    options = permissionCatalog,
                    onSelectPermission = { preset ->
                        onSetPermission(preset)
                        pane = ModelSheetPane.MAIN
                    },
                    onBack = { pane = ModelSheetPane.MAIN },
                    onRefresh = onRefreshCatalog,
                )
            }
            ModelSheetPane.DELIVERY -> ServerDeliveryPane(
                currentMode = promptMode,
                onSelectMode = { mode ->
                    onSetPromptMode(mode)
                    pane = ModelSheetPane.MAIN
                },
                onBack = { pane = ModelSheetPane.MAIN },
            )
        }
    }
}

@Composable
private fun ModelMainPane(
    catalog: List<LiveSession.ModelOption>,
    loading: Boolean,
    currentModel: LiveSession.ModelSelection?,
    currentOption: LiveSession.ModelOption?,
    defaultModel: LiveSession.ModelSelection?,
    favouriteIds: Set<String>,
    promptMode: String,
    permissionLabel: String,
    isBotMode: Boolean,
    isFollowingDefault: Boolean,
    onSelectFollowDefault: (() -> Unit)?,
    onOpenAllModels: () -> Unit,
    onSelectModel: (String, String, String?) -> Unit,
    onSelectEffort: (String, String, String) -> Unit,
    onOpenDeliveryPane: () -> Unit,
    onOpenPermissionPane: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onToggleFavourite: (String, String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(if (isBotMode) "BOT 模型" else "模型", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = InkPrimary)
        }
        Spacer(Modifier.height(14.dp))

        // 1. 当前模型卡片（点击进入所有模型）
        val title = currentModel?.modelName ?: currentOption?.modelName ?: if (loading) "正在加载模型…" else "选择模型"
        val subtitle = when {
            isBotMode && currentModel != null ->
                (if (isFollowingDefault) "跟随 DSH 默认 · " else "单独指定 · ") + "${currentModel.provider}/${currentModel.model}"
            isBotMode -> if (isFollowingDefault) "跟随 DSH 默认模型" else "点击为当前 BOT 指定模型"
            currentModel != null -> "${currentModel.provider}/${currentModel.model}"
            else -> "点击选择服务端可用模型"
        }
        val activeBrand = currentOption?.modelBrandOrNull() ?: currentModel?.modelBrandOrNull()
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = CardBg,
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenAllModels),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            ) {
                ModelBrandBadge(
                    brand = activeBrand,
                    badgeSize = 36.dp,
                    selected = true,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 12.5.sp,
                        color = InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (currentOption?.quota?.hasData == true) {
                        Spacer(Modifier.height(6.dp))
                        ModelQuotaChips(quota = currentOption.quota)
                    }
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "查看所有模型",
                    tint = InkSecondary,
                )
            }
        }

        // 2. 思考深度（DSH session/modelCatalog 真实 efforts → session/selectModel 提交）
        val efforts = currentOption?.efforts.orEmpty()
        val activeEffortId = currentModel?.reasoningEffort ?: currentOption?.defaultEffort ?: efforts.firstOrNull()?.id
        val activeEffort = efforts.firstOrNull { it.id == activeEffortId }
        Spacer(Modifier.height(16.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
            Text("思考程度", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = InkSecondary)
            Spacer(Modifier.weight(1f))
            if (activeEffort != null) {
                Text(activeEffort.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AccentBlue)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (efforts.isNotEmpty() && currentModel != null) {
            ThinkingEffortPixelSlider(
                efforts = efforts,
                activeEffortId = activeEffortId,
                light = DshTheme.isLight,
                onSelectEffort = { eid ->
                    onSelectEffort(currentModel.provider, currentModel.model, eid)
                },
            )
        } else {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = CardBg,
                border = BorderStroke(1.dp, CardBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (loading) "正在读取模型推理档位…" else "当前模型未声明可调思考档位（由服务端默认控制）",
                    fontSize = 12.5.sp,
                    color = InkSecondary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                )
            }
        }

        // 3. 三列服务端快捷控制卡（思考程度 / 投递方式 / 权限）
        Spacer(Modifier.height(14.dp))
        val activeIdx = efforts.indexOfFirst { it.id == activeEffortId }.coerceAtLeast(0)
        val thinkingSubtitle = when {
            efforts.isEmpty() -> "服务端默认"
            activeEffort != null -> activeEffort.name
            else -> "已启用"
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            QuickTile(
                icon = Icons.Filled.Psychology,
                title = "思考程度",
                subtitle = thinkingSubtitle,
                active = efforts.isNotEmpty() && activeEffortId != "none" && activeEffortId != "off",
                enabled = efforts.size > 1 && currentModel != null,
                onClick = {
                    if (currentModel != null && efforts.size > 1) {
                        val next = efforts[(activeIdx + 1) % efforts.size]
                        onSelectEffort(currentModel.provider, currentModel.model, next.id)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            QuickTile(
                icon = Icons.Filled.SwapHoriz,
                title = "投递方式",
                subtitle = if (promptMode == "steer") "插话发送" else "排队发送",
                active = promptMode == "steer",
                enabled = true,
                onClick = onOpenDeliveryPane,
                modifier = Modifier.weight(1f),
            )
            QuickTile(
                icon = Icons.Filled.Shield,
                title = if (isBotMode) "审批策略" else "权限",
                subtitle = permissionLabel,
                active = true,
                enabled = true,
                onClick = onOpenPermissionPane,
                modifier = Modifier.weight(1f),
            )
        }

        // 4. 常用模型 / 服务器默认
        Spacer(Modifier.height(18.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        ) {
            Text("常用模型", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = InkSecondary)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenAllModels) {
                Text("所有模型", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = AccentBlue)
            }
        }

        val favOptions = catalog
            .distinctBy { "${it.provider}/${it.modelId}" }
            .filter { "${it.provider}/${it.modelId}" in favouriteIds }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            favOptions.forEach { opt ->
                val isSelected = (!isBotMode || !isFollowingDefault) &&
                    currentModel?.provider == opt.provider &&
                    currentModel.model == opt.modelId
                ModelQuickCard(
                    title = opt.modelName,
                    subtitle = "${opt.providerName} · ${opt.modelId}",
                    brand = opt.modelBrandOrNull(),
                    selected = isSelected,
                    isFavourite = true,
                    quota = opt.quota,
                    onToggleFavourite = { onToggleFavourite(opt.provider, opt.modelId) },
                    onClick = { onSelectModel(opt.provider, opt.modelId, opt.defaultEffort) },
                )
            }
            if (isBotMode && onSelectFollowDefault != null) {
                val defSubtitle = defaultModel?.let { "当前默认：${it.modelName} (${it.provider}/${it.model})" }
                    ?: "随 DSH 全局默认模型自动更新"
                ModelQuickCard(
                    title = "跟随 DSH 默认",
                    subtitle = defSubtitle,
                    brand = defaultModel?.modelBrandOrNull(),
                    selected = isFollowingDefault,
                    onClick = onSelectFollowDefault,
                )
            } else {
                defaultModel?.let { def ->
                    val isSelected = currentModel?.provider == def.provider && currentModel.model == def.model
                    val defQuota = catalog.firstOrNull {
                        it.provider == def.provider && it.modelId == def.model
                    }?.quota
                    ModelQuickCard(
                        title = "服务器默认",
                        subtitle = "${def.modelName} (${def.provider}/${def.model})",
                        brand = def.modelBrandOrNull(),
                        selected = isSelected,
                        quota = defQuota,
                        onClick = { onSelectModel(def.provider, def.model, def.reasoningEffort) },
                    )
                }
            }
            if (catalog.isEmpty() && !loading) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, CardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text("未获取到模型列表", fontSize = 13.sp, color = InkSecondary, modifier = Modifier.weight(1f))
                        TextButton(onClick = onRefreshCatalog) {
                            Text("重试", color = AccentBlue)
                        }
                    }
                }
            }
            if (favOptions.isEmpty()) {
                Text(
                    text = "在“所有模型”中为某个模型加星标，即可将其固定在此处。",
                    fontSize = 12.sp,
                    color = InkSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun ServerDeliveryPane(
    currentMode: String,
    onSelectMode: (String) -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = InkPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("投递方式", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                Text("同步写入服务端 ui-conversation.busyEnter 并作用于每次发送", fontSize = 11.5.sp, color = InkSecondary)
            }
        }
        Spacer(Modifier.height(12.dp))
        val modes = listOf(
            Triple("queue", "排队发送 (queue)", "当前回合运行时，新消息排入等待队列，待上一回合完成后再执行"),
            Triple("steer", "插话发送 (steer)", "当前回合运行时，立即作为转向指令注入下一步上下文并打断原计划"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            modes.forEach { (id, title, desc) ->
                val selected = currentMode == id
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, if (selected) AccentBlue.copy(alpha = 0.55f) else CardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectMode(id) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = InkPrimary,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(desc, fontSize = 12.sp, lineHeight = 17.sp, color = InkSecondary)
                        }
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Filled.Check, contentDescription = "已选中", tint = AccentBlue, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun BotApprovalPolicyPane(
    currentPolicy: String,
    onSelectPolicy: (String) -> Unit,
    onBack: () -> Unit,
) {
    val policies = listOf("ask", "always", "never")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = InkPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("BOT 工具审批策略", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                Text("同步持久化至 dsh-bot 当前 BOT 配置", fontSize = 11.5.sp, color = InkSecondary)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            policies.forEach { policy ->
                val selected = currentPolicy == policy
                val isAlways = policy == "always"
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, if (selected) AccentBlue.copy(alpha = 0.55f) else CardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectPolicy(policy) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = BotModeModelSync.approvalPolicyLabel(policy),
                                    fontSize = 15.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isAlways) Color(0xFFD97706) else InkPrimary,
                                )
                                Text(
                                    text = policy,
                                    fontSize = 11.sp,
                                    color = InkSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(TrackBg)
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = BotModeModelSync.approvalPolicyDescription(policy),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = InkSecondary,
                            )
                        }
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Filled.Check, contentDescription = "当前策略", tint = AccentBlue, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun ServerPermissionsPane(
    currentPermission: String?,
    options: List<LiveSession.PermissionOption>,
    onSelectPermission: (String) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val displayOptions = LiveSession.localizePermissionOptions(options)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = InkPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("会话权限预设", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                Text("通过服务端 permissionPresets/catalog 与 /permission 指令同步", fontSize = 11.5.sp, color = InkSecondary)
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新", tint = InkSecondary)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            displayOptions.forEach { opt ->
                val selected = currentPermission == opt.value
                val isDanger = opt.value == "danger-full-access"
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, if (selected) AccentBlue.copy(alpha = 0.55f) else CardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectPermission(opt.value) },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = opt.name.ifBlank { opt.value },
                                    fontSize = 15.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isDanger) Color(0xFFDC2626) else InkPrimary,
                                )
                                Text(
                                    text = opt.value,
                                    fontSize = 11.sp,
                                    color = InkSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(TrackBg)
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                            if (opt.description.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(opt.description, fontSize = 12.sp, lineHeight = 17.sp, color = InkSecondary)
                            }
                        }
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Filled.Check, contentDescription = "当前权限", tint = AccentBlue, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun QuickTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = DshTheme.isLight
    val bg = when {
        !active -> CardBg
        isLight -> Color(0xFFEAF2FF)
        else -> AccentBlue.copy(alpha = 0.16f)
    }
    val borderColor = if (active) AccentBlue.copy(alpha = 0.35f) else CardBorder
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (active) AccentBlue else ChipBg),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (active) Color.White else InkSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled || active) InkPrimary else InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = if (active) AccentBlue else InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ModelQuickCard(
    title: String,
    subtitle: String,
    brand: ModelBrand? = null,
    selected: Boolean,
    isFavourite: Boolean = false,
    quota: LiveSession.ModelQuota? = null,
    onToggleFavourite: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CardBg,
        border = BorderStroke(1.dp, if (selected) AccentBlue.copy(alpha = 0.45f) else CardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                start = 14.dp,
                end = if (onToggleFavourite != null) 6.dp else 14.dp,
                top = 13.dp,
                bottom = 13.dp,
            ),
        ) {
            ModelBrandBadge(
                brand = brand,
                badgeSize = 34.dp,
                selected = selected,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (quota?.hasData == true) {
                    Spacer(Modifier.height(5.dp))
                    ModelQuotaChips(quota = quota)
                }
            }
            if (selected) {
                Icon(Icons.Filled.Check, contentDescription = "已选中", tint = AccentBlue, modifier = Modifier.size(19.dp))
            }
            if (onToggleFavourite != null) {
                IconButton(onClick = onToggleFavourite) {
                    Icon(
                        imageVector = if (isFavourite) Icons.Filled.Star else Icons.Filled.StarOutline,
                        contentDescription = if (isFavourite) "取消收藏" else "收藏模型",
                        tint = if (isFavourite) Color(0xFFF59E0B) else Color(0xFF9CA3AF),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AllModelsPane(
    catalog: List<LiveSession.ModelOption>,
    loading: Boolean,
    currentModel: LiveSession.ModelSelection?,
    isBotMode: Boolean,
    isFollowingDefault: Boolean,
    favouriteIds: Set<String>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String, String, String?) -> Unit,
    onToggleFavourite: (String, String) -> Unit,
) {
    val q = searchQuery.trim()
    val partitioned = remember(catalog, q, favouriteIds) {
        partitionAndGroupModels(catalog, q, favouriteIds)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(q) {
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0)
        }
    }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val paneHeight = (screenHeightDp * 0.72f).dp.coerceIn(320.dp, 580.dp)
    // 阻断模型列表的越界滚动/惯性向上冒泡到 ModalBottomSheet，避免上下滑动列表时误拖整个抽屉或卡顿。
    // 顶部拖动手柄与标题栏仍可正常下拉关闭抽屉。
    val blockSheetNestedScroll = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset = Offset(0f, available.y)

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity,
            ): Velocity = Velocity(0f, available.y)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(paneHeight)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = InkPrimary)
            }
            Text(
                text = "所有模型",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = InkPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新", tint = InkSecondary)
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(CardBg)
                .border(1.dp, CardBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = InkSecondary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                singleLine = true,
                cursorBrush = SolidColor(AccentBlue),
                textStyle = TextStyle(color = InkPrimary, fontSize = 14.5.sp),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (searchQuery.isEmpty()) {
                        Text("搜索模型名或提供方…", color = InkSecondary, fontSize = 14.5.sp)
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.height(10.dp))

        when {
            loading && catalog.isEmpty() -> {
                Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentBlue)
                        Text("正在加载可用模型…", fontSize = 14.sp, color = InkSecondary)
                    }
                }
            }
            partitioned.isEmpty -> {
                Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (catalog.isEmpty()) "暂无可用模型" else "没有匹配的模型",
                            fontSize = 14.5.sp,
                            color = InkSecondary,
                        )
                        if (catalog.isEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = onRefresh) {
                                Text("重新加载", color = AccentBlue)
                            }
                        }
                    }
                }
            }
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .nestedScroll(blockSheetNestedScroll),
                ) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (partitioned.favourites.isNotEmpty()) {
                            item(key = "hdr#__favourites__", contentType = "header") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Star,
                                        contentDescription = null,
                                        tint = Color(0xFFF59E0B),
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = "已收藏",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = InkSecondary,
                                    )
                                }
                            }
                            items(
                                items = partitioned.favourites,
                                key = { "fav#${it.provider}/${it.modelId}" },
                                contentType = { "model" },
                            ) { model ->
                                val selected = (!isBotMode || !isFollowingDefault) &&
                                    currentModel?.provider == model.provider &&
                                    currentModel.model == model.modelId
                                AllModelsRow(
                                    model = model,
                                    selected = selected,
                                    isFav = true,
                                    onSelect = {
                                        onSelectModel(model.provider, model.modelId, model.defaultEffort)
                                    },
                                    onToggleFavourite = { onToggleFavourite(model.provider, model.modelId) },
                                )
                            }
                        }
                        partitioned.othersByProvider.forEach { (providerName, models) ->
                            item(key = "hdr#$providerName", contentType = "header") {
                                Text(
                                    text = providerName,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = InkSecondary,
                                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 4.dp),
                                )
                            }
                            items(
                                items = models,
                                key = { "${it.provider}/${it.modelId}" },
                                contentType = { "model" },
                            ) { model ->
                                val selected = (!isBotMode || !isFollowingDefault) &&
                                    currentModel?.provider == model.provider &&
                                    currentModel.model == model.modelId
                                AllModelsRow(
                                    model = model,
                                    selected = selected,
                                    isFav = false,
                                    onSelect = {
                                        onSelectModel(model.provider, model.modelId, model.defaultEffort)
                                    },
                                    onToggleFavourite = { onToggleFavourite(model.provider, model.modelId) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AllModelsRow(
    model: LiveSession.ModelOption,
    selected: Boolean,
    isFav: Boolean,
    onSelect: () -> Unit,
    onToggleFavourite: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CardBg,
        border = BorderStroke(
            1.dp,
            if (selected) AccentBlue.copy(alpha = 0.5f) else CardBorder,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onSelect),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
        ) {
            ModelBrandBadge(
                brand = model.modelBrandOrNull(),
                badgeSize = 32.dp,
                selected = selected,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = model.modelName,
                    fontSize = 15.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${model.provider}/${model.modelId}",
                    fontSize = 12.sp,
                    color = InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (model.quota?.hasData == true) {
                    Spacer(Modifier.height(5.dp))
                    ModelQuotaChips(quota = model.quota)
                }
            }
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "当前模型",
                    tint = AccentBlue,
                    modifier = Modifier.size(19.dp).padding(end = 2.dp),
                )
            }
            IconButton(onClick = onToggleFavourite) {
                Icon(
                    imageVector = if (isFav) Icons.Filled.Star else Icons.Filled.StarOutline,
                    contentDescription = if (isFav) "取消收藏" else "收藏模型",
                    tint = if (isFav) Color(0xFFF59E0B) else Color(0xFF9CA3AF),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** 五小时 / 每周剩余额度百分比徽标。 */
@Composable
private fun ModelQuotaChips(
    quota: LiveSession.ModelQuota?,
    modifier: Modifier = Modifier,
) {
    if (quota == null || !quota.hasData) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier,
    ) {
        if (quota.fiveHourPercent != null || quota.fiveHourDisabled) {
            QuotaChip(
                label = if (quota.fiveHourDisabled) "5小时 —" else "5小时 ${quota.fiveHourPercent}%",
                percent = if (quota.fiveHourDisabled) null else quota.fiveHourPercent,
            )
        }
        if (quota.weeklyPercent != null || quota.weeklyDisabled) {
            QuotaChip(
                label = if (quota.weeklyDisabled) "每周 —" else "每周 ${quota.weeklyPercent}%",
                percent = if (quota.weeklyDisabled) null else quota.weeklyPercent,
            )
        }
    }
}

@Composable
private fun QuotaChip(label: String, percent: Int?) {
    val light = DshTheme.isLight
    val color = when {
        percent == null -> InkSecondary
        percent >= 30 -> if (light) Color(0xFF16A34A) else Color(0xFF4ADE80)
        percent >= 10 -> if (light) Color(0xFFD97706) else Color(0xFFFBBF24)
        else -> if (light) Color(0xFFDC2626) else Color(0xFFF87171)
    }
    Text(
        text = label,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
