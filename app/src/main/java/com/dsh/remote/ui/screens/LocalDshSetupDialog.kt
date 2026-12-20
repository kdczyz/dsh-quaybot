package com.dsh.remote.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.device.DevicePermissionManager
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.localdsh.LocalDshDeployManager
import com.dsh.remote.localdsh.LocalDshDetectionResult
import com.dsh.remote.localdsh.LocalDshEnvironment
import com.dsh.remote.localdsh.LocalDshInstallProgress
import com.dsh.remote.localdsh.LocalDshInstallStep
import com.dsh.remote.localdsh.LocalDshInstaller
import com.dsh.remote.localdsh.LocalDshMeta
import com.dsh.remote.localdsh.LocalDshPaths
import com.dsh.remote.localdsh.LocalDshRuntime
import com.dsh.remote.ui.GatewayViewModel
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.ChipBg
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LocalDshUiPhase {
    DETECTING,
    EXTERNAL_FOUND,
    INSTALLING,
    STARTING_AND_BINDING,
    UNSUPPORTED,
    ERROR,
}

/**
 * 「本机 DSH」一键检测 / 下载部署 / 自托管绑定弹窗。
 *
 * 交互流程：
 * 1. 打开后自动检查手机是否已安装 DSH（App 私有目录或本机 127.0.0.1 已有实例）；
 * 2. 若已安装/已运行 → 自动启动（如需）并自托管绑定连接，无需人工配置；
 * 3. 若发现本机 127.0.0.1 已有外部 DSH 实例 → 引导一键绑定该实例，也可切换为 App 内置独立部署；
 * 4. 若尚未安装 → 自动开始一键下载部署（Ubuntu Base RootFS + Node.js 24 + `@deepseek-ai/dsh`），
 *    展示分阶段进度与可折叠实时日志，部署完毕后自动启动并绑定连接。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalDshSetupDialog(
    vm: GatewayViewModel,
    onDismiss: () -> Unit,
    onBound: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var phase by remember { mutableStateOf(LocalDshUiPhase.DETECTING) }
    var statusTitle by remember { mutableStateOf("正在检查手机本机 DSH 环境…") }
    var statusDetail by remember { mutableStateOf("检测已部署的本机环境与 127.0.0.1 运行中实例") }
    var progress by remember { mutableStateOf<LocalDshInstallProgress?>(null) }
    var errorMessage by remember { mutableStateOf("") }
    var showLogs by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }
    var externalDetected by remember { mutableStateOf<LocalDshDetectionResult.ExternalRunning?>(null) }
    var externalTokenInput by remember { mutableStateOf("") }
    var unsupportedReason by remember { mutableStateOf("") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val deployState by LocalDshDeployManager.state.collectAsState()
    var observedDeployGeneration by remember { mutableStateOf<Long?>(null) }

    fun pushLog(line: String) {
        if (logs.size >= 150) logs.removeAt(0)
        logs.add(line)
    }

    fun startManagedBind(port: Int, dshVersion: String = "") {
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                phase = LocalDshUiPhase.STARTING_AND_BINDING
                statusTitle = "正在启动本机 DSH 并绑定连接…"
                statusDetail = if (dshVersion.isNotBlank()) {
                    "已检测到本机 DSH v$dshVersion，正在自托管拉起并建立本地回环连接"
                } else {
                    "正在拉起本机自托管 DSH 网关并建立连接"
                }
                val ep = LocalDshRuntime.ensureRunning(
                    context = context,
                    preferredPort = port,
                    onDetail = { msg -> statusDetail = msg },
                )
                pushLog("本机 DSH 已就绪：${ep.baseUrl}")
                vm.addOrConnectLocalDsh(
                    name = "本机 DSH",
                    port = ep.port,
                    mode = "managed",
                )
                onBound()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                phase = LocalDshUiPhase.ERROR
                statusTitle = "本机 DSH 启动失败"
                errorMessage = e.message ?: e.javaClass.simpleName
                logs.clear()
                LocalDshRuntime.getRecentLogs().forEach { pushLog(it) }
                if (logs.isEmpty()) pushLog("ERROR: $errorMessage")
                showLogs = true
            }
        }
    }

    fun startInstallAndBind() {
        val current = LocalDshDeployManager.state.value
        if (current.isActive) {
            observedDeployGeneration = current.generation
            phase = LocalDshUiPhase.INSTALLING
            statusTitle = "正在手机本机部署 DSH…"
            statusDetail = current.detail.ifBlank { "正在后台下载并部署本机 DSH…" }
            progress = current.progress
            return
        }
        errorMessage = ""
        logs.clear()
        phase = LocalDshUiPhase.INSTALLING
        statusTitle = "正在手机本机部署 DSH…"
        statusDetail = "正在启动后台部署服务…"
        progress = LocalDshInstallProgress(
            step = LocalDshInstallStep.CHECKING,
            detail = "正在启动后台部署服务…",
            fraction = 0f,
        )
        val started = LocalDshDeployManager.start(context)
        if (!started) {
            val st = LocalDshDeployManager.state.value
            if (st.isActive) {
                observedDeployGeneration = st.generation
                statusDetail = st.detail
                progress = st.progress
            } else if (st.phase == LocalDshDeployManager.Phase.FAILED) {
                phase = LocalDshUiPhase.ERROR
                statusTitle = "一键部署未完成"
                errorMessage = st.error ?: "无法启动后台部署服务"
                pushLog("ERROR: $errorMessage")
                showLogs = true
            }
        }
    }

    fun runDetection() {
        activeJob?.cancel()
        activeJob = scope.launch {
            val activeDeploy = LocalDshDeployManager.state.value
            if (activeDeploy.isActive) {
                observedDeployGeneration = activeDeploy.generation
                phase = LocalDshUiPhase.INSTALLING
                statusTitle = "正在手机本机部署 DSH…"
                statusDetail = activeDeploy.detail.ifBlank { "正在后台下载并部署本机 DSH…" }
                progress = activeDeploy.progress
                return@launch
            }
            phase = LocalDshUiPhase.DETECTING
            statusTitle = "正在检查手机本机 DSH 环境…"
            statusDetail = "检测已安装的本机 DSH 与 127.0.0.1 运行中实例"
            errorMessage = ""
            when (val res = LocalDshEnvironment.detect(context)) {
                is LocalDshDetectionResult.ManagedRunning -> {
                    pushLog("检测到本机 DSH 已在运行：127.0.0.1:${res.port} (v${res.dshVersion})")
                    vm.addOrConnectLocalDsh(
                        name = "本机 DSH",
                        port = res.port,
                        mode = "managed",
                    )
                    onBound()
                }
                is LocalDshDetectionResult.ManagedInstalled -> {
                    pushLog("检测到手机已安装本机 DSH：v${res.dshVersion}（Node ${res.nodeVersion}）")
                    startManagedBind(res.preferredPort, res.dshVersion)
                }
                is LocalDshDetectionResult.ExternalRunning -> {
                    externalDetected = res
                    if (!res.needsToken) {
                        pushLog("检测到本机已有免密 DSH 服务：${res.url}，直接绑定连接")
                        vm.addOrConnectLocalDsh(
                            name = "本机 DSH",
                            port = res.port,
                            mode = "external",
                            externalUrl = res.url,
                        )
                        onBound()
                    } else {
                        phase = LocalDshUiPhase.EXTERNAL_FOUND
                        statusTitle = "检测到本机已有 DSH 实例"
                        statusDetail = "发现 ${res.url} 正在运行，可直接粘贴启动 Token 绑定，或改在 App 内独立部署自托管"
                    }
                }
                is LocalDshDetectionResult.NotInstalled -> {
                    if (!res.abiSupported) {
                        phase = LocalDshUiPhase.UNSUPPORTED
                        unsupportedReason = "当前设备架构（${res.abi.ifBlank { "未知" }}）暂不支持本机 DSH，需要 64 位 Android 设备（arm64-v8a 或 x86_64）。"
                    } else if (!res.prootAssetsReady) {
                        phase = LocalDshUiPhase.UNSUPPORTED
                        unsupportedReason = "当前安装包未包含内置 PRoot 运行库，请使用完整版 APK 重新安装。"
                    } else {
                        pushLog("未检测到本机 DSH（架构 ${res.abi}，可用空间 ${res.freeStorageMb}MB），自动开始一键下载部署")
                        startInstallAndBind()
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) { runDetection() }

    LaunchedEffect(deployState) {
        val st = deployState
        if (st.isActive) {
            observedDeployGeneration = st.generation
        }
        if (observedDeployGeneration != st.generation) return@LaunchedEffect
        when (st.phase) {
            LocalDshDeployManager.Phase.INSTALLING -> {
                phase = LocalDshUiPhase.INSTALLING
                statusTitle = "正在手机本机部署 DSH…"
                statusDetail = st.detail.ifBlank { "正在后台下载并部署本机 DSH…" }
                progress = st.progress
                errorMessage = ""
                logs.clear()
                logs.addAll(st.logs)
            }
            LocalDshDeployManager.Phase.STARTING -> {
                phase = LocalDshUiPhase.STARTING_AND_BINDING
                statusTitle = "正在启动本机 DSH 并绑定连接…"
                statusDetail = st.detail
                progress = st.progress
                logs.clear()
                logs.addAll(st.logs)
            }
            LocalDshDeployManager.Phase.SUCCESS -> {
                progress = st.progress
                statusDetail = st.detail
                logs.clear()
                logs.addAll(st.logs)
                onBound()
            }
            LocalDshDeployManager.Phase.FAILED -> {
                phase = LocalDshUiPhase.ERROR
                statusTitle = "一键部署未完成"
                errorMessage = st.error ?: "部署失败"
                progress = st.progress
                logs.clear()
                logs.addAll(st.logs)
                if (logs.isEmpty() && errorMessage.isNotBlank()) logs.add("ERROR: $errorMessage")
                showLogs = true
            }
            LocalDshDeployManager.Phase.CANCELLED -> {
                phase = LocalDshUiPhase.DETECTING
                statusDetail = "已取消部署"
            }
            LocalDshDeployManager.Phase.IDLE -> Unit
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            onDismiss()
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
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            // 顶部标题栏
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(LinkBlue.copy(alpha = 0.14f)),
                ) {
                    Icon(
                        Icons.Filled.PhoneAndroid,
                        contentDescription = null,
                        tint = LinkBlue,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("本机 DSH", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                    Spacer(Modifier.height(2.dp))
                    Text("手机端免 Root 自托管 · 自动检测并绑定连接", fontSize = 12.sp, color = TextGray)
                }
                Surface(
                    shape = CircleShape,
                    color = ChipBg,
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable {
                            onDismiss()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = TextGray, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            when (phase) {
                LocalDshUiPhase.DETECTING, LocalDshUiPhase.STARTING_AND_BINDING -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ChipBg,
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(14.dp),
                        ) {
                            CircularProgressIndicator(
                                color = LinkBlue,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(statusTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                                Spacer(Modifier.height(3.dp))
                                Text(statusDetail, fontSize = 12.sp, lineHeight = 17.sp, color = TextGray)
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = {
                            activeJob?.cancel()
                            if (LocalDshDeployManager.state.value.isActive) {
                                LocalDshDeployManager.cancel(context)
                            }
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text("取消", color = TextGray, fontSize = 13.5.sp)
                    }
                }

                LocalDshUiPhase.EXTERNAL_FOUND -> {
                    val ext = externalDetected
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = LinkBlue.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(statusTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(4.dp))
                            Text(statusDetail, fontSize = 12.sp, lineHeight = 17.sp, color = TextGray)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = externalTokenInput,
                        onValueChange = { externalTokenInput = it },
                        label = { Text("启动 Token 或完整启动链接（可选）") },
                        placeholder = { Text("粘贴 ?token=... 或纯 token") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextWhite, unfocusedTextColor = TextWhite,
                            focusedContainerColor = ChipBg, unfocusedContainerColor = ChipBg,
                            focusedBorderColor = LinkBlue, unfocusedBorderColor = BorderLight,
                            focusedLabelColor = LinkBlue, unfocusedLabelColor = TextGray,
                            cursorColor = LinkBlue,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        enabled = ext != null,
                        onClick = {
                            if (ext != null) {
                                vm.addOrConnectLocalDsh(
                                    name = "本机 DSH",
                                    port = ext.port,
                                    mode = "external",
                                    externalUrl = ext.url,
                                    externalToken = externalTokenInput.trim(),
                                )
                                onBound()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                    ) {
                        Text("绑定已有实例（${ext?.url.orEmpty()}）", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { startInstallAndBind() },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text("改为在 App 内一键独立部署本机 DSH", color = TextWhite, fontSize = 13.sp)
                    }
                }

                LocalDshUiPhase.INSTALLING -> {
                    val curStep = progress?.step ?: LocalDshInstallStep.CHECKING
                    val curFrac = progress?.fraction

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ChipBg,
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(statusTitle, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(4.dp))
                            Text(statusDetail, fontSize = 12.sp, lineHeight = 17.sp, color = TextGray)
                            Spacer(Modifier.height(10.dp))
                            if (curFrac != null) {
                                LinearProgressIndicator(
                                    progress = { curFrac },
                                    color = LinkBlue,
                                    trackColor = BorderLight,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = LinkBlue,
                                    trackColor = BorderLight,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            InstallStepChecklist(currentStepIndex = curStep.index)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    DeployLogTogglePanel(
                        expanded = showLogs,
                        logs = logs,
                        onToggle = { showLogs = !showLogs },
                        onCopy = {
                            clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                            android.widget.Toast.makeText(context, "已复制部署日志", android.widget.Toast.LENGTH_SHORT).show()
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            LocalDshDeployManager.cancel(context)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text("取消部署（下次可断点续装）", color = TextGray, fontSize = 13.sp)
                    }
                }

                LocalDshUiPhase.UNSUPPORTED -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFDC2626).copy(alpha = 0.09f),
                        border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(unsupportedReason, fontSize = 12.5.sp, lineHeight = 18.sp, color = TextWhite)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) { Text("知道了", color = TextGray, fontSize = 13.5.sp) }
                }

                LocalDshUiPhase.ERROR -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFDC2626).copy(alpha = 0.09f),
                        border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                            Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(statusTitle, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                                Spacer(Modifier.height(4.dp))
                                Text(errorMessage, fontSize = 12.sp, lineHeight = 17.sp, color = TextGray)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    DeployLogTogglePanel(
                        expanded = showLogs,
                        logs = logs,
                        onToggle = { showLogs = !showLogs },
                        onCopy = {
                            clipboard.setText(AnnotatedString(logs.joinToString("\n")))
                            android.widget.Toast.makeText(context, "已复制部署日志", android.widget.Toast.LENGTH_SHORT).show()
                        },
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                LocalDshInstaller.resetDshPackageOnly(context)
                                logs.clear()
                                pushLog("已清理残缺的 @deepseek-ai/dsh，开始快速原地修复重装（保留已下载的 Ubuntu 与 Node.js）…")
                                startInstallAndBind()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text("修复重装 DSH 核心包（不重下 Ubuntu/Node）", color = LinkBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderLight),
                            modifier = Modifier.weight(0.9f).height(46.dp),
                        ) { Text("关闭", color = TextGray, fontSize = 13.5.sp) }
                        Button(
                            onClick = { runDetection() },
                            colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1.4f).height(46.dp),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("重试部署并连接", color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallStepChecklist(currentStepIndex: Int) {
    val items = listOf(
        0 to "检查架构与 PRoot 运行时",
        1 to "下载并配置 Linux 运行环境 (~30 MB)",
        2 to "下载并安装 Node.js 24 LTS (~58 MB)",
        3 to "安装 @deepseek-ai/dsh 核心包",
        4 to "下载并安装 dsh-quay-bot 插件（npm 最新版）",
        5 to "自检、启动服务并绑定连接",
    )
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        for ((idx, label) in items) {
            val done = idx < currentStepIndex
            val active = idx == currentStepIndex
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    done -> Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(16.dp),
                    )
                    active -> CircularProgressIndicator(
                        color = LinkBlue,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(15.dp),
                    )
                    else -> Box(
                        Modifier
                            .size(15.dp)
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(BorderLight),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        done -> Color(0xFF10B981)
                        active -> TextWhite
                        else -> TextGray
                    },
                )
            }
        }
    }
}

@Composable
private fun DeployLogTogglePanel(
    expanded: Boolean,
    logs: List<String>,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = ChipBg.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
            ) {
                Text(
                    text = if (logs.isEmpty()) "实时日志" else "实时日志（${logs.size} 行）",
                    fontSize = 12.sp,
                    color = TextGray,
                    modifier = Modifier.weight(1f),
                )
                if (logs.isNotEmpty()) {
                    Icon(
                        Icons.Filled.ContentCopy,
                        contentDescription = "复制日志",
                        tint = LinkBlue,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onCopy),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = TextGray,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                val logScroll = rememberScrollState()
                LaunchedEffect(logs.size) {
                    logScroll.scrollTo(logScroll.maxValue)
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 180.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F172A))
                        .verticalScroll(logScroll)
                        .padding(8.dp),
                ) {
                    Text(
                        text = if (logs.isEmpty()) "等待输出…" else logs.joinToString("\n"),
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFCBD5E1),
                    )
                }
            }
        }
    }
}

/**
 * 编辑 / 管理「本机 DSH」弹窗：支持改名、查看本机状态/日志、重启/停止、重新部署或清理环境。
 */
