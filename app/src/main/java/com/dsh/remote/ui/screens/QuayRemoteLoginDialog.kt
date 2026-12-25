package com.dsh.remote.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.remote.quayremote.QuayRemoteAccountStore
import com.dsh.remote.quayremote.QuayRemoteClient
import com.dsh.remote.quayremote.QuayRemoteModels
import com.dsh.remote.ui.screens.chat.AgentBrandMark
import com.dsh.remote.ui.screens.chat.BorderLight
import com.dsh.remote.ui.screens.chat.ChipBg
import com.dsh.remote.ui.screens.chat.DshTheme
import com.dsh.remote.ui.screens.chat.LinkBlue
import com.dsh.remote.ui.screens.chat.SurfaceWhite
import com.dsh.remote.ui.screens.chat.TextGray
import com.dsh.remote.ui.screens.chat.TextWhite
import com.dsh.remote.ui.screens.chat.toAgentBrand
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private enum class AuthMode { LOGIN, REGISTER, RESET }

private enum class NoticeTone { INFO, SUCCESS, ERROR }

private const val CODE_COOLDOWN_SECONDS = 60

/**
 * QuayRemote 账号弹窗（全原生 Compose，无 WebView）。
 * 未登录：登录 / 注册 / 找回密码三态 + GitHub 授权登录；
 * 已登录：列出账号设备，点设备换短期票据免密直连。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuayRemoteLoginDialog(
    baseUrl: String = QuayRemoteModels.DEFAULT_BASE_URL,
    vm: com.dsh.remote.ui.GatewayViewModel? = null,
    onSessionChanged: () -> Unit = {},
    onDismiss: () -> Unit,
    onSelectDevice: (QuayRemoteModels.Host, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accountStore = remember { QuayRemoteAccountStore(context) }
    val client = remember(baseUrl) { QuayRemoteClient(baseUrl) }
    val saved = remember { accountStore.load() }

    var mode by remember { mutableStateOf(AuthMode.LOGIN) }
    var email by remember { mutableStateOf(saved.email) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var codeSent by remember { mutableStateOf(false) }
    var codeCooldown by remember { mutableIntStateOf(0) }
    var sendingCode by remember { mutableStateOf(false) }
    var sessionCookie by remember { mutableStateOf(saved.sessionCookie) }
    var loggedIn by remember { mutableStateOf(saved.isLoggedIn) }
    var hosts by remember { mutableStateOf<List<QuayRemoteModels.Host>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var ticketingHost by remember { mutableStateOf("") }
    var deletingHost by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<QuayRemoteModels.Host?>(null) }
    var message by remember { mutableStateOf("") }
    var noticeTone by remember { mutableStateOf(NoticeTone.INFO) }
    var changingPassword by remember { mutableStateOf(false) }

    val isLight = DshTheme.isLight
    val danger = if (isLight) Color(0xFFDC2626) else Color(0xFFFF8A80)
    val trimmedEmail = email.trim()
    val passwordPolicyOk = password.length >= 9 &&
        password.any { it in 'a'..'z' || it in 'A'..'Z' } &&
        password.any { it in '0'..'9' }
    val confirmMismatch = confirmPassword.isNotEmpty() && password != confirmPassword
    val canSubmit = trimmedEmail.isNotBlank() && password.isNotBlank() &&
        (mode == AuthMode.LOGIN || passwordPolicyOk) &&
        (mode == AuthMode.LOGIN || code.length == 6) &&
        (mode != AuthMode.REGISTER || (confirmPassword.isNotEmpty() && password == confirmPassword)) &&
        !busy && !sendingCode
    val canSendCode = trimmedEmail.isNotBlank() && !sendingCode && !busy && codeCooldown == 0

    fun setNotice(text: String, tone: NoticeTone = NoticeTone.INFO) {
        message = text
        noticeTone = tone
    }

    /** 只有明确的账号会话失效才清本地会话并让弹窗直接显示登录表单。 */
    fun clearLocalSessionForRelogin() {
        loggedIn = false
        sessionCookie = ""
        hosts = emptyList()
        ticketingHost = ""
        accountStore.clear()
        setNotice("账号登录已过期，请重新登录", NoticeTone.ERROR)
        vm?.refreshQuayAccountSession()
        onSessionChanged()
    }

    fun switchMode(next: AuthMode) {
        mode = next
        changingPassword = false
        setNotice("")
        codeSent = false
        code = ""
        confirmPassword = ""
        showPassword = false
    }

    /** 只展示当前已启动并在线的 remote 节点（`online && !disabled`）。 */
    fun sortHosts(list: List<QuayRemoteModels.Host>): List<QuayRemoteModels.Host> =
        QuayRemoteModels.filterActiveRemotes(list)

    /**
     * 账号下只有一台设备时免手动选择：直接换短期票据并连接。
     * 多设备或换票失败时保留设备列表由用户手动点选。
     */
    suspend fun autoConnectSingleHost(): Boolean {
        val target = hosts.singleOrNull() ?: return false
        ticketingHost = target.hostId
        setNotice("正在连接 ${target.displayName}…")
        val result = client.fetchTicket(sessionCookie, target.hostId)
        ticketingHost = ""
        if (result.ok) {
            setNotice("")
            onSelectDevice(target, result.ticket)
            return true
        }
        if (QuayRemoteModels.isAccountSessionExpired(result)) {
            clearLocalSessionForRelogin()
            return false
        }
        setNotice(result.error ?: "获取免密票据失败", NoticeTone.ERROR)
        return false
    }

    suspend fun loadHosts(cookie: String): Boolean {
        busy = true
        setNotice("正在读取账号设备…")
        val result = client.fetchHosts(cookie)
        busy = false
        if (result.ok) {
            vm?.applyRemoteAccountHosts(result.hosts, cookie)
            val activeHosts = sortHosts(result.hosts)
            hosts = activeHosts
            setNotice(if (activeHosts.isEmpty()) "暂无已启动的 remote 节点，请先在电脑启动并登录对应 Agent。" else "")
            loggedIn = true
            if (activeHosts.size == 1) autoConnectSingleHost()
            return true
        }
        if (result.error?.contains("会话", ignoreCase = true) == true ||
            result.error?.contains("account_session", ignoreCase = true) == true
        ) {
            loggedIn = false
            sessionCookie = ""
            accountStore.clear()
            vm?.refreshQuayAccountSession()
            onSessionChanged()
        }
        setNotice(result.error ?: "获取设备列表失败", NoticeTone.ERROR)
        return false
    }

    suspend fun deleteHost(target: QuayRemoteModels.Host) {
        deletingHost = target.hostId
        setNotice("")
        val result = client.deleteHost(sessionCookie, target.hostId)
        deletingHost = ""
        if (result.ok) {
            // 新接口返回剩余设备；旧 revoke 回退成功但列表拉取失败时，至少把当前行从本地列表移除。
            val remaining = if (result.hosts.isNotEmpty() || hosts.size <= 1) {
                result.hosts
            } else {
                hosts.filterNot { it.hostId.equals(target.hostId, ignoreCase = true) }
            }
            vm?.applyRemoteAccountHosts(remaining, sessionCookie)
            hosts = sortHosts(remaining)
            setNotice("")
            vm?.refreshRemoteGatewayStatus()
            onSessionChanged()
            return
        }
        if (result.error?.contains("会话", ignoreCase = true) == true ||
            result.error?.contains("account_session", ignoreCase = true) == true
        ) {
            loggedIn = false
            sessionCookie = ""
            hosts = emptyList()
            accountStore.clear()
            vm?.refreshQuayAccountSession()
            onSessionChanged()
        }
        setNotice(result.error ?: "删除设备失败", NoticeTone.ERROR)
    }

    /** 拿到登录会话（Set-Cookie）后统一落盘 + 拉设备。 */
    suspend fun acceptLogin(result: QuayRemoteModels.LoginResult): Boolean {
        if (!result.ok) {
            setNotice(result.error ?: "登录失败", NoticeTone.ERROR)
            return false
        }
        val cookie = result.sessionCookie.ifBlank { sessionCookie }
        accountStore.save(
            QuayRemoteAccountStore.Session(
                baseUrl = QuayRemoteModels.normalizeBaseUrl(baseUrl),
                email = result.email.ifBlank { email.trim() },
                sessionCookie = cookie,
                loggedInAt = System.currentTimeMillis(),
            ),
        )
        vm?.refreshQuayAccountSession()
        onSessionChanged()
        sessionCookie = cookie
        password = ""
        code = ""
        changingPassword = false
        return loadHosts(cookie)
    }

    suspend fun sendCode() {
        if (sendingCode || codeCooldown > 0) return
        val targetEmail = email.trim()
        if (targetEmail.isBlank()) {
            setNotice("请先填写邮箱", NoticeTone.ERROR)
            return
        }
        sendingCode = true
        setNotice("正在发送验证码…")
        val purpose = if (mode == AuthMode.RESET) "reset" else "register"
        val result = client.sendCode(targetEmail, purpose)
        sendingCode = false
        if (result.ok) {
            codeSent = true
            codeCooldown = CODE_COOLDOWN_SECONDS
            setNotice(
                "验证码已发送至 $targetEmail，${CODE_COOLDOWN_SECONDS} 秒后可重新发送",
                NoticeTone.SUCCESS,
            )
        } else {
            setNotice(result.error ?: "发送失败", NoticeTone.ERROR)
        }
    }

    // 发送成功后进入 60 秒冷却，按钮与提示同步倒计时，避免重复请求。
    LaunchedEffect(codeCooldown) {
        if (codeCooldown > 0) {
            delay(1_000)
            codeCooldown -= 1
        }
    }

    LaunchedEffect(saved.isLoggedIn) {
        // 深链带回的 GitHub 票据优先于旧会话自动刷新，避免两路请求互相覆盖登录状态。
        if (saved.isLoggedIn && vm?.pendingGithubTicket.isNullOrBlank()) {
            loadHosts(saved.sessionCookie)
        }
    }

    // ViewModel 判定账号会话确实过期后会清掉本地会话；这里同步收起“已登录”面板，
    // 直接进入登录表单，用户不需要再手动点一次“退出登录”。
    val liveAccountSession = vm?.quayAccountSession
    LaunchedEffect(liveAccountSession?.sessionCookie, liveAccountSession?.isLoggedIn) {
        if (liveAccountSession != null && !liveAccountSession.isLoggedIn && loggedIn) {
            loggedIn = false
            sessionCookie = ""
            hosts = emptyList()
            ticketingHost = ""
            message = ""
            noticeTone = NoticeTone.INFO
            mode = AuthMode.LOGIN
        }
    }

    // GitHub 深链回调：票据由 MainActivity/ViewModel 接住，这里打开弹窗后消费。
    // 不能把 pendingGithubTicket 直接作为 LaunchedEffect key：消费时清空票据会改变 key，
    // 导致正在等待票据兑换结果的协程被取消，界面永远停在“正在完成 GitHub 登录…”。
    LaunchedEffect(Unit) {
        snapshotFlow { vm?.pendingGithubTicket }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { ticket ->
                if (ticket.isBlank()) return@collect
                loggedIn = false
                mode = AuthMode.LOGIN
                busy = true
                setNotice("正在完成 GitHub 登录…")
                val result = client.consumeOAuthTicket(ticket)
                // 结果已拿到后再清掉这一张票据；外层 key 固定为 Unit，不会取消本次处理。
                vm?.clearGithubTicket(ticket)
                if (result.ok && result.sessionCookie.isNotBlank()) {
                    // consume 响应已带 user.hosts：直接落盘并进入设备列表，
                    // 不再额外请求 /api/account/hosts（该请求在某些网络下会挂起导致卡在"正在完成 GitHub 登录"）。
                    val cookie = result.sessionCookie
                    accountStore.save(
                        QuayRemoteAccountStore.Session(
                            baseUrl = QuayRemoteModels.normalizeBaseUrl(baseUrl),
                            email = result.email.ifBlank { email.trim() },
                            sessionCookie = cookie,
                            loggedInAt = System.currentTimeMillis(),
                        ),
                    )
                    vm?.refreshQuayAccountSession()
                    vm?.applyRemoteAccountHosts(result.hosts, cookie)
                    onSessionChanged()
                    sessionCookie = cookie
                    val activeHosts = sortHosts(result.hosts)
                    hosts = activeHosts
                    password = ""
                    code = ""
                    loggedIn = true
                    setNotice(if (activeHosts.isEmpty()) "暂无已启动的 remote 节点，请先在电脑启动并登录对应 Agent。" else "")
                    busy = false
                    if (activeHosts.size == 1) autoConnectSingleHost()
                } else {
                    acceptLogin(result)
                    busy = false
                }
            }
    }

    val scrollState = rememberScrollState()
    LaunchedEffect(loggedIn) {
        if (!loggedIn) scrollState.scrollTo(0)
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceWhite,
        contentColor = TextWhite,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 38.dp, height = 4.dp)
                    .clip(RoundedCornerShape(999.dp)).background(Color(0xFFC9CFD8)),
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .then(if (!loggedIn) Modifier.verticalScroll(scrollState) else Modifier)
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            QuayRemoteSheetHeader(onDismiss = onDismiss)
            Spacer(Modifier.height(16.dp))

            if (!loggedIn) {
                if (changingPassword) {
                    ChangingPasswordCard(email)
                } else {
                    AuthModeTabs(mode = mode, onSelect = { switchMode(it) })
                }
                Spacer(Modifier.height(14.dp))

                QuayOutlinedField(
                    value = email,
                    onValueChange = { email = it },
                    label = "中转账号邮箱",
                    placeholder = "name@example.com",
                    leadingIcon = Icons.Filled.Email,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))

                QuayOutlinedField(
                    value = password,
                    onValueChange = { password = it },
                    label = when (mode) {
                        AuthMode.REGISTER -> "设置密码"
                        AuthMode.RESET -> "新密码"
                        AuthMode.LOGIN -> "中转账号密码"
                    },
                    placeholder = "输入密码",
                    leadingIcon = Icons.Filled.Lock,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (mode == AuthMode.LOGIN) ImeAction.Done else ImeAction.Next,
                    ),
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                tint = TextGray,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                PasswordHelperRow(mode = mode, passwordPolicyOk = passwordPolicyOk)

                if (mode == AuthMode.REGISTER) {
                    Spacer(Modifier.height(10.dp))
                    QuayOutlinedField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = "确认密码",
                        placeholder = "再次输入密码",
                        leadingIcon = Icons.Filled.Lock,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (confirmMismatch) {
                        Spacer(Modifier.height(6.dp))
                        InlineHint(Icons.Filled.ErrorOutline, "两次输入的密码不一致", danger)
                    }
                }

                if (mode != AuthMode.LOGIN) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        QuayOutlinedField(
                            value = code,
                            onValueChange = { code = it.filter { c -> c.isDigit() }.take(6) },
                            label = "邮箱验证码",
                            placeholder = "6 位数字",
                            leadingIcon = Icons.Filled.ConfirmationNumber,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        SendCodeButton(
                            sending = sendingCode,
                            cooldown = codeCooldown,
                            sent = codeSent,
                            enabled = canSendCode,
                            onClick = { scope.launch { sendCode() } },
                        )
                    }
                    if (codeCooldown > 0) {
                        Spacer(Modifier.height(7.dp))
                        InlineHint(
                            Icons.Filled.Timer,
                            "验证码已发送，${codeCooldown} 秒后可重新发送",
                            LinkBlue,
                        )
                    } else if (codeSent) {
                        Spacer(Modifier.height(7.dp))
                        InlineHint(
                            Icons.Filled.MarkEmailRead,
                            "未收到验证码？检查垃圾邮件，或点击重新发送",
                            TextGray,
                        )
                    }
                }

                if (message.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    QuayNoticeBanner(message = message, tone = noticeTone)
                }

                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextGray),
                        modifier = Modifier.weight(0.72f).height(50.dp),
                    ) {
                        Text("取消", color = TextGray, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    Button(
                        enabled = canSubmit,
                        onClick = {
                            scope.launch {
                                busy = true
                                when (mode) {
                                    AuthMode.LOGIN -> {
                                        setNotice("正在登录…")
                                        acceptLogin(client.appLogin(email.trim(), password))
                                    }
                                    AuthMode.REGISTER -> {
                                        setNotice("正在注册…")
                                        acceptLogin(client.register(email.trim(), code, password))
                                    }
                                    AuthMode.RESET -> {
                                        setNotice("正在重置密码…")
                                        acceptLogin(client.resetPassword(email.trim(), code, password))
                                    }
                                }
                                busy = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LinkBlue,
                            contentColor = Color.White,
                            disabledContainerColor = LinkBlue.copy(alpha = 0.28f),
                            disabledContentColor = Color.White.copy(alpha = 0.86f),
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1.28f).height(50.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                when (mode) {
                                    AuthMode.LOGIN -> "登录"
                                    AuthMode.REGISTER -> "注册"
                                    AuthMode.RESET -> if (changingPassword) "确认修改" else "重置密码"
                                },
                                color = Color.White,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                OrDivider()
                Spacer(Modifier.height(12.dp))

                OutlinedButton(
                    onClick = {
                        val intent = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(client.githubAuthUrl()),
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }
                            .onFailure { setNotice("无法打开浏览器，请检查是否安装了浏览器", NoticeTone.ERROR) }
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, BorderLight),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = ChipBg,
                        contentColor = TextWhite,
                    ),
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                ) {
                    Icon(
                        imageVector = QuayRemoteIcons.Github,
                        contentDescription = null,
                        tint = TextWhite,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(9.dp))
                    Text("使用 GitHub 授权登录", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    "将跳转到浏览器完成授权，之后会自动返回 App。",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = TextGray,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                LoggedInAccountCard(email = email)
                Spacer(Modifier.height(14.dp))

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("账号设备", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                    if (hosts.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = CircleShape, color = LinkBlue.copy(alpha = 0.10f)) {
                            Text(
                                "${hosts.size}",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LinkBlue,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (hosts.isNotEmpty() && !busy) {
                        Text("点击即可免密连接", fontSize = 11.5.sp, color = TextGray)
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (busy) {
                    Box(Modifier.fillMaxWidth().height(170.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = LinkBlue,
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                message.ifBlank { "正在读取账号设备…" },
                                fontSize = 12.5.sp,
                                color = TextGray,
                            )
                        }
                    }
                } else if (hosts.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = ChipBg,
                        border = BorderStroke(1.dp, BorderLight),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(48.dp).clip(CircleShape).background(LinkBlue.copy(alpha = 0.10f)),
                            ) {
                                Icon(Icons.Filled.Cloud, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("暂无已启动的 remote", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                message.ifBlank { "请先在电脑启动并登录对应 Agent，然后刷新设备列表。" },
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = if (noticeTone == NoticeTone.ERROR) danger else TextGray,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(hosts, key = { it.hostId }) { host ->
                            val rowEnabled = ticketingHost.isBlank() && deletingHost.isBlank()
                            QuayRemoteDeviceRow(
                                host = host,
                                connecting = ticketingHost == host.hostId,
                                deleting = deletingHost == host.hostId,
                                enabled = rowEnabled,
                                onClick = {
                                    scope.launch {
                                        ticketingHost = host.hostId
                                        setNotice("正在获取 ${host.displayName} 的免密票据…")
                                        val result = client.fetchTicket(sessionCookie, host.hostId)
                                        ticketingHost = ""
                                        if (result.ok) {
                                            setNotice("")
                                            onSelectDevice(host, result.ticket)
                                        } else {
                                            if (QuayRemoteModels.isAccountSessionExpired(result)) {
                                                clearLocalSessionForRelogin()
                                            } else {
                                                setNotice(result.error ?: "获取免密票据失败", NoticeTone.ERROR)
                                            }
                                        }
                                    }
                                },
                                onDelete = { deleteTarget = host },
                            )
                        }
                    }
                    if (message.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        QuayNoticeBanner(message = message, tone = noticeTone)
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { scope.launch { loadHosts(sessionCookie) } },
                        enabled = deletingHost.isBlank() && ticketingHost.isBlank() && !busy,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextGray),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("刷新设备", color = TextGray, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    }
                    OutlinedButton(
                        onClick = {
                            changingPassword = true
                            loggedIn = false
                            mode = AuthMode.RESET
                            password = ""
                            confirmPassword = ""
                            code = ""
                            codeSent = false
                            codeCooldown = 0
                            showPassword = false
                            setNotice("")
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderLight),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = LinkBlue),
                        modifier = Modifier.weight(1f).height(44.dp),
                    ) {
                        Text("修改密码", color = LinkBlue, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        accountStore.clear()
                        vm?.refreshQuayAccountSession()
                        onSessionChanged()
                        mode = AuthMode.LOGIN
                        changingPassword = false
                        sessionCookie = ""
                        email = ""
                        hosts = emptyList()
                        loggedIn = false
                        codeSent = false
                        codeCooldown = 0
                        showPassword = false
                        setNotice("")
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, danger.copy(alpha = 0.28f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = danger.copy(alpha = 0.05f),
                        contentColor = danger,
                    ),
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                ) {
                    Text("退出登录", color = danger, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (deletingHost.isBlank()) deleteTarget = null },
            containerColor = SurfaceWhite,
            titleContentColor = TextWhite,
            title = {
                Text(
                    "删除「${target.displayName.ifBlank { target.hostId }}」？",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = deletingHost.isBlank(),
                    onClick = {
                        val removing = target
                        deleteTarget = null
                        scope.launch { deleteHost(removing) }
                    },
                ) {
                    Text("删除", color = danger, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = deletingHost.isBlank(),
                    onClick = { deleteTarget = null },
                ) {
                    Text("取消", color = TextGray)
                }
            },
        )
    }
}

@Composable
private fun QuayRemoteSheetHeader(onDismiss: () -> Unit) {
    val isLight = DshTheme.isLight
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = LinkBlue.copy(alpha = if (isLight) 0.10f else 0.16f),
            border = BorderStroke(1.dp, LinkBlue.copy(alpha = if (isLight) 0.18f else 0.28f)),
            modifier = Modifier.size(46.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Cloud, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(23.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "QuayRemote 账号",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = TextWhite,
                letterSpacing = (-0.2).sp,
            )
            Spacer(Modifier.height(2.dp))
            Text("登录中转账号，连接账号下的设备", fontSize = 12.5.sp, color = TextGray)
        }
        Spacer(Modifier.width(10.dp))
        Surface(
            shape = CircleShape,
            color = ChipBg,
            border = BorderStroke(1.dp, BorderLight),
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onDismiss),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, contentDescription = "关闭", tint = TextGray, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun AuthModeTabs(mode: AuthMode, onSelect: (AuthMode) -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ChipBg,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AuthTab("登录", mode == AuthMode.LOGIN, Modifier.weight(1f)) { onSelect(AuthMode.LOGIN) }
            AuthTab("注册", mode == AuthMode.REGISTER, Modifier.weight(1f)) { onSelect(AuthMode.REGISTER) }
            AuthTab("找回密码", mode == AuthMode.RESET, Modifier.weight(1f)) { onSelect(AuthMode.RESET) }
        }
    }
}

@Composable
private fun AuthTab(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val isLight = DshTheme.isLight
    val selectedBg = if (isLight) SurfaceWhite else LinkBlue.copy(alpha = 0.18f)
    val selectedBorder = BorderStroke(
        1.dp,
        LinkBlue.copy(alpha = if (isLight) 0.22f else 0.38f),
    )
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) selectedBg else Color.Transparent,
        border = if (selected) selectedBorder else null,
        modifier = modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Tab, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Text(
                label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) LinkBlue else TextGray,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ChangingPasswordCard(email: String) {
    val isLight = DshTheme.isLight
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = LinkBlue.copy(alpha = if (isLight) 0.08f else 0.14f),
        border = BorderStroke(1.dp, LinkBlue.copy(alpha = if (isLight) 0.18f else 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(36.dp).clip(CircleShape).background(LinkBlue.copy(alpha = 0.14f)),
            ) {
                Icon(Icons.Filled.LockReset, contentDescription = null, tint = LinkBlue, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("修改密码", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextWhite)
                Spacer(Modifier.height(2.dp))
                Text(
                    "验证码将发送到 ${email.ifBlank { "当前账号邮箱" }}",
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = TextGray,
                )
            }
        }
    }
}

@Composable
private fun QuayOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    leadingIcon: ImageVector,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.5.sp) },
        placeholder = { Text(placeholder, fontSize = 13.5.sp) },
        leadingIcon = {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(19.dp))
        },
        trailingIcon = trailingIcon,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        colors = quayFieldColors(),
        textStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        modifier = modifier,
    )
}

@Composable
private fun quayFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = TextWhite,
    unfocusedTextColor = TextWhite,
    disabledTextColor = TextGray,
    focusedContainerColor = ChipBg,
    unfocusedContainerColor = ChipBg,
    disabledContainerColor = ChipBg,
    focusedBorderColor = LinkBlue,
    unfocusedBorderColor = BorderLight,
    disabledBorderColor = BorderLight,
    focusedLabelColor = LinkBlue,
    unfocusedLabelColor = TextGray,
    disabledLabelColor = TextGray,
    focusedPlaceholderColor = TextGray.copy(alpha = 0.78f),
    unfocusedPlaceholderColor = TextGray.copy(alpha = 0.78f),
    cursorColor = LinkBlue,
    focusedLeadingIconColor = LinkBlue,
    unfocusedLeadingIconColor = TextGray,
    disabledLeadingIconColor = TextGray,
    focusedTrailingIconColor = LinkBlue,
    unfocusedTrailingIconColor = TextGray,
    disabledTrailingIconColor = TextGray,
)

@Composable
private fun PasswordHelperRow(mode: AuthMode, passwordPolicyOk: Boolean) {
    if (mode == AuthMode.LOGIN) {
        InlineHint(
            Icons.Filled.Shield,
            "仅用于通道准入，与设备 DSH 解锁密码不同",
            TextGray,
        )
    } else {
        InlineHint(
            if (passwordPolicyOk) Icons.Filled.CheckCircle else Icons.Filled.Info,
            "至少 9 位，包含字母和数字",
            if (passwordPolicyOk) quaySuccessColor() else TextGray,
        )
    }
}

@Composable
private fun InlineHint(icon: ImageVector, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, fontSize = 11.5.sp, lineHeight = 15.sp, color = color)
    }
}