@Composable
fun EditLocalDshDialog(
    vm: GatewayViewModel,
    entry: GatewayEntry,
    onOpenSetup: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val runtimeState by LocalDshRuntime.state.collectAsState()

    var name by remember { mutableStateOf(entry.name) }
    var portText by remember { mutableStateOf(if (entry.localDshPort > 0) entry.localDshPort.toString() else "") }
    var externalToken by remember { mutableStateOf(entry.launchToken) }
    var showLogs by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf(false) }
    var showMirrorConfig by remember { mutableStateOf(false) }
    var mirrorInput by remember { mutableStateOf(vm.localDshBundleMirror) }
    var diskUsageMb by remember { mutableStateOf<String?>(null) }
    var installedVersion by remember { mutableStateOf("") }
    var installSource by remember { mutableStateOf("") }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateCheckError by remember { mutableStateOf("") }
    val editScope = rememberCoroutineScope()

    val isExternal = entry.localDshMode == "external"

    LaunchedEffect(vm.localDshUpdating) {
        withContext(Dispatchers.IO) {
            val paths = LocalDshPaths.from(context)
            installedVersion = LocalDshEnvironment.readInstalledDshVersion(paths)
            installSource = LocalDshMeta.read(paths.metaFile)?.installSource.orEmpty()
            val bytes = paths.estimateDiskUsageBytes()
            diskUsageMb = if (bytes > 0) LocalDshInstaller.formatMb(bytes) else "0 MB"
        }
    }

    val inputColors = themedInputColors()
    val fieldShape = RoundedCornerShape(14.dp)

    StyledDeviceDialogCard(
        title = "管理本机 DSH",
        subtitle = if (isExternal) "已绑定手机本机外部实例（${entry.url}）" else "手机本机自托管 PRoot + Node.js DSH 环境",
        onDismiss = onDismiss,
    ) {
        // 状态卡片
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val stateText = when (val st = runtimeState) {
                    is LocalDshRuntime.RuntimeState.Running -> "运行中 · 127.0.0.1:${st.port}"
                    is LocalDshRuntime.RuntimeState.Starting -> st.detail
                    is LocalDshRuntime.RuntimeState.Error -> "运行异常"
                    LocalDshRuntime.RuntimeState.Stopped -> if (isExternal) "外部实例模式" else "未运行（连接时自动拉起）"
                }
                val stateColor = when (runtimeState) {
                    is LocalDshRuntime.RuntimeState.Running -> Color(0xFF10B981)
                    is LocalDshRuntime.RuntimeState.Starting -> LinkBlue
                    is LocalDshRuntime.RuntimeState.Error -> Color(0xFFDC2626)
                    LocalDshRuntime.RuntimeState.Stopped -> TextGray
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(stateColor))
                    Spacer(Modifier.width(6.dp))
                    Text(stateText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = stateColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!isExternal) {
                    Text(
                        text = buildString {
                            append("版本：")
                            append(installedVersion.ifBlank { "未安装" })
                            if (installSource == "bundle") append("（预构建整包）")
                            else if (installSource == "npm") append("（官方源）")
                            diskUsageMb?.let { append(" · 占用：$it") }
                        },
                        fontSize = 11.5.sp,
                        color = TextGray,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("设备名称") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = portText,
            onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
            label = { Text("首选端口（留空自动分配，默认 3080）") },
            singleLine = true,
            shape = fieldShape,
            colors = inputColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )

        if (isExternal) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = externalToken,
                onValueChange = { externalToken = it },
                label = { Text("启动 Token（外部实例用）") },
                singleLine = true,
                shape = fieldShape,
                colors = inputColors,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("省电模式（退出 App 自动停止）", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextWhite)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "默认关闭，退出或划掉 App 保持后台运行；开启后划掉或退出 App 时自动停服",
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = TextGray,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = vm.localDshPowerSave,
                        onCheckedChange = { vm.updateLocalDshPowerSave(it) },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "退出后仍被系统清理？点此开启忽略电池优化与厂商自启动 / 后台锁定",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = LinkBlue,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { DevicePermissionManager.openAutoStartSettings(context) }
                    .padding(horizontal = 2.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(10.dp))
            // 无损增量更新卡片（不触碰会话/配置/工作区，失败自动回滚）
            val checkInfo = vm.localDshUpdateCheck
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg,
                border = BorderStroke(1.dp, if (checkInfo?.hasUpdate == true) LinkBlue.copy(alpha = 0.5f) else BorderLight),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("本机 DSH 无损增量更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = when {
                                    vm.localDshUpdating -> vm.localDshUpdateProgressText.ifBlank { "正在更新…" }
                                    checkingUpdate -> "正在检查上游最新版…"
                                    updateCheckError.isNotBlank() -> updateCheckError
                                    checkInfo?.hasUpdate == true -> buildString {
                                        append("发现新版 v${checkInfo.latestVersion}")
                                        if (checkInfo.downloadSizeBytes > 0) {
                                            append("（增量 ${LocalDshInstaller.formatMb(checkInfo.downloadSizeBytes)}）")
                                        }
                                        append(" · 保留全部数据，失败自动回滚")
                                    }
                                    checkInfo != null -> "已是最新版本（v${checkInfo.currentVersion.ifBlank { installedVersion }}）"
                                    else -> "仅更新引擎层，保留全部会话、模型配置与工作区，失败自动回滚"
                                },
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = if (updateCheckError.isNotBlank()) Color(0xFFDC2626) else TextGray,
                            )
                        }
                    }
                    if (vm.localDshUpdating) {
                        val frac = vm.localDshUpdateFraction
                        if (frac != null) {
                            LinearProgressIndicator(
                                progress = { frac },
                                color = LinkBlue,
                                trackColor = BorderLight,
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                            )
                        } else {
                            LinearProgressIndicator(
                                color = LinkBlue,
                                trackColor = BorderLight,
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                            )
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                enabled = !checkingUpdate,
                                onClick = {
                                    checkingUpdate = true
                                    updateCheckError = ""
                                    vm.checkLocalDshUpdate { res ->
                                        checkingUpdate = false
                                        res.onFailure { err ->
                                            updateCheckError = err.message ?: "检查更新失败"
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BorderLight),
                                modifier = Modifier.weight(1f).height(38.dp),
                            ) {
                                Text(if (checkingUpdate) "检查中…" else "检查更新", color = TextWhite, fontSize = 12.sp)
                            }
                            if (checkInfo?.hasUpdate == true) {
                                Button(
                                    onClick = { vm.performLocalDshUpdate() },
                                    colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1.2f).height(38.dp),
                                ) {
                                    Text("立即更新到 v${checkInfo.latestVersion}", color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // 可选自定义整包加速镜像源
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ChipBg.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, BorderLight.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { showMirrorConfig = !showMirrorConfig },
                    ) {
                        Text("高级：预构建整包加速源（默认大陆镜像）", fontSize = 12.sp, color = TextGray, modifier = Modifier.weight(1f))
                        Icon(
                            if (showMirrorConfig) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (showMirrorConfig) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = mirrorInput,
                            onValueChange = { mirrorInput = it },
                            label = { Text("自定义加速镜像基址（可选）") },
                            placeholder = { Text("留空自动走大陆多镜像源，失败回退方案 A") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = inputColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                vm.updateLocalDshBundleMirror(mirrorInput)
                                android.widget.Toast.makeText(context, "已保存加速源配置", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, LinkBlue.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().height(36.dp),
                        ) { Text("保存加速源", color = LinkBlue, fontSize = 12.sp) }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        vm.updateLive(entry.copy(name = name.trim().ifBlank { "本机 DSH" }, localDshPort = portText.toIntOrNull() ?: 0))
                        vm.restartGateway()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("重启", color = TextWhite, fontSize = 12.5.sp)
                }
                OutlinedButton(
                    onClick = { vm.stopLocalDsh() },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderLight),
                    modifier = Modifier.weight(1f).height(40.dp),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("停止", color = TextWhite, fontSize = 12.5.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            val runtimeLogs = remember(showLogs, runtimeState) { LocalDshRuntime.getRecentLogs() }
            DeployLogTogglePanel(
                expanded = showLogs,
                logs = runtimeLogs,
                onToggle = { showLogs = !showLogs },
                onCopy = {
                    clipboard.setText(AnnotatedString(runtimeLogs.joinToString("\n")))
                    android.widget.Toast.makeText(context, "已复制运行日志", android.widget.Toast.LENGTH_SHORT).show()
                },
            )
            Spacer(Modifier.height(8.dp))
            if (!confirmUninstall) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onOpenSetup,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) { Text("检查 / 修复部署", color = LinkBlue, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { confirmUninstall = true },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.4f)),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("清理本机环境", color = Color(0xFFDC2626), fontSize = 12.sp)
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFDC2626).copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text("确认清理手机本机 DSH 运行环境与工作区文件？", fontSize = 12.sp, color = TextWhite)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { confirmUninstall = false },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BorderLight),
                                modifier = Modifier.weight(1f).height(36.dp),
                            ) { Text("取消", color = TextGray, fontSize = 12.sp) }
                            Button(
                                onClick = {
                                    vm.uninstallLocalDsh { onDismiss() }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f).height(36.dp),
                            ) { Text("确认清理", color = Color.White, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { vm.delete(entry.id); onDismiss() }) {
                Text("删除", color = Color(0xFFDC2626), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDismiss, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, BorderLight)) {
                Text("取消", color = TextGray)
            }
            Button(
                onClick = {
                    val p = portText.toIntOrNull() ?: 0
                    val updated = entry.copy(
                        name = name.trim().ifBlank { "本机 DSH" },
                        localDshPort = p,
                        launchToken = if (isExternal) externalToken.trim() else entry.launchToken,
                        url = if (isExternal && p > 0) "http://127.0.0.1:$p" else entry.url,
                    )
                    vm.updateLive(updated)
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = LinkBlue),
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("保存并重连", color = Color.White)
            }
        }
    }
}