@Composable
private fun SendCodeButton(
    sending: Boolean,
    cooldown: Int,
    sent: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val isLight = DshTheme.isLight
    val label = when {
        sending -> "发送中"
        cooldown > 0 -> "${cooldown}s 后重发"
        sent -> "重新发送"
        else -> "获取验证码"
    }
    val highlighted = enabled || sending
    val bg = if (highlighted) LinkBlue.copy(alpha = if (isLight) 0.10f else 0.16f) else ChipBg
    val border = if (highlighted) LinkBlue.copy(alpha = if (isLight) 0.42f else 0.50f) else BorderLight
    val fg = if (highlighted) LinkBlue else TextGray
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = Modifier
            .width(124.dp)
            .height(56.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize(),
        ) {
            if (sending) {
                CircularProgressIndicator(
                    color = LinkBlue,
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = fg, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun QuayNoticeBanner(message: String, tone: NoticeTone) {
    val isLight = DshTheme.isLight
    val accent = when (tone) {
        NoticeTone.SUCCESS -> quaySuccessColor()
        NoticeTone.ERROR -> if (isLight) Color(0xFFDC2626) else Color(0xFFFF8A80)
        NoticeTone.INFO -> LinkBlue
    }
    val icon = when (tone) {
        NoticeTone.SUCCESS -> Icons.Filled.CheckCircle
        NoticeTone.ERROR -> Icons.Filled.ErrorOutline
        NoticeTone.INFO -> Icons.Filled.Info
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = if (isLight) 0.08f else 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (isLight) 0.18f else 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(message, fontSize = 12.sp, lineHeight = 17.sp, color = accent, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun OrDivider() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f).height(1.dp).background(BorderLight))
        Text("或", fontSize = 11.sp, color = TextGray, modifier = Modifier.padding(horizontal = 10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(BorderLight))
    }
}

@Composable
private fun LoggedInAccountCard(email: String) {
    val initial = email.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "Q"
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ChipBg,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(42.dp).clip(CircleShape).background(LinkBlue.copy(alpha = 0.14f)),
            ) {
                Text(initial, color = LinkBlue, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("已登录账号", fontSize = 11.5.sp, color = TextGray)
                Spacer(Modifier.height(2.dp))
                Text(
                    email.ifBlank { "QuayRemote 账号" },
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(shape = CircleShape, color = quaySuccessColor().copy(alpha = 0.12f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(quaySuccessColor()))
                    Spacer(Modifier.width(4.dp))
                    Text("已登录", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = quaySuccessColor())
                }
            }
        }
    }
}

@Composable
private fun quaySuccessColor(): Color =
    if (DshTheme.isLight) Color(0xFF0E9F6E) else Color(0xFF34D399)

@Composable
private fun QuayRemoteDeviceRow(
    host: QuayRemoteModels.Host,
    connecting: Boolean = false,
    deleting: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onDelete: () -> Unit = {},
) {
    val danger = if (DshTheme.isLight) Color(0xFFDC2626) else Color(0xFFFF8A80)
    val onlineColor = if (host.online) quaySuccessColor() else TextGray
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ChipBg,
        border = BorderStroke(1.dp, BorderLight),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled && !deleting, role = Role.Button, onClick = onClick),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(CircleShape).background(LinkBlue.copy(alpha = 0.12f)),
            ) {
                AgentBrandMark(
                    brand = host.connectionKind.toAgentBrand(),
                    light = DshTheme.isLight,
                    size = 20.dp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        host.displayName,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (host.agentLabel.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = LinkBlue.copy(alpha = 0.12f),
                        ) {
                            Text(
                                host.agentLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LinkBlue,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    host.hostId,
                    fontSize = 11.5.sp,
                    color = TextGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (connecting) {
                CircularProgressIndicator(color = LinkBlue, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Surface(shape = CircleShape, color = onlineColor.copy(alpha = 0.10f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(onlineColor))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (host.online) "在线" else "离线",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = onlineColor,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled && !deleting, role = Role.Button, onClick = onDelete),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(danger.copy(alpha = 0.08f)),
                ) {
                    if (deleting) {
                        CircularProgressIndicator(color = danger, modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = QuayRemoteIcons.Trash,
                            contentDescription = "删除设备",
                            tint = danger,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }
    }
}
